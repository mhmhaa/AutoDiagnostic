import unittest

import numpy as np

from ml.audio_model import InsufficientAudio, WINDOW, audio_features
from ml.train_multiwindow_audio import extract, rejection_threshold


class MultiwindowAudioTests(unittest.TestCase):
    def test_windows_with_no_signal_are_skipped(self):
        samples = np.zeros(3 * WINDOW, dtype=np.float32)
        tone = np.tile(np.array([0, 0.125, 0, -0.125], dtype=np.float32), WINDOW // 4)
        samples[WINDOW // 2:WINDOW + WINDOW // 2] = tone
        features, hashes = extract(samples, (1, 3))
        np.testing.assert_array_equal(features, audio_features(tone))
        self.assertEqual(len(hashes), 1)

    def test_minimum_length_uses_one_window(self):
        samples = np.tile(np.array([0.125, -0.125], dtype=np.float32), WINDOW // 2)
        _, hashes = extract(samples, (1, 2, 3))
        self.assertEqual(len(hashes), 1)

    def test_silence_is_rejected(self):
        with self.assertRaises(InsufficientAudio):
            extract(np.zeros(3 * WINDOW, dtype=np.float32), (1, 2, 3))

    def test_cutoff_uses_external_validation_without_rejecting_most_known_audio(self):
        labels = np.zeros(10, dtype=int)
        scores = np.array([0.6, *([0.8] * 9)])
        outside = np.array([0.65, 0.7])
        cutoff = rejection_threshold(labels, scores, labels, outside)
        self.assertEqual(int((scores >= cutoff).sum()), 9)
        self.assertFalse((outside >= cutoff).any())
