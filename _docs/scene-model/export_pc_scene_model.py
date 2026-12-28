#!/usr/bin/env python3
"""Export a reference scene-classification model for PROJECT_CAMERA (pc_scene contract).

TECHNOLOGY_ANALYSIS.md section 11 item 2 - the deliverable is the pipeline, not a
bundled binary: the repo never ships models inside the APK (the Phase 3b/5b
model-optional pattern), so this script generates the drop-in artifacts the
Phase 5 SceneClassifier discovers under app/src/main/assets/models/:

    pc_scene_224.tflite   float32 I/O, NHWC [1,224,224,3], input 0..1
    pc_scene_224.txt      one Indonesian scene label per line, output order

Design (mirrors the contract in TECHNOLOGY_ANALYSIS.md section 10):

1. Backbone: keras MobileNetV2, ImageNet weights, 224x224.
2. Preprocessing head baked INTO the exported graph: the contract feeds 0..1
   floats while MobileNetV2 expects [-1..1] (preprocess_input maps [0..255]
   to [-1..1], i.e. (255x - 127.5)/127.5 = 2x - 1). Exporting y = 2x - 1 as
   the first graph ops keeps the app side untouched.
3. Scene surgery: the ImageNet classifier Dense(1000) is REPLACED by a Dense
   over a curated subset of scene synsets, initialized with the exact weight
   columns of the original classifier. The logits at the selected indices are
   therefore IDENTICAL to the full model's (a linear slice, not a retrain);
   a built-in assertion proves it before export. Softmax lives inside the
   graph, so the exported outputs are already probabilities and the app's
   "softmax only if sum != 1" logic passes them through untouched.
4. Labels: one Indonesian label per output index. Several synsets may back
   the same scene (e.g. two beach synsets) - the top-3 readout can then
   repeat a label, which is expected for a reference model.

Quantization:
  * default                 = dynamic-range int8 (weights int8, float
    activations) - needs no calibration data, keeps the float32 0..1 input;
  * --precision full-int8   = full integer quantization with a representative
    dataset (--calibration-dir with real photos; a deterministic pseudo-random
    set is the documented last resort) - input/output STAY float32 so the
    contract still holds.

Usage:
    pip install tensorflow-cpu        # or tensorflow
    python export_pc_scene_model.py --out-dir ./pc_scene_export
    python export_pc_scene_model.py --precision full-int8 \
        --calibration-dir ./calib_photos --out-dir ./pc_scene_export

Then copy the two artifacts:
    app/src/main/assets/models/pc_scene_224.tflite
    app/src/main/assets/models/pc_scene_224.txt
"""

from __future__ import annotations

import argparse
import json
import sys
import time
from pathlib import Path

import numpy as np

INPUT_SIZE = 224
CLASS_INDEX_URL = "https://storage.googleapis.com/download.tensorflow.org/data/imagenet_class_index.json"

# ---------------------------------------------------------------------------
# Curated scene subset: ImageNet wnid -> Indonesian scene label.
#
# Every wnid was resolved against the canonical ImageNet-1k class index
# (imagenet_class_index.json - the same table keras decode_predictions uses)
# on 2026-12-28 and is asserted again at every run; the index space of
# ImageNet-1k is frozen, so these pairs are stable. Extend the set by adding
# (verified!) wnids here.
# ---------------------------------------------------------------------------
SCENE_SYNONYMS: dict[str, tuple[str, ...]] = {
    # label          -> wnids (canonical English name in the comment)
    "pantai": ("n09428293", "n09421951"),    # seashore, sandbar
    "danau": ("n09332890",),                 # lakeside
    "lembah": ("n09468604",),                # valley
    "gunung berapi": ("n09472597",),         # volcano
    "terumbu karang": ("n09256479",),        # coral reef
    "tebing": ("n09246464", "n09399592"),    # cliff, promontory
    "dermaga": ("n02894605", "n03216828", "n02859443"),  # breakwater, dock, boathouse
    "rumah kaca": ("n03457902",),            # greenhouse, glasshouse
    "toko buku": ("n02871525",),             # bookshop, bookstore
    "restoran": ("n04081281",),              # restaurant, eating house
    "bioskop": ("n03032252",),               # cinema, movie house
    "makanan": ("n07873807", "n07697313", "n07697537", "n07693725"),  # pizza, cheeseburger, hotdog, bagel
}


