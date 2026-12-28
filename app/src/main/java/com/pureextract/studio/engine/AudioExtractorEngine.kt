package com.pureextract.studio.engine

import android.content.Context
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import com.pureextract.studio.model.AudioResult
import com.pureextract.studio.model.VideoMetadata
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.nio.ByteBuffer

/**
 * Direct bit-exact 0%-loss audio stream copy into M4A using Android's
 * MediaExtractor + MediaMuxer (zero decoding or re-encoding).
 */
object AudioExtractorEngine {

    suspend fun extractLosslessAudio(
        context: Context,
        meta: VideoMetadata,
        onProgress: (Int, String) -> Unit
    ): AudioResult = withContext(Dispatchers.IO) {
        val outDir = File(context.cacheDir, "studio_outputs").apply { mkdirs() }
        val filename = "${meta.baseName}_audio.m4a"
        val outFile = File(outDir, filename)
        if (outFile.exists()) outFile.delete()

        val extractor = MediaExtractor()
        var muxer: MediaMuxer? = null
        var muxerStarted = false

        try {
            onProgress(5, "Reading audio track…")
            extractor.setDataSource(context, meta.uri, null)
            var audioIdx = -1
            var audioFormat: MediaFormat? = null
            for (i in 0 until extractor.trackCount) {
                val fmt = extractor.getTrackFormat(i)
                val mime = fmt.getString(MediaFormat.KEY_MIME) ?: continue
                if (mime.startsWith("audio/")) {
                    audioIdx = i
                    audioFormat = fmt
                    break
                }
            }
            require(audioIdx >= 0 && audioFormat != null) { "No audio track found in this video." }

            extractor.selectTrack(audioIdx)
            muxer = MediaMuxer(outFile.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            val muxTrack = muxer.addTrack(audioFormat)
            muxer.start()
            muxerStarted = true

            val buffer = ByteBuffer.allocateDirect(512 * 1024)
            val info = MediaCodec.BufferInfo()
            val totalUs = (meta.durationMs * 1000L).coerceAtLeast(1L)
            var baseUs: Long? = null
            var lastPct = 5

            while (true) {
                ensureActive()
                val size = extractor.readSampleData(buffer, 0)
                if (size < 0) break
                val ts = extractor.sampleTime
                if (baseUs == null) baseUs = ts

                info.offset = 0
                info.size = size
                info.presentationTimeUs = (ts - baseUs).coerceAtLeast(0L)
                info.flags = extractor.sampleFlags
                muxer.writeSampleData(muxTrack, buffer, info)

                val pct = ((ts.toDouble() / totalUs) * 90.0 + 8.0).toInt().coerceIn(8, 98)
                if (pct - lastPct >= 3) {
                    lastPct = pct
                    onProgress(pct, "Copying audio packets (0% loss)…")
                }
                if (!extractor.advance()) break
            }

            onProgress(100, "Done")
            AudioResult(
                file = outFile,
                filename = filename,
                sizeBytes = outFile.length(),
                codecLabel = audioFormat.getString(MediaFormat.KEY_MIME) ?: "audio/mp4a-latm",
                sampleRate = meta.audioSampleRate,
                channels = meta.audioChannels
            )
        } finally {
            extractor.release()
            if (muxerStarted) {
                try { muxer?.stop() } catch (_: Exception) {}
            }
            muxer?.release()
        }
    }
}
