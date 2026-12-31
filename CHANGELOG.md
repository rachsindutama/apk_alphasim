# Changelog — AlphaSim

Catatan perubahan **AlphaSim** (`com.alphasim.app`).

---

## [1.18.16] — `versionCode 109` (2026-12-31)
- **Smooth Continuous AI Focus Tracking ([`AlphaSimActivity.java`](app/src/com/alphasim/app/AlphaSimActivity.java)):**
  - Hapus pola *stop-start* (`cancelAutoFocus()` di setiap geseran): kamera kini mencoba **live `setFocusPoint(tx, ty)` langsung** tanpa memutus `AF-C` maupun continuous Movie AF, dan hanya re-anchor pada drift besar (`>= 9%`, `>= 450 ms`, saat motor tidak `afWorking`) atau bila HAL menolak pindah titik langsung.
  - Prioritaskan cluster PDAF **`FLEX_SPOT L` (fallback `M`)** saat mulai AI Track (foto & video) supaya area deteksi jauh lebih stabil dan halus mengikuti objek bergerak.
  - Mode video dengan `AUTO_FOCUS_MODE_MOVIE` / `CONTINUOUS_VIDEO` langsung memindahkan titik fokus tanpa mengunci dengan `autoFocus(null)`.
- **`AlphaSimReceiver v1.4.5` ([`SubjectTracker.java`](mobile/src/com/alphasim/receiver/SubjectTracker.java), [`ReceiverActivity.java`](mobile/src/com/alphasim/receiver/ReceiverActivity.java)):**
  - **Sub-pixel peak refinement** (interpolasi kuadratik X/Y di grid `96×72`) menghilangkan efek kotak meloncat/berundak (*stair-stepping*).
  - **Adaptive velocity-aware smoothing** (`0.28` saat diam → `0.72` saat gerak cepat) + penghalusan skala (`0.18`) agar kotak tidak bergetar atau *breathing*.
  - **Animasi reticle 60fps** (`postInvalidateOnAnimation()` dengan *exponential glide* `1 - e^(-18·dt)`) antara frame Live View.
  - Lead-ahead diperhalus (`1.2 × vel`, hanya saat kecepatan `>= 0.008`, clamp `±5%`) dengan cadence steering `280 ms` / `4%` (XY) dan `600 ms` / `16%` (Z) agar bebas *overshoot*.

## [1.18.15] — `versionCode 108` (2026-12-31)
- **Fix AF AI Track Lambat / Tertahan di Titik Lama ([`AlphaSimActivity.java`](app/src/com/alphasim/app/AlphaSimActivity.java)):**
  - Pada Sony A7II, memanggil `setFocusPoint` saat `AF-C` aktif bisa ditolak/diabaikan hingga kunci lama dilepas. Kini `onRemoteTrackFocus` memanggil `cancelAutoFocus()` tepat **sebelum** `setFocusPoint` lalu langsung memicu `autoFocus(null)` setiap kali objek bergeser `>= 60` (`3%`) di mode foto (dan melepas kunci sebelum pindah titik di mode video).
  - Saat `start=1` di mode foto, otomatis naikkan ukuran `FLEX_SPOT` dari `S` ke `M` (bila tersedia) agar cluster PDAF lebih cepat menangkap objek bergerak.
  - Saat `start=1` di mode video, coba aktifkan area `FLEX_SPOT` / `SPOT` agar `setFocusPoint` benar-benar menggeser titik fokus video (bukan tetap di `WIDE`).
  - Gerak murni sumbu Z (`moved < 60`) pada `AF-C` tidak lagi memutus AF kontinu; `autoFocus(null)` hanya dipicu ulang bila `!afLocked && !afWorking`.
  - Tambahkan field diagnostik `"err"` pada respon JSON `/api/camera/track`.
