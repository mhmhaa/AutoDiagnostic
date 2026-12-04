"""Measure transfer from Conect2ai's stand MFCCs to held-out vehicle recordings."""

import argparse
import csv
import platform
import struct
import subprocess
import tempfile
import zipfile
from collections import Counter, defaultdict
from concurrent.futures import ThreadPoolExecutor
from dataclasses import dataclass
from pathlib import Path

import librosa
import numpy as np
import torch
from torch import nn

from ml.audio_model import CLIP_FRACTION, MIN_CENTERED_RMS
from ml.experiment_fault_expansion import external_probes, read_json, write_json
from ml.prepare_rashmi_audio_dataset import sha256
from ml.signals import PCM16_SCALE, contained_path
from ml.train_audio_model import metrics


RATE = 22_050
FRAME = 256
HOP = 441
COEFFICIENTS = 13
MEL_BANDS = 32
FRAMES = RATE // HOP + 1
PRE_EMPHASIS = 0.98
STAND_CLASSES = {"Normal": "healthy", "Escorregamento": "belt_issue", "Sem_P1": "misfire", "Sem_P1P4": "misfire"}
SEEDS = (42, 43, 44)
EPOCHS = 65
PRETRAIN_EPOCHS = 20
BATCH = 32
BENCH_BATCH_WEIGHT = 0.25
METHODS = ("road_only", "joint", "pretrained_then_road")
REJECTED = "insufficient_data"


@dataclass(frozen=True)
class Example:
    id: str
    source: str
    label: str
    group: str | None
    windows: tuple[np.ndarray | None, np.ndarray | None, np.ndarray | None]
    # The first window is the central second, used during fitting.


def features(window: np.ndarray) -> np.ndarray:
    signal = np.concatenate((window[:1], window[1:] - PRE_EMPHASIS * window[:-1]))
    matrix = librosa.feature.mfcc(y=signal, sr=RATE, n_mfcc=COEFFICIENTS, n_fft=FRAME, hop_length=HOP,
                                  win_length=FRAME, n_mels=MEL_BANDS, fmin=0.0, fmax=None)
    return librosa.util.normalize(matrix, axis=1).astype(np.float32)


