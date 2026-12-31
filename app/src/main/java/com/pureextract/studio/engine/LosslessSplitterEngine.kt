package com.pureextract.studio.engine

import android.content.Context
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import com.pureextract.studio.model.DECIMAL_MB
import com.pureextract.studio.model.NamingStyle
import com.pureextract.studio.model.PureExtractLogic
import com.pureextract.studio.model.PureExtractLogic.KeyframeMark
import com.pureextract.studio.model.PureExtractLogic.RangeIdx
import com.pureextract.studio.model.SplitMode
import com.pureextract.studio.model.SplitPart
import com.pureextract.studio.model.VideoMetadata
import com.pureextract.studio.model.makeSerialPartName
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.nio.ByteBuffer
import kotlin.math.max

/**
 * Zero-re-encode, keyframe-accurate MP4 splitter built directly on Android's
 * MediaExtractor + MediaMuxer. Preserves rotation, syncs audio per segment,
 * guards against unsupported muxer codecs, enforces strict decimal MB caps
 * with automatic midpoint GOP re-split, and supports safe on-disk renaming.
 */
object LosslessSplitterEngine {

    private const val PACKET_OVERHEAD = 28L
    private const val CONTAINER_OVERHEAD = 160_000L
    private const val SAFETY_RATIO = 0.96

    private val SUPPORTED_MP4_VIDEO = setOf("video/avc", "video/hevc", "video/mp4v-es", "video/3gpp")
    private val SUPPORTED_MP4_AUDIO = setOf("audio/mp4a-latm", "audio/3gpp", "audio/amr-wb")

    data class SplitOutput(
        val parts: List<SplitPart>,
        val gopWarning: String?
    )

