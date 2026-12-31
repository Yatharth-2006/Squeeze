# audit — pure extract studio v1.0.0

this document records every correctness bug, security issue, lifecycle leak, and ux gap identified before v1.0.0, what was changed, how it was verified, and what residual trade-offs remain.

no fluff. only things actually inspected and fixed.

---

## 1. privacy & security audit

### android (`app/`)
- **network surface:** `AndroidManifest.xml` declares **zero `INTERNET` permission** and `allowBackup="false"`. verified post-edit. the only external navigation is an explicit `Intent.ACTION_VIEW` to the github repository when the user taps the footer link, wrapped in `try/catch (ActivityNotFoundException)`.
- **legacy storage permission:** added `WRITE_EXTERNAL_STORAGE` with `android:maxSdkVersion="28"` solely so android 8–9 devices can export to `Downloads/PureExtractStudio`. android 10+ continues to request zero storage permissions via scoped `MediaStore`.
- **path traversal / unsafe filenames:** `PureExtractLogic.sanitizeBaseName` and `sanitizeFilename` strip directory separators (`/`, `\`), null bytes, `..` segments, and control/special characters, and cap length before writing to cache or `MediaStore`.
- **fileprovider scope:** `res/xml/file_paths.xml` exposes only `studio_outputs/` subdirectories inside app-private storage, never root cache or files directories.
- **share intents:** incoming `ACTION_VIEW`, `ACTION_SEND`, and `ACTION_SEND_MULTIPLE` read only the provided content uri through `ContentResolver` without assuming file paths.

### web studio (`web/index.html`)
- **offline guarantee:** added a strict `<meta http-equiv="Content-Security-Policy">` (`default-src 'none'; script-src 'unsafe-inline'; style-src 'unsafe-inline'; img-src blob: data:; media-src blob: data:; connect-src blob: data:; font-src data:;`). even if a bug ever tried to call `fetch()` or load an external asset, the browser blocks it.
- **dom injection hardening:** replaced raw `innerHTML` template interpolations in `renderAudioInspector`, `renderVideoCompressor`, and `renderHistory` with explicit `document.createElement` + `textContent` (`fillMetaRow` helper). zero dynamic strings flow through `innerHTML`.

---

## 2. correctness bugs found & fixed

| area | issue found pre-v1 | fix in v1.0.0 |
| --- | --- | --- |
| `StudioViewModel.reencodeTighter()` | used `meta.durationSec` instead of trimmed clip length, computing a drastically low bitrate on trimmed videos | computes retry bitrate from `CompressionResult.clipDurationSec` via `PureExtractLogic.computeTighterRetryBitrate()` |
| `StudioViewModel` coroutines | `catch (e: Exception)` swallowed `CancellationException`, breaking structured cancellation | explicitly rethrows `CancellationException` in every coroutine catch block |
| `StudioViewModel` split rename | `updateSplitBaseName` and `updateSplitNaming` changed only UI strings; `Share` still sent the old filename on disk | added debounced mutex-guarded two-phase on-disk rename (`LosslessSplitterEngine.renamePartsOnDisk`) |
| `FileExportUtils.saveToDownloads` | silently failed on api 26–28 (missing permission/check) and leaked `IS_PENDING = 1` rows on api 29+ copy errors | returns typed `ExportResult` (`Saved`, `NeedsLegacyPermission`, `Failed`), deletes orphaned `MediaStore` rows in `catch` |
| `VideoCompressorEngine` | ignored user `resolutionCap` when `autoOptimize` was enabled; did not probe hevc encoder support; did not swap display dimensions for 90°/270° rotation | picks `min(userCap, autoCap)`, probes `MediaCodecList` for hevc with clean h.264 fallback notice, computes rotation-aware display dimensions |
| `LosslessSplitterEngine` | could crash inside `MediaMuxer` on non-mp4 video/audio codecs (e.g. vp9/opus); used `SEEK_TO_CLOSEST_SYNC` on audio byte scan; kept partial output dirs on cancel | checks codec allow-lists upfront, warns on single-keyframe files and omitted non-mp4 audio, switches to `SEEK_TO_PREVIOUS_SYNC`, deletes partial output dirs on error/cancel |
| `AudioExtractorEngine` | hardcoded `.m4a` via mp4 `MediaMuxer`; failed on mp3/pcm/opus/flac and ignored additional audio tracks | multi-track aware + format-aware lossless extraction: `.m4a`, raw adts `.aac`, `.mp3`, `.wav`, `.ogg` (opus api 29+), `.flac`; deletes partial files on error/cancel |
| `StudioScreen` text fields | `remember(opts.preset, opts.customMb)` and `remember(state.splitPartsCount)` reset decimal/multi-digit input mid-keystroke | keyed draft state strictly on mode/preset so typing `12.5` or `12` works naturally with inline error state |
| `StudioScreen` pro controls | label promised trim controls that did not exist in the ui | added real dual-handle `RangeSlider` trim control with debounced preview frame thumbnails and reset |
| `StudioScreen` layout & a11y | wide `NamingStyle` chip row could clip on compact phones; metadata used dead `AssistChip(onClick = {})`; footer browser intent lacked `ActivityNotFoundException` catch | switched chip groups to `FlowRow`, replaced dead chips with static tonal badges, guarded footer intent with clipboard fallback |
| `MainActivity` | unused imports; ignored share intents; dark mode did not update system bar icon contrast | cleaned imports, added `VIEW`/`SEND`/`SEND_MULTIPLE` handling, synced `SystemBarStyle` on theme toggle |
| cache growth | repeated runs accumulated unbounded files in `cacheDir/studio_outputs` | added `FileExportUtils.pruneCache()` keeping active/history outputs and capping unreferenced cache at `2 GB` |
| `web/index.html` decimal mb | `suggestedMb` divided by `1024 * 1024` (mib) while platform presets target decimal mb | aligned to `1_000_000` |
| `web/index.html` trim savings | compared trimmed output bytes against full untrimmed source size | compares against proportional trimmed source reference bytes |
| `web/index.html` batch/error state | single-mode compression failure did not flag queue chip as error; audio batch toast reported "saved %" | flags queue errors cleanly and reports total extracted audio size for audio batches |
| `web/index.html` player hygiene | split `<video>` players did not pause before reloading new sources | calls `pause()` cleanly before swapping sources |
| `PureExtractLogic.sanitizeBaseName` (caught by unit test) | did not strip directory prefixes before removing extensions | takes leaf filename via `replace('\\', '/').substringAfterLast('/')` first |
| `LosslessSplitterEngine` (caught by `lintDebug`) | called `MediaExtractor.getSampleSize()` (API 28+) with `minSdk = 26` | guards on `Build.VERSION_CODES.P`, falls back to reusable `readSampleData` buffer on API 26–27 |
| `AudioExtractorEngine` & `LosslessSplitterEngine` (caught by `lintDebug`) | passed `MediaExtractor.SAMPLE_FLAG_*` directly into `MediaCodec.BufferInfo.flags` (collision: `SAMPLE_FLAG_PARTIAL_FRAME == BUFFER_FLAG_END_OF_STREAM == 4`) | added `mapSampleFlagsToBufferFlags()` in `MediaFlags.kt` |
| `AndroidManifest.xml` (caught by `lintDebug`) | `ACTION_VIEW` filter lacked explicit URI schemes and Android 12+ `dataExtractionRules` | added `content`/`file` schemes and `res/xml/data_extraction_rules.xml` excluding all cloud/device transfer |

---

## 3. verification performed

- **jvm unit tests (`PureExtractLogicTest.kt`):** 14/14 passing on github actions — covers traversal/filename sanitization, serial naming padding, decimal formatting, time formatting, rotation dimension swaps, trim-aware retry bitrate, auto-optimize + explicit resolution cap, split recommendation advisor, greedy & balanced keyframe split ranges, adts `csd-0` parsing & 7-byte header encoding, 44-byte riff wav header construction, and windowed ssim/psnr metrics.
- **android lint & build:** enforced on github actions via `gradle testDebugUnitTest lintDebug assembleDebug assembleRelease --no-daemon` (`abortOnError = true`).
- **web studio syntax check:** verified extracted `<script>` with `node --check` and `new Function`.

---

## 4. residual risks & honest trade-offs

- **non-keyframe cuts:** lossless splitting cannot cut mid-gop without re-encoding. the app warns clearly instead of lying.
- **encoder quirks:** android `MediaCodec` bitrate control varies across chipsets; one automatic tighter retry handles most overshoots, not all pathological vbr clips.
- **unsigned ci release apk:** `.github/workflows/build-apk.yml` produces a debug apk and an unsigned release apk so no private signing key is ever committed to git.
- **android preview widget:** split comparison uses real decoded frames (at 20%, 50%, 80%) rather than two synchronized hardware video decoders to keep apk size small and avoid decoder exhaustion on mid-range phones.
