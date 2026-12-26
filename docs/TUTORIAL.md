# Tutorial Penggunaan AlphaSim (Sony A7II)

Panduan lengkap instalasi, kontrol tombol, pemakaian 7 tab menu `Fn`, custom LUT `.cube`/`.xmp`, custom bingkai PNG, dan Public Wi-Fi File Server.

---

## 1. Instalasi ke Sony A7II

1. Unduh file [`app/AlphaSim.apk`](../app/AlphaSim.apk).
2. Pasang ke kamera Sony A7II menggunakan **PMCA-RE** (`pmca-console install -f AlphaSim.apk`) atau **PMCA-GUI** lewat koneksi USB mode MTP/Mass Storage.
3. Buka aplikasi **AlphaSim** dari menu *Application List* kamera.

> **Catatan migrasi dari versi lama:** Karena package berubah dari `com.filmsim.app` menjadi **`com.alphasim.app`** dan folder SD berubah menjadi `ALPHASIM/`, alphasim akan terpasang sebagai aplikasi baru terpisah. Setelah memastikan `alphasim` berjalan baik, versi lama bisa dihapus dari kamera. File preset di `/LUTS/` dan bingkai di `/FRAMES/` tetap terbaca langsung.

---

## 2. Panduan 7 Tab Menu (`Fn`)

Tekan tombol **`Fn`** untuk membuka menu. Gunakan **Roda Atas 1 / 2** atau **`◄ / ►`** saat fokus di bar tab untuk berpindah tab, **`▲ / ▼`** untuk memilih baris, dan **`◄ / ►`** atau **Roda Belakang** untuk mengubah nilai.

| Tab | Pengaturan | Fungsi |
| :--- | :--- | :--- |
| **`FILM`** | Brand, Film, Strength, Favourite, Favs filter | Pilih simulasi film bawaan (0–100% kekuatan), tandai favorit (`C2`), dan aktifkan filter agar roda belakang memutar favorit saja. |
| **`MY LUTS`** | Saved LUT, Add from SD, Delete LUT, Delete All LUTs, Restore Builtin | Kelola LUT `.cube`/`.xmp` yang tersimpan di internal kamera, *live preview* dari SD `/LUTS/` (atau `/ALPHASIM/LUTS/`), hapus LUT terpilih/semua LUT custom, atau pulihkan film bawaan. |
| **`CAMERA`** | Drive mode, Focus mode, Focus area, Lock-on AF, Metering | Atur Single/Continuous Burst/Self-Timer, AF-S/AF-C/AF-A/DMF/MF, Wide/Zone/Center/Flexible Spot (S/M/L), Lock-on AF, dan Metering. |
| **`COLOR`** | WB, Kelvin, D-Range, Framing guide | White balance preset, suhu Kelvin (kelipatan 100K), DRO/D-Range, dan garis bantu komposisi (`3×3`, `16:9`, `4:5`, `2.35:1`, kombinasi). |
| **`EFFECTS`** | Halation, Grain, Copy size, RAW format | Efek halation & film grain pada salinan foto di `ALPHASIM/DEV/`, resolusi salinan (`Small 1500 px` / `Large 3000 px`), dan kompresi RAW. |
| **`FRAMES`** | Saved Frame, Add Frame SD, Delete Frame | Kelola bingkai PNG custom di internal kamera untuk galeri web tamu & hasil unduhan. |
| **`SERVER`** | File Server, Mode, Wi-Fi SSID, Password, Web URL | Nyalakan/matikan webserver publik *read-only*, pilih mode Hotspot (AP) atau Wi-Fi LAN, lihat SSID/Password, dan tekan `Centre` di **Web URL** untuk **QR Code**. |

> Semua aksi penting (Hapus Film, Hapus Brand, Restore Builtin, Import LUT/Frame dari SD, Nyala/Mati/Ubah Mode Server) selalu menampilkan dialog konfirmasi **`Tidak | Ya`**. Pilih dengan `◄ / ►` lalu tekan `Centre` (`ENTER`).

