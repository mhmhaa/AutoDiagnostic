"""Audit labelled Android sessions and optionally publish separate derived files."""

import argparse
import csv
import json
import tempfile
import wave
from collections import Counter, defaultdict
from pathlib import Path
from platform import python_version

from .signals import SENSOR_COLUMNS, contained_path, read_audio, read_sensor
from .splitting import SEARCH_ATTEMPTS, TARGET_PERCENT, split_by_vehicle


SCHEMA_VERSION = "1.0"
PREPARATION = "native_pcm_and_sensor_csv_v1"
ANNOTATION_FIELDS = ("source_id", "vehicle_id", "recording_id", "class_id", "label_evidence")
RESERVED_CLASS_IDS = {"unknown", "insufficient_data", "processing_error", "model_unavailable"}
SENSOR_UNITS = {"accelerometer": "m/s^2", "gyroscope": "rad/s"}
INPUT_ERRORS = (ValueError, KeyError, OSError, EOFError, csv.Error, wave.Error)


def read_object(path: Path) -> dict:
    def unique_keys(pairs):
        result = {}
        for key, value in pairs:
            if key in result:
                raise ValueError(f"duplicate JSON key: {key}")
            result[key] = value
        return result

    def reject_constant(value):
        raise ValueError(f"invalid JSON numeric constant: {value}")

    with path.open(encoding="utf-8-sig") as handle:
        return require_object(json.load(handle, object_pairs_hook=unique_keys, parse_constant=reject_constant), path.name)


def require_object(value, name) -> dict:
    if not isinstance(value, dict):
        raise ValueError(f"{name} must be an object")
    return value


def required_text(fields: dict, key: str) -> str:
    value = fields.get(key)
    if not isinstance(value, str) or not value.strip() or value != value.strip():
        raise ValueError(f"{key} must be nonempty text without surrounding whitespace")
    return value


def keyed_objects(manifest: dict, name: str) -> dict:
    objects = require_object(manifest.get(name), name)
    if any(not identifier or identifier != identifier.strip() for identifier in objects):
        raise ValueError(f"{name} contains a blank or untrimmed identifier")
    return objects


def read_annotations(root: Path) -> tuple[dict, dict, dict]:
    manifest = read_object(contained_path(root, "manifest.json"))
    if manifest.get("schema_version") != SCHEMA_VERSION:
        raise ValueError("unsupported dataset manifest version")
    sources = keyed_objects(manifest, "sources")
    classes = keyed_objects(manifest, "classes")
    sessions = keyed_objects(manifest, "sessions")
    for source_id, source in sources.items():
        source = require_object(source, source_id)
        required_text(source, "reference")
        required_text(source, "usage_terms")
    for class_id, label in classes.items():
        if class_id in RESERVED_CLASS_IDS:
            raise ValueError(f"{class_id} is reserved for diagnostic status")
        label = require_object(label, class_id)
        for field in ("name", "definition", "label_rule"):
            required_text(label, field)
    return sources, classes, sessions


def validate_annotation(annotation, sources: dict, classes: dict) -> dict:
    annotation = require_object(annotation, "session annotation")
    fields = {key: required_text(annotation, key) for key in ANNOTATION_FIELDS}
    if fields["source_id"] not in sources or fields["class_id"] not in classes:
        raise ValueError("annotation references an undeclared source or class")
    return fields


def check_fields(metadata: dict, expected: dict, message: str) -> None:
    for key, value in expected.items():
        actual = metadata.get(key)
        if type(actual) is not type(value) or actual != value:
            raise ValueError(f"{message}: {key}")


