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
(latest stable, Dec 2026; the `MultiFormatReader` API used by the scanner
is unchanged).

### CI repair: RenderScript toolchain + real compile errors (2026-12-26)

CI stayed red after the wiring fix, and reproducing the build locally
(full JDK 17 + SDK 36) exposed the complete failure chain — every run
died in ~50 s at `:app:compileDebugRenderscript`, which masked all of
the following:

1. **ubuntu-latest no longer ships libncurses5** — the RenderScript
   compiler (`llvm-rs-cc`, build-tools 35) links `libncurses.so.5` +
   `libtinfo.so.5` **transitively** (through `libLLVM_android.so` /
   `libclang_android.so`), and AGP does not propagate `LD_LIBRARY_PATH`,
   so the libraries must be installed system-wide. The install step now
   lives in the **active `_docs/workflows/android-build.yml`** (see the
   Workflows section below).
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
GREEN (debug APK produced) — and since 2026-12-26 ~05:00 UTC CI is
green with it (the staged ncurses step went live together with the rest
of the workflow).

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

## Live intelligence (Phase 5) — LiteRT on-device scene analysis

New package `net.sourceforge.opencamera.live` + **Live intelligence**
studio screen. The committed new-technology choice for Phase 5 is
**LiteRT** — Google AI Edge's `com.google.ai.edge.litert:litert`
**2.5.0** (newest stable on Google Maven, release r26a 2026-12-16) via
the official **CompiledModel** Kotlin API — selected over ML Kit,
MediaPipe and the legacy `org.tensorflow.lite.Interpreter` surface; the
full rationale, the rejected alternatives and the continued-implementation
map live in `TECHNOLOGY_ANALYSIS.md` (v2).

### Metering engine (Phase 5a) — `LiveMeter`

- Pure Kotlin, model-free: downsamples the Y plane of CameraX
  YUV_420_888 frames (rowStride/pixelStride aware) into a 96-column
  metering grid / 256-column peaking grid.
- Per frame: 64-bin luminance histogram, exposure percentiles
  (P50/P90/P95), highlight-clip + shadow-crush ratios, std-dev contrast,
  mean-absolute-Laplacian noise estimate, frame-to-frame motion energy,
  and a histogram bitmap rendered with the pc_tools palette.

### Focus peaking (Phase 5a) — `FocusPeaking`

- Sobel Gx/Gy over the wide grid with an adaptive threshold
  (mean + sensitivity * 0.8 * std, floored at 12); green peaking overlay
  (alpha 64..255 by edge strength) plus the in-focus coverage percent.

### Capture advisor (Phase 5a) — `CaptureAdvisor`

- Rule fusion into GCam-style hints with severities (1 info / 2 warning
  / 3 critical): NIGHT (mean/P50 thresholds), HIGHLIGHTS (> 4% clipped),
  HIGH_DYNAMIC_RANGE (contrast + P95), NOISE (Laplacian while dark),
  MOTION, FLICKER (rolling luma oscillation), SCENE (top LiteRT label).
- Degrades to metering-only hints when no scene model is installed.

### Scene classifier (Phase 5b) — `SceneClassifier` (LiteRT)

- **CompiledModel** API on `Accelerator.CPU` with
  `CpuOptions(numThreads = 2)`, honoring the LiteRT mandates: buffers
  allocated once and reused, closed before the model, all on the
  analyzer thread (single-thread confinement), one warm-up inference in
  `open()` so graph compilation never lands on the first frame.
- Model-optional: discovers `pc_scene_*.tflite` under
  `assets/models/` (or assets root) with an optional labels file
  (same-basename `.txt` or `labels.txt`); nothing is bundled.
