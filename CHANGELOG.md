# Changelog — alphasim

Semua perubahan penting pada proyek **alphasim** (`com.alphasim.app`) dicatat di sini.

---

## [1.17.1] — `versionCode 93` (2026-12-27)
- **Antrean Shutter Berurutan (`pendingPhotoShot`) di `AlphaSimActivity.java`:**
  - Saat shutter `S2` ditekan ketika video masih proses `SAVING` (`writingVideo`) atau transisi keluar mode movie, kamera **tidak lagi membuang jepretan** — perintah diantrekan secara berurutan: *simpan video selesai → pindah mode foto → otomatis langsung jepret*.

## [1.17.0] — `versionCode 92` (2026-12-27)
- **Akurasi Warna `.xmp` & `.cube` LUT (`XmpParser.java`, `Decomposer.java`, `Cube.java`, `CustomLuts.java`):**
  - Rewrite **`XmpParser.java`** memakai pipeline warna Lightroom lengkap: *linear-light* Exposure/WB (dengan proteksi `WhiteBalance="As Shot"` agar Kelvin foto asli tidak merusak warna), Whites/Blacks/Highlights/Shadows, S-curve Contrast, kurva *Parametric* & *Fritsch-Carlson monotone cubic Hermite spline*, Camera Calibration, 8-band HSL / Grayscale Mixer, Vibrance/Saturation, dan Color Grading / Split Toning. Dievaluasi ke grid 3D (`17³` import / `12³` preview) lalu difit ke Sony ISP lewat `Decomposer`.
  - Pulihkan **`Decomposer` *photo-weighted*** (prioritas netral, kulit, langit, dan daun + *anchor* sumbu netral `sat < 0.06` sebesar `2.5×`) dan *clamp* aman matriks/gamma.
  - Perbaiki **`Cube.java`**: hapus komentar inline `#`, dukung delimiter tab (`LUT_3D_SIZE\t33`), baca `DOMAIN_MIN`/`DOMAIN_MAX`, subsampling merata untuk LUT `64³`/`65³`, dan *clamp* `[0, 1]`.
  - Hapus penggunaan ulang `.BIN` lama dari SD `LUTCACHE` di **`CustomLuts.java`** agar cache lama tidak meracuni import/preview dan SD tetap 100% *read-only*.
  - Tambahkan **`applyNeutralIspBase()`** (`PICTURE_EFFECT_OFF`, `COLOR_MODE_STANDARD`, `contrast=0`, `saturation=0`) di `startShooting()` dan setelah `applyModeDial()` agar Creative Style / Picture Effect kamera tidak menimpa warna LUT/XMP.
- **Perbaikan Delay Video Masuk Galeri & Bug Recorder (`AlphaSimActivity.java`, `CameraFileServer.java`):**
  - Kembali ke mode foto seketika saat `onStreamWriteListener.onCompleted()` selesai (tidak lagi menunggu polling 500ms) dengan *grace* singkat 500ms & batas aman 15s (bukan 30s).
  - Panggil `AvindexStore.Files.waitAndUpdateDatabase(...)` + `AvindexStore.loadMedia(...)` (`MP4`/`AVCHD`/`XAVC`) di background setelah rekaman selesai agar video langsung terindeks di galeri native.
  - Percepat refresh foto di `onShutter` (`3000ms → 1200ms` + invalidasi cache server di `1000ms`), turunkan `LIST_CACHE_MS` ke `1500ms`, dan tambahkan *silent auto-refresh* tiap `5s` di web gallery (hanya redraw saat daftar berubah).
- **Perbaikan Bug Lainnya (`AlphaSimActivity.java`):**
  - Cegah tombol shutter `S2` mengganggu proses `writingVideo` (menghindari file video korup).
  - Reset state `writingVideo`/`startWhenReady`/`pendingReturnToPhoto` dan kembali ke mode foto otomatis saat `MediaRecorder.OnErrorListener` terjadi.
  - Commit pilihan film/LUT tertunda & batalkan preview SD di `onPause()`.

## [1.16.8] — `versionCode 91` (2026-12-26)
- Mengubah nama tampilan aplikasi, judul web gallery, dan file APK menjadi **`AlphaSim`** (`app/AlphaSim.apk`). Package `com.alphasim.app`, preferences `alphasim`, dan folder SD `ALPHASIM/` tetap sama agar data kamera tetap aman saat upgrade.

## [1.16.7] — `versionCode 90` (2026-12-26)
- **Preview `Add from SD` Instan (`AlphaSimActivity.java`):**
  - Cek `sdPreviewCache` langsung di `scheduleSdPreview()` (**0 ms**, tanpa menunggu debounce) saat LUT/XMP sudah pernah dibuka.
  - Percepat debounce file baru dari `240 ms` → `100 ms` dan naikkan batas `sdPreviewCache` dari `24` → `48` entri.

