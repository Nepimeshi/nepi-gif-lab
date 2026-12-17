# Nepi Media Lab

**Nepi Media Lab** (formerly *Nepi GIF Lab*) is a free, private, 100% offline native Android media studio built with Kotlin and Jetpack Compose for converting videos, GIFs, and Animated WebPs — and compressing photos and videos losslessly or to a target file size.

All media decoding, frame transformation, color quantization, dithering, preview rendering, compression, encoding, and RIFE 4.9 AI frame interpolation run directly on your device — with no cloud uploads, no advertisements, no analytics, and no subscriptions. (`INTERNET` permission is used solely when you choose to download the optional ~20.46 MB RIFE 4.9 ONNX model in-app.)

---

## Table of Contents

- [Overview](#overview)
- [Screenshots](#screenshots)
- [Features](#features)
- [Privacy & Offline Architecture](#privacy--offline-architecture)
- [Cryptocurrency Donations](#cryptocurrency-donations)
- [Installation (APK)](#installation-apk)
- [Building from Source](#building-from-source)
- [Technical Specifications](#technical-specifications)
- [Changelog](#changelog)
- [License](#license)

---

## Overview

Nepi Media Lab unifies **Video / GIF / WebP conversion** and **Lossless & Lossy Photo / Video compression** inside a single mobile workspace:

- **Import Videos, Photos, Animated GIFs, or Animated WebPs**: Pick files directly inside the app or share them from your Gallery or other Android apps via the contextual **Share Action Chooser** (showing Compress for photos, Import/Edit & Convert for GIF/WebP, and Import Video or Compress for videos).
- **Bidirectional GIF ↔ Animated WebP Export**: Convert videos, GIFs, or WebPs into optimized GIF89a or Animated WebP files with transparency preservation and one-tap batch format toggles.
- **Photo & Video Compression**: Lossless / visually-lossless and lossy compression with H.265 (HEVC) and H.264 (AVC) codec selection, live estimated output sizes, interactive Before/After slider, inline video playback, and explicit post-job **Replace Original**.
- **Completely Offline**: Zero network permissions, zero remote services, and instant cleanup of temporary buffers on completion or cancellation.

---

## Screenshots

| Home & Media Import | Trim & Crop Editor | Quality & Output Controls |
|:---:|:---:|:---:|
| <img src="screenshots/home.png" width="260" /> | <img src="screenshots/trim-crop.png" width="260" /> | <img src="screenshots/quality-output.png" width="260" /> |

| Live Output Preview | Target Size & Presets | Batch Queue & History |
|:---:|:---:|:---:|
| <img src="screenshots/live-preview.png" width="260" /> | <img src="screenshots/presets.png" width="260" /> | <img src="screenshots/batch-queue.png" width="260" /> |

---

## Features

### Multi-Format Import & Contextual Share-to-Nepi
- **Video Import**: Supports standard Android-compatible video formats (MP4, MOV, MKV, WebM, 3GP) using the Android Photo Picker.
- **Animated GIF & Animated WebP Import**: Decodes GIF87a/GIF89a and animated/static WebP files in a bounded-memory streaming pass while preserving per-frame variable delays, disposal methods, loop counts, and alpha transparency.
- **Photo Import**: Decodes JPEG, PNG, WebP, and HEIF/HEIC images with EXIF orientation normalization.
- **Contextual Share Chooser**: Receive single (`ACTION_SEND`) or multiple (`ACTION_SEND_MULTIPLE`) shares directly from your Gallery and choose the exact workflow matching your media (Compress for images; Import, Edit & Convert for GIF/WebP; Import Video or Compress for videos).

### Photo & Video Compression Studio
- **Lossless / Visually Lossless & Lossy Modes**: Supports lossless PNG / WebP images and bit-exact MP4 remux or high-efficiency visually-lossless video re-encoding, always enforcing a strict smaller-or-skip guarantee (`SKIPPED` if output is not smaller than the original).
- **Video Codecs (H.265 HEVC & H.264 AVC)**: Choose between H.265 and H.264 with side-by-side live size estimates so you can trade off compression ratio vs. compatibility, plus automatic hardware fallback detection.
- **Interactive Before/After Comparison & Inline Playback**: Play videos inline via `TextureView`, drag a interactive split slider to inspect visual differences, and watch live size estimates transition smoothly into a floating pill bubble while scrolling.
- **Transparent PNG → JPEG White Matte**: Composites transparent pixels onto white instead of black when exporting transparent photos to JPEG.
- **Result Cards & Scoped-Storage Replace Original**: Every completed job displays applied settings, original vs. compressed size, savings ratio, and an explicit post-job **Replace Original** button using Android Scoped Storage approval.

### Dual Animated Output Formats (GIF89a & Animated WebP)
- **Pure-Kotlin GIF89a Encoder**:
  - Median Cut color quantization with `Auto` (content-adaptive) and custom palette sizes from `2` to `256` colors.
  - Three dithering modes: `None`, `Ordered (Bayer 4×4)`, and `Floyd–Steinberg`.
  - Clean alpha transparency handling (including 100% semi-transparent frames) that excludes transparent pixels from palette clustering and dithering error diffusion.
- **Animated WebP Encoder**:
  - Quality presets (`Lossless`, `High`, `Balanced`, `Smaller`, and `Custom` lossy quality slider).
  - Compatibility-first full-canvas frame compositing and streaming binary inspection.

### Trimming, Freeform Crop, Motion & Resolution
- **Frame-Accurate Trimming**: Interactive timeline handles, frame-by-frame stepping, and direct timestamp editing.
- **Freeform & Locked Aspect Ratio Crop & Rotation**: Draggable corner/edge handles supporting `Original`, `Free` (unrestricted custom crop), `1:1`, `4:3`, `16:9`, `9:16`, numerical pixel crop dimensions, and 90° clockwise rotation.
- **Unrestricted Custom Resolution**: Presets (`Original`, `240p`, `360p`, `480p`) plus custom dimensions validated per format spec (`16383 px` max for WebP, `65535 px` max for GIF) so output never upscales past the source.
- **Timing & Motion Effects**: Preserve original source FPS / per-frame GIF timing by default, select manual/custom FPS, adjust playback speed (`0.25×` to `4.0×`), reverse playback, or create seamless ping-pong loops.

### AI Frame Interpolation & Seamless Looping (RIFE 4.9 ONNX)
- **AI Smooth Motion**: Optional `2×`, `3×`, `4×`, and Custom FPS frame interpolation powered by ONNX Runtime (`1.20.0`) with XNNPACK/NNAPI support, scene-cut guards, and duplicate-frame skipping across GIF, Animated WebP, and Video Compression.
- **Find Seamless Loop Inside Video**: Standalone loop finder under **Trim & Crop → Seamless Loop** that locates matching source frames and updates the trim boundary automatically without AI generation.
- **AI Loop Repair**: Optional RIFE-powered return transition (~200 ms scaled to output FPS) with automatic frame calculation, `100%` pixel-identical decoded endpoint enforcement, and post-export verification (`AiLoopRepairVerificationBadge`).
- **Shared A/B Comparison**: Unified `Original` / `Processed` switcher and synchronized timeline scrubber with real processing statistics and AI-generated frame highlighting.

### Live Preview, Target File Size Optimization Modes & Presets
- **Viewport-Aware Live Preview**: Switch between Original playback and rendered Live Output preview with transparency checkerboard support and accurate palette/dithering representation.
- **Target File Size Sliders & Priority Modes**: Available in both GIF/WebP Editor and Compress Media with quick presets, KB/MB unit toggles, and custom sliders — plus three **Optimization Modes**: **Automatic** (prioritizing quality ≥ 720p and FPS < 720p with ≥ 14 FPS / ≥ 240p floors), **Keep Resolution**, and **Lock FPS** (for video/animation workflows).
- **WebP-Aware Saved Presets**: Save, apply, rename, and delete custom presets across both single-file and batch workflows (persisting GIF and WebP output formats and quality settings).

### Batch Queue, History & Customization
- **Mixed Batch Conversion**: Queue videos, animated GIFs, and animated WebPs together with shared defaults, per-item custom overrides, one-tap **→ WebP / → GIF** format toggles directly on GIF/WebP rows, item reordering, single-item retry, cooperative cancellation, clear mixed failure/cancelled summaries, and completed-item cleanup.
- **Background Processing & Notifications**: Runs conversions reliably via Android WorkManager with throttled progress updates and action notifications.
- **Gallery Export & Local History**: Saves exports directly to `Pictures/Nepi Media Lab` (and `Movies/Nepi Media Lab` for videos) via Android MediaStore, tracks history locally in Room (SQLite v4), and supports quick view, share, and deletion.
- **Themes & Haptics**: Supports Dark, Light, and System themes along with configurable tactile haptic feedback.

---

## Privacy & Offline Architecture

- **On-Demand AI Model Download Only**: `android.permission.INTERNET` is used solely when you explicitly confirm downloading the optional ~20.46 MB `rife49.onnx` model (`SHA-256` verified into app-private storage).
- **100% On-Device Processing**: All media decoding, preview rendering, quantization, compression, encoding, RIFE inference, and QR code generation run locally — your media never leaves your device.
- **Zero Ads, Tracking, or Accounts**: No advertising SDKs, telemetry, analytics, or sign-in requirements.

---

## Cryptocurrency Donations

Nepi Media Lab is completely free and ad-free. Donations are entirely optional and do not unlock or restrict any features.

Nepi currently accepts:

| Cryptocurrency | Network | Receiving address |
|---|---|---|
| BTC | Bitcoin | `bc1q94hhvl2el957z5z5y0tuh2umra5gze2p2uyz07` |
| BNB | BNB Smart Chain (BEP20) | `0xcef301F37CBE1a97C8c9130d8401AE24da1072A2` |
| ETH | Ethereum Mainnet (ERC20) | `0xcef301F37CBE1a97C8c9130d8401AE24da1072A2` |
| USDT | Ethereum Mainnet (ERC20) | `0xcef301F37CBE1a97C8c9130d8401AE24da1072A2` |
| USDT | TRON (TRC20) | `TUUsKYeifSGDW8LUXhm1CabfxGSYbmjLvR` |

### Important transfer information

- Always select the correct cryptocurrency and network before sending.
- Never send an asset through a network that does not match the receiving instructions.
- BNB BEP20, ETH ERC20, and USDT ERC20 share the same EVM-compatible receiving address, but represent different assets and networks.
- Cryptocurrency transactions are generally irreversible.
- Never send private keys or wallet recovery phrases.

### In-app donation experience

The Android app provides:
- Locally generated QR codes.
- One-tap receiving-address copying.
- Explicit cryptocurrency and network labels.
- Transfer warnings.

---

## Installation (APK)

### Device Requirements
- **Android**: 7.0 (API Level 24) or higher
- **Storage**: At least 50 MB free internal storage plus space for exported animations

### Sideloading a Release APK
1. Download the signed APK (and `.sha256` checksum file, if provided) from the repository's **Releases** page.
2. *(Optional)* Verify the APK SHA-256 checksum:
   - **Linux / macOS**: `sha256sum <apk-filename>.apk` (or `shasum -a 256 <apk-filename>.apk`)
   - **Windows (PowerShell)**: `Get-FileHash .\<apk-filename>.apk -Algorithm SHA256`
3. Transfer or open the APK on your Android device and allow installation from your browser or file manager if prompted.
4. Install and launch **Nepi Media Lab**.

---

## Building from Source

### Prerequisites
- **Android Studio** (or command-line Android SDK tools)
- **JDK**: 17 or higher (for running Gradle / AGP 9)
- **Android SDK**: Platform 36 (`compileSdk = 36`, minor `1`) and Build-Tools

### 1. Clone and Configure SDK
```bash
git clone https://github.com/Nepimeshi/nepi-media-lab.git
cd nepi-media-lab
```
Create a local `local.properties` file pointing to your Android SDK (or set `ANDROID_HOME`):
```properties
sdk.dir=/path/to/your/android/sdk
```

### 2. Run Unit & Robolectric Tests
```bash
# Linux / macOS
./gradlew :app:testDebugUnitTest

# Windows
.\gradlew.bat :app:testDebugUnitTest
```

### 3. Build a Debug APK
```bash
# Linux / macOS
./gradlew :app:assembleDebug

# Windows
.\gradlew.bat :app:assembleDebug
```
Output APK: `app/build/outputs/apk/debug/app-debug.apk`

### 4. Build a Signed Release APK
Release signing reads keystore details strictly from environment variables (no credentials are committed to source):

```bash
# Linux / macOS
export KEYSTORE_PATH="/path/to/your/release-keystore.jks"
export STORE_PASSWORD="your-store-password"
export KEY_PASSWORD="your-key-password"
./gradlew :app:assembleRelease
```

```powershell
# Windows (PowerShell)
$env:KEYSTORE_PATH="C:\path\to\your\release-keystore.jks"
$env:STORE_PASSWORD="your-store-password"
$env:KEY_PASSWORD="your-key-password"
.\gradlew.bat :app:assembleRelease
```
Output APK: `app/build/outputs/apk/release/Nepi-Media-Lab-v{versionName}.apk`

---

## Technical Specifications

| Specification | Value |
| :--- | :--- |
| **Application Name** | Nepi Media Lab |
| **Application ID** | `com.nepimeshi.nepigiflab` |
| **Version** | `1.3.0` (`versionCode = 4`) |
| **Minimum SDK** | Android 7.0 (API Level 24) |
| **Target / Compile SDK** | Android 16 (API Level 36) |
| **Language & UI** | Kotlin, Jetpack Compose (Material 3) |
| **Persistence** | Room (SQLite v4) + Jetpack DataStore |
| **Background Execution** | Jetpack WorkManager |
| **Output Directory** | `Pictures/Nepi Media Lab` & `Movies/Nepi Media Lab` (MediaStore) |

---

## Changelog

Current release: **`v1.3.0` (`versionCode 4`)** — introduces **Nepi Media Lab** branding, bidirectional GIF ↔ Animated WebP conversion, Lossless/Lossy Photo & Video compression (`H.265` & `H.264`) with Before/After slider and Scoped Storage Replace Original, freeform `Free` cropping, slider-based Target File Size with **Automatic / Keep Resolution / Lock FPS** optimization modes, contextual Gallery Share chooser, one-tap Batch `→ WebP` / `→ GIF` toggles, WebP-aware Saved Presets (`Room v4`), and comprehensive QA stability fixes.

See [`CHANGELOG.md`](./CHANGELOG.md) for the full release and development history.

---

## License

No `LICENSE` file has been added to this repository yet. Please add a license before redistributing or accepting external contributions.
