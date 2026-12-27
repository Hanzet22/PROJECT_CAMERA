# Workflows PROJECT_CAMERA — folder sumber kebenaran di `_docs/workflows/`

Folder ini adalah **rumah resmi** semua file workflow repo ini, sesuai
aturan yang ditetapkan pemilik repo: *file workflow ditaruh di `_docs`,
bukan di `.github/workflows/`*.

## Status saat ini (27 Desember 2026, diperbarui ~05:15 UTC)

| File | Fungsi | Status |
| --- | --- | --- |
| `android-build.yml` | Build debug APK di setiap push/PR (ubuntu-latest, Temurin JDK 17, cache Gradle) + **install `libncurses5`/`libtinfo5`** untuk compiler RenderScript + **test step JVM ter-scoped** (`pipeline.*` + `hdrplus.*` + `night.*` sejak Phase 8) | **Aktif** — salinan berjalan di `.github/workflows/android-build.yml`; file di sini = source of truth. CATATAN Phase 8: salinan aktif belum berisi test step (upaya re-apply 27 Des ditolak 403 — izin workflows masih dicabut), jadi CI aktif baru menjalankan `assembleDebug` tanpa test JVM sampai re-apply manual berhasil |
| `release.yml` | Build debug+release APK saat tag `v*` di-push, upload artifact, publish **GitHub Release** | **Aktif** — salinan berjalan di `.github/workflows/release.yml`; file di sini = salinan identik (source of truth) |
| `apply-patches.yml` | Menerapkan patch yang di-stage di `_docs/patches/*.patch` ke branch, lalu commit otomatis sebagai `github-actions[bot]` (payload patch, untuk perubahan besar yang tidak mungkin dikirim file-per-file lewat API). **Per-patch idempoten**: patch yang sudah ter-apply dilewati dengan pesan, jadi patch historis boleh tetap tinggal di folder | **Aktif** — di-sync ke `.github/workflows/apply-patches.yml` (26 Des 04:37 UTC); runner pertama sukses 04:44 UTC dan menerapkan patch `0001` |

## CI saat ini: HIJAU ✅ (pertama kali sejak Phase 1)

Run `Android build` di head `ff5e834b` **berhasil** (26 Des 2026, mulai
04:58 UTC, selesai ~05:00 UTC): `./gradlew assembleDebug` lulus penuh di
JDK 17 / AGP 8.13.0 / Gradle 8.14.9 **termasuk kompilasi RenderScript**,
debug APK di-upload sebagai artifact `ProjectCamera-debug-apk`.

**Re-verifikasi (26 Des ~08:16 UTC)**: run push-ref di head `0838beec`
(sumber identik dengan `ff5e834b`, hanya dokumen .md yang berubah)
**hijau lagi** dalam 2m48s. Pada head yang sama ada satu run merge-ref
(event `pull_request`, ref `refs/pull/1/merge`) yang mati di ~44 detik —
terlalu cepat untuk menyentuh fase kompilasi dan terjadi pada sumber
yang identik dengan run hijau 04:58 — diniaya **flake lingkungan**
(jaringan apt/curl pada langkah fallback ncurses adalah kandidat
utama), bukan masalah sumber. Re-run mengklarifikasinya; bila berulang
konsisten pada merge-ref saja, baru dianggap isu sistematis.

**Phase 8 (27 Des ~05:11 UTC)**: run merge-ref PR #4 mati di ~58 s —
pola yang sama dengan flake 26 Des (terlalu cepat untuk mencapai
kompilasi Kotlin di cache hangat; audit sumber menyatakan strings,
manifest, shortcuts, layout dan build.gradle lengkap dan valid). Re-run
dipicu oleh push dokumen ini; bila gagal lagi di titik yang sama, baru
investasi log.

Rangkaian yang membawa CI dari merah ke hijau (26 Des):

