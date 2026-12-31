package com.pureextract.studio.model

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Locale
import kotlin.math.ceil
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Pure, framework-free core logic for PureExtract Studio so all bitrate planning,
 * naming, sanitization, binary header builders, splitting ranges, and quality math
 * can be deterministically verified on the JVM via unit tests.
 */
object PureExtractLogic {

    data class KeyframeMark(val timeUs: Long, val cumBytes: Long)
    data class RangeIdx(val startIdx: Int, val endIdx: Int)

    private val AAC_SAMPLE_RATES = intArrayOf(
        96000, 88200, 64000, 48000, 44100, 32000,
        24000, 22050, 16000, 12000, 11025, 8000, 7350
    )

    fun sanitizeBaseName(raw: String, maxLen: Int = 80): String {
        val leaf = raw.replace('\\', '/').substringAfterLast('/')
        val noExt = leaf.substringBeforeLast('.', missingDelimiterValue = leaf)
        return sanitizeToken(noExt, maxLen).ifBlank { "video" }
    }

    fun sanitizeFilename(raw: String, fallbackExt: String = "", maxLen: Int = 120): String {
        val leaf = raw.replace('\\', '/').substringAfterLast('/')
        val dot = leaf.lastIndexOf('.')
        val stem: String
        val ext: String
        if (dot > 0 && dot < leaf.lastIndex) {
            stem = sanitizeToken(leaf.substring(0, dot), maxLen - 12)
            ext = leaf.substring(dot + 1).replace(Regex("[^A-Za-z0-9]"), "").take(10)
        } else {
            stem = sanitizeToken(leaf, maxLen - 12)
            ext = fallbackExt.replace(Regex("[^A-Za-z0-9]"), "").take(10)
        }
        val cleanStem = stem.ifBlank { "output" }
        return if (ext.isNotEmpty()) "$cleanStem.$ext" else cleanStem
    }

    private fun sanitizeToken(raw: String, maxLen: Int): String {
        return raw
            .replace("..", "_")
            .replace(Regex("[/\\\\\\u0000]"), "_")
            .replace(Regex("[^A-Za-z0-9._-]"), "_")
            .replace(Regex("_+"), "_")
            .trim('.', '_', '-', ' ')
            .take(maxLen.coerceAtLeast(8))
    }

    fun makeSerialPartName(base: String, indexZero: Int, total: Int, style: NamingStyle): String {
        val clean = sanitizeToken(base, 72).ifBlank { "video" }
        val safeTotal = total.coerceAtLeast(1)
        val safeIdx = indexZero.coerceIn(0, safeTotal - 1)
        val width = max(2, safeTotal.toString().length)
        val num = (safeIdx + 1).toString().padStart(width, '0')
        val tot = safeTotal.toString().padStart(width, '0')
        return when (style) {
            NamingStyle.PREFIX -> "${num}_${clean}.mp4"
            NamingStyle.SUFFIX -> "${clean}_${num}.mp4"
            NamingStyle.PART_OF -> "${clean}_part${num}_of_${tot}.mp4"
        }
    }

    fun formatDecimalBytes(bytes: Long): String {
        val safe = bytes.coerceAtLeast(0L)
        if (safe < 1000L) return "$safe B"
        val units = arrayOf("KB", "MB", "GB", "TB")
        var v = safe / 1000.0
        var idx = 0
        while (v >= 1000.0 && idx < units.lastIndex) {
            v /= 1000.0
            idx++
        }
        return String.format(Locale.US, if (v >= 100) "%.1f %s" else "%.2f %s", v, units[idx])
    }

    fun formatTimeSec(sec: Double): String {
        val total = sec.toLong().coerceAtLeast(0L)
        val h = total / 3600
        val m = (total % 3600) / 60
        val s = total % 60
        return if (h > 0) String.format(Locale.US, "%d:%02d:%02d", h, m, s)
        else String.format(Locale.US, "%d:%02d", m, s)
    }

