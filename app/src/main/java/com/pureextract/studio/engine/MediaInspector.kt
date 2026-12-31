package com.pureextract.studio.engine

import android.content.Context
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.provider.OpenableColumns
import com.pureextract.studio.model.AudioOutputFormat
import com.pureextract.studio.model.AudioTrackInfo
import com.pureextract.studio.model.PureExtractLogic
import com.pureextract.studio.model.VideoMetadata
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale

object MediaInspector {

    suspend fun inspect(context: Context, uri: Uri): VideoMetadata = withContext(Dispatchers.IO) {
        var displayName = "video.mp4"
        var sizeBytes = 0L

        if (uri.scheme == "file" && !uri.path.isNullOrBlank()) {
            val f = File(uri.path!!)
            if (f.exists()) {
                displayName = f.name
                sizeBytes = f.length()
            }
        }

        if (sizeBytes <= 0L) {
            try {
                context.contentResolver.query(
                    uri,
                    arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE),
                    null,
                    null,
                    null
                )?.use { cursor ->
                    if (cursor.moveToFirst()) {
                        val nameIdx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                        val sizeIdx = cursor.getColumnIndex(OpenableColumns.SIZE)
                        if (nameIdx >= 0 && !cursor.isNull(nameIdx)) {
                            cursor.getString(nameIdx)?.let { displayName = it }
                        }
                        if (sizeIdx >= 0 && !cursor.isNull(sizeIdx)) {
                            sizeBytes = cursor.getLong(sizeIdx)
                        }
                    }
                }
            } catch (_: Exception) {}
        }

        if (sizeBytes <= 0L) {
            try {
                context.contentResolver.openAssetFileDescriptor(uri, "r")?.use { afd ->
                    if (afd.length > 0L) sizeBytes = afd.length
                }
            } catch (_: Exception) {}
        }

        var durationMs = 0L
        var width = 0
        var height = 0
        var rotation = 0
        var fps = 0f
        var videoBitrateBps = 0
        var containerMime: String? = null

