"""Reproduce the acoustic experiment's features and predict from a 16 kHz WAV."""

import argparse
import json
import wave
from pathlib import Path

import numpy as np
import torch
from torch import nn

from ml.signals import PCM16_SCALE, read_audio


RATE = 16_000
WINDOW = RATE
FFT_SIZE = 1024
HOP = FFT_SIZE // 2
HANN = np.hanning(FFT_SIZE)
BAND_EDGES = np.unique(np.rint(np.geomspace(1, FFT_SIZE // 2 + 1, 33)).astype(int))
FEATURES = 2 * (len(BAND_EDGES) - 1)
POWER_FLOOR = 1e-8
CLIP_FRACTION = 0.01
MIN_CENTERED_RMS = 0.005

FRONTEND = {
    "version": "acoustic-spectrum-v1",
    "sample_rate_hz": RATE,
    "mono_pcm16_scale": PCM16_SCALE,
    "window_samples": WINDOW,
    "window_start": "floor((sample_count - window_samples) / 2)",
    "fft_size": FFT_SIZE,
    "hop_samples": HOP,
    "frames": "complete frames only, from start of the center window",
    "frame_detrending": "subtract the arithmetic mean of each frame before applying Hann",
    "fft_window": "symmetric Hann, w[n] = 0.5 - 0.5*cos(2*pi*n/(fft_size-1))",
    "band_fft_bin_edges": BAND_EDGES.tolist(),
    "band_power": "sum of squared rFFT magnitudes in [left,right) / total power excluding DC",
    "log_floor": POWER_FLOOR,
    "feature_order": "frame mean of natural log band power, then population std, low to high",
    "fail_at_clipped_fraction": CLIP_FRACTION,
    "full_scale_pcm16_values": [-PCM16_SCALE, PCM16_SCALE - 1],
}


class InsufficientAudio(ValueError):
    """The input cannot be assessed with this model."""


def audio_features(center: np.ndarray) -> np.ndarray:
    if center.shape != (WINDOW,) or not np.isfinite(center).all():
        raise InsufficientAudio("expected one complete, finite mono window")
    if np.ptp(center) == 0:
        raise InsufficientAudio("constant or silent window")
    if np.mean((center <= -1) | (center >= 1 - 1 / PCM16_SCALE)) >= CLIP_FRACTION:
        raise InsufficientAudio("too many full-scale samples in the window")

    frames = np.lib.stride_tricks.sliding_window_view(center.astype(np.float64), FFT_SIZE)[::HOP]
    frames = frames - frames.mean(axis=1, keepdims=True)
    power = np.abs(np.fft.rfft(frames * HANN)) ** 2
    band_power = np.add.reduceat(power[:, 1:], BAND_EDGES[:-1] - 1, axis=1)
    total = band_power.sum(axis=1, keepdims=True)
    relative = np.divide(band_power, total, out=np.zeros_like(band_power), where=total > 0)
    logged = np.log(np.maximum(relative, POWER_FLOOR))
    return np.concatenate((logged.mean(axis=0), logged.std(axis=0))).astype(np.float32)


class AcousticClassifier(nn.Module):
    def __init__(self, mean: torch.Tensor, scale: torch.Tensor, hidden: int, classes: int):
        super().__init__()
        self.register_buffer("mean", mean)
        self.register_buffer("scale", scale)
        if hidden:
            self.layers = nn.Sequential(nn.Linear(FEATURES, hidden), nn.ReLU(), nn.Linear(hidden, classes))
        else:
            self.layers = nn.Sequential(nn.Linear(FEATURES, classes))

    def forward(self, features: torch.Tensor) -> torch.Tensor:
        return self.layers((features - self.mean) / self.scale)


def load_model(checkpoint_path: Path) -> tuple[AcousticClassifier, dict]:
    checkpoint = torch.load(checkpoint_path, map_location="cpu", weights_only=True)
    if checkpoint["frontend"] != FRONTEND:
        raise ValueError("checkpoint uses a different acoustic frontend")
    state = checkpoint["state_dict"]
    model = AcousticClassifier(state["mean"], state["scale"], checkpoint["hidden"], len(checkpoint["classes"]))
    model.load_state_dict(state)
    return model.eval(), checkpoint


def wav_features(path: Path) -> np.ndarray:
    try:
        metadata = read_audio(path)
        if metadata["sample_rate_hz"] != RATE or metadata["sample_count"] < WINDOW:
            raise InsufficientAudio("expected at least one second of mono PCM16 at 16000 Hz")
        with wave.open(str(path), "rb") as wav:
            wav.setpos((metadata["sample_count"] - WINDOW) // 2)
            center = np.frombuffer(wav.readframes(WINDOW), dtype="<i2").astype(np.float32) / PCM16_SCALE
    except (OSError, EOFError, ValueError, wave.Error) as error:
        raise InsufficientAudio(str(error)) from error
    if np.ptp(center) != 0 and np.std(center, dtype=np.float64) < MIN_CENTERED_RMS:
        raise InsufficientAudio("signal too quiet for acoustic analysis")
    return audio_features(center)


def predict(path: Path, model: AcousticClassifier, checkpoint: dict) -> dict:
    try:
        features = wav_features(path)
    except InsufficientAudio as error:
        return {"status": "insufficient_data", "class_id": None, "confidence": None, "reason": str(error)}
    with torch.inference_mode():
        confidence, index = model(torch.from_numpy(features)[None]).softmax(dim=1)[0].max(dim=0)
    if float(confidence) < checkpoint["threshold"]:
        return {"status": "unknown", "class_id": None, "confidence": float(confidence),
                "reason": "below the validation threshold"}
    return {"status": "completed", "class_id": checkpoint["classes"][int(index)],
            "confidence": float(confidence)}


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("checkpoint", type=Path)
    parser.add_argument("wav", type=Path)
    args = parser.parse_args()
    model, checkpoint = load_model(args.checkpoint)
    print(json.dumps(predict(args.wav, model, checkpoint), ensure_ascii=False))


if __name__ == "__main__":
    main()