def read_session(path: Path, record: dict, raw_root: Path) -> None:
    directory = path.parent
    metadata = read_object(contained_path(raw_root, path.relative_to(raw_root).as_posix()))
    record["session_id"] = required_text(metadata, "session_id")
    check_fields(metadata, {"schema_version": SCHEMA_VERSION, "recording_status": "completed"}, "unsupported or incomplete session")
    synchronization = require_object(metadata.get("synchronization"), "synchronization")
    record["alignment_status"] = required_text(synchronization, "alignment_status")
    audio = require_object(metadata.get("audio"), "audio")
    check_fields(audio, {"format": "wav", "codec": "pcm_s16le", "channel_count": 1,
                        "bits_per_sample": 16, "complete": True}, "unsupported audio metadata")
    signal_path = contained_path(directory, required_text(audio, "path"))
    signal = read_audio(signal_path)
    record["signals"]["audio"] = signal_info(signal, signal_path, raw_root)
    expected = {key: signal[key] for key in ("sample_rate_hz", "sample_count")}
    check_fields(audio, expected, "WAV differs from session metadata")
    if signal["full_scale_samples"]:
        record["warnings"].append("audio_has_full_scale_samples")

    for name, unit in SENSOR_UNITS.items():
        sensor = metadata.get(name)
        if sensor is None and name == "gyroscope":
            record["warnings"].append("gyroscope_absent")
            continue
        sensor = require_object(sensor, name)
        check_fields(sensor, {"unit": unit, "complete": True, "available": True}, f"invalid {name} metadata")
        signal_path = contained_path(directory, required_text(sensor, "path"))
        signal = read_sensor(signal_path)
        record["signals"][name] = signal_info(signal, signal_path, raw_root) | {"unit": unit}
        expected = {key: signal[key] for key in ("event_count", "first_timestamp_ns", "last_timestamp_ns")}
        check_fields(sensor, expected, f"{name} CSV differs from session metadata")
        invalid_count = sensor.get("invalid_event_count")
        if type(invalid_count) is not int or invalid_count < 0:
            raise ValueError(f"invalid event count missing or malformed for {name}")
        record["signals"][name]["invalid_event_count"] = invalid_count
        if invalid_count:
            record["warnings"].append(f"{name}_discarded_events")


def signal_info(signal: dict, path: Path, root: Path) -> dict:
    return signal | {"path": path.relative_to(root).as_posix(), "bytes": path.stat().st_size}


def exclude_duplicates(records: list[dict]) -> bool:
    duplicates = defaultdict(list)
    for record in records:
        if record.get("session_id"):
            duplicates["session_id", record["session_id"]].append(record)
        for name, signal in record["signals"].items():
            key = "audio" if name == "audio" else "sensor"
            duplicates[key, signal["sha256"]].append(record)
    conflicting_vehicles = False
    for (field, _), group in duplicates.items():
        if len({record["metadata_path"] for record in group}) > 1:
            if len({record["vehicle_id"] for record in group if "vehicle_id" in record}) > 1:
                conflicting_vehicles = True
            for record in group:
                reason = f"duplicate_{field}"
                if reason not in record["errors"]:
                    record["errors"].append(reason)
    return conflicting_vehicles


def scan_sessions(root: Path, sources: dict, classes: dict, annotations: dict) -> list[dict]:
    records = []
    for path in sorted(root.rglob("session_metadata.json")):
        record = {
            "metadata_path": path.relative_to(root).as_posix(), "signals": {}, "errors": [], "warnings": [],
        }
        try:
            read_session(path, record, root)
        except INPUT_ERRORS as error:
            record["errors"].append(f"invalid_session: {error}")
        session_id = record.get("session_id")
        if session_id is not None and session_id not in annotations:
            record["errors"].append("annotation_missing")
        elif session_id is not None:
            annotation = annotations[session_id]
            try:
                record.update(validate_annotation(annotation, sources, classes))
                if annotation.get("quality_review") != "accepted":
                    record["errors"].append("quality_review_not_accepted")
            except ValueError as error:
                record["errors"].append(f"invalid_annotation: {error}")
        records.append(record)
    return records


def recording_conflicts(annotations: dict) -> list[str]:
    vehicles = defaultdict(set)
    for annotation in annotations.values():
        if isinstance(annotation, dict):
            recording, vehicle = annotation.get("recording_id"), annotation.get("vehicle_id")
            if isinstance(recording, str) and isinstance(vehicle, str) and recording and vehicle:
                vehicles[recording].add(vehicle)
    return sorted(recording for recording, ids in vehicles.items() if len(ids) > 1)


def summary(records: list[dict]) -> dict:
    return {
        "sessions": len(records),
        "vehicles": len({record["vehicle_id"] for record in records}),
        "source_recordings": len({record["recording_id"] for record in records}),
        "audio_seconds": round(sum(record["signals"]["audio"]["duration_seconds"] for record in records), 6),
        "sensor_events": {
            name: sum(record["signals"].get(name, {}).get("event_count", 0) for record in records)
            for name in SENSOR_UNITS
        },
        "signal_bytes": sum(signal["bytes"] for record in records for signal in record["signals"].values()),
        "sample_rates_hz": dict(sorted(Counter(record["signals"]["audio"]["sample_rate_hz"] for record in records).items())),
    }