def extract(path: Path, ffmpeg: str) -> tuple[np.ndarray | None, ...]:
    pcm = subprocess.run(
        [ffmpeg, "-nostdin", "-v", "error", "-xerror", "-i", str(path), "-map", "0:a:0", "-ac", "1",
         "-af", "aresample=resampler=soxr:precision=20", "-ar", str(RATE), "-c:a", "pcm_s16le", "-f", "s16le", "pipe:1"],
        timeout=30, check=True, capture_output=True,
    ).stdout
    waveform = np.frombuffer(pcm, dtype="<i2")
    if waveform.size < RATE:
        return (None, None, None)
    room = waveform.size - RATE
    cached = {}
    for offset in dict.fromkeys(room * p // 4 for p in (2, 1, 3)):
        window = waveform[offset:offset + RATE]
        samples = window.astype(np.float32) / PCM16_SCALE
        pass_level = np.std(samples, dtype=np.float64) >= MIN_CENTERED_RMS
        fraction = np.mean((window == -PCM16_SCALE) | (window == PCM16_SCALE - 1))
        cached[offset] = features(samples) if pass_level and fraction < CLIP_FRACTION else None
    unique = tuple(cached.values())
    return unique + (None,) * (3 - len(unique))


def bench_features(csv_path: Path, audit_path: Path) -> tuple[np.ndarray, list[str], dict]:
    audit = read_json(audit_path)
    if sha256(csv_path.read_bytes()) != audit["sha256"]:
        raise ValueError("the stand CSV does not match the previous source audit")
    arrays, targets = [], []
    with csv_path.open(encoding="utf-8-sig", newline="") as handle:
        for row in csv.DictReader(handle):
            if row["class"] not in STAND_CLASSES:
                continue
            data = row["mfcc"]
            if "..." in data:
                raise ValueError(f"truncated MFCC for {row['filename']}")
            vector = np.fromstring(data.replace("[", " ").replace("]", " "), dtype=np.float32, sep=" ")
            if vector.size != COEFFICIENTS * FRAMES or not np.isfinite(vector).all():
                raise ValueError(f"bad MFCC shape or values in {row['filename']}")
            arrays.append(vector.reshape(COEFFICIENTS, FRAMES))
            targets.append(STAND_CLASSES[row["class"]])
    if len({a.tobytes() for a in arrays}) != len(arrays):
        raise ValueError("duplicate MFCC in the selected stand clips")
    return np.stack(arrays), targets, audit


class SmallMfccModel(nn.Module):
    def __init__(self, mean: torch.Tensor, scale: torch.Tensor, class_count: int):
        super().__init__()
        self.register_buffer("mean", mean)
        self.register_buffer("scale", scale)
        self.encoder = nn.Sequential(nn.Conv1d(COEFFICIENTS, 24, 5, padding=2), nn.ReLU(),
                                     nn.Conv1d(24, 24, 3, padding=1), nn.ReLU())
        self.head = nn.Linear(48, class_count)

    def forward(self, vectors: torch.Tensor) -> torch.Tensor:
        encoded = self.encoder((vectors - self.mean) / self.scale)
        return self.head(torch.cat((encoded.mean(dim=2), encoded.std(dim=2, unbiased=False)), dim=1))


def recover_kaggle_waveforms(audit: Path, target: Path) -> dict[str, Path]:
    """Restore only the two audited class ranges from the locally cached ZIP."""
    tail = (audit / "kaggle-archive-tail.bin").read_bytes()
    end_index = tail.rindex(b"PK\x05\x06")
    _, disk, directory_disk, _, _, directory_size, directory_start, comment_size = struct.unpack_from(
        "<4s4H2LH", tail, end_index
    )
    if disk or directory_disk or comment_size or end_index + 22 != len(tail):
        raise ValueError("unexpected layout for the cached Kaggle archive")
    ranges = read_json(audit / "kaggle-idle-screening-ranges.json")
    files = read_json(audit / "kaggle-idle-screening.json")["files"]
    with tempfile.TemporaryFile() as backing:
        for label, (start, end) in ranges.items():
            parts = sorted((int(path.stem.rsplit("-", 1)[-1]), path)
                           for path in audit.glob(f"kaggle-{label}-*.part"))
            cursor = start
            for offset, path in parts:
                if offset != cursor:
                    raise ValueError(f"missing archived bytes for {label} at {cursor}")
                backing.seek(offset)
                cursor += backing.write(path.read_bytes())
            if cursor != end:
                raise ValueError(f"incomplete cached range for {label}")
        backing.seek(directory_start + directory_size - end_index)
        backing.write(tail)
        result = {}
        with zipfile.ZipFile(backing) as archive:
            for row in files:
                name = row["file"]
                path = target / row["dataset_label"] / Path(name).name
                path.parent.mkdir(parents=True, exist_ok=True)
                path.write_bytes(archive.read(name))  # zipfile verifies the stored CRC
                result[path.name] = path
    return result


def examples(data: Path, manifest: dict, ffmpeg: str, native_kaggle: dict) -> tuple[dict, list[Example]]:
    originals = data / "source_audit/catalog_v1/engine-sounds-originals"
    verified = read_json(data / "fault_expansion_v1/external_evaluation.json")
    outside_paths = {row["path"] for row in verified["files"]}
    inputs = []
    for row in manifest["clips"]:
        if row["dataset"] == "rashmi":
            path = contained_path(data / "rashmi_raw", row["source_path"])
        elif row["dataset"] == "engine_sounds":
            source = Path(row["source_path"])
            path = contained_path(originals, f"{source.parent.parent.name}/{source.name}")
        else:
            raise ValueError(f"unknown source: {row['dataset']}")
        if sha256(path.read_bytes()) != row["source_sha256"]:
            raise ValueError(f"unexpected source digest: {path.name}")
        inputs.append((row["split"], row["source_recording"], path, row["dataset"], row["class_id"], row["group"]))
    for probe in external_probes(data):
        file_id = probe.path.relative_to(data).as_posix()
        if file_id in outside_paths:
            path = native_kaggle.get(probe.path.name, probe.path) if probe.source == "Car Diagnostics Dataset" else probe.path
            inputs.append(("external", file_id, path, probe.source, probe.label, probe.group))
    if sum(split == "external" for split, *_ in inputs) != len(outside_paths):
        raise ValueError("external split differs from the original audit")

    def process(item):
        split, file_id, path, source, label, group = item
        return split, Example(file_id, source, label, group, extract(path, ffmpeg))

    # Initialize librosa and its caches before decoding/featurizing in parallel.
    split, first = process(inputs[0])
    subsets = defaultdict(list, {split: [first]})
    with ThreadPoolExecutor(max_workers=6) as pool:
        for split, example in pool.map(process, inputs[1:]):
            subsets[split].append(example)
    return {key: subsets[key] for key in ("train", "validation", "test")}, subsets["external"]


class Evaluation:
    def __init__(self, examples_: list[Example], classes: tuple[str, ...]):
        self.rows = examples_
        self.classes = classes
        self.actual = np.array([classes.index(row.label) for row in examples_])
        vectors, owners = [], []
        for index, row in enumerate(examples_):
            for window in row.windows:
                if window is not None:
                    vectors.append(window)
                    owners.append(index)
        self.vectors = torch.from_numpy(np.stack(vectors))
        self.owners = np.asarray(owners)
        self.counts = np.bincount(self.owners, minlength=len(examples_))

    @torch.inference_mode()
    def predict(self, model: SmallMfccModel) -> tuple[np.ndarray, np.ndarray]:
        probabilities = np.zeros((len(self.rows), len(self.classes)), dtype=np.float64)
        scores = torch.cat([model(x).softmax(1) for x in self.vectors.split(192)]).numpy()
        np.add.at(probabilities, self.owners, scores)
        probabilities /= np.maximum(1, self.counts[:, None])
        indices = np.where(self.counts > 0, probabilities.argmax(axis=1), len(self.classes))
        return indices, probabilities


def train_model(method: str, seed: int, road_x: torch.Tensor, road_y: torch.Tensor, stand_x: torch.Tensor,
                stand_y: torch.Tensor, validation: Evaluation) -> tuple[SmallMfccModel, dict]:
    torch.manual_seed(seed)
    mean = road_x.mean((0, 2))[:, None]
    scale = road_x.std((0, 2), unbiased=False)[:, None].clamp_min(1e-6)
    model = SmallMfccModel(mean, scale, len(validation.classes))
    if method == "pretrained_then_road":
        _, local_labels = stand_y.unique(sorted=True, return_inverse=True)
        pretrain = SmallMfccModel(mean, scale, int(local_labels.max()) + 1)
        optimizer = torch.optim.AdamW(pretrain.parameters(), lr=0.002)
        for _ in range(PRETRAIN_EPOCHS):
            for batch in torch.randperm(len(stand_y)).split(BATCH):
                optimizer.zero_grad()
                nn.functional.cross_entropy(pretrain(stand_x[batch]), local_labels[batch]).backward()
                optimizer.step()
        model.encoder.load_state_dict(pretrain.encoder.state_dict())

    optimizer = torch.optim.AdamW(model.parameters(), lr=0.002, weight_decay=0.001)
    best_key = (-1.0, -float("inf"))
    for epoch in range(1, EPOCHS + 1):
        for batch in torch.randperm(len(road_y)).split(BATCH):
            optimizer.zero_grad()
            loss = nn.functional.cross_entropy(model(road_x[batch]), road_y[batch])
            if method == "joint":
                stand_batch = torch.randint(len(stand_y), (len(batch),))
                auxiliary = nn.functional.cross_entropy(model(stand_x[stand_batch]), stand_y[stand_batch])
                loss = (1 - BENCH_BATCH_WEIGHT) * loss + BENCH_BATCH_WEIGHT * auxiliary
            loss.backward()
            optimizer.step()
        predicted, scores = validation.predict(model)
        result = metrics(validation.actual, predicted, validation.classes)
        usable = validation.counts > 0
        nll = float(-np.log(scores[usable, validation.actual[usable]].clip(1e-9)).mean())
        key = (result["macro"]["f1"], -nll)
        if key > best_key:
            best_key = key
            state = {name: tensor.clone() for name, tensor in model.state_dict().items()}
            selected = {"seed": seed, "epoch": epoch, "validation": result, "validation_nll": nll}
    model.load_state_dict(state)
    return model.eval(), selected


def evaluate(evaluation: Evaluation, model: SmallMfccModel) -> tuple[dict, list[dict]]:
    decisions, probabilities = evaluation.predict(model)
    classes = evaluation.classes
    rows = [{"file": row.id, "source": row.source, "label": row.label, "group": row.group,
             "decision": (*classes, REJECTED)[index], "windows": int(n),
             "score": float(probabilities[i, index]) if n else None}
            for i, (row, index, n) in enumerate(zip(evaluation.rows, decisions, evaluation.counts))]
    return metrics(evaluation.actual, decisions, classes), rows


def experiment(data: Path, output: Path, ffmpeg: str, use_native_kaggle: bool = False) -> None:
    output.mkdir(parents=True, exist_ok=False)
    torch.set_num_threads(1)
    torch.use_deterministic_algorithms(True)
    manifest_path = data / "fault_expansion_v1/six_class_prepared/report.json"
    manifest = read_json(manifest_path)
    classes = tuple(manifest["classes"])
    lab = data / "source_audit/repair_cases_v2"
    bench, labels, bench_audit = bench_features(lab / "tinyml-features-verified.csv", lab / "tinyml-full-audit.json")
    with tempfile.TemporaryDirectory(dir=output) as temp:
        native = recover_kaggle_waveforms(data / "source_audit", Path(temp)) if use_native_kaggle else {}
        parts, outside = examples(data, manifest, ffmpeg, native)
    fit_rows = [row for row in parts["train"] if row.windows[0] is not None]
    if {row.label for row in fit_rows} != set(classes):
        raise ValueError("usable training recordings must cover all classes")
    road_x = torch.from_numpy(np.stack([row.windows[0] for row in fit_rows]))
    road_y = torch.tensor([classes.index(row.label) for row in fit_rows])
    stand_x = torch.from_numpy(bench)
    stand_y = torch.tensor([classes.index(label) for label in labels])
    if {a.numpy().tobytes() for a in road_x} & {a.tobytes() for a in bench}:
        raise ValueError("identical lab and road MFCC")
    validation, test, external = (Evaluation(rows, classes) for rows in (parts["validation"], parts["test"], outside))
    print(f"Prepared {len(fit_rows)} training WAVs, {len(labels)} stand windows and {len(outside)} external recordings.",
          flush=True)
    report = {"runtime": {"python": platform.python_version(), "librosa": librosa.__version__, "torch": str(torch.__version__),
                          "numpy": np.__version__, "ffmpeg": subprocess.check_output([ffmpeg, "-version"],
                                                                                     text=True).splitlines()[0]},
              "manifest_sha256": sha256(manifest_path.read_bytes()), "stand_source_sha256": bench_audit["sha256"],
              "native_kaggle_files": len(native),
              "frontend": {"sample_rate": RATE, "fft": FRAME, "hop": HOP, "mel_bands": MEL_BANDS,
                           "coefficients": COEFFICIENTS, "frames": FRAMES, "pre_emphasis": PRE_EMPHASIS},
              "classes": classes, "stand_training_counts": dict(Counter(labels)),
              "train_actual_counts": dict(Counter(row.label for row in fit_rows)),
              "excluded_road_train_pcm_quality": [row.id for row in parts["train"] if row.windows[0] is None],
              "sizes": {**{split: len(rows) for split, rows in parts.items()}, "external": len(outside)},
              "fit": {"seeds": SEEDS, "epochs": EPOCHS, "pretraining_epochs": PRETRAIN_EPOCHS,
                      "joint_bench_loss_weight": BENCH_BATCH_WEIGHT, "batch_size": BATCH}, "methods": {}}
    predictions = {}
    for method in METHODS:
        fitted = [train_model(method, seed, road_x, road_y, stand_x, stand_y, validation) for seed in SEEDS]
        selected, info = max(fitted, key=lambda choice: (choice[1]["validation"]["macro"]["f1"],
                                                         -choice[1]["validation_nll"]))
        test_metrics, test_rows = evaluate(test, selected)
        external_metrics, external_rows = evaluate(external, selected)
        external_labels = defaultdict(Counter)
        for row in external_rows:
            external_labels[(row["source"], row["label"])][row["decision"]] += 1
        record = {"selection": info, "test": test_metrics, "external": external_metrics,
                  "external_counts": [{"source": key[0], "label": key[1], "decisions": dict(counts)}
                                      for key, counts in sorted(external_labels.items())],
                  "parameters": sum(p.numel() for p in selected.parameters()),
                  "all_seeds": [details | {"test": evaluate(test, model)[0], "external": evaluate(external, model)[0]}
                                for model, details in fitted]}
        report["methods"][method] = record
        predictions[method] = {"test": test_rows, "external": external_rows}
        checkpoint = output / f"{method}.pt"
        torch.save({"classes": classes, "state_dict": selected.state_dict(), "frontend": report["frontend"],
                    "seed": info["seed"], "epoch": info["epoch"]}, checkpoint)
        record["checkpoint_sha256"] = sha256(checkpoint.read_bytes())
        print(f"{method}: test macro F1 {test_metrics['macro']['f1']:.3f}; "
              f"external accuracy {external_metrics['accuracy_counting_unknown_as_incorrect']:.3f}", flush=True)
    write_json(output / "evaluation.json", report)
    write_json(output / "predictions.json", predictions)


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("data", type=Path)
    parser.add_argument("output", type=Path)
    parser.add_argument("--ffmpeg", default="ffmpeg")
    parser.add_argument("--native-kaggle", action="store_true", help="verify on the original cached Kaggle WAVs")
    args = parser.parse_args()
    experiment(args.data.resolve(), args.output.resolve(), args.ffmpeg, args.native_kaggle)


if __name__ == "__main__":
    main()
