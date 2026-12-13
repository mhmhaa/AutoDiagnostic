"""Compare six-class training and rejection strategies on grouped recordings."""

import argparse
import hashlib
import json
import wave
from collections import Counter
from copy import deepcopy
from pathlib import Path

import numpy as np
import torch
from torch import nn

from ml.audio_model import AcousticClassifier, load_model
from ml.experiment_fault_expansion import decode_probe, external_probes
from ml.prepare_rashmi_audio_dataset import anchors, contains_aligned
from ml.signals import PCM16_SCALE, contained_path
from ml.train_audio_model import load_dataset
from ml.train_multiwindow_audio import KAGGLE_CLASSES, read_knocks, wav_samples
from ml.train_playback_audio import Recording, decisions, evaluate, extract_windows, prepare


RECIPES = (
    ("continued", None, 0.5, 0.0, 0.0),
    ("continued_with_knock", None, 0.5, 0.20, 0.0),
    ("mlp", 64, 0.35, 0.0, 0.0),
    ("mlp_with_knock", 64, 0.35, 0.20, 0.0),
)
WEAK_RECIPES = (
    ("source_mix_10", None, 0.5, 0.0, 0.10),
    ("source_mix_25", None, 0.5, 0.0, 0.25),
    ("source_mix_40", None, 0.5, 0.0, 0.40),
)
VARIANTS = 12
SEED = 933
EPOCHS = (10, 25, 50)
BASELINE_DIR = "playback_audio_demo_v1"
RELIABILITY_MODEL_VERSION = "3.2-reliability-pilot"


def training_arrays(recordings):
    rows = [(windows, row.label) for row in recordings for windows in row.windows if windows is not None]
    return (torch.from_numpy(np.concatenate([w for w, _ in rows])),
            torch.tensor([label for windows, label in rows for _ in windows]))


def fit(baseline, training, outliers, hidden, class_power, exposure, classes, extra=None, extra_weight=0.0):
    torch.manual_seed(SEED)
    x, y = training
    model = deepcopy(baseline) if hidden is None else AcousticClassifier(
        x.mean(dim=0), x.std(dim=0, unbiased=False).clamp_min(1e-6), hidden, len(classes),
    )
    loss = nn.CrossEntropyLoss(weight=y.bincount().float().pow(-class_power))
    optimizer = torch.optim.AdamW(model.parameters(), lr=0.001 if hidden is None else 0.002)
    for epoch in range(1, max(EPOCHS) + 1):
        model.train()
        for indices in torch.randperm(len(x)).split(128):
            optimizer.zero_grad()
            error = loss(model(x[indices]), y[indices])
            if extra is not None:
                extra_x, extra_y = extra
                draw = torch.randint(len(extra_y), (len(indices),))
                error = error + extra_weight * nn.functional.cross_entropy(model(extra_x[draw]), extra_y[draw])
            if exposure:
                noise = outliers[torch.randint(len(outliers), (len(indices),))]
                error = error - exposure * model(noise).log_softmax(dim=1).mean()
            error.backward()
            optimizer.step()
        if epoch in EPOCHS:
            yield epoch, deepcopy(model).eval()


def read_unknown(data):
    result = {key: [] for key in ("train", "validation", "test")}
    audio_root = data / "source_audit/kwerimoto_car_knock"
    for split, name, samples in read_knocks(data / "kwerimoto_raw", audio_root):
        result[split].append(Recording({"file": name}, -1, [extract_windows(samples)]))
    return result


def read_external(data, classes, exclude_kaggle=False):
    for probe in external_probes(data):
        if exclude_kaggle and probe.source == "Car Diagnostics Dataset":
            continue
        pcm = decode_probe(probe.path, "ffmpeg")
        samples = np.frombuffer(pcm, "<i2").astype(np.float32) / PCM16_SCALE
        yield Recording({"file": probe.path.name, "source": probe.source, "group": probe.group},
                        classes.index(probe.label), [extract_windows(samples)])


