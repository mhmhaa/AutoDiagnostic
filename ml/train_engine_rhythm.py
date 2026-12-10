"""Train a recording-level classifier on acoustic modulation and periodicity."""

import argparse
import hashlib
import json
from pathlib import Path

import numpy as np
import torch

from ml.experiment_fault_expansion import decode_probe, external_probes
from ml.signals import PCM16_SCALE, contained_path
from ml.train_audio_model import fit, load_dataset, metrics, scores_and_indices, validation_threshold


RATE = 16_000
WINDOW = 2 * RATE
FRAME = 400
HOP = 160
FRAME_RATE = RATE / HOP
AUDIO_TAPER = np.hanning(FRAME)
AUDIO_FREQ = np.fft.rfftfreq(512, 1 / RATE)
AUDIO_BANDS = ((50, 500), (1_000, 8_001))
MODULATION_EDGES = (0.5, 2, 5, 10, 20, 35, 51)
PERIOD_RANGES = ((2, 5), (5, 10), (10, 20), (20, 41))
VERSION = "engine-modulation-v1"


def describe_envelope(energy: np.ndarray) -> list[float]:
    envelope = np.log(np.maximum(energy, 1e-12))
    envelope -= envelope.mean()
    modulation = np.abs(np.fft.rfft(envelope * np.hanning(len(envelope)))) ** 2
    frequencies = np.fft.rfftfreq(len(envelope), 1 / FRAME_RATE)
    total = max(1e-12, modulation[1:].sum())
    band_powers = [float(modulation[(frequencies >= low) & (frequencies < high)].sum() / total)
                   for low, high in zip(MODULATION_EDGES, MODULATION_EDGES[1:])]

    correlation = np.correlate(envelope, envelope, mode="full")[len(envelope) - 1:]
    correlation /= max(1e-12, correlation[0])
    peaks = [float(correlation[start:end].max()) for start, end in PERIOD_RANGES]
    lower, upper = np.quantile(envelope, [0.1, 0.9])
    return [*band_powers, *peaks, float(lower), float(upper),
            float(envelope.std()), float(np.diff(envelope).std())]


def rhythm_features(samples: np.ndarray, minimum_seconds: int) -> np.ndarray | None:
    if samples.size < minimum_seconds * RATE:
        return None
    window_size = min(WINDOW, samples.size)
    last_start = samples.size - window_size

    observations = []
    starts = list(range(0, last_start + 1, RATE))
    if starts[-1] != last_start:
        starts.append(last_start)
    for start in starts:
        window = samples[start:start + window_size]
        clipped = (window <= -1) | (window >= (PCM16_SCALE - 1) / PCM16_SCALE)
        if window.std(dtype=np.float64) < 0.005 or clipped.mean() >= 0.01:
            continue
        frames = np.lib.stride_tricks.sliding_window_view(window, FRAME)[::HOP]
        powers = np.abs(np.fft.rfft(frames * AUDIO_TAPER, n=512, axis=1)) ** 2
        observations.append([
            value for low, high in AUDIO_BANDS
            for value in describe_envelope(powers[:, (AUDIO_FREQ >= low) & (AUDIO_FREQ < high)].sum(axis=1))
        ])
    if not observations:
        return None
    return np.concatenate((np.mean(observations, axis=0), np.std(observations, axis=0))).astype(np.float32)


def tensors(rows: list) -> tuple[torch.Tensor, torch.Tensor]:
    usable = [(features, label) for _, features, label in rows if features is not None]
    return torch.from_numpy(np.stack([features for features, _ in usable])), torch.tensor(
        [label for _, label in usable], dtype=torch.long
    )


def evaluate(model, rows: list, classes: tuple[str, ...], threshold: float) -> dict:
    predicted = np.full(len(rows), len(classes))
    scores = np.full(len(rows), np.nan)
    usable = [index for index, (_, features, _) in enumerate(rows) if features is not None]
    if usable:
        x, _ = tensors(rows)
        available_scores, available_classes = scores_and_indices(model, x)
        scores[usable] = available_scores
        predicted[usable] = available_classes
    actual = np.asarray([label for _, _, label in rows])
    selective = np.where(scores >= threshold, predicted, len(classes))
    return {
        "total": len(rows),
        "quality_rejected": len(rows) - len(usable),
        "without_score_threshold": metrics(actual, predicted, classes),
        "with_validation_threshold": metrics(actual, selective, classes),
        "predictions": [
            {"file": row[0], "actual": classes[actual[index]],
             "predicted": classes[decision] if decision < len(classes) else "unknown",
             "score": float(scores[index]) if np.isfinite(scores[index]) else None}
            for index, (row, decision) in enumerate(zip(rows, predicted))
        ],
    }


