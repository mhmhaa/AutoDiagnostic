"""Evaluate an engine-rhythm cue on the existing recording-level splits."""

import argparse
import json
from pathlib import Path

import numpy as np


RATE = 16_000
WINDOW = 2 * RATE
MAX_WINDOWS = 12
FRAMES = 400
TAPER = np.hanning(FRAMES)


def rhythm_score(samples):
    if samples.size < WINDOW:
        return None
    last_start = samples.size - WINDOW
    count = min(MAX_WINDOWS, (last_start + WINDOW - 1) // WINDOW + 1)
    scores = []
    for index in range(count):
        start = last_start * index // max(1, count - 1)
        audio = samples[start:start + WINDOW].astype(np.float64)
        if audio.std() < 0.005 or ((audio <= -1) | (audio >= 32767 / 32768)).mean() >= 0.01:
            continue
        envelope = np.sqrt(np.mean(np.diff(audio, prepend=audio[0]).reshape(FRAMES, -1) ** 2, axis=1))
        power = np.abs(np.fft.rfft((envelope - envelope.mean()) * TAPER)) ** 2
        total = power[1:].sum()
        if total > 0:
            bins = np.arange(10, 21)
            scores.append(float(np.sqrt(power[bins] * power[4 * bins]).max() / total))
        else:
            scores.append(0.0)
    return float(np.mean(scores)) if scores else None


def counts(rows, threshold):
    tp = fp = fn = tn = 0
    for label, score in rows:
        flagged = score is not None and threshold is not None and score >= threshold
        if label == "misfire":
            tp += flagged
            fn += not flagged
        else:
            fp += flagged
            tn += not flagged
    return dict(tp=tp, fp=fp, fn=fn, tn=tn, unavailable=sum(score is None for _, score in rows),
                precision=tp / (tp + fp) if tp + fp else None,
                recall=tp / (tp + fn) if tp + fn else None)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("prepared", type=Path)
    parser.add_argument("--output", type=Path)
    args = parser.parse_args()
    report = json.loads((args.prepared / "report.json").read_text(encoding="utf-8"))
    splits = {split: [(row["class_id"], rhythm_score(np.fromfile(
        args.prepared / row["prepared_path"], dtype="<f4"))) for row in report["clips"] if row["split"] == split]
        for split in ("validation", "test")}
    if any(not rows for rows in splits.values()):
        raise ValueError("Both validation and test recordings are required")
    candidates = sorted({score for _, score in splits["validation"] if score is not None})
    trials = [(cut, counts(splits["validation"], cut)) for cut in candidates]
    accepted = [(cut, result) for cut, result in trials if result["tp"] >= 3 and result["precision"] >= 0.8]
    best = max(trials, key=lambda trial: (trial[1]["tp"] / (trial[1]["tp"] + trial[1]["fp"] + trial[1]["fn"]),
                                          trial[1]["tp"]))
    threshold = max(accepted, key=lambda trial: (trial[1]["tp"], -trial[1]["fp"]))[0] if accepted else None
    results = {
        "threshold": threshold,
        "validation": counts(splits["validation"], threshold),
        "test": counts(splits["test"], threshold),
        "exploratory_cut": best[0],
        "exploratory_validation": best[1],
        "exploratory_test": counts(splits["test"], best[0]),
    }
    rendered = json.dumps(results, indent=2)
    print(rendered)
    if args.output:
        args.output.write_text(rendered + "\n", encoding="utf-8")


if __name__ == "__main__":
    main()
