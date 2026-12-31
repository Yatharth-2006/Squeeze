# pure extract studio v1.0.0

v1 is out.

the idea is simple: your videos should never leave your device just to fit under an 8.4 mb upload cap, get split cleanly at keyframes, or give up their original audio track.

this release takes the initial android prototype and the single-file browser studio, audits both line by line, fixes the real bugs, fills in the missing pieces, and puts them together as one clean, tested, offline release.

### what matters most in v1
- **actually private.** zero `INTERNET` permission on android. zero-network csp in `web/index.html`. no accounts, no telemetry, no backend.
- **actually honest.** if a video is too long for your mb cap, it tells you and points to lossless split. if hevc encoding isn't supported on your chip, it falls back to h.264 and says so. if a split gop exceeds your cap, it flags it in red.
- **actually complete.** batch queue, real trim slider with preview frames, multi-track & multi-format 0%-loss audio (`.m4a`, `.aac`, `.mp3`, `.ogg`, `.flac`, `.wav`), inline audio preview, live compression estimates, measured ssim/psnr, split-slider frame comparison, on-disk split renaming, recent outputs history, and share-sheet integration.
- **actually tested.** core math and binary header builders moved into pure jvm-testable kotlin (`PureExtractLogic.kt`) with junit 4 tests, strict lint, and automated ci builds.

### downloads & verification
- android debug apk (`PureExtractStudio-debug-apk`) and unsigned release apk (`PureExtractStudio-release-unsigned-apk`) are built directly by github actions from source.
- web studio lives at `web/index.html` — open locally in any modern chromium browser.
- full audit notes: see `AUDIT.md`.

### known limits
- lossless split cuts on keyframes only.
- opus `.ogg` muxing requires android 10+.
- ci release apk is unsigned; bring your own keystore if redistributing broadly.

if you find a bug on specific hardware, open an issue with the device model and codec info. that helps more than anything else.
