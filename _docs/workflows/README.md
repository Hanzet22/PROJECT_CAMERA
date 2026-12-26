# Workflows PROJECT_CAMERA — folder staging di `_docs/workflows/`

Folder ini adalah **rumah resmi** file workflow versi final (siap pakai)
untuk repo ini, sesuai konvensi baru: *file workflow ditaruh di `_docs`*.

## Kenapa di `_docs/workflows/`, bukan langsung `.github/workflows/`?

Integrasi GitHub (GitHub App) yang mendorong perubahan ke repo ini **tidak
memiliki izin `workflows`**. Setiap percobaan menulis
`.github/workflows/*.yml` lewat API ditolak:

> PUT 403 — *"refusing to allow a GitHub App to create or update workflow"*

Karena itu, teks workflow final dirakit di sini (sudah termasuk perbaikan
yang menggantung), dan aktivasi ke `.github/workflows/` dilakukan **sekali
secara manual** oleh pemilik repo. Setelah aktif, file di sini tetap jadi
*sumber kebenaran*: update workflow berikutnya diedit di sini dulu, lalu
disalin ulang ke `.github/workflows/`.

## Cara mengaktifkan (pilih salah satu)

### Opsi 1 — Web editor GitHub (paling cepat)

1. Buka file di folder ini, klik tombol **Raw**, salin seluruh isinya.
2. Di root repo, tekan titik (`.`) atau buka *Add file → Create new file*,
   ketik path `.github/workflows/<nama-file>.yml`, tempel isinya.
3. Commit langsung ke `dev/modernize` (atau lewat branch + PR).

### Opsi 2 — Git lokal

```bash
git checkout dev/modernize && git pull
mkdir -p .github/workflows
cp _docs/workflows/android-build.yml .github/workflows/android-build.yml
cp _docs/workflows/release.yml      .github/workflows/release.yml
git add .github/workflows
git commit -m "CI: apply staged workflows from _docs/workflows"
git push
```

### Opsi 3 — Beri izin `workflows: write`

Buka *Settings → GitHub Apps* (atau konfigurasi App/integrasi yang dipakai),
tambahkan izin **Workflows: read and write** untuk repo ini. Setelah itu
pembaruan `.github/workflows/` bisa dilakukan otomatis lagi.

## Daftar file

| File | Fungsi | Status saat ini |
| --- | --- | --- |
| `android-build.yml` | Build debug APK di setiap push/PR (ubuntu-latest, Temurin JDK 17, cache Gradle) + **install `libncurses5`/`libtinfo5`** | **Harus disalin** menimpa `.github/workflows/android-build.yml` — versi aktif sekarang *tidak* punya langkah install ncurses, sehingga CI mati di `:app:compileDebugRenderscript` (~50 detik) dan menyembunyikan semua error di bawahnya |
| `release.yml` | Baru: build debug+release APK saat tag `v*` di-push, upload artifact, publish **GitHub Release** (`softprops/action-gh-release@v2`) | Belum ada di `.github/workflows/` — opsional, aktifkan bila ingin rilis otomatis |

## Catatan penting

- **Alasan teknis langkah ncurses**: build-tools 35 `llvm-rs-cc` (compiler
  RenderScript untuk pipeline HDR/NR/panorama lama di `src/main/rs`) melakukan
  *link transitif* ke `libncurses.so.5` / `libtinfo.so.5` lewat
  `libLLVM_android.so`; `ubuntu-latest` tidak lagi menyertakan keduanya, dan
  AGP tidak meneruskan `LD_LIBRARY_PATH`. Langkah install di workflow memasang
  via apt, atau mengekstrak `.deb` jammy ke `/usr/lib` + `ldconfig` sebagai
  fallback — idempoten (cek `ldconfig -p` dulu).
- **APK release masih unsigned** (belum ada signing config — item roadmap
  "release automation"). Workflow menamai hasilnya
  `ProjectCamera-release-unsigned.apk` secara eksplisit.
- Jika suatu saat pipeline RenderScript dimigrasi ke GPU (roadmap Phase
  RenderScript→RenderEffect/GPU), langkah ncurses bisa dihapus dari kedua
  workflow sekaligus.
- Perubahan file `.yml` di sini **tidak memicu** Actions (GitHub hanya
  membaca `.github/workflows/`), jadi staging ini aman diedit bebas; justru
  setelah disalin ke `.github/workflows/`, setiap push akan menjalankan CI.