- **`AlphaSimReceiver v1.4.4` ([`SubjectTracker.java`](mobile/src/com/alphasim/receiver/SubjectTracker.java), [`ReceiverActivity.java`](mobile/src/com/alphasim/receiver/ReceiverActivity.java)):**
  - Ekspor `velNx`/`velNy` dari `SubjectTracker.Result` dan kirim koordinat **velocity lead-ahead (`+2.5 × vel`)** ke kamera untuk mengompensasi jeda Wi-Fi + motor lensa (`~150–250 ms`).
  - Atur ulang cadence steering ke **`220 ms` / `4.5%` (XY)** dan **`450 ms` / `14%` (Z)** agar motor lensa sempat mengunci sebelum dipindah lagi (tidak terpotong di tengah jalan).
  - Catat error kamera dari respon `/api/camera/track` (deduped) ke tab **`LOG`**.

## [AlphaSimReceiver 1.4.3] — `versionCode 13` (2026-12-31)
- **AI Focus Track Multi-Scale & Tahan DOF/Bokeh Tipis ([`SubjectTracker.java`](mobile/src/com/alphasim/receiver/SubjectTracker.java), [`ReceiverActivity.java`](mobile/src/com/alphasim/receiver/ReceiverActivity.java)):**
  - **Multi-Scale (`0.55×–2.10×`)** dengan 3-scale refinement pass (`0.90×`, `1.0×`, `1.10×`, penalti inersia `0.015`) agar kotak pelacakan ikut membesar/mengecil saat subjek bergerak maju-mundur (sumbu Z).
  - **DOF Defocus Resilience:** saat ketajaman patch turun `< 40%` akibat DOF tipis/bokeh sementara warna tetap cocok (`colorSim >= 0.52`, `ncc >= 0.20`), skor otomatis mengandalkan warna + luminansi frekuensi rendah dan menampilkan badge amber **`AI DOF...`**.
  - **Anchor-Guarded Template Adaptation:** template tajam awal disimpan sebagai anchor (`15%` tarikan balik) dan adaptasi **dibekukan** saat frame blur agar tracker tidak drift ke background bokeh.
  - **Velocity Prediction & Wider Re-Acquisition:** radius cari melebar `18 → 26 px` saat `AI CARI...` (`MAX_LOST_FRAMES = 45`) dengan prediksi kecepatan `velNx`/`velNy` yang diredam saat melayang.
  - **Steering XY/Z Lebih Responsif:** kirim update kamera saat XY bergeser `>= 2.5%` (throttle `130 ms`) **atau** saat skala Z berubah `>= 12%` (throttle `280 ms`) sehingga fokus kamera tetap mengejar subjek meski bergerak lurus mendekat/menjauh.

## [1.18.14] — `versionCode 107` (2026-12-31)
- **Fix Bug Runtime Hasil Audit ([`AlphaSimActivity.java`](app/src/com/alphasim/app/AlphaSimActivity.java)):**
  - Cegah AF pulsing saat merekam video pada `onRemoteTrackFocus` dengan mengecualikan `movieMode` dari cabang `cancelAutoFocus()` + `autoFocus(null)` (fokus video kontinu tetap mulus).
  - Reset `aiTrackActive = false` saat user memakai Touch-AF manual di `movieMode`.
- **`AlphaSimReceiver v1.4.2` ([`ReceiverActivity.java`](mobile/src/com/alphasim/receiver/ReceiverActivity.java), [`SubjectTracker.java`](mobile/src/com/alphasim/receiver/SubjectTracker.java)):**
  - **Fix crash `CalledFromWrongThreadException`** saat AI Track kehilangan subjek (`STATE_LOST`): `liveDecodeThread` kini memanggil `sendCameraCancelFocus(host, port)` tanpa menyentuh view UI, sekaligus mempertahankan tampilan badge **`AI LEPAS`** selama `1,4 dtk`.
  - **Fix state `AI CARI...` macet** di `SubjectTracker`: skor antara `0.38`–`0.56` kini tetap menghitung menuju `MAX_LOST_FRAMES` (`35` frame) lalu berpindah bersih ke `STATE_LOST`.

