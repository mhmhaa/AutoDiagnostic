"""Fit and evaluate an exploratory classifier on prepared acoustic splits."""

import argparse
import csv
import hashlib
import json
import platform
import tempfile
from copy import deepcopy
from datetime import datetime, timezone
from pathlib import Path
from time import perf_counter_ns

import numpy as np
import torch
from torch import nn

from ml.audio_model import AcousticClassifier, FRONTEND, RATE, WINDOW, audio_features
from ml.signals import PCM16_SCALE, contained_path


SPLITS = ("train", "validation", "test")
CLASSES = ("healthy", "misfire")
SEED = 42
EPOCHS = 100
BATCH_SIZE = 16
LEARNING_RATE = 0.003
WEIGHT_DECAY = 0.001
HIDDEN_SIZES = (0, 32)
BENCHMARK_RUNS = 500


def load_dataset(directory: Path) -> tuple[dict, dict]:
    dataset = json.loads((directory / "report.json").read_text(encoding="utf-8"))
    classes = tuple(dataset["classes"])
    if (dataset["schema_version"], dataset["status"], dataset["use"], dataset["sample_rate_hz"]) != (
        "1.0", "prepared", "exploratory_audio_only", RATE
    ) or len(classes) < 2 or any(not isinstance(c, str) or not c or c == "unknown" for c in classes):
        raise ValueError("expected a prepared acoustic dataset with at least two classes")
    if len(set(classes)) != len(classes):
        raise ValueError("duplicate class IDs in the dataset")

    splits = {name: [] for name in SPLITS}
    fingerprints = {}
    paths = set()
    for row in dataset["clips"]:
        split, class_id = row["split"], row["class_id"]
        if split not in splits or class_id not in classes:
            raise ValueError(f"unsupported split or class: {split}/{class_id}")
        audio = row["audio"]
        path = contained_path(directory, row["prepared_path"])
        if path in paths or path.stat().st_size != 4 * audio["sample_count"]:
            raise ValueError(f"repeated file or unexpected file size: {path}")
        paths.add(path)
        samples = np.fromfile(path, dtype="<f4")
        if audio["sample_rate_hz"] != RATE or samples.size < WINDOW or not np.isfinite(samples).all():
            raise ValueError(f"invalid sample rate, length or values: {path}")
        scaled = samples * PCM16_SCALE
        if scaled.min() < -PCM16_SCALE or scaled.max() >= PCM16_SCALE or np.any(scaled != np.rint(scaled)):
            raise ValueError(f"expected losslessly converted PCM16 samples: {path}")
        pcm = scaled.astype("<i2")
        pcm_hash = hashlib.sha256(pcm.tobytes()).hexdigest()
        if pcm_hash != audio["sha256"]:
            raise ValueError(f"PCM checksum mismatch: {path}")
        start = (len(samples) - WINDOW) // 2
        window = slice(start, start + WINDOW)
        center_hash = hashlib.sha256(pcm[window].tobytes()).hexdigest()
        keys = {
            "group": row["group"], "recording": row["source_recording"], "source": row["source_sha256"],
            "pcm": pcm_hash, "center_pcm": center_hash, "vehicle": row.get("vehicle_id"),
        }
        for kind, value in keys.items():
            if value and fingerprints.setdefault((kind, value), split) != split:
                raise ValueError(f"cross-split overlap in {kind}: {value}")
        splits[split].append((row, audio_features(samples[window]), classes.index(class_id)))

    for name, rows in splits.items():
        if {item[2] for item in rows} != set(range(len(classes))):
            raise ValueError(f"missing class in {name}")
    return dataset, splits


def tensors(rows: list) -> tuple[torch.Tensor, torch.Tensor]:
    return torch.from_numpy(np.stack([row[1] for row in rows])), torch.tensor([row[2] for row in rows])


def metrics(actual: np.ndarray, predicted: np.ndarray, classes: tuple[str, ...] = CLASSES) -> dict:
    labels = (*classes, "unknown")
    matrix = np.zeros((len(classes), len(labels)), dtype=int)
    np.add.at(matrix, (actual, predicted), 1)
    per_class = {}
    for index, name in enumerate(classes):
        hits = int(matrix[index, index])
        selected = int(matrix[:, index].sum())
        support = int(matrix[index].sum())
        precision = hits / selected if selected else 0.0
        recall = hits / support if support else 0.0
        f1 = 2 * precision * recall / (precision + recall) if precision + recall else 0.0
        per_class[name] = {"precision": precision, "recall": recall, "f1": f1, "support": support}
    accepted = int(matrix[:, :len(classes)].sum())
    correct = int(matrix.trace())
    return {
        "by_class": per_class,
        "macro": {key: sum(m[key] for m in per_class.values()) / len(classes)
                  for key in ("precision", "recall", "f1")},
        "accuracy_counting_unknown_as_incorrect": correct / len(actual),
        "coverage": accepted / len(actual),
        "accuracy_on_accepted_only": correct / accepted if accepted else None,
        "unknown_count": len(actual) - accepted,
        "confusion_matrix": {"actual": list(classes), "predicted": list(labels), "counts": matrix.tolist()},
    }


