# Changelog — AlphaSim

Catatan perubahan **AlphaSim** (`com.alphasim.app`).

---

## [1.17.0] — `versionCode 92` (2026-12-27)
- Perbaikan akurasi warna `.xmp` dan `.cube` (`XmpParser`, `Decomposer`, `Cube`, `CustomLuts`):
  - Perbaikan interpolasi kurva (pakai *monotone cubic spline*), dukungan `<crs:Look>`, Camera Calibration, Color Grading/Split Toning, Parametric curve, GrayMixer, dan `DOMAIN_MIN`/`DOMAIN_MAX` pada `.cube`.
  - Perbaikan *fitting* warna ke kamera (*photo-weighted*) supaya warna netral dan kulit tetap akurat.
  - Reset otomatis `PictureEffect` (`off`) dan `ColorMode` (`standard`) saat kamera dibuka.
  - Import/preview `.cube` tidak lagi memakai cache `.BIN` lama.
- Perbaikan delay video masuk galeri: langsung kembali ke mode foto setelah penulisan selesai dan sinkronisasi database `AvindexStore`, serta cache daftar file web server dipercepat ke `1.5` detik.
- Perbaikan bug lain: cegah `S2`/`PLAY` saat video masih ditulis, rapikan penulisan log burst, simpan pilihan menu tertunda saat `onPause()`, matikan `bypassLook` saat ganti film/preview, dan perbaiki clipping teks awal di `MenuView`.

## [1.16.8] — `versionCode 91` (2026-12-26)
- Ganti nama tampilan aplikasi, judul web gallery, dan file APK menjadi **`AlphaSim`** (`app/AlphaSim.apk`). Package dan folder SD tetap sama.

## [1.16.7] — `versionCode 90` (2026-12-26)
- Percepat preview `Add from SD`: cache langsung tampil tanpa tunggu debounce, debounce file baru `100 ms`, dan cache diperbesar ke `48` entri.

## [1.16.6] — `versionCode 89` (2026-12-26)
- Menu `Fn` diganti dari susunan XML berat menjadi 1 custom View `Canvas` (`MenuView.java`) dengan warna solid dan font sistem agar jauh lebih ringan di kamera.
- Sembunyikan panel mode kiri (`camModeRail`) saat menu terbuka.

## [1.16.5] — `versionCode 88` (2026-12-25)
- Perbaikan logika tab `FILM` dan `MY LUTS`: sinkronisasi kursor antar tab, *commit* pilihan tertunda, hitung favorit aktif, dan pemisahan `Delete LUT` / `Delete All LUTs` khusus custom LUT.
- Percepat preview LUT dengan worker tunggal dan mode dekomposisi cepat yang bisa dibatalkan.
- Perbaikan pembacaan SSID, password, dan IP Wi-Fi Hotspot/LAN (buang IP dari interface non-Wi-Fi).
- Ringankan dialog konfirmasi `Tidak | Ya` dan QR (hapus lapisan gelap layar penuh).

## [1.16.4] — `versionCode 87` (2026-12-25)
- Ganti nama tampilan dan APK ke `alphasim` / `app/alphasim.apk`.

## [1.16.3] — `versionCode 86` (2026-12-25)
- Perbaikan konflik nyala/mati Wi-Fi Hotspot Direct dan tunggu status Wi-Fi/Direct sebelum menjalankan `startGo()`.

## [1.16.2] — `versionCode 85` (2026-12-25)
- Optimasi performa: hapus `shadowRadius` di layout XML, tunda inisialisasi Wi-Fi sampai tab `SERVER` dibuka, batasi scan SD, dan kurangi repaint berulang.

## [1.16.1] — `versionCode 84` (2026-12-25)
- Lanjutkan perubahan nama internal ke `AlphaSim` (`AlphaSimActivity`, `AlphaSimTheme`, prefs `alphasim`, folder `ALPHASIM/`).
- Tambah dokumentasi awal dan sertakan APK di repository.

## [1.16.0] — `versionCode 83` (2026-12-25)
- Ganti package dari `com.filmsim.app` ke `com.alphasim.app` dan logo baru `app/logo_alphasim.svg`.

## [1.15.6] — `versionCode 82` (2026-12-25)
- Perbarui logo SVG transparan dan ikon aplikasi berbagai ukuran (`96`, `144`, `192 px`).

## [1.15.5] — `versionCode 81` (2026-12-25)
- Tambah deteksi otomatis lubang tengah bingkai PNG di galeri web dan hasil unduhan supaya foto pas di dalam bingkai.

## [1.15.4] — `versionCode 80` (2026-12-25)
- Jaga rasio asli bingkai PNG agar tidak melar dan rapikan ukuran preview lightbox.

## [1.15.3] — `versionCode 79` (2026-12-25)
- Tambah tab khusus `FRAMES` dengan penyimpanan internal kamera (`InternalFrames.java`), cek header PNG asli, batas `4 MB` / `32` file, dan konfirmasi `Tidak | Ya`.

## [1.15.2] — `versionCode 78` (2026-12-25)
- Hapus semua bingkai bawaan; bingkai hanya dari PNG custom dan hanya diatur dari kamera.

## [1.14.x]
- Tambah tab `SERVER` untuk Wi-Fi File Server *read-only* (Hotspot AP / Wi-Fi LAN), galeri web gelap sederhana, dan QR code URL.
- Tambah dialog konfirmasi `Tidak | Ya` untuk aksi penting.
- Hapus *Light leak*, shortcut `up/down: film`, dan *Darkroom*; buat scroll galeri muter (*infinite loop*).

## [1.13.x] & Sebelumnya
- Desain ulang HUD 640×480 dengan indikator baterai `%`, garis bantu komposisi, dan redup otomatis 15 detik.
- Tambah dukungan baca preset `.xmp` dari SD `/LUTS/` dan simpan LUT ke memori internal kamera.
- Ubah kontrol roda: Atas 1 = Shutter, Atas 2 = Diafragma, Belakang = ISO.
- Perbaikan Lock-on AF dan respon shutter.
- Tambah skrip `tools/xmp_to_cube.py`.
