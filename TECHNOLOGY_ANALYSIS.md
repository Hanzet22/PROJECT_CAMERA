# TECHNOLOGY ANALYSIS & RECOMMENDATIONS
# PROJECT_CAMERA (Open Camera fork)

> Analisis teknologi dan fitur yang bagus untuk pengembangan PROJECT_CAMERA.
> Referensi utama: **LMC 8.4** (Hasli), **AGC** (BigKaka), CameraX modern, Photon Camera, RealCamMI, dan best practices Android Camera.

**Versi:** v2.6 (28 Desember 2026 — update dari v2.5: **migrasi RenderScript → GPU DIMULAI — Phase 11a fondasi GLES 3.1 compute + port `create_mtb.rs`**, lihat §11 item 4)  
**Branch:** `dev/modernize`

---

## 1. Ringkasan Proyek Saat Ini

PROJECT_CAMERA adalah fork dari **Open Camera 1.48.3** yang sudah dimodernisasi:
- Toolchain: AGP 8.13, Gradle 8.14, JDK 17, compileSdk 36
- Sudah ada: CameraX tools (Scanner, Sensor Inspector)
- Phase 3: HG-ESR-NET reconstruction pipeline (ONNX Runtime 1.32.0)
- Phase 4: GCam-style config system + AGC engine + GCam Studio
- Phase 5: **Live intelligence** — LiveMeter + FocusPeaking + CaptureAdvisor + scene classifier **LiteRT 2.5.0** (CompiledModel API) + Live studio
- Phase 6: **Post-capture pipeline** — AGC/LMC roadmap Tahap 1-5 (profile schema berversi, tone/gamma curve + .cube LUT, job queue coroutine, provenance records, pipeline studio)
- Phase 7: **HDR+ multi-frame burst** — `ExposureBracketPlanner` + pyramid `GridAligner` + robust `BurstMerger` (linear light, Wiener-style) + `HdrPlusPipeline` + 46 JVM unit test + **HDR+ burst studio** (`net.sourceforge.opencamera.hdrplus`, §11 item 3 SELESAI)
- Phase 8: **Night Mode multi-frame (Night Sight-style)** — `NightPlanner` (metering scene → gain/stack/dark-frame plan) + `DarkFrameSubtractor` (linear-light + hot-pixel) + `NightToneMap` (gain → shadow lift → shoulder) + `NightPipeline` (komposisi di atas engine Phase 7) + 41 JVM unit test + **Night studio** (`net.sourceforge.opencamera.night`, baris Night Mode tabel §3 SELESAI)
- Phase 9: **Vendor extensions studio** — `ExtensionModeCatalog` (pure Kotlin: mode ints mirror androidx ExtensionMode, `selectorPlan` fallback policy) + **9 JVM unit test** + `ExtensionsStudioActivity` (kartu mode dibangun dari katalog; OEM Night/Bokeh/HDR/Auto via `ExtensionsManager`, fallback baseline eksplisit) (`net.sourceforge.opencamera.tools`, §11 item 6 SELESAI)
- Phase 10: **Model scene reference (pipeline export)** — `_docs/scene-model/export_pc_scene_model.py` (MobileNetV2 → 19 synset scene / 12 label Indonesia, surgery klasifier eksak + preprocess 0..1 di-bake ke graph, dynamic-range int8 2.44 MB terverifikasi `tf.lite.Interpreter`) + `_docs/SCENE-MODEL-EXPORT.md` (§11 item 2 SELESAI — model di-generate via script, tidak di-bundel)
- Phase 11a: **GPU compute foundation** — GLES 3.1 compute engine `net.sourceforge.opencamera.gpu` (policy + shader sources + CPU reference kernels + EGL runtime + facade) + port script pertama `create_mtb.rs` + **37 JVM unit test** (§11 item 4 BERJALAN — migrasi RenderScript satu script per PR)
- Workflows di-stage di `_docs/workflows/` (source of truth) — ketiganya **AKTIF** di `.github/workflows/`: android-build.yml, release.yml, apply-patches.yml
- **CI hijau** di `Android build` sejak 26 Des ~05:00 UTC (debug APK di-upload sebagai artifact tiap push/PR); step test JVM ter-scoped mencakup paket `pipeline.*` + `hdrplus.*` + `night.*` + `tools.*` di copy aktif sejak PR #9 (28 Des) — filter `gpu.*` (Phase 11a) di copy staged, aktivasi copy aktif lewat manual copy step (403 workflows permission)

---

