# Export model scene reference — `pc_scene_224.tflite` (Phase 10)

> TECHNOLOGY_ANALYSIS.md §11 item 2. Pipeline siap-jalan untuk menghasilkan model
> scene classification **reference** yang dibaca oleh `SceneClassifier` Phase 5
> (Live intelligence). Mengikuti pola model-optional Phase 3b/5b: **repo tidak
> pernah membundel binary model** — yang di-commit adalah pipeline terverifikasi
> ini; model di-generate di mesin Anda, lalu di-drop sebagai asset aplikasi.

Script: [`_docs/scene-model/export_pc_scene_model.py`](scene-model/export_pc_scene_model.py)

---

## Hasil yang diverifikasi (sesi 28 Desember 2026, TensorFlow 2.22.1 CPU)

| Item | Nilai terverifikasi |
| --- | --- |
| Artefak | `pc_scene_224.tflite` (dynamic-range int8) **2.44 MB** + `pc_scene_224.txt` (19 baris label) |
| Input | float32 NHWC `[1, 224, 224, 3]`, nilai **0..1** (preprocess di-bake ke dalam graph) |
| Output | float32 `[1, 19]`, **probabilitas ternormalisasi** (sum = 1.0000) |
| Surgery klasifier | logit di 19 index terpilih **identik** dengan model penuh — max \|diff\| **1.43e-06** (noise fp32) |
| Smoke test | `tf.lite.Interpreter`: invoke OK (~6.5 ms CPU sandbox, invoke pertama) |
| Jalur `--precision full-int8` | OK (kalibrasi; I/O tetap float32 sesuai kontrak) |

## Prasyarat

```
pip install tensorflow-cpu     # atau tensorflow penuh; tidak ada dependensi lain
```

## Menjalankan

```bash
# jalur default: dynamic-range int8 (tanpa data kalibrasi) — rekomendasi
python _docs/scene-model/export_pc_scene_model.py --out-dir ./pc_scene_export

# jalur full-int8: dengan foto nyata untuk kalibrasi (akurasi lebih baik)
python _docs/scene-model/export_pc_scene_model.py --precision full-int8 \
    --calibration-dir ./foto_kalibrasi --out-dir ./pc_scene_export
```

Script otomatis: mengunduh bobot MobileNetV2 ImageNet (cache Keras), memverifikasi
tabel synset ke `imagenet_class_index.json` resmi (fail-fast jika ada yang geser),
membuktikan surgery-nya eksak, meng-convert, lalu smoke-test artefaknya dengan
`tf.lite.Interpreter` sebelum melapor selesai.

## Cara kerja

### 1. Surgery klasifier — bukan retrain

Backbone-nya `keras.applications.MobileNetV2` 224 (bobot ImageNet) utuh. Klasifier
`Dense(1000)` diganti `Dense(19)` yang diinisialisasi dari **kolom bobot klasifier
asli** pada 19 synset scene terpilih. Karena pemotongan klasifier bersifat linear,
logit di index terpilih **identik dengan model penuh** — assert bawaan membuktikannya
setiap kali script dijalankan. Fitur trunk (1280-dim) tidak disentuh sama sekali.

Set scene terkurasi (semua wnid diverifikasi ke tabel ImageNet-1k kanonik):

| Label Indonesia | Synset ImageNet |
| --- | --- |
| `pantai` | seashore (n09428293), sandbar (n09421951) |
| `danau` | lakeside (n09332890) |
| `lembah` | valley (n09468604) |
| `gunung berapi` | volcano (n09472597) |
| `terumbu karang` | coral reef (n09256479) |
| `tebing` | cliff (n09246464), promontory (n09399592) |
| `dermaga` | breakwater (n02894605), dock (n03216828), boathouse (n02859443) |
| `rumah kaca` | greenhouse, glasshouse (n03457902) |
| `toko buku` | bookshop, bookstore (n02871525) |
| `restoran` | restaurant, eating house (n04081281) |
| `bioskop` | cinema, movie house (n03032252) |
| `makanan` | pizza (n07873807), cheeseburger (n07697313), hotdog (n07697537), bagel (n07693725) |

Beberapa synset bisa memikul label yang sama (dua synset pantai, empat synset makanan)
— top-3 di studio kemungkinan mengulang label yang sama. Itu perilaku yang diharapkan
untuk model reference.

### 2. Preprocess di-bake ke graph