    fun formatBitrate(bps: Int): String {
        if (bps <= 0) return "—"
        return if (bps >= 1_000_000) String.format(Locale.US, "%.2f Mbps", bps / 1_000_000.0)
        else "${bps / 1000} kbps"
    }

    fun friendlyCodecName(mime: String?): String = when (mime?.lowercase(Locale.US)) {
        "video/avc" -> "H.264"
        "video/hevc" -> "H.265 / HEVC"
        "video/x-vnd.on2.vp9" -> "VP9"
        "video/x-vnd.on2.vp8" -> "VP8"
        "video/av01" -> "AV1"
        "video/mp4v-es" -> "MPEG-4"
        "audio/mp4a-latm" -> "AAC"
        "audio/mpeg" -> "MP3"
        "audio/opus" -> "Opus"
        "audio/flac" -> "FLAC"
        "audio/raw" -> "PCM"
        "audio/alac" -> "ALAC"
        "audio/vorbis" -> "Vorbis"
        "audio/3gpp" -> "AMR-NB"
        "audio/amr-wb" -> "AMR-WB"
        null -> "None"
        else -> mime.substringAfter('/').uppercase(Locale.US)
    }

    fun computeDisplayDimensions(width: Int, height: Int, rotationDegrees: Int): Pair<Int, Int> {
        val norm = ((rotationDegrees % 360) + 360) % 360
        return if (norm == 90 || norm == 270) height to width else width to height
    }

    fun evenDim(value: Int): Int {
        val rounded = (value / 2) * 2
        return rounded.coerceAtLeast(160)
    }

    fun qualityToCrfApprox(qualityPct: Int): Int {
        val q = qualityPct.coerceIn(40, 96)
        return (35.0 - (q - 40) * (17.0 / 56.0)).roundToInt().coerceIn(18, 35)
    }

    fun computeTighterRetryBitrate(
        actualBytes: Long,
        targetCapBytes: Long,
        usedVideoBps: Int,
        clipDurationSec: Double,
        headroomRatio: Double = 0.90,
        minBps: Int = 140_000
    ): Int {
        val safeDur = clipDurationSec.coerceAtLeast(0.3)
        val estVideoBytes = ((usedVideoBps / 8.0) * safeDur).toLong()
        val fixedOverhead = max(0L, actualBytes - estVideoBytes)
        val availVideoBytes = max(80_000L, (targetCapBytes * headroomRatio).toLong() - fixedOverhead)
        return ((availVideoBytes * 8.0) / safeDur).roundToInt().coerceAtLeast(minBps)
    }

    fun computeTrimRangeMs(trimStartSec: Double, trimEndSec: Double, durationMs: Long): Pair<Long, Long> {
        val safeDurMs = durationMs.coerceAtLeast(300L)
        val startMs = (trimStartSec.coerceAtLeast(0.0) * 1000.0).toLong()
            .coerceIn(0L, (safeDurMs - 300L).coerceAtLeast(0L))
        val rawEndMs = if (trimEndSec > 0.3) (trimEndSec * 1000.0).toLong() else safeDurMs
        val endMs = rawEndMs.coerceIn((startMs + 300L).coerceAtMost(safeDurMs), safeDurMs)
        return startMs to endMs
    }