## 2. Referensi Utama: LMC 8.4 & AGC

### LMC 8.4 (Hasli)
Popular GCam port dengan fokus pada:
- **HDR+ / HDR+ Enhanced** — multi-frame stacking
- **Night Sight** — low-light multi-frame
- **Lib Patcher** — kontrol granular noise, sharpness, saturation, highlight per lens
- **Profile system** — multiple looks (Natural, Leica, Pro, LDR, dll)
- **XML Config** — mudah di-share dan di-load
- Manual controls + Focus Peaking
- Auxiliary camera support

### AGC (BigKaka)
- **Automatic Gain Control** style processing
- Real-time / advanced patching
- Profile switching
- Strong multi-frame HDR+ implementation
- Device-specific optimizations (noise models, color transform)

**Yang sudah diimplementasi di PROJECT_CAMERA (Phase 4 + Phase 7 + Phase 8):**
- GCam Config Parser (XML style)
- GcamProfile mapping
- AGC-style auto gain controller
- Color pipeline (Leica, LDR, vibrance, dll)
- GCam Studio Activity
- **Multi-frame HDR+ burst: exposure bracket planner + alignment + robust merge (Phase 7)**
- **Night mode multi-frame: planner + dark-frame subtraction + tone map di atas engine HDR+ (Phase 8)**

---

## 3. Teknologi & Fitur yang Direkomendasikan

### Prioritas Tinggi

| Fitur / Teknologi | Sumber Referensi | Manfaat | Status di PROJECT_CAMERA |
|-------------------|------------------|---------|--------------------------|
| Multi-frame HDR+ stacking | LMC / AGC / Google | Dynamic range jauh lebih baik | **Sudah (Phase 7 — paket `hdrplus`: bracket + align + robust merge)** |
| Night Mode (multi-frame) | LMC / AGC | Low-light quality | **Sudah (Phase 8 — paket `night`: planner + dark-frame + tone map di atas engine Phase 7)** |
| Profile / Preset system | LMC / AGC | User bisa simpan & switch look | Sudah (Phase 4) |
| Lib Patcher style controls | LMC | Fine-tune noise/sharpness/sat | Partial (AGC + color + noise stage) |
| CameraX migration | Google official | Lebih modern, stabil, feature-rich | Partial (tools sudah pakai) |
| RAW (DNG) capture | Semua pro camera | Editing flexibility | Sudah di Open Camera upstream |
| Focus Peaking + Histogram | LMC / Pro apps | Manual shooting lebih akurat | **Sudah (Phase 5 — FocusPeaking + LiveMeter)** |
| On-device scene intelligence | Modern camera apps | Advisor & scene insight real-time | **Sudah (Phase 5 — LiteRT 2.5.0)** |

### Prioritas Sedang

| Fitur / Teknologi | Sumber | Catatan |
|-------------------|--------|---------|
| Real-time LUT (.cube / .xmp) | Photon Camera / LMC | WYSIWYG color grading di viewfinder (parser + apply sudah ada dari Phase 6b; tinggal wiring preview) |
| Vendor Camera Extensions | CameraX | **Sudah (Phase 9)** — Night/Bokeh/HDR/Auto OEM di extensions studio, fallback baseline eksplisit; FACE_RETOUCH menyusul |
| Ultra HDR / 10-bit | CameraX 1.5+ | Better dynamic range di JPEG |
| Auxiliary lens switching | LMC / AGC | Ultrawide, tele, macro |
| ZSL (Zero Shutter Lag) | GCam | Capture lebih responsif |

### Prioritas Rendah / Future

- Astrophotography mode
- Motion Photos
- Advanced video (EIS, high bitrate, log profiles)
- Full Jetpack Compose UI rewrite
- RenderScript → OpenGL/Vulkan migration (sudah di roadmap — **BERJALAN sejak Phase 11a**)

---

## 4. Stack Teknologi Modern yang Cocok

### Camera Stack
- **Camera2 API** (sudah dipakai) — tetap dipertahankan untuk kontrol rendah
- **CameraX 1.7+** — direkomendasikan untuk fitur baru (Extensions, Ultra HDR, RAW, concurrent cameras)
- **Feature Group API** (CameraX 1.5+) — kombinasi fitur yang aman (HDR + 60fps + stabilization)