def apply_threshold(scores: np.ndarray, indices: np.ndarray, threshold: float,
                    class_count: int = len(CLASSES)) -> np.ndarray:
    return np.where(scores >= threshold, indices, class_count)


def validation_threshold(actual: np.ndarray, scores: np.ndarray, indices: np.ndarray) -> float:
    unique = np.unique(scores.astype(np.float64))
    candidates = [0.0, *((unique[:-1] + unique[1:]) / 2), 1.01]

    def cost(threshold: float) -> tuple[int, int]:
        accepts = scores >= threshold
        rejects = int((~accepts).sum())
        mistakes = int(((indices != actual) & accepts).sum())
        return 2 * mistakes + rejects, rejects

    return float(min(candidates, key=cost))


@torch.inference_mode()
def scores_and_indices(model: AcousticClassifier, x: torch.Tensor) -> tuple[np.ndarray, np.ndarray]:
    scores, indices = model(x).softmax(dim=1).max(dim=1)
    return scores.numpy(), indices.numpy()


def fit(hidden: int, x: torch.Tensor, y: torch.Tensor, valid_x: torch.Tensor,
        valid_y: torch.Tensor, classes: tuple[str, ...],
        *, outlier_x: torch.Tensor | None = None, outlier_weight: float = 0.0,
        class_weights: torch.Tensor | None = None) -> tuple[AcousticClassifier, dict]:
    torch.manual_seed(SEED)
    model = AcousticClassifier(x.mean(0), x.std(0, unbiased=False).clamp_min(1e-6), hidden, len(classes))
    optimizer = torch.optim.AdamW(model.parameters(), lr=LEARNING_RATE, weight_decay=WEIGHT_DECAY)
    loss = nn.CrossEntropyLoss()
    training_loss_fn = nn.CrossEntropyLoss(weight=class_weights)
    best_loss = float("inf")
    for epoch in range(1, EPOCHS + 1):
        model.train()
        for batch in torch.randperm(len(x)).split(BATCH_SIZE):
            optimizer.zero_grad()
            training_loss = training_loss_fn(model(x[batch]), y[batch])
            if outlier_x is not None:
                indices = torch.randint(len(outlier_x), (len(batch),))
                log_probabilities = model(outlier_x[indices]).log_softmax(dim=1)
                training_loss = training_loss - outlier_weight * log_probabilities.mean()
            training_loss.backward()
            optimizer.step()
        model.eval()
        with torch.inference_mode():
            valid_loss = float(loss(model(valid_x), valid_y))
        if valid_loss < best_loss:
            best_loss, best_epoch, best_state = valid_loss, epoch, deepcopy(model.state_dict())
    model.load_state_dict(best_state)
    _, indices = scores_and_indices(model, valid_x)
    return model, {"hidden": hidden, "best_epoch": best_epoch, "validation_loss": best_loss,
                   "validation": metrics(valid_y.numpy(), indices, classes)}


@torch.inference_mode()
def benchmark(model: AcousticClassifier, x: torch.Tensor) -> dict:
    for _ in range(30):
        model(x)
    times = []
    for _ in range(BENCHMARK_RUNS):
        start = perf_counter_ns()
        model(x)
        times.append((perf_counter_ns() - start) / 1e6)
    return {"scope": "desktop PyTorch CPU, one feature vector, excludes audio frontend",
            "threads": 1, "runs": BENCHMARK_RUNS, "median_ms": float(np.median(times)),
            "p95_ms": float(np.percentile(times, 95))}