def read_weak_training(data, prepared, splits, classes):
    """Use folder labels at low weight after an exact PCM overlap screen."""
    audit = data / "source_audit"
    catalog = json.loads((audit / "kaggle-idle-screening.json").read_text(encoding="utf-8"))
    known_pcm = [(np.fromfile(contained_path(prepared, row["prepared_path"]), "<f4") * PCM16_SCALE)
                 .astype("<i2").tobytes() for rows in splits.values() for row, _, _ in rows]
    rows = []
    seen = set()
    skipped = Counter()
    for row in catalog["files"]:
        folder = row["dataset_label"]
        path = audit / "kaggle-idle-wavs" / folder / Path(row["file"]).name
        samples = wav_samples(path)
        pcm = (samples * PCM16_SCALE).astype("<i2")
        digest = hashlib.sha256(pcm.tobytes()).hexdigest()
        if digest != row["pcm_sha256"]:
            raise ValueError(f"WAV checksum changed: {path}")
        if digest in seen:
            skipped["duplicate"] += 1
            continue
        seen.add(digest)
        parts = anchors(pcm)
        if any(contains_aligned(original, part) for original in known_pcm for part in parts):
            skipped["exact_overlap"] += 1
            continue
        windows = extract_windows(samples)
        if windows is None:
            skipped["quality"] += 1
            continue
        rows.append(Recording({"file": path.name}, classes.index(KAGGLE_CLASSES[folder]), [windows]))
    return training_arrays(rows), {"used": dict(Counter(classes[row.label] for row in rows)), "skipped": dict(skipped)}


def summarize_external(rows, predicted, class_count):
    summary = {}
    for row, category in zip(rows, predicted[:, 0]):
        key = f'{row.row["source"]}:{row.label}'
        counts = summary.setdefault(key, Counter())
        counts["total"] += 1
        counts["correct"] += int(category == row.label)
        counts["rejected"] += int(category == class_count)
        counts["wrong"] += int(category < class_count and category != row.label)
    return dict(sorted(summary.items()))


def count_rejections(model, unknown, threshold, class_count):
    predicted, _ = decisions(model, unknown, threshold)
    return int(np.sum(predicted[:, 0] == class_count))


def compare_validation(model, validation, unknown, classes):
    best = None
    for threshold in (0.40, 0.50, 0.60, 0.70, 0.75, 0.80):
        predicted, _ = decisions(model, validation, threshold)
        score = evaluate(predicted, validation, classes)
        if min(score[key]["coverage"] for key in ("original", "perturbed")) < 0.90:
            continue
        rejected = count_rejections(model, unknown, threshold, len(classes))
        objective = (0.35 * score["original"]["macro"]["f1"] + 0.55 * score["perturbed"]["macro"]["f1"]
                     + 0.10 * rejected / len(unknown))
        if best is None or objective > best["objective"]:
            best = {"threshold": threshold, "objective": objective, "known": score, "knock_rejections": rejected}
    return best


def compare_demo(model, folder, threshold, classes):
    reference = json.loads((folder / "demo_reference.json").read_text(encoding="utf-8"))
    rows = []
    for case in reference:
        with wave.open(str(folder / case["wav"]), "rb") as wav:
            samples = np.frombuffer(wav.readframes(wav.getnframes()), "<i2").astype(np.float32) / PCM16_SCALE
        rows.append(Recording(case, classes.index(case["class_id"]), [extract_windows(samples)]))
    decisions_, _ = decisions(model, rows, threshold)
    misses = [row.row["wav"] for row, decision in zip(rows, decisions_[:, 0]) if row.label != decision]
    return {"total": len(rows), "correct": len(rows) - len(misses), "misses": misses}


def export_metadata(output, dataset, splits):
    features = output / "test_features.npy"
    np.save(features, np.stack([vector for _, vector, _ in splits["test"]]), allow_pickle=False)
    return {
        "run_id": output.name,
        "model_version": RELIABILITY_MODEL_VERSION,
        "source": {"original": dataset["source"], "additional": "https://www.kaggle.com/datasets/malakragaie/car-diagnostics-dataset"},
        "independent_by_vehicle": dataset["integrity"]["independent_by_vehicle"],
        "split_counts": {name: dict(Counter(row["class_id"] for row, _, _ in rows)) for name, rows in splits.items()},
        "checkpoint_sha256": hashlib.sha256((output / "model.pt").read_bytes()).hexdigest(),
        "test_features_sha256": hashlib.sha256(features.read_bytes()).hexdigest(),
    }


