# Camera Technology Master Analysis

## Master List Teknologi Kamera, Analisis GCam AGC & LMC, dan Integrasi PROJECT_CAMERA + HG-ESR-NET

**Tanggal kompilasi:** 26 Desember 2026\
**Cakupan:** teknologi kamera dari hardware sampai computational
photography, analisis fitur Google Camera mod AGC (BigKaka) dan LMC
(Hasli), serta rancangan integrasi pasca-capture dengan HG-ESR-NET.

> **Catatan penting tentang istilah:**\
> - **AGC** dalam konteks teknologi kamera umum berarti *Automatic Gain
> Control*. Namun **AGC** yang dibahas sebagai aplikasi di dokumen ini
> adalah nama mod Google Camera buatan **BigKaka**. Keduanya bukan
> istilah yang sama.\
> - **LMC** dalam dokumen ini berarti mod Google Camera buatan
> **Hasli**. Jangan menganggap LMC sebagai singkatan universal dari
> "Lens Module Correction/Calibration"; tidak ada ekspansi akronim
> universal yang terverifikasi untuk nama mod tersebut.\
> - Kemampuan aplikasi kamera sangat bergantung pada perangkat, sensor,
> Camera HAL, ISP, versi Android, konfigurasi, dan versi mod. Daftar
> fitur bukan jaminan semua fitur tersedia di setiap ponsel.

------------------------------------------------------------------------

# Bagian I --- Camera Technology Master List

## 1. Hardware kamera dan sistem optik

### 1.1 Komponen utama

-   Camera module
-   Image sensor
-   Lens assembly
-   Lens barrel
-   Lens mount dan mechanical alignment
-   Aperture / iris
-   Autofocus actuator
-   Optical Image Stabilization (OIS) actuator
-   Voice Coil Motor (VCM)
-   Infrared-cut filter (IR-cut filter)
-   Optical low-pass filter (OLPF), jika digunakan
-   Cover glass
-   Sensor package
-   Flex cable / FPC
-   Camera module housing
-   Thermal path dan heat dissipation

### 1.2 Karakteristik lensa

-   Focal length
-   Equivalent focal length
-   Field of View (FoV)
-   Angle of View (AoV)
-   Aperture / f-number
-   Entrance pupil
-   Depth of Field (DoF)
-   Hyperfocal distance
-   Minimum focus distance
-   Focus breathing
-   Vignetting
-   Distortion
-   Chromatic aberration
-   Flare dan ghosting
-   Lens sharpness / MTF
-   Edge-to-edge resolution
-   Bokeh characteristics

### 1.3 Jenis kamera pada perangkat mobile

-   Main / wide camera
-   Ultra-wide camera
-   Telephoto camera
-   Periscope telephoto
-   Macro camera
-   Monochrome camera
-   Depth sensor
-   ToF sensor
-   Front-facing camera
-   Multi-camera array

## 2. Image sensor

### 2.1 Sensor architecture

-   CMOS image sensor
-   BSI (Back-Side Illuminated)
-   Stacked CMOS
-   Global shutter
-   Rolling shutter
-   Dual conversion gain
-   Dual-pixel sensor
-   Quad Bayer
-   Tetra Bayer
-   Nona Bayer
-   RGB Bayer CFA
-   RGBW CFA
-   Monochrome sensor

### 2.2 Sensor parameters

-   Sensor size / optical format
-   Pixel pitch
-   Pixel count / resolution
-   Full-well capacity
-   Read noise
-   Dark current
-   Dynamic range
-   Quantum efficiency
-   Signal-to-noise ratio (SNR)
-   ADC bit depth
-   Conversion gain
-   Readout speed
-   Rolling-shutter readout time
-   Native sensitivity characteristics

### 2.3 Pixel and sensor operations

-   Pixel binning
-   Remosaicing
-   Demosaicing
-   Dual-gain readout
-   Multi-frame sensor readout
-   Black-level correction
-   Defect pixel correction
-   Hot-pixel correction
-   Dark-frame subtraction

**Penting:** jumlah megapiksel tidak otomatis menunjukkan kualitas foto.
Sensor, lensa, read noise, dynamic range, pemrosesan, dan kondisi cahaya
sama-sama berpengaruh.

## 3. Exposure, gain, dan metering

### 3.1 Exposure triangle

-   Shutter speed / exposure time
-   Aperture
-   ISO sensitivity
-   Exposure Value (EV)
-   Exposure compensation
-   Exposure bracketing
-   Long exposure
-   Short exposure
-   Bulb exposure, jika didukung

### 3.2 Metering

-   Matrix / evaluative metering
-   Center-weighted metering
-   Spot metering
-   Highlight-weighted metering
-   Face-priority metering
-   Multi-zone metering

### 3.3 Gain and sensitivity

-   Analog gain
-   Digital gain
-   Conversion gain
-   Automatic Gain Control (AGC)
-   ISO reporting
-   Sensor sensitivity calibration
-   Gain mapping

**AGC bukan sinonim ISO.** AGC adalah mekanisme pengendalian penguatan
sinyal. ISO pada kamera digital berkaitan dengan sensitivitas/output
exposure yang dilaporkan atau dipetakan oleh sistem kamera. Implementasi
dan hubungan keduanya dapat berbeda menurut sensor dan pipeline.

## 4. Autofocus (AF)

-   Contrast Detection AF (CDAF)
-   Phase Detection AF (PDAF)
-   Dual Pixel AF (DPAF)
-   Laser AF
-   ToF-assisted AF
-   Hybrid AF
-   Continuous AF
-   Single AF
-   Tracking AF
-   Face detection
-   Eye detection
-   Subject detection
-   Focus peaking
-   Manual focus
-   Focus distance reporting
-   Focus stacking
-   Focus bracketing
-   AF region / metering region
-   AF trigger and lock

## 5. Stabilization

### 5.1 Optical dan sensor-based

-   Optical Image Stabilization (OIS)
-   Sensor-shift stabilization
-   Lens-shift stabilization
-   Electronic Image Stabilization (EIS)
-   Gyro-assisted stabilization
-   Hybrid OIS + EIS
-   Horizon leveling

### 5.2 Video stabilization

-   Electronic video stabilization
-   Rolling-shutter correction
-   Motion-vector stabilization
-   Gyroscope-based motion estimation
-   Crop-based stabilization
-   Multi-camera stabilization

OIS bekerja secara optik/mekanis, sedangkan EIS umumnya mengoreksi
gerakan melalui pemrosesan dan crop. Keduanya dapat digabungkan.

