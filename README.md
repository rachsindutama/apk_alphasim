# AlphaSim

<p align="center">
  <img src="app/logo_alphasim.svg" width="96" alt="AlphaSim Logo" />
</p>

<p align="center">
  Aplikasi simulasi film, LUT custom (.cube & .xmp), bingkai foto custom, dan kirim foto lewat Wi-Fi untuk kamera Sony PMCA.
</p>

---

| Info | Detail |
| :--- | :--- |
| **Package** | `com.alphasim.app` |
| **Versi** | `1.18.16` (`versionCode 109`) |
| **APK Kamera** | [`app/AlphaSim.apk`](app/AlphaSim.apk) |
| **APK HP Android** | [`mobile/AlphaSimReceiver.apk`](mobile/AlphaSimReceiver.apk) *(v1.4.5 — aplikasi HP untuk simpan foto JPG otomatis, Live View foto/video, sentuh fokus / AI Track, dan tombol jepret/rekam jarak jauh)* |
| **Panduan** | [Tutorial](docs/TUTORIAL.md) · [Changelog](CHANGELOG.md) |

---

## Kamera yang Didukung

Jalan di kamera Sony yang punya **PlayMemories Camera Apps (PMCA)** dan mendukung fitur warna/gamma:

- **Paling cocok (2 roda atas + tombol lengkap):** `A7`, `A7R`, `A7S`, **`A7II`** *(sudah dites langsung)*, `A7RII`, `A7SII`.
- **Tetap jalan (tombol / roda lebih sedikit):** `A6000`, `A6300`, `A6500`, `A5100`, `RX100 III / IV / V`, `RX10 II / III`.
- **Tidak bisa dipasang:** kamera Sony yang sudah tidak punya PMCA seperti `A7III` ke atas, `A7C`, `A6100`, `A6400`, `A6600`, `A6700`, `ZV-E10`, `FX30`, dan sejenisnya.

> Layar selain `640×480` otomatis menyesuaikan ukuran. Di kamera yang rodanya lebih sedikit (`A6000`/`A5100`/`RX100`), sebagian pintasan roda atau tombol `C1–C3` tidak ada.

---

## Fitur

- **359 preset film bawaan** — langsung kelihatan di layar kamera dan ikut tersimpan di foto JPEG maupun video.
- **LUT `.cube`/`.cub` & preset Lightroom `.xmp`** — dibaca dari SD `/LUTS/`, bisa dicek dulu sebelum disimpan ke memori kamera supaya tidak hilang waktu ganti SD card.
- **Bingkai PNG custom** — dibaca dari SD `/FRAMES/`, disimpan di memori kamera, diatur dari menu kamera, dan lubang tengah transparan otomatis disesuaikan.
- **Menu `Fn` 7 tab** — `FILM`, `MY LUTS`, `CAMERA`, `COLOR`, `EFFECTS`, `FRAMES`, dan `SERVER`, dengan konfirmasi `Tidak | Ya`.
- **Pengaturan kamera langsung** — Drive, Focus Mode, Focus Area (termasuk Flexible Spot pakai D-Pad), Lock-on AF, Metering, WB/Kelvin, DRO, dan garis bantu komposisi (`3x3`, `16:9`, `4:5`, `2.35:1`).
- **Kirim foto & Live View lewat Wi-Fi** — lewat Hotspot kamera atau Wi-Fi LAN. Halaman galeri tamu bersih di `/` (tanpa Live View), sedangkan layar Live View dipisah ke `/live`. Ada QR 3 halaman (`Wi-Fi`, `Galeri Tamu`, `Live View`) dan penjaga baterai (`Batt Guard`).
- **Skrip bantu** — ubah `.xmp` ke `.cube` di [`tools/xmp_to_cube.py`](tools/xmp_to_cube.py), dan simpan foto JPG otomatis ke folder laptop di [`tools/alphasim_sync.py`](tools/alphasim_sync.py).

---

## Kontrol Tombol & Roda (Sony A7II)

