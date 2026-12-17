# Changelog

All notable changes to **Nepi Media Lab** (formerly *Nepi GIF Lab*) are documented in this file.

---

## v1.3.8 (`versionCode 12`)

### Added
- **Shared RIFE 4.9 ONNX AI Frame Interpolation Engine (`FrameInterpolationEngine`, `AnimatedFrameSequenceProcessor`)**: On-device frame interpolation powered by ONNX Runtime (`1.20.0`) with scene-cut and duplicate-frame guards, 32px edge-replication padding, and XNNPACK/NNAPI provider support.
- **Lazy In-App Model Management (`InterpolationModelManager`, `AiModelDownloadDialog`)**: Downloads the pinned `rife49.onnx` model (~20.46 MB, MIT) into app-private storage (`filesDir/models/rife49.onnx`) only after explicit user confirmation, with HTTP `Range` resume, progress reporting, cancellation, retry, and strict SHA-256 verification.
- **AI Smooth Motion**: Optional `2x`, `3x`, `4x`, and `Custom FPS` interpolation across GIF, Animated WebP, and Video Compression (`VideoCompressionEngine`), keeping image-only compression free of video-only controls.
- **Seamless Loop Finder & AI Loop Repair**: Added standalone **Find Seamless Loop Inside Video** button and optional **AI Loop Repair** inside **Trim & Crop → Seamless Loop** (`~200 ms` FPS-scaled transition, `100%` pixel-identical decoded first and final frames, and `AiLoopRepairVerificationBadge`).
- **Unified Presentation Timeline & Shared A/B Comparison (`PresentationTimeline`, `SharedAbComparisonCard`)**: Cumulative error-diffusion timing for GIF (10 ms) and WebP (1 ms), plus Original / Processed switching and synchronized scrubbing.
- **Attribution**: Added `THIRD_PARTY_NOTICES.md` for `rife49.onnx` (`edgetools/rife`, MIT) and `onnxruntime-android` (MIT).

---

## v1.3.0 (`versionCode 4`)

### Added
- **Photo & Video Compression Suite**: Added `PhotoCompressionEngine`, `VideoCompressionEngine`, `MediaCompressionSettings`, `CompressionPreviewRenderer`, and `CompressScreen` supporting Lossless, Visually Lossless, and Lossy compression across images (WebP Lossless / PNG Lossless / JPEG / WebP) and videos (`H.265 HEVC` and `H.264 AVC` with automatic fallback detection and comparative size estimates).
- **Compression UX & Before/After Preview**: Added inline `TextureView` video playback, interactive draggable Before/After comparison slider, live estimated size bar that animates into a floating scroll pill bubble, rich post-job stats cards, and Scoped-Storage-compliant **Replace Original** actions.
- **Bidirectional GIF ↔ Animated WebP Support**: Added `AnimatedWebPFrameSource` for animated/static WebP decoding and conversion in Editor and Batch (`GIF → WebP`, `WebP → GIF`), plus one-tap `→ WebP` / `→ GIF` format toggle chips directly on batch queue items.
- **Target File Size Sliders & Priority Modes**: Replaced typed target-size inputs with KB/MB sliders across both Editor and Compress Media, and added **Automatic**, **Keep Resolution**, and **Lock FPS** optimization modes (`>= 14 FPS` and `>= 240p` floors, quality prioritized at/above 720p).
- **Freeform Custom Crop**: Added `AspectRatioPreset.FREE` allowing unrestricted custom cropping in Editor.
- **Contextual Gallery Share Chooser**: Added `ShareActionChooserSheet` (`ShareIntentParser` + `MainActivity`) showing Compress for photos, Import/Edit/Convert for GIF/WebP, Import/Compress for videos, and clear excluded-item notices for mixed shares.
- **QA Regression Suites & Checklist**: Added `QaStabilityRegressionRobolectricTest`, `ProductQualityRegressionRobolectricTest`, and `QA_CHECKLIST.md`.

### Changed
- Rebranded UI, notifications, and release APK naming (`Nepi-Media-Lab-v{versionName}.apk`) to **Nepi Media Lab** with gallery export folders `Pictures/Nepi Media Lab` and `Movies/Nepi Media Lab` while preserving `applicationId = "com.nepimeshi.nepigiflab"`.
- Upgraded `ConversionPresetEntity` and `GifStudioDatabase` to schema **v4** (`MIGRATION_3_4`) so saved custom presets persist WebP output format and quality settings cleanly.
- Filtered compression settings and target-size copy strictly by media type (hiding video FPS/codec controls and `Lock FPS` on image-only queues).
- Updated Batch Queue header, summary card, empty CTA (`Add Files to Convert`), format-aware Open/Share content descriptions, and `BatchConversionWorker` (`Result.failure()` when all items fail).

### Fixed
- Fixed share-intent cancellation drop in `MainActivity` and added `intent.data` fallback + temp-file cleanup on 0-byte/failed shares.
- Fixed lossless compression inflating already-optimal photos or mislabeling visually-lossless fallback outputs; enforced strict smaller-or-skip (`SKIPPED`) checks in both photo and video compression, and added white matte compositing for transparent PNG/WebP → JPEG compression.
- Fixed critical/high stability bugs including crop resize empty-range `coerceIn` crashes, native `Surface` leaks in video preview players, stale `derivedStateOf` floating bubble capture, main-thread GIF frame rotation, synchronous `Bitmap.recycle()` RenderThread races, `TargetFileSizeOptimizer` crashes (`fps < 5` / `colors < 16`), oversized GIF/WebP header integer-overflow/OOM risks, `AnimatedWebPInspector` heap `readBytes()` OOMs, `MediaCodec` strided input sizing & EOS stall loops, `NaN` progress crashes, and configuration-change loss of confirmation/share sheet states.

