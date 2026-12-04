import unittest
from pathlib import Path

import numpy as np

from ml.prepare_rashmi_audio_dataset import (
    PUBLISHED_COUNTS, Clip, allocate, anchors, duplicate_groups, select, sha256,
)


def clip(name, label, samples):
    pcm = samples.tobytes()
    fingerprint = sha256(pcm)
    row = {"source_sha256": fingerprint, "audio": {"sha256": fingerprint, "center_sha256": name}}
    return Clip(Path(name), label, pcm, anchors(samples), row, None)


class RashmiPreparationTests(unittest.TestCase):
    def test_offset_overlap_with_conflicting_labels_discards_entire_group(self):
        rng = np.random.default_rng(42)
        samples = rng.integers(-1000, 1000, 52_100, dtype="<i2")
        clips = [
            clip("healthy_001.wav", "healthy", samples[:40_000]),
            clip("misfire_001.wav", "misfire", samples[12_100:]),
        ]
        groups = duplicate_groups(clips)
        self.assertEqual([len(group) for group in groups], [2])
        eligible, exclusions = select(groups)
        self.assertFalse(any(eligible.values()))
        self.assertEqual([row["reason"] for row in exclusions], ["conflicting_labels"] * 2)

    def test_allocation_is_stable_and_keeps_each_group_in_one_split(self):
        eligible = {label: [(f"{label}_{i}", None) for i in range(10)] for label in PUBLISHED_COUNTS}
        assignments = allocate(eligible)
        reordered = {label: list(reversed(entries)) for label, entries in eligible.items()}
        self.assertEqual(assignments, allocate(reordered))
        self.assertEqual(len({group for _, group, _ in assignments}), len(assignments))
        for label in PUBLISHED_COUNTS:
            self.assertEqual({split for split, group, _ in assignments if group.startswith(label + "_")},
                             {"train", "validation", "test"})