---

## 3. Tutorial Custom LUT (`.cube` & `.xmp`)

1. Buat folder **`/LUTS/`** di root SD Card (sejajar dengan `DCIM`).
2. Salin file **`.cube`**, **`.cub`**, atau Adobe Lightroom **`.xmp`** ke dalam `/LUTS/`.
   - *(Opsional)* Untuk mengonversi `.xmp` menjadi `.cube` 33-point di komputer, jalankan:
     ```bash
     python3 tools/xmp_to_cube.py path/ke/preset.xmp
     ```
3. Di kamera, tekan **`Fn`** → buka tab **`MY LUTS`**.
4. Pilih baris **`Add from SD`** → tekan **`◄ / ►`** untuk *live preview* warna langsung di layar kamera (tanpa menulis ke memori SD maupun internal).
5. Tekan **`Centre` (`ENTER`)** → pilih **`Ya`** pada konfirmasi **`Simpan LUT?`**.
6. LUT sekarang tersimpan permanen di memori internal kamera (`saved_luts`), bisa dipilih lewat **`Saved LUT`**, dan **tidak hilang saat ganti/format MMC**.
7. Untuk menghapus LUT/film tersimpan: sorot baris **`Saved LUT`** (atau **`Delete Film`**) → tekan **`DEL (C4)`** atau **`Centre`** → pilih **`Ya`**.

---

## 4. Tutorial Custom Bingkai PNG (`FRAMES`)

AlphaSim **tidak memakai bingkai bawaan** — semua bingkai berasal dari file PNG custom kamu sendiri, dan **hanya bisa dipilih/diganti dari menu kamera** (tamu di webserver tidak bisa mengubah bingkai).

### Syarat Wajib File PNG
- **Format:** PNG asli (`PNG-24` / `PNG-32` RGBA) dengan **alpha channel transparan**. Jangan hanya me-rename `.jpg` menjadi `.png` karena kamera memvalidasi header PNG (`89 50 4E 47`).
- **Rasio & Resolusi ideal (Sony A7II horizontal):**
  - **Rasio 3:2** — direkomendasikan **`1800 × 1200 px`** (ringan & cepat lewat Wi-Fi kamera) atau **`3000 × 2000 px`** (tajam untuk unduhan *full-res*).
- **Ukuran file:** **Maksimal `4 MB`** per file (disarankan `200 KB – 1 MB`).
- **Jumlah:** Maksimal **`32` bingkai** tersimpan di memori internal kamera.
- **Penamaan:** Gunakan huruf/angka/underscore (contoh: `wedding_gold.png`, `studio_2026.png`). Hindari nama yang diawali titik (`.`).

### Langkah Import & Pemakaian
1. Salin file `.png` ke SD Card di folder **`/FRAMES/`** (atau **`/ALPHASIM/FRAMES/`**).
2. Di kamera, tekan **`Fn`** → buka tab **`FRAMES`**.
3. Pilih **`Add Frame SD`** → tekan **`◄ / ►`** untuk memilih file `.png`.
4. Tekan **`Centre` (`ENTER`)** → pilih **`Ya`** pada **`Simpan bingkai?`**.
5. File disalin ke memori internal kamera (`saved_frames`) dan langsung aktif. Karena tersimpan di internal, bingkai **aman saat ganti/format MMC**.
6. Untuk mengganti atau mematikan bingkai: gunakan baris **`Saved Frame`** (`◄ / ►` → `Off` atau nama bingkai lain).
7. Untuk menghapus bingkai: sorot **`Saved Frame`** atau **`Delete Frame`** → tekan **`DEL (C4)`** atau **`Centre`** → pilih **`Ya`**.