| Tombol / Roda | Layar Kamera | Menu `Fn` Terbuka |
| :--- | :--- | :--- |
| **Roda Atas 1 (`DIAL_1`)** | Shutter speed | Pindah tab |
| **Roda Atas 2 (`DIAL_2`)** | Diafragma *(atau ganti favorit kalau filter Favs aktif)* | Pindah tab |
| **Roda Belakang (`DIAL_3` / `KURU`)** | ISO | Ubah nilai / pindah tab |
| **EV Dial** | Kompensasi eksposur (EV) | Kompensasi eksposur (EV) |
| **`Fn`** | Buka menu | Tutup menu |
| **`▲ / ▼`** | Geser titik Flexible Spot | Pindah baris |
| **`◄ / ►`** | Geser titik Flexible Spot | Ubah nilai / pindah tab |
| **`Centre` (`ENTER`)** | Lock-on AF / kembalikan Flexible Spot ke tengah | Pilih / konfirmasi / buka QR |
| **`C1`** | Lihat gambar asli vs film | Lihat gambar asli vs film |
| **`C2`** | Tambah / hapus favorit | Tambah / hapus favorit |
| **`C3`** | AF Hold | AF Hold |
| **`DEL` (`C4` / `SK2`)** | Lihat gambar asli vs film | Hapus film / brand / LUT / bingkai |
| **`AEL` / `AF-MF` / `DISP`** | Sembunyikan teks layar | Sembunyikan teks layar |
| **`PLAY`** | Buka galeri foto | Buka galeri foto |
| **`MOVIE`** | Rekam / stop video | Rekam / stop video |

---

## Struktur Folder SD Card

```text
SDCARD/
├── LUTS/                # File .CUB / .XMP custom (wajib 8.3 huruf besar)
├── FRAMES/              # File bingkai .PNG transparan (wajib 8.3 huruf besar)
└── ALPHASIM/
    ├── DEV/             # Salinan foto dengan halation / grain
    ├── FRAMES/          # Folder alternatif bingkai PNG
    ├── SHOTS.TXT        # Catatan foto yang diambil
    └── LOG.TXT          # Log untuk cek masalah
```

### Aturan Nama File di SD Card (Wajib 8.3 Huruf Besar)

Sistem SD card kamera Sony (seperti A7II) hanya mau membuka file dengan format **8.3 HURUF BESAR**:

- Nama file maksimal **8 karakter** (`A–Z`, `0–9`, `_`), tanpa spasi, tanpa `-`, dan **tanpa huruf kecil**.
- Ekstensi maksimal **3 huruf besar**: **`.XMP`**, **`.CUB`** (ubah `.cube` → `.CUB`), atau **`.PNG`**.

| Nama Lama (Gagal) | Nama yang Benar |
| :--- | :--- |
| `PRESETS1.xmp` | `PRESETS1.XMP` |
| `LUTS1.xmp` | `LUTS1.XMP` |
| `Bright Night.cube` | `BRIGHTNT.CUB` |
| `floral frame.png` | `FLORAL1.PNG` |

> Kalau namanya tidak sesuai aturan di atas, file bisa tetap muncul di menu tapi gagal dibuka saat di-preview atau di-import.

---

## Download & Install