## [1.18.13] — `versionCode 106` (2026-12-31)
- **Live View Video & Remote Record ([`AlphaSimActivity.java`](app/src/com/alphasim/app/AlphaSimActivity.java), [`CameraFileServer.java`](app/src/com/alphasim/app/CameraFileServer.java)):**
  - Izinkan Live View tetap berjalan di **movie mode dan saat merekam video** (`Gate` hanya menjeda saat `takingPicture`, `startWhenReady`, `writingVideo && !recording`, `playback`, `pausing`, `developing`, atau battery guard; transfer `/file` SD tetap aman dijeda selama rekaman).
  - `liveView.setCamera(camera)` aktif di mode foto maupun video, dengan `suspendQuick(500ms/600ms)` singkat tepat saat `recorder.start()` / `stop()`.
  - Touch-AF & AI Track kini juga aktif selama mode video (tanpa menunggu `AutoFocusDoneListener` foto).
  - Tambah route **`/api/camera/record`** (alias `/api/record`) dan header stream `X-Rec: <detik>` pada `/live/stream`.
- **`AlphaSimReceiver v1.4.1` ([`mobile/AlphaSimReceiver.apk`](mobile/AlphaSimReceiver.apk)):**
  - Tambah tombol **`REC ●`** (berubah jadi **`STOP mm:ss`** merah terang saat merekam) di samping tombol **`JEPRET`** dan tampilkan durasi rekaman langsung di badge **`REC m:ss • N fps • MKB`**.

## [1.18.12] — `versionCode 105` (2026-12-31)
- **AI Focus Track (Real-time Hybrid Subject Tracking):**
  - **Kamera ([`CameraFileServer.java`](app/src/com/alphasim/app/CameraFileServer.java), [`AlphaSimActivity.java`](app/src/com/alphasim/app/AlphaSimActivity.java)):** tambah route **`/api/camera/track?x=0..1&y=0..1&start=0|1`** (alias `/api/track`). Saat `start=1`, kamera otomatis beralih ke **`AF-C` + `FLEX_SPOT`**; saat `start=0`, titik AF diarahkan mengikuti objek secara kontinu tanpa mematikan `AF-C` (tetap ada fallback `AF-S`).
  - **`AlphaSimReceiver v1.4.0` ([`SubjectTracker.java`](mobile/src/com/alphasim/receiver/SubjectTracker.java), [`ReceiverActivity.java`](mobile/src/com/alphasim/receiver/ReceiverActivity.java)):**
    - Tracker visual real-time *coarse-to-fine* NCC + kemiripan warna (`96×72` grid, template `15×15`, EMA smoothing & adaptasi template) langsung pada frame Live View (< 2 ms/frame).
    - **Reticle double-bracket ala Sony AI Track** (cyan terkunci / kuning mencari / merah lepas) yang mengikuti pergerakan objek dan mengarahkan kamera otomatis (throttle `180 ms` / gerak `>= 3.5%`).
    - Tombol **`Mode Fokus: AI Track / Spot AF`** di tab **`LIVE`**.

## [1.18.11] — `versionCode 104` (2026-12-31)
- **Fix Live View Glitch / Pixel Robek ([`CameraLiveView.java`](app/src/com/alphasim/app/CameraLiveView.java), [`CameraFileServer.java`](app/src/com/alphasim/app/CameraFileServer.java)):**
  - Ganti 3-slot `frameRing` tanpa lock (yang tertimpa thread kamera saat Wi-Fi sedang mengirim JPEG → pixel rusak/robek) dengan **double-buffer swap (`captureBuf` ↔ `latestBuf`) tersinkronisasi + `copyNextFrame(...)` ke `txBuf` privat per stream** di dalam `frameLock` (tetap zero per-frame GC).
  - Tambah validasi ketat header/footer JPEG (`FF D8 ... FF D9`) sebelum frame dipublikasikan.
- **Fix Touch-AF Lari-Lari ([`AlphaSimActivity.java`](app/src/com/alphasim/app/AlphaSimActivity.java), [`FocusBoxView.java`](app/src/com/alphasim/app/FocusBoxView.java), `AlphaSimReceiver v1.3.5`):**
  - Panggil `updateFocusBoxAreaInfos()` saat Touch-AF memindahkan mode area ke `FLEX_SPOT` agar data `Wide` lama tidak mengacaukan kotak fokus.
  - Kunci kotak AF hijau di `(spotX, spotY)` saat `isFlexSpot && hasManualSpot` (tidak lagi lompat ke `lockedIndices` lama).
  - Snap koordinat Touch-AF ke kelipatan `10`, hentikan hunting `AF-C` (`cancelAutoFocus()`) `120 ms` setelah lock (bila tombol `S1` tidak ditekan), dan tambah debounce tap `250 ms` di **`AlphaSimReceiver v1.3.5`**.

