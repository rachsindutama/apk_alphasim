# AlphaSim

<p align="center">
  <img src="app/logo_alphasim.svg" width="96" alt="AlphaSim Logo" />
</p>

<p align="center">
  Aplikasi simulasi film, custom LUT (.cube & .xmp), Frame custom, dan Wi-Fi file server untuk kamera Sony PMCA.
</p>

---

| Info | Detail |
| :--- | :--- |
| **Package** | `com.alphasim.app` |
| **Versi** | `1.17.0` (`versionCode 92`) |
| **APK** | [`app/AlphaSim.apk`](app/AlphaSim.apk) |
| **Panduan** | [Tutorial](docs/TUTORIAL.md) · [Changelog](CHANGELOG.md) |

---

## Kamera yang Didukung

Berjalan di kamera Sony dengan dukungan **PlayMemories Camera Apps (PMCA)** dan API `setExtendedGammaTable` + `setRGBMatrix`:

- **Paling cocok (2 roda atas + tombol lengkap):** `A7`, `A7R`, `A7S`, **`A7II`** *(diuji langsung)*, `A7RII`, `A7SII`.
- **Kompatibel PMCA (jumlah roda / tombol `C` berbeda):** `A6000`, `A6300`, `A6500`, `A5100`, `RX100 III / IV / V`, `RX10 II / III`.
- **Tidak bisa dipasang:** kamera Sony tanpa PMCA seperti `A7III` ke atas, `A7C`, `A6100`, `A6400`, `A6600`, `A6700`, `ZV-E10`, `FX30`, dll.

> Ukuran layar selain `640×480` otomatis diskalakan. Pada kamera dengan roda lebih sedikit (`A6000`/`A5100`/`RX100`), sebagian kontrol roda atau shortcut `C1–C3` tidak tersedia.

---

## Fitur

- **359 simulasi film bawaan** — langsung tampil di layar kamera dan ikut masuk ke hasil JPEG maupun video.
- **Custom LUT `.cube`/`.cub` & preset Lightroom `.xmp`** — dibaca dari SD `/LUTS/` (bisa preview dulu, lalu disimpan ke memori internal kamera supaya tidak hilang saat ganti kartu SD).
- **Bingkai PNG custom** — dibaca dari SD `/FRAMES/`, disimpan di memori internal kamera, dipilih hanya dari menu kamera, dan otomatis menyesuaikan lubang bingkai transparan.
- **Menu `Fn` 7 tab** — `FILM`, `MY LUTS`, `CAMERA`, `COLOR`, `EFFECTS`, `FRAMES`, dan `SERVER`, dengan tampilan ringan dan konfirmasi `Tidak | Ya`.
- **Pengaturan kamera langsung** — Drive, Focus Mode, Focus Area (termasuk Flexible Spot pakai D-Pad), Lock-on AF, Metering, WB/Kelvin, DRO, dan garis bantu komposisi (`3x3`, `16:9`, `4:5`, `2.35:1`).
- **Wi-Fi File Server *read-only*** — lewat Hotspot (AP) atau Wi-Fi LAN, lengkap dengan galeri web untuk tamu dan QR code URL di layar kamera.
- **Skrip bantu `.xmp` → `.cube`** — tersedia di [`tools/xmp_to_cube.py`](tools/xmp_to_cube.py).

---

## Kontrol Tombol & Roda (Sony A7II)

| Tombol / Roda | Live View | Menu `Fn` Terbuka |
| :--- | :--- | :--- |
| **Roda Atas 1 (`DIAL_1`)** | Shutter speed | Pindah tab |
| **Roda Atas 2 (`DIAL_2`)** | Diafragma *(atau ganti favorit jika Favs filter On)* | Pindah tab |
| **Roda Belakang (`DIAL_3` / `KURU`)** | ISO | Ubah nilai / pindah tab |
| **EV Dial** | Kompensasi eksposur (EV) | Kompensasi eksposur (EV) |
| **`Fn`** | Buka menu | Tutup menu |
| **`▲ / ▼`** | Geser titik Flexible Spot | Pindah baris |
| **`◄ / ►`** | Geser titik Flexible Spot | Ubah nilai / pindah tab |
| **`Centre` (`ENTER`)** | Lock-on AF / reset Flexible Spot ke tengah | Pilih / konfirmasi / buka QR URL |
| **`C1`** | Bypass LUT (asli vs film) | Bypass LUT |
| **`C2`** | Tandai / hapus favorit | Tandai / hapus favorit |
| **`C3`** | AF Hold | AF Hold |
| **`DEL` (`C4` / `SK2`)** | Bypass LUT | Hapus film / brand / LUT / bingkai |
| **`AEL` / `AF-MF` / `DISP`** | Clean HUD (sembunyikan teks) | Clean HUD |
| **`PLAY`** | Buka galeri foto (scroll muter) | Buka galeri |
| **`MOVIE`** | Rekam / stop video | Rekam / stop video |

