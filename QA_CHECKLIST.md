# Nepi Media Lab — Persistent QA & Stability Checklist

Project path: `O:\nepi project\nepi gif lab`  
Package (`applicationId`): `com.nepimeshi.nepigiflab`  
Release signing config: **DO NOT MODIFY** keystore/signing configuration.

---

## 1. Automated Verification Commands

```powershell
# Full unit & Robolectric UI test suite (simulated Android environment)
.\gradlew.bat :app:testDebugUnitTest

# Compile Android instrumentation tests & run Android Lint
.\gradlew.bat :app:compileDebugAndroidTestKotlin :app:lintDebug

# Targeted regression suite for QA stability fixes
.\gradlew.bat :app:testDebugUnitTest --tests "com.example.QaStabilityRegressionRobolectricTest"
```

> **Note:** `:app:testDebugUnitTest` runs on Robolectric/JVM (simulated Android framework without hardware `MediaCodec` or Scoped Storage OEM system sheets). Real hardware codec, storage, and process-death tests require an instrumentation run on a physical device (`connectedDebugAndroidTest`) when explicitly authorized.

---

## 2. Format & Conversion Matrix

| Input Format | Output Format | Key Settings to Verify | Automated Test Coverage |
|---|---|---|---|
| MP4 / Video | GIF | Resolution (`ORIGINAL`, `720p`, `480p`, `360p`, `240p`, `Custom`), FPS (`Original`, `5–30`), Colors (`Auto`, `2–256`), Dithering, Crop (`Original`, fixed ratios, `Free`), Rotate, Speed, Reverse, Ping-pong | `GifStudioEngineRobolectricTest`, `GifOptimizationRobolectricTest`, `GradientAndColorQualityRobolectricTest` |
| MP4 / Video | Animated WebP | Lossy quality (`0–100`), Lossless WebP, crop, rotate, timing, RIFF/VP8X/ANIM/ANMF verification | `AnimatedWebPRobolectricTest` (mocked backend on JVM) + `NativeWebPAnimEncoderInstrumentedTest` (`androidTest`) |
| Animated GIF | GIF | Preserve variable frame delays, loop count, transparency, disposal methods | `GifToGifRobolectricTest` |
| Animated GIF | Animated WebP | Preserve frame delays, loop count, alpha transparency; Batch quick toggle `→ WebP` | `AnimatedWebPRobolectricTest`, `NepiGifLabUiRobolectricTest` |
| Animated WebP | GIF | Multi-frame decode, alpha preservation, Batch quick toggle `→ GIF` | `AnimatedWebPRobolectricTest`, `NepiGifLabUiRobolectricTest` |
| Static WebP | GIF / WebP | Static single-frame fallback | `AnimatedWebPRobolectricTest` |

---

## 3. Compression Matrix

| Workflow | Mode / Options | Constraints & Edge Checks | Test Coverage |
|---|---|---|---|
| Photo Compression | JPEG / WebP (Lossy), PNG / WebP (Lossless) | Strictly smaller-or-`SKIPPED` guard (never inflates file); EXIF orientation; video controls (FPS / H.265) hidden on image-only queues | `MediaCompressionRobolectricTest` |
| Video Compression | Lossy (`H.265 HEVC` / `H.264 AVC`) & Lossless remux | Hard floors: FPS `>= 14` (or `sourceFps` when source `< 14 FPS`), resolution `>= 240p`; quality prioritized before FPS at `>= 720p`; H.265 vs H.264 live size comparison; missing audio track support; odd dimensions rounded even; strided `MediaCodec` buffer handling | `MediaCompressionRobolectricTest`, `QaStabilityRegressionRobolectricTest` (hardware encoder requires physical device test) |
| Target-Size Sliders | Presets + Custom Slider (KB/MB) | Slider precision without typed text field; GIF + WebP target optimization | `TargetFileSizeRobolectricTest`, `QaStabilityRegressionRobolectricTest` |
| Preview & Replace Original | Before/After slider, Inline TextureView video playback, Floating Estimate Bubble | Smooth floating estimate bubble on scroll even when items added dynamically; explicit post-job Scoped Storage delete confirmation; rich completed stats card | `MediaCompressionRobolectricTest`, `QaStabilityRegressionRobolectricTest` |

---

## 4. Stress, Edge Case & Resilience Checklist

- [x] **0-byte & corrupted files**: `AnimatedGifFrameSource`, `AnimatedWebPFrameSource`, `ShareIntentParser` reject cleanly and clean temp files.
- [x] **Overflowing / malformed headers**: GIF `65535×65535` and WebP `VP8X` `16384×16384` rejected before buffer allocation (`QaStabilityRegressionRobolectricTest`).
- [x] **NaN / Infinity inputs**: `parseTimestampMs`, `NormalizedCropRect.clamped`, `GifConversionSettings.sanitized`, `BatchConversionScreen` / `ExportScreen` progress (`QaStabilityRegressionRobolectricTest`).
- [x] **Crop extreme aspect ratios**: Corner & edge handles clamped safely at boundaries (`QaStabilityRegressionRobolectricTest`).
- [x] **Transparency**: 100% semi-transparent frames detected (`FrameQuantizer.detectTransparency`) (`QaStabilityRegressionRobolectricTest`).
- [x] **Same-millisecond batch exports**: Atomic sequence suffix prevents filename collisions (`QaStabilityRegressionRobolectricTest`).
- [ ] **Real device `MediaCodec` H.264 / H.265 strided hardware encoder**: Verify on physical Android device (`VideoCompressionEngine.transcodeLossy` with odd aspect/4K portrait video & no-audio clip).
- [ ] **Scoped Storage `MediaStore.createDeleteRequest` & rotation**: Verify Replace Original confirmation dialog across configuration change on Android 11+ device.
- [ ] **Background Worker Process Death**: Start single/batch export, trigger `POST_NOTIFICATIONS` / notification "Cancel Queue" & "Retry", verify Room + WorkManager state consistency on device.
- [ ] **Large-file WebP / Video memory soak**: Export 300+ frame Lossless WebP and batch compress 10+ large photos/videos while profiling Android Studio Memory Profiler (native + graphics heap).
