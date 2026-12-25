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
- exifinterface **1.4.2**, ZXing core **3.5.4** (Apache-2.0), CameraX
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

## Building

```
./gradlew assembleDebug
```

JDK 17 required. RenderScript sources (`app/src/main/rs`) compile under
AGP 8.x thanks to `buildFeatures.renderScript true`.

## CI

`.github/workflows/android-build.yml` builds the debug APK on every push /
pull request (ubuntu-latest, JDK 17, Gradle caching) and uploads it as a
build artifact. The first CI runs exposed (and this repo now fixes):
- AAR metadata incompatibility of `core-ktx 1.20.0` with compileSdk 36 /
  AGP 8.13 (pinned to 1.18.0);
- the missing `buildFeatures.renderScript true` (ScriptC_* classes were
  not generated, 132 javac errors);
- `MediaMetadataRetriever.release()` now declares `IOException` at
  compileSdk 36 (caught in `MyApplicationInterface`).

## Roadmap (Phase 3+)

- [ ] Migrate the RenderScript HDR / noise-reduction / panorama pipeline
      (deprecated since API 31) to `RenderEffect` / custom GPU shaders.
- [ ] Modern media storage: `READ_MEDIA_IMAGES` handling + Android photo
      picker instead of legacy storage permissions.
- [ ] Test suite refresh — the legacy `android.test` classes used by the
      upstream instrumentation tests are deprecated.
- [ ] Gradle version catalog (`libs.versions.toml`) and R8/minified release
      builds with proper keep rules.
- [ ] Release automation (signed builds / GitHub releases).
