# TECHNOLOGY ANALYSIS & RECOMMENDATIONS
# PROJECT_CAMERA (Open Camera fork)

> Analisis teknologi dan fitur yang bagus untuk pengembangan PROJECT_CAMERA.
> Referensi utama: **LMC 8.4** (Hasli), **AGC** (BigKaka), CameraX modern, Photon Camera, RealCamMI, dan best practices Android Camera.

**Tanggal:** 26 Desember 2026  
**Branch:** `dev/modernize`

---

## 1. Ringkasan Proyek Saat Ini

PROJECT_CAMERA adalah fork dari **Open Camera 1.48.3** yang sudah dimodernisasi:
- Toolchain: AGP 8.13, Gradle 8.14, JDK 17, compileSdk 36
- Sudah ada: CameraX tools (Scanner, Sensor Inspector)
- Phase 3: HG-ESR-NET reconstruction pipeline (ONNX)
- Phase 4: GCam-style config system + AGC engine + GCam Studio
- CI sudah aktif di `.github/workflows/android-build.yml`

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
| Focus Peaking + Histogram | LMC / Pro apps | Manual shooting lebih akurat | Belum |

### Prioritas Sedang

| Fitur / Teknologi | Sumber | Catatan |
|-------------------|--------|---------|
| Real-time LUT (.cube / .xmp) | Photon Camera / LMC | WYSIWYG color grading di viewfinder |
| On-device ML (ML Kit / MediaPipe) | Modern CameraX | Face detection, object tracking, depth |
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
- **OpenCV** — image alignment, stacking, denoising
- **ONNX Runtime** — sudah dipakai untuk HG-ESR-NET (bagus)
- **OpenGL ES / Vulkan** — real-time effects di preview
- **LiteRT / TFLite** — on-device AI models (depth, super-res, scene classification)

### UI & Architecture
- **Jetpack Compose** — untuk tools baru (sudah mulai dipakai)
- **Kotlin Coroutines + Flow** — async processing
- **Material 3** — modern design

### Storage & Media
- **MediaStore** + Android Photo Picker (sudah di roadmap)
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
1. **Focus Peaking + Histogram** di viewfinder
2. Perkuat **GCam Studio** dengan lebih banyak profile looks
3. Simple multi-frame capture (burst + basic stacking)
4. Improve AGC engine dengan noise model yang lebih baik

### Mid-term
1. Migrasi bertahap fitur baru ke **CameraX**
2. Real-time LUT preview
3. On-device scene detection (ML Kit)
4. Selesaikan RenderScript → GPU migration

### Long-term
1. Full Night Mode / HDR+ pipeline
2. Advanced video features
3. Optional Compose UI rewrite untuk camera screen

---

## 7. Kesimpulan

PROJECT_CAMERA sudah berada di jalur yang sangat bagus dengan Phase 4 (GCam-style config + AGC).  
Yang paling worth-it untuk ditambahkan selanjutnya berdasarkan popularitas LMC/AGC:

1. **Multi-frame processing** (HDR+ / Night)
2. **Focus Peaking + Histogram**
3. **Lebih banyak profile looks + LUT support**
4. **CameraX** untuk fitur modern

Base Open Camera + modernisasi yang sudah dilakukan + GCam reference system = fondasi yang solid untuk kamera open-source yang powerful.

---

*Dokumen ini dihasilkan dari analisis teknologi LMC 8.4, AGC, CameraX, Photon Camera, RealCamMI, dan best practices Android Camera (Desember 2026).*
