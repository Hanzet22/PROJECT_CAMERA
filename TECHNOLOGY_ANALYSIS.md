# TECHNOLOGY ANALYSIS & RECOMMENDATIONS
# PROJECT_CAMERA (Open Camera fork)

> Analisis teknologi dan fitur yang bagus untuk pengembangan PROJECT_CAMERA.
> Referensi utama: **LMC 8.4** (Hasli), **AGC** (BigKaka), CameraX modern, Photon Camera, RealCamMI, dan best practices Android Camera.

**Versi:** v2.1 (26 Desember 2026 — update dari v2: **CI hijau terverifikasi**, lihat §9, §11 item 1)  
**Branch:** `dev/modernize`

---

## 1. Ringkasan Proyek Saat Ini

PROJECT_CAMERA adalah fork dari **Open Camera 1.48.3** yang sudah dimodernisasi:
- Toolchain: AGP 8.13, Gradle 8.14, JDK 17, compileSdk 36
- Sudah ada: CameraX tools (Scanner, Sensor Inspector)
- Phase 3: HG-ESR-NET reconstruction pipeline (ONNX Runtime 1.32.0)
- Phase 4: GCam-style config system + AGC engine + GCam Studio
- Phase 5: **Live intelligence** — LiveMeter + FocusPeaking + CaptureAdvisor + scene classifier **LiteRT 2.5.0** (CompiledModel API) + Live studio (baru, §9)
- Workflows di-stage di `_docs/workflows/` (source of truth) — ketiganya **AKTIF** di `.github/workflows/`: android-build.yml, release.yml, apply-patches.yml
- **CI hijau** di `Android build` sejak 26 Des ~05:00 UTC (debug APK di-upload sebagai artifact tiap push/PR)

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

**Yang sudah diimplementasi di PROJECT_CAMERA (Phase 4):**
- GCam Config Parser (XML style)
- GcamProfile mapping
- AGC-style auto gain controller
- Color pipeline (Leica, LDR, vibrance, dll)
- GCam Studio Activity

---

## 3. Teknologi & Fitur yang Direkomendasikan

### Prioritas Tinggi

| Fitur / Teknologi | Sumber Referensi | Manfaat | Status di PROJECT_CAMERA |
|-------------------|------------------|---------|--------------------------|
| Multi-frame HDR+ stacking | LMC / AGC / Google | Dynamic range jauh lebih baik | Belum (bisa ditambahkan) |
| Night Mode (multi-frame) | LMC / AGC | Low-light quality | Belum |
| Profile / Preset system | LMC / AGC | User bisa simpan & switch look | Sudah (Phase 4) |
| Lib Patcher style controls | LMC | Fine-tune noise/sharpness/sat | Partial (AGC + color) |
| CameraX migration | Google official | Lebih modern, stabil, feature-rich | Partial (tools sudah pakai) |
| RAW (DNG) capture | Semua pro camera | Editing flexibility | Sudah di Open Camera upstream |
| Focus Peaking + Histogram | LMC / Pro apps | Manual shooting lebih akurat | **Sudah (Phase 5 — FocusPeaking + LiveMeter)** |
| On-device scene intelligence | Modern camera apps | Advisor & scene insight real-time | **Sudah (Phase 5 — LiteRT 2.5.0)** |

### Prioritas Sedang

| Fitur / Teknologi | Sumber | Catatan |
|-------------------|--------|---------|
| Real-time LUT (.cube / .xmp) | Photon Camera / LMC | WYSIWYG color grading di viewfinder |
| Vendor Camera Extensions | CameraX | Night, Bokeh, Beauty dari OEM |
| Ultra HDR / 10-bit | CameraX 1.5+ | Better dynamic range di JPEG |
| Auxiliary lens switching | LMC / AGC | Ultrawide, tele, macro |
| ZSL (Zero Shutter Lag) | GCam | Capture lebih responsif |

### Prioritas Rendah / Future

- Astrophotography mode
- Motion Photos
- Advanced video (EIS, high bitrate, log profiles)
- Full Jetpack Compose UI rewrite
- RenderScript → OpenGL/Vulkan migration (sudah di roadmap)

