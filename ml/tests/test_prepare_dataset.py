import json
import struct
import tempfile
import unittest
from array import array
from pathlib import Path
from unittest.mock import patch

from ml.prepare_dataset import audit, exclude_duplicates, publish, recording_conflicts, validate_annotation
from ml.signals import contained_path, float32_pcm, parse_sensor_event, read_audio
from ml.splitting import TARGET_PERCENT, split_by_vehicle


class InputTests(unittest.TestCase):
    def test_missing_data_blocks_with_zero_counts(self):
        with tempfile.TemporaryDirectory() as temp:
            report = audit(Path(temp) / "absent", seed=42)
        self.assertEqual(report["status"], "blocked")
        self.assertEqual(report["inventory"]["discovered_sessions"], 0)
        self.assertEqual(report["eligible"]["sessions"], 0)
        self.assertFalse(report["splits"])

    def test_duplicate_json_keys_block_the_manifest(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            (root / "manifest.json").write_text('{"sessions": {}, "sessions": {}}', encoding="utf-8")
            report = audit(root, seed=42)
        self.assertTrue(any("duplicate JSON key: sessions" in error for error in report["blockers"]))

    def test_recording_provenance_conflict_is_a_blocker(self):
        rows = {"one": {"recording_id": "same", "vehicle_id": "a"},
                "two": {"recording_id": "same", "vehicle_id": "b"}}
        self.assertEqual(recording_conflicts(rows), ["same"])
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            manifest = {"schema_version": "1.0", "sources": {}, "classes": {}, "sessions": rows}
            (root / "manifest.json").write_text(json.dumps(manifest), encoding="utf-8")
            report = audit(root, seed=42)
        self.assertTrue(any("multiple vehicles" in error for error in report["blockers"]))

    def test_label_requires_documented_evidence(self):
        fields = {"source_id": "s", "vehicle_id": "v", "recording_id": "r", "class_id": "c"}
        with self.assertRaisesRegex(ValueError, "label_evidence"):
            validate_annotation(fields, {"s": {}}, {"c": {}})

    def test_duplicate_signals_flag_both_rows_and_cross_vehicle_conflict(self):
        def row(reference, vehicle, stream):
            return {"metadata_path": reference, "vehicle_id": vehicle, "signals": {stream: {"sha256": "same"}}, "errors": []}

        left, right = row("left", "v1", "accelerometer"), row("right", "v2", "accelerometer")
        self.assertTrue(exclude_duplicates([left, right]))
        self.assertEqual(left["errors"], ["duplicate_sensor"])
        self.assertEqual(right["errors"], ["duplicate_sensor"])

    def test_paths_stay_inside_the_session(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp).resolve()
            self.assertEqual(contained_path(root, "audio/file.wav"), root / "audio" / "file.wav")
            with self.assertRaisesRegex(ValueError, "relative path"):
                contained_path(root, "../file.wav")

    def test_missing_wav_is_refused(self):
        with tempfile.TemporaryDirectory() as temp:
            with self.assertRaises(FileNotFoundError):
                read_audio(Path(temp) / "missing.wav")

    def test_sensor_validation_preserves_time_and_rejects_bad_values(self):
        self.assertEqual(parse_sensor_event(["20", "3", "1", "2", "3"], 10), (20, 3, 1.0, 2.0, 3.0))
        with self.assertRaisesRegex(ValueError, "strictly increasing"):
            parse_sensor_event(["20", "3", "1", "2", "3"], 20)
        with self.assertRaisesRegex(ValueError, "finite"):
            parse_sensor_event(["20", "3", "nan", "2", "3"], 10)

    def test_fixed_pcm_scaling_at_integer_limits(self):
        values = array("h", [-32768, 0, 32767])
        self.assertEqual(struct.unpack("<3f", float32_pcm(values)), (-1.0, 0.0, 32767 / 32768))


class SplitTests(unittest.TestCase):
    def test_stable_group_split_with_class_coverage(self):
        # Abstract grouping inputs exercise the assignment algorithm alone.
        records = [
            {"vehicle_id": str(vehicle), "class_id": label}
            for vehicle in range(10)
            for label in ("A", "B")
            if label == "A" or vehicle in (2, 4, 6, 8)
        ]
        split = split_by_vehicle(records, {"A", "B"}, 42)
        self.assertEqual(split, split_by_vehicle(list(reversed(records)), {"B", "A"}, 42))
        self.assertEqual(set(split), {record["vehicle_id"] for record in records})
        for name in TARGET_PERCENT:
            labels = {row["class_id"] for row in records if split[row["vehicle_id"]] == name}
            self.assertEqual(labels, {"A", "B"})

    def test_multiple_rows_for_one_vehicle_cannot_supply_a_test_set(self):
        records = [{"vehicle_id": "a", "class_id": "A"}] * 20
        with self.assertRaisesRegex(ValueError, "A=1"):
            split_by_vehicle(records, {"A"}, 42)


class OutputTests(unittest.TestCase):
    def test_completed_preparation_publishes_a_report_and_refuses_a_second_run(self):
        with tempfile.TemporaryDirectory() as temp:
            directory = Path(temp).resolve()
            raw, output = directory / "raw", directory / "prepared"
            raw.mkdir()
            report = {"status": "split_ready", "sessions": [{"split": "train"}, {"errors": ["excluded"]}]}
            with patch("ml.prepare_dataset.prepare_session", return_value={}) as prepare_session:
                prepared = publish(raw, output, report)
                prepare_session.assert_called_once()
                with self.assertRaises(FileExistsError):
                    publish(raw, output, report)
            self.assertEqual(prepared["status"], "prepared")
            self.assertEqual(report["status"], "split_ready")
            self.assertEqual(prepared, json.loads((output / "report.json").read_text(encoding="utf-8")))
            self.assertTrue((output / "train" / "000001").is_dir())
            self.assertFalse((output / "train" / "000002").exists())

    def test_failed_preparation_leaves_no_output_and_cannot_overwrite_raw_tree(self):
        with tempfile.TemporaryDirectory() as temp:
            directory = Path(temp).resolve()
            raw, output = directory / "raw", directory / "prepared"
            raw.mkdir()
            report = {"sessions": [{"split": "train"}]}
            with self.assertRaisesRegex(ValueError, "separate"):
                publish(raw, raw / "inside", report)
            with patch("ml.prepare_dataset.prepare_session", side_effect=ValueError("read failed")):
                with self.assertRaisesRegex(ValueError, "read failed"):
                    publish(raw, output, report)
            self.assertFalse(output.exists())
            self.assertEqual(list(directory.iterdir()), [raw])