### Processing
- **ONNX Runtime 1.32.0** — sudah dipakai untuk HG-ESR-NET (rekonstruksi)
- **LiteRT 2.5.0** (Google AI Edge) — **sudah dipakai Phase 5** untuk scene intelligence (klasifikasi on-device); runtime ringan, model int8/float32
- **Pure Kotlin engine** — **dipakai Phase 7 + Phase 8** untuk HDR+ burst dan Night Mode (bracket/night planner, pyramid alignment, robust merge, dark-frame subtraction, tone map): deterministik, JVM-testable, tanpa dependensi native
- **GLES 3.1 compute** — **dipakai Phase 11a** untuk fondasi migrasi RenderScript (`net.sourceforge.opencamera.gpu`): shader compute di GPU perangkat + fallback CPU reference murni Kotlin; dipilih di atas RenderEffect (tak punya atomics/read-modify-write untuk kernel histogram/align)
- **OpenCV** — opsi image alignment/stacking alternatif (tidak diperlukan lagi untuk HDR+ dasar; Phase 7 menunjukkan block-matching murni Kotlin cukup untuk basis yang solid)
- **OpenGL ES / Vulkan** — real-time effects di preview + migrasi RenderScript

### UI & Architecture
- **Jetpack Compose** — untuk tools baru (opsional)
- **Kotlin Coroutines** — async processing (sudah dipakai)
- **Material 3** — modern design (Theme.ProjectCamera.Tools)

### Storage & Media
- **MediaStore** + Android Photo Picker (sudah dipakai di studio-studio, termasuk HDR+ burst studio dan Night studio)
- **ExifInterface** — metadata handling (dipakai Phase 7/8 untuk exposure time + ISO per frame)

---

## 5. Referensi Open Source Lain yang Bagus

| Project | Kekuatan | Link |
|---------|----------|------|
| **Photon Camera** | LUT real-time, multi-frame, modern UI | github.com/bjzhou/PhotonCamera |
| **RealCamMI** | AI scene detection, MiDaS bokeh, tonemap profiles (fork Open Camera style) | github.com/Persona78/RealCamMI |
| **Open Camera upstream** | Stable base, manual controls, panorama, HDR | sourceforge.net/p/opencamera |
| **CameraX samples** | Best practices resmi Google | github.com/android/camera-samples |
| **HDR+ paper (Hasinoff et al. 2016)** | Referensi algoritma burst photography yang Phase 7 implementasikan independen | ai.googleblog.com / SIGGRAPH Asia 2016 |

---

## 6. Rekomendasi Roadmap Lanjutan

### Short-term (bisa dikerjakan sekarang)
1. ~~**Focus Peaking + Histogram** di viewfinder~~ — **SELESAI (Phase 5)**
2. Perkuat **GCam Studio** dengan lebih banyak profile looks
3. ~~Simple multi-frame capture (burst + basic stacking)~~ — **SELESAI (Phase 7)**; lanjut: verifikasi perangkat nyata + integrasi burst capture langsung dari Camera2
4. Improve AGC engine dengan noise model yang lebih baik

### Mid-term
1. Migrasi bertahap fitur baru ke **CameraX**
2. Real-time LUT preview (parser + apply sudah ada dari Phase 6b)
3. ~~On-device scene detection~~ — **SELESAI (Phase 5, LiteRT)**; ~~model reference + label Indonesia~~ — **SELESAI (Phase 10 — pipeline export + 12 label Indonesia)**
4. Selesaikan RenderScript → GPU migration — **BERJALAN (Phase 11a: fondasi GLES 3.1 compute + port `create_mtb.rs` selesai; sisa arc 11b–11h + switchover)**
5. Verifikasi HDR+ burst dan Night merge di perangkat nyata (selera align, ghost suppression, runtime per resolusi)

### Long-term
1. ~~Full Night Mode / HDR+ pipeline~~ — **SELESAI**: HDR+ burst (Phase 7) + Night Mode multi-frame dengan dark-frame subtraction dan motion metering (Phase 8); lanjut: integrasi burst capture langsung dari Camera2
2. Advanced video features
3. Optional Compose UI rewrite untuk camera screen

---

## 7. Kesimpulan (v1)

PROJECT_CAMERA sudah berada di jalur yang sangat bagus dengan Phase 4 (GCam-style config + AGC).  
Yang paling worth-it untuk ditambahkan selanjutnya berdasarkan popularitas LMC/AGC:

1. **Multi-frame processing** (HDR+ / Night) — **Phase 7 mewujudkan HDR+ burst-nya; Phase 8 mewujudkan Night Mode-nya**
2. **Focus Peaking + Histogram** — **SELESAI (Phase 5)**
3. **Lebih banyak profile looks + LUT support** — parser LUT sudah ada (Phase 6b)
4. **CameraX** untuk fitur modern

