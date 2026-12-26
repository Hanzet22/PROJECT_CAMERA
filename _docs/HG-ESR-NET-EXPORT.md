# HG-ESR-NET → PROJECT_CAMERA model export guide

PROJECT_CAMERA's reconstruction studio (`net.sourceforge.opencamera.reconstruction`)
runs HG-ESR-NET models **on-device** through ONNX Runtime
(`com.microsoft.onnxruntime:onnxruntime-android`). The app loads any
`*.onnx` file from `app/src/main/assets/models/` (preferring the
`hg_esr_*` naming convention). This document shows how to produce such a
file from any checkpoint HG-ESR-NET can load.

## How the app uses the model (reconstruction, not upscale)

The studio's default mode is **MODEL_RECONSTRUCT**:

1. the capture is capped to `maxInputDimension` (default 768 px) with the
   selected classical kernel;
2. the model runs over the capped capture (tiled, overlap-feathered,
   reflection-padded — same behavior as HG-ESR-NET's
   `inference_realesrgan.py`);
3. the model output is resampled **back to the capture resolution** with
   the selected kernel, so the network contributes restored detail
   (denoise / deblur / artifact recovery) at native resolution;
4. a fidelity slider (0–100 %) blends the reconstruction against the
   original capture.

Only the explicit *reconstruct + upscale* mode keeps the model's native
output size. Because of step 3, **any** SR checkpoint (x1 restoration
models, x2, x3, x4…) is usable in reconstruction mode; scale never changes
the delivered image size there.

## Export script

Requirements: the HG-ESR-NET environment (Python 3.10+, `pip install -r
requirements.txt`) plus `onnx` and a PyTorch ≥ 2.6 build. All Spandrel
architectures (the primary HG-ESR-NET loader) are fully convolutional, so
they export to ONNX directly.

Save as `export_hgesr_onnx.py` next to your checkpoint and run:

```bash
python export_hgesr_onnx.py --model_path weights/your_model.pth \
    --out hg_esr_reconstruct.onnx
```

```python
#!/usr/bin/env python3
"""Export any HG-ESR-NET-loadable checkpoint to an ONNX file that the
PROJECT_CAMERA reconstruction studio can run on-device.

Uses Spandrel - HG-ESR-NET's primary architecture loader - for model
detection, then embeds the metadata keys the Android bridge reads
(source / arch / scale).
"""
import argparse

import torch
from spandrel import ModelLoader


def main() -> None:
    ap = argparse.ArgumentParser()
    ap.add_argument("--model_path", required=True, help=".pth/.safetensors/.ckpt checkpoint")
    ap.add_argument("--out", required=True, help="output .onnx path")
    ap.add_argument("--opset", type=int, default=19, help="ONNX opset (18-21 work with ORT 1.32)")
    args = ap.parse_args()

    loaded = ModelLoader().load_from_file(args.model_path)
    model = loaded.model.eval()
    scale = int(loaded.scale)
    arch = getattr(loaded.architecture, "name", str(loaded.architecture))

    dummy = torch.rand(1, 3, 64, 64)
    with torch.no_grad():
        torch.onnx.export(
            model,
            dummy,
            args.out,
            opset_version=args.opset,
            input_names=["input"],
            output_names=["output"],
            dynamic_axes={
                "input": {0: "batch", 2: "height", 3: "width"},
                "output": {0: "batch", 2: "height", 3: "width"},
            },
        )

    # Embed the metadata the PROJECT_CAMERA bridge reports in its UI.
    import onnx

    m = onnx.load(args.out)
    for key, value in (
        ("source", "HG-ESR-NET"),
        ("arch", arch),
        ("scale", str(scale)),
    ):
        prop = m.metadata_props.add()
        prop.key = key
        prop.value = value
    onnx.save(m, args.out)
    print(f"exported {args.out} (arch={arch}, scale={scale}x)")


if __name__ == "__main__":
    main()
```

Notes:

- `dynamic_axes` keeps height/width dynamic, which is what the app expects
  (it tiles at runtime). If the model cannot be exported with dynamic axes,
  export fixed at your training resolution instead — the app detects
  fixed-size inputs from the session and resamples to that canonical size
  automatically.
- For checkpoints Spandrel does not recognize, load with HG-ESR-NET's
  `archs2/` fallback registry first (or pass `--arch` through
  `inference_realesrgan.py` to confirm the architecture name) and construct
  the same `nn.Module` for export.

## Verify the export through HG-ESR-NET itself

HG-ESR-NET has a dedicated ONNXRuntime path (`load_onnx_model()`), so the
exported file can be double-checked with the tool that will consume it in
production:

```bash
python inference_realesrgan.py -i check/ --model_path hg_esr_reconstruct.onnx -o results/
```

If HG-ESR-NET reconstructs the check images correctly, the file is good for
the app.

## Install into the app

```bash
mkdir -p app/src/main/assets/models
cp hg_esr_reconstruct.onnx app/src/main/assets/models/
```

Then rebuild. The reconstruction studio's status card shows the file name,
architecture, declared scale and tensor layout once the session is ready.
Keep the `hg_esr_` prefix and prefer the name `hg_esr_reconstruct.onnx`
when you ship exactly one model — it is picked first regardless of
alphabetical order.

Model sizes: compact SRVGG/SPAN-style models are 1–10 MB; RRDBNet/ESRGAN
models are 17–67 MB. Assets ship inside the APK, so prefer compact
architectures (or ship models via a later download-manager phase).

## Good reconstruction checkpoints to start from

| Model | Scale | Why |
| --- | --- | --- |
| RealESRGAN_x4plus (official) | 4x | robust blind restoration; in reconstruction mode its output is resampled back to native resolution |
| RealESRGAN_x2plus (official) | 2x | softer reconstruction, faster tiles |
| 1x restoration models on OpenModelDB (e.g. 1x denoisers / SCUNet-style) | 1x | true same-resolution reconstruction; the pipeline skips the back-resample |
| 4x compact anime/photo models from OpenModelDB | 4x | small and fast on-device |

Always check each model's license before redistributing it inside the APK
(the licensing note in HG-ESR-NET's `ATTRIBUTIONS.md` applies).