### Di Kamera
1. Unduh APK kamera:
   - Dari repo ini: [`app/AlphaSim.apk`](app/AlphaSim.apk)
   - Link alternatif: [Download AlphaSim.apk (Google Drive)](https://drive.google.com/file/d/1rLJBebkwjVg_shhvDtJTffzgRrgVVJgz/view?usp=sharing)
2. Sambungkan kamera Sony ke PC/Mac pakai kabel USB (mode **MTP**).
3. Pasang pakai **[Sony-PMCA-RE](https://github.com/ma1co/Sony-PMCA-RE)** (`pmca-gui` atau `pmca-console`):
   ```bash
   pmca-console install -f AlphaSim.apk
   ```
4. Buka **AlphaSim** dari menu *Application List* di kamera.

### Di HP Android (Opsional)
1. Unduh dan pasang [`mobile/AlphaSimReceiver.apk`](mobile/AlphaSimReceiver.apk) di HP Android (minimal Android 8).
2. Hubungkan HP ke Wi-Fi / Hotspot kamera, lalu isi IP kamera di tab **SETUP** (misal `192.168.122.1` atau IP LAN kamera).

---

## Build dari Source

Untuk yang mau ubah kode dan build sendiri (macOS / Linux):

### Yang Dibutuhkan
- **JDK 8 atau lebih baru** (`javac` dan `keytool`).
- **Android SDK** dengan komponen:
  - `platforms;android-10` *(wajib untuk kamera Sony PMCA)*
  - `build-tools;36.0.0` *(`aapt`, `d8`, `zipalign`, `apksigner`)*
  ```bash
  sdkmanager "platforms;android-10" "build-tools;36.0.0"
  ```
- **`sony-stubs.jar`** — file stub compile-only untuk API `com.sony.scalar` dari [OpenMemories-Framework](https://github.com/ma1co/OpenMemories-Framework).

### Cara Build
```bash
git clone https://github.com/rachsindutama/apk_alphasim.git
cd apk_alphasim

# Lokasi default Android SDK:
# - macOS : $HOME/Library/Android/sdk
# - Linux : $HOME/Android/Sdk
export ANDROID_SDK_ROOT="$HOME/Library/Android/sdk"
export SONY_STUBS="/path/ke/sony-stubs.jar"

./app/build.sh
```

### Catatan
- Hasil build ada di [`app/AlphaSim.apk`](app/AlphaSim.apk) dan otomatis ditandatangani format **v1** supaya mau terpasang di kamera Sony.
- `app/debug.keystore` dibuat otomatis pada build pertama kalau belum ada.
- Kalau pakai `build-tools` selain `36.0.0`, sesuaikan baris `BT=` di [`app/build.sh`](app/build.sh).

---

## Riwayat Versi

Daftar singkat semua versi (detail teknis lengkap ada di [CHANGELOG.md](CHANGELOG.md)):

| Versi | `versionCode` | Tanggal | Perubahan |
| :--- | :---: | :---: | :--- |
| **`1.18.16`** | `109` | 2026-12-31 | Gerak fokus AI Track dibuat lebih halus tanpa putus-putus, dan kotak di HP ikut meluncur mulus (Receiver `v1.4.5`). |
| **`1.18.15`** | `108` | 2026-12-31 | Perbaikan fokus AI Track yang lambat mengejar objek bergerak, baik di mode foto maupun video (Receiver `v1.4.4`). |
| **`Receiver 1.4.3`** | `13` | 2026-12-31 | AI Track di HP lebih tahan saat objek sempat blur/bokeh dan ukurannya ikut menyesuaikan jarak maju-mundur. |
| **`1.18.14`** | `107` | 2026-12-31 | Perbaikan crash di HP saat AI Track lepas (Receiver `v1.4.2`), status cari yang sempat macet, dan kedutan fokus saat rekam video. |
| **`1.18.13`** | `106` | 2026-12-31 | Live View sekarang jalan di mode video dan saat merekam, lengkap dengan tombol `REC` / `STOP` di HP (Receiver `v1.4.1`). |
| **`1.18.12`** | `105` | 2026-12-31 | Tambah fitur AI Focus Track untuk mengunci dan mengikuti objek bergerak dari Live View HP (Receiver `v1.4.0`). |
| **`1.18.11`** | `104` | 2026-12-31 | Perbaikan gambar Live View yang sempat rusak/glitch dan titik sentuh fokus yang lari-lari (Receiver `v1.3.5`). |
| **`1.18.10`** | `103` | 2026-12-31 | Perbaikan Live View yang sebelumnya tersendat di 1 fps, koneksi numpuk, dan respons sentuh fokus (Receiver `v1.3.4`). |
| **`1.18.9`** | `102` | 2026-12-31 | Live View dibuat lebih lancar dan ditambah pilihan kualitas `320p Lancar` / `640p Tajam` di HP (Receiver `v1.3.3`). |
| **`1.18.8`** | `101` | 2026-12-31 | Mengurangi lag Live View, memperbaiki gagal fokus sentuh di HP, dan menambah info FPS di log (Receiver `v1.3.2`). |
| **`1.18.7`** | `100` | 2026-12-31 | Perbaikan Live View macet setelah jepret, rapikan alamat URL kontrol, tambah sentuh fokus cepat, dan ikon HP tanpa kotak putih (Receiver `v1.3.1`). |
| **`1.18.6`** | `99` | 2026-12-31 | Galeri tamu `/` dibersihkan dari tombol Live View & simpan otomatis, Live View tetap jalan saat shutter separuh, dan rilis APK HP 4 tab (`LIVE/SYNC/SETUP/LOG`) dengan pilihan lokasi simpan bebas (Receiver `v1.2.0`). |
| **`1.18.5`** | `98` | 2026-12-31 | Link Live View dipisah ke halaman sendiri `/live` lengkap dengan halaman QR khusus Live View. |
| **`1.18.4`** | `97` | 2026-12-31 | Hapus bungkus `.ZIP` supaya foto langsung tersimpan sebagai `.JPG`, dan perbaiki penjaga baterai yang salah baca `0%`. |
| **`1.18.3`** | `96` | 2026-12-31 | Perbaikan supaya Live View lewat Wi-Fi mau jalan di kamera Sony A7II. |
| **`1.18.2`** | `95` | 2026-12-31 | Perbaikan masalah unduhan otomatis yang sempat terblokir di browser HP. |
| **`1.18.1`** | `94` | 2026-12-31 | Tambah fitur Live View kamera lewat Wi-Fi di browser. |
| **`1.18.0`** | `93` | 2026-12-31 | Tambah kirim foto JPG otomatis lewat Wi-Fi, menu `SERVER` baru, QR 2 halaman, dan skrip sync laptop. |
| **`1.17.1`** | `93` | 2026-12-27 | Build percobaan antrean tombol jepret saat selesai rekam video (lalu dikembalikan ke `1.17.0`). |
| **`1.17.0`** | `92` | 2026-12-27 | Warna `.xmp`/`.cube` lebih akurat, video baru lebih cepat muncul di galeri, dan perbaikan kestabilan aplikasi. |
| **`1.16.9`** | `92` | 2026-12-26 | Build percobaan pembaruan pembaca preset `.xmp` dan `.cube` (digabung ke `1.17.0`). |
| **`1.16.8`** | `91` | 2026-12-26 | Ganti nama tampilan aplikasi dan file APK menjadi `AlphaSim` (`app/AlphaSim.apk`). |
| **`1.16.7`** | `90` | 2026-12-26 | Preview LUT dari SD card jadi jauh lebih cepat. |
| **`1.16.6`** | `89` | 2026-12-26 | Tampilan menu `Fn` dibuat lebih ringan saat digeser-geser. |
| **`1.16.5`** | `88` | 2026-12-25 | Perbaikan tab `FILM`/`MY LUTS`, preview LUT lebih cepat, dan pembacaan info Wi-Fi/QR. |
| **`1.16.4`** | `87` | 2026-12-25 | Ganti nama tampilan dan file APK sementara ke `alphasim`. |
| **`1.16.3`** | `86` | 2026-12-25 | Perbaikan konflik nyala/mati Wi-Fi Hotspot kamera. |
| **`1.16.2`** | `85` | 2026-12-25 | Ringankan beban aplikasi supaya tidak terasa berat saat dipakai memotret. |
| **`1.16.1`** | `84` | 2026-12-25 | Rapikan nama folder dan pengaturan internal ke `AlphaSim`. |
| **`1.16.0`** | `83` | 2026-12-25 | Ganti nama package ke `com.alphasim.app` dan logo baru. |
| **`1.15.6`** | `82` | 2026-12-25 | Logo transparan baru dan ukuran ikon diperbarui. |
| **`1.15.5`** | `81` | 2026-12-25 | Lubang tengah bingkai PNG otomatis ikut terpotong transparan di galeri web dan unduhan. |
| **`1.15.4`** | `80` | 2026-12-25 | Ukuran dan rasio bingkai PNG dijaga supaya tidak melar. |
| **`1.15.3`** | `79` | 2026-12-25 | Tambah tab khusus `FRAMES` untuk menyimpan bingkai PNG di memori kamera. |
| **`1.15.2`** | `78` | 2026-12-25 | Hapus bingkai bawaan; bingkai sekarang hanya pakai PNG custom dari kamera. |
| **`1.14.x`** | — | — | Tambah tab `SERVER` (galeri Wi-Fi & QR), konfirmasi `Tidak \| Ya`, dan scroll galeri muter. |
| **`1.13.x` & sebelumnya** | — | — | Desain ulang layar kamera (baterai `%`, garis bantu, redup otomatis), baca `.xmp` dari `/LUTS/`, kontrol roda baru, Lock-on AF, dan skrip `tools/xmp_to_cube.py`. |

---

## Dukungan & Traktir Kopi

Kalau aplikasi ini membantu, kamu bisa ikut dukung pengembangan lewat **Traktir Kopi** di ShopeePay atau QRIS:

| Platform | Keterangan |
| :--- | :--- |
| **Nama Pemilik** | Rachmad Sindu Pratama |
| **Nomor ShopeePay** | `(+62) 82192222772` |
| **Metode Pembayaran** | QRIS (semua bank & e-wallet) |
<img width="242" height="400" alt="WhatsApp Image 2026-10-17 at 21 46 58" src="https://github.com/user-attachments/assets/dda25e1d-e1a7-4a9b-9220-c33eaecefd45" />

Terima kasih sudah pakai dan mendukung AlphaSim!

---

## Lisensi

Mengikuti lisensi GNU GPL v3.0 di [`LICENSE`](LICENSE). Kode dekomposer LUT berasal dari OpenMemoriesLUT (MIT, lihat [`tools/LICENSE-OpenMemoriesLUT.txt`](tools/LICENSE-OpenMemoriesLUT.txt)).