---

## 4. Stack Teknologi Modern yang Cocok

### Camera Stack
- **Camera2 API** (sudah dipakai) — tetap dipertahankan untuk kontrol rendah
- **CameraX 1.7+** — direkomendasikan untuk fitur baru (Extensions, Ultra HDR, RAW, concurrent cameras)
- **Feature Group API** (CameraX 1.5+) — kombinasi fitur yang aman (HDR + 60fps + stabilization)

### Processing
- **ONNX Runtime 1.32.0** — sudah dipakai untuk HG-ESR-NET (rekonstruksi)
- **LiteRT 2.5.0** (Google AI Edge) — **sudah dipakai Phase 5** untuk scene intelligence (klasifikasi on-device); runtime ringan, model int8/float32
- **OpenCV** — opsi image alignment/stacking untuk HDR+ multi-frame (§11)
- **OpenGL ES / Vulkan** — real-time effects di preview + migrasi RenderScript

### UI & Architecture
- **Jetpack Compose** — untuk tools baru (opsional)
- **Kotlin Coroutines** — async processing (sudah dipakai)
- **Material 3** — modern design (Theme.ProjectCamera.Tools)

### Storage & Media
- **MediaStore** + Android Photo Picker (sudah dipakai di studio-studio)
- **ExifInterface** — metadata handling

---

## 5. Referensi Open Source Lain yang Bagus

| Project | Kekuatan | Link |
|---------|----------|------|
| **Photon Camera** | LUT real-time, multi-frame, modern UI | github.com/bjzhou/PhotonCamera |
| **RealCamMI** | AI scene detection, MiDaS bokeh, tonemap profiles (fork Open Camera style) | github.com/Persona78/RealCamMI |
| **Open Camera upstream** | Stable base, manual controls, panorama, HDR | sourceforge.net/p/opencamera |
| **CameraX samples** | Best practices resmi Google | github.com/android/camera-samples |

---

## 6. Rekomendasi Roadmap Lanjutan

### Short-term (bisa dikerjakan sekarang)
1. ~~**Focus Peaking + Histogram** di viewfinder~~ — **SELESAI (Phase 5)**
2. Perkuat **GCam Studio** dengan lebih banyak profile looks
3. Simple multi-frame capture (burst + basic stacking) — lihat §11
4. Improve AGC engine dengan noise model yang lebih baik

### Mid-term
1. Migrasi bertahap fitur baru ke **CameraX**
2. Real-time LUT preview
3. ~~On-device scene detection~~ — **SELESAI (Phase 5, LiteRT)**; lanjut: model reference + label Indonesia
4. Selesaikan RenderScript → GPU migration

### Long-term
1. Full Night Mode / HDR+ pipeline
2. Advanced video features
3. Optional Compose UI rewrite untuk camera screen

---

## 7. Kesimpulan (v1)

PROJECT_CAMERA sudah berada di jalur yang sangat bagus dengan Phase 4 (GCam-style config + AGC).  
Yang paling worth-it untuk ditambahkan selanjutnya berdasarkan popularitas LMC/AGC:

1. **Multi-frame processing** (HDR+ / Night)
2. **Focus Peaking + Histogram**
3. **Lebih banyak profile looks + LUT support**
4. **CameraX** untuk fitur modern

Base Open Camera + modernisasi yang sudah dilakukan + GCam reference system = fondasi yang solid untuk kamera open-source yang powerful.

---

## 8. KEPUTUSAN TEKNOLOGI DIKOMIT — Phase 5 (PILIHAN SAYA)

> Mandat: "Gunakan Teknologi baru (ini Wajib ada Pilihan Darimu)". Ini **keputusan saya**, bukan daftar opsi lagi.

### Pilihan saya: **LiteRT 2.5.0 (Google AI Edge) — API `CompiledModel`**

Koordinat: `com.google.ai.edge.litert:litert:2.5.0` (Google Maven, rilis stabil terbaru **r26a, 16 Desember 2026**; diverifikasi langsung ke `maven-metadata.xml`: versi 0.1.0 → 2.5.0).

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