    suspend fun split(
        context: Context,
        meta: VideoMetadata,
        mode: SplitMode,
        capMb: Double,
        fixedParts: Int,
        baseName: String,
        namingStyle: NamingStyle,
        onProgress: (Int, String) -> Unit
    ): SplitOutput = withContext(Dispatchers.IO) {
        val outDir = File(context.cacheDir, "studio_outputs/split_${System.currentTimeMillis()}").apply { mkdirs() }
        val hardCapBytes = if (mode == SplitMode.MAX_SIZE_MB) (capMb.coerceIn(0.5, 2000.0) * DECIMAL_MB).toLong() else 0L

        try {
            onProgress(5, "Indexing video keyframes…")
            val marks = mutableListOf<KeyframeMark>()
            var totalVideoBytes = 0L
            var totalAudioBytes = 0L
            var videoTrackIdx = -1
            var audioTrackIdx = -1
            var videoFormat: MediaFormat? = null
            var audioFormat: MediaFormat? = null
            var dropAudioForMp4 = false

            val scanExtractor = MediaExtractor()
            try {
                scanExtractor.setDataSource(context, meta.uri, null)
                for (i in 0 until scanExtractor.trackCount) {
                    val fmt = scanExtractor.getTrackFormat(i)
                    val mime = fmt.getString(MediaFormat.KEY_MIME)?.lowercase() ?: continue
                    if (mime.startsWith("video/") && videoTrackIdx < 0) {
                        videoTrackIdx = i
                        videoFormat = fmt
                    } else if (mime.startsWith("audio/") && audioTrackIdx < 0) {
                        audioTrackIdx = i
                        audioFormat = fmt
                    }
                }
                require(videoTrackIdx >= 0 && videoFormat != null) { "No video track found in this file." }

                val vMime = videoFormat!!.getString(MediaFormat.KEY_MIME)?.lowercase().orEmpty()
                if (vMime !in SUPPORTED_MP4_VIDEO) {
                    throw UnsupportedOperationException(
                        "Lossless MP4 splitting supports H.264 / HEVC / MPEG-4 video. " +
                            "This file uses ${PureExtractLogic.friendlyCodecName(vMime)} — use Shrink first to convert to H.264 MP4."
                    )
                }

                val aMime = audioFormat?.getString(MediaFormat.KEY_MIME)?.lowercase()
                if (aMime != null && aMime !in SUPPORTED_MP4_AUDIO) {
                    dropAudioForMp4 = true
                }

                val api26FallbackBuf = if (android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.P) {
                    ByteBuffer.allocateDirect(4 * 1024 * 1024)
                } else null

                scanExtractor.selectTrack(videoTrackIdx)
                while (true) {
                    ensureActive()
                    val size = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.P) {
                        scanExtractor.sampleSize
                    } else {
                        api26FallbackBuf!!.clear()
                        scanExtractor.readSampleData(api26FallbackBuf, 0).toLong()
                    }
                    if (size < 0) break
                    val flags = scanExtractor.sampleFlags
                    val ts = scanExtractor.sampleTime
                    if ((flags and MediaExtractor.SAMPLE_FLAG_SYNC) != 0) {
                        marks.add(KeyframeMark(ts, totalVideoBytes))
                    }
                    totalVideoBytes += size + PACKET_OVERHEAD
                    if (!scanExtractor.advance()) break
                }

                if (audioTrackIdx >= 0 && !dropAudioForMp4) {
                    scanExtractor.unselectTrack(videoTrackIdx)
                    scanExtractor.selectTrack(audioTrackIdx)
                    scanExtractor.seekTo(0L, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
                    while (true) {
                        ensureActive()
                        val size = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.P) {
                            scanExtractor.sampleSize
                        } else {
                            api26FallbackBuf!!.clear()
                            scanExtractor.readSampleData(api26FallbackBuf, 0).toLong()
                        }
                        if (size < 0) break
                        totalAudioBytes += size + PACKET_OVERHEAD
                        if (!scanExtractor.advance()) break
                    }
                }
            } finally {
                try { scanExtractor.release() } catch (_: Exception) {}
            }

            require(marks.isNotEmpty()) { "Could not locate sync keyframes in this video." }

            val effectiveAudioIdx = if (dropAudioForMp4) -1 else audioTrackIdx
            val effectiveAudioFmt = if (dropAudioForMp4) null else audioFormat

            val audioScale = if (totalVideoBytes > 0) 1.0 + (totalAudioBytes.toDouble() / totalVideoBytes) else 1.0
            val initialRanges = if (mode == SplitMode.MAX_SIZE_MB) {
                val videoBudget = max(
                    200_000L,
                    (((hardCapBytes * SAFETY_RATIO) - CONTAINER_OVERHEAD) / audioScale).toLong()
                )
                PureExtractLogic.buildGreedySplitRanges(marks, totalVideoBytes, videoBudget)
            } else {
                PureExtractLogic.buildBalancedSplitRanges(marks, totalVideoBytes, fixedParts.coerceIn(2, 99))
            }

            val queue = ArrayDeque(initialRanges)
            val rawParts = mutableListOf<Triple<File, Long, Long>>()
            var gopOvershoots = 0
            var doneCount = 0

            while (queue.isNotEmpty()) {
                ensureActive()
                val r = queue.removeFirst()
                val pct = 15 + ((doneCount.toDouble() / max(1, doneCount + queue.size + 1)) * 82.0).toInt()
                onProgress(pct.coerceIn(15, 97), "Muxing part ${rawParts.size + 1} (0% loss)…")

                val startUs = marks[r.startIdx].timeUs
                val endUs = if (r.endIdx < marks.size) marks[r.endIdx].timeUs else (meta.durationMs * 1000L + 500_000L)
                val tmpFile = File(outDir, "tmp_part_${rawParts.size + 1}_${System.nanoTime()}.mp4")

                muxSegment(
                    context = context,
                    meta = meta,
                    videoTrackIdx = videoTrackIdx,
                    audioTrackIdx = effectiveAudioIdx,
                    videoFormat = videoFormat!!,
                    audioFormat = effectiveAudioFmt,
                    startUs = startUs,
                    endUs = endUs,
                    hasNextBoundary = r.endIdx < marks.size,
                    outFile = tmpFile
                )

                // Post-mux hard-cap safety net: re-split at midpoint keyframe if a part exceeds cap
                if (hardCapBytes > 0L && tmpFile.length() > hardCapBytes && (r.endIdx - r.startIdx) > 1) {
                    tmpFile.delete()
                    val mid = r.startIdx + (r.endIdx - r.startIdx) / 2
                    queue.addFirst(RangeIdx(mid, r.endIdx))
                    queue.addFirst(RangeIdx(r.startIdx, mid))
                    continue
                }
                if (hardCapBytes > 0L && tmpFile.length() > hardCapBytes) gopOvershoots++
                rawParts.add(Triple(tmpFile, (startUs / 1000L).coerceAtLeast(0L), minOf(meta.durationMs, endUs / 1000L)))
                doneCount++
            }

            val total = rawParts.size
            val parts = rawParts.mapIndexed { idx, (tmpFile, startMs, endMs) ->
                val name = makeSerialPartName(baseName, idx, total, namingStyle)
                val finalFile = File(outDir, name)
                if (!tmpFile.renameTo(finalFile)) {
                    tmpFile.copyTo(finalFile, overwrite = true)
                    tmpFile.delete()
                }
                SplitPart(
                    index = idx,
                    total = total,
                    file = finalFile,
                    filename = name,
                    sizeBytes = finalFile.length(),
                    startMs = startMs,
                    endMs = endMs,
                    overCap = hardCapBytes > 0L && finalFile.length() > hardCapBytes
                )
            }

            val warnings = buildList {
                if (marks.size == 1) {
                    add("This video only has 1 keyframe, so it cannot be split without re-encoding. Use Shrink to reduce size.")
                }
                if (gopOvershoots > 0) {
                    add("$gopOvershoots part(s) contain a single keyframe interval larger than $capMb MB. Use Shrink to fit strictly under $capMb MB.")
                }
                if (dropAudioForMp4) {
                    add("Audio track (${PureExtractLogic.friendlyCodecName(audioFormat?.getString(MediaFormat.KEY_MIME))}) isn't MP4-muxable and was omitted from split parts. Extract it in the Audio tab first.")
                }
            }

            onProgress(100, "Done")
            SplitOutput(parts = parts, gopWarning = warnings.takeIf { it.isNotEmpty() }?.joinToString(" "))
        } catch (ce: CancellationException) {
            outDir.deleteRecursively()
            throw ce
        } catch (e: Exception) {
            outDir.deleteRecursively()
            throw e
        }
    }

    /**
     * Safely renames split part files on disk using two-phase temporary names so switching
     * between PREFIX / SUFFIX / PART_OF never collides or drops files.
     */
    suspend fun renamePartsOnDisk(
        parts: List<SplitPart>,
        baseName: String,
        namingStyle: NamingStyle
    ): List<SplitPart> = withContext(Dispatchers.IO) {
        if (parts.isEmpty()) return@withContext emptyList()
        val staged = parts.map { p ->
            val targetName = makeSerialPartName(baseName, p.index, p.total, namingStyle)
            if (!p.file.exists() || p.file.name == targetName) {
                Triple(p, targetName, p.file)
            } else {
                val tmp = File(p.file.parentFile, ".ren_${System.nanoTime()}_${p.index}.mp4")
                val moved = p.file.renameTo(tmp)
                Triple(p, targetName, if (moved) tmp else p.file)
            }
        }
        staged.map { (p, targetName, currentFile) ->
            if (!currentFile.exists()) {
                p.copy(filename = targetName)
            } else {
                val targetFile = File(currentFile.parentFile, targetName)
                if (currentFile.absolutePath != targetFile.absolutePath) {
                    if (targetFile.exists()) targetFile.delete()
                    val finalFile = if (currentFile.renameTo(targetFile)) targetFile else currentFile
                    p.copy(file = finalFile, filename = targetName)
                } else {
                    p.copy(filename = targetName)
                }
            }
        }
    }

    private fun muxSegment(
        context: Context,
        meta: VideoMetadata,
        videoTrackIdx: Int,
        audioTrackIdx: Int,
        videoFormat: MediaFormat,
        audioFormat: MediaFormat?,
        startUs: Long,
        endUs: Long,
        hasNextBoundary: Boolean,
        outFile: File
    ) {
        val extractor = MediaExtractor()
        val muxer = MediaMuxer(outFile.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        var muxerStarted = false
        try {
            extractor.setDataSource(context, meta.uri, null)
            if (meta.rotationDegrees != 0) muxer.setOrientationHint(meta.rotationDegrees)

            val muxVideoTrack = muxer.addTrack(videoFormat)
            val muxAudioTrack = if (audioTrackIdx >= 0 && audioFormat != null) muxer.addTrack(audioFormat) else -1
            muxer.start()
            muxerStarted = true

            val buffer = ByteBuffer.allocateDirect(2 * 1024 * 1024)
            val info = MediaCodec.BufferInfo()

            extractor.selectTrack(videoTrackIdx)
            extractor.seekTo(startUs, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
            var baseVideoUs: Long? = null
            var wroteFirstVideo = false

            while (true) {
                val sampleSize = extractor.readSampleData(buffer, 0)
                if (sampleSize < 0) break
                val ts = extractor.sampleTime
                val flags = extractor.sampleFlags
                val isSync = (flags and MediaExtractor.SAMPLE_FLAG_SYNC) != 0

                if (hasNextBoundary && ts >= endUs - 500L && isSync && wroteFirstVideo) break
                if (!wroteFirstVideo && ts < startUs - 500L) {
                    if (!extractor.advance()) break
                    continue
                }
                if (baseVideoUs == null) baseVideoUs = ts

                info.offset = 0
                info.size = sampleSize
                info.presentationTimeUs = (ts - baseVideoUs).coerceAtLeast(0L)
                info.flags = mapSampleFlagsToBufferFlags(flags)
                muxer.writeSampleData(muxVideoTrack, buffer, info)
                wroteFirstVideo = true
                if (!extractor.advance()) break
            }

            if (muxAudioTrack >= 0) {
                extractor.unselectTrack(videoTrackIdx)
                extractor.selectTrack(audioTrackIdx)
                val aStartUs = baseVideoUs ?: startUs
                extractor.seekTo(aStartUs, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
                while (true) {
                    val sampleSize = extractor.readSampleData(buffer, 0)
                    if (sampleSize < 0) break
                    val ts = extractor.sampleTime
                    if (ts < aStartUs - 25_000L) {
                        if (!extractor.advance()) break
                        continue
                    }
                    if (hasNextBoundary && ts >= endUs - 500L) break

                    info.offset = 0
                    info.size = sampleSize
                    info.presentationTimeUs = (ts - aStartUs).coerceAtLeast(0L)
                    info.flags = mapSampleFlagsToBufferFlags(extractor.sampleFlags)
                    muxer.writeSampleData(muxAudioTrack, buffer, info)
                    if (!extractor.advance()) break
                }
            }
        } finally {
            try { extractor.release() } catch (_: Exception) {}
            if (muxerStarted) {
                try { muxer.stop() } catch (_: Exception) {}
            }
            try { muxer.release() } catch (_: Exception) {}
        }
    }
}
