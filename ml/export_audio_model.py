"""Export the trained dense classifier to LiteRT and verify its outputs on desktop."""

import argparse
import hashlib
import json
import tempfile
from importlib.metadata import version
from pathlib import Path
from time import perf_counter_ns

import flatbuffers
import numpy as np
import tflite
import torch
from ai_edge_litert.interpreter import Interpreter
from torch import nn

from ml.audio_model import FEATURES, AcousticClassifier, load_model


LOGIT_ATOL = 1e-4
CONFIDENCE_ATOL = 1e-5
BENCHMARK_RUNS = 500
MODEL_IDENTITIES = {
    ("healthy", "misfire"): ("kwerimoto_acoustic_classifier", "1.0"),
    ("healthy", "misfire", "tappet_issue", "belt_issue"): ("rashmi_acoustic_classifier", "2.0-experimental"),
    ("healthy", "misfire", "tappet_issue", "belt_issue", "intake_air_leak", "exhaust_leak"):
        ("fault_expansion_acoustic_classifier", "3.0-pilot"),
}


def offsets(builder: flatbuffers.Builder, values: list[int]) -> int:
    builder.StartVector(4, len(values), 4)
    for value in reversed(values):
        builder.PrependUOffsetTRelative(value)
    return builder.EndVector()


def serialize_model(model: AcousticClassifier) -> bytes:
    """Write float32 FULLY_CONNECTED ops, fusing the ReLU and training normalization."""
    builder = flatbuffers.Builder()
    tflite.BufferStart(builder)
    buffers = [tflite.BufferEnd(builder)]
    tensors = []
    operators = []

    def tensor(name: str, shape: tuple[int, ...], values: np.ndarray | None = None) -> int:
        buffer = 0
        if values is not None:
            data = builder.CreateByteVector(np.asarray(values, dtype="<f4").tobytes())
            tflite.BufferStart(builder)
            tflite.BufferAddData(builder, data)
            buffers.append(tflite.BufferEnd(builder))
            buffer = len(buffers) - 1
        shape_offset = builder.CreateNumpyVector(np.asarray(shape, dtype="<i4"))
        name_offset = builder.CreateString(name)
        tflite.TensorStart(builder)
        tflite.TensorAddName(builder, name_offset)
        tflite.TensorAddShape(builder, shape_offset)
        tflite.TensorAddType(builder, tflite.TensorType.FLOAT32)
        tflite.TensorAddBuffer(builder, buffer)
        tensors.append(tflite.TensorEnd(builder))
        return len(tensors) - 1

    input_tensor = tensor("spectral_features", (1, FEATURES))
    previous = input_tensor
    linear_layers = [layer for layer in model.layers if isinstance(layer, nn.Linear)]
    for index, layer in enumerate(linear_layers):
        weights = layer.weight.detach().double().numpy()
        bias = layer.bias.detach().double().numpy()
        if index == 0:
            # W * ((x - mean) / scale) + b = (W / scale) * x + (b - (W / scale) * mean).
            weights = weights / model.scale.double().numpy()
            bias = bias - weights @ model.mean.double().numpy()
        weight_tensor = tensor(f"weights_{index}", weights.shape, weights)
        bias_tensor = tensor(f"bias_{index}", bias.shape, bias)
        is_output = index == len(linear_layers) - 1
        result = tensor("logits" if is_output else "hidden", (1, layer.out_features))
        inputs = builder.CreateNumpyVector(np.asarray([previous, weight_tensor, bias_tensor], dtype="<i4"))
        outputs = builder.CreateNumpyVector(np.asarray([result], dtype="<i4"))
        tflite.FullyConnectedOptionsStart(builder)
        tflite.FullyConnectedOptionsAddFusedActivationFunction(
            builder, tflite.ActivationFunctionType.NONE if is_output else tflite.ActivationFunctionType.RELU,
        )
        options = tflite.FullyConnectedOptionsEnd(builder)
        tflite.OperatorStart(builder)
        tflite.OperatorAddOpcodeIndex(builder, 0)
        tflite.OperatorAddInputs(builder, inputs)
        tflite.OperatorAddOutputs(builder, outputs)
        tflite.OperatorAddBuiltinOptionsType(builder, tflite.BuiltinOptions.FullyConnectedOptions)
        tflite.OperatorAddBuiltinOptions(builder, options)
        operators.append(tflite.OperatorEnd(builder))
        previous = result

    input_vector = builder.CreateNumpyVector(np.asarray([input_tensor], dtype="<i4"))
    output_vector = builder.CreateNumpyVector(np.asarray([previous], dtype="<i4"))
    tensor_vector = offsets(builder, tensors)
    operator_vector = offsets(builder, operators)
    tflite.SubGraphStart(builder)
    tflite.SubGraphAddTensors(builder, tensor_vector)
    tflite.SubGraphAddInputs(builder, input_vector)
    tflite.SubGraphAddOutputs(builder, output_vector)
    tflite.SubGraphAddOperators(builder, operator_vector)
    subgraph = tflite.SubGraphEnd(builder)

    tflite.OperatorCodeStart(builder)
    tflite.OperatorCodeAddBuiltinCode(builder, tflite.BuiltinOperator.FULLY_CONNECTED)
    tflite.OperatorCodeAddDeprecatedBuiltinCode(builder, tflite.BuiltinOperator.FULLY_CONNECTED)
    tflite.OperatorCodeAddVersion(builder, 1)
    opcode = tflite.OperatorCodeEnd(builder)
    subgraphs = offsets(builder, [subgraph])
    opcodes = offsets(builder, [opcode])
    model_buffers = offsets(builder, buffers)
    tflite.ModelStart(builder)
    tflite.ModelAddVersion(builder, 3)
    tflite.ModelAddSubgraphs(builder, subgraphs)
    tflite.ModelAddOperatorCodes(builder, opcodes)
    tflite.ModelAddBuffers(builder, model_buffers)
    builder.Finish(tflite.ModelEnd(builder), file_identifier=b"TFL3")
    return bytes(builder.Output())


