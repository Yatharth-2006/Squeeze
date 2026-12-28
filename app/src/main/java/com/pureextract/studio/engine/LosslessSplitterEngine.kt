package com.pureextract.studio.engine

import android.content.Context
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import com.pureextract.studio.model.DECIMAL_MB
import com.pureextract.studio.model.NamingStyle
import com.pureextract.studio.model.SplitMode
import com.pureextract.studio.model.SplitPart
import com.pureextract.studio.model.VideoMetadata
import com.pureextract.studio.model.makeSerialPartName
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.nio.ByteBuffer
import kotlin.math.abs
import kotlin.math.max

/**
 * Zero-re-encode, keyframe-accurate MP4 splitter built directly on Android's
 * MediaExtractor + MediaMuxer. Preserves rotation, syncs audio per segment,
 * and enforces strict decimal MB caps with automatic midpoint GOP re-split.
 */
object LosslessSplitterEngine {

    private const val PACKET_OVERHEAD = 28L
    private const val CONTAINER_OVERHEAD = 160_000L
    private const val SAFETY_RATIO = 0.96

    private data class KeyframeMark(val timeUs: Long, val cumBytes: Long)
    private data class RangeIdx(val startIdx: Int, val endIdx: Int)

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
        val hardCapBytes = if (mode == SplitMode.MAX_SIZE_MB) (capMb.coerceAtLeast(0.5) * DECIMAL_MB).toLong() else 0L

        onProgress(5, "Indexing video keyframes…")
        val marks = mutableListOf<KeyframeMark>()
        var totalVideoBytes = 0L
        var totalAudioBytes = 0L
        var videoTrackIdx = -1
        var audioTrackIdx = -1
        var videoFormat: MediaFormat? = null
        var audioFormat: MediaFormat? = null

        val scanExtractor = MediaExtractor()
        try {
            scanExtractor.setDataSource(context, meta.uri, null)
            for (i in 0 until scanExtractor.trackCount) {
                val fmt = scanExtractor.getTrackFormat(i)
                val mime = fmt.getString(MediaFormat.KEY_MIME) ?: continue
                if (mime.startsWith("video/") && videoTrackIdx < 0) {
                    videoTrackIdx = i
                    videoFormat = fmt
                } else if (mime.startsWith("audio/") && audioTrackIdx < 0) {
                    audioTrackIdx = i
                    audioFormat = fmt
                }
            }
            require(videoTrackIdx >= 0 && videoFormat != null) { "No video track found in this file." }

            scanExtractor.selectTrack(videoTrackIdx)
            while (true) {
                ensureActive()
                val size = scanExtractor.sampleSize
                if (size < 0) break
                val flags = scanExtractor.sampleFlags
                val ts = scanExtractor.sampleTime
                if ((flags and MediaExtractor.SAMPLE_FLAG_SYNC) != 0) {
                    marks.add(KeyframeMark(ts, totalVideoBytes))
                }
                totalVideoBytes += size + PACKET_OVERHEAD
                if (!scanExtractor.advance()) break
            }

            if (audioTrackIdx >= 0) {
                scanExtractor.unselectTrack(videoTrackIdx)
                scanExtractor.selectTrack(audioTrackIdx)
                scanExtractor.seekTo(0L, MediaExtractor.SEEK_TO_CLOSEST_SYNC)
                while (true) {
                    ensureActive()
                    val size = scanExtractor.sampleSize
                    if (size < 0) break
                    totalAudioBytes += size + PACKET_OVERHEAD
                    if (!scanExtractor.advance()) break
                }
            }
        } finally {
            scanExtractor.release()
        }

        require(marks.isNotEmpty()) { "Could not locate sync keyframes in this video." }

        val audioScale = if (totalVideoBytes > 0) 1.0 + (totalAudioBytes.toDouble() / totalVideoBytes) else 1.0
        val initialRanges = if (mode == SplitMode.MAX_SIZE_MB) {
            val videoBudget = max(
                200_000L,
                (((hardCapBytes * SAFETY_RATIO) - CONTAINER_OVERHEAD) / audioScale).toLong()
            )
            buildGreedyRanges(marks, totalVideoBytes, videoBudget)
        } else {
            buildBalancedRanges(marks, totalVideoBytes, fixedParts.coerceIn(2, 99))
        }

        val queue = ArrayDeque(initialRanges)
        val rawParts = mutableListOf<Triple<File, Long, Long>>() // file, startMs, endMs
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
                audioTrackIdx = audioTrackIdx,
                videoFormat = videoFormat!!,
                audioFormat = audioFormat,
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
            rawParts.add(Triple(tmpFile, startUs / 1000L, minOf(meta.durationMs, endUs / 1000L)))
            doneCount++
        }

        val total = rawParts.size
        val parts = rawParts.mapIndexed { idx, (tmpFile, startMs, endMs) ->
            val name = makeSerialPartName(baseName, idx, total, namingStyle)
            val finalFile = File(outDir, name)
            if (tmpFile.renameTo(finalFile).not()) {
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

        val warning = if (gopOvershoots > 0) {
            "$gopOvershoots part(s) contain a single keyframe interval larger than $capMb MB. Use Compress to fit strictly under $capMb MB."
        } else null

        onProgress(100, "Done")
        SplitOutput(parts = parts, gopWarning = warning)
    }

    private fun rangeBytes(marks: List<KeyframeMark>, s: Int, e: Int, totalBytes: Long): Long {
        val sb = marks[s].cumBytes
        val eb = if (e < marks.size) marks[e].cumBytes else totalBytes
        return (eb - sb).coerceAtLeast(0L)
    }

    private fun buildGreedyRanges(marks: List<KeyframeMark>, totalBytes: Long, budget: Long): List<RangeIdx> {
        val out = mutableListOf<RangeIdx>()
        var s = 0
        while (s < marks.size) {
            var e = s + 1
            while (e < marks.size && rangeBytes(marks, s, e + 1, totalBytes) <= budget) {
                e++
            }
            out.add(RangeIdx(s, e))
            s = e
        }
        return out
    }

    private fun buildBalancedRanges(marks: List<KeyframeMark>, totalBytes: Long, targetParts: Int): List<RangeIdx> {
        val n = targetParts.coerceIn(1, marks.size)
        if (n == 1) return listOf(RangeIdx(0, marks.size))
        val out = mutableListOf<RangeIdx>()
        var s = 0
        for (p in 0 until n) {
            if (p == n - 1) {
                out.add(RangeIdx(s, marks.size))
                break
            }
            val remParts = n - p
            val ideal = rangeBytes(marks, s, marks.size, totalBytes) / remParts
            val maxEnd = marks.size - (remParts - 1)
            var bestE = s + 1
            var bestDiff = Long.MAX_VALUE
            for (e in (s + 1)..maxEnd) {
                val diff = abs(rangeBytes(marks, s, e, totalBytes) - ideal)
                if (diff < bestDiff) {
                    bestDiff = diff
                    bestE = e
                }
            }
            out.add(RangeIdx(s, bestE))
            s = bestE
        }
        return out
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

            // Copy video samples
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
                info.flags = flags
                muxer.writeSampleData(muxVideoTrack, buffer, info)
                wroteFirstVideo = true
                if (!extractor.advance()) break
            }

            // Copy audio samples aligned to video start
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
                    info.flags = extractor.sampleFlags
                    muxer.writeSampleData(muxAudioTrack, buffer, info)
                    if (!extractor.advance()) break
                }
            }
        } finally {
            extractor.release()
            if (muxerStarted) {
                try { muxer.stop() } catch (_: Exception) {}
            }
            muxer.release()
        }
    }
}