    fun computeCompressionPlan(
        srcSizeBytes: Long,
        durationMs: Long,
        width: Int,
        height: Int,
        rotationDegrees: Int,
        fps: Float,
        audioBitrateBps: Int,
        hasAudio: Boolean,
        options: CompressionOptions,
        overrideVideoBps: Int? = null
    ): CompressionPlan {
        val (trimStartMs, trimEndMs) = computeTrimRangeMs(options.trimStartSec, options.trimEndSec, durationMs)
        val clipDurSec = ((trimEndMs - trimStartMs) / 1000.0).coerceAtLeast(0.3)
        val targetMb = options.effectiveTargetMb
        val targetCapBytes = if (targetMb != null) (targetMb * DECIMAL_MB).toLong() else 0L
        val audioBps = if (options.muteAudio || !hasAudio) 0 else audioBitrateBps.coerceAtLeast(32_000)
        val safeFps = fps.takeIf { it in 10f..120f }?.toDouble() ?: 30.0

        val (rawDispW, rawDispH) = computeDisplayDimensions(
            width.coerceAtLeast(320),
            height.coerceAtLeast(240),
            rotationDegrees
        )
        val srcShort = min(rawDispW, rawDispH)

        val videoBps = overrideVideoBps ?: if (targetCapBytes > 0L) {
            val audioBytes = ((audioBps / 8.0) * clipDurSec).toLong()
            val headroom = max(48_000L, (targetCapBytes * 0.09).toLong())
            val availVideoBytes = max((targetCapBytes * 0.18).toLong(), targetCapBytes - audioBytes - headroom)
            ((availVideoBytes * 8.0) / clipDurSec).roundToInt().coerceIn(150_000, 28_000_000)
        } else {
            val pixels = rawDispW.toDouble() * rawDispH.toDouble()
            val bpp = 0.045 + (options.qualityPct.coerceIn(40, 96) - 40) / 56.0 * 0.12
            val codecFactor = if (options.codec == VideoCodecOption.HEVC) 0.72 else 1.0
            (pixels * safeFps * bpp * codecFactor).roundToInt().coerceIn(300_000, 32_000_000)
        }

        // Respect explicit user cap even when autoOptimize is on (pick the smaller short side).
        val userShortCap = options.resolutionCap.maxShortSide
        val autoShortCap = if (options.autoOptimize && targetCapBytes > 0L) {
            val codecBoost = if (options.codec == VideoCodecOption.HEVC) 1.32 else 1.0
            val estBpp = (videoBps.toDouble() * codecBoost) / (rawDispW.toDouble() * rawDispH.toDouble() * safeFps)
            when {
                estBpp >= 0.042 -> null
                srcShort > 1080 -> 1080
                srcShort > 720 -> 720
                else -> 480
            }
        } else {
            null
        }

        val resolvedShort = when {
            userShortCap != null && autoShortCap != null -> min(userShortCap, autoShortCap)
            userShortCap != null -> userShortCap
            else -> autoShortCap
        }

        val (targetW, targetH, downscaled) = if (resolvedShort != null && srcShort > resolvedShort) {
            val scale = resolvedShort.toDouble() / srcShort.toDouble()
            Triple(evenDim((rawDispW * scale).roundToInt()), evenDim((rawDispH * scale).roundToInt()), true)
        } else {
            Triple(evenDim(rawDispW), evenDim(rawDispH), false)
        }

        val estContainerOverhead = max(40_000L, (clipDurSec * 4_500.0).toLong())
        val estTotalBytes = (((videoBps + audioBps) / 8.0) * clipDurSec).toLong() + estContainerOverhead
        val refSrcBytes = if (durationMs > 0L && (trimEndMs - trimStartMs) < durationMs - 250L) {
            (srcSizeBytes.toDouble() * ((trimEndMs - trimStartMs).toDouble() / durationMs)).toLong().coerceAtLeast(1L)
        } else {
            srcSizeBytes.coerceAtLeast(1L)
        }
        val estSavingsPct = ((1.0 - estTotalBytes.toDouble() / refSrcBytes) * 100.0)

        val estBppFinal = videoBps.toDouble() / (targetW.toDouble() * targetH.toDouble() * safeFps)
        val suggestedParts = if (targetCapBytes > 0L) {
            ceil(refSrcBytes / (targetCapBytes * 0.92)).toInt().coerceAtLeast(2)
        } else 2

        val recommendSplit = targetCapBytes > 0L && refSrcBytes > targetCapBytes && estBppFinal < 0.032
        val advisorMessage = when {
            targetCapBytes > 0L && refSrcBytes <= targetCapBytes ->
                "Already fits under ${String.format(Locale.US, "%.1f", targetMb)} MB (${formatDecimalBytes(refSrcBytes)})."
            recommendSplit ->
                "Very tight for ${String.format(Locale.US, "%.1f", targetMb)} MB. Lossless split into ~$suggestedParts parts preserves full sharpness."
            targetCapBytes > 0L ->
                "Fits cleanly under ${String.format(Locale.US, "%.1f", targetMb)} MB at ${targetW}×${targetH} (${formatBitrate(videoBps)})."
            else ->
                "Archive HQ target: ${targetW}×${targetH} at ~${formatBitrate(videoBps)} (CRF ~${qualityToCrfApprox(options.qualityPct)})."
        }

        return CompressionPlan(
            trimStartMs = trimStartMs,
            trimEndMs = trimEndMs,
            clipDurationSec = clipDurSec,
            targetCapBytes = targetCapBytes,
            targetVideoBps = videoBps,
            audioBps = audioBps,
            targetWidth = targetW,
            targetHeight = targetH,
            downscaled = downscaled,
            estimatedTotalBytes = estTotalBytes,
            estimatedSavingsPct = estSavingsPct,
            advisorMessage = advisorMessage,
            recommendSplit = recommendSplit,
            suggestedSplitParts = suggestedParts
        )
    }

