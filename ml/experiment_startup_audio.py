"""Fit an exploratory startup-mode classifier on the audited Kaggle recording groups."""

import argparse
import hashlib
import json
import tempfile
from collections import Counter, defaultdict
from pathlib import Path, PurePosixPath
from random import Random

import numpy as np
import torch

from ml.audio_model import FRONTEND, InsufficientAudio, wav_features
from ml.signals import contained_path
from ml.train_audio_model import (
    SEED, apply_threshold, fit, metrics, scores_and_indices, tensors, validation_threshold,
)


CLASSES = ("normal_engine_startup", "bad_ignition", "dead_battery")
SPLITS = ("train", "validation", "test")


def load_splits(root: Path, group_file: Path) -> tuple[dict, list[str]]:
    source = json.loads(group_file.read_text(encoding="utf-8"))
    eligible = defaultdict(list)
    observed = set()
    rejected = []
    wav_hashes = set()
    for group in source["groups"]:
        files = [PurePosixPath(name) for name in sorted(group)]
        labels = {file.parent.name for file in files}
        if len(labels) != 1 or labels.pop() not in CLASSES:
            raise ValueError(f"group has invalid or conflicting labels: {group}")
        label = files[0].parent.name
        rows = []
        for file in files:
            relative = f"{label}/{file.name}"
            if relative in observed:
                raise ValueError(f"repeated file in group index: {relative}")
            observed.add(relative)
            path = contained_path(root, relative)
            signature = hashlib.sha256(path.read_bytes()).hexdigest()
            if signature in wav_hashes:
                raise ValueError(f"identical WAV in the grouped inventory: {relative}")
            wav_hashes.add(signature)
            try:
                features = wav_features(path)
            except InsufficientAudio:
                rejected.append(relative)
                continue
            rows.append((relative, features, CLASSES.index(label)))
        if rows:
            # Keep one representative per observed group so repeat crops do not dominate.
            eligible[label].append((files[0].name, rows[0]))
    if len(observed) != 180:
        raise ValueError("the input must contain all 180 audited startup files")

    splits = {name: [] for name in SPLITS}
    for label in CLASSES:
        groups = sorted(eligible[label])
        if len(groups) < 3:
            raise ValueError(f"not enough observed groups for {label}")
        Random(SEED).shuffle(groups)
        portion = max(1, round(0.15 * len(groups)))
        for split, subset in zip(SPLITS, (groups[2 * portion:], groups[:portion], groups[portion:2 * portion])):
            splits[split].extend(row for _, row in subset)
    return splits, rejected


def run(root: Path, group_file: Path, output: Path) -> dict:
    if output.exists():
        raise FileExistsError(f"choose a new run directory: {output}")
    torch.set_num_threads(1)
    torch.use_deterministic_algorithms(True)
    splits, rejected = load_splits(root, group_file)
    x, y = tensors(splits["train"])
    xv, yv = tensors(splits["validation"])
    candidates = [fit(hidden, x, y, xv, yv, CLASSES) for hidden in (0, 32)]
    model, selected = max(candidates, key=lambda it: (it[1]["validation"]["macro"]["f1"], -it[1]["hidden"]))
    scores, indices = scores_and_indices(model, xv)
    cutoff = validation_threshold(yv.numpy(), scores, indices)
    xt, yt = tensors(splits["test"])
    scores, indices = scores_and_indices(model, xt)
    decisions = apply_threshold(scores, indices, cutoff, len(CLASSES))
    summary = {
        "use": "exploratory_public_folder_labels",
        "independent_by_vehicle": None,
        "groups_sha256": hashlib.sha256(group_file.read_bytes()).hexdigest(),
        "classes": CLASSES,
        "split_counts": {split: dict(Counter(CLASSES[row[2]] for row in rows)) for split, rows in splits.items()},
        "split_files": {split: [name for name, _, _ in rows] for split, rows in splits.items()},
        "quality_refusals_before_split": rejected,
        "candidates": [info for _, info in candidates],
        "chosen_hidden": selected["hidden"],
        "threshold": cutoff,
        "held_out_test": metrics(yt.numpy(), decisions, CLASSES),
    }
    output.parent.mkdir(exist_ok=True, parents=True)
    with tempfile.TemporaryDirectory(dir=output.parent) as temp:
        staging = Path(temp) / "run"
        staging.mkdir()
        torch.save({"classes": list(CLASSES), "frontend": FRONTEND, "hidden": selected["hidden"],
                    "threshold": cutoff, "state_dict": model.state_dict()}, staging / "model.pt")
        (staging / "evaluation.json").write_text(json.dumps(summary, indent=2) + "\n", encoding="utf-8")
        staging.rename(output)
    return summary


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    for argument in ("wavs", "groups", "output"):
        parser.add_argument(argument, type=Path)
    args = parser.parse_args()
    report = run(args.wavs, args.groups, args.output)
    print(json.dumps({key: report[key] for key in ("split_counts", "threshold", "held_out_test")}, indent=2))


if __name__ == "__main__":
    main()
