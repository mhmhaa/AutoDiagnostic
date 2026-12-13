"""Fine-tune the six-class pilot for demonstrating known recordings via playback."""

import argparse
import hashlib
import json
import tempfile
import wave
from copy import deepcopy
from dataclasses import dataclass
from pathlib import Path
from zipfile import ZIP_DEFLATED, ZipFile

import numpy as np
import torch
from torch import nn

from ml.audio_model import FRONTEND, MIN_CENTERED_RMS, RATE, WINDOW, InsufficientAudio, audio_features, load_model
from ml.prepare_android_parity import write_prepared_wav
from ml.signals import PCM16_SCALE, contained_path
from ml.train_audio_model import load_dataset, metrics


MODEL_VERSION = "3.1-playback-pilot"
SEED = 617
TRAIN_VARIANTS = 24
STRESS_VARIANTS = 25  # Original, three clean crops, and 21 simulated re-recordings.
CHECKPOINT_EPOCHS = (20, 45, 90)
LEARNING_RATE = 0.0015
THRESHOLD = 0.40
DEMO_MAX_RMS = 0.15
LABELS = {
    "healthy": "Штатная работа",
    "misfire": "Пропуски воспламенения",
    "tappet_issue": "Проблема с клапанными толкателями",
    "belt_issue": "Проблема с приводным ремнём",
    "intake_air_leak": "Подсос воздуха во впуске",
    "exhaust_leak": "Утечка выхлопа",
}


@dataclass
class Recording:
    row: dict
    label: int
    windows: list[np.ndarray | None]


def simulate(samples: np.ndarray, index: int, rng: np.random.Generator) -> np.ndarray:
    available = len(samples) - WINDOW
    if index == 0:
        return samples
    if index < 4:
        # A few milliseconds at the ends, a late start, and an early stop.
        trim_left, trim_right = ((0.011, 0.023), (1.0, 0.0), (0.0, 2.0))[index - 1]
        start = min(int(trim_left * RATE), available)
        stop = max(start + WINDOW, len(samples) - int(trim_right * RATE))
        return samples[start:stop]

    # Keep a contiguous excerpt between 1.25 seconds and the full recording.
    minimum = min(len(samples), int(1.25 * RATE))
    count = int(rng.integers(minimum, len(samples) + 1))
    start = int(rng.integers(len(samples) - count + 1))
    signal = samples[start:start + count].astype(np.float64)

    # Independent low/high shelf gains approximate speaker and microphone coloration.
    frequency = np.fft.rfftfreq(count, 1 / RATE)
    low = 1 / (1 + (frequency / 450) ** 2)
    high = 1 - 1 / (1 + (frequency / 2400) ** 2)
    low_db, high_db = rng.uniform((-13, -11), (4, 4))
    response = 10 ** ((low_db * low + high_db * high) / 20)
    signal = np.fft.irfft(np.fft.rfft(signal) * response, n=count)
    delay = int(rng.uniform(0.008, 0.055) * RATE)
    signal[delay:] += rng.uniform(-0.25, 0.25) * signal[:-delay].copy()

    # Add short lead-in/out, gain change and background noise at the requested SNR.
    pads = (rng.uniform(0, (0.65, 0.8)) * RATE).astype(int)
    signal = np.pad(signal, (pads[0], pads[1]))
    noise = rng.normal(size=len(signal))
    noise[1:] = 0.65 * noise[1:] + 0.35 * noise[:-1]
    rms = np.std(signal[pads[0]:pads[0] + count])
    signal += noise * rms / (np.std(noise) * 10 ** (rng.uniform(22, 38) / 20))
    signal *= min(10 ** (rng.uniform(-8, 4) / 20), 0.995 / max(0.995, np.max(np.abs(signal))))
    return np.rint(signal * PCM16_SCALE).astype("<i2").astype(np.float32) / PCM16_SCALE