## 6. Lens and module correction

-   Lens Shading Correction (LSC)
-   Lens Distortion Correction (LDC)
-   Chromatic Aberration Correction (CAC)
-   Vignetting correction
-   Geometric correction
-   Perspective correction
-   Sensor alignment correction
-   Lens calibration
-   Intrinsic camera calibration
-   Extrinsic camera calibration
-   Camera matrix
-   Distortion coefficients
-   Shading map
-   Lens correction profile

**Catatan LMC:** istilah LMC tidak boleh diperlakukan sebagai nama
teknologi standar universal. Dalam konteks dokumen ini, LMC adalah nama
mod GCam Hasli. Jika suatu vendor memakai istilah LMC untuk proses
kalibrasi modul lensa, maknanya harus diverifikasi dari dokumentasi
vendor tersebut.

## 7. Image Signal Processor (ISP)

### 7.1 ISP pipeline umum

1.  Sensor readout
2.  Black-level correction
3.  Defect pixel correction
4.  Lens shading correction
5.  Demosaicing
6.  Noise reduction
7.  White balance
8.  Color correction
9.  Gamma / tone mapping
10. Sharpening
11. Local contrast enhancement
12. Output conversion and encoding

Urutan dan penggabungan tahap bisa berbeda pada ISP modern. Beberapa
proses berjalan paralel, berulang, atau dilakukan pada domain
RAW/YUV/RGB yang berbeda.

### 7.2 ISP modules

-   Black Level Correction (BLC)
-   Defective Pixel Correction (DPC)
-   Lens Shading Correction (LSC)
-   Demosaic
-   Bayer Noise Reduction (BNR)
-   Chroma Noise Reduction (CNR)
-   Luma Noise Reduction (LNR)
-   Temporal Noise Reduction (TNR)
-   Spatial Noise Reduction (SNR)
-   White Balance (AWB)
-   Auto Exposure (AE)
-   Auto Focus (AF)
-   Color Correction Matrix (CCM)
-   Color Space Conversion
-   Gamma correction
-   Tone mapping
-   Local Tone Mapping (LTM)
-   Global Tone Mapping (GTM)
-   Sharpening
-   Edge enhancement
-   Dehazing
-   Highlight recovery
-   Shadow enhancement
-   HDR merge
-   Scaling and resizing
-   YUV/RGB conversion

### 7.3 RAW, YUV, RGB

-   RAW / Bayer data: data sensor sebelum seluruh pemrosesan gambar
    akhir.
-   DNG: format container RAW yang dapat menyimpan metadata dan data
    sensor.
-   YUV: keluarga representasi luminance/chrominance yang sering
    digunakan dalam pipeline video/kamera.
-   RGB: representasi kanal merah, hijau, biru.
-   JPEG/HEIF: format hasil encoding yang biasanya sudah melalui
    pemrosesan.

RAW bukan berarti "tanpa proses sama sekali"; sensor correction dan
metadata tertentu tetap dapat diterapkan.

## 8. White balance and color science

-   Auto White Balance (AWB)
-   Manual white balance
-   Color temperature
-   Tint
-   Gray-world estimation
-   White-patch estimation
-   Illuminant estimation
-   Color Correction Matrix (CCM)
-   3D LUT
-   1D LUT
-   Color profile
-   ICC profile
-   DCP profile
-   Look profile
-   Color grading
-   Hue/Saturation adjustment
-   Selective color
-   Skin-tone protection
-   Color space: sRGB, Display P3, Adobe RGB, Rec.709, Rec.2020
-   Transfer functions: sRGB, gamma, PQ, HLG

## 9. Tone, contrast, and image rendering

-   Gamma curve
-   Tone curve
-   Contrast curve
-   Highlight roll-off
-   Shadow lift
-   Black point
-   White point
-   Midtone adjustment
-   Local contrast
-   Global contrast
-   Microcontrast
-   Clarity
-   Dehaze
-   Texture
-   Exposure mapping
-   HDR-to-SDR tone mapping
-   SDR-to-HDR conversion (where supported)

Tone mapping mengatur bagaimana rentang luminance dipetakan ke rentang
output. Hasil yang tampak "lebih terang" atau "lebih kontras" belum
tentu mempertahankan detail lebih baik.

## 10. Noise reduction and sharpening

### 10.1 Noise reduction

-   Spatial denoise
-   Temporal denoise
-   Multi-frame denoise
-   Luma denoise
-   Chroma denoise
-   Bayer-domain denoise
-   RAW denoise
-   AI denoise
-   Hot-pixel suppression
-   Texture-preserving denoise

### 10.2 Sharpening

-   Unsharp mask
-   Edge sharpening
-   Deconvolution sharpening
-   Frequency-domain sharpening
-   Detail enhancement
-   Halo suppression
-   Ringing control
-   Texture-aware sharpening

**Trade-off:** denoise berlebihan dapat menghapus tekstur; sharpening
berlebihan dapat menciptakan halo, ringing, dan detail palsu.

## 11. Computational photography

-   HDR multi-frame
-   Exposure bracketing
-   Burst photography
-   Zero Shutter Lag (ZSL)
-   Multi-frame noise reduction
-   Super-resolution
-   Pixel-shift imaging
-   Image stacking
-   Panorama stitching
-   Night mode
-   Astrophotography mode
-   Portrait mode
-   Depth estimation
-   Bokeh simulation
-   Semantic segmentation
-   Face-aware processing
-   Scene recognition
-   Motion detection
-   Document scanning
-   Reflection removal
-   Glare reduction
-   Deblurring
-   Deghosting
-   Computational zoom
-   Multi-camera fusion
-   AI scene enhancement

Computational photography menggabungkan data sensor, beberapa frame,
metadata, dan algoritma untuk menghasilkan gambar akhir. Hasilnya tidak
identik dengan satu frame sensor mentah.

## 12. HDR technologies

-   HDR capture
-   HDR+
-   HDR+ Enhanced
-   HDRnet
-   Multi-frame HDR
-   Exposure fusion
-   Local HDR
-   Global HDR
-   HDR video
-   HDR10
-   HDR10+
-   HLG
-   Dolby Vision (format/implementation-specific)
-   Highlight reconstruction
-   Shadow recovery
-   Deghosting
-   Motion alignment
-   Tone mapping

Nama mode seperti HDR+, HDR+ Enhanced, atau HDRnet merupakan nama
pipeline/implementasi tertentu, bukan jaminan kualitas yang sama di
semua perangkat.

