# Workflows PROJECT_CAMERA — folder sumber kebenaran di `_docs/workflows/`

Folder ini adalah **rumah resmi** semua file workflow repo ini, sesuai
aturan yang ditetapkan pemilik repo: *file workflow ditaruh di `_docs`,
bukan di `.github/workflows/`*.

## Status saat ini (26 Desember 2026)

| File | Fungsi | Status |
| --- | --- | --- |
| `android-build.yml` | Build debug APK di setiap push/PR (ubuntu-latest, Temurin JDK 17, cache Gradle) + **install `libncurses5`/`libtinfo5`** untuk compiler RenderScript | **Aktif** — salinan berjalan di `.github/workflows/android-build.yml`; file di sini = salinan identik (source of truth) |
| `release.yml` | Build debug+release APK saat tag `v*` di-push, upload artifact, publish **GitHub Release** | **Aktif** — salinan berjalan di `.github/workflows/release.yml`; file di sini = salinan identik (source of truth) |
| `apply-patches.yml` | **Baru.** Menerapkan patch yang di-stage di `_docs/patches/*.patch` ke branch, lalu commit otomatis (payload patch, untuk perubahan besar yang tidak mungkin dikirim file-per-file lewat API). **Kini per-patch idempoten**: patch yang sudah ter-apply dilewati dengan pesan, jadi patch historis boleh tetap tinggal di folder | **Staging — belum aktif.** Salin ke `.github/workflows/apply-patches.yml` untuk mengaktifkan |

Aktivasi historis: pada 26 Des 2026 (02:46) `android-build.yml` dan
`release.yml` sempat diaktifkan ke `.github/workflows/` saat izin
`workflows` masih tersedia. Izin tersebut kini **dicabut kembali** —
setiap penulisan `.github/workflows/*.yml` lewat API ditolak:

> PUT 403 — *Resource not accessible by integration*

Karena itu konvensi berlaku kembali penuh: **edit workflow di sini dulu**,
aktivasi ke `.github/workflows/` dilakukan manual oleh pemilik repo.

## CI saat ini: MERAH — fix sudah di-stage, tinggal diaktifkan

CI (`Android build`) masih gagal di `:app:compileDebugJavaWithJavac`
 dengan error:

```
MyApplicationInterface.java:2294: error: unreported exception IOException;
must be caught or declared to be thrown
                    retriever.release();
```

Penyebab: pada compileSdk 36, `MediaMetadataRetriever.release()`
mendeklarasikan `throws IOException`, sedangkan kedua pemanggil
(video-thumbnail) hanya menangkap `RuntimeException`. Error ini terselubung
selama ini karena CI selalu mati lebih dulu di
`:app:compileDebugRenderscript` (langkah ncurses baru berfungsi 26 Des).

**Fix sudah diverifikasi lokal**: `:app:assembleDebug` hijau penuh
(JDK 17, AGP 8.13.0, Gradle 8.14.9, kompilasi RenderScript termasuk) —
build lolos pertama sejak Phase 1.

Fix dikirim sebagai patch kecil (2 baris) di:

```
_docs/patches/0001-fix-retriever-release-ioexception.patch
```

**Status kanal patch (26 Des, sesi integrasi terbaru):**

- Patch `0002` (dokumen — MODERNIZATION.md + TECHNOLOGY_ANALYSIS.md)
  sudah **diaplikasikan manual via jalur 2** (API contents, satu commit,
  blob terverifikasi identik byte-per-byte dengan target patch) oleh
  sesi integrasi 26 Des — patch ini akan dilewati otomatis saat workflow
  berjalan (per-patch idempoten);
- Patch `0001` (fix sumber 2 baris) **masih menunggu** — tinggal satu
  aksi: aktifkan Opsi 1 di bawah (sekali salin, otomatis untuk semua
  patch berikutnya), atau lakukan Opsi 3 (edit 2 baris) bila hanya
  ingin fix ini dulu.

## Cara menerapkan fix + mengaktifkan `apply-patches.yml` (pilih satu)

### Opsi 1 — Aktifkan workflow apply-patches (direkomendasikan; sekali, otomatis selanjutnya)

1. Buka `apply-patches.yml` di folder ini, klik **Raw**, salin seluruh
   isinya.
2. Di root repo: *Add file → Create new file*, ketik path
   `.github/workflows/apply-patches.yml`, tempel, commit ke
   `dev/modernize`.
3. Workflow ini berjalan otomatis pada setiap push yang menyentuh
   `_docs/patches/**`: patch `0001` langsung diaplikasikan (patch yang
   sudah ter-apply — mis. `0002` — otomatis dilewati, per-patch
   idempoten), di-commit sebagai `github-actions[bot]`, dan CI build
   berikutnya hijau. Semua patch besar berikutnya (update
   MODERNIZATION.md, TECHNOLOGY_ANALYSIS.md, dst.) ikut otomatis.

### Opsi 2 — Git lokal (tanpa workflow)

```bash
git checkout dev/modernize && git pull
git apply _docs/patches/0001-fix-retriever-release-ioexception.patch
git add -A && git commit -m "Fix CI: MediaMetadataRetriever.release() IOException handling"
git push
```

### Opsi 3 — Edit manual di web (paling cepat untuk fix ini saja)

Ubah 2 baris berikut:

- `app/src/main/java/net/sourceforge/opencamera/MyApplicationInterface.java`
  baris 2296: `catch(RuntimeException ex)` →
  `catch(IOException | RuntimeException ex)`
- `app/src/main/java/net/sourceforge/opencamera/MainActivity.java`
  baris 3354: `catch(RuntimeException ex)` →
  `catch(IOException | RuntimeException ex)`

## Catatan penting

- **Langkah ncurses** (di kedua workflow build): build-tools 35
  `llvm-rs-cc` melakukan *link transitif* ke `libncurses.so.5` /
  `libtinfo.so.5` lewat `libLLVM_android.so`; `ubuntu-latest` tidak lagi
  menyertakan keduanya. Langkah install via apt, atau ekstrak `.deb`
  jammy + `ldconfig` sebagai fallback — idempoten.
- **APK release masih unsigned** (belum ada signing config — item
  roadmap). Workflow menamai hasilnya
  `ProjectCamera-release-unsigned.apk` secara eksplisit.
- **Patch besar = payload kecil.** API GitHub contents menuntut isi file
  utuh; sumber Open Camera 150-270 KB per file. Karena itu perubahan
  besar dikirim sebagai patch di `_docs/patches/` (tiap patch ~1-3 KB)
  dan diaplikasikan oleh `apply-patches.yml` — inilah alasan workflow
  utilitas itu ada.
- Perubahan file `.yml` di sini **tidak memicu** Actions (GitHub hanya
  membaca `.github/workflows/`), jadi staging aman diedit bebas.