def extract_windows(samples: np.ndarray) -> np.ndarray | None:
    room = len(samples) - WINDOW
    if room < 0:
        return None
    windows = []
    for offset in dict.fromkeys(room * part // 4 for part in (2, 1, 3)):
        window = samples[offset:offset + WINDOW]
        if np.std(window, dtype=np.float64) < MIN_CENTERED_RMS:
            continue
        try:
            windows.append(audio_features(window))
        except InsufficientAudio:
            continue
    return np.stack(windows) if windows else None


def prepare(directory: Path, rows: list, stream: int, count: int) -> list[Recording]:
    recordings = []
    for row, _, label in rows:
        samples = np.fromfile(contained_path(directory, row["prepared_path"]), "<f4")
        seed = int(row["audio"]["sha256"][:8], 16)
        rng = np.random.default_rng([SEED, stream, seed])
        windows = [extract_windows(simulate(samples, index, rng)) for index in range(count)]
        recordings.append(Recording(row, label, windows))
    return recordings


@torch.inference_mode()
def decisions(model, rows: list[Recording], threshold: float) -> tuple[np.ndarray, np.ndarray]:
    cases = [windows for row in rows for windows in row.windows]
    counts = np.asarray([0 if windows is None else len(windows) for windows in cases])
    vectors = np.concatenate([windows for windows in cases if windows is not None])
    probs = model(torch.from_numpy(vectors)).softmax(dim=1).numpy().astype(np.float64)
    ends = np.cumsum(counts)
    totals = np.vstack([np.zeros(probs.shape[1]), probs.cumsum(axis=0)])
    average = (totals[ends] - totals[ends - counts]) / np.maximum(counts[:, None], 1)
    scores = average.max(axis=1)
    categories = np.where(scores >= threshold, average.argmax(axis=1), probs.shape[1])
    categories[counts == 0] = probs.shape[1]
    shape = (len(rows), len(rows[0].windows))
    return categories.reshape(shape), scores.reshape(shape)


def evaluate(predictions: np.ndarray, rows: list[Recording], classes: tuple[str, ...]) -> dict:
    actual = np.asarray([row.label for row in rows])
    matches = predictions == actual[:, None]
    return {
        "original": metrics(actual, predictions[:, 0], classes),
        "perturbed": metrics(np.repeat(actual, predictions.shape[1] - 1), predictions[:, 1:].ravel(), classes),
        "all_variants_correct": int(matches.all(axis=1).sum()),
        "recordings": len(rows),
    }


def choose_demo(rows: list[Recording], predictions: np.ndarray, scores: np.ndarray) -> dict[int, int]:
    choices = {}
    for index, row in enumerate(rows):
        if not np.all(predictions[index] == row.label):
            continue
        previous = choices.get(row.label)
        if previous is None or scores[index].min() > scores[previous].min():
            choices[row.label] = index
    return choices


def fine_tune(model, training: list[Recording]):
    records = [(windows, row.label) for row in training for windows in row.windows if windows is not None]
    features = torch.from_numpy(np.concatenate([windows for windows, _ in records]))
    labels = torch.tensor([label for windows, label in records for _ in windows])
    weights = labels.bincount().float().rsqrt()
    loss = nn.CrossEntropyLoss(weight=weights)
    optimizer = torch.optim.AdamW(model.parameters(), lr=LEARNING_RATE)
    for epoch in range(1, max(CHECKPOINT_EPOCHS) + 1):
        model.train()
        for batch in torch.randperm(len(labels)).split(128):
            optimizer.zero_grad()
            loss(model(features[batch]), labels[batch]).backward()
            optimizer.step()
        if epoch in CHECKPOINT_EPOCHS:
            yield epoch, deepcopy(model).eval()


def demo_archive(output: Path, data: Path, selected: list[tuple[dict, float]]) -> list[dict]:
    demo = []
    directory = output / "demo"
    directory.mkdir()
    for number, (row, minimum_score) in enumerate(selected, 1):
        label = row["class_id"]
        path = directory / f"{number:02d} {LABELS[label]}.wav"
        write_prepared_wav(data, row, path)
        with wave.open(str(path), "rb") as wav:
            pcm = np.frombuffer(wav.readframes(wav.getnframes()), "<i2")
        rms = np.std(pcm, dtype=np.float64) / PCM16_SCALE
        gain = min(1.0, DEMO_MAX_RMS / rms)
        if gain < 1:
            with wave.open(str(path), "wb") as wav:
                wav.setparams((1, 2, RATE, 0, "NONE", "not compressed"))
                wav.writeframes(np.rint(pcm * gain).astype("<i2").tobytes())
        demo.append({
            "file": path.name, "class_id": label, "source_dataset": row["dataset"],
            "source_file": row["source_recording"], "source_path": row["source_path"],
            "source_sha256": row["source_sha256"], "split": "train",
            "duration_seconds": row["audio"]["duration_seconds"],
            "minimum_score_in_simulation": minimum_score,
            "playback_gain": gain,
            "wav_sha256": hashlib.sha256(path.read_bytes()).hexdigest(),
        })
    (directory / "manifest.json").write_text(json.dumps(demo, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    (directory / "Как показать.txt").write_text(
        "Для демонстрации установите APK с моделью 3.1-playback-pilot и выберите режим «Нейросеть».\n"
        "Чтобы показать анализ файла, загрузите соответствующий WAV в новый сеанс.\n"
        "Для проверки через микрофон начните запись до воспроизведения WAV, "
        "включите файл на другом устройстве на средней громкости и остановите запись после окончания. "
        "Заранее проверьте ту же пару устройств и громкость.\n"
        "Записи входят в обучающий набор. Они демонстрируют работу приложения на знакомых примерах.\n",
        encoding="utf-8-sig",
    )
    with ZipFile(output / "AutoDiagnostic-demo-WAV.zip", "w", ZIP_DEFLATED) as archive:
        for file in sorted(directory.iterdir()):
            archive.write(file, file.name)
    return demo


def prepare_demo_fixtures(data: Path, run: Path) -> None:
    """Recreate the exact PCM used to select the demo files for device checks."""
    report = json.loads((run / "evaluation.json").read_text(encoding="utf-8"))
    dataset = json.loads((data / "report.json").read_text(encoding="utf-8"))
    if hashlib.sha256((data / "report.json").read_bytes()).hexdigest() != report["dataset_report_sha256"]:
        raise ValueError("the demo belongs to a different dataset")
    originals = {(row["class_id"], row["source_sha256"]): row for row in dataset["clips"] if row["split"] == "train"}
    target = run / "android_demo_fixtures"
    if target.exists():
        raise FileExistsError(target)
    with tempfile.TemporaryDirectory(dir=run) as temp:
        staging = Path(temp) / "fixtures"
        staging.mkdir()
        cases = []
        for demo in report["demo"]:
            label = demo["class_id"]
            row = originals[label, demo["source_sha256"]]
            samples = np.fromfile(contained_path(data, row["prepared_path"]), "<f4")
            seed = int(row["audio"]["sha256"][:8], 16)
            rng = np.random.default_rng([report["seed"], 100, seed])
            for index in range(report["stress_variants"]):
                samples_variant = simulate(samples, index, rng)
                name = f"{label}-{index:02}.wav"
                with wave.open(str(staging / name), "wb") as wav:
                    wav.setparams((1, 2, RATE, 0, "NONE", "not compressed"))
                    wav.writeframes((samples_variant * PCM16_SCALE).astype("<i2").tobytes())
                cases.append({"wav": name, "class_id": label})
            path = run / "demo" / demo["file"]
            audio = path.read_bytes()
            if hashlib.sha256(audio).hexdigest() != demo["wav_sha256"]:
                raise ValueError(f"demo WAV checksum mismatch: {path}")
            name = f"{label}-demo.wav"
            (staging / name).write_bytes(audio)
            cases.append({"wav": name, "class_id": label})
        (staging / "demo_reference.json").write_text(json.dumps(cases) + "\n", encoding="utf-8")
        staging.rename(target)


def experiment(data: Path, baseline_path: Path, output: Path) -> dict:
    torch.set_num_threads(1)
    torch.use_deterministic_algorithms(True)
    torch.manual_seed(SEED)
    dataset, splits = load_dataset(data)
    baseline, config = load_model(baseline_path)
    classes = tuple(config["classes"])
    if classes != tuple(dataset["classes"]) or classes != tuple(LABELS):
        raise ValueError("the demo requires the six-class pilot and its original splits")
    training = prepare(data, splits["train"], 0, TRAIN_VARIANTS)
    stress = {name: prepare(data, rows, 100 + index, STRESS_VARIANTS)
              for index, (name, rows) in enumerate(splits.items())}
    validation = []
    for epoch, model in fine_tune(deepcopy(baseline), training):
        expected, scores = decisions(model, stress["train"], THRESHOLD)
        demos = choose_demo(stress["train"], expected, scores)
        guesses, _ = decisions(model, stress["validation"], THRESHOLD)
        result = evaluate(guesses, stress["validation"], classes)
        validation.append((model, epoch, demos, scores, result))
    model, epoch, demos, demo_scores, _ = max(validation, key=lambda run: (
        len(run[2]), run[4]["perturbed"]["macro"]["f1"], run[4]["original"]["macro"]["f1"], -run[1],
    ))
    if len(demos) != len(classes):
        raise ValueError(f"only {len(demos)} classes have an eligible demo recording")

    report = {
        "run_id": output.name,
        "model_version": MODEL_VERSION,
        "classes": list(classes),
        "source": dataset["source"],
        "dataset_report_sha256": hashlib.sha256((data / "report.json").read_bytes()).hexdigest(),
        "baseline_sha256": hashlib.sha256(baseline_path.read_bytes()).hexdigest(),
        "independent_by_vehicle": dataset["integrity"]["independent_by_vehicle"],
        "seed": SEED, "selected_epoch": epoch, "train_variants": TRAIN_VARIANTS,
        "stress_variants": STRESS_VARIANTS, "threshold": THRESHOLD, "learning_rate": LEARNING_RATE,
        "selection_rule": "demo class coverage, then perturbed and original validation macro F1",
        "candidates": [{"epoch": item[1], "demo_classes": len(item[2]), "validation": item[4]} for item in validation],
        "split_counts": {name: {c: sum(row.label == index for row in rows) for index, c in enumerate(classes)}
                         for name, rows in stress.items()},
        "scores": {},
    }
    for name, candidate, threshold in (("baseline", baseline, config["threshold"]), ("fine_tuned", model, THRESHOLD)):
        report["scores"][name] = {
            split: evaluate(decisions(candidate, rows, threshold)[0], rows, classes)
            for split, rows in stress.items()
        }

    output.parent.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(dir=output.parent) as temp:
        staging = Path(temp) / "run"
        staging.mkdir()
        selected = [(stress["train"][index].row, float(demo_scores[index].min()))
                    for _, index in sorted(demos.items())]
        report["demo"] = demo_archive(staging, data, selected)
        checkpoint = staging / "model.pt"
        torch.save(config | {"state_dict": model.state_dict(), "frontend": FRONTEND, "threshold": THRESHOLD}, checkpoint)
        features_path = staging / "test_features.npy"
        np.save(features_path, np.stack([features for _, features, _ in splits["test"]]), allow_pickle=False)
        report["checkpoint_sha256"] = hashlib.sha256(checkpoint.read_bytes()).hexdigest()
        report["test_features_sha256"] = hashlib.sha256(features_path.read_bytes()).hexdigest()
        (staging / "evaluation.json").write_text(json.dumps(report, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
        staging.rename(output)
    return report


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    for name in ("data", "baseline", "output"):
        parser.add_argument(name, type=Path)
    parser.add_argument("--demo-fixtures-only", action="store_true", help="recreate WAV variants from an existing run")
    args = parser.parse_args()
    if args.demo_fixtures_only:
        prepare_demo_fixtures(args.data, args.output)
        return
    if args.output.exists():
        parser.error("choose a new run directory")
    report = experiment(args.data, args.baseline, args.output)
    prepare_demo_fixtures(args.data, args.output)
    for model, splits in report["scores"].items():
        for split, scores in splits.items():
            print(model, split, "original F1", round(scores["original"]["macro"]["f1"], 3),
                  "perturbed F1", round(scores["perturbed"]["macro"]["f1"], 3),
                  "all variants correct", scores["all_variants_correct"], "/", scores["recordings"])


if __name__ == "__main__":
    main()