## 13. Super-resolution and image reconstruction

-   Single-image super-resolution (SISR)
-   Multi-image super-resolution (MISR)
-   Multi-frame super-resolution
-   Deep learning super-resolution
-   GAN-based SR
-   Transformer-based SR
-   CNN-based SR
-   Diffusion-based restoration
-   Deconvolution
-   Deblurring
-   Denoising
-   Face restoration
-   Texture reconstruction
-   Detail synthesis
-   Scale factor
-   Tiling
-   Overlap blending
-   Tile padding
-   Edge handling
-   Model quantization
-   FP16 / FP32 / INT8 inference

### Catatan kualitas

Super-resolution dapat merekonstruksi atau mensintesis detail yang masuk
akal, tetapi detail hasil rekonstruksi tidak selalu merupakan detail
asli yang benar-benar tertangkap sensor. Untuk penggunaan
dokumenter/forensik, simpan file asli dan tandai output hasil
enhancement.

## 14. Camera APIs and SDKs

### Android

-   Camera2 API
-   CameraX
-   CameraCharacteristics
-   CameraDevice
-   CameraCaptureSession
-   CaptureRequest
-   CaptureResult
-   CameraMetadata
-   CameraManager
-   ImageReader
-   SurfaceTexture
-   YUV_420_888
-   RAW_SENSOR
-   JPEG
-   HEIC / HEIF (device/API dependent)
-   Camera extensions
-   Vendor tags
-   Camera HAL
-   Camera provider

### Apple

-   AVFoundation
-   AVCaptureSession
-   AVCaptureDevice
-   AVCapturePhotoOutput
-   AVCaptureVideoDataOutput
-   RAW capture support (device dependent)
-   ProRAW (supported devices/workflows)

### Other ecosystems

-   OpenCV
-   libcamera
-   GStreamer
-   FFmpeg
-   V4L2
-   Media Foundation
-   DirectShow
-   vendor camera SDKs

## 15. Image and video formats

### Still image

-   JPEG
-   JPEG XL
-   HEIF / HEIC
-   AVIF
-   PNG
-   TIFF
-   WebP
-   DNG
-   vendor RAW formats

### Video

-   MP4
-   MOV
-   MKV
-   WebM
-   H.264 / AVC
-   H.265 / HEVC
-   AV1
-   VP9
-   ProRes
-   RAW video formats (workflow-specific)

### Image data concepts

-   Bit depth
-   Chroma subsampling: 4:4:4, 4:2:2, 4:2:0
-   Color primaries
-   Transfer characteristics
-   Matrix coefficients
-   Compression
-   Lossless vs lossy
-   Metadata
-   Orientation
-   EXIF
-   XMP
-   IPTC

## 16. Video capture and processing

-   Frame rate
-   Frame duration
-   Shutter angle
-   Exposure time
-   Auto exposure
-   Auto white balance
-   Autofocus tracking
-   Video bitrate
-   Constant bitrate (CBR)
-   Variable bitrate (VBR)
-   Codec profile and level
-   Video stabilization
-   Rolling-shutter correction
-   HDR video
-   Slow motion
-   High frame rate (HFR)
-   Time-lapse
-   Frame interpolation
-   Optical flow
-   Motion estimation
-   RIFE-style frame interpolation
-   Audio/video synchronization
-   Color grading
-   Video denoise
-   Video super-resolution

## 17. AI inference and acceleration

-   CPU inference
-   GPU inference
-   DSP inference
-   NPU inference
-   Neural Processing Unit (NPU)
-   Android NNAPI (legacy/availability dependent)
-   Qualcomm SNPE / QNN
-   MediaTek NeuroPilot
-   TensorFlow Lite
-   LiteRT
-   ONNX Runtime
-   Core ML
-   OpenVINO
-   Vulkan compute
-   OpenCL
-   CUDA
-   TensorRT
-   WebGPU
-   XNNPACK
-   ARM NEON
-   FP32
-   FP16
-   BF16
-   INT8
-   INT4
-   Quantization
-   Pruning
-   Knowledge distillation
-   Static graph / AOT compilation
-   JIT compilation
-   Memory planning
-   Model caching
-   Asynchronous inference

Backend availability depends on the device, Android build, driver,
runtime, model operators, and packaging. A model file existing does not
prove that a specific runtime can execute it.

## 18. Metadata and image provenance

-   EXIF
-   XMP
-   IPTC
-   Capture timestamp
-   Camera make/model
-   Lens identifier
-   Focal length
-   Exposure time
-   Aperture
-   ISO
-   GPS metadata (if enabled)
-   Orientation
-   White balance
-   Software tag
-   Processing history
-   Color profile
-   RAW metadata
-   Model name/version
-   Enhancement parameters
-   Original-to-output relationship
-   Hash/checksum
-   Provenance record

For an enhancement workflow, preserve original metadata separately when
output encoding cannot safely retain it. Record the model, version,
scale, settings, and processing date where practical.

## 19. Machine vision and industrial imaging

-   Machine vision camera
-   Area scan camera
-   Line scan camera
-   Global shutter sensor
-   Trigger input/output
-   Strobe synchronization
-   Calibration target
-   Intrinsic calibration
-   Extrinsic calibration
-   Stereo vision
-   Structured light
-   Time-of-Flight
-   Depth camera
-   Photogrammetry
-   3D reconstruction
-   Optical inspection
-   Defect detection
-   Barcode/QR capture
-   OCR
-   Edge detection
-   Measurement calibration

## 20. Camera testing and evaluation

-   Resolution chart
-   MTF chart
-   Slanted-edge test
-   Color checker
-   Gray card
-   Dynamic range chart
-   SNR measurement
-   ISO 12233-style resolution evaluation
-   Color accuracy / Delta E
-   White balance consistency
-   Lens distortion measurement
-   Vignetting measurement
-   Chromatic aberration test
-   Flare test
-   Rolling-shutter test
-   AF speed and accuracy
-   OIS/EIS evaluation
-   Low-light test
-   Motion/deghosting test
-   RAW vs JPEG comparison
-   Repeatability test

### Fair comparison protocol

1.  Use the same device and camera module.
2.  Match framing and approximate field of view.
3.  Keep lighting and subject motion consistent.
4.  Record app version, config, resolution, and capture mode.
5.  Preserve original files.
6.  Compare at native resolution and normalized output size.
7.  Inspect crops as well as the full image.
8.  Evaluate noise, texture, color, highlights, shadows, motion
    artifacts, and consistency---not sharpness alone.