## [1.16.6] — `versionCode 89` (2026-12-26)
- **Rombak Menu `Fn` ke Single-View Canvas (`MenuView.java`):**
  - Mengganti seluruh `45+` nested View XML (`LinearLayout`, `layout_weight`, `GradientDrawable` rounded-corner) di `main.xml` (`1034 → 555` baris) dengan **1 custom View** yang menggambar langsung lewat `drawRect()` dan `drawText()`.
  - Warna panel solid/opaque ala menu native Sony (tanpa *alpha blending* software Skia), memakai font bawaan sistem (`Typeface.DEFAULT_BOLD`, bebas rasterisasi FreeType custom TTF & mendukung penuh simbol `★`, `◆`, `♥`, `‹`, `›`, `◀`, `▶`), **0 `requestLayout()`**, dan **0 alokasi** saat menggambar ulang.
  - Menyembunyikan `camModeRail` (4 pill rounded di sisi kiri) selama menu terbuka agar `FullRedrawLayout` tidak ikut menggambar ulang pill tersebut di setiap navigasi.
  - `updateState()` hanya memanggil `invalidate()` saat isi atau seleksi benar-benar berubah.

## [1.16.5] — `versionCode 88` (2026-12-25)
- **Perbaikan Logika Menu `FILM` & `MY LUTS` (`AlphaSimActivity.java`):**
  - Sinkronisasi kursor `FILM` ↔ `MY LUTS` saat pindah tab, pilih `Saved LUT`, `toggleFavourite()`, dan setelah import/hapus.
  - Commit otomatis pilihan tertunda (`commitPendingMenuFilm` / `commitPendingLutPick`) sebelum pindah baris/tab, tutup menu, `Enter`, atau `DEL (C4)` sehingga tidak ada film/LUT yang salah target atau batal diterapkan.
  - Hitung favorit aktif dengan akurat (`activeFavouriteCount()`) agar brand `Favourites` muncul/hilang tanpa menggeser kursor brand.
  - Di tab `MY LUTS`, baris `Delete LUT` dan `Delete All LUTs` sekarang selalu menargetkan custom LUT (tidak pernah tidak sengaja menghapus film bawaan Kodak/Fuji).
  - Jaga kartu SD tetap *read-only* saat `Import ALL SD` (`writeSdCache = false`) dan dukung folder fallback `/ALPHASIM/LUTS/`.
- **Optimasi Preview LUT / Preset (`Decomposer.java`, `CustomLuts.java`, `AlphaSimActivity.java`):**
  - Dekomposisi preview cepat & dapat dibatalkan (`decomposeFast`, `12³ / 10 iterasi` + abort via `AtomicInteger`) dan dekomposisi import dipercepat (`18³ / 20 iterasi`).
  - Worker preview serial tunggal (maks 1 decode aktif, *debounce* `240 ms`) agar tidak ada tumpukan thread CPU di Sony A7II.
  - Naikkan kapasitas `lookCache` dari `16` ke `48` entri.
- **Perbaikan Wi-Fi SSID, Password, & Web URL (`CameraWifiHelper.java`):**
  - Hapus *fallback* IP buta dari interface non-Wi-Fi (`usb0`/`eth0`/`ipc0`/`169.254.*`) yang sebelumnya membuat Hotspot keluar terlalu cepat dengan `ssid="-"`, `password="-"`, dan URL tidak bisa dibuka.
  - Perkuat pembacaan SSID/PSK dari `getCurrentConfiguration()`, seluruh `getConfigurations()` (terbaru dulu), `getMyDevice()`, dan `wifiSetting` (`SSID`), serta bersihkan nilai quote/`<unknown ssid>`/`0x`.
  - Filter ketat interface Wi-Fi (`p2p*`, `wlan*`, `wl*`, `ap*`), catat log `ifaces:`, dan fallback ke `192.168.122.1` **hanya** setelah `GROUP_CREATE_SUCCESS_ACTION` diterima.
- **Dialog Konfirmasi `Tidak | Ya` Tanpa Lag (`main.xml`, `AlphaSimActivity.java`):**
  - Hapus *scrim* transparan layar penuh `#66000000` pada `confirmOverlay` dan `qrOverlay`, serta ganti `root.invalidate()` menjadi `confirmOverlay.invalidate()`.

## [1.16.4] — `versionCode 87` (2026-12-25)
- Mengubah nama aplikasi, judul web gallery, dan file APK dari `ALPHASIM` menjadi huruf kecil **`alphasim`** (`app/alphasim.apk`). Folder SD Card `ALPHASIM/` tetap kompatibel.

