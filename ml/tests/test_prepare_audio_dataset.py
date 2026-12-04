import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch

from ml.prepare_audio_dataset import audit, check_split_integrity, load_manifest


class AudioDatasetTests(unittest.TestCase):
    def test_manifest_from_a_different_release_is_rejected(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            (root / "manifest.csv").write_text("file_name,label\n", encoding="utf-8")
            with self.assertRaisesRegex(ValueError, "differs from the KweriMoto revision"):
                load_manifest(root)

    def test_empty_selection_is_blocked(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            with patch("ml.prepare_audio_dataset.load_manifest", return_value=[]):
                report = audit(root)
        self.assertIn("missing_class_in_split", report["blockers"])
        self.assertEqual(report["total"]["clips"], 0)

    def test_all_known_overlap_keys_are_detected(self):
        # Abstract metadata exercises overlap detection without inventing recordings.
        record = {
            "class_id": "healthy",
            "group": "group",
            "source_recording": "recording",
            "source_sha256": "original",
            "audio": {"sha256": "pcm"},
        }
        integrity = check_split_integrity([record | {"split": "train"}, record | {"split": "test"}])
        self.assertEqual(integrity["cross_split"], {
            "group": ["group"], "source_recording": ["recording"],
            "source_sha256": ["original"], "pcm_sha256": ["pcm"],
        })
        self.assertEqual(integrity["repeated_pcm_sha256"], ["pcm"])
        self.assertIsNone(integrity["independent_by_vehicle"])