    fun buildGreedySplitRanges(marks: List<KeyframeMark>, totalBytes: Long, budget: Long): List<RangeIdx> {
        if (marks.isEmpty()) return emptyList()
        val safeBudget = budget.coerceAtLeast(1L)
        val out = mutableListOf<RangeIdx>()
        var s = 0
        while (s < marks.size) {
            var e = s + 1
            while (e < marks.size && rangeBytes(marks, s, e + 1, totalBytes) <= safeBudget) {
                e++
            }
            out.add(RangeIdx(s, e))
            s = e
        }
        return out
    }

    fun buildBalancedSplitRanges(marks: List<KeyframeMark>, totalBytes: Long, targetParts: Int): List<RangeIdx> {
        if (marks.isEmpty()) return emptyList()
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
                val diff = kotlin.math.abs(rangeBytes(marks, s, e, totalBytes) - ideal)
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

    private fun rangeBytes(marks: List<KeyframeMark>, s: Int, e: Int, totalBytes: Long): Long {
        val sb = marks[s].cumBytes
        val eb = if (e < marks.size) marks[e].cumBytes else totalBytes
        return (eb - sb).coerceAtLeast(0L)
    }

    /**
     * Parses AAC AudioSpecificConfig (csd-0) into (audioObjectType, sampleRateIndex, channelConfig).
     * Returns null if malformed or unsupported for raw ADTS framing.
     */
    fun parseAacSpecificConfig(csd0: ByteArray): Triple<Int, Int, Int>? {
        if (csd0.size < 2) return null
        val b0 = csd0[0].toInt() and 0xFF
        val b1 = csd0[1].toInt() and 0xFF
        val aot = (b0 ushr 3) and 0x1F
        val freqIdx = ((b0 and 0x07) shl 1) or ((b1 ushr 7) and 0x01)
        val chanCfg = (b1 ushr 3) and 0x0F
        if (aot !in 1..4 || freqIdx !in 0..12 || chanCfg !in 1..7) return null
        return Triple(aot, freqIdx, chanCfg)
    }

    fun aacSampleRateFromIndex(idx: Int): Int =
        if (idx in AAC_SAMPLE_RATES.indices) AAC_SAMPLE_RATES[idx] else 48000

    /**
     * Builds a 7-byte ADTS header for a raw AAC frame payload.
     */
    fun buildAdtsHeader(frameLength: Int, audioObjectType: Int, sampleRateIdx: Int, channelConfig: Int): ByteArray {
        val fullLen = (frameLength + 7).coerceIn(7, 8191)
        val profile = (audioObjectType - 1).coerceIn(0, 3)
        val srIdx = sampleRateIdx.coerceIn(0, 12)
        val ch = channelConfig.coerceIn(0, 7)
        return byteArrayOf(
            0xFF.toByte(),
            0xF1.toByte(),
            (((profile shl 6) or (srIdx shl 2) or (ch ushr 2)) and 0xFF).toByte(),
            ((((ch and 3) shl 6) or (fullLen ushr 11)) and 0xFF).toByte(),
            ((fullLen ushr 3) and 0xFF).toByte(),
            ((((fullLen and 7) shl 5) or 0x1F) and 0xFF).toByte(),
            0xFC.toByte()
        )
    }

    /**
     * Builds a canonical 44-byte RIFF WAVE header for raw uncompressed PCM.
     */
    fun buildWavHeader(pcmDataBytes: Long, sampleRate: Int, channels: Int, bitsPerSample: Int = 16): ByteArray {
        val safeRate = sampleRate.coerceAtLeast(8000)
        val safeCh = channels.coerceIn(1, 8)
        val safeBits = bitsPerSample.coerceIn(8, 32)
        val blockAlign = safeCh * (safeBits / 8)
        val byteRate = safeRate * blockAlign
        val dataSize = pcmDataBytes.coerceIn(0L, 0xFFFFFFFFL - 36L).toInt()

        val buf = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
        buf.put("RIFF".toByteArray(Charsets.US_ASCII))
        buf.putInt(36 + dataSize)
        buf.put("WAVE".toByteArray(Charsets.US_ASCII))
        buf.put("fmt ".toByteArray(Charsets.US_ASCII))
        buf.putInt(16) // PCM fmt chunk length
        buf.putShort(1) // PCM audio format
        buf.putShort(safeCh.toShort())
        buf.putInt(safeRate)
        buf.putInt(byteRate)
        buf.putShort(blockAlign.toShort())
        buf.putShort(safeBits.toShort())
        buf.put("data".toByteArray(Charsets.US_ASCII))
        buf.putInt(dataSize)
        return buf.array()
    }

    /**
     * Computes grayscale luminance SSIM (percentage 0..100) and PSNR (dB) over equal-sized
     * luma arrays (0f..255f). Windowed across 8×8 blocks for perceptual accuracy.
     */
    fun computeSsimAndPsnr(origLuma: FloatArray, compLuma: FloatArray, width: Int, height: Int): Pair<Double, Double> {
        val n = min(origLuma.size, compLuma.size)
        if (n == 0 || width <= 0 || height <= 0) return 0.0 to 0.0

        var mseSum = 0.0
        for (i in 0 until n) {
            val d = (origLuma[i] - compLuma[i]).toDouble()
            mseSum += d * d
        }
        val mse = mseSum / n
        val psnr = if (mse <= 1e-6) 60.0 else (20.0 * log10(255.0 / sqrt(mse))).coerceIn(0.0, 60.0)

        val c1 = (0.01 * 255.0) * (0.01 * 255.0)
        val c2 = (0.03 * 255.0) * (0.03 * 255.0)
        val block = 8
        var ssimSum = 0.0
        var blocks = 0

        var by = 0
        while (by + block <= height) {
            var bx = 0
            while (bx + block <= width) {
                var mx = 0.0
                var my = 0.0
                val count = block * block
                for (y in by until by + block) {
                    val row = y * width
                    for (x in bx until bx + block) {
                        val idx = row + x
                        if (idx < n) {
                            mx += origLuma[idx]
                            my += compLuma[idx]
                        }
                    }
                }
                mx /= count
                my /= count

                var vx = 0.0
                var vy = 0.0
                var cov = 0.0
                for (y in by until by + block) {
                    val row = y * width
                    for (x in bx until bx + block) {
                        val idx = row + x
                        if (idx < n) {
                            val dx = origLuma[idx] - mx
                            val dy = compLuma[idx] - my
                            vx += dx * dx
                            vy += dy * dy
                            cov += dx * dy
                        }
                    }
                }
                vx /= count
                vy /= count
                cov /= count

                val num = (2.0 * mx * my + c1) * (2.0 * cov + c2)
                val den = (mx * mx + my * my + c1) * (vx + vy + c2)
                if (den > 0.0) {
                    ssimSum += num / den
                    blocks++
                }
                bx += block
            }
            by += block
        }

        val ssim = if (blocks > 0) (ssimSum / blocks).coerceIn(0.0, 1.0) else if (mse <= 1e-6) 1.0 else 0.0
        return (ssim * 100.0) to psnr
    }
}