- Input geometry from `getInputTensorType("args_0")` (AI Edge converter
  default input name, per Google's own samples) with fallback to the
  `pc_scene_<size>.tflite` filename convention; NHWC and NCHW float32
  inputs supported, 0..1 normalization, exact element count for
  `writeFloat`.
- Any per-inference failure returns null without killing the engine.

### Live pipeline (Phase 5b) — `LiveAnalysisPipeline`

- Frame orchestrator with explicit cadences: metering every frame,
  peaking every 2nd frame (toggleable), LiteRT classification every
  15th frame on an upright RGB sample (0/90/180/270 rotation applied
  during BT.601 YUV→RGB sampling), histogram bitmap every 5th frame,
  advisor fusion every frame.
- The ImageProxy is closed exactly once in a finally block; a malformed
  frame never kills the analyzer; the Snapshot carries the latest of
  everything so the UI can throttle.

### Live intelligence studio (Phase 5c) — `LiveIntelligenceActivity`

- Camera preview + peaking overlay, 96dp histogram strip, metering
  readout, scene labels, advisor card, peaking toggle and pause/resume.
- Startup: camera permission → `SceneClassifier.open()` on the analyzer
  executor → status card → pipeline → CameraX bind. Classifier closed
  on the same thread it opened on (confinement).
- Entry points: launcher shortcut **Live intelligence**, or the intent
  action `com.hanzet22.projectcamera.action.LIVE_INTELLIGENCE`.

## Post-capture pipeline (Phase 6) — AGC/LMC roadmap Tahap 1-5

The owner's master analysis is committed verbatim as
`_docs/ROADMAP_AGC_LMC.md` (Bagian I-IV, compiled 2026-12-26) and is the
roadmap-of-record for this phase. Bagian III splits capture
(PROJECT_CAMERA) from enhancement (HG-ESR-NET), defines the §35 data
model and the §36 provenance principles, and stages the work as
Tahap 1-5. The previously-open gaps now live in a self-contained Kotlin
stack under `net.sourceforge.opencamera.pipeline`; the legacy capture
flow is untouched — wiring is additive only (one manifest entry + one
launcher shortcut, plus the widget meta-data typo fix noted below):

| Roadmap item (Bagian III) | Implementation |
| --- | --- |
| Tahap 1 — capture foundation / file handoff | photo-picker input staged under `filesDir/pipeline/inbox`; outputs written as NEW files under `filesDir/pipeline/output` (`ProcessingEngine`) — the original is only ever read, never overwritten (§36) |
| Tahap 2 — profile schema (§35) + per-lens overrides | `pipeline.profile.ProcessingProfile` — versioned `.pcprofile` JSON (`schema_version` 2, kotlinx-serialization 1.13.0), `resolveForLens()` inheritance merge keyed by the Camera2 logical lens id, `validate()` structural checks |
| Tahap 2 — validation, migration, logging/export | `ProfileStore` (one document per profile under `filesDir/profiles`): tolerant decode, v1→v2 migration, future-schema rejection, JSON import/export (studio buttons) |
| Tahap 3 — tone/gamma curve (§25.5, §32) | `pipeline.color.ToneCurve` — monotone cubic Hermite spline (Fritsch-Carlson, no overshoot/ringing) + `GammaCurve` — SRGB identity / LINEAR / PURE / REC709 transfer functions |
| Tahap 3 — LUT import (.cube) | `pipeline.color.parseCubeLut` — Adobe .cube 1D/3D parser (TITLE, DOMAIN_MIN/MAX, LUT_3D_INPUT_RANGE, trilinear sampling) + studio import with parse validation, stored under `filesDir/pipeline/luts` |
| Tahap 3 — banded rendering | `pipeline.color.ColorGradeRenderer` — documented order of operations (tone LUT → saturation → LUT → gamma), band-wise progress + cancellation, bounded intermediate buffers |
| Tahap 4 — async job queue (§34) | `pipeline.queue.ProcessingJobQueue` — coroutine workers on Dispatchers.Default, per-job child coroutines joined by the worker loop, cancellable queued+running, StateFlow status/progress, cancelActive()/clearFinished() |
| Tahap 4 — validation/tiling/inference/OOM (§34 steps 1-6) | `ProcessingEngine` (input validation + 4096 px decode cap) — model passes reuse the Phase 3 reconstruction stack through the `JobExecutor` interface, so chaining HG-ESR-NET needs no new engine code |
| Tahap 5 — output provenance (§35-36) | `pipeline.queue.ProvenanceRecord` + `ProvenanceWriter` — per-job JSON under `filesDir/pipeline/provenance/`: file names + SHA-256 only, never absolute paths, never GPS, failure records included, engine/model/scale/precision fields for future HG-ESR-NET passes |
| Tahap 5 — tests | JVM unit tests for the curve, gamma, .cube, profile and queue engines (`kotlinx-coroutines-test` 1.11.0 virtual time), wired into the staged CI workflow as a scoped `testDebugUnitTest` step |
| UI | `pipeline.PipelineStudioActivity` — profile import/export, .cube import, lens scope picker, live queue monitor, provenance readout; manifest entry + 'Pipeline studio' launcher shortcut; version 1.48.3-dev3 (code 83) |

Data flow (§30): picked image → staged inbox copy → `JobSpec` → queue
(Dispatchers.Default) → validate → tone LUT → saturation → .cube LUT →
gamma → JPEG q95 (new file) → provenance JSON. Dependencies added:
kotlinx-serialization-json **1.13.0** + the serialization compiler plugin
**2.5.0** (versioned profiles), kotlinx-coroutines-test **1.11.0**
(tests). Wiring fix riding along: the take-photo widget receiver's
meta-data name is now `android.appwidget.provider` (was
`android.app.widget.provider` with an extra `.app` — with the typo the
receiver published no AppWidgetProviderInfo, despite the Phase 5 commit
message claiming the fix had landed).

## HDR+ multi-frame burst (Phase 7) — TECHNOLOGY_ANALYSIS.md §11 item 3

New package `net.sourceforge.opencamera.hdrplus` + **HDR+ burst studio**
screen — the multi-frame capture core referenced by LMC/AGC (HDR+ style,
Hasinoff et al. 2016), implemented independently in pure Kotlin without
any Google code and **no new dependencies**:

### Engine (Phase 7a-7c) — pure JVM

- `ExposureBracketPlanner`: even-span EV layout around the base exposure
  (5 frames / 4 stops → [-2, -1, 0, +1, +2]) returned in the HDR+
  capture order (base first, then alternating darker/brighter with
  growing magnitude, so motion spreads across the bracket). Exposure
  changes ride the exposure time first; when the device limits
  (`DeviceLimits`) saturate, the residual gain moves to ISO, and every
  `BracketFrame` reports the **achieved** EV — the merge consumes what
  the device can actually deliver, never the requested stops. Optional
  flicker-safe mode rounds exposure times to whole 10 ms multiples (the
  common period of 50/60 Hz mains) and compensates through ISO.
- `ImageLuma` / `LumaPyramid`: dense Rec. 601 luma plane (0..1) and the
  coarse-to-fine pyramid. The downsample step uses the **Burt-Adelson
  REDUCE** kernel (5-tap [1 4 6 4 1]/16 separable low-pass) instead of a
  2×2 box filter — the box leaks aliasing into deep levels (high-frequency
  texture folds into garbage the coarse alignment then matches), which
  was reproduced and fixed during the verification sweep.
- `GridAligner`: hierarchical block matching — exhaustive SAD search at
  the coarsest **searchable** level, then per finer level
  guess = parent shift × 2 refined within ±2 px; final per-tile scores
  measured at level 0. Two safeguards, both reproduced and covered by
  tests: levels below 2× the tile size pass zero shifts down (their
  search window saturates on clamped edge reads and poisons the chain),
  and the zero shift is the standing best on ties (flat scenes keep the
  reference position). Shift convention: `ref(x, y) = alt(x + dx, y + dy)`.
- `BurstMerger`: robust per-tile merge **in linear light** (256-entry
  sRGB decode LUT, canonical encode — formulas consistent with Phase 6
  `GammaCurve`, kept self-contained). Wiener-style weights
  `robustness / noiseSigma²` per tile with the reference contributing
  `1 / sigma_ref²` over the WHOLE image, so tiles below the drop
  threshold (ghost suppression) and uncovered edges simply fall back to
  the reference frame.
- `HdrPlusPipeline`: end-to-end orchestration — validation (shared
  dimensions), reference = frame closest to 0 EV, EV normalization into
  the reference exposure domain in linear light (per-frame 256-entry
  LUT, factor 2^(-ev); normalizing UP saturates where the frame had no
  data and the robustness model honestly falls back), alignment on a
  working-resolution luma (power-of-two downscale to 1024 px, shifts
  scaled back), robust merge, per-alternate stats. Cancellation is
  polled per frame and per merge tile row; inputs are never mutated.
- **46 JVM unit tests** under `app/src/test/java/net/sourceforge/opencamera/hdrplus/`
  covering every engine: bracket capture order + ISO compensation both
  directions + flicker-safe rounding, pyramid properties, exact per-tile
  shift recovery for positive/negative/vertical shifts, robustness curve
  shape, merge variance reduction + reference fallback + statistics,
  end-to-end burst with shifts + EV offsets, large-frame working-luma
  downscale. Verified locally with kotlinc 2.5.0 + JUnitCore
  (**OK, 46 tests**) before pushing.

### HDR+ burst studio (Phase 7d-7e) — `HdrPlusStudioActivity`

- 2–8 burst frames through the photo picker (`PickMultipleVisualMedia` —
  zero storage permission), staged as private timestamped copies under
  `filesDir/hdrplus/inbox` — originals only ever read (§36).
- EXIF exposure time + ISO read during staging (IO thread): the gain
  product derives each frame's EV offset **relative to the median gain**
  (the median frame sits at 0 EV, so the pipeline's reference selection
  keeps it) and the relative noise sigma `2^(-ev/2)` — a brighter
  capture carries more photons and is less noisy after normalization.
  Frames without metadata merge as a plain denoise stack; the frame
  readout shows name / shutter / ISO / EV offset with no main-thread IO.
- Merge runs on Dispatchers.Default with cooperative cancellation
  (`isCancelled = !isActive` + `Job.cancel()`) and live progress; after
  completion the studio reports per-frame alignment stats (EV, mean
  shift px, robustness %, dropped tiles %).
- Decode capped at 2048 px (two-pass `BitmapFactory` sample size,
  mirroring the Phase 6 policy) with EXIF orientation applied via
  `Matrix`; save to MediaStore (Pictures/ProjectCamera, JPEG q95,
  API 29+ scoped storage) and share via ACTION_SEND with
  FLAG_GRANT_READ_URI_PERMISSION.
- Wiring: manifest entry + `HDR_PLUS_BURST` intent action, launcher
  shortcut **HDR+ burst studio**, `pc_hdr_*` strings (22), and the
  scoped CI test step extended to `net.sourceforge.opencamera.hdrplus.*`.
  Version 1.48.3-dev4 (code 84).

## Night mode multi-frame (Phase 8) — Night Sight-style merge on the Phase 7 engine

New package `net.sourceforge.opencamera.night` + **Night studio** screen
— the Night Sight-style multi-frame merge of TECHNOLOGY_ANALYSIS.md §3's
high-priority table ("Night Mode (multi-frame) — Belum (fondasi Phase 7
bisa dipakai ulang)"), built ON the Phase 7 HDR+ engine instead of
re-implementing it — pure Kotlin, **no new dependencies**:

### Engine (Phase 8a) — pure JVM

- `NightPlanner`: the Night-mode counterpart of the Phase 7
  `ExposureBracketPlanner` — that one plans what to SHOOT against device
  limits; this one plans what to DO with frames that were already shot.
  `measureScene`/`measureMotion` derive deterministic statistics off
  downscaled luma planes (bounded percentile sampling, mean accumulated
  in double — a float sum drifted ~1e-5 over thousands of samples and
  was caught by the local test sweep). `plan()` decides (a) the target
  gain in stops from the P50 mid-tone request
  `log2(decode(target)/decode(p50))` (default target 0.35 display luma),
  capped by `maxGainStops` (5.0) AND by the highlight cap
  `log2(decode(0.95)/decode(p95))` so a lamp in the frame limits the
  amplification instead of clipping (`highlightLimited` flag), (b) the
  stack length through a motion ladder (HIGH motion ≥ 0.12 → 4 frames,
  MODERATE ≥ 0.06 → 8, LOW → the darkness cap; bright scenes
  (gain ≤ 1 stop) never stack more than 4), (c) the dark-frame
  recommendation (only when the gain ≥ 2.5 stops makes the noise-floor
  removal worth it), plus an estimated merged sigma
  `2^(gain/2)/sqrt(N-1)` advisory.
- `DarkFrameSubtractor`: dark-frame subtraction in **linear light**
  (canonical sRGB LUT, self-contained like Phase 6 `GammaCurve` / Phase 7
  `BurstMerger`) with **hot-pixel replacement**: coordinates where the
  DARK frame exceeds the threshold (linear 0.5) are corrected in BOTH
  images (mean of non-hot 4-neighbors) before the subtraction, so a hot
  spot becomes the surrounding level instead of a black hole; hot
  clusters fall back to their own values. Inputs never mutated; the
  result clamps at zero.
- `NightToneMap`: the planned positive gain applied ONCE on the merged
  output, in linear light, documented order (gain → shadow lift →
  highlight shoulder). The shoulder engages only when the gain actually
  pushes (gain > 1): at gain ≤ 1 no value can exceed the sRGB range, so
  the map is the exact sRGB identity apart from the lift — a zero-gain
  run stays a clean round trip (caught by the local test sweep). Even an
  over-planned gain never clips: the smoothstep shoulder saturates at
  white, monotonic by construction; the shadow-lift slope stays positive
  up to the validator cap 0.45.
- `NightPipeline`: composition, not re-implementation — frame selection
  (first `plan.useFrameCount` frames, the motion ladder's verdict) →
  dark-frame subtraction in each frame's OWN exposure domain (before any
  normalization; dark current is a property of the capture settings) →
  the Phase 7 `HdrPlusPipeline` unchanged (EV normalization, pyramid
  alignment, robust Wiener-style merge, per-frame stats) →
  `NightToneMap` once on the merged output. Progress 0–0.1 dark /
  0.1–0.85 merge / 0.85–1 tone; cancellation polled per stage;
  `ToneStats` (mean display luma before/after) for the studio readout.
- **41 JVM unit tests** under `app/src/test/java/net/sourceforge/opencamera/night/`
  (NightPlannerTest 16 / NightToneMapTest 8 / DarkFrameSubtractorTest 7 /
  NightPipelineTest 10): exact gain formula against the canonical sRGB
  decode, highlight cap binding, motion ladder, frame-count bounds,
  dark-frame decision, metering helpers, exact sRGB byte round trip,
  shoulder saturation ladder (176 < 244 ≤ 255 for +1/+2/+4 stops),
  shadow lift, 256-byte monotonic curve, constant dark-current removal
  (byte 80 − byte 40 → 69), hot-pixel replacement in BOTH images, clamp
  at zero, end-to-end merge + selection + cancellation + progress and
  the temporal-averaging proof. Verified locally with kotlinc 2.5.0 +
  JUnitCore (**OK, 41 tests**) before pushing.

### Night studio (Phase 8b) — `NightStudioActivity`

- 2–8 night burst frames through the photo picker
  (`PickMultipleVisualMedia` — zero storage permission) staged as
  private timestamped copies under `filesDir/night/inbox`; an OPTIONAL
  dark frame (lens-cap shot of the same burst) stages under
  `filesDir/night/dark` — originals only ever read (§36).
- After staging the planner meters the burst on the IO thread: every
  frame decodes capped at 512 px and downsamples to a ~128 px metering
  luma feeding `measureScene`/`measureMotion`; the plan readout shows
  the target gain, the motion-ladder stack length and the dark-frame
  decision, and the target-brightness SeekBar (20–60% display luma,
  default 35%) replans instantly from the same stats.
- EXIF exposure time + ISO derive each frame's EV offset relative to
  the median gain and its relative noise sigma `2^(-ev/2)` exactly like
  the Phase 7 studio, so mixed-exposure bursts normalize correctly.
- Merge runs `NightPipeline` on Dispatchers.Default with cooperative
  cancellation (`isCancelled = !isActive` + `Job.cancel()`) and live
  progress; the result renders with plan/tone/per-frame stats; save to
  MediaStore (Pictures/ProjectCamera, `NIGHT_` prefix, JPEG q95) and
  share via ACTION_SEND.
- Wiring: manifest entry + `NIGHT_MODE` intent action, launcher shortcut
  **Night studio**, 36 `pc_night_*` strings + `pc_shortcut_night`,
  `activity_night.xml` (pc_tools palette). Version 1.48.3-dev5
  (code 85). Staged CI test step extended to
  `net.sourceforge.opencamera.night.*`.

### Phase 8 wiring fixes (2026-12-27)

Two corrections to the Phase 8 wiring commit (e0966ef), both caught by
reviewing the actual pushed diffs against the announced contract:

1. `pc_tools_strings.xml` was pushed TRUNCATED (content stopped after
   the entry-point block: every Phase 1-7 string block disappeared, no
   closing `</resources>`, and the `pc_night_*` block was missing) —
   restored in cc20672 with all Phase 1-7 blocks verbatim plus the full
   36-string `pc_night_*` block.
2. The manifest registration and the launcher shortcut announced in the
   wiring commit message never landed in the diff (the exact Phase 3
   failure pattern) — added in b7d3ad3: `NightStudioActivity` in the
   manifest (tools theme, portrait, exported, NIGHT_MODE action) and the
   **Night studio** launcher shortcut in `shortcuts.xml`.

## Vendor extensions studio (Phase 9) — CameraX ExtensionsManager (§11 item 6)

New additions under `net.sourceforge.opencamera.tools` + **Vendor
extensions studio** screen — the OEM vendor extension modes of
TECHNOLOGY_ANALYSIS.md §11 item 6 ("CameraX Extensions — Mode
Night/Bokeh OEM di tools terpisah dulu"), implemented on the
ExtensionsManager API of the CameraX 1.7.0 stack with one new stable
dependency: `androidx.camera:camera-extensions:1.7.0` (newest stable on
Google Maven, verified against maven-metadata.xml; 1.8.0-alpha01
excluded per the stable-only convention). versionCode 86 /
versionName 1.48.3-dev6.

### Mode catalog (Phase 9a-9b) — `ExtensionModeCatalog` (pure JVM)

- The catalog carries the stable mode metadata: the CameraX
  `ExtensionMode` ints (mirroring NONE=0, BOKEH=1, HDR=2, NIGHT=3,
  FACE_RETOUCH=4, AUTO=5 — values verified against the androidx API
  surface, including the camera-extensions api txt of 1.7.0-rc01), a
  stable key per mode for the activity's resource mapping, and the
  studio display order (AUTO, NIGHT, HDR, BOKEH; DEFAULT_MODE = AUTO —
  the vendor's own judgment is the safest opening state). The class
  imports NO Android/CameraX classes, so the JVM suite pins it exactly
  like the Phase 6-8 engine tests.
- `selectorPlan(mode, oemAvailableModes)` encodes the Phase 9 fallback
  policy as tested logic: a mode the OEM does not provide is NEVER
  disabled — the studio binds the baseline camera selector and shows an
  explicit hint instead; unknown modes degrade the same way instead of
  crashing.
- **9 JVM unit tests** under
  `app/src/test/java/net/sourceforge/opencamera/tools/`:
  four-mode coverage + display order, the androidx constant mirror (the
  real `ExtensionMode` constants load fine on the JVM test classpath),
  unique ints/keys, round trips, null rejections (NONE and FACE_RETOUCH
  are deliberately outside the Phase 9 set), DEFAULT_MODE resolution and
  the three selectorPlan behaviors (available → EXTENSION_SELECTOR,
  missing → BASELINE_FALLBACK, unknown → BASELINE_FALLBACK).

### Extensions studio (Phase 9c-9d) — `ExtensionsStudioActivity`

- Live CameraX preview + mode cards built IN CODE from
  `ExtensionModeCatalog.modes` (title, description, per-card status
  line), so the UI can never drift from the tested catalog; the
  activity maps the stable keys to the new `pc_ext_*` resources
  (resources stay out of the catalog to keep it JVM-pure).
- Startup: camera permission (reuses `android.permission.CAMERA` — no
  new permission) → `ProcessCameraProvider` →
  `ExtensionsManager.getInstanceAsync` → `isExtensionAvailable` per
  mode on the back camera → per-card "OEM available" / "OEM missing →
  standard camera" labels → the default mode (AUTO) binds. Top status
  line: "Vendor support: N of 4 modes · active: <mode> (vendor pipeline
  | standard camera)".
- Tapping a mode rebinds Preview + ImageCapture through
  `getExtensionEnabledCameraSelector`, so the OEM pipeline renders in
  the viewfinder AND lands in the saved JPEG. Fallback policy in
  action: an unavailable mode binds the baseline selector with an
  explicit toast; a vendor selector that fails at bind time
  (availability raced against capability) degrades to baseline with the
  reason shown.
- Capture: ImageCapture JPEG q95 to MediaStore (Pictures/ProjectCamera,
  `EXT_` prefix, API 29+ scoped storage) and share via ACTION_SEND —
  the same flow as the Phase 3-8 studios.
- Wiring (Phase 9d): manifest entry + `EXTENSIONS` intent action,
  launcher shortcut **Vendor extensions** (`pc_shortcut_extensions`),
  `activity_extensions.xml` (pc_tools palette). A wiring-reproduction
  slip (the Phase 1 exported-mandatory comment dropped from the
  manifest) was caught by the post-push diff verification and restored
  in the same phase — the Phase 3/8 lesson held.
- The staged CI workflow copy now runs the scoped JVM test step with
  `net.sourceforge.opencamera.tools.*` added; the matching ACTIVE-copy
  re-apply was rejected again (403 — the documented workflows-permission
  revocation), so activation rides the manual copy step or the pending
  dev/modernize → master sync PR (see Workflows below).

## Scene model reference export pipeline (Phase 10) — TECHNOLOGY_ANALYSIS.md §11 item 2

New `_docs/scene-model/export_pc_scene_model.py` + `_docs/SCENE-MODEL-EXPORT.md`
— the reference `pc_scene_*.tflite` deliverable of the Phase 5 live-intelligence
contract, mirroring the HG-ESR-NET ONNX export doc approach: the repo ships the
verified PIPELINE, never a bundled model binary (the Phase 3b/5b model-optional
pattern). No app code, build file, or version bump changes in this phase — the
model itself is generated by running the script and dropped into
`app/src/main/assets/models/` (with its labels file) by whoever wants the
scene intelligence active.

### Export pipeline (verified end-to-end in the session sandbox, TensorFlow 2.22.1 CPU)

- Backbone: keras MobileNetV2 224 (ImageNet weights) with the classifier
  Dense(1000) sliced to a curated 19-synset scene subset (12 Indonesian
  labels: pantai, danau, lembah, gunung berapi, terumbu karang, tebing,
  dermaga, rumah kaca, toko buku, restoran, bioskop, makanan). The slice is
  a linear column selection initialized from the exact classifier weights,
  so the logits at the selected indices are IDENTICAL to the full model's —
  proven by a built-in assertion on every run (verification run: max
  |diff| 1.43e-06, fp32 noise only). Softmax is baked into the graph, so
  outputs are already probabilities and the app's "softmax only if
  sum != 1" logic passes them through untouched.
- The §10 input contract holds with zero app changes: the preprocessing
  head y = 2x − 1 (the exact MobileNetV2 preprocess_input mapping on a
  0..1 domain) is baked as the first graph ops, so the exported model
  consumes the contract's float32 0..1 NHWC [1,224,224,3] directly.
- Quantization: default dynamic-range int8 (weights only, no calibration
  data) = 2.44 MB in the verification run (under the ≤5 MB guidance of
  §10); optional full-int8 with a representative dataset
  (`--calibration-dir`), deliberately keeping float32 I/O per the contract.
- Compatibility verified against the actual Phase 5 `SceneClassifier` code
  paths: filename discovery `pc_scene_224.tflite` + same-basename
  `pc_scene_224.txt` (19 labels, output order), input tensor name
  `serving_default_pc_scene_input:0` means the `args_0` lookup is expected
  to miss and the documented filename fallback engages (NHWC 224 assumed —
  matches the exported geometry exactly), probability outputs pass
  `softmaxIfNeeded` untouched.
- All 19 wnids verified against the canonical ImageNet-1k class index
  (`imagenet_class_index.json`) before committing; the script re-asserts
  the table and fails fast on any drift.
- Verification artifacts: dynamic-range `pc_scene_224.tflite` 2.44 MB +
  19-line labels file, `tf.lite.Interpreter` smoke test passing (input
  [1,224,224,3] float32, output [1,19] float32, sum 1.0000, ~6.5 ms first
  invoke on the sandbox CPU), full-int8 path exercised too (pseudo-random
  calibration fallback — real photos recommended).

## GPU compute foundation (Phase 11a) — RenderScript migration begins (§11 item 4)

The first stage of the open roadmap item — migrate the legacy RenderScript
HDR/NR/panorama pipeline (deprecated since API 31) to GPU compute — lands as
a self-contained GLES 3.1 compute stack under
`net.sourceforge.opencamera.gpu` (Kotlin). Per the TECHNOLOGY_ANALYSIS.md
§11 item 4 plan ("Port `src/main/rs` (HDR/NR/panorama) satu script per PR"),
this stage delivers the transport + policy + the FIRST script port
(`create_mtb.rs`); the RenderScript path itself stays untouched and
compiling until the last script of the arc is ported, so every stage ships
green.

### Migration arc (one script per PR)

| Stage | Script (`app/src/main/rs`) | Status |
| --- | --- | --- |
| 11a (this phase) | foundation + `create_mtb.rs` (3 kernels: create_mtb / create_greyscale / create_greyscale_f) | done |
| 11b | `align_mtb.rs` (align_mtb + align; SSBO error accumulation) | pending |
| 11c | `process_avg.rs` (avg / avg_multi / compute_diff — the NR Wiener temporal merge) | pending |
| 11d | `avg_brighten.rs` | pending |
| 11e | `histogram_compute.rs` + `histogram_adjust.rs` | pending |
| 11f | `process_hdr.rs` | pending |
| 11g | `pyramid_blending.rs` | pending |
| 11h | `feature_detector.rs` + `calculate_sharpness.rs` | pending |
| switchover | legacy processors call the GPU seam instead of `ScriptC_*`; `buildFeatures.renderScript` dropped; ncurses CI step removed | pending |

### Foundation — `net.sourceforge.opencamera.gpu`

- `GpuComputePolicy` (pure Kotlin, JVM-tested): `GpuDeviceInfo` capability
  snapshot (GLES version, compute work group limits, max texture size),
  ceil-division dispatch math (`workGroupsNeeded`, `WorkDispatch`) and the
  route policy — GPU when the context is ES 3.1+ and the 16×16 local group
  fits the driver limits (`isComputeCapable`, `dispatchFor` returns null
  instead of throwing), CPU reference otherwise. ES 3.1 minimum-maximum
  devices (128 invocations) are explicitly rejected to CPU by the
  256-invocation group limit.
- `MtbShaderSources` (pure Kotlin, JVM-tested): GLSL ES 3.10 compute
  programs — one program per RS kernel entry point. The port inverts the RS
  window mapping (`result(x, y)` reads the input at `start + result`)
  which is mathematically identical to the RS `x - start_x` store while
  guaranteeing every thread writes inside the output image. u8 kernels read
  `rgba8ui` (exact uchar4 bytes from ARGB_8888 copyPixelsToBuffer); the
  float variant reads `rgba32f` (ES 3.1 image units have no rgb32f layout;
  alpha unused). All outputs store `rgba8ui` for the universally-supported
  renderable/readback path; the Kotlin API still exposes the single-byte
  MTB (the RS `Element.U8` wire format). The `diff <= 4` noise band is kept
  equal to `min_diff_c` in `HDRProcessor.autoAlignment()`.
- `CpuMtbKernels` (pure Kotlin, JVM-tested): 1:1 CPU ports of the same
  kernel math over ARGB int / float triplet inputs — the parity oracle the
  GLSL must match on device (Phase 11b A/B), the CPU fallback, and the
  documented semantics. `clampMedianValue` mirrors the
  HDRProcessor.autoAlignment clamp (`min_diff_c+1..255-(min_diff_c+1)`);
  the float quantization reproduces the RS
  `(uchar)clamp(v + 0.5f, 0, 255)` truncation.
- `Gles31ComputeRuntime` (Android-bound): offscreen EGL pbuffer context
  (ES 3.1 requested first, 3.0 degrade so the policy routes CPU instead of
  crashing), program compile/link with log capture, rgba8ui/rgba32f
  texture upload, `glDispatchCompute` + memory barrier + `glFinish`,
  FBO readback (`GL_RGBA_INTEGER`/`GL_UNSIGNED_BYTE` — ES 3.1 has no
  client-visible SSBO readback). Capability probing via
  `GL_MAX_COMPUTE_WORK_GROUP_*`. close() never calls `eglTerminate` (the
  display connection is process-wide and shared with CameraX).
- `MtbGpuOps` (Android-bound facade): GPU-first routing with TOTAL
  degradation to the CPU reference on any transport failure
  (`GpuComputeException`/OOM) — caller-coordinate bugs still throw
  identically on both routes. `MtbResult` carries the
  `MtbRoute` (GPU_GLES31 / CPU_FALLBACK) provenance for the Phase 11b A/B
  verification and wiring. GL calls are confined under one lock, mirroring
  the Phase 5 LiteRT single-thread confinement discipline.
- **37 JVM unit tests** (`GpuComputePolicyTest` 14 / `MtbShaderSourcesTest`
  10 / `CpuMtbKernelsTest` 13): ceil dispatch math + limits matrix (ES 3.0
  → CPU, 128-invocation minimum devices → CPU, texture/work-group-count
  ceilings), shader structural invariants (version header, local size,
  uniform declarations, zero RS tokens, one main per program, the exact
  threshold ladder + quantization in the sources), and the numeric oracle
  (hand-computed golden MTBs, window mapping, both noise-band edges,
  clamp, float truncation). Verified locally with kotlinc 2.5.0 +
  JUnitCore (**OK, 37 tests**) before pushing.

### Scope honesty

Nothing wires the GPU seam into the legacy processors yet — by design. The
upstream capture engine stays byte-identical through 11a; the
`ScriptC_create_mtb` call sites in `HDRProcessor` are replaced only in the
switchover stage, after every script of the family is ported and the
device A/B verification has run. The `buildFeatures.renderScript true`
flag and the ncurses CI step live until that PR (the migration's own
acceptance criteria). versionCode 87 / 1.48.3-dev7; the scoped CI test
step now covers `net.sourceforge.opencamera.gpu.*` in the STAGED copy
(the ACTIVE-copy update again rides the manual copy step — the
workflows-permission 403 repeated on this branch's first wiring push).

## Workflows (`_docs/workflows/`) — repo rule: workflow files live in `_docs/`

Workflow files live in `_docs/workflows/` (owner mandate — the standard
`.github/workflows/` directory is never *authored* from the integration
tooling). History: the `workflows` permission was briefly available and
android-build.yml + release.yml were activated on 2026-12-26 02:46; it
has since been revoked again (PUT 403 "Resource not accessible by
integration"). At 04:37 UTC the same day the applier workflow was synced
manually into `.github/workflows/`, so **all three workflows are now
active**:

- `_docs/workflows/android-build.yml` — mirror of the ACTIVE CI workflow
  (including the libncurses5/libtinfo5 install step that fixed
  `:app:compileDebugRenderscript` on ubuntu-latest). Phase 8-9 note: the
  scoped test step in the STAGED copy now also covers
  `net.sourceforge.opencamera.night.*` (the 41 Phase 8 tests) and
  `net.sourceforge.opencamera.tools.*` (the 9 Phase 9 catalog tests)
  alongside `pipeline.*` and `hdrplus.*`; the 2026-12-27 re-apply
  attempts to the ACTIVE copy were rejected again (403 — workflows
  permission still revoked, including from the Phase 9 branch), so the
  active copy keeps building without the JVM test step until the manual
  copy step or the dev/modernize sync PR lands it. PR #9 (merged
  2026-12-28) landed the Phase 6-9 test step on master's ACTIVE copy;
  the Phase 11a `gpu.*` filter is staged and again awaits the manual
  copy step (the ACTIVE-copy push from the Phase 11a branch was rejected
  with the same 403).
- `_docs/workflows/release.yml` — mirror of the ACTIVE tag-driven
  release workflow (assembleDebug + assembleRelease → artifacts →
  GitHub Release via softprops/action-gh-release@v2);
- `_docs/workflows/apply-patches.yml` — ACTIVE (synced 2026-12-26
  04:37 UTC; first run 04:44 UTC applied patch 0001): the
  patch-as-payload applier (see below);
- `_docs/workflows/README.md` — status table + activation guide.

Going forward: workflow edits land here first; this folder is the
source of truth.

### Patch-as-payload channel (`_docs/patches/`)

The GitHub contents API takes whole files, and the legacy Open Camera
sources are 150–270 KB each — too large to push file-by-file from the
integration tooling. Changes that big are staged as small git patches
(1–3 KB) under `_docs/patches/` and applied by the now-active
`apply-patches.yml` (it commits as github-actions[bot] and never
re-triggers itself). Applied patches stay in the folder as
documentation of every change that came through this channel. Note:
the bot's push cannot trigger other workflows (GITHUB_TOKEN events do
not cascade), so after each applied patch one small non-bot push (or a
manual dispatch) is needed to run CI on the fixed head.

## Building

```
./gradlew assembleDebug
```

JDK 17 required. RenderScript sources (`app/src/main/rs`) compile under
AGP 8.x thanks to `buildFeatures.renderScript true`; on modern runner
images the ncurses 5 libraries must be present for `llvm-rs-cc` (see
the `_docs/workflows/android-build.yml` install step).

## CI

`.github/workflows/android-build.yml` builds the debug APK on every push /
pull request (ubuntu-latest, JDK 17, Gradle caching) and uploads it as a
build artifact. The CI runs exposed (and this repo now fixes):
- AAR metadata incompatibility of `core-ktx 1.20.0` with compileSdk 36 /
  AGP 8.13 (pinned to 1.18.0);
- the missing `buildFeatures.renderScript true` (ScriptC_* classes were
  not generated, 132 javac errors);
- the Phase 3 wiring gap described above (missing ONNX dependency +
  missing `pc_recon_*` resources);
- missing `libncurses5`/`libtinfo5` on ubuntu-latest for `llvm-rs-cc` —
  FIXED by the activated workflow (RenderScript compiles again).

**RESOLVED — CI is green (2026-12-26, ~05:00 UTC)**: the last compile
blocker had been `unreported exception IOException` from
`MediaMetadataRetriever.release()` (declares `throws IOException` at
compileSdk 36; the two video-thumbnail call sites at
`MyApplicationInterface.java:2294` and `MainActivity.java:3352` only
caught `RuntimeException` — hidden for days behind the RenderScript
failure that always preceded it). The two-line multi-catch fix was
staged as `_docs/patches/0001-fix-retriever-release-ioexception.patch`
and applied automatically by the activated `apply-patches.yml` workflow
(github-actions[bot], commit `2f856b9a`, exactly +2/−2 lines; the
already-applied patch 0002 was skipped by the per-patch gate). One
non-bot push later (`ff5e834b`), the `Android build` runs are **GREEN**
on JDK 17 / AGP 8.13.0 / Gradle 8.14.9 *including the RenderScript
compile* — the first fully green CI build since Phase 1; the debug APK
uploads as the `ProjectCamera-debug-apk` artifact. The operational
GITHUB_TOKEN no-trigger rule (bot pushes do not start other workflows —
one small non-bot push runs CI on the fixed head) is documented in
`_docs/workflows/README.md` and `_docs/patches/README.md`.

## Roadmap (Phase 4+)

- [x] Phase 4: GCam reference systems — LMC 8.4 / AGC 8.4 style config
      system + Automatic Gain Control engine + GCam studio screen.
- [x] Phase 5: Live intelligence — LiteRT 2.5.0 (CompiledModel API)
      scene classifier + LiveMeter/FocusPeaking/CaptureAdvisor engines +
      live studio screen (`net.sourceforge.opencamera.live`).
- [x] Phase 6: post-capture pipeline — AGC/LMC roadmap Tahap 1-5
      (versioned .pcprofile profiles, tone/gamma curve + .cube LUT color
      stage, coroutine job queue, provenance records, pipeline studio
      screen, JVM unit tests) — see the Phase 6 section above and
      `_docs/ROADMAP_AGC_LMC.md`.
- [x] Phase 7: HDR+ multi-frame burst — exposure bracket planner +
      Gaussian-pyramid coarse-to-fine alignment + robust linear-light
      merge (`net.sourceforge.opencamera.hdrplus`, 46 JVM unit tests,
      no new dependencies) + HDR+ burst studio screen — §11 item 3 of
      TECHNOLOGY_ANALYSIS.md.
- [x] Phase 8: Night mode multi-frame — Night Sight-style merge on the
      Phase 7 engine (`net.sourceforge.opencamera.night`: planner +
      dark-frame subtraction + tone map around the unchanged align/merge
      core, 41 JVM unit tests, no new dependencies) + night studio
      screen — the Night Mode row of TECHNOLOGY_ANALYSIS.md §3.
- [x] Phase 9: vendor extensions studio — CameraX ExtensionsManager OEM
      Night/Bokeh/HDR/Auto modes with an explicit baseline fallback
      (`tools.ExtensionModeCatalog` pure-Kotlin catalog + 9 JVM unit
      tests + `tools.ExtensionsStudioActivity`; §11 item 6 of
      TECHNOLOGY_ANALYSIS.md).
- [x] Workflows: `_docs/workflows/` is the single source of truth per the
      repo rule; android-build.yml + release.yml ACTIVE in
      `.github/workflows/` since 2026-12-26 02:46 (mirrors kept in sync).
- [x] Activate `_docs/workflows/apply-patches.yml` (synced 2026-12-26
      04:37 UTC; first run 04:44 UTC applied the staged CI fix
      `_docs/patches/0001-fix-retriever-release-ioexception.patch` as
      commit `2f856b9a`); CI green on `ff5e834b` (~05:00 UTC) — first
      green build since Phase 1.
- [ ] Re-apply the staged `_docs/workflows/android-build.yml` to the
      active copy: it now also runs the scoped JVM unit tests of the
      pipeline, hdrplus, night AND tools packages (`testDebugUnitTest
      --tests net.sourceforge.opencamera.pipeline.* --tests
      net.sourceforge.opencamera.hdrplus.* --tests
      net.sourceforge.opencamera.night.* --tests
      net.sourceforge.opencamera.tools.*`). The 2026-12-27 sync attempts
      — including the one from the Phase 9 branch itself — were rejected
      again (403 — the integration token's workflows permission is still
      revoked); the staged copy remains the pending activation per
      `_docs/workflows/README.md`, and the dev/modernize sync PR carries
      the last manually-pushed active-copy update (night filters). PR #9
      (merged 2026-12-28) landed the Phase 6-9 test step on master's
      ACTIVE copy; the Phase 11a `gpu.*` filter is staged and again
      awaits the manual copy step (the ACTIVE-copy push from the Phase
      11a branch was rejected with the same 403).
- [~] Migrate the RenderScript HDR / noise-reduction / panorama pipeline
      (deprecated since API 31) to GPU compute shaders — this also removes
      the `llvm-rs-cc`/libncurses5 CI dependency. **IN PROGRESS — Phase 11a
      done (2026-12-28)**: GLES 3.1 compute foundation
      (`net.sourceforge.opencamera.gpu`: policy + shader sources + CPU
      reference + EGL runtime + facade, 37 JVM tests) + the first script
      port `create_mtb.rs`; the one-script-per-PR arc and its stages are
      tabulated in the Phase 11a section above. `buildFeatures.renderScript`
      and the ncurses CI step drop in the switchover PR after 11b–11h.
- [x] Phase 10: reference scene model export pipeline —
      `_docs/scene-model/export_pc_scene_model.py` +
      `_docs/SCENE-MODEL-EXPORT.md` (MobileNetV2 classifier sliced to a
      curated 19-synset / 12-Indonesian-label scene subset with a provably
      exact weight surgery, the 0..1 preprocess baked into the graph,
      dynamic-range int8 verified at 2.44 MB). The model binary itself is
      generated by running the script — the repo ships the verified
      pipeline, never a bundled model, per the Phase 3b/5b model-optional
      pattern. Remaining owner step: run the script, drop the artifacts
      into `app/src/main/assets/models/`, verify top-3 on 10 real scenes.
- [ ] Modern media storage: `READ_MEDIA_IMAGES` handling + Android photo
      picker instead of legacy storage permissions.
- [ ] Test suite refresh — the legacy `android.test` classes used by the
      upstream instrumentation tests are deprecated.
- [ ] Gradle version catalog (`libs.versions.toml`) and R8/minified release
      builds with proper keep rules (incl. LiteRT + ONNX keep rules).
- [ ] Release automation: signing config + cut releases via the staged
      `_docs/workflows/release.yml`.