---

## v1.2.6 (`versionCode 3`)

### Changed
- Migrated Android `applicationId` and Gradle `namespace` from `com.aistudio.gifstudio.vqxkrm` / `com.example` to `com.nepimeshi.nepigiflab`.
- Updated `AndroidManifest.xml` component class names and generated `R` / `BuildConfig` imports for clean resolution under `com.nepimeshi.nepigiflab` while preserving `${applicationId}.fileprovider`.
- Updated `README.md` with the new Application ID, version metadata, and verified cryptocurrency donation addresses and transfer guidance.

> **Upgrade note:** Because `applicationId` changed from `com.aistudio.gifstudio.vqxkrm` to `com.nepimeshi.nepigiflab`, Android treats `v1.2.6` as a distinct app installation from earlier pre-release test builds.

---

## v1.2.5 (`versionCode 2`)

### Changed
- Restored the `release` Gradle signing configuration and added AGP 9.1.1-compatible automatic versioned release APK naming (`Nepi-GIF-Lab-v{versionName}.apk`).

---

## Pre-release Development History (`1.0`, `versionCode 1`)

#### Core Offline Video-to-GIF Studio
- Built the native Android UI in Kotlin and Jetpack Compose (Material 3) with a charcoal dark theme, lavender accents, and custom Nepi mascot branding.
- Implemented `VideoFrameSource` for local video frame extraction and `GifConversionEngine` + `Gif89aStreamEncoder` for streaming, pure-Kotlin GIF89a export directly on-device with zero network permissions.
- Added interactive timeline trimming, frame-by-frame stepping, numerical timestamp input, draggable crop box with aspect ratio presets (`Original`, `1:1`, `4:3`, `16:9`, `9:16`), 90° clockwise rotation, unrestricted custom resolution (clamped to source dimensions), speed control (`0.25×`–`4.0×`), reverse playback, and ping-pong looping.
- Added MediaStore export to `Pictures/Nepi GIF Lab`, Room SQLite conversion history (`GifStudioDatabase`), external viewer opening, system share sheet integration, and WorkManager background processing (`GifConversionWorker`).

#### Animated GIF-to-GIF Import & Alpha Transparency
- Added `AnimatedGifFrameSource` for memory-bounded indexed decoding of animated GIF87a and GIF89a files, preserving variable per-frame delays, disposal methods, and NETSCAPE2.0 loop counts.
- Added full alpha transparency preservation across GIF-to-GIF re-encoding, excluding transparent pixels from color clustering and error diffusion, plus an adaptive transparency checkerboard in previews and PNG history thumbnails for transparent outputs.

#### Color Quantization, Palette & Frame Optimization
- Added `FrameQuantizer` and `GifFrameOptimizer` with Median Cut color quantization (`Auto` and custom `2`–`256` colors) and three dithering modes (`None`, `Ordered Bayer 4×4`, and `Floyd–Steinberg`).
- Added real-time LZW-sampled output size estimation (`GifSizeEstimator`).

#### Saved Presets & Target File Size Optimizer
- Added `ConversionPresetStorage` and preset management UI (`PresetSelectorComponents`) allowing users to save, apply, rename, and delete reusable conversion presets across single-file and batch workflows.
- Added `TargetFileSizeOptimizer` and `TargetFileSizeSheet` to analyze source media against target size limits (such as chat/platform upload caps) and recommend resolution, FPS, palette, or WebP quality adjustments.

#### Batch Conversion Queue & Notifications
- Added mixed Video + Animated GIF batch conversion (`BatchConversionScreen`, `BatchConversionWorker`, `BatchQueueStorage`, `BatchSizeEstimator`) with queue persistence, per-item custom settings overrides, item reordering, single-item retry, cooperative cancellation, and completed-item cleanup.
- Added rich WorkManager progress and completion notifications with quick actions (`ConversionNotificationHelper`, `ConversionActionReceiver`).

#### Share-to-Nepi Intents, Themes & Haptics
- Added `ShareIntentParser` and Android `ACTION_SEND` / `ACTION_SEND_MULTIPLE` intent filters so videos and GIFs can be shared directly from gallery or messaging apps into the editor or batch queue.
- Added Dark, Light, and System theme modes (`SettingsBottomSheet`, `UserPreferencesRepository`) and subtle semantic haptic feedback (`StudioHaptics`) with a user preference toggle.

#### Animated WebP Export & Cross-App Compatibility
- Added Animated WebP export support (`WebPConversionEngine`) alongside GIF89a, with quality presets (`Lossless`, `High`, `Balanced`, `Smaller`, and `Custom`), transparency support, and format-aware gallery/history handling.
- Updated Animated WebP frame encoding to use a compatibility-first full-canvas compositing pipeline so exported animations preserve crisp quality and reliable playback across Android gallery viewers, messaging platforms, and upload tools.

#### Live Preview Quality & Accuracy Improvements
- Upgraded `LiveGifPreviewRenderer` to use viewport-aware preview resolution rather than low-resolution thumbnails, preserving crispness, aspect ratio, alpha transparency, frame timing, and accurate quantized/dithered output representation while keeping memory usage bounded.

#### Optional Support Section & GitHub Preparation
- Added a subtle, non-intrusive **Support Nepi** card on the home screen opening a dedicated `SupportNepiScreen` for optional direct cryptocurrency donations.
- Implemented centralized public address configuration (`DonationConfig`) and a zero-dependency, 100% offline ISO/IEC 18004 QR code generator (`OfflineQrCodeGenerator`) with one-tap clipboard copy and explicit per-network transfer warnings.
- Prepared repository documentation (`README.md`, `CHANGELOG.md`) and hardened `.gitignore` for public GitHub publication.