def verify(model_bytes: bytes, model: AcousticClassifier, features: np.ndarray, threshold: float) -> dict:
    interpreter = Interpreter(model_content=model_bytes, num_threads=1)
    interpreter.allocate_tensors()
    inputs, = interpreter.get_input_details()
    outputs, = interpreter.get_output_details()
    classes = model.layers[-1].out_features
    if list(inputs["shape"]) != [1, FEATURES] or list(outputs["shape"]) != [1, classes]:
        raise ValueError("the exported tensor shapes do not match the model")
    if inputs["dtype"] != np.float32 or outputs["dtype"] != np.float32:
        raise ValueError("expected float32 input and output")

    def invoke(row: np.ndarray) -> np.ndarray:
        interpreter.set_tensor(inputs["index"], row[None])
        interpreter.invoke()
        return interpreter.get_tensor(outputs["index"])[0]

    with torch.inference_mode():
        expected = model(torch.from_numpy(features)).numpy()
    actual = np.stack([invoke(row) for row in features])
    np.testing.assert_allclose(actual, expected, rtol=0, atol=LOGIT_ATOL)
    expected_prob = torch.from_numpy(expected).softmax(dim=1).numpy()
    actual_prob = torch.from_numpy(actual).softmax(dim=1).numpy()
    np.testing.assert_allclose(actual_prob, expected_prob, rtol=0, atol=CONFIDENCE_ATOL)
    np.testing.assert_array_equal(actual_prob.argmax(axis=1), expected_prob.argmax(axis=1))
    np.testing.assert_array_equal(actual_prob.max(axis=1) >= threshold, expected_prob.max(axis=1) >= threshold)

    times = []
    for _ in range(BENCHMARK_RUNS):
        start = perf_counter_ns()
        invoke(features[0])
        times.append((perf_counter_ns() - start) / 1e6)
    return {
        "scope": "desktop LiteRT CPU, one feature vector, excludes audio frontend",
        "litert_version": version("ai-edge-litert"),
        "test_records": len(features),
        "logit_absolute_tolerance": LOGIT_ATOL,
        "probability_absolute_tolerance": CONFIDENCE_ATOL,
        "max_logit_absolute_difference": float(np.max(np.abs(actual - expected))),
        "max_probability_absolute_difference": float(np.max(np.abs(actual_prob - expected_prob))),
        "all_classes_and_rejection_decisions_match": True,
        "threads": 1,
        "benchmark_runs": BENCHMARK_RUNS,
        "median_ms": float(np.median(times)),
        "p95_ms": float(np.percentile(times, 95)),
    }


