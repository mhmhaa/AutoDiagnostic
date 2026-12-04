"""Prepare the pinned Rashmi smartphone audio collection for an exploratory run."""

import argparse
import hashlib
import json
import re
import subprocess
import tempfile
import wave
from collections import Counter, defaultdict
from concurrent.futures import ThreadPoolExecutor
from dataclasses import dataclass
from itertools import combinations
from pathlib import Path
from random import Random

import numpy as np

from ml.audio_model import InsufficientAudio, MIN_CENTERED_RMS, RATE, WINDOW, audio_features
from ml.prepare_audio_dataset import statistics
from ml.signals import PCM16_SCALE
from ml.splitting import TARGET_PERCENT


SOURCE_URL = "https://huggingface.co/datasets/RashmiKarunarathne/MyDataSet"
SOURCE_REVISION = "07bb22b36e86762d9b06e3652ea00194b1b89cec"
PUBLISHED_COUNTS = {"healthy": 83, "misfire": 111, "tappet_issue": 68, "belt_issue": 59}
CLIP_NAME = re.compile(r"(healthy|misfire|tappet_issue|belt_issue)_\d+\.wav")
DECODER_ARGS = ("-map", "0:a:0", "-ac", "1", "-ar", str(RATE), "-c:a", "pcm_s16le", "-f", "s16le")
ANCHOR_SAMPLES = RATE // 2
SEED = 42


@dataclass(frozen=True)
class Clip:
    path: Path
    label: str
    pcm: bytes
    anchors: tuple[bytes, ...]
    row: dict
    quality_error: str | None


def sha256(data: bytes) -> str:
    return hashlib.sha256(data).hexdigest()


def anchors(samples: np.ndarray) -> tuple[bytes, ...]:
    """Look for distinctive half-second portions at several points in each clip."""
    room = len(samples) - ANCHOR_SAMPLES
    if room < 0:
        return ()
    result = []
    for part in (1, 2, 3):
        start = room * part // 4
        anchor = samples[start:start + ANCHOR_SAMPLES]
        if np.std(anchor, dtype=np.float64) >= PCM16_SCALE * MIN_CENTERED_RMS:
            result.append(anchor.tobytes())
    return tuple(result)