## 21. Common terminology and acronym guide

  -----------------------------------------------------------------------
  Term                    Meaning                 Notes
  ----------------------- ----------------------- -----------------------
  AF                      Autofocus               Focus control system

  AE                      Auto Exposure           Exposure automation

  AWB                     Auto White Balance      White balance
                                                  automation

  AGC                     Automatic Gain Control  Generic camera/signal
                                                  term; separate from
                                                  BigKaka AGC mod name

  ISP                     Image Signal Processor  Image processing
                                                  hardware/software
                                                  pipeline

  OIS                     Optical Image           Optical/mechanical
                          Stabilization           stabilization

  EIS                     Electronic Image        Computational
                          Stabilization           stabilization

  PDAF                    Phase Detection         Phase-based focus
                          Autofocus               measurement

  CDAF                    Contrast Detection      Contrast-based focus
                                                  measurement

  LSC                     Lens Shading Correction Corrects illumination
                                                  falloff

  LDC                     Lens Distortion         Corrects geometric lens
                          Correction              distortion

  CAC                     Chromatic Aberration    Reduces color fringing
                          Correction              

  HDR                     High Dynamic Range      Capture/rendering
                                                  family

  ZSL                     Zero Shutter Lag        Uses buffered frames to
                                                  reduce capture delay

  RAW                     Raw sensor data         Not an acronym

  DNG                     Digital Negative        RAW container format

  SNR                     Signal-to-Noise Ratio   Signal relative to
                                                  noise

  MTF                     Modulation Transfer     Contrast transfer vs
                                                  spatial frequency

  FoV                     Field of View           Captured scene angle

  DoF                     Depth of Field          Range perceived as
                                                  acceptably focused

  LUT                     Look-Up Table           Mapping used for
                                                  color/tone transforms

  CCM                     Color Correction Matrix Color transform matrix

  LMC                     Not a universal         In this document, Hasli
                          standard acronym        GCam mod name
  -----------------------------------------------------------------------

## 22. References and technical documentation

These references are starting points for architecture and
implementation. Always check the current version and device/API
compatibility.

### Android camera

-   Android Camera2 overview:
    https://developer.android.com/media/camera/camera2
-   Android CameraX: https://developer.android.com/media/camera/camerax
-   Camera characteristics:
    https://developer.android.com/reference/android/hardware/camera2/CameraCharacteristics
-   CaptureRequest:
    https://developer.android.com/reference/android/hardware/camera2/CaptureRequest
-   Camera metadata:
    https://developer.android.com/reference/android/hardware/camera2/CameraMetadata

### Apple camera

-   AVFoundation: https://developer.apple.com/av-foundation/

### Image processing and computer vision

-   OpenCV documentation: https://docs.opencv.org/
-   libcamera documentation: https://libcamera.org/
-   FFmpeg documentation: https://ffmpeg.org/documentation.html

### Camera mod releases and configuration indexes

-   BigKaka AGC developer page:
    https://www.celsoazevedo.com/files/android/google-camera/dev-BigKaka/
-   AGC 11.1.19 V0 release page:
    https://www.celsoazevedo.com/files/android/google-camera/dev-BigKaka/f/dl99/
-   Hasli LMC developer page:
    https://www.celsoazevedo.com/files/android/google-camera/dev-hasli/
-   LMC 9.6 Release 1 Fix2:
    https://www.celsoazevedo.com/files/android/google-camera/dev-hasli/f/dl22/
-   LMC 9.6 configurations:
    https://www.celsoazevedo.com/files/android/google-camera/configs/c/hasli-96/
-   LMC 8.8 configurations:
    https://www.celsoazevedo.com/files/android/google-camera/configs/c/hasli-88/

------------------------------------------------------------------------

# Bagian II --- Analisis Google Camera Mod AGC dan LMC

## 23. Ruang lingkup dan cara membaca analisis

Dokumen ini membahas dua mod Google Camera: - **AGC --- BigKaka** -
**LMC --- Hasli**

Keduanya merupakan aplikasi kamera berbasis Google Camera yang
dimodifikasi. Fitur yang terlihat di menu belum tentu didukung penuh
oleh semua perangkat. Sebagian opsi dapat disembunyikan, tidak
berfungsi, atau menghasilkan efek berbeda karena perbedaan Camera HAL,
sensor, vendor library, Android, dan konfigurasi.

Analisis membedakan: 1. Fitur yang tercantum pada halaman/rilis
tertentu. 2. Fitur umum yang sering ditemukan pada keluarga mod
tersebut. 3. Fitur yang bergantung pada perangkat atau konfigurasi. 4.
Ide desain yang dapat dijadikan referensi untuk PROJECT_CAMERA.

## 24. AGC by BigKaka

<https://www.celsoazevedo.com/files/android/google-camera/dev-BigKaka/>

### 24.1 Identitas dan arah pengembangan

AGC adalah mod Google Camera dari BigKaka. Mod ini dikenal dengan
kontrol lanjutan, pengaturan konfigurasi yang luas, pengaturan
per-lensa, dan penyesuaian rendering. Nama AGC di sini adalah nama mod,
bukan kependekan dari Automatic Gain Control.

### 24.2 Fitur kamera dan capture

Fitur yang dapat ditemukan pada versi/port tertentu meliputi: -
Pemilihan lensa dan perpindahan antar kamera. - Pengaturan zoom dan
integrasi pemilihan lensa dengan antarmuka zoom pada versi baru
tertentu. - Pilihan mode pemrosesan foto yang berasal dari keluarga
Google Camera. - Kontrol exposure dan parameter capture tertentu. -
Pengaturan fokus dan white balance tertentu. - Pengaturan watermark. -
Informasi/debug kamera pada menu pengembang. - Pengaturan yang dapat
berbeda menurut kamera depan/belakang atau modul tertentu.

Ketersediaan HDR+, HDR+ Enhanced, ZSL, HDRnet, RAW, dan mode khusus lain
harus diverifikasi pada versi aplikasi dan perangkat yang benar-benar
digunakan. Jangan menganggap semua mode selalu tersedia.

### 24.3 Lib Patcher dan parameter rendering

Pada generasi AGC tertentu, bagian Lib Patcher/RAM Patcher menyediakan
kontrol pemrosesan lanjutan. Kelompok parameter yang pernah tersedia
pada berbagai versi/config meliputi:

