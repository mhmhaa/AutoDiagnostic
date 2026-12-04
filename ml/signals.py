"""Read and validate the Android 1.0 recording format without modifying it."""

import csv
import hashlib
import math
import sys
import wave
from array import array
from pathlib import Path


SENSOR_COLUMNS = ("timestamp_ns", "accuracy", "x", "y", "z")
PCM16_SCALE = 2 ** 15
READ_FRAMES = 65_536  # Read bounded chunks without choosing a signal window size.
NANOS_PER_SECOND = 1_000_000_000
ANDROID_TIMESTAMP_MAX = 2 ** 63 - 1


def contained_path(directory: Path, relative: str) -> Path:
    path = Path(relative)
    if path.anchor or ".." in path.parts:
        raise ValueError(f"expected a relative path inside the session: {relative}")
    resolved = (directory / path).resolve()
    if not resolved.is_relative_to(directory.resolve()):
        raise ValueError(f"path resolves outside the session: {relative}")
    return resolved


def float32_pcm(samples: array) -> bytes:
    converted = array("f", (sample / PCM16_SCALE for sample in samples))
    if sys.byteorder == "big":
        converted.byteswap()
    return converted.tobytes()


def read_audio(path: Path, write_pcm=None) -> dict:
    fingerprint = hashlib.sha256()
    minimum, maximum = PCM16_SCALE, -PCM16_SCALE
    clipped = 0
    with wave.open(str(path), "rb") as wav:
        if (wav.getnchannels(), wav.getsampwidth(), wav.getcomptype()) != (1, 2, "NONE"):
            raise ValueError("expected mono PCM16 WAV")
        rate, frames = wav.getframerate(), wav.getnframes()
        if rate <= 0 or frames <= 0:
            raise ValueError("WAV has no samples or no valid sample rate")
        remaining = frames
        while remaining:
            count = min(remaining, READ_FRAMES)
            raw = wav.readframes(count)
            if len(raw) != count * 2:
                raise ValueError("truncated WAV payload")
            samples = array("h", raw)  # wave returns PCM samples in native byte order.
            minimum = min(minimum, min(samples))
            maximum = max(maximum, max(samples))
            clipped += samples.count(-PCM16_SCALE) + samples.count(PCM16_SCALE - 1)
            if write_pcm is not None:
                write_pcm(float32_pcm(samples))
            if sys.byteorder == "big":
                samples.byteswap()
                raw = samples.tobytes()
            fingerprint.update(raw)
            remaining -= count

    if minimum == maximum:
        raise ValueError("WAV has a constant signal")
    return {
        "sha256": fingerprint.hexdigest(),
        "sample_rate_hz": rate,
        "sample_count": frames,
        "duration_seconds": frames / rate,
        "full_scale_samples": clipped,
        "full_scale_fraction": clipped / frames,
    }


def read_sensor(path: Path, write_row=None) -> dict:
    fingerprint = hashlib.sha256()
    first = previous = None
    largest_gap = 0
    event_count = 0
    with path.open(encoding="utf-8-sig", newline="") as handle:
        reader = csv.reader(handle, strict=True)
        if next(reader, None) != list(SENSOR_COLUMNS):
            raise ValueError("unexpected sensor CSV header")
        for line, row in enumerate(reader, start=2):
            try:
                event = parse_sensor_event(row, previous)
            except ValueError as error:
                raise ValueError(f"CSV row {line}: {error}") from error
            timestamp = event[0]
            if first is None:
                first = timestamp
            else:
                largest_gap = max(largest_gap, timestamp - previous)
            previous = timestamp
            event_count += 1
            encoded = ",".join(map(str, event)) + "\n"
            fingerprint.update(encoded.encode("ascii"))
            if write_row is not None:
                write_row(event)

    if event_count < 2:
        raise ValueError("at least two sensor events are needed to measure timing")
    span = previous - first
    return {
        "sha256": fingerprint.hexdigest(),
        "event_count": event_count,
        "first_timestamp_ns": first,
        "last_timestamp_ns": previous,
        "duration_seconds": span / NANOS_PER_SECOND,
        "mean_interval_rate_hz": (event_count - 1) * NANOS_PER_SECOND / span,
        "max_gap_ns": largest_gap,
    }


def parse_sensor_event(row: list[str], previous: int | None) -> tuple:
    if len(row) != len(SENSOR_COLUMNS):
        raise ValueError("expected timestamp, accuracy and three axes")
    timestamp, accuracy = int(row[0]), int(row[1])
    axes = tuple(float(value) for value in row[2:])
    if not 0 <= timestamp <= ANDROID_TIMESTAMP_MAX or (previous is not None and timestamp <= previous):
        raise ValueError("timestamps must be nonnegative, strictly increasing Android int64 values")
    if not all(map(math.isfinite, axes)):
        raise ValueError("sensor axes must be finite")
    return timestamp, accuracy, *axes