## [1.18.10] — `versionCode 103` (2026-12-31)
- **Fix Akar Masalah `LIVE • 1 fps` ([`CameraLiveView.java`](app/src/com/alphasim/app/CameraLiveView.java)):**
  - Terbukti dari screenshot `LOG` (`engine=seq_320_2` / `seq_vga30_2` → `engine=paused` tiap ~2.4 detik): opsi `PREVIEW_FRAME_MAX_NUM = 2` membuat `CameraSequence` berhenti setelah 1–2 frame lalu memicu siklus teardown/retry!
  - Ganti tangga profil ke **10 profil kontinu tanpa `MAX_NUM` kecil** (`seq_320_cont`, `seq_320_r30`, `seq_320_r30k`, `seq_vga_cont`, `seq_vga_r30`, `seq_vga_r30k`, `seq_fmt256`, `seq_vga_m60`, `seq_empty`, `seq_null`) + fallback `yuv_cb` (`55%`, `33 ms`).
  - Wajibkan **`>= 5` frame kontinu** sebelum mengunci `workingSeqProfileIdx`; profil yang berhenti `< 5` frame langsung dilewati dalam `650 ms` dan dicatat di diagnostik.
- **Fix Zombie Thread & Reconnect War ([`CameraFileServer.java`](app/src/com/alphasim/app/CameraFileServer.java), `AlphaSimReceiver v1.3.4`):**
  - Izinkan hingga 2 stream `/live/stream` hidup bersamaan (`myGen >= liveStreamGen - 1`).
  - Tambah `liveSessionGen` + force `disconnect()` koneksi lama di `stopLiveView()` agar thread lama langsung mati saat toggle `320p/640p` atau `Live View: OFF/ON`, serta rapikan spam log.
- **Fix Touch-AF ([`AlphaSimActivity.java`](app/src/com/alphasim/app/AlphaSimActivity.java)):**
  - Ganti `autoFocus(cb)` menjadi **native Sony `autoFocus(null)`** (sama persis dengan half-press tombol `S1`) dengan jeda `40 ms` setelah `cancelAutoFocus()` hanya jika sebelumnya `afLocked`.

## [1.18.9] — `versionCode 102` (2026-12-31)
- **Fix Live View Patah-Patah ([`CameraLiveView.java`](app/src/com/alphasim/app/CameraLiveView.java), [`CameraFileServer.java`](app/src/com/alphasim/app/CameraFileServer.java)):**
  - Selalu panggil `getPreviewSequenceFrames(1)` (tidak lagi menunggu 2 frame menumpuk) sambil tetap memakai `PREVIEW_FRAME_MAX_NUM = 2` untuk hardware double-buffering.
  - Hapus `sleepQuiet(30ms)` buatan setelah frame berhasil agar mengikuti clock hardware 30 fps secara alami.
  - Ganti alokasi `Arrays.copyOfRange` per frame menjadi **3-slot reusable ring buffer** (hilangkan jeda GC Dalvik) dan **zero-copy raw socket write** pada `/live/stream`.
  - Tambah mode kualitas `?q=fast` (`320×240 @ 30fps`, default untuk FPS tinggi di Wi-Fi 2.4 GHz) dan `?q=hd` (`640×480 @ 30fps`).
- **`AlphaSimReceiver v1.3.3` ([`mobile/AlphaSimReceiver.apk`](mobile/AlphaSimReceiver.apk)):**
  - Tambah tombol **`320p Lancar` / `640p Tajam`** di tab **`LIVE`** (tersimpan otomatis di preferensi dan langsung restart stream saat diubah).