def save_results(directory: Path, model: AcousticClassifier, report: dict, test_rows: list,
                 test_x: torch.Tensor, indices: np.ndarray, scores: np.ndarray, predicted: np.ndarray) -> None:
    classes = report["classes"]
    directory.parent.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(dir=directory.parent) as staging:
        output = Path(staging) / "run"
        output.mkdir()
        checkpoint = output / "model.pt"
        torch.save({"classes": classes, "frontend": FRONTEND, "hidden": report["hidden"],
                    "threshold": report["threshold"], "state_dict": model.state_dict()}, checkpoint)
        report["checkpoint_bytes"] = checkpoint.stat().st_size
        report["checkpoint_sha256"] = hashlib.sha256(checkpoint.read_bytes()).hexdigest()
        features_path = output / "test_features.npy"
        np.save(features_path, test_x.numpy(), allow_pickle=False)
        report["test_features_sha256"] = hashlib.sha256(features_path.read_bytes()).hexdigest()
        (output / "evaluation.json").write_text(json.dumps(report, indent=2) + "\n", encoding="utf-8")
        for filename, result in report["held_out_test"].items():
            matrix = result["confusion_matrix"]
            with (output / f"confusion_{filename}.csv").open("w", newline="", encoding="utf-8") as handle:
                writer = csv.writer(handle)
                writer.writerow(["actual/predicted", *matrix["predicted"]])
                for label, counts in zip(matrix["actual"], matrix["counts"]):
                    writer.writerow([label, *counts])
        with (output / "test_predictions.csv").open("w", newline="", encoding="utf-8") as handle:
            writer = csv.writer(handle)
            writer.writerow(["source_recording", "actual", "argmax_class", "confidence", "decision"])
            for (row, _, _), index, score, label in zip(test_rows, indices, scores, predicted):
                writer.writerow([row["source_recording"], row["class_id"], classes[index],
                                 float(score), (*classes, "unknown")[label]])
        output.rename(directory)


def train(data: Path, output: Path, *, compare_class_weights: bool = False) -> dict:
    if output.exists():
        raise FileExistsError(f"choose a new run directory: {output}")
    torch.set_num_threads(1)
    torch.use_deterministic_algorithms(True)
    dataset, splits = load_dataset(data)
    classes = tuple(dataset["classes"])
    x, y = tensors(splits["train"])
    valid_x, valid_y = tensors(splits["validation"])
    weight_options = [None]
    if compare_class_weights:
        weight_options.append(y.bincount(minlength=len(classes)).float().rsqrt())
    choices = []
    for weights in weight_options:
        for hidden in HIDDEN_SIZES:
            model, candidate = fit(hidden, x, y, valid_x, valid_y, classes, class_weights=weights)
            if compare_class_weights:
                candidate["class_weights"] = weights.tolist() if weights is not None else None
            choices.append((model, candidate))
    model, chosen = max(choices, key=lambda item: (item[1]["validation"]["macro"]["f1"], -item[1]["hidden"]))
    valid_scores, valid_indices = scores_and_indices(model, valid_x)
    threshold = validation_threshold(valid_y.numpy(), valid_scores, valid_indices)

    # Test data have no influence on the weights, architecture, scaling or cutoff.
    test_x, test_y = tensors(splits["test"])
    scores, indices = scores_and_indices(model, test_x)
    predicted = apply_threshold(scores, indices, threshold, len(classes))
    valid_predicted = apply_threshold(valid_scores, valid_indices, threshold, len(classes))
    report = {
        "run_id": output.name,
        "created_utc": datetime.now(timezone.utc).isoformat(),
        "source": dataset["source"],
        "dataset_report_sha256": hashlib.sha256((data / "report.json").read_bytes()).hexdigest(),
        "runtime": {"python": platform.python_version(), "torch": str(torch.__version__), "numpy": np.__version__},
        "source_code_sha256": {name: hashlib.sha256(Path(__file__).with_name(name).read_bytes()).hexdigest()
                               for name in ("audio_model.py", "train_audio_model.py", "signals.py")},
        "independent_by_vehicle": dataset["integrity"]["independent_by_vehicle"],
        "split_counts": {name: {c: sum(row[0]["class_id"] == c for row in rows) for c in classes}
                         for name, rows in splits.items()},
        "classes": list(classes),
        "frontend": FRONTEND,
        "hyperparameters": {"optimizer": "AdamW", "seed": SEED, "epochs": EPOCHS, "batch_size": BATCH_SIZE,
                            "learning_rate": LEARNING_RATE, "weight_decay": WEIGHT_DECAY},
        "candidates": [record for _, record in choices],
        "selection_rule": "lowest validation cross-entropy epoch, then highest validation macro F1 across candidates",
        "hidden": chosen["hidden"],
        "parameters": sum(p.numel() for p in model.parameters()),
        "threshold": threshold,
        "threshold_rule": "validation only: minimize 2*wrong_accepted + rejected; ties retain more examples",
        "validation_after_rejection": metrics(valid_y.numpy(), valid_predicted, classes),
        "held_out_test": {"argmax": metrics(test_y.numpy(), indices, classes),
                          "with_rejection": metrics(test_y.numpy(), predicted, classes)},
        "benchmark": benchmark(model, test_x[:1]),
    }
    if compare_class_weights:
        report["selected_class_weights"] = chosen["class_weights"]
    save_results(output, model, report, splits["test"], test_x, indices, scores, predicted)
    return report


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("data", type=Path)
    parser.add_argument("output", type=Path)
    args = parser.parse_args()
    report = train(args.data, args.output)
    print(json.dumps({key: report[key] for key in ("run_id", "hidden", "threshold", "held_out_test")}, indent=2))


if __name__ == "__main__":
    main()