def export(run: Path) -> dict:
    target = run / "android"
    if target.exists():
        raise FileExistsError(f"export already exists: {target}")
    report_bytes = (run / "evaluation.json").read_bytes()
    report = json.loads(report_bytes)
    checkpoint_path = run / "model.pt"
    checkpoint_hash = hashlib.sha256(checkpoint_path.read_bytes()).hexdigest()
    features_path = run / "test_features.npy"
    if checkpoint_hash != report["checkpoint_sha256"]:
        raise ValueError("the checkpoint checksum disagrees with the evaluation report")
    if hashlib.sha256(features_path.read_bytes()).hexdigest() != report["test_features_sha256"]:
        raise ValueError("the test-feature checksum disagrees with the evaluation report")
    model, checkpoint = load_model(checkpoint_path)
    identity = MODEL_IDENTITIES.get(tuple(checkpoint["classes"]))
    if identity is None or checkpoint["classes"] != report["classes"]:
        raise ValueError("the checkpoint class order does not match a supported Android model")
    model_id, model_version = identity
    if report.get("model_version") in {"3.1-playback-pilot", "3.2-reliability-pilot"}:
        if model_version != "3.0-pilot":
            raise ValueError("the updated pilot must preserve the six-class model")
        model_version = report["model_version"]
    model_bytes = serialize_model(model)
    torch.set_num_threads(1)
    features = np.load(features_path, allow_pickle=False)
    test_count = sum(report["split_counts"]["test"].values())
    if features.shape != (test_count, FEATURES) or features.dtype != np.float32 or not np.isfinite(features).all():
        raise ValueError("expected finite float32 features for every tested recording")
    parity = verify(model_bytes, model, features, checkpoint["threshold"])
    manifest = {
        "schema_version": "1.0",
        "model_id": model_id,
        "model_version": model_version,
        "pipeline_id": "acoustic_spectrum",
        "pipeline_version": checkpoint["frontend"]["version"],
        "run_id": report["run_id"],
        "use": "exploratory_audio_only",
        "model": "model.tflite",
        "model_sha256": hashlib.sha256(model_bytes).hexdigest(),
        "model_bytes": len(model_bytes),
        "source_checkpoint_sha256": checkpoint_hash,
        "evaluation_report_sha256": hashlib.sha256(report_bytes).hexdigest(),
        "source": report["source"],
        "independent_by_vehicle": report["independent_by_vehicle"],
        "input": {"name": "spectral_features", "shape": [1, FEATURES], "dtype": "float32"},
        "output": {"name": "logits", "shape": [1, len(checkpoint["classes"])], "dtype": "float32"},
        "classes": checkpoint["classes"],
        "frontend": checkpoint["frontend"],
        "normalization": "included in the exported first layer",
        "decision": {"probabilities": "softmax over logits; maximum is an uncalibrated score",
                     "threshold": checkpoint["threshold"], "below_threshold": "unknown",
                     "invalid_or_poor_input": "insufficient_data"},
        "export": {"operators": ["FULLY_CONNECTED"], "flatbuffers": version("flatbuffers"),
                   "tflite_schema": version("tflite")},
        "parity": parity,
    }
    with tempfile.TemporaryDirectory(dir=run) as staging:
        output = Path(staging) / "android"
        output.mkdir()
        (output / "model.tflite").write_bytes(model_bytes)
        (output / "manifest.json").write_text(json.dumps(manifest, indent=2) + "\n", encoding="utf-8")
        output.rename(target)
    return manifest


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("run", type=Path)
    args = parser.parse_args()
    manifest = export(args.run)
    print(json.dumps({key: manifest[key] for key in ("model_bytes", "model_sha256", "parity")}, indent=2))


if __name__ == "__main__":
    main()
