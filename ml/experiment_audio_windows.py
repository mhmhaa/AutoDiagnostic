"""Compare recording-level predictions from several temporal aggregation methods."""

import argparse
import hashlib
import json
from collections import Counter, defaultdict
from dataclasses import dataclass
from pathlib import Path
from time import perf_counter

import numpy as np
import torch

from ml.audio_model import AcousticClassifier, InsufficientAudio, MIN_CENTERED_RMS, WINDOW, audio_features, load_model
from ml.experiment_fault_expansion import decode_probe, external_probes
from ml.signals import PCM16_SCALE, contained_path
from ml.train_audio_model import fit, load_dataset, metrics


HOP = WINDOW // 2
MAX_WINDOWS = 61
NO_AUDIO = "insufficient_data"
METHODS = ("center", "center_fallback", "three_mean", "sliding_mean", "sliding_max", "sliding_retrained")


@dataclass(frozen=True)
class Recording:
    name: str
    label: str
    source: str
    group: str | None
    features: dict[int, np.ndarray]
    center: int
    three: tuple[int, ...]
    sliding: tuple[int, ...]


def positions(size: int) -> tuple[int, tuple[int, ...], tuple[int, ...]]:
    room = max(0, size - WINDOW)
    three = tuple(dict.fromkeys(room * position // 4 for position in (1, 2, 3)))
    if (room + HOP - 1) // HOP + 1 > MAX_WINDOWS:
        sliding = tuple(room * part // (MAX_WINDOWS - 1) for part in range(MAX_WINDOWS))
    else:
        sliding = tuple(dict.fromkeys((*range(0, room + 1, HOP), room)))
    return room // 2, three, sliding


def prepare(name: str, label: str, source: str, group: str | None, samples: np.ndarray) -> Recording:
    center, three, sliding = positions(samples.size)
    vectors = {}
    if samples.size >= WINDOW:
        for start in dict.fromkeys((center, *three, *sliding)):
            window = samples[start:start + WINDOW]
            try:
                features = audio_features(window)
            except InsufficientAudio:
                continue
            if np.std(window, dtype=np.float64) >= MIN_CENTERED_RMS:
                vectors[start] = features
    return Recording(name, label, source, group, vectors, center, three, sliding)


def select(record: Recording, starts: tuple[int, ...]) -> np.ndarray | None:
    vectors = [record.features[start] for start in starts if start in record.features]
    return np.stack(vectors) if vectors else None


def pooled(features: np.ndarray) -> np.ndarray:
    """Combine the means and second moments of the retained one-second windows."""
    means, deviations = np.hsplit(features.astype(np.float64), 2)
    mean = means.mean(axis=0)
    variance = (deviations ** 2 + means ** 2).mean(axis=0) - mean ** 2
    return np.concatenate((mean, np.sqrt(np.maximum(0, variance)))).astype(np.float32)


@torch.inference_mode()
def predict(record: Recording, model: AcousticClassifier, retrained: AcousticClassifier,
            classes: tuple[str, ...]) -> dict:
    if record.features:
        offsets = list(record.features)
        vectors = np.stack(list(record.features.values()))
        output = model(torch.from_numpy(vectors)).softmax(dim=1).numpy()
        probabilities = dict(zip(offsets, output))
    else:
        probabilities = {}

    def outcome(scores: np.ndarray | None, used: int) -> dict:
        if scores is None:
            return {"decision": NO_AUDIO, "score": None, "windows_used": 0}
        winner = int(scores.argmax())
        return {"decision": classes[winner], "score": float(scores[winner]), "windows_used": used}

    center = outcome(probabilities.get(record.center), 1)
    accumulators = {}
    for name, starts in (("three", record.three), ("sliding", record.sliding)):
        votes = [probabilities[start] for start in starts if start in probabilities]
        accumulators[name] = (np.stack(votes), len(votes)) if votes else (None, 0)
    three, three_count = accumulators["three"]
    sliding, sliding_count = accumulators["sliding"]
    three_mean = outcome(three.mean(axis=0) if three is not None else None, three_count)
    features = select(record, record.sliding)
    retrained_scores = (retrained(torch.from_numpy(pooled(features))[None]).softmax(dim=1).numpy()[0]
                        if features is not None else None)
    return {
        "center": center,
        "center_fallback": center if center["decision"] != NO_AUDIO else three_mean,
        "three_mean": three_mean,
        "sliding_mean": outcome(sliding.mean(axis=0) if sliding is not None else None, sliding_count),
        "sliding_max": outcome(sliding.max(axis=0) if sliding is not None else None, sliding_count),
        "sliding_retrained": outcome(retrained_scores, sliding_count),
    }


def score(rows: list[dict], classes: tuple[str, ...]) -> dict:
    actual = np.asarray([classes.index(row["label"]) for row in rows])
    results = {}
    for method in METHODS:
        decisions = [row["methods"][method]["decision"] for row in rows]
        predicted = np.asarray([classes.index(label) if label in classes else len(classes) for label in decisions])
        observed = metrics(actual, predicted, classes)
        observed["wrong"] = sum(label in classes and label != row["label"] for row, label in zip(rows, decisions))
        observed["correct"] = sum(label == row["label"] for row, label in zip(rows, decisions))
        observed["insufficient_data"] = decisions.count(NO_AUDIO)
        observed["total"] = len(rows)
        observed["rescued_from_center_rejection"] = sum(
            row["methods"]["center"]["decision"] == NO_AUDIO and label in classes
            for row, label in zip(rows, decisions)
        )
        observed["correct_among_rescued"] = sum(
            row["methods"]["center"]["decision"] == NO_AUDIO and label == row["label"]
            for row, label in zip(rows, decisions)
        )
        results[method] = observed
    return results


def evaluate(records: list[Recording], model: AcousticClassifier, retrained: AcousticClassifier,
             classes: tuple[str, ...]) -> list[dict]:
    return [{"file": row.name, "source": row.source, "label": row.label, "group": row.group,
             "methods": predict(row, model, retrained, classes)} for row in records]


def experiment(data: Path, output: Path, ffmpeg: str) -> None:
    output.mkdir(parents=True, exist_ok=False)
    torch.set_num_threads(1)
    torch.use_deterministic_algorithms(True)
    original = data / "fault_expansion_v1"
    prepared = original / "six_class_prepared"
    model_path = original / "six_class/model.pt"
    report, splits = load_dataset(prepared)
    model, checkpoint = load_model(model_path)
    classes = tuple(report["classes"])
    if tuple(checkpoint["classes"]) != classes or checkpoint["threshold"] != 0.0:
        raise ValueError("expected the exact six-class pilot with its zero score threshold")

    records = {}
    for partition, entries in splits.items():
        records[partition] = [prepare(row["source_recording"], row["class_id"], row["dataset"], row["group"],
                                      np.fromfile(contained_path(prepared, row["prepared_path"]), dtype="<f4"))
                              for row, _, _ in entries]
    features_by_split = {}
    for split in ("train", "validation"):
        vectors = []
        for row in records[split]:
            available = select(row, row.sliding)
            if available is None:
                raise ValueError(f"missing valid sliding windows for {row.name} in {split}")
            vectors.append(pooled(available))
        features_by_split[split] = torch.from_numpy(np.stack(vectors))
    train_y, valid_y = [torch.tensor([classes.index(row.label) for row in records[split]])
                       for split in ("train", "validation")]
    choices = [fit(hidden, features_by_split["train"], train_y, features_by_split["validation"], valid_y, classes)
               for hidden in (0, 32)]
    retrained, selected = max(choices, key=lambda candidate: (candidate[1]["validation"]["macro"]["f1"],
                                                              -candidate[1]["hidden"]))
    torch.save({"classes": list(classes), "state_dict": retrained.state_dict(), "hidden": selected["hidden"],
                "window": WINDOW, "slide_hop": HOP, "window_cap": MAX_WINDOWS,
                "aggregation": "pooled_spectrum_moments"}, output / "sliding_retrained.pt")
    val_rows = evaluate(records["validation"], model, retrained, classes)
    test_rows = evaluate(records["test"], model, retrained, classes)

    reference = json.loads((original / "external_evaluation.json").read_text(encoding="utf-8"))
    external_by_path = {row["path"]: row for row in reference["files"]}
    external = []
    for probe in external_probes(data):
        name = probe.path.relative_to(data).as_posix()
        if name not in external_by_path:
            continue
        pcm = decode_probe(probe.path, ffmpeg)
        if hashlib.sha256(pcm).hexdigest() != external_by_path[name]["pcm_sha256"]:
            raise ValueError(f"external recording differs from the original audit: {name}")
        samples = np.frombuffer(pcm, "<i2").astype(np.float32) / PCM16_SCALE
        external.append(prepare(name, probe.label, probe.source, probe.group, samples))
    if len(external) != len(external_by_path):
        raise ValueError("external comparison did not cover the original audit")
    external_rows = evaluate(external, model, retrained, classes)
    for row in external_rows:
        original_label = external_by_path[row["file"]]["decisions"]["six_class"]["label"]
        if row["methods"]["center"]["decision"] != original_label:
            raise ValueError(f"baseline result differs for {row['file']}")

    external_groups = defaultdict(list)
    for row in external_rows:
        external_groups[row["source"]].append(row)
    leaks = [row for row in external_rows if row["label"] in {"intake_air_leak", "exhaust_leak"}]
    leak_groups = defaultdict(list)
    for row in leaks:
        leak_groups[(row["source"], row["group"], row["label"])].append(row)
    summary = {
        "baseline_sha256": hashlib.sha256(model_path.read_bytes()).hexdigest(),
        "classes": classes,
        "window_samples": WINDOW, "sliding_step_samples": HOP, "sliding_cap": MAX_WINDOWS,
        "retrained_candidates": [candidate for _, candidate in choices], "retrained_selected": selected["hidden"],
        "validation": score(val_rows, classes), "test": score(test_rows, classes),
        "external_by_source": {source: score(rows, classes) for source, rows in external_groups.items()},
        "external_leaks": score(leaks, classes),
        "external_leaks_by_group": [{"source": key[0], "group": key[1], "label": key[2],
                                     "decisions": {method: dict(Counter(r["methods"][method]["decision"] for r in rows))
                                                   for method in METHODS}}
                                    for key, rows in leak_groups.items()],
    }
    for name, value in (("evaluation", summary), ("predictions", {"test": test_rows, "external": external_rows})):
        (output / f"{name}.json").write_text(json.dumps(value, indent=2, allow_nan=False) + "\n", encoding="utf-8")
    for section in ("validation", "test", "external_leaks"):
        print(section, {method: (result["correct"], result["total"], result["insufficient_data"])
                        for method, result in summary[section].items()}, flush=True)


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("data", type=Path)
    parser.add_argument("output", type=Path)
    parser.add_argument("--ffmpeg", default="ffmpeg")
    args = parser.parse_args()
    start = perf_counter()
    experiment(args.data.resolve(), args.output.resolve(), args.ffmpeg)
    print(f"Experiment completed in {perf_counter() - start:.1f} s.")


if __name__ == "__main__":
    main()