## [1.18.8] — `versionCode 101` (2026-12-31)
- **Live View Mulus & Bebas Nyandet ([`CameraLiveView.java`](app/src/com/alphasim/app/CameraLiveView.java), [`CameraFileServer.java`](app/src/com/alphasim/app/CameraFileServer.java)):**
  - Hapus throttle cgroup 5% (`THREAD_PRIORITY_BACKGROUND`) pada thread `live-view`, `srv-worker-*`, dan `file-server-accept`.
  - Prioritaskan profil double-buffer `seq_vga30_2` (`PREVIEW_FRAME_MAX_NUM = 2`, selalu ambil frame terbaru & release semua buffer di `finally`).
  - Ganti pencarian EOI mundur menjadi **parser marker JPEG maju** (`findJpegEoiForward`) agar sampah ekor DMA tidak ikut dikirim lewat Wi-Fi, dan tambah field `"bytes"` di `/api/live/status`.
  - Set `socket.setSendBufferSize(32768)` pada `/live/stream` dan beri jeda `18 ms` per chunk `32 KB` pada transfer `/file` selama Live View aktif agar bandwidth Wi-Fi tidak habis.
- **Fix Touch-to-Focus (`AF GAGAL`) ([`AlphaSimActivity.java`](app/src/com/alphasim/app/AlphaSimActivity.java)):**
  - Perbaiki race condition `STATUS_CLEAR` asinkron dari `cancelAutoFocus()` (kini hanya dihitung gagal jika sudah melewati `STATUS_WORKING`), terima juga `STATUS_LOCK_WARM` / `STATUS_LOCK_WARN`, dan tambah backup `Camera.AutoFocusCallback`.
  - Pisahkan `setFocusAreaMode` dan `setFocusPoint` menjadi 2 panggilan `setParameters` independen (dengan `suspendQuick(250L)` retry otomatis bila firmware mengunci parameter saat Live View aktif), dan perpanjang timeout tunggu indoor ke `1800 ms`.
  - Kembalikan diagnostik lengkap JSON (`st`, `area`, `err`, `ms`).
- **`AlphaSimReceiver v1.3.2` ([`mobile/AlphaSimReceiver.apk`](mobile/AlphaSimReceiver.apk)):**
  - Tambah **bitmap coalescing** (`pendingUiBitmap` + `uiFrameScheduled`) agar frame tidak menumpuk di UI thread.
  - Tampilkan **`LIVE • N fps • MKB`**, timeout Touch AF `3500 ms`, dan catat status engine/resolusi/KB/error Live View serta hasil Touch AF langsung ke tab **`LOG`**.

## [1.18.7] — `versionCode 100` (2026-12-31)
- **Fix Live View Macet / Freeze Setelah Shutter ([`CameraLiveView.java`](app/src/com/alphasim/app/CameraLiveView.java), [`AlphaSimActivity.java`](app/src/com/alphasim/app/AlphaSimActivity.java)):**
  - Simpan profil `CameraSequence` yang sudah berhasil (`workingSeqProfileIdx`) agar setelah `suspendNow()` / shutter tidak lagi membakar tangga profil `1..6` lalu nyangkut di `unsupported`.
  - Tambah `onShutterFinished(450L)` cooldown pasca `cancelTakePicture()`, hapus frame lama saat suspend agar tidak menampilkan gambar beku sebelum jepret, dan tambah `touch()` keepalive di stream MJPEG selama jeda shutter.
- **Route HTTP Jelas & Terpisah ([`CameraFileServer.java`](app/src/com/alphasim/app/CameraFileServer.java), `MAX_WORKERS = 5`):**
  - **Galeri Tamu:** `/`, `/api/gallery/list`, `/api/gallery/config` *(alias `/api/list`, `/api/config` tetap didukung)*.
  - **Live View:** `/live`, `/live/stream`, `/live/frame`, `/api/live/status` *(alias `/live.mjpg`, `/live.jpg`)*.
  - **Kontrol Kamera:** `/api/camera/shoot`, `/api/camera/focus?x=0..1&y=0..1`, `/api/camera/focus/cancel` *(alias `/api/shoot`, `/api/focus`, `/api/focus/cancel`)*.
  - **Auto-Sync:** `/api/sync/feed` *(alias `/api/feed`)*.
