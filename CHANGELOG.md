# changelog

## v1.0.0 — 2026-12-31

first complete release of pure extract studio (android app + zero-server web studio).

### added
- **android batch queue:** multi-select picker (`OpenMultipleDocuments`) and `ACTION_SEND_MULTIPLE` share-sheet support for sequential shrink or audio extraction with per-item status and batch summary.
- **real trim controls:** dual-handle `RangeSlider` with debounced thumbnail frame previews and one-tap full-length reset.
- **archive hq quality slider:** 40–96% quality slider with approximate crf readout.
- **live compression plan & estimate:** pre-encode size, bitrate, resolution, and advisor message before running the encoder.
- **quality metrics & split preview:** async on-device luminance ssim and psnr measurement plus interactive original vs. compressed split-slider frame comparison (20% / 50% / 80%).
- **multi-track, format-aware lossless audio:** track picker plus `.m4a`, raw adts `.aac`, `.mp3`, `.wav`, `.ogg` (opus api 29+), and `.flac` extraction.
- **inline audio preview:** offline `MediaPlayer` control with play/pause and scrub bar.
- **custom split mb cap:** decimal mb input field alongside quick platform chips, plus reset-sent action and over-cap row highlighting.
- **recent outputs history:** persisted across launches with save, share, delete, and automatic cache pruning (`2 GB` cap).
- **adaptive launcher icon** and **share-sheet entry points** (`VIEW`, `SEND`, `SEND_MULTIPLE`).
- **unit test suite (`PureExtractLogicTest`)** and strict `lintDebug` gate in ci.
- **audited web studio (`web/index.html`)** with zero-network csp, safe dom creation, reduced-motion & focus-visible styles, and bug fixes.
- **release automation:** gradle wrapper + ci builds debug/unsigned release apks and publishes github releases on `v*` tags.
- **documentation:** rewritten `README.md`, `AUDIT.md`, `RELEASE_NOTES.md`, and mit `LICENSE`.

### fixed
- `reencodeTighter()` now uses trimmed clip duration instead of full source duration.
- structured coroutine cancellation (`CancellationException` is no longer swallowed).
- split base-name and naming-style changes now rename actual files on disk safely (two-phase temp rename, debounced with mutex).
- `saveToDownloads()` handles api 26–28 permission gating and cleans up orphaned `MediaStore` pending rows on failure.
- `autoOptimize` now respects explicit user resolution caps (`min(userCap, autoCap)`).
- hevc capability probing via `MediaCodecList` with explicit h.264 fallback notice.
- rotation-aware display dimensions across inspection, advisor, and scaling.
- `LosslessSplitterEngine` guards non-mp4 codecs, warns on single-keyframe inputs, fixes audio byte-scan seek mode, and cleans partial folders on error/cancel.
- fixed decimal and multi-digit text field cursor/reset bugs in shrink and split panels.
- wrapped chip rows in `FlowRow` to prevent narrow-screen clipping and replaced dead `AssistChip(onClick = {})` badges.
- synced edge-to-edge system bar icon contrast on light/dark theme toggle.
- guarded footer browser intent against `ActivityNotFoundException`.
- web studio: fixed decimal mb suggestion, trimmed savings comparison, batch audio toast wording, queue error status on single-mode failure, and `<video>` pause before reload.

### security & privacy
- confirmed zero `INTERNET` permission in `AndroidManifest.xml`.
- added zero-network `Content-Security-Policy` to `web/index.html`.
- eliminated all raw `innerHTML` metadata/history interpolation in `web/index.html`.
- added filename sanitization blocking path traversal and null bytes across exports.