def log(msg: str) -> None:
    print(f"[scene-export] {msg}", flush=True)


def imagenet_class_index() -> dict[int, tuple[str, str]]:
    """Canonical ImageNet-1k table: index -> (wnid, human name), via the
    canonical URL (cached by tf.keras.utils.get_file after first download)."""
    import tensorflow as tf

    path = tf.keras.utils.get_file(
        origin=CLASS_INDEX_URL, fname="imagenet_class_index.json"
    )
    raw = json.loads(Path(path).read_text())
    table = {int(k): (v[0], v[1]) for k, v in raw.items()}
    if len(table) != 1000:
        raise RuntimeError(f"expected the 1000-class ImageNet table, got {len(table)}")
    return table


def resolve_scene_outputs(class_index: dict[int, tuple[str, str]]) -> tuple[list[int], list[str]]:
    """Resolve the curated wnids to output indices; fail fast on any drift."""
    wnid_to_index = {wnid: idx for idx, (wnid, _name) in class_index.items()}
    indices: list[int] = []
    labels: list[str] = []
    for label, wnids in SCENE_SYNONYMS.items():
        for wnid in wnids:
            if wnid not in wnid_to_index:
                raise RuntimeError(
                    f"wnid {wnid} (label '{label}') not in the ImageNet-1k table - "
                    "the canonical table moved; re-verify SCENE_SYNONYMS"
                )
            idx = wnid_to_index[wnid]
            log(f"  '{label}' <- [{idx:4d}] {wnid} \"{class_index[idx][1]}\"")
            indices.append(idx)
            labels.append(label)
    if len(set(indices)) != len(indices):
        raise RuntimeError("duplicate synset across scene labels")
    return indices, labels


def build_models(scene_indices: list[int]):
    """Full-logit + scene-probability models sharing the frozen trunk, plus a
    verification model proving the Dense-column slice is exact."""
    import tensorflow as tf

    log("loading keras MobileNetV2 (ImageNet weights, 224x224)...")
    base = tf.keras.applications.MobileNetV2(
        input_shape=(INPUT_SIZE, INPUT_SIZE, 3),
        include_top=True,
        weights="imagenet",
    )
    base.trainable = False

    # Locate the final classifier Dense(1000) and the feature tensor feeding it.
    dense = None
    for layer in reversed(base.layers):
        if isinstance(layer, tf.keras.layers.Dense):
            dense = layer
            break
    if dense is None or dense.get_weights()[0].shape[1] != 1000:
        raise RuntimeError("could not locate the ImageNet classifier Dense(1000)")
    kernel, bias = dense.get_weights()  # (1280, 1000), (1000,)
    log(f"classifier Dense \"{dense.name}\" located: kernel {kernel.shape}, bias {bias.shape}")

    feature_model = tf.keras.Model(base.input, dense.input)  # trunk up to the classifier

    # Scene head on the shared trunk; weights = exact columns of the original.
    sub_kernel = kernel[:, scene_indices]  # (1280, N)
    sub_bias = bias[scene_indices]  # (N,)

    inp = tf.keras.Input((INPUT_SIZE, INPUT_SIZE, 3), name="pc_scene_input")
    feats = feature_model(inp * 2.0 - 1.0)  # contract 0..1 -> MobileNetV2 [-1..1], baked in
    probs = tf.keras.layers.Dense(
        len(scene_indices), activation="softmax", name="scene_probs"
    )(feats)
    export_model = tf.keras.Model(inp, probs, name="pc_scene_reference")
    scene_dense = export_model.get_layer("scene_probs")
    scene_dense.set_weights([sub_kernel, sub_bias])

    # Verification model: identical trunk, full classifier vs the scene slice,
    # both pre-activation -> the assertion must hold EXACTLY.
    check_in = tf.keras.Input((INPUT_SIZE, INPUT_SIZE, 3))
    check_feats = feature_model(check_in * 2.0 - 1.0)
    full_logits = tf.keras.layers.Dense(1000, name="full_logits_check")(check_feats)
    sub_logits = tf.keras.layers.Dense(len(scene_indices), name="sub_logits_check")(check_feats)
    check_model = tf.keras.Model(check_in, [full_logits, sub_logits])
    check_model.get_layer("full_logits_check").set_weights([kernel, bias])
    check_model.get_layer("sub_logits_check").set_weights([sub_kernel, sub_bias])

    verify_surgery(check_model, scene_indices)
    return base, export_model