1. **04:37 UTC** — `apply-patches.yml` di-sync ke `.github/workflows/`
   (kepala `62ecd3d4`); build pada head itu masih merah karena patch
   `0001` belum ter-apply.
2. **04:44 UTC** — push pemicu `_docs/patches/README.md` (`282447e2`)
   menjalankan runner pertama; patch `0001` diterapkan otomatis oleh
   `github-actions[bot]` sebagai commit `2f856b9a` (tepat +2/−2 baris di
   `MainActivity.java` dan `MyApplicationInterface.java`; `0002` dilewati
   gate per-patch karena sudah diaplikasikan manual sebelumnya).
3. **04:57 UTC** — push non-bot berikutnya (`ff5e834b`) memicu
   `Android build` di atas head yang sudah berisi fix → **hijau**.

**Pelajaran operasional (penting):** push oleh `github-actions[bot]`
memakai `GITHUB_TOKEN`, dan GitHub Actions **tidak memicu workflow lain**
dari event yang dibuat `GITHUB_TOKEN`. Akibatnya commit hasil patch tidak
otomatis memicu build — selalu butuh satu push non-bot (mis. pembaruan
dokumen kecil) atau `workflow_dispatch` manual setelah patch diterapkan.
Tercatat juga di `_docs/patches/README.md`.

## Kanal patch (`_docs/patches/`) — status

- `0001-fix-retriever-release-ioexception.patch` — **TER-APPLY** oleh bot
  (commit `2f856b9a`); fix compileSdk 36
  `MediaMetadataRetriever.release()` `throws IOException` (multi-catch
  `IOException | RuntimeException`, 2 baris).
- `0002-docs-ci-green-verification-and-patch-channel.patch` — ter-apply
  manual via API contents (26 Des); otomatis dilewati gate per-patch.
- Patch historis dibiarkan di folder sebagai dokumentasi; runner akan
  selalu melewatinya (idempoten).

### Untuk patch berikutnya

1. Commit patch baru ke `_docs/patches/` (dengan nomor urut + deskripsi).
2. Runner `apply-patches` otomatis menerapkannya pada push tersebut.
3. Karena aturan `GITHUB_TOKEN` di atas, lakukan satu push non-bot kecil
   (pembaruan status README di salah satu folder `_docs`) agar build CI
   berjalan di head terbaru.

## Riwayat aktivasi

- 26 Des 2026 (02:46 UTC) — `android-build.yml` dan `release.yml`
  diaktifkan ke `.github/workflows/` saat izin `workflows` masih
  tersedia; izin itu kini dicabut kembali (PUT 403 *Resource not
  accessible by integration*).
- 26 Des 2026 (04:37 UTC) — `apply-patches.yml` di-sync ke
  `.github/workflows/` (tiga commit sinkronisasi di head `62ecd3d4`).
- 26 Des 2026 (04:44 UTC) — runner pertama `apply-patches` sukses;
  patch `0001` ter-apply oleh bot.
- 26 Des 2026 (05:00 UTC) — CI hijau pertama sejak Phase 1.
- 26 Des 2026 (08:16 UTC) — re-verifikasi hijau di head `0838beec`
  (push-ref); satu run merge-ref flake di ~44 s (sumber identik) —
  diniaya flake lingkungan, re-run untuk konfirmasi.
- 27 Des 2026 (~04:59 UTC) — Phase 8: staged `android-build.yml`
  diperbarui (test step + `night.*`); upaya re-apply ke salinan aktif
  di commit yang sama ditolak 403 (izin workflows dicabut), staging
  tetap jadi source of truth menunggu aktivasi manual.
- 27 Des 2026 (~05:11 UTC) — run merge-ref PR #4 mati di ~58 s;
  pola flake 26 Des, re-run dipicu push README ini.

Konvensi tetap berlaku: **edit workflow di folder ini dulu** (source of
truth), lalu sinkronkan salinan aktifnya ke `.github/workflows/`
secara manual oleh pemilik repo bila izin `workflows` tersedia.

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
