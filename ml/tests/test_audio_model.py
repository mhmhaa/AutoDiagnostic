import unittest
import wave
from pathlib import Path
from tempfile import TemporaryDirectory

import numpy as np

from ml.audio_model import InsufficientAudio, wav_features
from ml.train_audio_model import apply_threshold, metrics, validation_threshold


class AcousticDecisionTests(unittest.TestCase):
    def test_quiet_nonsilent_wav_is_refused_before_spectral_normalization(self):
        with TemporaryDirectory() as directory:
            path = Path(directory) / "quiet.wav"
            with wave.open(str(path), "wb") as wav:
                wav.setparams((1, 2, 16_000, 0, "NONE", "not compressed"))
                wav.writeframes(np.tile(np.array([1, -1], dtype="<i2"), 8_000).tobytes())
            with self.assertRaisesRegex(InsufficientAudio, "too quiet"):
                wav_features(path)

    def test_missing_and_invalid_file_are_insufficient(self):
        with TemporaryDirectory() as directory:
            path = Path(directory) / "missing.wav"
            with self.assertRaises(InsufficientAudio):
                wav_features(path)
            path.write_bytes(b"invalid file header")
            with self.assertRaises(InsufficientAudio):
                wav_features(path)

    def test_rejection_remains_in_actual_class_support(self):
        actual = np.array([0, 0, 1, 1])
        indices = np.array([0, 1, 0, 1])
        scores = np.array([0.75, 0.52, 0.65, 0.9])
        threshold = validation_threshold(actual, scores, indices)
        result = metrics(actual, apply_threshold(scores, indices, threshold))
        self.assertEqual(result["confusion_matrix"]["counts"], [[1, 0, 1], [0, 1, 1]])
        self.assertEqual(result["by_class"]["healthy"]["recall"], 0.5)
        self.assertEqual(result["by_class"]["misfire"]["precision"], 1.0)
        self.assertEqual(result["coverage"], 0.5)

    def test_threshold_is_inclusive(self):
        self.assertEqual(apply_threshold(np.array([0.75]), np.array([1]), 0.75).tolist(), [1])

    def test_four_class_confusion_puts_rejections_in_the_last_column(self):
        classes = ("healthy", "misfire", "tappet_issue", "belt_issue")
        actual = np.array([0, 1, 2, 3])
        indices = np.array([1, 1, 2, 3])
        predicted = apply_threshold(np.array([0.4, 0.8, 0.9, 0.9]), indices, 0.7, len(classes))
        matrix = metrics(actual, predicted, classes)["confusion_matrix"]
        self.assertEqual(matrix["predicted"], [*classes, "unknown"])
        self.assertEqual(matrix["counts"], [[0, 0, 0, 0, 1], [0, 1, 0, 0, 0],
                                            [0, 0, 1, 0, 0], [0, 0, 0, 1, 0]])
