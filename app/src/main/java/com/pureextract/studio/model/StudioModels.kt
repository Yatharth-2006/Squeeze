package com.pureextract.studio.model

import android.net.Uri
import java.io.File

const val DECIMAL_MB: Long = 1_000_000L

enum class StudioTab(val label: String, val badge: String) {
    COMPRESS("Shrink", "Fit MB"),
    SPLIT("Split", "0% Loss"),
    AUDIO("Audio", "Original")
}

enum class TargetPreset(val title: String, val subtitle: String, val targetMb: Double?) {
    ANTIGRAVITY("Antigravity", "≤8.4 MB", 8.4),
    DISCORD("Discord", "≤9.5 MB", 9.5),
    WHATSAPP("WhatsApp", "≤15 MB", 15.0),
    EMAIL("Email", "≤20 MB", 20.0),
    ARCHIVE_HQ("Archive HQ", "Smart VBR", null),
    CUSTOM("Custom MB", "Exact cap", 8.4)
}

enum class VideoCodecOption(val label: String, val shortLabel: String, val mimeType: String) {
    H264("H.264 (Universal · Fastest)", "H.264", "video/avc"),
    HEVC("H.265 / HEVC (Smaller)", "H.265", "video/hevc")
}

enum class ResolutionCap(val label: String, val maxShortSide: Int?) {
    ORIGINAL("Original", null),
    P1080("1080p", 1080),
    P720("720p", 720),
    P480("480p", 480)
}

enum class SplitMode { MAX_SIZE_MB, FIXED_PARTS }

enum class NamingStyle(val label: String, val shortLabel: String) {
    PREFIX("01_name.mp4", "01_name"),
    SUFFIX("name_01.mp4", "name_01"),
    PART_OF("name_part01_of_N.mp4", "part01_of_N")
}

enum class AudioOutputFormat(val id: String, val ext: String, val mimeType: String, val label: String) {
    M4A("m4a", "m4a", "audio/mp4", ".M4A (Container · Recommended)"),
    AAC("aac", "aac", "audio/aac", ".AAC (Raw ADTS Stream)"),
    MP3("mp3", "mp3", "audio/mpeg", ".MP3 (Raw Stream)"),
    OGG_OPUS("opus", "ogg", "audio/ogg", ".OGG (Opus Stream)"),
    FLAC("flac", "flac", "audio/flac", ".FLAC (Raw Lossless)"),
    WAV("wav", "wav", "audio/wav", ".WAV (Uncompressed PCM)")
}

enum class QueueItemStatus { PENDING, RUNNING, DONE, ERROR }

data class QueueItem(
    val id: String,
    val uri: Uri,
    val displayName: String,
    val status: QueueItemStatus = QueueItemStatus.PENDING,
    val badge: String = ""
)

data class AudioTrackInfo(
    val trackIndex: Int,
    val displayIndex: Int,
    val mimeType: String,
    val codecLabel: String,
    val language: String?,
    val bitrateBps: Int,
    val sampleRate: Int,
    val channels: Int,
    val supportedFormats: List<AudioOutputFormat>
)