def verify_surgery(check_model, scene_indices: list[int]) -> None:
    """Prove the classifier slice changes nothing but the output selection."""
    rng = np.random.default_rng(20261228)
    grid = np.linspace(0.0, 1.0, INPUT_SIZE, dtype=np.float32)
    yy, xx = np.mgrid[0:INPUT_SIZE, 0:INPUT_SIZE]
    checker = np.broadcast_to(
        ((yy + xx) % 32 < 16)[:, :, None].astype(np.float32), (INPUT_SIZE, INPUT_SIZE, 3)
    ).copy()
    probes = np.stack(
        [
            np.broadcast_to(grid[None, :, None], (INPUT_SIZE, INPUT_SIZE, 3)).copy(),  # ramp
            checker,  # checker
            rng.random((INPUT_SIZE, INPUT_SIZE, 3), dtype=np.float32),  # noise
        ]
    )
    full, sub = check_model.predict(probes, verbose=0)
    diff = np.abs(full[:, scene_indices] - sub).max()
    if diff > 1e-3:
        raise RuntimeError(
            f"scene surgery changed the logits at the selected indices (max diff {diff:.2e})"
        )
    log(f"surgery verified: the slice matches the full classifier at all "
        f"{len(scene_indices)} selected synsets (max |diff| {diff:.2e})")


def representative_dataset(calibration_dir: str | None):
    """Deterministic 224x224 float32 calibration samples: real photos when
    provided, pseudo-random fields otherwise (documented last resort)."""
    import tensorflow as tf

    samples: list[np.ndarray] = []
    if calibration_dir:
        paths = sorted(
            p
            for p in Path(calibration_dir).iterdir()
            if p.suffix.lower() in {".jpg", ".jpeg", ".png", ".webp", ".bmp"}
        )
        if not paths:
            raise RuntimeError(f"no images found in {calibration_dir}")
        for p in paths[:64]:
            raw = tf.io.read_file(str(p))
            img = tf.image.decode_image(raw, channels=3, expand_animations=False)
            img = tf.image.resize(img, (INPUT_SIZE, INPUT_SIZE))
            samples.append((img.numpy() / 255.0).astype(np.float32))
        log(f"calibration: {len(samples)} real photos from {calibration_dir}")
    else:
        rng = np.random.default_rng(20261228)
        for _ in range(32):
            samples.append(rng.random((INPUT_SIZE, INPUT_SIZE, 3), dtype=np.float32))
        log(
            "calibration: no --calibration-dir given, using pseudo-random fields "
            "(real photos strongly recommended for full-int8 accuracy)"
        )

    def generator():
        for s in samples:
            yield [s[None, ...]]

    return generator