**Detail dan sharpening** - Sharpness - Edge/detail enhancement -
Pengaturan karakter ketajaman

**Noise reduction** - Luma denoise - Chroma denoise - Global denoise -
Advanced noise reduction - Pengaturan denoise yang berbeda untuk
profil/kondisi tertentu

**Rendering dan tonal** - Highlight recovery - Shadow boost - Gamma -
Contrast - Black point - White point - Brightness

**Parameter pemrosesan lain** - Sabre atau opsi pemrosesan detail
tertentu, jika didukung - Noise model - Black-level-related tuning -
Color correction atau parameter warna - Pengaturan yang berhubungan
dengan multi-frame processing

Nama, letak, dan dampak parameter dapat berubah antar versi. Parameter
yang tampil tidak berarti semua perubahan diterapkan langsung ke sensor;
sebagian besar pengaturan rendering memengaruhi pemrosesan gambar hasil
capture.

### 24.4 Config dan profile system

Ekosistem AGC menggunakan file konfigurasi yang dapat berbeda menurut
generasi aplikasi, termasuk format `.agc` dan XML pada beberapa
generasi/workflow. Konfigurasi dapat mengatur: - Global settings -
Per-lens settings - Per-profile settings - Parameter rendering -
Pengaturan kamera tertentu - Pengaturan yang dapat diekspor dan diimpor

Konfigurasi dari perangkat lain tidak otomatis cocok. Sensor, Camera ID,
HAL, vendor library, dan versi aplikasi dapat berbeda. Selalu mulai dari
config yang sesuai perangkat dan simpan konfigurasi asli sebelum
mengubahnya.

### 24.5 AGC 11.1.19 V0 --- catatan rilis

Halaman rilis yang dianalisis menampilkan **AGC 11.1.19 V0**, bertanggal
**25 Desember 2026**, dengan status early test. Ringkasan fitur yang
dicantumkan: - Real-time image tuning untuk parameter seperti sharpness,
denoise, brightness, black point, dan white point. - Lens switching yang
terintegrasi dengan native zoom UI. - Real-time profile switching. -
Advanced noise reduction. - Material 3 settings interface. - Sistem
konfigurasi yang diperbarui, dengan pengaturan
global/per-lens/per-profile dan inheritance. - Backward compatibility
untuk konfigurasi `.agc` lama. - Optimisasi startup dan memory. -
Optimisasi multi-frame processing. - Optimisasi watermark. - Perbaikan
pada multi-camera dan RAW. - Peningkatan kompatibilitas Android.

**Status early test penting:** jangan memperlakukan seluruh fitur rilis
awal sebagai stabil. Uji pada perangkat target dan bandingkan hasil
dengan versi sebelumnya. Changelog adalah pernyataan fitur rilis, bukan
bukti bahwa semua fungsi berjalan pada setiap model ponsel.

Rilis:
https://www.celsoazevedo.com/files/android/google-camera/dev-BigKaka/f/dl99/

### 24.6 Kelebihan dan keterbatasan AGC

**Kekuatan** - Kontrol rendering dan tuning yang luas. - Pendekatan
konfigurasi global, per-lensa, dan per-profil. - Cocok untuk eksperimen
parameter gambar. - Rilis baru menekankan perpindahan profil/lensa dan
tuning yang lebih langsung. - Menawarkan banyak ruang untuk pengujian
karakter hasil foto.

**Keterbatasan** - Banyaknya opsi membuat tuning mudah tidak
konsisten. - Config lintas perangkat berisiko menghasilkan
warna/noise/detail yang buruk. - Nama parameter tidak selalu menjelaskan
efek secara intuitif. - Fitur tertentu bergantung pada implementasi HAL
dan versi mod. - Rilis V0/early test perlu dianggap eksperimental.

## 25. LMC by Hasli

<https://www.celsoazevedo.com/files/android/google-camera/dev-hasli/>

### 25.1 Identitas dan arah pengembangan

LMC adalah mod Google Camera dari Hasli. Dalam analisis ini, kekhasan
LMC 9.6 yang menonjol adalah LUT, tone/gamma curve, profile/config
access, patcher, serta informasi diagnostik Camera2.

### 25.2 LMC 9.6 Release 1 Fix2

Rilis yang dianalisis adalah **LMC 9.6 Release 1 Fix2**, dengan tanggal
rilis yang tercantum pada halaman sekitar Juni 2026. Halaman menyatakan
Android 12 atau lebih baru sebagai persyaratan.

Rilis:
https://www.celsoazevedo.com/files/android/google-camera/dev-hasli/f/dl22/

### 25.3 Navigasi antarmuka dan quick access

Catatan rilis menjelaskan beberapa gestur antarmuka: - Swipe dari bagian
atas untuk membuka quick settings. - Swipe dari bagian bawah untuk
mengakses mode, profile, atau konfigurasi. - Akses cepat terhadap
profile/config membantu pengguna berpindah setup tanpa menelusuri
seluruh menu.

Detail antarmuka dapat berubah menurut build dan layout.

### 25.4 LUT Creation dan color rendering

LMC 9.6 menyediakan workflow pembuatan LUT melalui LMC Tweaks. Fungsi
yang dibahas meliputi: - Pembuatan atau penyesuaian LUT. - Preview hasil
transformasi warna. - Kontrol rendering warna. - Penggunaan LUT untuk
membentuk karakter output. - Penyimpanan dan pemanggilan kembali preset
sesuai workflow aplikasi.

LUT adalah transformasi pemetaan nilai warna/tonal. LUT bukan filter
ajaib yang memulihkan informasi sensor yang hilang. LUT dapat mengubah
tampilan, tetapi tidak menggantikan white balance, color calibration,
atau exposure yang tepat.

### 25.5 Tone Curve dan Gamma Curve

LMC menyediakan kontrol kurva untuk membentuk tonal: - Tone curve -
Gamma curve - Pengaturan titik kurva - Penyimpanan preset -
Import/pemanggilan preset - Penyesuaian tonal untuk highlight, midtone,
dan shadow

Kurva dapat digunakan untuk mengubah contrast dan distribusi tonal.
Perubahan yang terlalu agresif dapat menghilangkan detail
highlight/shadow atau membuat warna tidak natural.

### 25.6 Profile dan konfigurasi

Fitur yang dicatat untuk versi tersebut: - Enam profile yang dapat
diakses cepat. - Tiga custom configuration pada quick access. -
Pengaturan profil untuk mengubah karakter hasil. - Pemanggilan config
sesuai kebutuhan capture.