def experiment(data, output, with_weak_labels=False):
    torch.set_num_threads(1)
    torch.use_deterministic_algorithms(True)
    prepared = data / "fault_expansion_v1/six_class_prepared"
    baseline_dir = data / BASELINE_DIR
    dataset, splits = load_dataset(prepared)
    baseline_path = baseline_dir / "model.pt"
    baseline, config = load_model(baseline_path)
    classes = tuple(dataset["classes"])
    if classes != tuple(config["classes"]):
        raise ValueError("the dataset and baseline class orders differ")
    unknown = read_unknown(data)
    train = training_arrays(prepare(prepared, splits["train"], SEED, VARIANTS))
    validation = prepare(prepared, splits["validation"], SEED + 1, VARIANTS)
    outliers, _ = training_arrays(unknown["train"])
    print("Prepared training and validation windows.", flush=True)
    if with_weak_labels:
        extra, weak_details = read_weak_training(data, prepared, splits, classes)
        print("Additional training audio:", weak_details, flush=True)
    else:
        extra, weak_details = None, None
    candidates = []
    for name, hidden, power, exposure, extra_weight in (WEAK_RECIPES if with_weak_labels else RECIPES):
        for epoch, model in fit(baseline, train, outliers, hidden, power, exposure, classes, extra, extra_weight):
            selection = compare_validation(model, validation, unknown["validation"], classes)
            if selection is not None:
                candidates.append((model, {"recipe": name, "hidden": hidden or config["hidden"],
                                           "epoch": epoch, "class_power": power, "exposure": exposure,
                                           "extra_weight": extra_weight} | selection))
        print(f"Trained {name}.", flush=True)
    if not candidates:
        raise ValueError("no candidate met the minimum known coverage")
    model, chosen = max(candidates, key=lambda result: result[1]["objective"])
    recalibrated = compare_validation(baseline, validation, unknown["validation"], classes)
    print("Selected by validation:", chosen["recipe"], chosen["epoch"], chosen["threshold"], flush=True)

    test = prepare(prepared, splits["test"], SEED + 2, VARIANTS)
    external = list(read_external(data, classes, with_weak_labels))
    results = {}
    evaluated = [("baseline", baseline, config["threshold"]), ("retrained", model, chosen["threshold"])]
    if recalibrated is not None:
        evaluated.append(("baseline_recalibrated", baseline, recalibrated["threshold"]))
    for name, candidate, threshold in evaluated:
        predicted, _ = decisions(candidate, test, threshold)
        outside, _ = decisions(candidate, external, threshold)
        results[name] = {
            "threshold": threshold, "test": evaluate(predicted, test, classes),
            "external": summarize_external(external, outside, len(classes)),
            "knock_rejections": count_rejections(candidate, unknown["test"], threshold, len(classes)),
            "demo": compare_demo(candidate, baseline_dir / "android_demo_fixtures", threshold, classes),
        }

    output.mkdir(parents=True, exist_ok=False)
    torch.save(config | {"hidden": chosen["hidden"], "threshold": chosen["threshold"],
                         "state_dict": model.state_dict()}, output / "model.pt")
    report = {
        "classes": classes, "variants_per_recording": VARIANTS, "seed": SEED,
        "baseline_sha256": hashlib.sha256(baseline_path.read_bytes()).hexdigest(),
        "dataset_sha256": hashlib.sha256((prepared / "report.json").read_bytes()).hexdigest(),
        "weak_training": weak_details,
        "knock_counts": {name: len(rows) for name, rows in unknown.items()},
        "candidates": [record for _, record in candidates],
        "chosen": chosen, "recalibrated_validation": recalibrated, "results": results,
    }
    if with_weak_labels:
        report.update(export_metadata(output, dataset, splits))
    (output / "evaluation.json").write_text(json.dumps(report, indent=2) + "\n", encoding="utf-8")
    for name, result in results.items():
        print(name, "F1 original / perturbed", *(round(result["test"][key]["macro"]["f1"], 3)
              for key in ("original", "perturbed")), "knock rejections", result["knock_rejections"],
              "demo", result["demo"]["correct"], "/", result["demo"]["total"])


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("data", type=Path)
    parser.add_argument("output", type=Path)
    parser.add_argument("--with-weak-labels", action="store_true")
    args = parser.parse_args()
    if args.output.exists():
        parser.error("choose a new run directory")
    experiment(args.data, args.output, args.with_weak_labels)