---

## 11. Peta Implementasi Lanjutan (Phase 6+) — langkah konkret

| # | Item | Teknologi | Ruang lingkup | Kriteria selesai | Risiko |
|---|---|---|---|---|---|
| 1 | ~~**Aktivasi workflow**~~ — **SELESAI (26 Des)** | GitHub Actions | Ketiga workflow AKTIF (android-build + release sejak 02:46; apply-patches di-sync 04:37, run pertama 04:44 menerapkan patch 0001 otomatis sebagai `2f856b9a`) | ✅ **CI hijau** di `ff5e834b` (~05:00 UTC) | — |
| 2 | **Model scene reference** | LiteRT | Export MobileNet int8 → `pc_scene_224.tflite` + labels + `_docs/SCENE-MODEL-EXPORT.md` | Model terbuka di studio, top-3 akurat di 10 scene uji | Sedang — konversi int8 |
| 3 | **Multi-frame burst capture (HDR+ style)** | Camera2 burst + align di Kotlin | 3–7 frame exposure bracket → align (phase correlation grid) → merge weighted | Merge mengalahkan single-frame di uji highlight/shadow | Tinggi — align itu inti LMC/AGC; mulai dari grid coarse |
| 4 | **Migrasi RenderScript → GPU** | RenderEffect / OpenGL ES | Port `src/main/rs` (HDR/NR/panorama) satu script per PR | Build tanpa `renderScript true`; langkah ncurses dihapus | Tinggi — perubahan perilaku visual; uji A/B |
| 5 | **Real-time LUT (.cube)** | Parser + overlay preview | Import `.cube` 17×17×17 → terapkan di studio + simpan preset | Warna preview ≈ hasil render | Sedang |
| 6 | **CameraX Extensions** | CameraX 1.7 Extensions | Mode Night/Bokeh OEM di tools terpisah dulu | Fallback jelas di perangkat tanpa OEM ext | Rendah |
| 7 | **R8 + version catalog** | Gradle | `libs.versions.toml` + minify release + keep rules LiteRT/ONNX/ZXing | assembleRelease sukses & APK < baseline | Sedang |

**Urutan yang saya sarankan:** 2 → 5 → 3 → 4 → 6 → 7 (item 1 sudah selesai). Item 2 menuntaskan Phase 5; item 3 adalah lompatan kualitas terbesar bergaya LMC/AGC; item 4 membuka AGP 9.

---

## 12. Kesimpulan (v2.1)

Phase 5 mengeksekusi keputusan teknologi yang sebelumnya masih berupa daftar opsi: **LiteRT 2.5.0 via CompiledModel** kini dipakai nyata di sistem Live Intelligence (metering + peaking + advisor + scene classifier + studio), dengan pola model-opsional yang sama seperti Phase 3/4. Dua runtime on-device kini punya peran bersih: **ONNX Runtime** = rekonstruksi (HG-ESR-NET), **LiteRT** = inteligensi real-time. **CI kini hijau penuh dan terverifikasi** (26 Des ~05:00 UTC): patch 0001 diterapkan otomatis oleh `apply-patches.yml` (bot, `2f856b9a`), `Android build` lulus termasuk RenderScript, APK ter-upload tiap push. Blokir terbesar Phase 1–5 resmi tuntas; langkah lanjutan tercepat: model scene reference (§11 item 2).

---

*Dokumen ini dihasilkan dari analisis teknologi LMC 8.4, AGC, CameraX, Photon Camera, RealCamMI, dan best practices Android Camera (Desember 2026). v2 menambahkan keputusan teknologi dikomit + peta implementasi lanjutan; pembaruan 26 Des menambahkan verifikasi build hijau (lokal) + kanal patch-as-payload (`_docs/patches/`); v2.1 (26 Des ~05:05 UTC) mencatat CI hijau terverifikasi — ketiga workflow aktif, patch 0001 auto-applied, run Android build sukses.*