Base Open Camera + modernisasi yang sudah dilakukan + GCam reference system + HDR+ multi-frame engine + Night mode = fondasi yang solid untuk kamera open-source yang powerful.

---

## 8. KEPUTUSAN TEKNOLOGI DIKOMIT — Phase 5 (PILIHAN SAYA)

> Mandat: "Gunakan Teknologi baru (ini Wajib ada Pilihan Darimu)". Ini **keputusan saya**, bukan daftar opsi lagi.

### Pilihan saya: **LiteRT 2.5.0 (Google AI Edge) — API `CompiledModel`**

Koordinat: `com.google.ai.edge.litert:litert` **2.5.0** (Google Maven, rilis stabil terbaru **r26a, 16 Desember 2026**; diverifikasi langsung ke `maven-metadata.xml`: versi 0.1.0 → 2.5.0).

**Alasan saya memilih LiteRT:**

1. **Jurus baru yang nyata, bukan ganti kosmetik.** Repo ini sudah punya ONNX Runtime (rekonstruksi berat). LiteRT mengisi celah yang ONNX tidak sasar: model klasifikasi ringan int8/float32 yang jalan di **CPU setiap frame** tanpa membebani pipeline capture.
2. **Posisi upstream paling sehat.** LiteRT adalah penerus resmi TensorFlow Lite (rebrand 2024); artefak `org.tensorflow:tensorflow-lite` sudah EOL, dan API lama `org.tensorflow.lite.Interpreter` dinyatakan **deprecated** oleh panduan resmi Google (litert-runtime skill, 28 Okt 2026). Memilih 2.x sekarang = tidak menumpuk utang teknis.
3. **API modern yang sudah saya verifikasi langsung ke sumber.** Permukaan `CompiledModel` (Environment → create → createInputBuffers/createOutputBuffers → writeFloat → run → readFloat, `getInputTensorType("args_0").layout.dimensions`) diverifikasi terhadap kode sumber `google-ai-edge/LiteRT` (Model.kt, TensorBuffer.kt) **dan** contoh resmi Android Google (litert-samples, LiteRtRunner.kt).
4. **Mandat performa yang jelas dan bisa dipatuhi.** Panduan resmi LiteRT mewajibkan: buffer dialokasi sekali & di-reuse, single-thread confinement, warm-up inference, buffer ditutup sebelum model. Semua sudah diimplementasi di `SceneClassifier` (§9).
5. **Tidak konflik dengan stack lama.** Tidak ada artefak `org.tensorflow:tensorflow-lite*` di build (aturan anti-duplicate-class), dan `litert` saja cukup untuk CPU (tanpa `litert-gpu`).
6. **Bukti kecocokan proyek.** minSdk 29 ≥ 24 (syarat AAR 2.x), AGP menyimpan `.tflite` uncompressed sehingga model bisa di-memory-map dari assets, dan pola "model-opsional" Phase 3/4 langsung cocok: tanpa model, sistem degrades ke heuristic — tidak pernah memblokir build.

### Alternatif yang saya tolak (dan alasannya)

| Alternatif | Kenapa ditolak |
|---|---|
| **ML Kit** (com.google.mlkit) | Distribusi terikat Play Services / model bundel besar; kontrol runtime & thread confinement lebih sempit; tidak transparan untuk fork GPL |
| **MediaPipe Tasks** | Sangat bagus untuk vision graph, tapi lebih berat dari kebutuhan (klasifikasi 1-label-set), dan API Android-nya fokus task fixed — kurang fleksibel untuk swap model komunitas |
| **TFLite legacy** (`org.tensorflow:tensorflow-lite`) | EOL + deprecated; mempertahankan utang teknis justru bertentangan dengan mandat "teknologi baru" |
| **LiteRT 1.x + API Interpreter** | Jalan, tapi menahan diri di API yang sedang diminggikan upstream; 2.x = jalur utama ke depan |
| **ONNX Runtime untuk scene classifier juga** | Bisa, tapi ONNX Runtime berat untuk model kecil per-frame; pemisahan peran (ONNX = rekonstruksi, LiteRT = inteligensi real-time) lebih bersih |
| **CameraX Extensions (OEM)** | Kualitas tergantung vendor, tidak deterministik di perangkat luas; bukan "sistem" yang bisa kita kontrol |
| **OpenCV untuk HDR+ burst (Phase 7)** | Bisa, tapi menambah dependensi native besar (~40 MB) hanya untuk block-matching yang bisa ditulis murni Kotlin + unit-testable; Phase 7 membuktikan engine mandiri cukup untuk fondasi HDR+ |

