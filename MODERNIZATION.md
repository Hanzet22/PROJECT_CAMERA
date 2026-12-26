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
  `:app:compileDebugRenderscript` on ubuntu-latest);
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
- [x] Workflows: `_docs/workflows/` is the single source of truth per the
      repo rule; android-build.yml + release.yml ACTIVE in
      `.github/workflows/` since 2026-12-26 02:46 (mirrors kept in sync).
- [x] Activate `_docs/workflows/apply-patches.yml` (synced 2026-12-26
      04:37 UTC; first run 04:44 UTC applied the staged CI fix
      `_docs/patches/0001-fix-retriever-release-ioexception.patch` as
      commit `2f856b9a`); CI green on `ff5e834b` (~05:00 UTC) — first
      green build since Phase 1.
- [ ] Re-apply the staged `_docs/workflows/android-build.yml` to the
      active copy: it now also runs the scoped pipeline unit tests
      (`testDebugUnitTest --tests net.sourceforge.opencamera.pipeline.*`).
- [ ] Migrate the RenderScript HDR / noise-reduction / panorama pipeline
      (deprecated since API 31) to `RenderEffect` / custom GPU shaders —
      this also removes the `llvm-rs-cc`/libncurses5 CI dependency.
- [ ] Ship a reference `pc_scene_*.tflite` classifier (MobileNet-class,
      int8) + labels, and a `_docs/` export guide mirroring the
      HG-ESR-NET ONNX export doc.
- [ ] Modern media storage: `READ_MEDIA_IMAGES` handling + Android photo
      picker instead of legacy storage permissions.
- [ ] Test suite refresh — the legacy `android.test` classes used by the
      upstream instrumentation tests are deprecated.
- [ ] Gradle version catalog (`libs.versions.toml`) and R8/minified release
      builds with proper keep rules (incl. LiteRT + ONNX keep rules).
- [ ] Release automation: signing config + cut releases via the staged
      `_docs/workflows/release.yml`.