- **Fast Touch-to-Focus (`AlphaSimActivity.java`, `AlphaSimReceiver v1.3.0`):**
  - Kamera memproses `FLEX_SPOT` + `setFocusPoint` + `autoFocus(null)` dalam **1 IPC** tanpa menjeda Live View, langsung mengembalikan hasil & durasi `ms` saat `AutoFocusDoneListener.onDone(...)` selesai.
  - **`AlphaSimReceiver v1.3.1` ([`mobile/AlphaSimReceiver.apk`](mobile/AlphaSimReceiver.apk)):** ketuk area mana pun di Live View untuk Touch AF cepat lengkap dengan **reticle AF 4 sudut** (kuning fokus → hijau terkunci + `ms` → merah gagal), tombol **`Reset AF`**, indikator **`LIVE • N fps`**, timeout stream `8s`, pembersihan frame saat Live View dimatikan, dan **Adaptive Icon (`mipmap-anydpi-v26`)** full-bleed oranye AlphaSim tanpa background putih.

## [1.18.6] — `versionCode 99` (2026-12-31)
- **Galeri Tamu `/` Bersih Total ([`CameraFileServer.java`](app/src/com/alphasim/app/CameraFileServer.java)):** hapus seluruh tombol dan kode `Live View`, `Auto-Preview`, `Auto-Simpan JPG`, `Simpan Baru`, dan `.syncbar` dari halaman tamu.
- **Low-Latency Live View & Remote Shutter (`CameraLiveView.java`, `CameraFileServer.java`, `AlphaSimActivity.java`):**
  - Half-press shutter (`S1` AF) **tidak lagi menjeda Live View**.
  - Tambah stream **zero-buffer `GET /live.mjpg`** (`multipart/x-mixed-replace`), naikkan worker pool `MAX_WORKERS = 4`, percepat interval frame (`30 ms`), dan tambah endpoint **`GET /api/shoot`** untuk tombol shutter jarak jauh.
- **`AlphaSimReceiver v1.2.0` ([`mobile/AlphaSimReceiver.apk`](mobile/AlphaSimReceiver.apk)):**
  - Gunakan logo resmi AlphaSim (`icon.png` multi-density).
  - Rombak UI jadi **4 sub-tab rapi**: **`LIVE`** (zero-buffer MJPEG Live View + **Shutter `JEPRET`** + **Timer `0/2/5/10s`**), **`SYNC`** (toggle **`Auto-Save ON/OFF`**, tombol **`Simpan Baru`**, preview terbaru), **`SETUP`** (IP, **pilih lokasi simpan bebas via Android SAF** — Internal/`DCIM`/`Download`/SD Card/OTG — + **sub-folder opsional** + **`Reset Pictures/`**), dan **`LOG`**.

## [1.18.5] — `versionCode 98` (2026-12-31)
- Pisahkan **Live View** sepenuhnya dari halaman HTML galeri tamu ([`CameraFileServer.java`](app/src/com/alphasim/app/CameraFileServer.java), [`AlphaSimActivity.java`](app/src/com/alphasim/app/AlphaSimActivity.java)):
  - Galeri tamu (`/`) kini **bersih tanpa tombol/panel/link Live View** sama sekali.
  - Tambah halaman monitor khusus **`GET /live`** (`/live.html`) dengan kontrol **`Jeda/Lanjut`**, overlay **`Bingkai`** opsional, **`Layar Penuh`**, indikator FPS, dan pesan diagnostik.
  - Tambah slide QR khusus **`Live View`** (`http://<ip>:<port>/live`) di popup **`QR & Info`** kamera (`Wi-Fi` → `Galeri Tamu` → `Live View`).

## [1.18.4] — `versionCode 97` (2026-12-31)
- Hapus seluruh fitur bundling `.ZIP` di web gallery ([`CameraFileServer.java`](app/src/com/alphasim/app/CameraFileServer.java)): tombol **`Simpan Baru (N JPG)`** dan **`Auto-Simpan JPG`** kini langsung menyimpan **file `.JPG` murni** satu per satu tanpa dirangkap ZIP.
- Perbaikan bug kritis **`Battery Guard 0%`** ([`CameraFileServer.java`](app/src/com/alphasim/app/CameraFileServer.java), [`AlphaSimActivity.java`](app/src/com/alphasim/app/AlphaSimActivity.java)): sebelumnya pembacaan baterai `0%` memicu jeda `< 15%` yang memblokir `Auto-Simpan JPG` dan `Live View`. Kini syarat diubah ke `batteryPct > 0 && batteryPct < 15` dan default **`Batt Guard`** diset **`Off`**.
- Tambah aplikasi pendamping Android HP **[`mobile/AlphaSimReceiver.apk`](mobile/AlphaSimReceiver.apk)** (`com.alphasim.receiver`, API 26–34): menyimpan tiap foto `.JPG` full-res otomatis langsung ke **`Pictures/AlphaSim/`** (Galeri HP) lewat `ForegroundService` + HTTP `206 Range` auto-resume, **tanpa blokir browser dan tanpa ZIP**, dilengkapi toggle **Live View**.

