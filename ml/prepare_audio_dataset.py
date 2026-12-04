"""Prepare the documented two-class audio subset of the KweriMoto release."""

import argparse
import csv
import hashlib
import io
import json
import tempfile
import wave
from collections import Counter, defaultdict
from pathlib import Path, PurePosixPath

from .signals import contained_path, read_audio


SOURCE_URL = "https://huggingface.co/datasets/rayyyyy007/kwerimoto-engine-sounds"
SOURCE_REVISION = "0335c63789e2ceedfbf521983db59642420864c2"
MANIFEST_SHA256 = "348880708e7aa362a291406c9be74f13fc7fa424c3862a751988e2667d50a9da"
CLASSES = ("healthy", "misfire")
SPLITS = ("train", "validation", "test")
SAMPLE_RATE_HZ = 16_000  # The upstream WAV format, not a resampling decision for Android.
PREPARATION = "kwerimoto_pcm16_to_float32_v1"


def load_manifest(root: Path) -> list[dict]:
    raw = contained_path(root, "manifest.csv").read_bytes()
    if hashlib.sha256(raw).hexdigest() != MANIFEST_SHA256:
        raise ValueError(f"manifest.csv differs from the KweriMoto revision {SOURCE_REVISION}")
    return list(csv.DictReader(io.StringIO(raw.decode("utf-8"), newline=""), strict=True))


def selection(row: dict) -> str:
    if row["synthetic"] == "True":
        return "synthetic_audio"
    if row["label"] == "engine_knock":
        return "engine_knock_outside_selected_task"
    if row["source_dataset"] != "huggingface":
        return "revix_healthy_label_does_not_confirm_condition"
    return "selected"


def check_clip(root: Path, row: dict) -> dict:
    relative = PurePosixPath(row["file_name"])
    split, label = row["split"], row["label"]
    if split not in SPLITS or label not in CLASSES or relative.parts[:-1] != ("prepared", split, label):
        raise ValueError("unexpected split, label or WAV path")
    path = contained_path(root, relative.as_posix())
    signal = read_audio(path)
    if signal["sample_rate_hz"] != SAMPLE_RATE_HZ:
        raise ValueError(f"expected {SAMPLE_RATE_HZ} Hz")
    if abs(signal["duration_seconds"] - float(row["duration_s"])) > 0.001:
        raise ValueError("WAV duration differs from the release manifest by more than 1 ms")
    return {
        "source_path": relative.as_posix(),
        "class_id": label,
        "split": split,
        "group": row["group"],
        "source_recording": row["source_recording"],
        "source_sha256": row["sha256"],
        "vehicle_id": None,
        "wav_bytes": path.stat().st_size,
        "audio": signal,
    }


def check_split_integrity(clips: list[dict]) -> dict:
    indexes = {field: defaultdict(set) for field in ("group", "source_recording", "source_sha256", "pcm_sha256")}
    pcm_hashes = Counter()
    coverage = defaultdict(set)
    for clip in clips:
        split = clip["split"]
        coverage[split].add(clip["class_id"])
        for field in ("group", "source_recording", "source_sha256"):
            indexes[field][clip[field]].add(split)
        pcm_hash = clip["audio"]["sha256"]
        indexes["pcm_sha256"][pcm_hash].add(split)
        pcm_hashes[pcm_hash] += 1
    return {
        "cross_split": {
            field: sorted(value for value, splits in index.items() if len(splits) > 1)
            for field, index in indexes.items()
        },
        "repeated_pcm_sha256": sorted(value for value, count in pcm_hashes.items() if count > 1),
        "missing_classes": {split: sorted(set(CLASSES) - coverage[split]) for split in SPLITS},
        "independent_by_vehicle": None,
    }


def statistics(clips: list[dict]) -> dict:
    return {
        "clips": len(clips),
        "groups": len({clip["group"] for clip in clips}),
        "audio_seconds": round(sum(clip["audio"]["duration_seconds"] for clip in clips), 6),
        "wav_bytes": sum(clip["wav_bytes"] for clip in clips),
        "sample_count": sum(clip["audio"]["sample_count"] for clip in clips),
        "clips_with_full_scale_samples": sum(clip["audio"]["full_scale_samples"] > 0 for clip in clips),
    }