## [1.16.3] — `versionCode 86` (2026-12-25)
- **Perbaikan Hotspot Wi-Fi Direct Sony A7II (`CameraWifiHelper.java`):**
  - Menghilangkan *race condition* fatal antara thread `wifi-stop` dan `wifi-hotspot-start` (sebelumnya `stopInternal()` mematikan Wi-Fi bersamaan saat `startHotspot()` menyalakannya). Semua operasi Wi-Fi kini diserialisasi lewat `wifiLock`.
  - Mengganti `sleep` buta (`600ms`/`700ms`) dengan *state-machine wait* yang benar-benar menunggu `WIFI_STATE_ENABLED` dan `DIRECT_STATE_ENABLED`.
  - Menambahkan fallback rantai `startGo(...)`: memakai profil saved `networkId` terlebih dahulu → `PERSISTENT_GO` (`-2`) → `TEMPORARY_GO` (`-1`).
  - Memprioritaskan IP dari interface `DirectConfiguration.getIfName()`, menambahkan izin `CHANGE_NETWORK_STATE`, dan menampilkan error `DirectError` / cek *Airplane Mode* dengan jelas.

## [1.16.2] — `versionCode 85` (2026-12-25)
- **Optimasi Performa Besar untuk Sony A7II (Android 2.3.7 / API 10):**
  - Menghapus seluruh `38` blur `android:shadowRadius` di [`app/res/layout/main.xml`](app/res/layout/main.xml) yang membebani rendering software Skia di setiap *full redraw*.
  - Lazy-init `CameraWifiHelper` (baru diinisialisasi saat tab `SERVER` digunakan, bukan saat aplikasi dibuka).
  - Menghilangkan pembacaan duplikat `internalLuts.loadSaved()` saat startup (`onCreate` + `onResume`).
  - Memangkas scan SD Card berulang saat tekan `Fn`: `MY LUTS` dan `FRAMES` hanya di-scan saat tab dibuka dengan *throttle* 5 detik.
  - Mengoptimalkan `refreshMenu()` agar hanya menghitung nilai baris pada tab aktif + *cache* teks/warna/visibilitas (nol `setBackgroundColor`/`setText`/`requestLayout` redundan per klik tombol).
  - Memangkas repaint ganda di `repaintSoon()` & `refreshConfirmDialog()`, dan melonggarkan interval *idle poll* dari `2500 ms` ke `4000 ms`.

## [1.16.1] — `versionCode 84` (2026-12-25)
- **Rebrand penuh ke `alphasim`:**
  - Rename `FilmSimActivity.java` → `AlphaSimActivity.java`.
  - Rename tema `FilmSimTheme` → `AlphaSimTheme`.
  - Ganti nama `SharedPreferences` dari `"filmsim"` → `"alphasim"`.
  - Ganti path folder SD dari `FILMSIM/` → `ALPHASIM/` (`ALPHASIM/DEV`, `ALPHASIM/FRAMES`, `ALPHASIM/LUTCACHE`, `ALPHASIM/SHOTS.TXT`, `ALPHASIM/LOG.TXT`).
  - Perbarui `build.sh` (`CN=alphasim Debug`).
- **APK & Dokumentasi di GitHub:**
  - Menyertakan prebuilt [`app/alphasim.apk`](app/alphasim.apk) langsung di repository.
  - Menambahkan dokumentasi lengkap: [`README.md`](README.md), [`docs/TUTORIAL.md`](docs/TUTORIAL.md), dan [`CHANGELOG.md`](CHANGELOG.md).

## [1.16.0] — `versionCode 83` (2026-12-25)
- Ganti nama aplikasi, package Android, judul web gallery, dan nama file APK menjadi **`alphasim`**:
  - `package="com.alphasim.app"` (memindahkan 19 file Java dari `com.filmsim.app` ke `com.alphasim.app`).
  - `app_name="alphasim"`.
  - Output APK: `app/alphasim.apk`.
  - Rename SVG logo menjadi `app/logo_alphasim.svg`.

## [1.15.6] — `versionCode 82` (2026-12-25)
- **Logo Vektor Baru:** membuat ulang logo aplikasi sebagai SVG vektor murni ([`app/logo_alphasim.svg`](app/logo_alphasim.svg)) dengan latar transparan (`alpha = 0`).
- Merender ikon aplikasi anti-aliased multi-density (*multi-step bicubic downscale*) untuk `drawable-xhdpi` (`192×192`), `drawable-hdpi` (`144×144`), `drawable-mdpi` (`96×96`), dan `drawable` (`96×96`).