## [1.18.3] — `versionCode 96` (2026-12-31)
- Perbaikan inisialisasi **Wi-Fi Live View** (`CameraLiveView.java`):
  - Ganti profil awal `640×424 @ 15fps + JPEG_COMPRESS_MAX_SIZE` (ditolak firmware Sony) menjadi tangga opsi `CameraSequence` (`seq_vga30`, `seq_vga30_2`, `seq_vga_min`, `seq_320`, `seq_fmt256`, `seq_empty`, `seq_null`) dengan `640×480 @ 30fps` dan format `256`.
  - Terapkan `MemoryMapConfig.setAllocationPolicy(ALLOCATION_POLICY_VERSION_1)` secara aman sebelum membuka `CameraSequence`.
  - Perbaiki pembacaan `DeviceBuffer.read()` memakai `ByteBuffer.wrap(...)`, perlebar scan header SOI (`4096` byte), dan catat detail frame pertama ke `ALPHASIM/LOG.TXT`.
  - Reset status retry saat Live View ditutup/idle agar selalu mencoba ulang segar; tambah fallback `setPreviewCallback` polos dan gabungkan pesan error tiap tier di `/api/live/status`.

## [1.18.2] — `versionCode 95` (2026-12-31)
- Perbaikan blokir unduhan di **Chrome/Firefox HP** ([`CameraFileServer.java`](app/src/com/alphasim/app/CameraFileServer.java)):
  - Hapus `fetch(HEAD)` sebelum unduh manual (`Simpan Baru (1)` / `Unduh`) agar *user gesture* klik tidak hangus.
  - Tambah builder **`.ZIP` tanpa kompresi (*STORE*, Method 0 + CRC32)** pure-ES5 di browser: tombol **`Simpan Baru (N .ZIP)`** dan **`Unduh Sesi (N .ZIP)`** mengemas banyak foto (termasuk hasil bingkai PNG) menjadi **1 file unduhan** sehingga tidak diblokir Chrome/Firefox/Safari HP.
  - `Auto-Simpan JPG` beralih ke single-fetch `Blob` (1 request per foto) + catatan singkat izin HP.

## [1.18.1] — `versionCode 94` (2026-12-31)
- Tambah **Wi-Fi Live View Mirroring *on-demand*** ([`CameraLiveView.java`](app/src/com/alphasim/app/CameraLiveView.java), [`CameraFileServer.java`](app/src/com/alphasim/app/CameraFileServer.java), [`AlphaSimActivity.java`](app/src/com/alphasim/app/AlphaSimActivity.java)):
  - Pipeline 2 lapis otomatis: Sony hardware `CameraSequence.startPreviewSequence` (JPEG `640×424` / `640×480` atau `OptimizedImage` lewat `JpegExporter`), lalu fallback `Camera.setPreviewCallbackWithBuffer` + `YuvImage`.
  - **0% beban saat tidak dipakai:** baru aktif saat tombol **`Live View`** dibuka di browser dan otomatis berhenti + melepas buffer setelah `4` detik tanpa request.
  - Wajib `release()` setiap `DeviceMemory` DMA di blok `finally` dan *suspend* otomatis sebelum `shoot()`, `toggleRecording()`, `switchMode()`, `openPlayback()`, dan `closeCamera()`.
  - Endpoint baru *read-only* `GET /live.jpg` (`Connection: close`, tidak mengunci 3 worker) dan `GET /api/live/status`, lengkap dengan panel Live View, tombol **Layar Penuh**, indikator FPS, dan overlay bingkai PNG di Web Receiver.