def audit(root: Path, seed: int) -> dict:
    blockers = []
    sources, classes, annotations = {}, {}, {}
    if not root.is_dir():
        blockers.append("raw_root_missing_or_not_a_directory")
    else:
        try:
            sources, classes, annotations = read_annotations(root)
        except INPUT_ERRORS as error:
            blockers.append(f"invalid_or_missing_manifest: {error}")
    records = scan_sessions(root, sources, classes, annotations)
    if exclude_duplicates(records):
        blockers.append("duplicate signals assigned to multiple vehicles; review their provenance")
    eligible = [record for record in records if not record["errors"]]
    if not eligible:
        blockers.append("no_eligible_sessions")
    if conflicts := recording_conflicts(annotations):
        blockers.append(f"source recordings assigned to multiple vehicles: {', '.join(conflicts)}")
    if not blockers:
        try:
            assignments = split_by_vehicle(eligible, set(classes), seed)
        except ValueError as error:
            blockers.append(str(error))
        else:
            for record in eligible:
                record["split"] = assignments[record["vehicle_id"]]

    return {
        "status": "blocked" if blockers else "split_ready",
        "blockers": blockers,
        "schema_version": SCHEMA_VERSION,
        "preparation": PREPARATION,
        "python_version": python_version(),
        "seed": seed,
        "split_group_key": "vehicle_id",
        "split_search_attempts": SEARCH_ATTEMPTS,
        "target_vehicle_percent": TARGET_PERCENT,
        "sources": sources,
        "classes": classes,
        "inventory": {
            "discovered_sessions": len(records), "excluded_sessions": len(records) - len(eligible),
            "annotation_ids_without_session": sorted(set(annotations) - {record.get("session_id") for record in records}),
        },
        "eligible": summary(eligible),
        "by_class": {
            label: summary([record for record in eligible if record["class_id"] == label]) for label in sorted(classes)
        },
        "splits": split_statistics(eligible, classes) if not blockers else {},
        "sessions": records,
    }


def split_statistics(records: list[dict], classes: dict) -> dict:
    statistics = {}
    for name in TARGET_PERCENT:
        group = [record for record in records if record["split"] == name]
        statistics[name] = summary(group) | {
            "by_class": {
                tag: summary([record for record in group if record["class_id"] == tag]) for tag in sorted(classes)
            }
        }
    return statistics


def prepare_session(root: Path, staging: Path, target: Path, record: dict) -> dict:
    prepared = {}
    for name, signal in record["signals"].items():
        source = contained_path(root, signal["path"])
        suffix = ".f32le" if name == "audio" else ".csv"
        destination = target / (name + suffix)
        if name == "audio":
            with destination.open("xb") as handle:
                derived = read_audio(source, handle.write)
        else:
            with destination.open("x", encoding="utf-8", newline="") as handle:
                writer = csv.writer(handle, lineterminator="\n")
                writer.writerow(SENSOR_COLUMNS)
                derived = read_sensor(source, writer.writerow)
        if derived["sha256"] != signal["sha256"] or (
            name == "audio" and derived["sample_rate_hz"] != signal["sample_rate_hz"]
        ):
            raise ValueError(f"signal changed during preparation: {signal['path']}")
        prepared[name] = destination.relative_to(staging).as_posix()
    return prepared


def serialize(report: dict) -> str:
    return json.dumps(report, ensure_ascii=False, indent=2, allow_nan=False) + "\n"


def publish(root: Path, output: Path, report: dict) -> dict:
    if output.is_relative_to(root) or root.is_relative_to(output):
        raise ValueError("output must be separate from the raw input tree")
    if output.exists():
        raise FileExistsError(f"output already exists: {output}")
    output.parent.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(dir=output.parent) as temp:
        staging = Path(temp) / "prepared"
        staging.mkdir()
        sessions = []
        for index, record in enumerate(report["sessions"], start=1):
            if "split" in record:
                target = staging / record["split"] / f"{index:06d}"
                target.mkdir(parents=True)
                record = record | {"prepared": prepare_session(root, staging, target, record)}
            sessions.append(record)
        prepared_report = report | {"status": "prepared", "sessions": sessions}
        (staging / "report.json").write_text(serialize(prepared_report), encoding="utf-8")
        if output.exists():
            raise FileExistsError(f"output already exists: {output}")
        staging.rename(output)
    return prepared_report


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("root", type=Path, help="directory of original Android sessions and manifest.json")
    parser.add_argument("--seed", type=int, default=42, help="seed for reproducible vehicle splits")
    parser.add_argument("--output", type=Path, help="new directory for derived signals and report.json")
    args = parser.parse_args()
    root = args.root.resolve()
    report = audit(root, args.seed)
    if args.output is not None and report["status"] == "split_ready":
        try:
            report = publish(root, args.output.resolve(), report)
        except INPUT_ERRORS as error:
            parser.exit(1, f"Preparation failed: {error}\n")
    print(serialize(report), end="")
    return 2 if report["status"] == "blocked" else 0


if __name__ == "__main__":
    raise SystemExit(main())