Jumlah slot dan perilaku dapat berbeda pada build lain. Jangan
menyamakan jumlah profile yang tersedia di semua versi LMC.

### 25.7 Global PRO Patcher

Global PRO Patcher digunakan untuk pengaturan patcher yang lebih luas: -
Pengaturan global untuk profile. - Mempertahankan parameter standar
per-lensa. - Fine-tuning multiplier. - Penyesuaian karakter rendering
melalui parameter yang disediakan.

Seperti patcher lain, efek aktual bergantung pada versi dan device.
Jangan menyalin nilai config secara membabi buta dari perangkat lain.

### 25.8 Camera2 diagnostics dan Sensor Mode

Rilis LMC 9.6 mencatat fitur diagnostik untuk: - Sensor Mode. -
Pemeriksaan/debug `CaptureRequestKeys` pada Camera2. - Pemeriksaan
dukungan parameter kamera yang diekspos perangkat. - Penyimpanan file
debug.

Path log yang tercantum pada rilis:
`LMC/9.6/logcat/LMC9.6_CAMERA2_KEYS.txt`

Informasi ini berguna untuk mengetahui key yang diekspos oleh
Camera2/HAL. Namun keberadaan sebuah key tidak selalu berarti vendor
mengimplementasikannya dengan benar atau mengizinkan perubahan yang
diharapkan.

### 25.9 LDR mode

LMC 9.6 mencantumkan LDR mode dengan preset bawaan. LDR adalah
pendekatan rendering dengan rentang tonal yang berbeda dari mode HDR
multi-frame tertentu. Hasilnya tetap bergantung pada pemrosesan dan
kondisi capture.

### 25.10 Package variants

Halaman LMC menyediakan beberapa varian package, misalnya varian yang
ditujukan untuk ekosistem/perangkat atau integrasi tertentu seperti: -
Snapcam - Samsung - Xiaomi - Aweme - GLens - Meitu - Fintech

Package variants terutama berkaitan dengan identitas package dan
kompatibilitas/integrasi tertentu. Nama package yang berbeda tidak
berarti seluruh engine atau fitur inti otomatis berbeda. Pilih varian
hanya berdasarkan kompatibilitas perangkat dan instruksi rilis.

### 25.11 Kelebihan dan keterbatasan LMC

**Kekuatan** - Workflow LUT dan tone/gamma curve yang menonjol. - Akses
profile/config yang praktis. - Global PRO Patcher untuk tuning. -
Camera2 key diagnostics membantu investigasi kemampuan perangkat. - LDR
mode dan kontrol rendering menambah opsi karakter output.

**Keterbatasan** - LUT dan kurva dapat membuat output terlalu jauh dari
warna asli. - Camera2 key yang terlihat tidak menjamin dukungan penuh
dari HAL. - Package variant dapat membingungkan pengguna. - Config tetap
device-specific. - Persyaratan Android 12+ berlaku untuk rilis LMC 9.6
yang dibahas, bukan otomatis semua generasi LMC.

### 25.12 LMC configuration indexes

-   LMC 9.6 configs:
    https://www.celsoazevedo.com/files/android/google-camera/configs/c/hasli-96/
-   LMC 8.8 configs:
    https://www.celsoazevedo.com/files/android/google-camera/configs/c/hasli-88/

## 26. Perbandingan AGC vs LMC

  -----------------------------------------------------------------------------
  Area                    AGC by BigKaka                LMC by Hasli
  ----------------------- ----------------------------- -----------------------
  Fokus yang menonjol     Tuning lanjutan,              LUT, tone/gamma curve,
                          profile/lens, config          profile, patcher,
                          inheritance                   Camera2 diagnostics

  Rilis yang dianalisis   AGC 11.1.19 V0                LMC 9.6 Release 1 Fix2

  Status rilis            Early test pada halaman yang  Fix release pada
                          dianalisis                    halaman yang dianalisis

  Real-time tuning        Disebut pada AGC 11.1.19 V0   Bukan poin utama yang
                                                        ditekankan pada catatan
                                                        rilis yang dianalisis

  Lens switching          Integrasi dengan native zoom  Tersedia sesuai
                          UI disebut pada rilis baru    kemampuan
                                                        build/perangkat

  Config system           Global/per-lens/per-profile   Profiles, custom
                          dan inheritance               configs, patcher

  Color workflow          Parameter rendering dan       LUT creation, tone
                          tuning                        curve, gamma curve

  Diagnostics             Developer/debug options       Camera2
                          bergantung versi              CaptureRequestKeys
                                                        debug disebut eksplisit

  Android compatibility   Bergantung versi/perangkat;   LMC 9.6 menyebut
                          rilis baru menyebut           Android 12+
                          peningkatan kompatibilitas    

  Catatan                 V0 early test perlu diuji     Fitur juga bergantung
                                                        HAL, sensor, dan config
  -----------------------------------------------------------------------------

### 26.1 Mana yang lebih baik?

Tidak ada pemenang universal. AGC dapat lebih cocok untuk pengguna yang
ingin mengeksplorasi banyak parameter, profile, dan per-lens tuning. LMC
dapat lebih menarik bagi pengguna yang mengutamakan LUT, kurva tonal,
dan diagnostik Camera2.

Kualitas gambar tidak dapat disimpulkan hanya dari banyaknya fitur.
Hasil dipengaruhi oleh: - Sensor dan karakteristik optik. - Camera HAL
dan vendor implementation. - Versi aplikasi. - Config yang dipakai. -
Kondisi cahaya. - Gerakan subjek dan kamera. - Mode capture dan jumlah
frame. - Output encoding dan sharpening/denoise.

Perbandingan yang adil harus dilakukan pada perangkat yang sama, modul
kamera yang sama, kondisi yang sama, dan file asli yang disimpan.

## 27. GCam mod versus Android Camera2/HAL/ISP

Penting untuk memisahkan empat lapisan berikut:

1.  **Camera app / UI**\
    Menyediakan kontrol, mode, profile, preview, dan workflow pengguna.

2.  **Capture pipeline / Camera2 API**\
    Mengirim CaptureRequest, menerima CaptureResult, mengelola session,
    stream, dan output.

3.  **Camera HAL dan vendor implementation**\
    Menjembatani API Android ke hardware/vendor stack. Beberapa key dan
    mode bersifat vendor-specific.

4.  **Sensor dan ISP**\
    Menangani readout sensor dan pemrosesan tingkat rendah/tinggi,
    tergantung desain perangkat.

