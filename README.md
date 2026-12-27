# AlphaSim

<p align="center">
  <img src="app/logo_alphasim.svg" width="96" alt="AlphaSim Logo" />
</p>

<p align="center">
  <strong>Simulasi film real-time, Custom LUT (.cube/.xmp), Custom Bingkai PNG, &amp; Public Wi-Fi File Server untuk Sony Alpha (A7II / seri A7xx)</strong><br />
  Android 2.3.7 (API Level 10) · PMCA / OpenMemories
</p>

---

| Info | Detail |
| :--- | :--- |
| **Package** | `com.alphasim.app` |
| **Versi** | `1.17.1` (`versionCode 93`) |
| **Target Kamera** | Sony A7II (diuji di firmware Android 2.3.7 / API 10) |
| **APK Siap Pasang** | [`app/AlphaSim.apk`](app/AlphaSim.apk) |
| **Dokumentasi** | [Tutorial Lengkap](docs/TUTORIAL.md) · [Riwayat Update (Changelog)](CHANGELOG.md) |

---

## Fitur Utama

- **359 Simulasi Film Bawaan** — mencakup Polaroid, Ilford, Agfa, Rollei, Kodak, Fujifilm, Cine, Spektrafilm, Moods, dan Develop. Diterapkan *real-time* di EVF/LCD dan langsung tertanam ke file JPEG maupun video.
- **HUD Minimalis 640×480 (Rasio 3:2 Sony A7II)** — area tengah frame bersih, teks tegas berkontras tinggi, indikator persentase baterai (`%`), status Drive/Focus/Metering, eksposur lengkap, dan *auto-dimming* setelah 15 detik idle.
- **Menu `Fn` 7 Tab** — `FILM`, `MY LUTS`, `CAMERA`, `COLOR`, `EFFECTS`, `FRAMES`, dan `SERVER`. Seluruh aksi sensitif (hapus film/brand/bingkai, restore, import SD, nyala/mati/ubah server) dilindungi dialog konfirmasi visual **`Tidak | Ya`**.
- **Manajer Custom LUT `.cube` & `.xmp` (`MY LUTS`)** — baca langsung file `.cube`/`.cub` dan Adobe Lightroom `.xmp` dari SD Card `/LUTS/`, *live preview* sebelum simpan, dan import ke **memori internal kamera** (`saved_luts`) agar tetap tersimpan walau ganti/format MMC.
- **Manajer Bingkai PNG Custom (`FRAMES`)** — mendukung bingkai PNG transparan custom dari SD Card (`/FRAMES/` atau `/ALPHASIM/FRAMES/`), disimpan di **memori internal kamera** (`saved_frames`, maks `4 MB` / `32` file, validasi magic header PNG). **Dikontrol 100% dari kamera** (tidak ada kontrol bingkai di webserver tamu).
- **Auto Cutout Masking** — galeri web dan unduhan Canvas otomatis mendeteksi lubang tengah pada bingkai PNG custom (termasuk bingkai bunga/Vecteezy yang bagian luarnya transparan), sehingga foto pas di dalam bingkai tanpa melar (`object-fit: contain`) dan **0 pixel bocor keluar bingkai**.
- **Lock-on AF & Shutter Responsif** — kontrol eksposur langsung via roda kamera, *Flexible Spot* yang bisa digeser pakai D-Pad, mode *Lock-on AF*, dan optimasi fokus agar langsung jepret tanpa *focus breathing* berlebih.
- **Public Read-Only Wi-Fi File Server (`SERVER`)** — melayani foto (`JPG`), `RAW` (`ARW`), dan video (`MP4`) lewat **Hotspot (AP)** maupun **Wi-Fi LAN**:
  - Galeri tamu minimalis **matte black (`#0a0a0a`)** berjudul **`AlphaSim`**.
  - **QR Code Web URL** (ISO/IEC 18004 pure-Java) langsung di layar kamera.
  - Performa ringan: pool 3 worker, ekstraksi thumbnail EXIF *zero-decode* + cache LRU 64 entri + `ETag`/`304`, dan mekanisme prioritas kamera (*pause* saat memotret/merekam).
  - Aman *read-only*: file `.cube`/`.xmp`/sistem & bingkai non-aktif diblokir (`403 Forbidden`), method tulis ditolak (`405 Method Not Allowed`).