data class VideoMetadata(
    val uri: Uri,
    val displayName: String,
    val containerLabel: String,
    val sizeBytes: Long,
    val durationMs: Long,
    val width: Int,
    val height: Int,
    val rotationDegrees: Int,
    val fps: Float,
    val videoBitrateBps: Int,
    val videoMime: String?,
    val audioTracks: List<AudioTrackInfo> = emptyList(),
    val selectedAudioTrackIdx: Int = 0
) {
    val activeAudio: AudioTrackInfo?
        get() = audioTracks.getOrNull(selectedAudioTrackIdx) ?: audioTracks.firstOrNull()
    val audioMime: String? get() = activeAudio?.mimeType
    val audioBitrateBps: Int get() = activeAudio?.bitrateBps ?: 0
    val audioSampleRate: Int get() = activeAudio?.sampleRate ?: 0
    val audioChannels: Int get() = activeAudio?.channels ?: 0

    val displayWidth: Int
        get() = if (rotationDegrees == 90 || rotationDegrees == 270) height else width
    val displayHeight: Int
        get() = if (rotationDegrees == 90 || rotationDegrees == 270) width else height

    val durationSec: Double get() = (durationMs / 1000.0).coerceAtLeast(0.1)
    val baseName: String get() = PureExtractLogic.sanitizeBaseName(displayName)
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

data class CompressionPlan(
    val trimStartMs: Long,
    val trimEndMs: Long,
    val clipDurationSec: Double,
    val targetCapBytes: Long,
    val targetVideoBps: Int,
    val audioBps: Int,
    val targetWidth: Int,
    val targetHeight: Int,
    val downscaled: Boolean,
    val estimatedTotalBytes: Long,
    val estimatedSavingsPct: Double,
    val advisorMessage: String,
    val recommendSplit: Boolean,
    val suggestedSplitParts: Int
)

data class QualityReport(
    val ssimPct: Double,
    val psnrDb: Double,
    val samplesCount: Int
)

data class CompressionResult(
    val file: File,
    val sizeBytes: Long,
    val srcSizeBytes: Long,
    val elapsedMs: Long,
    val codecLabel: String,
    val targetCapBytes: Long,
    val usedVideoBps: Int,
    val usedAudioBps: Int,
    val trimStartMs: Long,
    val trimEndMs: Long,
    val outWidth: Int,
    val outHeight: Int,
    val isTrimmed: Boolean,
    val retriedTighter: Boolean = false,
    val hevcFallbackToH264: Boolean = false,
    val qualityReport: QualityReport? = null
) {
    val clipDurationSec: Double get() = ((trimEndMs - trimStartMs) / 1000.0).coerceAtLeast(0.1)
    val savedPct: Double
        get() = if (srcSizeBytes > 0) ((1.0 - sizeBytes.toDouble() / srcSizeBytes) * 100.0) else 0.0
    val overCap: Boolean
        get() = targetCapBytes > 0 && sizeBytes > targetCapBytes
    val outputBitrateBps: Int
        get() = ((sizeBytes * 8.0) / clipDurationSec).toInt().coerceAtLeast(0)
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
    val mimeType: String,
    val formatLabel: String,
    val sampleRate: Int,
    val channels: Int,
    val durationMs: Long,
    val elapsedMs: Long
)

data class OutputHistoryEntry(
    val id: String,
    val kind: String, // "video", "audio", "split"
    val filename: String,
    val filePath: String,
    val mimeType: String,
    val sizeBytes: Long,
    val subtitle: String,
    val createdAtMs: Long
)

data class StudioUiState(
    val darkTheme: Boolean = false,
    val activeTab: StudioTab = StudioTab.COMPRESS,
    val metadata: VideoMetadata? = null,
    val isInspecting: Boolean = false,
    val isBusy: Boolean = false,
    val isBatchRunning: Boolean = false,
    val progressPct: Int = 0,
    val progressLabel: String = "",
    val errorMessage: String? = null,
    val statusToast: String? = null,
    val hevcSupported: Boolean = true,

    val queue: List<QueueItem> = emptyList(),
    val activeQueueIdx: Int = -1,

    val compressOptions: CompressionOptions = CompressionOptions(),
    val compressionResult: CompressionResult? = null,

    val splitMode: SplitMode = SplitMode.MAX_SIZE_MB,
    val splitCapMb: Double = 8.4,
    val splitPartsCount: Int = 3,
    val splitBaseName: String = "video",
    val splitNaming: NamingStyle = NamingStyle.PREFIX,
    val splitParts: List<SplitPart> = emptyList(),
    val splitGopWarning: String? = null,

    val selectedAudioFormat: AudioOutputFormat = AudioOutputFormat.M4A,
    val audioResult: AudioResult? = null,

    val history: List<OutputHistoryEntry> = emptyList()
)

fun formatDecimalBytes(bytes: Long): String = PureExtractLogic.formatDecimalBytes(bytes)
fun formatTimeSec(sec: Double): String = PureExtractLogic.formatTimeSec(sec)
fun formatBitrate(bps: Int): String = PureExtractLogic.formatBitrate(bps)
fun makeSerialPartName(base: String, indexZero: Int, total: Int, style: NamingStyle): String =
    PureExtractLogic.makeSerialPartName(base, indexZero, total, style)
