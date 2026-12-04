"""Compare single-window PyTorch with multiframe audio and optional outlier exposure."""

import argparse
import hashlib
import json
import tempfile
import wave
from collections import Counter
from pathlib import Path

import numpy as np
import torch

from ml.audio_model import InsufficientAudio, MIN_CENTERED_RMS, RATE, WINDOW, audio_features, load_model
from ml.prepare_audio_dataset import load_manifest
from ml.signals import PCM16_SCALE, contained_path, read_audio
from ml.train_audio_model import (
    apply_threshold, fit, load_dataset, metrics, scores_and_indices, tensors,
)


FRONTEND_VERSION = "acoustic-spectrum-multiwindow-exp-v1"
OUTLIER_WEIGHT = 0.25
MIN_VALIDATION_COVERAGE = 0.90
KAGGLE_CLASSES = {"normal_engine_idle": "healthy", "serpentine_belt": "belt_issue"}


def extract(samples: np.ndarray, parts: tuple[int, ...]) -> tuple[np.ndarray, tuple[str, ...]]:
    if samples.size < WINDOW:
        raise InsufficientAudio("expected at least one full second")
    offsets = dict.fromkeys((samples.size - WINDOW) * part // 4 for part in parts)
    vectors, fingerprints = [], []
    for start in offsets:
        window = samples[start:start + WINDOW]
        try:
            vector = audio_features(window)
            if np.std(window, dtype=np.float64) < MIN_CENTERED_RMS:
                raise InsufficientAudio("signal too quiet for acoustic analysis")
        except InsufficientAudio:
            continue
        vectors.append(vector)
        pcm = (window * PCM16_SCALE).astype("<i2")
        fingerprints.append(hashlib.sha256(pcm.tobytes()).hexdigest())
    if not vectors:
        raise InsufficientAudio("no segment passed the acoustic quality checks")
    return np.mean(vectors, axis=0), tuple(fingerprints)


def wav_samples(path: Path) -> np.ndarray:
    metadata = read_audio(path)
    if metadata["sample_rate_hz"] != RATE:
        raise ValueError(f"{path}: expected canonical 16 kHz WAV")
    with wave.open(str(path), "rb") as wav:
        pcm = wav.readframes(metadata["sample_count"])
    return np.frombuffer(pcm, dtype="<i2").astype(np.float32) / PCM16_SCALE


def read_knocks(manifest_root: Path, audio_root: Path):
    seen_groups = {}
    for row in load_manifest(manifest_root):
        if (row["label"], row["source_dataset"], row["vehicle_tag"], row["synthetic"]) != (
            "engine_knock", "audioset", "car", "False"
        ):
            continue
        split = row["split"].replace("real_test", "test")
        if seen_groups.setdefault(row["group"], split) != split:
            raise ValueError(f"knock recording group crosses splits: {row['group']}")
        file_id = row["file_name"]
        yield split, file_id, wav_samples(contained_path(audio_root, file_id))


def votes(model, threshold: float, entries: list, classes: tuple[str, ...], parts: tuple[int, ...]) -> list[dict]:
    records, accepted = [], []
    for file_id, label, samples in entries:
        record = {"file": file_id, "source_label": label, "decision": "insufficient_data", "score": None}
        records.append(record)
        try:
            features, _ = extract(samples, parts)
        except InsufficientAudio:
            continue
        accepted.append((record, features))
    if accepted:
        x = torch.from_numpy(np.stack([vector for _, vector in accepted]))
        scores, indices = scores_and_indices(model, x)
        for (record, _), score, index in zip(accepted, scores, indices):
            record.update(score=float(score), decision=classes[int(index)] if score >= threshold else "unknown")
    return records


def evaluate(model, threshold, rows, external, classes, parts):
    x, y = tensors(rows)
    scores, indices = scores_and_indices(model, x)
    predicted = apply_threshold(scores, indices, threshold, len(classes))
    return {
        "threshold": threshold,
        "rashmi_test": metrics(y.numpy(), predicted, classes),
        "external": {
            name: votes(model, threshold, entries, classes, parts) for name, entries in external.items()
        },
    }


def rejection_threshold(actual: np.ndarray, scores: np.ndarray, indices: np.ndarray,
                        outside_scores: np.ndarray) -> float:
    """Choose a cutoff on validation only, with at most 10% refusals on known classes."""
    unique = np.unique(np.concatenate((scores, outside_scores)).astype(np.float64))
    candidates = [0.0, *((unique[:-1] + unique[1:]) / 2)]

    def cost(threshold: float) -> tuple[float, int]:
        accepts = scores >= threshold
        accepted = int(accepts.sum())
        if accepted / len(scores) < MIN_VALIDATION_COVERAGE:
            return float("inf"), -accepted
        wrong = int(((indices != actual) & accepts).sum())
        outside_acceptance = float(np.mean(outside_scores >= threshold))
        return (2 * wrong + len(scores) - accepted) / len(scores) + 2 * outside_acceptance, -accepted

    return float(min(candidates, key=cost))


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    for argument in ("data", "baseline", "knock_manifest", "knock_audio", "kaggle_wavs", "output"):
        parser.add_argument(argument, type=Path)
    args = parser.parse_args()
    if args.output.exists():
        raise FileExistsError(f"choose a new run directory: {args.output}")
    torch.set_num_threads(1)
    torch.use_deterministic_algorithms(True)
    dataset, original = load_dataset(args.data)
    classes = tuple(dataset["classes"])
    baseline, config = load_model(args.baseline)
    if tuple(config["classes"]) != classes:
        raise ValueError("the baseline and dataset class order differ")
    group_by_window = {}

    def observe(fingerprints, split):
        for fingerprint in fingerprints:
            if group_by_window.setdefault(fingerprint, split) != split:
                raise ValueError("a model window is shared by different splits")

    windows = (1, 2, 3)
    grouped = {split: [] for split in original}
    for split, rows in original.items():
        for row, _, label in rows:
            samples = np.fromfile(contained_path(args.data, row["prepared_path"]), dtype="<f4")
            vector, fingerprints = extract(samples, windows)
            observe(fingerprints, split)
            grouped[split].append((row, vector, label))

    outside = {"kaggle_idle": [], "kwerimoto_knock": []}
    for folder, label in KAGGLE_CLASSES.items():
        paths = sorted((args.kaggle_wavs / folder).glob("*.wav"))
        if len(paths) != {"healthy": 264, "belt_issue": 116}[label]:
            raise ValueError(f"incomplete external WAV folder: {folder}")
        for path in paths:
            outside["kaggle_idle"].append((f"{folder}/{path.name}", label, wav_samples(path)))
    outliers, validation_outliers, knock_counts = [], [], Counter()
    for split, file_id, samples in read_knocks(args.knock_manifest, args.knock_audio):
        knock_counts[split] += 1
        if split == "test":
            outside["kwerimoto_knock"].append((file_id, "engine_knock", samples))
        try:
            vector, fingerprints = extract(samples, windows)
        except InsufficientAudio:
            continue
        observe(fingerprints, split)
        if split == "train":
            outliers.append(vector)
        if split == "validation":
            validation_outliers.append(vector)
    if dict(knock_counts) != {"train": 34, "validation": 7, "test": 17} or not outliers or not validation_outliers:
        raise ValueError("expected the pinned knock data split and eligible training outliers")
    for _, _, samples in outside["kaggle_idle"]:
        try:
            _, fingerprints = extract(samples, windows)
        except InsufficientAudio:
            continue
        observe(fingerprints, "test")

    x, y = tensors(grouped["train"])
    xv, yv = tensors(grouped["validation"])
    xv_outside = torch.from_numpy(np.stack(validation_outliers))
    reports = {"baseline": evaluate(baseline, config["threshold"], original["test"], outside, classes, (2,))}
    checkpoints = {}
    for name, outlier_x in (("multi_window", None), ("multi_window_with_knock", torch.from_numpy(np.stack(outliers)))):
        model, validation = fit(config["hidden"], x, y, xv, yv, classes, outlier_x=outlier_x,
                                outlier_weight=OUTLIER_WEIGHT if outlier_x is not None else 0.0)
        scores, indices = scores_and_indices(model, xv)
        outside_scores, _ = scores_and_indices(model, xv_outside)
        threshold = rejection_threshold(yv.numpy(), scores, indices, outside_scores)
        reports[name] = evaluate(model, threshold, grouped["test"], outside, classes, windows)
        reports[name]["validation_fit"] = validation
        reports[name]["validation_acceptance"] = {"known": float(np.mean(scores >= threshold)),
                                                  "knock": float(np.mean(outside_scores >= threshold))}
        checkpoints[name] = {"frontend_version": FRONTEND_VERSION, "window_quarters": list(windows),
                             "classes": list(classes), "hidden": config["hidden"], "threshold": threshold,
                             "state_dict": model.state_dict()}
    report = {
        "rashmi_data_sha256": hashlib.sha256((args.data / "report.json").read_bytes()).hexdigest(),
        "baseline_sha256": hashlib.sha256(args.baseline.read_bytes()).hexdigest(),
        "source_knock_counts": dict(knock_counts),
        "knock_training_files_used": len(outliers),
        "knock_validation_files_used": len(validation_outliers),
        "threshold_min_validation_known_coverage": MIN_VALIDATION_COVERAGE,
        "outlier_weight": OUTLIER_WEIGHT,
        "variants": reports,
    }
    args.output.parent.mkdir(exist_ok=True, parents=True)
    with tempfile.TemporaryDirectory(dir=args.output.parent) as temp:
        directory = Path(temp) / "results"
        directory.mkdir()
        for name, checkpoint in checkpoints.items():
            torch.save(checkpoint, directory / f"{name}.pt")
        (directory / "evaluation.json").write_text(json.dumps(report, indent=2) + "\n", encoding="utf-8")
        directory.rename(args.output)
    for name, result in reports.items():
        counts = {collection: dict(Counter((row["source_label"], row["decision"]) for row in rows))
                  for collection, rows in result["external"].items()}
        print(name, "Rashmi F1", result["rashmi_test"]["macro"]["f1"], "threshold", result["threshold"], counts)


if __name__ == "__main__":
    main()