---

## 9. Yang Sudah Diimplementasikan (Phase 5) — Live Intelligence

Semua di `app/src/main/java/net/sourceforge/opencamera/live/` + resources:

| Komponen | File | Fungsi |
|---|---|---|
| Metering engine | `LiveMeter.kt` | Grid luma (96/256 kolom) dari YUV_420_888, histogram 64-bin, P50/P90/P95, clip/crush ratio, kontras, noise Laplacian, motion energy, render histogram |
| Focus peaking | `FocusPeaking.kt` | Sobel adaptif → overlay hijau alpha-by-strength + coverage % |
| Capture advisor | `CaptureAdvisor.kt` | Aturan deterministik → rekomendasi (NIGHT/HIGHLIGHTS/HDR/NOISE/MOTION/FLICKER/SCENE) dengan severity 1–3 |
| Scene classifier | `SceneClassifier.kt` | **LiteRT 2.5.0 CompiledModel** — model-opsional, warm-up, buffer reuse, geometry via `args_0` atau nama file, NHWC/NCHW, 0..1, softmax-if-needed, top-3 |
| Pipeline | `LiveAnalysisPipeline.kt` | Orkestrasi per-frame: metering tiap frame, peaking tiap 2, klasifikasi tiap 15, histogram tiap 5, advisor tiap frame; rotasi 0/90/180/270 diterapkan saat sampling RGB; ImageProxy ditutup tepat sekali |
| Studio | `LiveIntelligenceActivity.kt` + `activity_live.xml` | Preview + overlay peaking + histogram + readout metering + label scene + kartu advisor + toggle peaking + pause/resume |
| Wiring | Manifest (`LIVE_INTELLIGENCE` action), shortcuts.xml (`pc_shortcut_live`), `pc_live_*` strings, `build.gradle` (LiteRT 2.5.0) | Semua entry point + resource |

**Status build:** **hijau penuh, terverifikasi di CI** — fix `MediaMetadataRetriever.release()` (multi-catch `IOException | RuntimeException`) diterapkan otomatis oleh workflow `apply-patches.yml` sebagai commit `2f856b9a` (+2/−2 baris), dan run `Android build` di head `ff5e834b` **sukses** pada 26 Des ~05:00 UTC: `:app:assembleDebug` lulus end-to-end di CI (JDK 17, AGP 8.13.0, Gradle 8.14.9, kompilasi RenderScript termasuk) — **build hijau pertama sejak Phase 1**, debug APK ter-upload sebagai artifact `ProjectCamera-debug-apk`.

---

## 10. Kontrak Model `pc_scene_*.tflite` (untuk model komunitas)

Agar siapa pun bisa drop-in model tanpa menyentuh kode:

1. **Penamaan & lokasi**: `app/src/main/assets/models/pc_scene_<size>.tflite` (atau root assets). `<size>` = sisi input (contoh `pc_scene_224.tflite` = 224×224). Label: `pc_scene_<size>.txt` (satu label per baris, urut index output) atau `labels.txt` generik.
2. **Input**: float32, rank-4, NHWC `[1,H,W,3]` atau NCHW `[1,3,H,W]`, nilai 0..1 (dinormalisasi otomatis). Geometry dibaca otomatis dari tensor `args_0`; kalau tidak tersedia, dipakai `<size>` dari nama file.
3. **Output**: 1 tensor datar berupa logits **atau** probabilitas (softmax otomatis hanya jika sum ≠ 1).
4. **Rekomendasi model**: MobileNetV2/V3 atau EfficientNet-Lite int8 ≤ 5 MB, dataset scene (night, beach, snow, food, document, portrait, indoor/outdoor, low-light).
5. **Tanpa model**: sistem tetap jalan penuh dengan advisor heuristik (kartu status menampilkan "heuristic advisor only").
6. **Model reference (Phase 10)**: `_docs/SCENE-MODEL-EXPORT.md` + `_docs/scene-model/export_pc_scene_model.py` menghasilkan `pc_scene_224.tflite` (dynamic-range int8 **2.44 MB**) + `pc_scene_224.txt` (12 label Indonesia) yang memenuhi seluruh kontrak di atas — geometry lewat fallback nama file (input tensor bernama `serving_default_pc_scene_input:0`), output probabilitas lolos tanpa transformasi.

---

## 11. Peta Implementasi Lanjutan (Phase 6+) — langkah konkret

