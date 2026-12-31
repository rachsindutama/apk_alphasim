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
| **Versi** | `1.18.16` (`versionCode 109`) |
| **APK Kamera** | [`app/AlphaSim.apk`](app/AlphaSim.apk) |
| **APK HP Android** | [`mobile/AlphaSimReceiver.apk`](mobile/AlphaSimReceiver.apk) *(v1.4.5: **AI Track smooth 60fps + sub-pixel**, continuous `AF-C` tanpa patah-patah, multi-scale & tahan DOF/bokeh tipis, Live View Video + `REC ●`, mode `AI Track / Spot AF`, Live View glitch-free double-buffer, Adaptive Icon full-bleed tanpa bg putih, custom lokasi simpan, Shutter/Timer)* |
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
- **Wi-Fi File Server *read-only*, Direct Transfer (JPG-only), & Live View terpisah** — lewat Hotspot (AP) atau Wi-Fi LAN, galeri tamu bersih di `/` (tanpa Live View), **Live View *on-demand* di link khusus `/live`**, *Auto-Sync & Instant Review Mirroring*, **QR 3 halaman** (`Wi-Fi`, `Galeri Tamu`, `Live View`), dan `Battery Guard`.
- **Skrip bantu `.xmp` → `.cube` & Watch Folder** — tersedia di [`tools/xmp_to_cube.py`](tools/xmp_to_cube.py) dan [`tools/alphasim_sync.py`](tools/alphasim_sync.py).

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
| `PRESETS1.xmp` | `PRESETS1.XMP` |
| `LUTS1.xmp` | `LUTS1.XMP` |
| `Bright Night.cube` | `BRIGHTNT.CUB` |
| `floral frame.png` | `FLORAL1.PNG` |

> Kalau penamaan ini tidak sesuai, maka nama file tetap bisa muncul di daftar menu tapi gagal dibuka saat di-preview atau di-import (`SD LUT file missing` / `No such file or directory`).

---

## Download & Install (Tanpa Build)

Kalau hanya ingin langsung pakai di kamera (tidak perlu build sendiri):