        val mmr = MediaMetadataRetriever()
        try {
            mmr.setDataSource(context, uri)
            durationMs = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
            width = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 0
            height = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 0
            rotation = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0
            videoBitrateBps = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_BITRATE)?.toIntOrNull() ?: 0
            fps = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_CAPTURE_FRAMERATE)?.toFloatOrNull() ?: 0f
            containerMime = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_MIMETYPE)
        } catch (_: Exception) {
            // Fall through to MediaExtractor for containers Retriever struggles with
        } finally {
            try { mmr.release() } catch (_: Exception) {}
        }

        var videoMime: String? = null
        val audioTracks = mutableListOf<AudioTrackInfo>()
        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(context, uri, null)
            for (i in 0 until extractor.trackCount) {
                val fmt = extractor.getTrackFormat(i)
                val mime = fmt.getString(MediaFormat.KEY_MIME) ?: continue
                if (mime.startsWith("video/") && videoMime == null) {
                    videoMime = mime
                    if (width == 0 && fmt.containsKey(MediaFormat.KEY_WIDTH)) {
                        width = fmt.getInteger(MediaFormat.KEY_WIDTH)
                    }
                    if (height == 0 && fmt.containsKey(MediaFormat.KEY_HEIGHT)) {
                        height = fmt.getInteger(MediaFormat.KEY_HEIGHT)
                    }
                    if (rotation == 0 && fmt.containsKey(MediaFormat.KEY_ROTATION)) {
                        rotation = fmt.getInteger(MediaFormat.KEY_ROTATION)
                    }
                    if (durationMs == 0L && fmt.containsKey(MediaFormat.KEY_DURATION)) {
                        durationMs = fmt.getLong(MediaFormat.KEY_DURATION) / 1000L
                    }
                    if (fps <= 0f && fmt.containsKey(MediaFormat.KEY_FRAME_RATE)) {
                        fps = try { fmt.getInteger(MediaFormat.KEY_FRAME_RATE).toFloat() }
                        catch (_: Exception) { fmt.getFloat(MediaFormat.KEY_FRAME_RATE) }
                    }
                    if (videoBitrateBps <= 0 && fmt.containsKey(MediaFormat.KEY_BIT_RATE)) {
                        videoBitrateBps = fmt.getInteger(MediaFormat.KEY_BIT_RATE)
                    }
                } else if (mime.startsWith("audio/")) {
                    val sampleRate = if (fmt.containsKey(MediaFormat.KEY_SAMPLE_RATE)) fmt.getInteger(MediaFormat.KEY_SAMPLE_RATE) else 48_000
                    val channels = if (fmt.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) fmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT) else 2
                    val bitrate = if (fmt.containsKey(MediaFormat.KEY_BIT_RATE)) fmt.getInteger(MediaFormat.KEY_BIT_RATE).coerceAtLeast(32_000) else 128_000
                    val lang = if (fmt.containsKey(MediaFormat.KEY_LANGUAGE)) {
                        fmt.getString(MediaFormat.KEY_LANGUAGE)?.takeIf { it.isNotBlank() && it != "und" }
                            ?.uppercase(Locale.US)
                    } else null
                    val csd0 = fmt.getByteBuffer("csd-0")?.let { buf ->
                        val copy = buf.duplicate()
                        val bytes = ByteArray(copy.remaining())
                        copy.get(bytes)
                        bytes
                    }
                    val formats = supportedAudioFormats(mime, csd0)
                    audioTracks.add(
                        AudioTrackInfo(
                            trackIndex = i,
                            displayIndex = audioTracks.size + 1,
                            mimeType = mime,
                            codecLabel = PureExtractLogic.friendlyCodecName(mime),
                            language = lang,
                            bitrateBps = bitrate,
                            sampleRate = sampleRate,
                            channels = channels,
                            supportedFormats = formats
                        )
                    )
                }
            }
        } finally {
            try { extractor.release() } catch (_: Exception) {}
        }

        if (videoMime == null && audioTracks.isEmpty()) {
            throw IllegalArgumentException("This file does not contain a readable video or audio track.")
        }

        val ext = displayName.substringAfterLast('.', "").lowercase(Locale.US)
        val containerLabel = when {
            containerMime?.contains("webm") == true || ext == "webm" -> "WEBM"
            containerMime?.contains("matroska") == true || ext == "mkv" -> "MKV"
            containerMime?.contains("quicktime") == true || ext == "mov" -> "MOV"
            containerMime?.contains("3gpp") == true || ext == "3gp" -> "3GP"
            ext == "m4v" -> "M4V"
            else -> "MP4"
        }

        if (videoBitrateBps <= 0 && durationMs > 0L && sizeBytes > 0L) {
            videoBitrateBps = ((sizeBytes * 8.0) / (durationMs / 1000.0)).toInt()
        }

        VideoMetadata(
            uri = uri,
            displayName = displayName,
            containerLabel = containerLabel,
            sizeBytes = sizeBytes,
            durationMs = durationMs.coerceAtLeast(300L),
            width = width,
            height = height,
            rotationDegrees = rotation,
            fps = fps.takeIf { it in 1f..240f } ?: 30f,
            videoBitrateBps = videoBitrateBps.coerceAtLeast(0),
            videoMime = videoMime,
            audioTracks = audioTracks,
            selectedAudioTrackIdx = 0
        )
    }

    private fun supportedAudioFormats(mime: String, csd0: ByteArray?): List<AudioOutputFormat> {
        val m = mime.lowercase(Locale.US)
        return when (m) {
            "audio/mp4a-latm" -> buildList {
                add(AudioOutputFormat.M4A)
                if (csd0 != null && PureExtractLogic.parseAacSpecificConfig(csd0) != null) {
                    add(AudioOutputFormat.AAC)
                }
            }
            "audio/mpeg" -> listOf(AudioOutputFormat.MP3)
            "audio/raw" -> listOf(AudioOutputFormat.WAV)
            "audio/opus" -> listOf(AudioOutputFormat.OGG_OPUS)
            "audio/flac" -> listOf(AudioOutputFormat.FLAC)
            "audio/3gpp", "audio/amr-wb", "audio/alac" -> listOf(AudioOutputFormat.M4A)
            else -> listOf(AudioOutputFormat.M4A)
        }
    }
}
