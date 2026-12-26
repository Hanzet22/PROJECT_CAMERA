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

## Isi folder

| Patch | Isi | Status |
| --- | --- | --- |
| `0001-fix-retriever-release-ioexception.patch` | Perbaikan CI 2 baris: multi-catch `IOException` untuk `MediaMetadataRetriever.release()` di `MainActivity.java` (baris ~3352) dan `MyApplicationInterface.java` (baris ~2294); wajib sejak compileSdk 36 | Staging — diterapkan otomatis saat runner berjalan (fix sudah diverifikasi hijau penuh secara lokal, lihat `MODERNIZATION.md` §CI) |
| `0002-docs-ci-green-verification-and-patch-channel.patch` | Pembaruan dokumen (MODERNIZATION.md + TECHNOLOGY_ANALYSIS.md) | Sudah diaplikasikan manual via API contents (26 Des) — akan dilewati otomatis oleh gate per-patch |

## Riwayat aktivasi

- 2026-12-26 04:37 UTC — `apply-patches.yml` di-sync ke
  `.github/workflows/` (kepala cabang `62ecd3d4`), tetapi push tersebut
  hanya menyentuh `.github/workflows/**`, sehingga trigger
  `paths: _docs/patches/**` tidak pernah terpenuhi dan runner belum
  pernah berjalan.
- 2026-12-26 (sesi integrasi lanjutan) — README ini dibuat sebagai pemicu
  pertama: run pertama diharapkan menerapkan patch `0001`, lalu build CI
  `Android build` berikutnya harus hijau untuk pertama kalinya sejak
  Phase 1.
