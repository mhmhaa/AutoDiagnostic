"""Compare additional correct predictions at comparable refusal rates."""

import argparse
import json
from copy import deepcopy
from pathlib import Path

import numpy as np
import torch

from ml.audio_model import FEATURES, load_model
from ml.experiment_fault_reliability import (
    BASELINE_DIR, SEED, VARIANTS, compare_demo, read_external, summarize_external,
)
from ml.train_audio_model import load_dataset
from ml.train_playback_audio import decisions, evaluate, prepare


THRESHOLDS = (0.0, 0.35, 0.40, 0.45, 0.50)
EPOCHS = (5, 15, 30)


def blend(first, second, weight):
    a = first.state_dict()
    b = second.state_dict()
    if len(first.layers) != 1 or len(second.layers) != 1 or not all(
        torch.equal(a[key], b[key]) for key in ("mean", "scale")
    ):
        raise ValueError("the two linear models must share their normalization")
    combined = deepcopy(first)
    combined.load_state_dict({key: value.lerp(b[key], weight) for key, value in a.items()})
    return combined


def train_on_sessions(baseline, training):
    cases = [(windows, row.label) for row in training for windows in row.windows if windows is not None]
    vectors = torch.zeros(len(cases), 3, FEATURES)
    mask = torch.zeros(len(cases), 3)
    y = torch.tensor([label for _, label in cases])
    for index, (windows, _) in enumerate(cases):
        size = len(windows)
        vectors[index, :size] = torch.from_numpy(windows)
        mask[index, :size] = 1
    torch.manual_seed(SEED)
    model = deepcopy(baseline)
    optimizer = torch.optim.AdamW(model.parameters(), lr=0.001)
    for epoch in range(1, max(EPOCHS) + 1):
        model.train()
        for batch in torch.randperm(len(cases)).split(128):
            optimizer.zero_grad()
            probabilities = model(vectors[batch]).softmax(dim=-1)
            per_window = probabilities.gather(2, y[batch, None, None].expand(-1, 3, 1)).squeeze(2)
            per_session = (per_window * mask[batch]).sum(1) / mask[batch].sum(1)
            loss = -per_session.clamp_min(1e-8).log().mean()
            loss.backward()
            optimizer.step()
        if epoch in EPOCHS:
            yield f"session_epoch_{epoch}", deepcopy(model).eval()


def measure(model, rows, threshold, classes):
    predictions, _ = decisions(model, rows, threshold)
    stats = evaluate(predictions, rows, classes)
    for key in ("original", "perturbed"):
        counts = stats[key]["confusion_matrix"]["counts"]
        stats[key]["correct"] = sum(row[index] for index, row in enumerate(counts))
        stats[key]["total"] = sum(map(sum, counts))
        stats[key]["wrong"] = stats[key]["total"] - stats[key]["correct"] - stats[key]["unknown_count"]
    return stats


def choose_on_validation(models, rows, baseline_threshold, classes):
    control = measure(models["3.1"], rows, baseline_threshold, classes)
    candidates = []
    for name, model in models.items():
        for threshold in THRESHOLDS[1:]:
            stats = measure(model, rows, threshold, classes)
            originals, variants = stats["original"], stats["perturbed"]
            minimum_originals = control["original"]["coverage"]
            minimum_variants = control["perturbed"]["coverage"]
            if originals["coverage"] < minimum_originals or variants["coverage"] < minimum_variants:
                continue
            objective = 0.4 * originals["accuracy_counting_unknown_as_incorrect"] + (
                0.6 * variants["accuracy_counting_unknown_as_incorrect"]
            )
            candidates.append({"name": name, "threshold": threshold, "objective": objective, "validation": stats})
    best = max(candidates, key=lambda row: (
        row["objective"], not row["name"].startswith("session_"), row["threshold"],
    ))
    return best, candidates


def experiment(data, output):
    torch.set_num_threads(1)
    torch.use_deterministic_algorithms(True)
    prepared = data / "fault_expansion_v1/six_class_prepared"
    dataset, splits = load_dataset(prepared)
    classes = tuple(dataset["classes"])
    baseline_dir = data / BASELINE_DIR
    baseline, old = load_model(baseline_dir / "model.pt")
    challenger, current = load_model(data / "fault_reliability_weak_v1/model.pt")
    if classes != tuple(old["classes"]) or classes != tuple(current["classes"]):
        raise ValueError("the dataset and checkpoint class orders differ")
    models = {"3.1": baseline, "3.2": challenger}
    models.update({f"blend_{weight:.2f}": blend(baseline, challenger, weight) for weight in (0.25, 0.5, 0.75)})
    training = prepare(prepared, splits["train"], SEED, VARIANTS)
    models.update(train_on_sessions(baseline, training))
    validation = prepare(prepared, splits["validation"], SEED + 1, VARIANTS)
    chosen, candidates = choose_on_validation(models, validation, old["threshold"], classes)
    model = models[chosen["name"]]
    print("Selected on validation:", chosen["name"], chosen["threshold"], flush=True)

    tests = {
        "same_perturbations": prepare(prepared, splits["test"], SEED + 2, VARIANTS),
        "new_perturbations": prepare(prepared, splits["test"], SEED + 40, VARIANTS),
    }
    external = list(read_external(data, classes, exclude_kaggle=True))
    checks = [
        ("3.1_as_shipped", baseline, old["threshold"]),
        ("3.2_as_shipped", challenger, current["threshold"]),
        ("3.1_argmax", baseline, 0.0),
        ("3.2_argmax", challenger, 0.0),
        ("3.2_at_3.1_threshold", challenger, old["threshold"]),
        ("selected_by_correct_answers", model, chosen["threshold"]),
    ]
    results = {}
    for name, candidate, threshold in checks:
        predictions, _ = decisions(candidate, external, threshold)
        results[name] = {
            "threshold": threshold,
            "test": {key: measure(candidate, rows, threshold, classes) for key, rows in tests.items()},
            "external": summarize_external(external, predictions, len(classes)),
            "demo": compare_demo(candidate, baseline_dir / "android_demo_fixtures", threshold, classes),
        }
        for run, stats in results[name]["test"].items():
            counts = [stats["perturbed"][key] for key in ("correct", "wrong", "unknown_count")]
            print(name, run, *counts, flush=True)

    output.mkdir(parents=True, exist_ok=False)
    torch.save(old | {"threshold": chosen["threshold"], "state_dict": model.state_dict()}, output / "model.pt")
    report = {"selection": chosen, "validation_candidates": candidates, "results": results}
    (output / "evaluation.json").write_text(json.dumps(report, indent=2) + "\n", encoding="utf-8")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("data", type=Path)
    parser.add_argument("output", type=Path)
    args = parser.parse_args()
    if args.output.exists():
        parser.error("choose a new run directory")
    experiment(args.data, args.output)