---

## Struktur Folder SD Card

```text
SDCARD/
├── LUTS/                # File .CUB / .XMP custom (wajib 8.3 kapital)
├── FRAMES/              # File bingkai .PNG transparan (wajib 8.3 kapital)
└── ALPHASIM/
    ├── DEV/             # Salinan foto dengan halation / grain
    ├── FRAMES/          # Folder alternatif bingkai PNG
    ├── SHOTS.TXT        # Catatan foto yang diambil
    └── LOG.TXT          # Log untuk cek masalah
```

### Aturan Nama File di SD Card (Wajib 8.3 Huruf Kapital)

Driver ExFAT bawaan kamera Sony (seperti A7II) hanya mau membuka file di SD Card yang memenuhi format **8.3 HURUF KAPITAL**:

- Nama file maksimal **8 karakter** (`A–Z`, `0–9`, `_`), tanpa spasi, tanpa `-`, dan **tanpa huruf kecil**.
- Ekstensi maksimal **3 huruf kapital**: **`.XMP`**, **`.CUB`** (ubah `.cube` → `.CUB`), atau **`.PNG`**.

| Nama Lama (Gagal) | Nama yang Benar (8.3 Kapital) |
| :--- | :--- |
| `ILMN1.xmp` | `ILMN1.XMP` |
| `MASAVISUAL1.xmp` | `MASAVIS1.XMP` |
| `Bright Night.cube` | `BRIGHTNT.CUB` |
| `floral frame.png` | `FLORAL1.PNG` |

> Kalau aturan ini dilanggar, nama file tetap bisa muncul di daftar menu tapi gagal dibuka saat di-preview atau di-import (`SD LUT file missing` / `No such file or directory`). Di macOS (ExFAT), mengubah huruf kecil ke kapital saja (mis. `.xmp` → `.XMP`) perlu rename 2 tahap lewat nama sementara agar huruf kapital benar-benar tersimpan di SD Card.

---

## Build dari Source

Butuh JDK 8+, Android SDK (`platforms/android-10` dan `build-tools/36.0.0`), dan jar stub OpenMemories (`SONY_STUBS`).

```bash
export ANDROID_SDK_ROOT=/path/to/Android/sdk
export SONY_STUBS=/path/to/sony-stubs.jar
./app/build.sh
```

Hasil build ada di `app/AlphaSim.apk`.
Atau kamu bisa langsung download aplikasinya dari sini:
https://drive.google.com/file/d/1rLJBebkwjVg_shhvDtJTffzgRrgVVJgz/view?usp=sharing


## Dukungan & Traktir Kopi

Jika aplikasi ini bermanfaat untuk karya, bisnis, atau hobi Anda, Anda dapat mendukung pengembangan lebih lanjut dengan cara **Traktir Kopi** ☕ melalui ShopeePay atau QRIS nasional:

| Platform | Keterangan |
| :--- | :--- |
| **Nama Pemilik** | Rachmad Sindu Pratama |
| **Nomor ShopeePay** | `(+62) 82192222772` |
| **Metode Pembayaran** | QRIS (Mendukung semua Bank & E-Wallet) |
<img width="242" height="400" alt="WhatsApp Image 2026-10-17 at 21 46 58" src="https://github.com/user-attachments/assets/dda25e1d-e1a7-4a9b-9220-c33eaecefd45" />

**Terima kasih banyak atas dukungan, apresiasi, dan kebaikan Anda!**

---

## Lisensi

Mengikuti lisensi GNU GPL v3.0 di [`LICENSE`](LICENSE). Kode dekomposer LUT berasal dari OpenMemoriesLUT (MIT, lihat [`tools/LICENSE-OpenMemoriesLUT.txt`](tools/LICENSE-OpenMemoriesLUT.txt)).