AGC atau LMC tidak otomatis memperoleh akses bebas ke seluruh register
sensor atau ISP. Sebagian parameter hanya tersedia jika Camera2/HAL
mengeksposnya. Sebagian efek mod dapat terjadi di tahap pemrosesan
aplikasi setelah frame diterima.

## 28. Rekomendasi pengujian AGC dan LMC

### 28.1 Persiapan

-   Catat model perangkat, Android, versi aplikasi, dan package variant.
-   Catat modul kamera yang dipakai.
-   Simpan config asli.
-   Pastikan resolusi dan rasio aspek diketahui.
-   Matikan perubahan otomatis yang tidak diperlukan untuk pengujian
    komparatif.

### 28.2 Pengujian terkontrol

Uji beberapa skenario: - Siang dengan cahaya merata. - Backlight/high
contrast. - Indoor dengan cahaya campuran. - Low light statis. - Low
light dengan subjek bergerak. - Detail tekstur halus. - Lampu titik dan
sumber cahaya terang. - Portrait/skin tone (jika relevan). -
Ultra-wide/telephoto jika modul tersedia.

### 28.3 Parameter evaluasi

-   Exposure consistency
-   White balance
-   Color accuracy
-   Highlight retention
-   Shadow detail
-   Luma noise
-   Chroma noise
-   Texture preservation
-   Sharpening artifacts
-   Halo/ringing
-   Motion ghosting
-   Detail di tepi frame
-   Distortion
-   Capture latency
-   Reliability dan crash rate

### 28.4 Aturan evaluasi

-   Jangan memilih foto hanya karena terlihat paling tajam.
-   Periksa apakah tekstur asli dipertahankan atau diganti pola buatan.
-   Periksa warna pada beberapa jenis cahaya.
-   Bandingkan file pada ukuran asli dan ukuran tampilan yang sama.
-   Simpan DNG/RAW jika tersedia, tetapi jangan menganggap RAW sebagai
    output yang sudah selesai diproses.
-   Catat setiap perubahan config agar hasil dapat direproduksi.

------------------------------------------------------------------------

# Bagian III --- Pemetaan ke PROJECT_CAMERA dan HG-ESR-NET

## 29. Pembagian tanggung jawab sistem

Arsitektur yang disarankan memisahkan tanggung jawab capture dan
enhancement:

### PROJECT_CAMERA

Tanggung jawab: - Camera preview. - Camera2 session. - Pemilihan
lensa. - Exposure/focus/white balance controls yang didukung. - Capture
foto. - Penyimpanan original. - Metadata capture. - Handoff file ke
engine pemrosesan.

### HG-ESR-NET

Tanggung jawab: - Memuat model super-resolution/restoration. - Memilih
model dan skala. - Preprocessing. - Tiling dan overlap handling. -
Inference. - OOM recovery/fallback. - Postprocessing. - Menyimpan output
hasil enhancement dan metadata proses.

**Batas desain utama:** HG-ESR-NET dipanggil setelah foto diambil. Tidak
perlu memaksa HG-ESR-NET masuk ke jalur preview real-time. Ini menjaga
capture pipeline tetap terpisah dari proses inference yang berat.

## 30. Arsitektur alur data

``` text
Camera Sensor
    |
    v
Camera HAL / ISP
    |
    v
PROJECT_CAMERA (Camera2)
    |
    +----> Original image + capture metadata
    |                |
    |                v
    |          Original storage
    |
    v
Post-capture job queue
    |
    v
HG-ESR-NET processing engine
    |
    +--> Input validation
    +--> Preprocessing
    +--> Model selection
    +--> Tile planning
    +--> Inference
    +--> OOM / failure handling
    +--> Postprocessing
    |
    v
Enhanced output + processing metadata
    |
    v
PROJECT_CAMERA gallery / compare / export
```

## 31. Fitur AGC yang dapat dijadikan referensi desain

Bukan menyalin kode proprietary, melainkan mengadopsi prinsip
UX/arsitektur yang dapat diimplementasikan secara independen:

-   Real-time adjustment UI untuk parameter yang memang dapat diproses
    secara langsung.
-   Lens switching yang konsisten dengan zoom UI.
-   Global/per-lens/per-profile configuration.
-   Config inheritance.
-   Profile switching.
-   Pengelolaan parameter rendering yang terstruktur.
-   Penyimpanan dan pemulihan konfigurasi.

Untuk PROJECT_CAMERA, config dapat disimpan sebagai schema milik proyek
sendiri. Jangan mengklaim kompatibilitas `.agc` kecuali parser dan
formatnya memang diimplementasikan serta diuji.

## 32. Fitur LMC yang dapat dijadikan referensi desain

-   LUT import/export dan preview.
-   Tone curve dan gamma curve.
-   Profile switching.
-   Global tuning dengan override per-lensa.
-   Diagnostics untuk Camera2 keys.
-   Log yang dapat diekspor untuk debugging.
-   Mode rendering alternatif seperti LDR jika pipeline mendukung.

Untuk implementasi sendiri, dokumentasikan ruang warna, bit depth,
urutan transformasi, dan perilaku LUT agar hasil konsisten.

## 33. Rancangan modul PROJECT_CAMERA

Contoh pemisahan modul:

-   `camera-core`: lifecycle, Camera2 session, capture.
-   `camera-device`: camera enumeration, lens mapping, characteristics.
-   `camera-controls`: exposure, focus, WB, zoom, flash.
-   `camera-preview`: preview surface dan UI.
-   `camera-metadata`: EXIF dan metadata capture.
-   `camera-storage`: original/output file management.
-   `camera-profiles`: konfigurasi global/per-lens/per-profile.
-   `camera-color`: LUT, tone curve, gamma curve.
-   `camera-diagnostics`: Camera2 keys dan debug logs.
-   `camera-processing-bridge`: handoff ke HG-ESR-NET.
-   `camera-gallery`: preview, compare, export.

Nama modul di atas adalah rancangan konseptual, bukan klaim bahwa modul
tersebut sudah ada di repository.

## 34. Rancangan pipeline enhancement HG-ESR-NET

1.  **Input validation**
    -   Validasi format, ukuran, bit depth, dan orientasi.
    -   Baca metadata yang relevan.
    -   Pastikan original tidak tertimpa.
2.  **Preprocessing**
    -   Konversi warna yang diperlukan.
    -   Normalisasi input.
    -   Penanganan alpha/channel sesuai model.
    -   Validasi rentang nilai.