| # | Item | Teknologi | Ruang lingkup | Kriteria selesai | Risiko |
|---|---|---|---|---|---|
| 1 | ~~**Aktivasi workflow**~~ — **SELESAI (26 Des)** | GitHub Actions | Ketiga workflow AKTIF (android-build + release sejak 02:46; apply-patches di-sync 04:37, run pertama 04:44 menerapkan patch 0001 otomatis sebagai `2f856b9a`) | ✅ **CI hijau** di `ff5e834b` (~05:00 UTC) | — |
| 2 | **Model scene reference** — **PIPELINE SELESAI (Phase 10)** | LiteRT | `_docs/scene-model/export_pc_scene_model.py` + `_docs/SCENE-MODEL-EXPORT.md`: MobileNetV2 (ImageNet) → klasifier di-slice ke 19 synset scene / 12 label Indonesia (surgery eksak, terverifikasi 1.43e-06) + preprocess 0..1 di-bake ke graph + dynamic-range int8 (2.44 MB, terverifikasi `tf.lite.Interpreter`) / full-int8 opsional dengan dataset kalibrasi; model di-generate lewat script, tidak di-bundel | ✅ Pipeline: export + verifikasi interpreter hijau di sesi 28 Des (surgery eksak, I/O float32 kontrak §10, fallback nama file NHWC 224 tepat); sisa: jalankan script → drop-in `assets/models/` → uji top-3 di 10 scene perangkat nyata | Sedang — akurasi int8 mengikuti dataset kalibrasi |
| 3 | **Multi-frame burst capture (HDR+ style)** — **SELESAI (Phase 7)** | Pure Kotlin engine (bracket + align + merge), studio merge burst hasil pick | `ExposureBracketPlanner` (layout EV genap + kompensasi ISO + flicker-safe 10 ms), `LumaPyramid` (Burt-Adelson REDUCE), `GridAligner` (block matching coarse-to-fine, floor 2× tile), `BurstMerger` (bobot Wiener robust di linear light + ghost suppression), `HdrPlusPipeline` (normalisasi EV, align working-res, stats per frame) + **46 unit test JVM** + HDR+ burst studio (EXIF exposure/ISO → EV vs median → sigma) | ✅ Unit test membuktikan: alignment exact-recovery, variance turun saat merge, tile ghost di-drop fallback ke reference, burst + shift + EV offset merge mendekati reference; verifikasi perangkat nyata menyusul via studio | Sedang — floor 2× tile + asumsi band-limited terdokumentasi; sub-pixel + GPU menyusul (§ item 4) |
| 4 | **Migrasi RenderScript → GPU** — **BERJALAN (Phase 11a)** | GLES 3.1 compute shader (fondasi `net.sourceforge.opencamera.gpu`), bukan RenderEffect (tak punya atomics/read-modify-write untuk kernel histogram/align) | Port `src/main/rs` (HDR/NR/panorama) satu script per PR. **Phase 11a (28 Des):** fondasi transport + policy + CPU reference + facade (37 unit test JVM) + port script pertama `create_mtb.rs` (create_mtb / create_greyscale / create_greyscale_f) dengan fallback CPU total dan provenance `MtbRoute` untuk uji A/B; arc 11b–11h di-tabel di MODERNIZATION.md | Build tanpa `renderScript true`; langkah ncurses dihapus (keduanya turun di PR switchover setelah 11b–11h + A/B perangkat) | Tinggi — perubahan perilaku visual; uji A/B per script |
| 5 | **Real-time LUT (.cube)** — **PARSIAL (Phase 6b)** | Parser + overlay preview | ~~Parser + apply~~ selesai di `pipeline.color`; sisa: grading WYSIWYG di viewfinder | Warna preview ≈ hasil render | Sedang |
| 6 | **CameraX Extensions** — **SELESAI (Phase 9)** | CameraX 1.7 ExtensionsManager (`camera-extensions` 1.7.0, stable terbaru) | `ExtensionModeCatalog` (mirror konstanta androidx ExtensionMode — NONE=0/BOKEH=1/HDR=2/NIGHT=3/FACE_RETOUCH=4/AUTO=5, diverifikasi ke api txt 1.7.0 — + `selectorPlan` fallback) + **9 unit test JVM** + `ExtensionsStudioActivity` (kartu mode dibangun dari katalog, `isExtensionAvailable` per mode di kamera belakang, rebind Preview + ImageCapture via `getExtensionEnabledCameraSelector`, JPEG q95 → MediaStore `EXT_`) + manifest `EXTENSIONS` + shortcut "Vendor extensions" | ✅ Unit test: mirror konstanta androidx, plan 3-arah (ada → EXTENSION_SELECTOR, hilang → BASELINE_FALLBACK, tak dikenal → BASELINE_FALLBACK); fallback jelas di perangkat tanpa OEM ext (label kartu + toast) — verifikasi perangkat nyata menyusul | Rendah — kualitas efek bergantung vendor; studio selalu bisa dipakai lewat baseline |
| 7 | **R8 + version catalog** | Gradle | `libs.versions.toml` + minify release + keep rules LiteRT/ONNX/ZXing | assembleRelease sukses & APK < baseline | Sedang |
| 8 | **Night Mode multi-frame (Night Sight-style)** — **SELESAI (Phase 8)** | Pure Kotlin di atas engine Phase 7 | `NightPlanner` (metering scene → target gain dengan cap highlight, ladder frame berbasis motion, keputusan dark frame), `DarkFrameSubtractor` (subtraksi linear-light + penggantian hot-pixel di KEDUA gambar, anti black-hole), `NightToneMap` (gain → shadow lift → shoulder; identity sRGB eksak saat gain ≤ 1), `NightPipeline` (komposisi: seleksi frame → dark frame → `HdrPlusPipeline` tak berubah → tone) + **41 unit test JVM** + Night studio (burst 2–8 + dark frame opsional, EXIF → EV vs median, SeekBar target brightness 20–60%, save/share MediaStore) | ✅ Unit test: gain formula eksak, shoulder 176 < 244 ≤ 255, hot-pixel hilang (center == tetangga), temporal averaging, clamp nol; verifikasi perangkat nyata menyusul | Rendah-Sedang — kualitas merge mengikuti engine Phase 7 yang sudah teruji 46 test |

