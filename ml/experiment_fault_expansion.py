"""Train exploratory six- and eight-class audio models on audited recordings."""

import argparse
import json
import shutil
import subprocess
import tempfile
from collections import Counter, defaultdict
from dataclasses import dataclass
from itertools import combinations
from pathlib import Path
from random import Random

import numpy as np
import torch

from ml.audio_model import MIN_CENTERED_RMS, RATE, WINDOW, InsufficientAudio, audio_features, load_model
from ml.prepare_audio_dataset import statistics
from ml.prepare_rashmi_audio_dataset import DECODER_ARGS, anchors, contains_aligned, decode, sha256
from ml.signals import PCM16_SCALE, contained_path
from ml.train_audio_model import train


CATALOG = "https://www.kaggle.com/datasets/zeyadzsm/engine-sounds"
LABELS = {
    "Vacuum leak": "intake_air_leak",
    "Exhaust leak": "exhaust_leak",
    "Chain Noise": "timing_chain_noise",
    "Alternator Bearing Noise": "alternator_bearing_noise",
}
SEED = 42
HELD_OUT_PER_CLASS = 2
AUDIT_RATE = RATE // 4
NEAR_MATCH = 0.94
LAG_TOLERANCE = AUDIT_RATE // 40


@dataclass(frozen=True)
class Probe:
    path: Path
    source: str
    label: str
    group: str | None = None


def read_json(path: Path) -> dict:
    return json.loads(path.read_text(encoding="utf-8"))


def write_json(path: Path, value: dict) -> None:
    path.write_text(json.dumps(value, ensure_ascii=False, indent=2, allow_nan=False) + "\n", encoding="utf-8")


def external_probes(data: Path) -> list[Probe]:
    audit = data / "source_audit"
    probes = []
    for row in read_json(data / "rashmi_audio_v1/external_vafd.json")["clips"]:
        group = row["source_group"]
        label = "intake_air_leak" if group == "vacuum leak" else "exhaust_leak"
        path = data / "vafd_unknown_raw" / row["filename"]
        if sha256(path.read_bytes()) != row["sha256"]:
            raise ValueError(f"VAFD file changed: {path}")
        probes.append(Probe(path, "VAFD", label, group))
    for id_, label, group in ((390744, "exhaust_leak", "Audi A4"), (843896, "intake_air_leak", "Volvo 240")):
        probes.append(Probe(audit / f"repair_sources_v1/freesound-{id_}.mp3", "Freesound", label, group))
    bmw_labels = {"air leak": "intake_air_leak", "air leak engine inside cabin": "intake_air_leak",
                  "normal engine inside cabin": "healthy"}
    for row in read_json(audit / "catalog_v1/ai-mechanic-bmw-audit.json")["files"]:
        if row["label"] in bmw_labels:
            path = audit / "catalog_v1/ai-mechanic-wavs" / row["file"]
            probes.append(Probe(path, "AI Mechanic", bmw_labels[row["label"]], "BMW M54B25"))
    for row in read_json(audit / "kaggle-idle-screening.json")["files"]:
        source_label = row["dataset_label"]
        path = audit / "kaggle-idle-wavs" / source_label / Path(row["file"]).name
        label = {"normal_engine_idle": "healthy", "serpentine_belt": "belt_issue"}[source_label]
        probes.append(Probe(path, "Car Diagnostics Dataset", label))
    return probes


def decode_probe(path: Path, ffmpeg: str) -> bytes:
    return subprocess.run(
        [ffmpeg, "-nostdin", "-v", "error", "-xerror", "-i", str(path), *DECODER_ARGS, "pipe:1"],
        check=True, capture_output=True, timeout=30,
    ).stdout


