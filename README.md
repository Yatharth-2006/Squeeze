# pure extract studio

media tools should not need a server.

every time you want to send a 120 mb phone video over chat, or strip the original audio out of a clip without destroying it, most tools ask you to upload your private footage to somebody else's computer, wait in a queue, pay a subscription, or install ffmpeg wrapped in ads.

that is absurd. modern phones already have hardware video encoders and fast flash storage. pure extract studio runs 100% on-device.

built by [Yatharth](https://github.com/Yatharth-2006).

---

## what v1.0.0 ships

two zero-server tools in one repository:

1. **android app (`app/`)** — native kotlin + jetpack compose + material 3 + android media3 transformer.
2. **web studio (`web/index.html`)** — single self-contained html file using webcodecs and binary mp4/ebml parsers. zero external requests.

the android app declares **zero `INTERNET` permission** in `AndroidManifest.xml`. the web studio ships a strict `Content-Security-Policy` blocking every network request (`http`, `https`, `ws`). privacy here is enforced by the platform, not a privacy policy.

---

## the three primitives

### 1. shrink (hardware video compression)
- picks a target decimal mb limit (`Antigravity ≤8.4 MB`, `Discord ≤9.5 MB`, `WhatsApp ≤15 MB`, `Email ≤20 MB`, `Custom MB`) or `Archive HQ` (quality-based vbr with approximate crf readout).
- computes an overhead-aware bitrate budget before encoding.
- probes device hevc encoder support via `MediaCodecList` and falls back to h.264 cleanly if unavailable.
- downscales only when bitrate-per-pixel drops below a sharpness floor — and honors explicit resolution caps even with auto-optimize enabled.
- auto-retries tighter in one pass if a hardware encoder overshoots the cap.
- trims with a dual-handle range slider and live preview frame thumbnails.
- measures **real luminance ssim and psnr** after encoding, paired with an interactive **original vs. compressed split-slider** frame comparison.
- flags when a video is too long for a target cap and offers a one-tap handoff to lossless split.

### 2. split (zero-re-encode keyframe mp4 splitting)
- indexes sync keyframes directly via `MediaExtractor` and remuxes segments via `MediaMuxer` with zero quality loss.
- two modes: **max mb per part** (decimal mb) and **fixed parts (2–99)**.
- post-mux midpoint gop re-split safety net: if an estimated segment lands over the cap, it automatically splits at the midpoint keyframe and re-muxes.
- guards against non-mp4-muxable video codecs upfront instead of crashing inside `MediaMuxer`.
- live base-name and serial naming (`01_name.mp4`, `name_01.mp4`, `name_part01_of_N.mp4`) with two-phase **on-disk renaming** so shared files always match what you see.
- interactive sent checklist (`X/N marked sent`), batch save, and one-tap copyable numbered upload note.

### 3. audio (0%-loss stream copy)
- copies raw encoded audio frames without decoding or transcoding.
- multi-track selection (shows language, codec, sample rate, channels, bitrate).
- format-aware extraction:
  - `AAC` → `.m4a` (container) or raw `.aac` (adts header framing parsed from `csd-0`)
  - `MP3` → raw `.mp3` frames
  - `PCM` → `.wav` (canonical 44-byte riff header patched with exact byte counts)
  - `Opus` → `.ogg` (native `MUXER_OUTPUT_OGG` on android 10+)
  - `FLAC` → raw `.flac` (prepends `fLaC` + streaminfo header if stripped by extractor)
  - `AMR / ALAC` → `.m4a`
- inline `MediaPlayer` preview right inside the result card.

---

## what else is in v1

- **batch queue** — select multiple videos at once (or share multiple videos directly from gallery/photos via `ACTION_SEND_MULTIPLE`), run shrink or audio extraction sequentially, see per-item status and total savings.
- **share-sheet integration** — `ACTION_VIEW`, `ACTION_SEND`, and `ACTION_SEND_MULTIPLE` accept videos straight from other apps.
- **recent outputs history** — persisted metadata for fast re-save, share, or delete, with automatic cache pruning (`2 GB` cap plus stale temp cleanup).
- **light default, dark toggle** — material 3 light theme (`#0B57D0` seed) with full tonal surface container hierarchy and synced edge-to-edge system bar icons.
- **unit-tested core logic** — all bitrate planning, trim math, filename sanitization, serial naming, split range partitioning, adts/wav binary header builders, and ssim/psnr calculations live in `PureExtractLogic.kt` (zero android dependencies) and are verified on the jvm.

---

## android vs. web studio

| capability | android app (`app/`) | web studio (`web/index.html`) |
| --- | --- | --- |
| offline enforcement | zero `INTERNET` permission | strict zero-network csp meta tag |
| video compression | Media3 Transformer (H.264 / HEVC) | WebCodecs direct + hybrid + MediaRecorder fallback |
| lossless keyframe split | yes (decimal mb cap + gop re-split) | no |
| audio extraction | `.m4a`, `.aac`, `.mp3`, `.ogg`, `.flac`, `.wav` | `.m4a`, `.aac`, `.mp3`, `.opus`, `.flac`, `.wav` |
| multi-track audio | yes | yes |
| batch queue | yes (shrink + audio) | yes (compress + audio) |
| trim preview | dual slider + frame thumbnails | start/end inputs + playhead preview |
| ssim / psnr | yes (3-frame luma average) | yes (async post-encode) |
| before / after compare | frame split-slider (20% / 50% / 80%) | live synced `<video>` split-slider + 2× zoom |
| recent outputs history | persisted across launches | in-session |

---

## project layout

```text
PureExtractStudio/
├── app/
│   ├── src/main/
│   │   ├── AndroidManifest.xml                  # zero INTERNET permission
│   │   ├── java/com/pureextract/studio/
│   │   │   ├── MainActivity.kt                  # share intents + edge-to-edge theme sync
│   │   │   ├── model/
│   │   │   │   ├── StudioModels.kt              # immutable ui & domain state
│   │   │   │   └── PureExtractLogic.kt          # pure jvm-testable math & binary headers
│   │   │   ├── engine/
│   │   │   │   ├── MediaInspector.kt            # multi-track, rotation, fps, container probe
│   │   │   │   ├── VideoCompressorEngine.kt     # media3 transformer + hevc fallback + retry
│   │   │   │   ├── LosslessSplitterEngine.kt    # keyframe mp4 muxer + safe disk rename
│   │   │   │   ├── AudioExtractorEngine.kt      # format-aware 0%-loss stream copy
│   │   │   │   └── QualityMetrics.kt            # luminance ssim/psnr + frame extractor
│   │   │   ├── viewmodel/StudioViewModel.kt     # batch queue, debounce rename, cancellation
│   │   │   ├── ui/
│   │   │   │   ├── StudioScreen.kt              # material 3 compose interface
│   │   │   │   ├── PreviewWidgets.kt            # split slider, trim thumb, audio player
│   │   │   │   └── theme/Theme.kt               # m3 light/dark tonal color schemes
│   │   │   └── util/FileExportUtils.kt          # mediastore export, api 26-28 guard, cache prune
│   │   └── res/                                 # adaptive icon, fileprovider paths, strings
│   └── src/test/java/com/pureextract/studio/
│       └── PureExtractLogicTest.kt              # junit 4 unit test suite
├── web/
│   └── index.html                               # audited zero-server browser studio
├── .github/workflows/build-apk.yml              # tests, lint, debug + unsigned release apk, tag release
├── AUDIT.md                                     # security, correctness, and ux audit log
├── CHANGELOG.md                                 # version history
├── RELEASE_NOTES.md                             # v1.0.0 launch notes
└── LICENSE                                      # mit
```

---

## how to build and run

### android app
requirements: jdk 17+, android sdk 35 (comes pre-configured in android studio ladybug / 2024.2+ or ci).

```bash
git clone https://github.com/Yatharth-2006/PureExtractStudio.git
cd PureExtractStudio
./gradlew testDebugUnitTest lintDebug assembleDebug
```

output apk: `app/build/outputs/apk/debug/app-debug.apk`.
you can also download the prebuilt apk directly from the latest github release or actions artifact.

### web studio
open `web/index.html` in a modern chromium-based browser (chrome, edge, brave) or serve locally. no build step, no npm, no backend.

---

## honest limitations

better to state these clearly than pretend they don't exist:

- **lossless split granularity is bounded by keyframes.** if a source video has a single giant gop larger than your target mb cap, zero-re-encode splitting cannot shrink it below that gop size. use shrink first.
- **hardware encoders vary by silicon.** some android phones overshoot requested bitrate on very short clips or lack an hevc hardware encoder. v1 probes hevc capability, falls back to h.264, and retries tighter once — it does not bundle a software x264 binary (that would bloat the apk and kill battery life).
- **opus `.ogg` lossless muxing needs android 10+ (api 29).** older devices get a clear error message instead of a silent crash.
- **release apk in ci is unsigned.** sign with your own keystore before publishing to a store or distributing outside trusted sideloading.
- **no cloud sync, no accounts, no analytics.** that is a feature, not an omission.

---

## what comes next (if worth building)

- hardware-safe audio transcode fallback option (opt-in only, never silent) for exotic codecs in mp4 split mode.
- live `<video>` playback in the android split-compare view (currently frame-based at 20% / 50% / 80% to keep apk size small without pulling in full exoplayer ui).
- reproducible signed release workflow via repository secrets.

---

## license

mit. see [LICENSE](LICENSE).