**Urutan yang saya sarankan:** 4 → 7 (item 1, 2, 3, 6, 8 selesai — item 2 berupa pipeline export yang model-nya di-generate via script; item 5 parsial — sisa real-time preview). Item 3 (HDR+ burst) adalah lompatan kualitas terbesar bergaya LMC/AGC dan jadi fondasi langsung item 8 (Night Mode); item 4 membuka AGP 9.

---

## 12. Kesimpulan (v2.3)

Phase 5 mengeksekusi keputusan teknologi (LiteRT 2.5.0 CompiledModel), Phase 6 mengeksekusi roadmap AGC/LMC Tahap 1-5 (pipeline post-capture), Phase 7 mengeksekusi item 3 (HDR+ multi-frame burst), dan **Phase 8 mengeksekusi baris Night Mode dari tabel Prioritas Tinggi §3: Night Sight-style multi-frame di atas engine Phase 7** — `NightPlanner` (metering scene → target gain dengan cap highlight + ladder frame berbasis motion + keputusan dark frame), `DarkFrameSubtractor` (subtraksi linear-light dengan penggantian hot-pixel di kedua gambar, anti black-hole), `NightToneMap` (gain → shadow lift → highlight shoulder; identity sRGB eksak saat gain ≤ 1), `NightPipeline` (seleksi frame → dark frame → merge Phase 7 tak berubah → tone) — semuanya pure Kotlin tanpa dependensi baru, dijaga **41 unit test JVM** yang diverifikasi lokal dengan kotlinc 2.5.0 + JUnitCore (OK, 41 tests), plus **Night studio** (burst 2–8 frame + dark frame opsional, EXIF → EV vs median, SeekBar target brightness, save/share MediaStore) dengan entry point manifest (`NIGHT_MODE`) + shortcut.

**Phase 9 mengeksekusi item 6 (CameraX Extensions)**: `ExtensionModeCatalog` — katalog pure Kotlin yang menyalin konstanta `androidx.camera.extensions.ExtensionMode` (NONE=0, BOKEH=1, HDR=2, NIGHT=3, FACE_RETOUCH=4, AUTO=5, diverifikasi ke API surface androidx) dan menguji kebijakan fallback sebagai logika (`selectorPlan`: mode yang tidak disediakan OEM tidak pernah dinonaktifkan — studio memakai selector baseline dengan penjelasan eksplisit; mode tak dikenal degrade dengan cara yang sama) — dijaga **9 unit test JVM**, plus **Vendor extensions studio** (`ExtensionsStudioActivity`: kartu mode dibangun langsung dari katalog, ketersediaan per mode via `isExtensionAvailable` di kamera belakang, rebind Preview + ImageCapture lewat `getExtensionEnabledCameraSelector` sehingga pipeline OEM tampil di viewfinder DAN masuk ke JPEG; capture JPEG q95 → MediaStore `EXT_` + share) dengan entry point manifest (`EXTENSIONS`) + shortcut "Vendor extensions".

