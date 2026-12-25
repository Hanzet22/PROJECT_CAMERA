# PROJECT_CAMERA — modernization log

PROJECT_CAMERA is a fork of **Open Camera 1.48.3** by Mark Harman (GPLv3+).
The upstream capture engine — Camera2 controller, HDR/panorama processors,
`ImageSaver`, remote control — is deliberately left untouched, while the
build toolchain and the AndroidX stack around it are modernized, and new
self-contained tools are added in Kotlin under
`net.sourceforge.opencamera.tools`.

## Toolchain (Phase 0)

| Component | Upstream 1.48.3 | This fork |
| --- | --- | --- |
| Android Gradle Plugin | 4.1.0 | **8.13.0** |
| Gradle (wrapper) | 6.5 | **8.14.9** |
| JDK | — | **17** (build + Java/Kotlin JVM target) |
| compileSdk / targetSdk | 29 / 29 | **36 / 36** |
| minSdk | 15 | **29** |
| applicationId | net.sourceforge.opencamera | **com.hanzet22.projectcamera** |
| namespace | net.sourceforge.opencamera | unchanged (source package untouched) |
| version | 1.48.3 (code 80) | **1.48.3-dev2 (code 82)** |

- Scoped storage: `WRITE_EXTERNAL_STORAGE` dropped (minSdk 29 apps use
  MediaStore).
- `android:exported` declared for every component with an intent-filter —
  mandatory since targetSdk 31; without it the APK fails to install on
  Android 12+.
- AGP 8 flips `buildConfig` off by default; re-enabled explicitly.
- AGP 8 also disables **RenderScript compilation** by default; enabled
  explicitly (`buildFeatures.renderScript true`) so the legacy HDR/NR/
  panorama pipeline (`src/main/rs`) keeps compiling until its Phase 3
  migration.
- `res/xml/shortcuts.xml` restored (it was referenced by the manifest but
  missing, which broke the AAPT2 link step).

## Modern AndroidX stack (Phase 1)

- Kotlin **2.5.0** (K2 compiler); Java and Kotlin JVM targets aligned to 17.
- core-ktx **1.18.0** — the newest release whose AAR metadata accepts
  compileSdk 36 + AGP 8.x (1.19+ requires compileSdk 37 and AGP 9.1+),
  appcompat **1.8.0**, lifecycle-runtime-ktx **2.11.1**, Material **1.14.0**,
  kotlinx-coroutines-android **1.11.0**.
- exifinterface **1.4.2**, ZXing core **3.6.0** (Apache-2.0, bumped from
  3.5.4 in the 2026-12-26 dependency verification pass), CameraX
  **1.7.0** (core / camera2 / lifecycle / view).
- New tool screens use a dedicated dark Material 3 theme
  (`Theme.ProjectCamera.Tools`, `pc_tools_*` resources) so the legacy
  camera UI keeps its own styling untouched.

## New tools (Phase 2)

### QR / barcode scanner — `tools.ScannerActivity`

- CameraX Preview + ImageAnalysis pipeline, decoded on-device with a ZXing
  `MultiFormatReader` (QR, DataMatrix, Aztec, PDF417, EAN-13/8, UPC-A/E,
  Code 39/93/128, Codabar, ITF).
- Torch toggle, haptic feedback on detection, copy / open-link / share
  actions, and a 5-item scan history persisted in SharedPreferences.
- Entry points: launcher shortcut **Scan QR / barcode**, quick settings tile
  (`tools.ScanCodeTileService`), or the intent action
  `com.hanzet22.projectcamera.action.SCAN_CODE`.

### Camera sensor inspector — `tools.SensorInspectorActivity`

- Zero-permission Camera2 diagnostics: per camera it reports facing,
  hardware level, sensor orientation and geometry (pixel array, physical
  size, megapixels), max JPEG output, focal lengths, apertures, minimum
  focus distance, zoom ratio range (API 30+), AE compensation range, sync
  max latency, available capabilities and the logical/physical
  multi-camera layout.
- **Copy full report** dumps everything to the clipboard.
- Entry points: launcher shortcut, or the intent action
  `com.hanzet22.projectcamera.action.SENSOR_INSPECTOR`.

## HG-ESR-NET reconstruction pipeline (Phase 3)