### Cara Kerja Auto Cutout Masking
- **Bingkai berlubang tertutup** (misalnya bingkai bunga/emas/polaroid yang bagian *dalam* maupun *luar*-nya transparan): galeri web dan unduhan Canvas otomatis mendeteksi lubang tengah bingkai menggunakan *flood-fill*. Foto otomatis diposisikan `object-fit: cover` **tepat di dalam lubang** dan **0 pixel bocor ke luar garis bingkai**.
- **Watermark / overlay sudut terbuka** (tanpa lubang tertutup): foto tampil penuh `100%` dan overlay PNG menempel di atasnya tanpa melar (`object-fit: contain`).

---

## 5. Tutorial Public Wi-Fi File Server & Galeri Tamu

1. Pastikan file bingkai (jika ingin dipakai) sudah dipilih di tab **`FRAMES` → `Saved Frame`**.
2. Buka **`Fn`** → tab **`SERVER`**.
3. Pilih **`Mode`**:
   - **`Hotspot (AP)`** — kamera memancarkan Wi-Fi sendiri (cocok di lapangan/event tanpa router).
   - **`Wi-Fi LAN`** — kamera bergabung ke jaringan Wi-Fi yang sudah ada.
4. Sorot baris **`File Server`** → tekan **`◄ / ►`** atau **`Centre`** → pilih **`Ya`** untuk menyalakan server.
5. Setelah status aktif, informasi **Wi-Fi SSID**, **Password**, dan **Web URL** tampil di tab `SERVER`.
6. Sorot **`Web URL`** → tekan **`Centre` (`ENTER`)** untuk menampilkan **QR Code** yang bisa langsung di-scan oleh HP tamu.
7. Tamu membuka URL di browser (galeri **matte black `AlphaSim`**):
   - Tab filter: `Semua` · `Foto` · `RAW` · `Video`.
   - Klik foto untuk *lightbox* layar penuh (`‹` / `›`, `Unduh`, `Tutup`).
   - Saat tamu menekan **`Unduh`** pada foto saat bingkai aktif, browser otomatis menggabungkan foto *full-res* + bingkai PNG custom menjadi file `framed_<nama>.jpg`.

> **Catatan keamanan & keterbatasan firmware Sony A7II:**
> - Server bersifat **100% read-only** — hanya melayani `JPG`, `ARW`, dan `MP4`. File `.cube`, `.xmp`, file sistem, serta PNG bingkai yang tidak sedang dipilih kamera diblokir (`403 Forbidden`), dan semua request tulis ditolak (`405 Method Not Allowed`).
> - Pada API internal `DirectManager` Sony A7II, prefix `DIRECT-xxxx:`, password hotspot, dan alamat IP ditentukan oleh firmware kamera.

---

## 6. Troubleshooting

| Masalah | Penyebab & Solusi |
| :--- | :--- |
| **`Bukan file PNG asli`** saat import bingkai | File bukan PNG sebenarnya (misalnya `.jpg` yang di-rename `.png`). Export ulang sebagai **PNG RGBA** asli dari Photoshop/Canva/Figma. |
| **`Ukuran PNG > 4 MB`** | Ukuran file melebihi batas 4 MB (mis. PNG 5000×3333 px mentah dari Vecteezy). Resize ke **`1800 × 1200 px`** lalu kompres di bawah `1 MB`. |
| **`None in /FRAMES/`** | Pastikan file `.png` berada di `/FRAMES/` atau `/ALPHASIM/FRAMES/` dan tidak diawali tanda titik (`.`). |
| **Layar HUD meredup otomatis** | Fitur *auto-dimming* aktif setelah 15 detik tanpa input untuk hemat baterai; tekan tombol apa saja untuk menyala normal. |
| **Server terasa berhenti saat jepret** | Fitur prioritas kamera (*PauseCheck*) sengaja menahan transfer sebentar saat kamera mengambil foto atau merekam video agar shutter tetap cepat. |
| **File diag / crash log** | Cek file `/ALPHASIM/LOG.TXT` di SD Card. |

