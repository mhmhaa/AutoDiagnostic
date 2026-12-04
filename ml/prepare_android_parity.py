"""Prepare local instrumentation fixtures from the real WAVs and the PyTorch checkpoint."""

import argparse
import hashlib
import json
import shutil
import subprocess
import tempfile
import wave
from pathlib import Path

import numpy as np
import torch

from ml.audio_model import CLIP_FRACTION, InsufficientAudio, MIN_CENTERED_RMS, RATE, audio_features, load_model, wav_features
from ml.signals import PCM16_SCALE, contained_path


def resampled_features(path: Path) -> np.ndarray:
    """NumPy reference for the Android windowed-sinc adapter on higher-rate input."""
    with wave.open(str(path), "rb") as wav:
        rate = wav.getframerate()
        wav.setpos((wav.getnframes() - rate) // 2)
        center = np.frombuffer(wav.readframes(rate), dtype="<i2").astype(np.float64) / PCM16_SCALE
    return resampled_window_features(center, rate)


def resampled_window_features(center: np.ndarray, rate: int) -> np.ndarray:
    if rate == RATE:
        return audio_features(center)
    ratio = rate / RATE
    radius = int(np.ceil(16 * ratio))
    positions = np.arange(RATE, dtype=np.int64) * rate
    base, phase = np.divmod(positions, RATE)
    offsets = np.arange(1 - radius, radius + 1)
    distances = offsets[None, :] - phase[:, None] / RATE
    weights = np.sinc(distances / ratio) * np.cos(np.pi * distances / (2 * radius)) ** 2
    neighbors = np.clip(base[:, None] + offsets, 0, len(center) - 1)
    samples = (weights * center[neighbors]).sum(axis=1) / weights.sum(axis=1)
    return audio_features(samples)


def session_features(path: Path) -> np.ndarray:
    """Reference vectors for the pilot's three windows, checked before resampling."""
    windows = []
    with wave.open(str(path), "rb") as wav:
        rate = wav.getframerate()
        room = wav.getnframes() - rate
        for offset in dict.fromkeys(room * part // 4 for part in (1, 2, 3)):
            wav.setpos(offset)
            samples = np.frombuffer(wav.readframes(rate), dtype="<i2").astype(np.float64) / PCM16_SCALE
            clipped = np.mean((samples <= -1) | (samples >= 1 - 1 / PCM16_SCALE))
            if np.std(samples) < MIN_CENTERED_RMS or clipped >= CLIP_FRACTION:
                continue
            try:
                windows.append(resampled_window_features(samples, rate))
            except InsufficientAudio:
                continue
    return np.stack(windows)


def write_prepared_wav(dataset: Path, row: dict, path: Path) -> None:
    source = contained_path(dataset, row["prepared_path"])
    samples = np.fromfile(source, dtype="<f4")
    pcm = (samples * PCM16_SCALE).astype("<i2").tobytes()
    if hashlib.sha256(pcm).hexdigest() != row["audio"]["sha256"]:
        raise ValueError(f"prepared audio checksum mismatch: {source}")
    with wave.open(str(path), "wb") as wav:
        wav.setparams((1, 2, RATE, 0, "NONE", "not compressed"))
        wav.writeframes(pcm)


def prepare(raw: Path, dataset: Path, checkpoint: Path, output: Path, ffmpeg: str,
            from_prepared: bool = False, three_window: bool = False) -> int:
    if output.exists():
        raise FileExistsError(f"choose a new fixture directory: {output}")
    model, config = load_model(checkpoint)
    torch.set_num_threads(1)
    report = json.loads((dataset / "report.json").read_text(encoding="utf-8"))
    if report["classes"] != config["classes"]:
        raise ValueError("the checkpoint class order differs from the dataset")
    rows = [row for row in report["clips"] if row["split"] in ("validation", "test")]
    output.parent.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(dir=output.parent) as temp:
        directory = Path(temp) / "fixtures"
        directory.mkdir()
        cases = []

        def append(path: Path, features: np.ndarray, category: str) -> None:
            with torch.inference_mode():
                logits = model(torch.from_numpy(features)[None])[0]
                confidence, index = logits.softmax(0).max(0)
            case = {"wav": path.name, "group": category, "features": features.tolist(),
                    "logits": logits.tolist(), "confidence": float(confidence),
                    "class_id": config["classes"][int(index)] if confidence >= config["threshold"] else None}
            if three_window:
                vectors = session_features(path)
                with torch.inference_mode():
                    combined = model(torch.from_numpy(vectors)).softmax(1).mean(0)
                    top, winner = combined.max(0)
                case.update(session_windows=len(vectors), session_confidence=float(top),
                            session_class_id=config["classes"][int(winner)] if top >= config["threshold"] else None)
            cases.append(case)

        for index, row in enumerate(rows):
            path = directory / f"{index:03d}.wav"
            if from_prepared:
                write_prepared_wav(dataset, row, path)
            else:
                shutil.copyfile(contained_path(raw, row["source_path"]), path)
            append(path, wav_features(path), row["split"])

        source = directory / cases[0]["wav"]
        for rate in (44_100, 48_000):
            path = directory / f"resampled-{rate}.wav"
            subprocess.run([ffmpeg, "-nostdin", "-v", "error", "-i", str(source),
                            "-ar", str(rate), "-c:a", "pcm_s16le", str(path)], check=True)
            append(path, resampled_features(path), f"derived_{rate}")

        (directory / "reference.json").write_text(json.dumps(cases) + "\n", encoding="utf-8")
        directory.rename(output)
    return len(cases)


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("raw", type=Path)
    parser.add_argument("dataset", type=Path)
    parser.add_argument("checkpoint", type=Path)
    parser.add_argument("output", type=Path)
    parser.add_argument("--ffmpeg", default="ffmpeg")
    parser.add_argument("--from-prepared", action="store_true", help="use prepared PCM in the parity WAVs")
    parser.add_argument("--three-window", action="store_true", help="include reference session predictions for the pilot")
    args = parser.parse_args()
    count = prepare(args.raw, args.dataset, args.checkpoint, args.output, args.ffmpeg, args.from_prepared, args.three_window)
    print(f"Prepared {count} WAV comparisons.")


if __name__ == "__main__":
    main()