## [1.15.5] — `versionCode 81` (2026-12-25)
- **Auto Cutout Masking (`analyzeFrameImg`):** galeri web dan ekspor Canvas `framed_<nama>.jpg` otomatis memindai lubang dalam bingkai PNG custom memakai *flood-fill*.
- Foto otomatis masuk tepat di dalam lubang bingkai (termasuk bingkai bunga/Vecteezy dengan tepi luar transparan) dengan **0 pixel bocor ke luar garis bingkai**.

## [1.15.4] — `versionCode 80` (2026-12-25)
- Menjaga rasio asli PNG custom (`object-fit: contain` untuk overlay, `object-fit: cover` + *center-crop* Canvas saat unduh) agar bingkai tidak melar/gepeng.
- Memperbesar ukuran preview lightbox agar proporsional penuh terhadap layar.

## [1.15.3] — `versionCode 79` (2026-12-25)
- **Tab Khusus `FRAMES` (Menu 7 Tab):** menambahkan tab `FRAMES` sejajar dengan `MY LUTS` (`Saved Frame`, `Add Frame SD`, `Delete Frame`).
- **Penyimpanan Internal (`InternalFrames.java`):** bingkai PNG custom disalin dari SD Card (`/FRAMES/` atau `/ALPHASIM/FRAMES/`) ke `getFilesDir()/saved_frames` agar tahan ganti/format MMC.
- Validasi magic header PNG asli, sanitasi nama file, batas maks `4 MB` / `32` bingkai, dan konfirmasi **`Tidak | Ya`** untuk import & hapus.

## [1.15.2] — `versionCode 78` (2026-12-25)
- Menghapus seluruh bingkai bawaan; bingkai dikhususkan **hanya untuk PNG custom**.
- Mengunci pengaturan bingkai **hanya di menu kamera** (menghapus semua tombol, pilihan, upload, input teks/warna dari webserver tamu).
- `GET /api/config` hanya mengirim bingkai aktif kamera; `GET /frame` mengembalikan `403` jika bingkai `Off` atau bukan bingkai aktif.

## [1.14.x] — Public Wi-Fi File Server, QR Code & Penyederhanaan UI
- **Public Read-Only Wi-Fi File Server (`CameraFileServer.java` & `CameraWifiHelper.java`):**
  - Tab khusus **`SERVER`** mendukung `Hotspot (AP)` dan `Wi-Fi LAN`.
  - Arsitektur ringan: pool 3 worker, bounded socket queue, buffer 32 KB *reusable*, `TCP_NODELAY`, ekstraksi thumbnail EXIF *zero-decode*, LRU `thumbCache` (64 entri), `ETag`/`304`, dan `PauseCheck` agar pemotretan tetap diprioritaskan.
  - Keamanan *read-only*: ekstensi non-media (`.cube`/`.xmp`/sistem) diblokir `403`, method non-GET/HEAD ditolak `405`.
- **QR Code Web URL (`QrCode.java`):** encoder ISO/IEC 18004 pure-Java (Byte mode, ECC M, V1–V6) khusus baris `Web URL`.
- **Galeri Tamu Matte Black (`#0a0a0a`):** tampilan editorial bersih dengan tab `Semua | Foto | RAW | Video`, tile `3:2`, dan *lightbox* `#000` dengan navigasi `‹`/`›`.
- **Modal Konfirmasi `Tidak | Ya` Minimalis:** wajib untuk semua aksi sensitif (hapus film/brand, restore, import SD, nyala/mati/ubah server).
- **Optimasi Playback:** menghapus *Light leak*, shortcut `up/down: film`, dan *Darkroom* playback yang berat; mengganti scroll galeri & dial menjadi *infinite loop*.

## [1.13.x] & Sebelumnya — HUD 640×480, Custom LUT/XMP, & Lock-on AF
- Redesain **Minimal EVF HUD 640×480** khusus Sony A7II dengan persentase baterai (`%`), kontras tinggi, *Framing Guides* (`3×3`, `16:9`, `4:5`, `2.35:1`), dan *auto-dimming* 15 detik.
- **Dukungan `.xmp` ringan (`XmpParser.java`)** berdampingan dengan `.cube` menggunakan `XmlPullParser`, interpolasi linear ringan, dan *in-memory cache*.
- **Penyimpanan LUT Internal (`InternalLuts.java`):** simpan preset custom dari SD `/LUTS/` ke internal kamera (`saved_luts`) dengan *live preview* sebelum import.
- **Kontrol Dial-First:** Roda Atas 1 = Shutter, Roda Atas 2 = Diafragma, Roda Belakang = ISO.
- **Lock-on AF & Shutter Cepat:** tracking objek 3-tier + optimasi agar shutter langsung jepret saat fokus tercapai (minim *focus breathing*).
- **Skrip Pendamping:** [`tools/xmp_to_cube.py`](tools/xmp_to_cube.py) untuk mengonversi preset `.xmp` Lightroom ke `.cube` 33-point.