**Phase 10 mengeksekusi pipeline §11 item 2 (model scene reference)**: `_docs/scene-model/export_pc_scene_model.py` — MobileNetV2 ImageNet dengan klasifier Dense(1000) di-slice ke subset 19 synset scene (12 label Indonesia: pantai, danau, lembah, gunung berapi, terumbu karang, tebing, dermaga, rumah kaca, toko buku, restoran, bioskop, makanan). Slice-nya **eksak** — logit di index terpilih identik dengan model penuh (terverifikasi 1.43e-06); preprocess `2x−1` di-bake ke graph sehingga kontrak input 0..1 §10 terpenuhi tanpa mengubah kode app; softmax di dalam graph; dynamic-range int8 **2.44 MB** (terverifikasi `tf.lite.Interpreter`: input float32 NHWC [1,224,224,3], output [1,19] ternormalisasi) + jalur full-int8 opsional dengan dataset kalibrasi. Sesuai pola model-optional Phase 3b/5b, repo mengirim pipeline terverifikasi — bukan binary model; model di-generate lewat script lalu di-drop ke `app/src/main/assets/models/` bersama `pc_scene_224.txt`, dan uji top-3 di 10 scene perangkat nyata menjadi langkah owner.

Empat runtime/engine kini punya peran bersih: **ONNX Runtime** = rekonstruksi (HG-ESR-NET), **LiteRT** = inteligensi real-time, **pure Kotlin engine** = computational photography deterministik (HDR+ burst + Night mode), **CameraX Extensions** = pipeline efek OEM vendor (Night/Bokeh/HDR/Auto) dengan fallback baseline. CI hijau penuh sejak 26 Des; step test JVM kini mencakup `pipeline.*` + `hdrplus.*` + `night.*` + `tools.*` + `gpu.*` (PR #9 mendaratkan step itu di copy aktif master, 28 Des). **Migrasi RenderScript → GPU (item 4) berjalan sejak Phase 11a** — fondasi GLES 3.1 compute `net.sourceforge.opencamera.gpu` (policy + shader + CPU reference + runtime + facade, 37 unit test JVM) + port script pertama `create_mtb.rs`, arc satu-script-per-PR 11b–11h lalu switchover. Langkah lanjutan tercepat: lanjutkan arc port (11b align_mtb.rs), R8 + version catalog (item 7), dan verifikasi di perangkat nyata — drop-in model scene reference hasil script Phase 10 (uji top-3 di 10 scene), HDR+ burst, Night merge, dan Extensions studio.

---

*Dokumen ini dihasilkan dari analisis teknologi LMC 8.4, AGC, CameraX, Photon Camera, RealCamMI, dan best practices Android Camera (Desember 2026). v2 menambahkan keputusan teknologi dikomit + peta implementasi lanjutan; pembaruan 26 Des menambahkan verifikasi build hijau (lokal) + kanal patch-as-payload (`_docs/patches/`); v2.1 (26 Des ~05:05 UTC) mencatat CI hijau terverifikasi — ketiga workflow aktif, patch 0001 auto-applied, run Android build sukses; v2.2 (27 Des) mencatat **Phase 7 HDR+ multi-frame burst selesai** (§11 item 3) — engine pure Kotlin + 46 unit test + studio; v2.3 (27 Des) mencatat **Phase 8 Night Mode multi-frame selesai** (baris Night Mode §3) — planner + dark-frame subtraction + tone map di atas engine Phase 7 + 41 unit test + Night studio; v2.4 (27 Des) mencatat **Phase 9 Vendor extensions studio selesai** (§11 item 6) — ExtensionsManager OEM Night/Bokeh/HDR/Auto + katalog pure Kotlin + 9 unit test + fallback baseline eksplisit; v2.5 (28 Des) mencatat **pipeline export model scene reference selesai** (§11 item 2) — surgery klasifier eksak + preprocess di-bake + dynamic-range int8 2.44 MB terverifikasi interpreter, model di-generate via script; v2.6 (28 Des) mencatat **migrasi RenderScript → GPU dimulai** (§11 item 4, Phase 11a) — fondasi GLES 3.1 compute + port script pertama `create_mtb.rs` dengan fallback CPU total, 37 unit test JVM.*