def external_rows(data: Path, classes: tuple[str, ...], ffmpeg: str, minimum_seconds: int) -> dict:
    audit = data / "fault_expansion_v1/external_evaluation.json"
    published = json.loads(audit.read_text(encoding="utf-8"))
    expected = {row["path"]: row["pcm_sha256"] for row in published["files"]}
    groups = {}
    seen = set()
    for probe in external_probes(data):
        relative = probe.path.relative_to(data).as_posix()
        if relative not in expected:
            continue
        pcm = decode_probe(probe.path, ffmpeg)
        if hashlib.sha256(pcm).hexdigest() != expected[relative]:
            raise ValueError(f"Different external PCM from the original audit: {relative}")
        audio = np.frombuffer(pcm, "<i2").astype(np.float32) / PCM16_SCALE
        vector = rhythm_features(audio, minimum_seconds)
        groups.setdefault(probe.source, []).append((relative, vector, classes.index(probe.label)))
        seen.add(relative)
    if seen != set(expected):
        raise ValueError("The external check must use the same files as the previous pilot")
    return groups


def train(data: Path, output: Path, ffmpeg: str, minimum_seconds: int) -> None:
    torch.set_num_threads(1)
    torch.use_deterministic_algorithms(True)
    prepared = data / "fault_expansion_v1/six_class_prepared"
    report, splits = load_dataset(prepared)
    classes = tuple(report["classes"])
    rows = {
        split: [(row["source_recording"], rhythm_features(np.fromfile(
            contained_path(prepared, row["prepared_path"]), dtype="<f4"), minimum_seconds), label)
            for row, _, label in entries]
        for split, entries in splits.items()
    }
    x, y = tensors(rows["train"])
    valid_x, valid_y = tensors(rows["validation"])
    if y.unique().numel() != len(classes) or valid_y.unique().numel() != len(classes):
        raise ValueError("Every class must contain usable training and validation audio")
    candidates = [fit(hidden, x, y, valid_x, valid_y, classes) for hidden in (0, 32)]
    model, chosen = max(candidates, key=lambda item: (item[1]["validation"]["macro"]["f1"], -item[1]["hidden"]))
    scores, indices = scores_and_indices(model, valid_x)
    threshold = validation_threshold(valid_y.numpy(), scores, indices)
    outside = external_rows(data, classes, ffmpeg, minimum_seconds)
    outside["all"] = [row for group in outside.values() for row in group]
    result = {
        "feature_version": VERSION,
        "minimum_seconds": minimum_seconds,
        "classes": classes,
        "train_total": len(rows["train"]),
        "train_used": len(x),
        "selected": chosen,
        "validation_threshold": threshold,
        "validation": evaluate(model, rows["validation"], classes, threshold),
        "test": evaluate(model, rows["test"], classes, threshold),
        "external": {group: evaluate(model, entries, classes, threshold) for group, entries in outside.items()},
    }
    output.mkdir(parents=True, exist_ok=False)
    torch.save({"classes": classes, "frontend": VERSION, "minimum_seconds": minimum_seconds, "hidden": chosen["hidden"],
                "threshold": threshold, "state_dict": model.state_dict()}, output / "model.pt")
    (output / "evaluation.json").write_text(json.dumps(result, indent=2) + "\n", encoding="utf-8")
    print(json.dumps({split: {key: value for key, value in stats.items() if key != "predictions"}
                      for split, stats in (("test", result["test"]), ("external", result["external"]["all"]))}, indent=2))


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("data", type=Path)
    parser.add_argument("output", type=Path)
    parser.add_argument("--ffmpeg", default="ffmpeg")
    parser.add_argument("--minimum-seconds", type=int, choices=(1, 2), default=2)
    args = parser.parse_args()
    train(args.data, args.output, args.ffmpeg, args.minimum_seconds)