Kontrak §10 mengirim input float32 **0..1**, sementara MobileNetV2 mengharapkan
**[-1..1]** (preprocess_input-nya memetakan [0..255] → [-1..1], yaitu `(255x − 127.5)/127.5 = 2x − 1`).
Script meng-export `y = 2x − 1` sebagai operasi pertama di dalam graph, jadi **kode
app tidak perlu diubah sama sekali** — `SceneClassifier.preprocess` menulis 0..1
langsung ke buffer input.

### 3. Label Indonesia

`pc_scene_224.txt` ditulis satu label per baris dalam **urutan output** — kontrak
label §10. Ini sekaligus mengisi catatan §6 ("model reference + label Indonesia").

### 4. Kuantisasi

| Jalur | Cara kerja | Catatan |
| --- | --- | --- |
| `dynamic-range` (default) | bobot int8, aktivasi float; **tanpa data kalibrasi** | 2.44 MB pada run verifikasi; akurasi praktis setara float |
| `full-int8` | semua op int8 via representative dataset (`--calibration-dir`, foto nyata; pseudo-random hanya fallback terakhir yang didokumentasikan) | I/O **tetap float32** (inference_input/output_type) supaya kontrak §10 tidak pecah |

## Instalasi ke APK

```
app/src/main/assets/models/pc_scene_224.tflite   ← hasil script
app/src/main/assets/models/pc_scene_224.txt      ← hasil script
```

Tidak ada perubahan kode/build. Live intelligence studio mendeteksi keduanya lewat
penamaan file dan kartu status berubah dari "heuristic advisor only" menjadi **Ready**
dengan daftar label.

## Checklist kontrak §10

| Kontrak | Status |
| --- | --- |
| Penamaan `pc_scene_<size>.tflite` di `assets/models/` | ✅ `pc_scene_224.tflite` |
| Label `pc_scene_<size>.txt` (satu per baris, urut index) | ✅ 19 baris |
| Input float32 rank-4 NHWC/NCHW, 0..1 | ✅ NHWC `[1,224,224,3]`, 0..1 (2x−1 di-bake) |
| Geometry via `args_0` atau nama file | ✅ nama tensor model adalah `serving_default_pc_scene_input:0`, sehingga lookup `args_0` app **diharapkan meleset** → fallback konvensi nama file (`pc_scene_224` → NHWC 224) aktif dan **tepat** mencocokkan geometry hasil export (perilaku fallback ini didokumentasikan di `SceneClassifier.kt`) |
| Output logits **atau** probabilitas | ✅ probabilitas (softmax di dalam graph; `softmaxIfNeeded` app lolos tanpa transformasi) |
| Tanpa model → degrade heuristik | ✅ tidak berubah — model tetap opsional |

## Uji perangkat — 10 scene

Setelah di-install, jalankan **Live intelligence studio**, arahkan kamera ke sepuluh
scene ini, dan catat top-3 (kartu "Scene"):

1. pantai (pasir + laut), 2. tepi danau, 3. lembah, 4. gunung berapi/lava, 5. terumbu
karang (aquarium/foto bawah laut juga), 6. tebing/tepi jurang, 7. dermaga/perahu di
pelabuhan, 8. rak toko buku, 9. interior restoran/kafe, 10. makanan di piring
(pizza/burger paling stabil).

Model ini **reference** — bukan model yang dilatih khusus untuk scene: akurasi berasal
dari ImageNet, jadi scene di luar 12 label (misal "kamar tidur") tidak punya output
khusus dan akan jatuh ke label scene terdekat. Kriteria §11 item 2 ("top-3 akurat di
10 scene uji") diverifikasi di perangkat nyata; hasil ekspor di sandbox sudah membuktikan
bagian deterministiknya (surgery eksak, geometry, normalisasi output).

## Memperluas set scene

Tambahkan pasangan `(wnid, label)` di `SCENE_SYNONYMS` pada script — **verifikasi
wnid-nya dulu** ke `imagenet_class_index.json` (script fail-fast jika wnid tidak ada).
Ukuran model hanya berubah di head klasifier (1280 × N float → int8), jadi menambah
puluhan synset tidak berpengaruh berarti pada APK.

## Lisensi & atribusi

- Kode pipeline: GPLv3+ (mengikuti repo).
- Bobot MobileNetV2 ImageNet: implementasi Keras Applications (Apache-2.0); bobot
  dilatih pada ImageNet (LSVRC-2012) — periksa lisensi dataset untuk penggunaan
  komersial yang menuntut redistribusi bobot.
- Kurasi subset synset + label Indonesia: proyek ini.