New self-contained stack under `net.sourceforge.opencamera.reconstruction`
(Kotlin) that integrates [HG-ESR-NET](https://github.com/Hanzet22/HG-ESR-NET)
as a **reconstruction** engine — deliberately not an upscaler:

### Resampling engine (Phase 3a) — `ResampleKernel` / `BitmapResampler`

- 8 separable kernels evaluated from canonical formulations:
  **Lanczos 3-lobe / 2-lobe** (windowed sinc), **Mitchell-Netravali**
  (B=C=1/3), **Catmull-Rom** (B=0, C=1/2), cubic B-spline, Hermite,
  bilinear and box.
- Two-pass separable convolution with normalized weight tables,
  premultiplied-alpha float pipeline, alpha-safe unpremultiply, kernel
  stretching on minification, and banded processing that bounds the
  intermediate buffer to ~48 MB.

### Reconstruction semantics (Phase 3b) — `ReconstructionEngine` / `ReconstructionPipeline`

- Default `MODEL_RECONSTRUCT`: the HG-ESR-NET model pass runs over the
  capture and its output is resampled **back** to the capture resolution
  with the selected kernel — the network contributes restored detail
  (denoise / deblur / artifact recovery) at native resolution. Keeping
  the model output size is an explicit `MODEL_REFINE_UPSCALE` opt-in;
  `CLASSICAL_RESAMPLE` drives the pure resampler.
- `HgesrOnnxEngine` runs any ONNX model exported from HG-ESR-NET through
  **ONNX Runtime 1.32.0** (XNNPACK EP with CPU fallback), mirroring the
  Python `inference_realesrgan.py` behavior: tiled inference with
  reflection padding + feathered overlap, half-tile OOM recovery,
  NCHW/NHWC + fixed/dynamic input detection, `scale` metadata key.
- Models are discovered in `assets/models/` (`hg_esr_*` preferred) and
  are not bundled with the APK; the export workflow is documented in
  `_docs/HG-ESR-NET-EXPORT.md` (Spandrel → torch.onnx.export, dynamic H/W,
  verification through HG-ESR-NET's own ONNXRuntime path).

### Reconstruction studio (Phase 3c) — `ReconstructionActivity`

- Photo-picker input (no storage permission), share-in via ACTION_SEND,
  mode/kernel/tile/cap/fidelity controls, per-tile progress,
  before/after preview, MediaStore save (Pictures/ProjectCamera, JPEG q95)
  and share.
- Entry points: launcher shortcut **Reconstruction studio**, the intent
  action `com.hanzet22.projectcamera.action.RECONSTRUCT`, or sharing an
  image into the app.

### Phase 3 wiring fix (2026-12-26)

The Phase 3b/3c commits shipped the Kotlin/layout sources but the
announced wiring never landed in the diffs (commit messages claimed it
did) — CI was red on `dev/modernize` since 2026-12-25, failing on the
missing ONNX Runtime import and the undefined `pc_recon_*` string
resources. Fixed by actually adding: the
`onnxruntime-android 1.32.0` dependency, the `pc_recon_*` strings, the
manifest registration (RECONSTRUCT + share-in) and the launcher
shortcut. Also fixed a latent compile error: `ReconstructionActivity.kt`
referenced `R` without the required `net.sourceforge.opencamera.R`
import.

### Dependency verification pass (2026-12-26)

Checked against Google Maven / Maven Central metadata: CameraX 1.7.0,
Material 1.14.0, lifecycle 2.11.1, coroutines 1.11.0, appcompat 1.8.0,
exifinterface 1.4.2 and ONNX Runtime 1.32.0 are the newest stable lines
(alpha/RC lines deliberately excluded); ZXing core bumped 3.5.4 → 3.6.0
(latest stable, Dec 2026; the `MultiFormatReader` API used by the
scanner is unchanged).

### CI repair: RenderScript toolchain + real compile errors (2026-12-26)

CI stayed red after the wiring fix, and reproducing the build locally
(full JDK 17 + SDK 36) exposed the complete failure chain — every run
died in ~50 s at `:app:compileDebugRenderscript`, which masked all of
the following:

1. **ubuntu-latest no longer ships libncurses5** — the RenderScript
   compiler (`llvm-rs-cc`, build-tools 35) links `libncurses.so.5` +
   `libtinfo.so.5` **transitively** (through `libLLVM_android.so` /
   `libclang_android.so`), and AGP does not propagate `LD_LIBRARY_PATH`,
   so the libraries must be installed system-wide. The CI workflow gets
   an install step (apt when available, otherwise the jammy .debs
   extracted into `/usr/lib` + ldconfig). NOTE: pushing that workflow
   edit is blocked for the GitHub App (no `workflows` permission) — the
   exact YAML is posted in PR #1; apply it manually or re-scope the App.
2. **`ReconstructionActivity.kt`**: the class KDoc contained the literal
   `image/*` — Kotlin block comments **nest** (unlike Java), so it
   opened a second comment level and the entire file became one
   unclosed comment ("Syntax error: Unclosed comment" at EOF).
3. **`HgesrOnnxEngine.kt`**: ONNX Runtime Android exposes custom model
   metadata via `OnnxModelMetadata.getCustomMetadata()` (verified
   against the 1.32.0 AAR with javap) — the non-existent
   `customMetadataMap` broke the scale/arch/source metadata lookups.
4. **`BitmapResampler.kt`**: `filterScale` was `Double` (1.0/scale) and
   fed a Double division into `kernel.weight(Float)`.
5. **`MyApplicationInterface.java`**: `MediaMetadataRetriever.release()`
   declares `IOException` at compileSdk 36; the thumbnail finally block
   now catches it.

With the ncurses shim applied locally, `./gradlew assembleDebug` is
GREEN (debug APK produced). Once the workflow step lands, CI goes green
with it.

## GCam reference systems (Phase 4) — AGC + LMC-style configs

New package `net.sourceforge.opencamera.gcam` + **GCam studio** screen,
referencing the systems popularized by the GCam modding community —
LMC 8.4 (Hasli) and AGC 8.4 — without embedding any of their code:

### Config system (Phase 4a)

- `GcamConfigParser` imports the community XML config format
  (`<storage><setting key value/></storage>` variants) tolerantly: any
  tag carrying key/value attributes counts, `string/bool/int/float`
  value tags are supported, malformed files produce warnings instead of
  crashes. Family detection (LMC 8.4 / AGC 8.4 / generic) from the file
  name + settings keys.
- `GcamProfile` fuzzy-maps config keys onto a processing profile:
  HDR+ net / HDR+ enhanced levels, JAWB / Auto-CT AWB bias, Leica / Pro
  / LDR / golden-tint looks, RES, noise reduction, plus AGC parameters
  (ISO range, target brightness, EV bias, night mode, anti-flicker).
  Unmapped keys are counted and reported instead of silently dropped.
  The LMC RES toggle is deliberately mapped to HG-ESR-NET
  **reconstruction at native resolution** — never an upscale pipeline.
- `GcamConfigStore` keeps the imported library under
  `filesDir/gcam/configs` and persists the active config
  (LMC-style "load config" without device-root folder requirements).

### AGC — Automatic Gain Control (Phase 4a)

- `GcamAgc` implements a GCam-style auto gain controller: center-weighted
  luminance metering, weighted percentiles, highlight-clip ratio,
  relative noise estimate, scene classification (night / low light /
  backlit / indoor / outdoor).
- The recommendation model follows HDR+ principles: gain to hit the
  target luma, EV pulled down when highlights approach clipping (protect
  highlights, lift shadows instead), night-mode gain cap raise,
  anti-flicker exposure multiples (50/60 Hz).
- `GcamAgc.apply` renders the recommendation onto a bitmap (per-channel
  gain in approximate linear light + shadow lift + highlight shoulder).

### Color pipeline (Phase 4a)

- `GcamColorPipeline` applies the profile looks: JAWB white-balance
  bias, vibrance, smoothstep contrast, Leica desaturation + vignette,
  LDR highlight compression, golden tint, and a light unsharp pass.

### GCam studio (Phase 4b) — `GcamStudioActivity`

- Import / load community configs through the SAF file picker, active
  profile card (family, detected systems, unmapped-key count), AGC
  analyze readout (scene, metering percentiles, target ISO, EV bias,
  night mode, anti-flicker).
- One-tap processing chain: **AGC correction → GCam color look →
  optional HG-ESR-NET reconstruction pass** (only when the loaded
  profile enables RES or HDR+, and always in `MODEL_RECONSTRUCT` mode
  at native resolution). Without an installed model the chain degrades
  to AGC + color with a notice.
- Save/share via MediaStore (Pictures/ProjectCamera), same flow as the
  reconstruction studio.
- Entry points: launcher shortcut **GCam studio**, or the intent action
  `com.hanzet22.projectcamera.action.GCAM_STUDIO`.

## Building

```
./gradlew assembleDebug
```

JDK 17 required. RenderScript sources (`app/src/main/rs`) compile under
AGP 8.x thanks to `buildFeatures.renderScript true`; on modern runner
images the ncurses 5 libraries must be present for `llvm-rs-cc` (see
the CI workflow install step / PR #1).

## CI

`.github/workflows/android-build.yml` builds the debug APK on every push /
pull request (ubuntu-latest, JDK 17, Gradle caching) and uploads it as a
build artifact. The CI runs exposed (and this repo now fixes):
- AAR metadata incompatibility of `core-ktx 1.20.0` with compileSdk 36 /
  AGP 8.13 (pinned to 1.18.0);
- the missing `buildFeatures.renderScript true` (ScriptC_* classes were
  not generated, 132 javac errors);
- `MediaMetadataRetriever.release()` now declares `IOException` at
  compileSdk 36 (caught in `MyApplicationInterface`);
- the Phase 3 wiring gap described above (missing ONNX dependency +
  missing `pc_recon_*` resources);
- missing `libncurses5`/`libtinfo5` on ubuntu-latest for `llvm-rs-cc`
  (workflow install step pending App `workflows` permission — see
  PR #1 for the exact YAML).

## Roadmap (Phase 4+)

- [ ] Migrate the RenderScript HDR / noise-reduction / panorama pipeline
      (deprecated since API 31) to `RenderEffect` / custom GPU shaders —
      this also removes the `llvm-rs-cc`/libncurses5 CI dependency.
- [x] Phase 4: GCam reference systems — LMC 8.4 / AGC 8.4 style config
      system + Automatic Gain Control engine + GCam studio screen.
- [ ] Modern media storage: `READ_MEDIA_IMAGES` handling + Android photo
      picker instead of legacy storage permissions.
- [ ] Test suite refresh — the legacy `android.test` classes used by the
      upstream instrumentation tests are deprecated.
- [ ] Gradle version catalog (`libs.versions.toml`) and R8/minified release
      builds with proper keep rules.
- [ ] Release automation (signed builds / GitHub releases).
