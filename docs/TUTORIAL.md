# Tutorial AlphaSim (Sony PMCA / A7II)

---

## 1. Kamera & Cara Install

- **Paling cocok (2 roda atas + tombol lengkap):** `A7`, `A7R`, `A7S`, **`A7II`** *(diuji langsung)*, `A7RII`, `A7SII`.
- **Kompatibel PMCA (jumlah roda / tombol `C` berbeda):** `A6000`, `A6300`, `A6500`, `A5100`, `RX100 III / IV / V`, `RX10 II / III`.
- **Tidak didukung:** kamera tanpa PMCA (`A7III` ke atas, `A6400`/`A6600`/`A6700`, `ZV-E10`, `FX30`, dll.).

1. Unduh [`app/AlphaSim.apk`](../app/AlphaSim.apk).
2. Install ke kamera lewat **PMCA-RE** (`pmca-console install -f AlphaSim.apk`) atau **PMCA-GUI** lewat USB.
3. Buka **AlphaSim** dari menu *Application List* kamera.

> Kalau sebelumnya pakai versi lama (`FilmSim`), AlphaSim terpasang sebagai aplikasi terpisah karena nama paketnya berbeda (`com.alphasim.app`). Setelah dipastikan normal, aplikasi lama bisa dihapus. File di `/LUTS/` dan `/FRAMES/` tetap terbaca.

---

## 2. 7 Tab Menu (`Fn`)

Tekan **`Fn`** untuk membuka menu. Pakai **Roda Atas 1 / 2** atau **`◄ / ►`** di bar tab untuk pindah tab, **`▲ / ▼`** untuk pilih baris, dan **`◄ / ►`** atau **Roda Belakang** untuk ubah nilai.

| Tab | Isi | Keterangan |
| :--- | :--- | :--- |
| **`FILM`** | Brand, Film, Strength, Favourite, Favs filter | Pilih film bawaan, atur kekuatan 0–100%, tandai favorit (`C2`), dan filter favorit untuk roda belakang. |
| **`MY LUTS`** | Saved LUT, Add from SD, Delete LUT, Delete All LUTs, Restore Builtin | Preview & simpan `.cube`/`.xmp` dari SD ke internal kamera, hapus LUT, atau kembalikan film bawaan yang terhapus. |
| **`CAMERA`** | Drive mode, Focus mode, Focus area, Lock-on AF, Metering | Atur mode jepret, AF/MF, area fokus (Flexible Spot S/M/L), Lock-on AF, dan metering. |
| **`COLOR`** | WB, Kelvin, D-Range, Framing guide | White balance, suhu Kelvin, DRO, dan garis bantu komposisi (`3x3`, `16:9`, `4:5`, `2.35:1`). |
| **`EFFECTS`** | Halation, Grain, Copy size, RAW format | Efek halation & grain di salinan foto (`ALPHASIM/DEV/`), ukuran salinan, dan format RAW. |
| **`FRAMES`** | Saved Frame, Add Frame SD, Delete Frame | Tambah, pilih, atau hapus bingkai PNG custom di memori internal kamera. |
| **`SERVER`** | File Server, Mode, Wi-Fi SSID, Password, Web URL | Nyalakan/matikan file server (Hotspot AP / Wi-Fi LAN), lihat info Wi-Fi, dan buka QR code URL. |

Aksi penting seperti hapus, pulihkan film, import dari SD, dan nyalakan/matikan server akan memunculkan konfirmasi **`Tidak | Ya`**. Pilih dengan `◄ / ►`, lalu tekan **`Centre` (`ENTER`)**.

---

## 3. Cara Tambah & Hapus Custom LUT (`.cube` / `.xmp`)

1. Taruh file **`.CUB`** (ubah dari `.cube`) atau **`.XMP`** di folder **`/LUTS/`** (atau `/ALPHASIM/LUTS/`) pada SD Card dengan format **8.3 HURUF KAPITAL**:
   - Nama maksimal **8 karakter** (`A–Z`, `0–9`, `_`), tanpa spasi, tanpa `-`, dan seluruh nama + ekstensi **wajib huruf kapital**.

   | Nama Lama (Gagal) | Nama yang Benar (8.3 Kapital) |
   | :--- | :--- |
   | `ILMN1.xmp` | `ILMN1.XMP` |
   | `MASAVISUAL1.xmp` | `MASAVIS1.XMP` |
   | `Bright Night.cube` | `BRIGHTNT.CUB` |

   - Di macOS (ExFAT), jika hanya mengubah huruf kecil ke kapital (mis. `.xmp` → `.XMP`), lakukan rename 2 tahap lewat nama sementara agar nama kapital benar-benar tersimpan di kartu SD.
   - Kalau mau ubah `.xmp` jadi `.cube` di komputer terlebih dulu:
     ```bash
     python3 tools/xmp_to_cube.py path/ke/preset.xmp
     ```