1. Unduh APK siap pakai:
   - Dari repo ini: [`app/AlphaSim.apk`](app/AlphaSim.apk)
   - Alternatif mirror: [Download AlphaSim.apk (Google Drive)](https://drive.google.com/file/d/1rLJBebkwjVg_shhvDtJTffzgRrgVVJgz/view?usp=sharing)
2. Sambungkan kamera Sony ke PC/Mac lewat kabel USB (mode **MTP**).
3. Install APK menggunakan **[Sony-PMCA-RE](https://github.com/ma1co/Sony-PMCA-RE)** (`pmca-gui` atau `pmca-console`):
   ```bash
   pmca-console install -f AlphaSim.apk
   ```
4. Setelah selesai, buka **AlphaSim** dari menu *Application List* di kamera.

---

## Build dari Source

Untuk developer yang ingin memodifikasi kode dan build APK sendiri (khusus macOS / Linux):

### Kebutuhan
- **JDK 8 atau lebih baru** (`javac` dan `keytool`).
- **Android SDK** dengan dua komponen berikut:
  - `platforms;android-10` *(Android 2.3.7 / API 10 — wajib untuk kamera Sony PMCA)*
  - `build-tools;36.0.0` *(`aapt`, `d8`, `zipalign`, `apksigner`)*
  ```bash
  sdkmanager "platforms;android-10" "build-tools;36.0.0"
  ```
- **`sony-stubs.jar`** — jar stub compile-only untuk API `com.sony.scalar` dari [OpenMemories-Framework](https://github.com/ma1co/OpenMemories-Framework) (hanya dipakai saat compile, tidak masuk ke dalam APK).

### Langkah Build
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

### Catatan Build
- Hasil build tersimpan di [`app/AlphaSim.apk`](app/AlphaSim.apk) dan otomatis ditandatangani dengan **v1 JAR signature** (syarat Android 2.3.7 di kamera Sony).
- File `app/debug.keystore` dibuat otomatis pada build pertama jika belum ada.
- Jika memakai versi `build-tools` selain `36.0.0`, sesuaikan baris `BT=` di [`app/build.sh`](app/build.sh).

---

## Riwayat Versi

Ringkasan lengkap seluruh rilis (detail teknis ada di [CHANGELOG.md](CHANGELOG.md)):

| Versi | `versionCode` | Tanggal | Ringkasan Perubahan |
| :--- | :---: | :---: | :--- |
| **`1.18.16`** | `109` | 2026-12-31 | **AI Focus Track halus (anti patah-patah)**: **kamera** mencoba geser `setFocusPoint` langsung tanpa `cancelAutoFocus()` saat `AF-C`/Movie AF berjalan (re-anchor hanya bila drift `>= 9%` & motor tidak sedang `afWorking`), cluster PDAF **`FLEX_SPOT L` (fallback `M`)**; **`AlphaSimReceiver v1.4.5`** menambah **reticle 60fps terinterpolasi eksponensial**, **sub-pixel peak refinement**, adaptive smoothing, dan lead-ahead lembut anti overshoot (`1.2×`, clamp `±5%`). |
| **`1.18.15`** | `108` | 2026-12-31 | **Fix AF AI Track lambat mengejar objek bergerak**: lepas kunci AF lama (`cancelAutoFocus()`) tepat sebelum `setFocusPoint` + re-trigger `autoFocus(null)` di foto saat objek bergeser `>= 3%` (dan aktifkan `FLEX_SPOT`/`SPOT` di mode video + upgrade `SPOT S → M` untuk cluster PDAF lebih cepat), ditambah **velocity lead-ahead (`2.5×`)** & cadence motor optimal (`220 ms` / `4.5%` XY, `450 ms` / `14%` Z) serta log error kamera di **`AlphaSimReceiver v1.4.4`**. |
| **`Receiver 1.4.3`** | `13` | 2026-12-31 | **Upgrade AI Focus Track tahan DOF tipis & gerak maju-mundur (sumbu Z)**: pelacakan **multi-scale (`0.55×–2.10×`)**, **tahan bokeh/defocus** (beralih ke bobot warna + luminansi saat ketajaman jatuh `< 40%`), template **anchor-guarded** (tidak drift ke background blur), **prediksi kecepatan** + radius cari melebar saat `AI CARI...`, reticle ikut membesar/mengecil + badge **`AI DOF...`**, dan steering XY/Z lebih responsif (`130 ms` / `2.5%`, Z-axis `>= 12%`). |
| **`1.18.14`** | `107` | 2026-12-31 | **Fix bug runtime hasil audit**: cegah crash `CalledFromWrongThreadException` saat AI Track lepas di **`AlphaSimReceiver v1.4.2`** (`sendCameraCancelFocus` langsung dari background thread, badge `AI LEPAS` tetap tampil), perbaiki state `AI CARI...` yang macet di `SubjectTracker` (`0.38–0.56` kini lepas setelah `35` frame), dan cegah AF pulsing di mode video pada `onRemoteTrackFocus` (`!movieMode`) + reset `aiTrackActive` saat Touch-AF manual di mode video. |
| **`1.18.13`** | `106` | 2026-12-31 | **Live View Video & Remote `REC ●`**: aktifkan Live View + Touch/AI Track AF saat **movie mode & perekaman aktif** (dengan `suspendQuick` aman saat `recorder.start()`/`stop()`), tambah endpoint **`/api/camera/record`** + header stream `X-Rec`, dan tambah tombol **`REC ●` / `STOP mm:ss`** di tab **`LIVE`** **`AlphaSimReceiver v1.4.1`**. |
| **`1.18.12`** | `105` | 2026-12-31 | **AI Focus Track (Real-time Hybrid Subject Tracking)**: tracker visual cepat di HP ([`SubjectTracker.java`](mobile/src/com/alphasim/receiver/SubjectTracker.java), *coarse-to-fine NCC + color similarity*, reticle double-bracket Sony) + route kamera baru **`/api/camera/track`** yang otomatis mengaktifkan **`AF-C` + `FLEX_SPOT`** dan mengarahkan titik AF mengikuti pergerakan objek secara kontinu, plus tombol **`Mode Fokus: AI Track / Spot AF`** di **`AlphaSimReceiver v1.4.0`**. |
| **`1.18.11`** | `104` | 2026-12-31 | **Fix Live View glitch/pixel robek & Touch-AF lari-lari**: ganti 3-slot ring tanpa lock dengan **double-buffer swap tersinkronisasi + copy ke `txBuf` privat** di dalam `frameLock` + validasi SOI/EOI, kunci kotak AF hijau di `(spotX, spotY)` saat manual `Flex Spot` (`FocusBoxView`), panggil `updateFocusBoxAreaInfos()` saat pindah mode, hentikan hunting `AF-C` `120 ms` setelah lock, dan tambah debounce tap `250 ms` di **`AlphaSimReceiver v1.3.5`**. |
| **`1.18.10`** | `103` | 2026-12-31 | **Fix akar masalah `LIVE • 1 fps` & zombie thread (dari screenshot `LOG`)**: hapus `PREVIEW_FRAME_MAX_NUM = 2` (yang menghentikan `CameraSequence` tiap 1–2 frame → jeda 2.4s), wajibkan `>= 5` frame kontinu sebelum mengunci profil (`650 ms` deteksi stall), izinkan 2 stream paralel di `/live/stream`, tambah `liveSessionGen` + force-close koneksi di **`AlphaSimReceiver v1.3.4`**, dan kembalikan Touch-AF ke native **`autoFocus(null)`** Sony (delay `40 ms` hanya jika sebelumnya `afLocked`). |
| **`1.18.9`** | `102` | 2026-12-31 | **Live View mulus anti patah-patah**: selalu panggil `getPreviewSequenceFrames(1)` (tidak lagi menunggu 2 frame), hapus `sleep` buatan setelah frame sukses, **3-slot zero-GC ring buffer** + **zero-copy raw socket write** di `/live/stream`, serta tombol **`320p Lancar` / `640p Tajam`** (`?q=fast|hd`) di **`AlphaSimReceiver v1.3.3`**. |
| **`1.18.8`** | `101` | 2026-12-31 | **Live View mulus (anti nyandet) & Fix `AF GAGAL`**: hapus throttle CPU `THREAD_PRIORITY_BACKGROUND` di thread Live View/HTTP, ganti scan EOI mundur ke parser marker JPEG maju (pangkas ukuran DMA), prioritaskan double-buffer `seq_vga30_2`, throttle `/file` saat Live View aktif, coalescing bitmap di HP, **fix race `STATUS_CLEAR` + pisah `setParameters` + backup `AutoFocusCallback` (`1800 ms`)**, serta log diagnostik FPS/KB/AF di **`AlphaSimReceiver v1.3.2`**. |
| **`1.18.7`** | `100` | 2026-12-31 | **Fix Live View macet setelah shutter** (`workingSeqProfileIdx` retry + `onShutterFinished(450ms)` cooldown + keepalive `touch()` + timeout stream `8s`), **route HTTP eksplisit & terpisah** (`/live/stream`, `/live/frame`, `/api/camera/shoot`, `/api/camera/focus`, `/api/camera/focus/cancel`, `/api/sync/feed`, `/api/gallery/list`, alias lama tetap aktif), **Fast Touch-to-Focus** (*single-IPC `FLEX_SPOT` + `autoFocus` langsung + reticle AF Sony + timing ms*), serta **`AlphaSimReceiver v1.3.1`** (**Adaptive Icon full-bleed** tanpa background putih di launcher Android 8–15). |
| **`1.18.6`** | `99` | 2026-12-31 | **Galeri Tamu `/` bersih total** (hapus `Auto-Preview`, `Auto-Simpan`, `Simpan Baru`, & `Live View`), **Live View tetap jalan saat shutter separuh (`S1`)**, tambah stream **zero-buffer `/live.mjpg`**, remote shutter **`/api/shoot`**, dan **`AlphaSimReceiver v1.2.0`** (logo resmi AlphaSim, 4 sub-tab `LIVE/SYNC/SETUP/LOG`, **custom lokasi simpan via SAF + sub-folder opsional**, toggle Auto-Save, remote Shutter + Timer `0/2/5/10s`). |
| **`1.18.5`** | `98` | 2026-12-31 | Pisahkan **Live View** dari HTML galeri tamu (`/` bersih tanpa Live View): kini Live View berada di link khusus **`http://<ip>:8080/live`** (halaman monitor layar penuh + toggle `Jeda`/`Bingkai`/`Layar Penuh`) dan ditambah slide QR khusus **`Live View`** di `QR & Info`. |
| **`1.18.4`** | `97` | 2026-12-31 | Hapus seluruh bundling `.ZIP` (simpan **murni `.JPG` langsung** ke HP/laptop) & perbaiki bug **`Battery Guard 0%`** yang menjeda `Auto-Simpan JPG` dan `Live View` saat pembacaan baterai kamera bernilai `0%` (default `Batt Guard` kini `Off`). |
| **`1.18.3`** | `96` | 2026-12-31 | Perbaikan inisialisasi **Wi-Fi Live View** untuk Sony PMCA/A7II: tangga opsi `CameraSequence` (`640×480 @ 30fps`, format `256` tanpa `15fps`/`JPEG_COMPRESS_MAX_SIZE`), `MemoryMapConfig` policy 1, pembacaan `ByteBuffer` `DeviceBuffer.read()`, reset retry saat buka ulang, fallback `setPreviewCallback`, dan log diagnostik lengkap tiap tier. |
| **`1.18.2`** | `95` | 2026-12-31 | Perbaikan blokir unduhan di Chrome/Firefox HP: hapus `fetch(HEAD)` sebelum unduh, tambah **1-klik `.ZIP` (STORE/tanpa kompresi + CRC32)** di browser untuk `Simpan Baru (N .ZIP)` & `Unduh Sesi (.ZIP)`, single-fetch Blob untuk `Auto-Simpan JPG`, dan catatan izin HP. |
| **`1.18.1`** | `94` | 2026-12-31 | Tambah **Wi-Fi Live View Mirroring *on-demand*** (`CameraLiveView.java`: `CameraSequence` JPEG / `JpegExporter` + fallback `YuvImage`, auto-stop idle 4 detik, auto-release DMA buffer, route `/live.jpg` & `/api/live/status`, panel Live View + Layar Penuh + overlay bingkai PNG di browser). |
| **`1.18.0`** | `93` | 2026-12-31 | AlphaSim Direct Transfer (JPG-only Auto-Sync + Instant Review Mirroring), strict pause/cooldown + single transfer slot + `206 Range` resume, tab `SERVER` 5 baris (`Auto Sync` & `Batt Guard`), Dual QR (`Wi-Fi` & `Web URL`), dan `tools/alphasim_sync.py`. |
| **`1.17.1`** | `93` | 2026-12-27 | *(Build perantara)* Antrean shutter `S2` berurutan (`pendingPhotoShot`) saat video masih `SAVING` / keluar mode movie — kemudian dirapikan kembali ke `1.17.0`. |
| **`1.17.0`** | `92` | 2026-12-27 | Perbaikan akurasi warna `.xmp`/`.cube` (*monotone cubic spline*, `<crs:Look>`, Camera Calibration, Color Grading, HSL, *photo-weighted* ALS, `DOMAIN_MIN`/`DOMAIN_MAX`), reset baseline ISP, video cepat masuk galeri (`AvindexStore`), dan perbaikan stabilitas (`MenuView`, `writingVideo`, `onPause`). |
| **`1.16.9`** | `92` | 2026-12-26 | *(Build perantara)* Rewrite awal `XmpParser` (model Lightroom), pembobotan adaptif `Decomposer`, dan dukungan tab/`DOMAIN_MIN`/`DOMAIN_MAX` di `Cube` (kemudian dikonsolidasikan di `1.17.0`). |
| **`1.16.8`** | `91` | 2026-12-26 | Ganti nama tampilan aplikasi, judul web gallery, dan file APK menjadi **`AlphaSim`** (`app/AlphaSim.apk`). |
| **`1.16.7`** | `90` | 2026-12-26 | Preview `Add from SD` instan (cache 0 ms tanpa debounce, debounce file baru `100 ms`, cache `48` entri). |
| **`1.16.6`** | `89` | 2026-12-26 | Menu `Fn` diganti ke single-View `Canvas` (`MenuView.java`) yang jauh lebih ringan; sembunyikan `camModeRail` saat menu terbuka. |
| **`1.16.5`** | `88` | 2026-12-25 | Perbaikan logika tab `FILM`/`MY LUTS`, preview LUT lebih cepat, pembacaan SSID/password/IP Wi-Fi, dan dialog konfirmasi `Tidak \| Ya` / QR lebih ringan. |
| **`1.16.4`** | `87` | 2026-12-25 | Ganti nama tampilan dan APK menjadi `alphasim` / `app/alphasim.apk`. |
| **`1.16.3`** | `86` | 2026-12-25 | Perbaikan konflik nyala/mati Wi-Fi Hotspot Direct dan tunggu status Wi-Fi/Direct sebelum `startGo()`. |
| **`1.16.2`** | `85` | 2026-12-25 | Optimasi performa: hapus `shadowRadius`, tunda init Wi-Fi sampai tab `SERVER` dibuka, batasi scan SD, dan kurangi repaint. |
| **`1.16.1`** | `84` | 2026-12-25 | Rebrand internal ke `AlphaSim` (`AlphaSimActivity`, `AlphaSimTheme`, prefs `alphasim`, folder `ALPHASIM/`), dokumentasi awal, dan sertakan APK di repo. |
| **`1.16.0`** | `83` | 2026-12-25 | Ganti package dari `com.filmsim.app` ke `com.alphasim.app` dan logo baru `app/logo_alphasim.svg`. |
| **`1.15.6`** | `82` | 2026-12-25 | Logo SVG transparan baru dan ikon multi-ukuran (`96`, `144`, `192 px`). |
| **`1.15.5`** | `81` | 2026-12-25 | Auto cutout masking (*flood-fill*) lubang tengah bingkai PNG di galeri web & hasil unduhan. |
| **`1.15.4`** | `80` | 2026-12-25 | Jaga rasio asli bingkai PNG agar tidak melar dan rapikan ukuran preview lightbox. |
| **`1.15.3`** | `79` | 2026-12-25 | Tambah tab khusus `FRAMES` dengan penyimpanan internal kamera (`InternalFrames.java`, validasi PNG, batas `4 MB` / `32` file). |
| **`1.15.2`** | `78` | 2026-12-25 | Hapus semua bingkai bawaan; bingkai hanya dari PNG custom dan dikontrol hanya dari kamera. |
| **`1.14.x`** | — | — | Tambah tab `SERVER` (Wi-Fi File Server *read-only*, Hotspot/LAN, galeri web, QR Web URL), konfirmasi `Tidak \| Ya`, hapus *Light leak*/*Darkroom*, dan scroll galeri *infinite loop*. |
| **`1.13.x` & Sebelumnya** | — | — | Desain ulang HUD 640×480 (baterai `%`, *framing guide*, redup otomatis 15 detik), baca `.xmp` dari `/LUTS/`, kontrol dial baru, Lock-on AF & shutter responsif, serta `tools/xmp_to_cube.py`. |

---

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