def downsample(pcm: bytes) -> np.ndarray:
    samples = np.frombuffer(pcm, "<i2")
    return samples[:len(samples) // 4 * 4].reshape(-1, 4).mean(axis=1)


def audit_queries(pcm: bytes) -> tuple[tuple[bytes, ...], list[tuple[int, np.ndarray]]]:
    signal = downsample(pcm)
    queries = []
    for part in (1, 2, 3):
        offset = (len(signal) - AUDIT_RATE) * part // 4
        query = signal[offset:offset + AUDIT_RATE].copy()
        query -= query.mean()
        norm = np.linalg.norm(query)
        if norm >= PCM16_SCALE * MIN_CENTERED_RMS * np.sqrt(AUDIT_RATE):
            queries.append((offset, query / norm))
    return anchors(np.frombuffer(pcm, "<i2")), queries


def overlap_scores(target: bytes, candidates: dict) -> dict:
    """Detect exact excerpts and repeated, consistently aligned high correlations."""
    signal = downsample(target)
    if len(signal) < AUDIT_RATE:
        return {}
    fft_size = 1 << (len(signal) + AUDIT_RATE - 2).bit_length()
    spectrum = np.fft.rfft(signal, fft_size)
    sums = np.r_[0, np.cumsum(signal)]
    squared_sums = np.r_[0, np.cumsum(signal ** 2)]
    totals = sums[AUDIT_RATE:] - sums[:-AUDIT_RATE]
    energies = squared_sums[AUDIT_RATE:] - squared_sums[:-AUDIT_RATE] - totals ** 2 / AUDIT_RATE
    norms = np.sqrt(np.maximum(0, energies))
    informative = norms >= PCM16_SCALE * MIN_CENTERED_RMS * np.sqrt(AUDIT_RATE)
    matches = {}
    for key, (exact, queries) in candidates.items():
        if any(contains_aligned(target, anchor) for anchor in exact):
            matches[key] = "exact_half_second"
            continue
        aligned = []
        for offset, query in queries:
            correlation = np.fft.irfft(spectrum * np.fft.rfft(query[::-1], fft_size), fft_size)
            numerators = correlation[AUDIT_RATE - 1:len(signal)]
            peaks = np.divide(numerators, norms, out=np.zeros_like(numerators), where=informative)
            peak = int(np.argmax(np.abs(peaks)))
            score = abs(float(peaks[peak]))
            if score >= NEAR_MATCH:
                aligned.append((peak - offset, score))
        paired = [min(a[1], b[1]) for a, b in combinations(aligned, 2) if abs(a[0] - b[0]) <= LAG_TOLERANCE]
        if paired:
            matches[key] = round(max(paired), 6)
    return matches


def prepare_variant(path: Path, rashmi_path: Path, rashmi: dict, clips: list, labels: tuple[str, ...],
                    audit_file: Path) -> None:
    with tempfile.TemporaryDirectory(dir=path.parent) as temp:
        staging = Path(temp) / "prepared"
        staging.mkdir()
        rows = [row | {"dataset": "rashmi"} for row in rashmi["clips"]]
        for row in rows:
            original = contained_path(rashmi_path, row["prepared_path"])
            target = staging / row["prepared_path"]
            target.parent.mkdir(parents=True, exist_ok=True)
            shutil.copyfile(original, target)
        for label in labels:
            candidates = sorted((clip for clip in clips if clip.label == label), key=lambda clip: clip.path.name)
            if len(candidates) < 2 * HELD_OUT_PER_CLASS + 3:
                raise ValueError(f"too few distinct recordings for the exploratory class {label}")
            Random(f"{SEED}:{label}").shuffle(candidates)
            for index, clip in enumerate(candidates):
                split = ("validation" if index < HELD_OUT_PER_CLASS else
                         "test" if index < 2 * HELD_OUT_PER_CLASS else "train")
                relative = Path(split) / label / clip.path.with_suffix(".f32le").name
                target = staging / relative
                target.parent.mkdir(parents=True, exist_ok=True)
                target.write_bytes((np.frombuffer(clip.pcm, "<i2").astype("<f4") / PCM16_SCALE).tobytes())
                rows.append(clip.row | {"dataset": "engine_sounds", "prepared_path": relative.as_posix(),
                                        "split": split, "group": f"engine_sounds:{clip.path.name}"})
        classes = [*rashmi["classes"], *labels]
        write_json(staging / "report.json", rashmi | {
            "source": {"rashmi": rashmi["source"], "engine_sounds": {"url": CATALOG, "version": 4}},
            "classes": classes,
            "clips": rows,
            "total": statistics(rows),
            "by_class": {label: statistics([row for row in rows if row["class_id"] == label]) for label in classes},
            "preparation": {"rashmi": rashmi["preparation"], "seed": SEED, "held_out_per_new_class": HELD_OUT_PER_CLASS,
                            "code_sha256": sha256(Path(__file__).read_bytes()),
                            "overlap_audit_sha256": sha256(audit_file.read_bytes())},
            "integrity": {"split_unit": "observed recording, original Rashmi split preserved",
                          "independent_by_vehicle": None},
        })
        staging.rename(path)


def probe_features(pcm: bytes) -> np.ndarray:
    samples = np.frombuffer(pcm, "<i2")
    offset = max(0, (len(samples) - WINDOW) // 2)
    window = samples[offset:offset + WINDOW].astype(np.float32) / PCM16_SCALE
    features = audio_features(window)
    if np.std(window, dtype=np.float64) < MIN_CENTERED_RMS:
        raise InsufficientAudio("signal too quiet for acoustic analysis")
    return features


def evaluate_external(data: Path, probes: list, checkpoints: dict, output: Path) -> None:
    rows = []
    for probe, pcm in probes:
        row = {"source": probe.source, "path": probe.path.relative_to(data).as_posix(),
               "label": probe.label, "group": probe.group, "pcm_sha256": sha256(pcm), "decisions": {}}
        try:
            features = torch.from_numpy(probe_features(pcm))[None]
        except InsufficientAudio as error:
            row["quality_error"] = str(error)
            row["decisions"] = dict.fromkeys(checkpoints, {"label": "insufficient_data", "score": None})
        else:
            for name, (model, checkpoint) in checkpoints.items():
                with torch.inference_mode():
                    score, index = model(features).softmax(dim=1)[0].max(dim=0)
                label = checkpoint["classes"][int(index)] if float(score) >= checkpoint["threshold"] else "unknown"
                row["decisions"][name] = {"label": label, "score": float(score)}
        rows.append(row)
    counts = defaultdict(Counter)
    for row in rows:
        for model, decision in row["decisions"].items():
            counts[(row["source"], row["label"], model)][decision["label"]] += 1
    write_json(output / "external_evaluation.json", {
        "counts": [{"source": source, "label": label, "model": model, "outcomes": dict(outcomes)}
                   for (source, label, model), outcomes in sorted(counts.items())],
        "files": rows,
    })


def experiment(data: Path, output: Path, ffmpeg: str) -> None:
    output.mkdir(parents=True, exist_ok=False)
    catalog = data / "source_audit/catalog_v1"
    reviewed = catalog / "engine-sounds-reviewed-candidates.json"
    clips = []
    for row in read_json(reviewed)["records"]:
        if row["status"] != "research_candidate" or row["source_label"] not in LABELS:
            continue
        path = contained_path(catalog / "engine-sounds-originals",
                              f'{row["source_label"]}/{Path(row["source_file"]).name}')
        clip = decode(path, LABELS[row["source_label"]], ffmpeg)
        if clip.row["source_sha256"] != row["sha256"] or clip.quality_error:
            raise ValueError(f"audited file changed or is unusable: {path}")
        clip.row["source_path"] = row["source_file"]
        clips.append(clip)

    candidate_queries = {clip.path.name: audit_queries(clip.pcm) for clip in clips}
    rashmi_path = data / "rashmi_prepared_v1"
    rashmi = read_json(rashmi_path / "report.json")
    conflicts = []
    excluded = set()
    for row in rashmi["clips"]:
        samples = np.fromfile(contained_path(rashmi_path, row["prepared_path"]), dtype="<f4")
        pcm = (samples * PCM16_SCALE).astype("<i2").tobytes()
        if sha256(pcm) != row["audio"]["sha256"]:
            raise ValueError(f"Rashmi file changed: {row['prepared_path']}")
        matches = overlap_scores(pcm, candidate_queries)
        if matches:
            excluded.update(matches)
            conflicts.append({"rashmi": row["source_recording"], "engine_sounds": matches})
    for clip in clips:
        others = {name: query for name, query in candidate_queries.items() if name != clip.path.name}
        matches = overlap_scores(clip.pcm, others)
        if matches:
            excluded.update([clip.path.name, *matches])
            conflicts.append({"engine_sounds_target": clip.path.name, "engine_sounds": matches})
    eligible = [clip for clip in clips if clip.path.name not in excluded]
    used_queries = {clip.path.name: candidate_queries[clip.path.name] for clip in eligible}
    probes = []
    external_matches = []
    excluded_groups = set()
    for probe in external_probes(data):
        pcm = decode_probe(probe.path, ffmpeg)
        probes.append((probe, pcm))
        matches = overlap_scores(pcm, used_queries)
        if matches:
            excluded_groups.add((probe.source, probe.group or probe.path.name))
            external_matches.append({"file": probe.path.name, "source": probe.source, "engine_sounds": matches})
    audit_file = output / "overlap_audit.json"
    write_json(audit_file, {
        "reviewed_manifest_sha256": sha256(reviewed.read_bytes()), "candidates": len(clips),
        "eligible_counts": dict(Counter(clip.label for clip in eligible)),
        "rashmi_comparisons": len(clips) * len(rashmi["clips"]),
        "external_comparisons": len(eligible) * len(probes),
        "near_match_correlation": NEAR_MATCH, "excluded_candidates": sorted(excluded),
        "overlap_within_training_sources": conflicts, "external_matches": external_matches,
    })

    models = {"current_android": load_model(data / "rashmi_audio_v1/model.pt")}
    for name, labels in (("six_class", tuple(LABELS.values())[:2]), ("eight_class", tuple(LABELS.values()))):
        prepared = output / f"{name}_prepared"
        prepare_variant(prepared, rashmi_path, rashmi, eligible, labels, audit_file)
        run = output / name
        report = train(prepared, run, compare_class_weights=True)
        result = report["held_out_test"]["with_rejection"]
        print(f"{name}: {result['accuracy_counting_unknown_as_incorrect']:.3f} accuracy, "
              f"{result['macro']['f1']:.3f} macro F1", flush=True)
        models[name] = load_model(run / "model.pt")
    evaluate_external(data, [(probe, pcm) for probe, pcm in probes
                             if (probe.source, probe.group or probe.path.name) not in excluded_groups], models, output)


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("data", type=Path)
    parser.add_argument("output", type=Path)
    parser.add_argument("--ffmpeg", default="ffmpeg")
    args = parser.parse_args()
    experiment(args.data.resolve(), args.output.resolve(), args.ffmpeg)


if __name__ == "__main__":
    main()