def decode(path: Path, label: str, ffmpeg: str) -> Clip:
    raw_hash = sha256(path.read_bytes())
    with wave.open(str(path), "rb") as wav:
        raw_format = {"sample_rate_hz": wav.getframerate(), "channels": wav.getnchannels(),
                      "sample_width_bytes": wav.getsampwidth(), "sample_count": wav.getnframes()}
    decoded = subprocess.run(
        [ffmpeg, "-nostdin", "-hide_banner", "-loglevel", "error", "-xerror", "-i", str(path),
         *DECODER_ARGS, "pipe:1"],
        check=True, capture_output=True, timeout=30,
    )
    pcm = decoded.stdout
    samples = np.frombuffer(pcm, dtype="<i2")
    if not samples.size:
        raise ValueError(f"{path.name}: audio stream is empty")
    start = max(0, (len(samples) - WINDOW) // 2)
    window = samples[start:start + WINDOW]
    clipped = int(np.count_nonzero((samples == -PCM16_SCALE) | (samples == PCM16_SCALE - 1)))
    row = {
        "source_path": f"MyDataSet/{path.name}",
        "source_recording": path.name,
        "source_sha256": raw_hash,
        "source_audio": raw_format,
        "class_id": label,
        "vehicle_id": None,
        "wav_bytes": path.stat().st_size,
        "audio": {
            "sha256": sha256(pcm), "center_sha256": sha256(window.tobytes()),
            "sample_rate_hz": RATE, "sample_count": len(samples),
            "duration_seconds": len(samples) / RATE, "full_scale_samples": clipped,
        },
    }
    center = window.astype(np.float32) / PCM16_SCALE
    quality_error = None
    try:
        audio_features(center)
        if np.std(center, dtype=np.float64) < MIN_CENTERED_RMS:
            raise InsufficientAudio("signal too quiet for acoustic analysis")
    except InsufficientAudio as error:
        quality_error = str(error)
    return Clip(path, label, pcm, anchors(samples), row, quality_error)


def duplicate_groups(clips: list[Clip]) -> list[list[Clip]]:
    parent = list(range(len(clips)))

    def root(index: int) -> int:
        while parent[index] != index:
            index = parent[index]
        return index

    for index, other in combinations(range(len(clips)), 2):
        a, b = clips[index], clips[other]
        if (a.row["source_sha256"] == b.row["source_sha256"]
                or a.row["audio"]["sha256"] == b.row["audio"]["sha256"]
                or a.row["audio"]["center_sha256"] == b.row["audio"]["center_sha256"]
                or any(contains_aligned(b.pcm, anchor) for anchor in a.anchors)
                or any(contains_aligned(a.pcm, anchor) for anchor in b.anchors)):
            parent[root(other)] = root(index)
    groups = defaultdict(list)
    for index, clip in enumerate(clips):
        groups[root(index)].append(clip)
    return list(groups.values())


def contains_aligned(pcm: bytes, anchor: bytes) -> bool:
    offset = pcm.find(anchor)
    while offset >= 0:
        if offset % 2 == 0:
            return True
        offset = pcm.find(anchor, offset + 1)
    return False


def select(groups: list[list[Clip]]) -> tuple[dict, list[dict]]:
    eligible = {label: [] for label in PUBLISHED_COUNTS}
    exclusions = []
    for group in groups:
        group_id = min(clip.path.stem for clip in group)
        if len({clip.label for clip in group}) > 1:
            exclusions.extend({"file": clip.path.name, "group": group_id, "reason": "conflicting_labels"}
                              for clip in group)
            continue
        accepted = []
        for clip in group:
            if clip.quality_error is None:
                accepted.append(clip)
            else:
                exclusions.append({"file": clip.path.name, "group": group_id, "reason": clip.quality_error})
        if accepted:
            representative = min(accepted, key=lambda clip: (-len(clip.pcm), clip.path.name))
            eligible[representative.label].append((group_id, representative))
            exclusions.extend({"file": clip.path.name, "group": group_id, "reason": "same_recording"}
                              for clip in accepted if clip is not representative)
    return eligible, exclusions


def allocate(eligible: dict) -> list[tuple[str, str, Clip]]:
    rng = Random(SEED)
    result = []
    for label, entries in eligible.items():
        if len(entries) < 3:
            raise ValueError(f"{label} needs at least three eligible audio groups")
        shuffled = sorted(entries)
        rng.shuffle(shuffled)
        validation = max(1, round(len(shuffled) * TARGET_PERCENT["validation"] / 100))
        test = max(1, round(len(shuffled) * TARGET_PERCENT["test"] / 100))
        for split, partition in (
            ("validation", shuffled[:validation]),
            ("test", shuffled[validation:validation + test]),
            ("train", shuffled[validation + test:]),
        ):
            result.extend((split, group, clip) for group, clip in partition)
    return result


def prepare(raw: Path, output: Path, ffmpeg: str) -> dict:
    raw, output = raw.resolve(), output.resolve()
    if output.is_relative_to(raw) or raw.is_relative_to(output):
        raise ValueError("output must be separate from the raw input tree")
    if output.exists():
        raise FileExistsError(f"choose a new dataset directory: {output}")
    files = []
    for path in sorted((raw / "MyDataSet").glob("*.wav")):
        match = CLIP_NAME.fullmatch(path.name)
        if match is None:
            raise ValueError(f"missing published class prefix: {path.name}")
        files.append((path, match[1]))
    if Counter(label for _, label in files) != PUBLISHED_COUNTS:
        raise ValueError("the available WAV class counts differ from the pinned revision")
    card_hash = sha256((raw / "README.md").read_bytes())
    ffmpeg_version = subprocess.check_output([ffmpeg, "-version"], text=True).splitlines()[0]
    with ThreadPoolExecutor(max_workers=8) as workers:
        clips = list(workers.map(lambda item: decode(*item, ffmpeg), files))
    eligible, exclusions = select(duplicate_groups(clips))
    assignments = allocate(eligible)

    output.parent.mkdir(exist_ok=True, parents=True)
    with tempfile.TemporaryDirectory(dir=output.parent) as temp:
        staging = Path(temp) / "prepared"
        staging.mkdir()
        rows = []
        for split, group, clip in assignments:
            relative = f"{split}/{clip.label}/{clip.path.stem}.f32le"
            target = staging / relative
            target.parent.mkdir(exist_ok=True, parents=True)
            samples = np.frombuffer(clip.pcm, dtype="<i2").astype("<f4") / PCM16_SCALE
            target.write_bytes(samples.tobytes())
            rows.append(clip.row | {"prepared_path": relative, "split": split, "group": group})
        report = {
            "schema_version": "1.0", "status": "prepared", "use": "exploratory_audio_only",
            "source": {"url": SOURCE_URL, "revision": SOURCE_REVISION, "card_sha256": card_hash,
                       "published_class_counts": PUBLISHED_COUNTS},
            "classes": list(PUBLISHED_COUNTS), "sample_rate_hz": RATE,
            "preparation": {"ffmpeg": ffmpeg_version, "decoder_args": DECODER_ARGS, "split_seed": SEED,
                            "anchor_samples": ANCHOR_SAMPLES, "target_percent": TARGET_PERCENT,
                            "code_sha256": sha256(Path(__file__).read_bytes())},
            "integrity": {"split_unit": "observed recording group", "independent_by_vehicle": None},
            "total": statistics(rows),
            "by_class": {label: statistics([row for row in rows if row["class_id"] == label])
                         for label in PUBLISHED_COUNTS},
            "exclusions": exclusions,
            "clips": rows,
        }
        (staging / "report.json").write_text(json.dumps(report, indent=2, allow_nan=False) + "\n", encoding="utf-8")
        staging.rename(output)
    return report


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("raw", type=Path)
    parser.add_argument("output", type=Path)
    parser.add_argument("--ffmpeg", default="ffmpeg")
    args = parser.parse_args()
    report = prepare(args.raw, args.output, args.ffmpeg)
    print(json.dumps({key: report[key] for key in ("total", "by_class", "exclusions")}, indent=2))


if __name__ == "__main__":
    main()
