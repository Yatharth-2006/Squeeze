# PureExtract Studio (Kotlin / Jetpack Compose Android App)

Developed by **Yatharth** ([https://github.com/Yatharth-2006](https://github.com/Yatharth-2006)).

100% on-device video compressor, lossless keyframe MP4 splitter, and 0%-loss audio extractor.

## Privacy Guarantee
`AndroidManifest.xml` intentionally declares **zero `INTERNET` permission** — Android itself enforces that no video or audio can ever be uploaded off the device.

## Architecture
- **UI**: Jetpack Compose + Material Design 3 Light Default (`#0B57D0` seed) with Dark Theme toggle (`StudioScreen.kt`, `Theme.kt`).
- **Hardware Video Compression**: `VideoCompressorEngine.kt` uses AndroidX **Media3 Transformer** (`H.264` / `HEVC`) with platform size caps (Antigravity ≤8.4 MB, Discord ≤9.5 MB, WhatsApp ≤15 MB, Email ≤20 MB, Archive HQ, Custom MB), smart resolution capping, trim, audio mute, and overhead-aware 1-pass auto-retry tighter.
- **Lossless Keyframe Splitting**: `LosslessSplitterEngine.kt` uses native `MediaExtractor` + `MediaMuxer` for zero-re-encode keyframe-accurate MP4 splitting under a strict decimal MB cap (with post-mux midpoint GOP re-split safety net), serial numbering (`01_name.mp4`, `name_01.mp4`, `name_part01_of_N.mp4`), and an interactive sent checklist.
- **0%-Loss Audio Extraction**: `AudioExtractorEngine.kt` performs bit-exact `MediaExtractor` + `MediaMuxer` stream copy into `.m4a`.
- **Export & Share**: `FileExportUtils.kt` saves directly to `Downloads/PureExtractStudio` via Scoped Storage (`MediaStore`) and shares via `FileProvider`.

## How to Build & Run
1. Unzip `PureExtractStudio_Android.zip` and open the folder in **Android Studio Ladybug (2024.2+)** or newer.
2. Let Gradle sync (requires JDK 17 and Android SDK 35).
3. Run on a physical Android device (Android 8.0+ / API 26+) to test hardware MediaCodec encoding.