- **Framing Guides & Mode Lapangan** — overlay *Rule of Thirds* 3×3, `16:9`, `4:5`, `2.35:1` (dan kombinasi), mode *Before/After* (bypass LUT), *Favorites Filter*, dan *playback* galeri *infinite loop*.
- **Skrip Konversi `.xmp` ke `.cube`** — tersedia di [`tools/xmp_to_cube.py`](tools/xmp_to_cube.py).

---

## Ringkasan Kontrol Fisik Sony A7II

| Tombol / Roda | Saat Live View | Saat Menu `Fn` Terbuka |
| :--- | :--- | :--- |
| **Roda Atas 1 (`DIAL_1`)** | Shutter speed | Pindah tab menu |
| **Roda Atas 2 (`DIAL_2`)** | Diafragma *(atau ganti film Favorit saat Favs filter On)* | Pindah tab menu |
| **Roda Belakang (`DIAL_3` / `KURU`)** | ISO | Ubah nilai pengaturan / pindah tab |
| **EV Dial** | Kompensasi eksposur (EV) | Kompensasi eksposur (EV) |
| **`Fn`** | Buka menu 7 tab | Tutup menu |
| **`▲ / ▼`** | Geser titik *Flexible Spot* vertikal | Pindah baris pengaturan |
| **`◄ / ►`** | Geser titik *Flexible Spot* horizontal | Ubah nilai / pindah tab |
| **`Centre` (`ENTER`)** | Toggle Lock-on AF / reset *Flexible Spot* ke tengah | Masuk tab / konfirmasi / QR Web URL |
| **`C1`** | Bypass LUT (*Before / After*) | Bypass LUT |
| **`C2`** | Tandai / hapus **Favorit** film aktif | Tandai / hapus **Favorit** |
| **`C3`** | AF Hold | AF Hold |
| **`DEL` (`C4` / `SK2`)** | Bypass LUT (*Before / After*) | Hapus Film / Brand / Saved LUT / Saved Frame *(konfirmasi `Tidak \| Ya`)* |
| **`AEL` / `AF-MF` / `DISP`** | Toggle Clean HUD | Toggle Clean HUD |
| **`PLAY`** | Buka galeri (*infinite loop scroll*) | Buka galeri |
| **`MOVIE`** | Mulai / hentikan rekam video | Mulai / hentikan rekam video |

---

## Struktur Folder SD Card

```text
SDCARD/
├── LUTS/                # Taruh file custom .cube / .cub / .xmp di sini
├── FRAMES/              # Taruh file bingkai PNG transparan di sini
└── ALPHASIM/
    ├── DEV/             # Hasil salinan foto dengan halation / grain / D-Range
    ├── FRAMES/          # Lokasi alternatif file bingkai PNG custom
    ├── LUTCACHE/        # Cache hasil dekomposisi LUT
    ├── SHOTS.TXT        # Log riwayat pemotretan (nama file, film, waktu)
    └── LOG.TXT          # Log diagnostik aplikasi
```

---

## Update Terbaru (`v1.17.1`)

- **Antrean Shutter Berurutan (`pendingPhotoShot`):** tekan shutter `S2` saat video masih `SAVING` atau keluar mode movie tidak lagi membuang momen — kamera menyelesaikan simpan video, pindah ke mode foto, lalu **otomatis jepret**.

**Sebelumnya (`v1.17.0`):**

- **Akurasi Warna `.xmp` & `.cube` LUT:** rewrite `XmpParser` (pipeline Lightroom lengkap + kurva *monotone cubic spline* + proteksi `As Shot` WB), `Decomposer` *photo-weighted* dengan *anchor* netral, perbaikan parser `Cube` (`DOMAIN_MIN/MAX`, tab, subsampling `64³`), dan reset ISP netral (`applyNeutralIspBase()`). *(Import ulang LUT/XMP custom lama agar memakai hasil kalkulasi baru.)*
- **Video Lebih Cepat Masuk Galeri:** langsung keluar mode movie saat write selesai, trigger `AvindexStore.Files.waitAndUpdateDatabase` + `loadMedia`, percepat `LIST_CACHE_MS` (`1.5s`), dan tambah *silent auto-refresh* web gallery tiap `5s`.
- **Fix Bug Recorder & Lifecycle:** guard `S2` saat `writingVideo`, recovery otomatis saat error recorder, dan commit pilihan tertunda di `onPause()`.

