# ALPHASIM

<p align="center">
  <img src="app/logo_alphasim.svg" width="96" alt="ALPHASIM Logo" />
</p>

Film simulation app for Sony Alpha mirrorless cameras (tested on Sony A7II, Android 2.3.7 / API 10 via PMCA / OpenMemories).

- **Package:** `com.alphasim.app`
- **Version:** `1.16.1` (`versionCode 84`)
- **Prebuilt APK:** [`app/ALPHASIM.apk`](app/ALPHASIM.apk)

## Features

- **359 built-in film simulations** across Polaroid, Ilford, Agfa, Rollei, Kodak, Fujifilm, Cine, Spektrafilm, Moods, and Develop — rendered live in EVF/LCD and baked into JPEGs and videos.
- **Minimal 640×480 EVF HUD** tailored for Sony A7II with battery percentage, exposure readout, focus/drive/metering indicators, framing guides (Rule of Thirds 3×3, 16:9, 4:5, 2.35:1), and Clean HUD toggle.
- **7-tab `Fn` menu:** `FILM`, `MY LUTS`, `CAMERA`, `COLOR`, `EFFECTS`, `FRAMES`, `SERVER` — with visual `Tidak | Ya` confirmation dialogs on sensitive actions.
- **Custom `.cube` LUT & `.xmp` preset manager (`MY LUTS`):** live preview directly from SD card and import into camera internal memory (`saved_luts`) so presets survive SD/MMC card swaps.
- **Custom PNG frame manager (`FRAMES`):** import transparent PNG overlays from SD card into camera internal memory (`saved_frames`, max 4 MB / 32 frames, validated PNG header), strictly controlled from the camera menu.
- **Automatic PNG cutout masking:** web gallery and Canvas downloads automatically detect the enclosed window inside custom PNG frames so photos fit cleanly inside without stretching or leaking outside.
- **Lock-on AF & fast shooting:** dial-first exposure controls, flexible spot movement, and minimal shutter delay.
- **Public read-only Wi-Fi File Server (`SERVER`):** serves photos, RAW, and videos over Hotspot (AP) or Wi-Fi LAN with a built-in ISO/IEC 18004 QR code for Web URL, fast EXIF thumbnail caching, and a matte-black guest gallery (`ALPHASIM`).

## SD Card Folder Structure

```text
SDCARD/
├── LUTS/                # Custom .cube LUT and .xmp preset files
├── FRAMES/              # Custom transparent PNG frames (also checks ALPHASIM/FRAMES/)
└── ALPHASIM/
    ├── DEV/             # Developed copies (halation, grain, D-Range)
    ├── FRAMES/          # Alternative location for custom PNG frames
    ├── LUTCACHE/        # Cached LUT decompositions
    ├── SHOTS.TXT        # Shot history log
    └── LOG.TXT          # Runtime diagnostic log
```

## Build from Source

Requires JDK 8+, Android SDK platform `android-10`, build-tools `36.0.0`, and OpenMemories Sony stub jar (`SONY_STUBS`).

```bash
export ANDROID_SDK_ROOT=/path/to/Android/sdk
export SONY_STUBS=/path/to/sony-stubs.jar
./app/build.sh
```

Output: `app/ALPHASIM.apk` (v1 JAR signed for Android 2.3.7 / API 10).

## License

Licensed under the terms in [`LICENSE`](LICENSE).