2. Buka **`Fn`** → tab **`MY LUTS`**.
3. Sorot **`Add from SD`** → tekan **`◄ / ►`** untuk lihat preview warna di layar kamera.
4. Tekan **`Centre` (`ENTER`)** → pilih **`Ya`** untuk menyimpan ke memori internal kamera.
5. LUT yang sudah disimpan bisa dipilih dari **`Saved LUT`** dan tidak hilang saat ganti kartu SD.
6. Untuk menghapus satu LUT: sorot **`Saved LUT`** atau **`Delete LUT`** → tekan **`DEL (C4)`** / **`Centre`** → pilih **`Ya`**. Untuk hapus semua LUT custom: pilih **`Delete All LUTs`**.

> Jika kamu upgrade dari versi sebelum `1.17.0`, import ulang `.xmp`/`.cube` lama lewat **`Add from SD`** supaya memakai perhitungan warna yang baru.

---

## 4. Cara Pakai Bingkai PNG (`FRAMES`)

Pengaturan bingkai hanya ada di menu kamera (tamu lewat web tidak bisa mengganti bingkai).

### Syarat File PNG
- File **PNG asli** dengan latar transparan (bukan `.jpg` yang di-rename jadi `.png`).
- Disarankan rasio **3:2** (`1800×1200 px` agar cepat di Wi-Fi, atau `3000×2000 px`).
- Ukuran maksimal **4 MB** per file, maksimal **32 file** tersimpan.
- Nama file di SD Card wajib **8.3 HURUF KAPITAL** (maksimal 8 karakter `A–Z`/`0–9`/`_` + `.PNG`, tanpa spasi/`-`/huruf kecil, contoh: `FLORAL1.PNG`).
- Hindari nama file yang diawali tanda titik (`.`).

### Langkah Pakai
1. Taruh file `.png` di **`/FRAMES/`** atau **`/ALPHASIM/FRAMES/`** pada SD Card.
2. Buka **`Fn`** → tab **`FRAMES`**.
3. Pilih **`Add Frame SD`** → geser **`◄ / ►`** untuk pilih file → tekan **`Centre`** → pilih **`Ya`**.
4. Ganti atau matikan bingkai lewat baris **`Saved Frame`** (`Off` atau nama bingkai).
5. Hapus bingkai lewat **`Saved Frame`** atau **`Delete Frame`** (`DEL (C4)` / `Centre` → `Ya`).

Jika bingkai memiliki lubang transparan di tengah, foto di galeri web dan hasil unduhan akan otomatis dipaskan ke dalam lubang tersebut.

---

## 5. Cara Pakai Wi-Fi File Server (`SERVER`)

1. Kalau mau pakai bingkai, pilih dulu di tab **`FRAMES` → `Saved Frame`**.
2. Buka **`Fn`** → tab **`SERVER`**.
3. Pilih **`Mode`**:
   - **`Hotspot (AP)`** — kamera membuat Wi-Fi sendiri.
   - **`Wi-Fi LAN`** — kamera ikut Wi-Fi yang sudah tersimpan di menu Sony.
4. Sorot **`File Server`** → tekan **`◄ / ►`** atau **`Centre`** → pilih **`Ya`**.
5. Setelah aktif, **Wi-Fi SSID**, **Password**, dan **Web URL** tampil di tab `SERVER`.
6. Sorot **`Web URL`** lalu tekan **`Centre`** untuk menampilkan **QR Code** yang bisa di-scan dari HP.
7. Tamu bisa melihat dan mengunduh foto (`JPG`), `RAW` (`ARW`), dan video (`MP4`). Jika bingkai sedang aktif, tombol **`Unduh`** otomatis menggabungkan foto dengan bingkai.

> Server ini hanya baca (*read-only*). File `.cube`, `.xmp`, dan file sistem tidak bisa diakses dari web. Pada mode Hotspot, nama SSID, password, dan IP mengikuti pengaturan sistem kamera Sony.

---

## 6. Masalah Umum

| Masalah | Solusi |
| :--- | :--- |
| **`SD LUT file missing` / `No such file or directory`** | Driver ExFAT kamera Sony menolak nama file di luar format **8.3 HURUF KAPITAL** (lebih dari 8 huruf, ada spasi/`-`, atau ekstensi huruf kecil `.xmp`/`.cube`/`.png`). Rename jadi maksimal 8 huruf kapital + `.XMP`/`.CUB`/`.PNG` (di macOS, gunakan rename 2 tahap lewat nama sementara jika hanya mengubah huruf besar/kecil). |
| **`Bukan file PNG asli`** | File bukan PNG sebenarnya. Export ulang sebagai PNG transparan asli. |
| **`Ukuran PNG > 4 MB`** | Kecilkan resolusi (mis. `1800×1200 px`) agar ukuran file di bawah 4 MB. |
| **`None in /FRAMES/`** | Cek lokasi file di `/FRAMES/` atau `/ALPHASIM/FRAMES/` dan pastikan tidak diawali titik (`.`). |
| **Layar meredup sendiri** | Normal setelah 15 detik tidak ada tombol ditekan. Tekan tombol apa saja untuk menyalakan kembali. |
| **Cek error / log** | Lihat file `/ALPHASIM/LOG.TXT` di SD Card. |