3.  **Model selection**
    -   Pilih model sesuai karakter input.
    -   Periksa arsitektur dan format model.
    -   Periksa skala model dan kebutuhan memori.
    -   Tampilkan model yang tidak kompatibel sebagai unavailable, bukan
        mencoba secara membabi buta.
4.  **Tile planning**
    -   Tentukan tile size sesuai memori.
    -   Gunakan overlap/padding yang benar.
    -   Hindari seam pada batas tile.
    -   Pastikan dimensi output konsisten.
5.  **Inference**
    -   Jalankan secara asynchronous.
    -   Berikan status progress.
    -   Batasi penggunaan memori.
    -   Dukung cancellation jika aman.
6.  **Failure handling**
    -   Tangani OOM.
    -   Coba strategi fallback yang terukur.
    -   Jangan mengulang tanpa batas.
    -   Simpan log error yang berguna.
    -   Original tetap tersedia jika inference gagal.
7.  **Postprocessing**
    -   Crop padding.
    -   Gabungkan tile.
    -   Konversi output ke format target.
    -   Terapkan metadata output.
    -   Hindari sharpening ganda yang berlebihan.
8.  **Output**
    -   Simpan hasil sebagai file terpisah.
    -   Tautkan output ke original.
    -   Catat model/version/settings.
    -   Sediakan before/after compare.
    -   Jangan menghapus original secara otomatis.

## 35. Data model untuk profile dan processing record

Contoh struktur konseptual (bukan format final yang wajib):

``` json
{
  "profile_id": "natural-daylight",
  "name": "Natural Daylight",
  "scope": "per_lens",
  "camera_id": "main",
  "capture": {
    "exposure_compensation": 0,
    "white_balance": "auto",
    "focus_mode": "continuous"
  },
  "rendering": {
    "lut": null,
    "tone_curve": "default",
    "gamma": "default"
  },
  "enhancement": {
    "enabled": true,
    "model": "selected-model-id",
    "scale": 2,
    "tile_size": 256
  }
}
```

Contoh record proses:

``` json
{
  "original": "IMG_original.dng",
  "output": "IMG_enhanced.png",
  "engine": "HG-ESR-NET",
  "model": "model-id",
  "model_version": "version",
  "scale": 2,
  "precision": "fp32",
  "processed_at": "ISO-8601 timestamp",
  "status": "completed"
}
```

Schema harus divalidasi, diberi versi, dan tidak boleh mengasumsikan
semua parameter didukung setiap perangkat.

## 36. Prinsip kualitas, keamanan data, dan provenance

-   Original selalu dipertahankan.
-   Enhancement output disimpan terpisah.
-   Jangan menyamarkan output AI sebagai file asli kamera.
-   Catat model dan versi model.
-   Catat skala dan parameter penting.
-   Pertahankan metadata capture jika memungkinkan.
-   Jangan menambahkan GPS atau metadata sensitif tanpa kebutuhan dan
    persetujuan.
-   Beri tahu pengguna bila hasil enhancement dapat mensintesis detail.
-   Jangan menjalankan inference besar di main/UI thread.
-   Batasi ukuran input dan penggunaan memori.
-   Pastikan file sementara dibersihkan dengan aman.
-   Berikan fallback ketika model/backend tidak tersedia.

## 37. Prioritas implementasi bertahap

### Tahap 1 --- Capture foundation

-   Camera2 capture stabil.
-   Camera/lens enumeration.
-   Original image preservation.
-   Metadata capture.
-   File handoff.

### Tahap 2 --- Profiles and diagnostics

-   Profile schema.
-   Per-lens overrides.
-   Camera2 key diagnostics.
-   Logging dan export konfigurasi.

### Tahap 3 --- Rendering controls

-   White balance controls yang didukung.
-   Tone/gamma curve.
-   LUT import/preview.
-   Rendering presets.

### Tahap 4 --- HG-ESR-NET integration

-   Async job queue.
-   Input validation.
-   Model selection.
-   Tiling.
-   Inference.
-   OOM/failure handling.
-   Output comparison.

### Tahap 5 --- Reliability and evaluation

-   Device compatibility matrix.
-   Regression test images.
-   Capture repeatability.
-   Memory/performance profiling.
-   Output provenance.
-   Export and recovery tests.

------------------------------------------------------------------------

# Bagian IV --- Kesimpulan

## 38. Kesimpulan utama

1.  Teknologi kamera merupakan gabungan optik, sensor, exposure,
    autofocus, stabilization, ISP, color science, computational
    photography, API, format, dan pemrosesan lanjutan.
2.  AGC BigKaka dan LMC Hasli adalah mod Google Camera, bukan nama
    generik teknologi ISP.
3.  AGC 11.1.19 V0 menonjol pada real-time tuning, lens/profile
    switching, dan sistem config yang lebih terstruktur; status early
    test harus diperhitungkan.
4.  LMC 9.6 menonjol pada LUT creation, tone/gamma curves, profile
    access, Global PRO Patcher, dan Camera2 key diagnostics; rilis yang
    dibahas mensyaratkan Android 12+.
5.  Tidak ada mod yang otomatis terbaik di semua perangkat. Sensor, HAL,
    konfigurasi, dan kondisi pengambilan gambar menentukan hasil.
6.  PROJECT_CAMERA sebaiknya menangani capture dan penyimpanan original.
    HG-ESR-NET sebaiknya bekerja sebagai post-capture enhancement
    engine.
7.  Prinsip UX AGC/LMC dapat menjadi inspirasi, tetapi implementasi
    harus dibuat secara independen dan memperhatikan lisensi serta
    atribusi.
8.  Hasil super-resolution adalah rekonstruksi; original harus tetap
    tersedia dan output harus diberi provenance.

## 39. Catatan batasan sumber

-   Changelog AGC dan LMC adalah sumber utama untuk fitur spesifik versi
    yang dibahas.
-   Daftar fitur GCam dapat berubah antar build dan tidak seluruhnya
    tersedia di setiap perangkat.
-   Nama menu dan parameter dapat berbeda.
-   Dokumentasi Android Camera2 menjelaskan API publik, tetapi tidak
    menjamin dukungan vendor untuk semua key.
-   Config pihak ketiga bukan standar universal.
-   Untuk keputusan implementasi, verifikasi kembali halaman rilis,
    dokumentasi API, dan perilaku pada perangkat target.

------------------------------------------------------------------------

**End of document.**
