package com.pureextract.studio.model

import android.net.Uri
import java.io.File
import java.util.Locale

const val DECIMAL_MB: Long = 1_000_000L

enum class StudioTab(val label: String, val badge: String) {
    COMPRESS("Shrink", "Fit MB"),
    SPLIT("Split", "0% Loss"),
    AUDIO("Get Audio", "Original")
}

enum class TargetPreset(val title: String, val subtitle: String, val targetMb: Double?) {
    ANTIGRAVITY("Antigravity", "≤8.4 MB", 8.4),
    DISCORD("Discord", "≤9.5 MB", 9.5),
    WHATSAPP("WhatsApp", "≤15 MB", 15.0),
    EMAIL("Email", "≤20 MB", 20.0),
    ARCHIVE_HQ("Archive HQ", "Smart VBR", null),
    CUSTOM("Custom MB", "Exact cap", 8.4)
}

enum class VideoCodecOption(val label: String, val mimeType: String) {
    H264("H.264 (Universal · Fastest)", "video/avc"),
    HEVC("H.265 / HEVC (Smaller)", "video/hevc")
}

enum class ResolutionCap(val label: String, val maxShortSide: Int?) {
    ORIGINAL("Original", null),
    P1080("1080p Max", 1080),
    P720("720p Max", 720),
    P480("480p Max", 480)
}

enum class SplitMode { MAX_SIZE_MB, FIXED_PARTS }

enum class NamingStyle(val label: String) {
    PREFIX("01_name.mp4"),
    SUFFIX("name_01.mp4"),
    PART_OF("name_part01_of_N.mp4")
}

data class VideoMetadata(
    val uri: Uri,
    val displayName: String,
    val sizeBytes: Long,
    val durationMs: Long,
    val width: Int,
    val height: Int,
    val rotationDegrees: Int,
    val videoMime: String?,
    val audioMime: String?,
    val audioBitrateBps: Int,
    val audioSampleRate: Int,
    val audioChannels: Int
) {
    val durationSec: Double get() = (durationMs / 1000.0).coerceAtLeast(0.1)
    val baseName: String
        get() = displayName.substringBeforeLast('.')
            .replace(Regex("[^A-Za-z0-9._-]"), "_")
            .trim('_')
            .ifBlank { "video" }
}

data class CompressionOptions(
    val preset: TargetPreset = TargetPreset.ANTIGRAVITY,
    val customMb: Double = 8.4,
    val qualityPct: Int = 82,
    val codec: VideoCodecOption = VideoCodecOption.H264,
    val resolutionCap: ResolutionCap = ResolutionCap.ORIGINAL,
    val muteAudio: Boolean = false,
    val trimStartSec: Double = 0.0,
    val trimEndSec: Double = 0.0,
    val autoOptimize: Boolean = true,
    val autoRetryTighter: Boolean = true
) {
    val effectiveTargetMb: Double?
        get() = when (preset) {
            TargetPreset.ARCHIVE_HQ -> null
            TargetPreset.CUSTOM -> customMb.coerceIn(0.5, 2000.0)
            else -> preset.targetMb
        }
}

data class CompressionResult(
    val file: File,
    val sizeBytes: Long,
    val srcSizeBytes: Long,
    val elapsedMs: Long,
    val codecLabel: String,
    val targetCapBytes: Long,
    val usedVideoBps: Int
) {
    val savedPct: Double
        get() = if (srcSizeBytes > 0) ((1.0 - sizeBytes.toDouble() / srcSizeBytes) * 100.0) else 0.0
    val overCap: Boolean
        get() = targetCapBytes > 0 && sizeBytes > targetCapBytes
}

data class SplitPart(
    val index: Int,
    val total: Int,
    val file: File,
    val filename: String,
    val sizeBytes: Long,
    val startMs: Long,
    val endMs: Long,
    val overCap: Boolean,
    val sent: Boolean = false
)

data class AudioResult(
    val file: File,
    val filename: String,
    val sizeBytes: Long,
    val codecLabel: String,
    val sampleRate: Int,
    val channels: Int
)

data class StudioUiState(
    val darkTheme: Boolean = false,
    val activeTab: StudioTab = StudioTab.COMPRESS,
    val metadata: VideoMetadata? = null,
    val isInspecting: Boolean = false,
    val isBusy: Boolean = false,
    val progressPct: Int = 0,
    val progressLabel: String = "",
    val errorMessage: String? = null,
    val statusToast: String? = null,

    val compressOptions: CompressionOptions = CompressionOptions(),
    val compressionResult: CompressionResult? = null,

    val splitMode: SplitMode = SplitMode.MAX_SIZE_MB,
    val splitCapMb: Double = 8.4,
    val splitPartsCount: Int = 3,
    val splitBaseName: String = "video",
    val splitNaming: NamingStyle = NamingStyle.PREFIX,
    val splitParts: List<SplitPart> = emptyList(),
    val splitGopWarning: String? = null,

    val audioResult: AudioResult? = null
)

fun formatDecimalBytes(bytes: Long): String {
    if (bytes < 1000L) return "$bytes B"
    val units = arrayOf("KB", "MB", "GB", "TB")
    var v = bytes / 1000.0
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
    return if (h > 0) String.format(Locale.US, "%d:%02d:%02d", h, m, s) else String.format(Locale.US, "%d:%02d", m, s)
}

fun makeSerialPartName(base: String, indexZero: Int, total: Int, style: NamingStyle): String {
    val clean = base.replace(Regex("[^A-Za-z0-9._-]"), "_").trim('_').ifBlank { "video" }
    val width = maxOf(2, total.toString().length)
    val num = (indexZero + 1).toString().padStart(width, '0')
    val tot = total.toString().padStart(width, '0')
    return when (style) {
        NamingStyle.PREFIX -> "${num}_${clean}.mp4"
        NamingStyle.SUFFIX -> "${clean}_${num}.mp4"
        NamingStyle.PART_OF -> "${clean}_part${num}_of_${tot}.mp4"
    }
}