**Sebelumnya (`v1.16.8`):**

- Mengubah nama tampilan aplikasi, judul web gallery, dan file APK menjadi **`AlphaSim`** (`app/AlphaSim.apk`). Package `com.alphasim.app`, preferences `alphasim`, dan folder SD `ALPHASIM/` tetap sama agar upgrade mulus.

**Sebelumnya (`v1.16.7`):**

- **Preview `Add from SD` Instan:** cache hit `0 ms`, debounce `100 ms`, dan `sdPreviewCache` diperbesar ke `48` entri.

**Sebelumnya (`v1.16.6`):**

- **Menu `Fn` Canvas Murni (`MenuView.java`):** rombak `45+` View XML bersarang menjadi 1 View `Canvas` solid/opaque ala menu native Sony (font sistem, 0 `requestLayout()`, 0 `layout_weight`, sembunyikan `camModeRail` saat menu terbuka) — jauh lebih ringan & responsif di Sony A7II.

**Sebelumnya (`v1.16.5`):**

- **Fix Menu `FILM` & `MY LUTS`:** sinkronisasi kursor antar tab, *commit* pilihan tertunda, hitung favorit aktif akurat, `Delete LUT` / `Delete All LUTs` khusus custom LUT, dan SD tetap *read-only* saat import massal.
- **Preview LUT Lebih Cepat:** `decomposeFast` (`12³ / 10 iterasi` + abort otomatis), worker serial tunggal, `lookCache` 48 entri, dan dialog `Tidak | Ya` bebas *overdraw* layar penuh.
- **Fix SSID / Password / Web URL Wi-Fi:** filter ketat interface Wi-Fi (hapus *fallback* `usb0`/`eth0`/`169.254.*`), pembacaan SSID/PSK menyeluruh dari `DirectConfiguration` / `getMyDevice()` / `wifiSetting`, dan log diagnostik interface.

- **Fix Hotspot Wi-Fi Direct Sony A7II:** hapus *race condition* `wifi-stop` vs `wifi-hotspot-start`, tunggu `WIFI_STATE_ENABLED` & `DIRECT_STATE_ENABLED`, fallback `startGo(savedId → PERSISTENT_GO → TEMPORARY_GO)`, prioritas IP `getIfName()`, tambah `CHANGE_NETWORK_STATE`, dan diagnostik `DirectError`.

- **Optimasi performa besar di Sony A7II:** hapus 38 `shadowRadius` software blur di layout XML, lazy-init `CameraWifiHelper`, hapus I/O duplikat startup, throttle scan SD 5 detik khusus tab aktif, cache state `refreshMenu()`, dan pangkas repaint ganda.

- Rebrand menyeluruh ke **`alphasim`** (`com.alphasim.app`, `AlphaSimActivity`, `AlphaSimTheme`, prefs `alphasim`, folder SD `ALPHASIM/`).
- Logo vektor SVG baru ([`app/logo_alphasim.svg`](app/logo_alphasim.svg)) dengan ikon anti-aliased multi-density (`96` / `144` / `192 px`).
- Tab khusus **`FRAMES`** dengan memori internal kamera + **Auto Cutout Masking** untuk bingkai PNG custom.
- File APK siap pasang disertakan langsung di [`app/AlphaSim.apk`](app/AlphaSim.apk).

Lihat riwayat lengkap di [`CHANGELOG.md`](CHANGELOG.md).

---

## Build dari Source

Memerlukan JDK 8+, Android SDK (`platforms/android-10` dan `build-tools/36.0.0`), serta JAR stub OpenMemories (`SONY_STUBS`).

```bash
export ANDROID_SDK_ROOT=/path/to/Android/sdk
export SONY_STUBS=/path/to/sony-stubs.jar
./app/build.sh
```

Output: `app/AlphaSim.apk` (tanda tangan v1 JAR untuk Android 2.3.7 / API 10).

## Lisensi

Mengikuti ketentuan di [`LICENSE`](LICENSE).
