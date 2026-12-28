# `_docs/patches/` — kanal patch-as-payload

Patch yang di-stage di folder ini diterapkan otomatis oleh workflow
`apply-patches.yml` (sumber kebenaran: `_docs/workflows/apply-patches.yml`,
salinan aktif di `.github/workflows/apply-patches.yml`) setiap kali ada push
yang menyentuh `_docs/patches/**`.

- Setiap patch di-gate `git apply --check` — patch yang sudah ter-apply
  (atau tidak lagi relevan) dilewati dengan notice, per-patch idempoten;
  patch historis boleh tetap tinggal di folder sebagai dokumentasi.
- Hasil apply di-commit sebagai `github-actions[bot]` dan hanya menyentuh
  file sumber, sehingga workflow ini tidak pernah memicu dirinya sendiri.

**Penting (terpelajari 26 Des):** push yang dilakukan `github-actions[bot]`
memakai `GITHUB_TOKEN`, dan GitHub Actions **tidak memicu workflow lain**
dari event yang dibuat `GITHUB_TOKEN`. Artinya: setelah patch diterapkan
oleh bot, build `Android build` TIDAK berjalan otomatis di commit hasil
patch. Solusinya salah satu dari:
- satu push manual (bukan bot) ke cabang — mis. pembaruan dokumen kecil
  seperti commit ini — untuk memicu build di head terbaru; atau
- `workflow_dispatch` manual pada `Apply staged patches` (URL Actions).

## Isi folder

| Patch | Isi | Status |
| --- | --- | --- |
| `0001-fix-retriever-release-ioexception.patch` | Perbaikan CI 2 baris: multi-catch `IOException` untuk `MediaMetadataRetriever.release()` di `MainActivity.java` (baris ~3352) dan `MyApplicationInterface.java` (baris ~2294); wajib sejak compileSdk 36 | **TER-APPLY** — oleh `github-actions[bot]`, commit `2f856b9a` (26 Des 04:44 UTC): tepat +2/−2 baris di kedua file |
| `0002-docs-ci-green-verification-and-patch-channel.patch` | Pembaruan dokumen (MODERNIZATION.md + TECHNOLOGY_ANALYSIS.md) | Sudah diaplikasikan manual via API contents (26 Des) — dilewati otomatis oleh gate per-patch saat run pertama |
| `0003-phase10-modernization-scene-model-section.patch` | Bagian Phase 10 (scene model export pipeline) + roadmap di MODERNIZATION.md | **TER-APPLY** — oleh `github-actions[bot]`, commit `ffc595b` (28 Des): byte-terverifikasi terhadap target hash `35ad8ac` |

## Riwayat aktivasi

- 2026-12-26 04:37 UTC — `apply-patches.yml` di-sync ke
  `.github/workflows/` (kepala cabang `62ecd3d4`), tetapi push tersebut
  hanya menyentuh `.github/workflows/**`, sehingga trigger
  `paths: _docs/patches/**` tidak pernah terpenuhi dan runner belum
  pernah berjalan.
- 2026-12-26 04:44 UTC — README ini dibuat sebagai pemicu pertama
  (commit `282447e2`); runner pertama berjalan sukses dan menerapkan
  patch `0001` sebagai commit `2f856b9a` (+2/−2 baris, gate per-patch
  bekerja: `0002` dilewati dengan notice).
- 2026-12-26 04:44+ UTC — commit hasil patch (oleh bot) tidak memicu
  `Android build` karena aturan `GITHUB_TOKEN` (lihat di atas); pembaruan
  README ini sekaligus menjadi push pemicu CI di atas head yang sudah
  berisi perbaikan — build berikutnya diharapkan hijau untuk pertama
  kalinya sejak Phase 1.