def convert(export_model, precision: str, calibration_dir: str | None) -> bytes:
    import tensorflow as tf

    converter = tf.lite.TFLiteConverter.from_keras_model(export_model)
    converter.optimizations = [tf.lite.Optimize.DEFAULT]
    if precision == "full-int8":
        converter.representative_dataset = representative_dataset(calibration_dir)
        converter.target_spec.supported_ops = [tf.lite.OpsSet.TFLITE_BUILTINS_INT8]
        # float32 I/O preserved on purpose - the contract requires it
        converter.inference_input_type = tf.float32
        converter.inference_output_type = tf.float32
    return converter.convert()


def verify_tflite(path: Path, num_outputs: int) -> None:
    """Load the artifact and smoke-test it like the app would."""
    import tensorflow as tf

    log(f"verifying {path.name} with tf.lite.Interpreter...")
    interp = tf.lite.Interpreter(model_path=str(path), num_threads=2)
    interp.allocate_tensors()
    inp = interp.get_input_details()[0]
    out = interp.get_output_details()[0]
    log(f"  input  : \"{inp['name']}\" shape={inp['shape'].tolist()} dtype={np.dtype(inp['dtype'])}")
    log(f"  output : \"{out['name']}\" shape={out['shape'].tolist()} dtype={np.dtype(out['dtype'])}")
    if inp["dtype"] != np.float32 or out["dtype"] != np.float32:
        raise RuntimeError("contract violation: exported I/O must stay float32")
    if list(inp["shape"]) != [1, INPUT_SIZE, INPUT_SIZE, 3]:
        raise RuntimeError(f"unexpected input geometry {inp['shape'].tolist()}")
    if out["shape"][-1] != num_outputs:
        raise RuntimeError("output width does not match the label count")

    rng = np.random.default_rng(7)
    x = rng.random(tuple(inp["shape"]), dtype=np.float32)
    interp.set_tensor(inp["index"], x)
    t0 = time.perf_counter()
    interp.invoke()
    dt_ms = (time.perf_counter() - t0) * 1000.0
    y = interp.get_tensor(out["index"])[0]
    if abs(float(y.sum()) - 1.0) > 1e-3:
        raise RuntimeError("outputs are not probability-normalized")
    top3 = np.argsort(-y)[:3]
    log(f"  invoke ok in {dt_ms:.1f} ms (sandbox CPU), sum(y)={float(y.sum()):.4f}")
    log(f"  synthetic-probe top-3 output indices {top3.tolist()} (labels map 1:1)")


def main() -> int:
    ap = argparse.ArgumentParser(description="PROJECT_CAMERA pc_scene reference model exporter")
    ap.add_argument("--out-dir", default="./pc_scene_export")
    ap.add_argument(
        "--precision", choices=("dynamic-range", "full-int8"), default="dynamic-range"
    )
    ap.add_argument(
        "--calibration-dir", default=None, help="real photos for full-int8 calibration"
    )
    args = ap.parse_args()

    out_dir = Path(args.out_dir)
    out_dir.mkdir(parents=True, exist_ok=True)

    class_index = imagenet_class_index()
    log("resolving curated scene synsets against the ImageNet-1k table:")
    scene_indices, labels = resolve_scene_outputs(class_index)
    log(f"selected {len(scene_indices)} synsets -> {len(set(labels))} scene labels")

    _base, export_model = build_models(scene_indices)

    tflite_bytes = convert(export_model, args.precision, args.calibration_dir)
    model_path = out_dir / "pc_scene_224.tflite"
    model_path.write_bytes(tflite_bytes)
    labels_path = out_dir / "pc_scene_224.txt"
    labels_path.write_text("\n".join(labels) + "\n", encoding="utf-8")

    verify_tflite(model_path, len(labels))
    log(
        f"model  : {model_path} ({model_path.stat().st_size / 1024 / 1024:.2f} MB, "
        f"{args.precision})"
    )
    log(f"labels : {labels_path} ({len(labels)} lines)")
    log(
        "done. copy both files to app/src/main/assets/models/ - the Phase 5 studio "
        "discovers them by filename and reports Ready with the label list."
    )
    return 0


if __name__ == "__main__":
    sys.exit(main())