## [1.18.0] — `versionCode 93` (2026-12-31)
- Tambah fitur **AlphaSim Direct Transfer (JPG-only Auto-Sync + Instant Review Mirroring)** di [`CameraFileServer.java`](app/src/com/alphasim/app/CameraFileServer.java) & [`AlphaSimActivity.java`](app/src/com/alphasim/app/AlphaSimActivity.java):
  - Delta feed *in-memory* `GET /api/feed?init=1` / `?since=<seq>` (0 scan SD card saat idle, tidak mengganggu Live View / rekaman).
  - Strict shooting-first pause (`while` + cooldown `1500 ms` saat `takingPicture / s1Held / recording / writingVideo / developing`), batas **1 transfer file besar paralel** (`503 Retry-After: 2`), dan *resume* HTTP `206 Range`.
  - Web Receiver dilengkapi bar Live Sync, **`Auto-Preview`** (*Instant Review Mirroring*), **`Auto-Simpan JPG`**, tombol **`Simpan Baru (N)`**, dan dedupe `localStorage`.
  - Menu tab `SERVER` tetap 5 baris pas: `File Server`, `Mode`, `Auto Sync`, `Batt Guard` (jeda otomatis baterai `< 15%`), dan `QR & Info` (**Dual QR**: `Wi-Fi Auto-Join` & `Web URL`).
  - Deteksi seluruh JPG baru di `recordShot()` (aman untuk `RAW+JPEG` & burst) dan tunggu `Developer.onDone()` saat Halation/Grain aktif.
  - Tambah skrip *watch folder* laptop *zero-dependency* [`tools/alphasim_sync.py`](tools/alphasim_sync.py) dengan `503 Retry-After` dan HTTP `206 Range` auto-resume.

## [1.17.1] — `versionCode 93` (2026-12-27) *(perantara)*
- Tambah antrean shutter `S2` berurutan (`pendingPhotoShot`) saat video masih proses `SAVING` (`writingVideo`) atau transisi keluar mode movie — *kemudian dirapikan kembali ke `1.17.0` pada commit `cbc6012`.*

## [1.17.0] — `versionCode 92` (2026-12-27)
- Perbaikan akurasi warna `.xmp` dan `.cube` (`XmpParser`, `Decomposer`, `Cube`, `CustomLuts`):
  - Perbaikan interpolasi kurva (pakai *monotone cubic spline*), dukungan `<crs:Look>`, Camera Calibration, Color Grading/Split Toning, Parametric curve, GrayMixer, dan `DOMAIN_MIN`/`DOMAIN_MAX` pada `.cube`.
  - Perbaikan *fitting* warna ke kamera (*photo-weighted*) supaya warna netral dan kulit tetap akurat.
  - Reset otomatis `PictureEffect` (`off`) dan `ColorMode` (`standard`) saat kamera dibuka.
  - Import/preview `.cube` tidak lagi memakai cache `.BIN` lama.
- Perbaikan delay video masuk galeri: langsung kembali ke mode foto setelah penulisan selesai dan sinkronisasi database `AvindexStore`, serta cache daftar file web server dipercepat ke `1.5` detik.
- Perbaikan bug lain: cegah `S2`/`PLAY` saat video masih ditulis, rapikan penulisan log burst, simpan pilihan menu tertunda saat `onPause()`, matikan `bypassLook` saat ganti film/preview, dan perbaiki clipping teks awal di `MenuView`.

## [1.16.9] — `versionCode 92` (2026-12-26) *(perantara)*
- Rewrite awal `XmpParser.java` menyamai model warna Lightroom (*Fritsch-Carlson monotone cubic spline*, `Parametric*`, `SplitToning*`, `ColorGrade*`, `GrayMixer*`, Camera Calibration, `Exposure2012` linear, dan 8-band HSL).
- Pembobotan adaptif netral/kulit/highlight di `Decomposer.java`, dukungan tab & `DOMAIN_MIN`/`DOMAIN_MAX` di `Cube.java`, serta bump cache SD `2%07X.BIN` di `CustomLuts.java` — *selanjutnya dikonsolidasikan di `1.17.0`.*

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