def audit(root: Path) -> dict:
    rows = load_manifest(root)
    exclusions = Counter()
    clips, errors = [], []
    for row in rows:
        reason = selection(row)
        if reason != "selected":
            exclusions[reason] += 1
            continue
        try:
            clips.append(check_clip(root, row))
        except (ValueError, OSError, EOFError, wave.Error) as error:
            errors.append({"path": row["file_name"], "error": str(error)})

    integrity = check_split_integrity(clips)
    blockers = []
    if errors:
        blockers.append("selected_audio_missing_or_invalid")
    if any(integrity["cross_split"].values()):
        blockers.append("cross_split_overlap")
    if integrity["repeated_pcm_sha256"]:
        blockers.append("repeated_pcm")
    if any(integrity["missing_classes"].values()):
        blockers.append("missing_class_in_split")

    return {
        "schema_version": "1.0",
        "status": "blocked" if blockers else "audited",
        "use": "exploratory_audio_only",
        "source": {
            "url": SOURCE_URL,
            "revision": SOURCE_REVISION,
            "manifest_sha256": MANIFEST_SHA256,
            "metadata_rows": len(rows),
            "published_class_counts": dict(sorted(Counter(row["label"] for row in rows).items())),
        },
        "preparation": PREPARATION,
        "sample_rate_hz": SAMPLE_RATE_HZ,
        "classes": list(CLASSES),
        "excluded_by_metadata": dict(sorted(exclusions.items())),
        "errors": errors,
        "blockers": blockers,
        "integrity": integrity,
        "total": statistics(clips),
        "by_class": {label: statistics([clip for clip in clips if clip["class_id"] == label]) for label in CLASSES},
        "splits": split_statistics(clips),
        "clips": clips,
    }


def split_statistics(clips: list[dict]) -> dict:
    result = {}
    for split in SPLITS:
        selected = [clip for clip in clips if clip["split"] == split]
        result[split] = statistics(selected) | {
            "by_class": {
                label: statistics([clip for clip in selected if clip["class_id"] == label]) for label in CLASSES
            },
        }
    return result


def prepare_clip(root: Path, staging: Path, clip: dict) -> dict:
    source = contained_path(root, clip["source_path"])
    output = PurePosixPath(clip["source_path"]).relative_to("prepared").with_suffix(".f32le")
    destination = staging / output
    destination.parent.mkdir(exist_ok=True, parents=True)
    with destination.open("xb") as handle:
        actual = read_audio(source, handle.write)
    if actual != clip["audio"]:
        raise ValueError(f"source WAV changed during preparation: {clip['source_path']}")
    return clip | {"prepared_path": output.as_posix()}


def publish(root: Path, output: Path, report: dict) -> dict:
    if output.is_relative_to(root) or root.is_relative_to(output):
        raise ValueError("output must be separate from the raw input tree")
    if output.exists():
        raise FileExistsError(f"output already exists: {output}")
    output.parent.mkdir(exist_ok=True, parents=True)
    with tempfile.TemporaryDirectory(dir=output.parent) as temp:
        staging = Path(temp) / "prepared"
        staging.mkdir()
        clips = [prepare_clip(root, staging, clip) for clip in report["clips"]]
        prepared = report | {"status": "prepared", "clips": clips}
        (staging / "report.json").write_text(json.dumps(prepared, indent=2, allow_nan=False) + "\n", encoding="utf-8")
        if output.exists():
            raise FileExistsError(f"output already exists: {output}")
        staging.rename(output)
    return prepared


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("root", type=Path, help="local copy of the pinned KweriMoto manifest and selected WAVs")
    parser.add_argument("--output", type=Path, help="new directory for derived audio and report.json")
    args = parser.parse_args()
    root = args.root.resolve()
    try:
        report = audit(root)
        if args.output is not None and not report["blockers"]:
            report = publish(root, args.output.resolve(), report)
    except (ValueError, OSError, EOFError, csv.Error, wave.Error) as error:
        parser.exit(1, f"Audio dataset preparation failed: {error}\n")
    print(json.dumps({key: value for key, value in report.items() if key != "clips"}, indent=2, allow_nan=False))
    return 2 if report["blockers"] else 0


if __name__ == "__main__":
    raise SystemExit(main())
