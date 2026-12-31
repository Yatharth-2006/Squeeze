package com.pureextract.studio.engine

import android.content.Context
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import android.os.Build
import com.pureextract.studio.model.AudioOutputFormat
import com.pureextract.studio.model.AudioResult
import com.pureextract.studio.model.AudioTrackInfo
import com.pureextract.studio.model.PureExtractLogic
import com.pureextract.studio.model.VideoMetadata
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer

/**
 * Multi-track, format-aware 0%-loss audio extractor.
 * Never transcodes or re-encodes audio:
 * - AAC -> .M4A (MediaMuxer) or raw .AAC (ADTS header framing)
 * - MP3 -> raw .MP3 frames
 * - PCM -> .WAV (RIFF WAVE header + raw PCM)
 * - Opus -> .OGG (Android 10+ MediaMuxer MUXER_OUTPUT_OGG)
 * - FLAC -> raw .FLAC stream (writes STREAMINFO csd-0 header if missing)
 * - AMR / ALAC -> .M4A (MediaMuxer)
 */
object AudioExtractorEngine {

    suspend fun extractLosslessAudio(
        context: Context,
        meta: VideoMetadata,
        track: AudioTrackInfo? = meta.activeAudio,
        outputFormat: AudioOutputFormat? = null,
        onProgress: (Int, String) -> Unit
    ): AudioResult = withContext(Dispatchers.IO) {
        require(track != null) { "No audio track found in this video." }
        val chosenFormat = outputFormat
            ?.takeIf { it in track.supportedFormats }
            ?: track.supportedFormats.firstOrNull()
            ?: AudioOutputFormat.M4A

        val outDir = File(context.cacheDir, "studio_outputs").apply { mkdirs() }
        val trackSuffix = if (meta.audioTracks.size > 1) "_track${track.displayIndex}" else ""
        val filename = PureExtractLogic.sanitizeFilename("${meta.baseName}${trackSuffix}_audio.${chosenFormat.ext}")
        val outFile = File(outDir, filename)
        if (outFile.exists()) outFile.delete()

        val t0 = System.currentTimeMillis()
        val extractor = MediaExtractor()
        try {
            onProgress(5, "Opening audio track #${track.displayIndex}…")
            extractor.setDataSource(context, meta.uri, null)
            require(track.trackIndex in 0 until extractor.trackCount) {
                "Selected audio track is no longer available."
            }
            val audioFormat = extractor.getTrackFormat(track.trackIndex)
            val mime = audioFormat.getString(MediaFormat.KEY_MIME) ?: track.mimeType
            extractor.selectTrack(track.trackIndex)

            val totalUs = (meta.durationMs * 1000L).coerceAtLeast(1L)
            when (chosenFormat) {
                AudioOutputFormat.M4A -> muxWithPlatformMuxer(
                    extractor, audioFormat, outFile,
                    MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4,
                    totalUs, onProgress
                )
                AudioOutputFormat.OGG_OPUS -> {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        muxWithPlatformMuxer(
                            extractor, audioFormat, outFile,
                            MediaMuxer.OutputFormat.MUXER_OUTPUT_OGG,
                            totalUs, onProgress
                        )
                    } else {
                        throw UnsupportedOperationException(
                            "Lossless Opus (.ogg) muxing requires Android 10 (API 29) or newer."
                        )
                    }
                }
                AudioOutputFormat.AAC -> extractRawAdtsAac(extractor, audioFormat, outFile, totalUs, onProgress)
                AudioOutputFormat.MP3 -> extractRawPackets(extractor, outFile, totalUs, "Copying MP3 frames (0% loss)…", onProgress)
                AudioOutputFormat.FLAC -> extractRawFlac(extractor, audioFormat, outFile, totalUs, onProgress)
                AudioOutputFormat.WAV -> extractRawWav(extractor, audioFormat, track, outFile, totalUs, onProgress)
            }

            onProgress(100, "Done")
            AudioResult(
                file = outFile,
                filename = filename,
                sizeBytes = outFile.length(),
                codecLabel = PureExtractLogic.friendlyCodecName(mime),
                mimeType = chosenFormat.mimeType,
                formatLabel = chosenFormat.ext.uppercase(),
                sampleRate = track.sampleRate,
                channels = track.channels,
                durationMs = meta.durationMs,
                elapsedMs = (System.currentTimeMillis() - t0).coerceAtLeast(1L)
            )
        } catch (ce: CancellationException) {
            outFile.delete()
            throw ce
        } catch (e: Exception) {
            outFile.delete()
            throw e
        } finally {
            try { extractor.release() } catch (_: Exception) {}
        }
    }

    private suspend fun muxWithPlatformMuxer(
        extractor: MediaExtractor,
        audioFormat: MediaFormat,
        outFile: File,
        muxerFormat: Int,
        totalUs: Long,
        onProgress: (Int, String) -> Unit
    ) = kotlinx.coroutines.coroutineScope {
        val muxer = MediaMuxer(outFile.absolutePath, muxerFormat)
        var muxerStarted = false
        try {
            val muxTrack = try {
                muxer.addTrack(audioFormat)
            } catch (e: IllegalArgumentException) {
                throw IllegalArgumentException(
                    "Android's muxer cannot package ${audioFormat.getString(MediaFormat.KEY_MIME) ?: "this codec"} into this container.",
                    e
                )
            }
            muxer.start()
            muxerStarted = true

            val buffer = ByteBuffer.allocateDirect(512 * 1024)
            val info = MediaCodec.BufferInfo()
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
        } finally {
            if (muxerStarted) {
                try { muxer.stop() } catch (_: Exception) {}
            }
            try { muxer.release() } catch (_: Exception) {}
        }
    }

    private suspend fun extractRawAdtsAac(
        extractor: MediaExtractor,
        audioFormat: MediaFormat,
        outFile: File,
        totalUs: Long,
        onProgress: (Int, String) -> Unit
    ) = kotlinx.coroutines.coroutineScope {
        val csd0 = audioFormat.getByteBuffer("csd-0")?.let { buf ->
            val dup = buf.duplicate()
            ByteArray(dup.remaining()).also { dup.get(it) }
        } ?: throw IllegalArgumentException("AAC stream is missing AudioSpecificConfig (csd-0); use .M4A instead.")

        val (aot, srIdx, chanCfg) = PureExtractLogic.parseAacSpecificConfig(csd0)
            ?: throw IllegalArgumentException("Unsupported AAC profile for raw ADTS; use .M4A instead.")

        val buffer = ByteBuffer.allocateDirect(256 * 1024)
        var chunk = ByteArray(16 * 1024)
        var lastPct = 5

        BufferedOutputStream(FileOutputStream(outFile), 64 * 1024).use { out ->
            while (true) {
                ensureActive()
                buffer.clear()
                val size = extractor.readSampleData(buffer, 0)
                if (size < 0) break
                if (size > 0) {
                    if (chunk.size < size) chunk = ByteArray(size)
                    buffer.rewind()
                    buffer.get(chunk, 0, size)
                    val adts = PureExtractLogic.buildAdtsHeader(size, aot, srIdx, chanCfg)
                    out.write(adts)
                    out.write(chunk, 0, size)
                }
                val pct = ((extractor.sampleTime.toDouble() / totalUs) * 90.0 + 8.0).toInt().coerceIn(8, 98)
                if (pct - lastPct >= 3) {
                    lastPct = pct
                    onProgress(pct, "Framing ADTS AAC packets (0% loss)…")
                }
                if (!extractor.advance()) break
            }
        }
    }

    private suspend fun extractRawPackets(
        extractor: MediaExtractor,
        outFile: File,
        totalUs: Long,
        statusLabel: String,
        onProgress: (Int, String) -> Unit
    ) = kotlinx.coroutines.coroutineScope {
        val buffer = ByteBuffer.allocateDirect(512 * 1024)
        var chunk = ByteArray(64 * 1024)
        var lastPct = 5

        BufferedOutputStream(FileOutputStream(outFile), 64 * 1024).use { out ->
            while (true) {
                ensureActive()
                buffer.clear()
                val size = extractor.readSampleData(buffer, 0)
                if (size < 0) break
                if (size > 0) {
                    if (chunk.size < size) chunk = ByteArray(size)
                    buffer.rewind()
                    buffer.get(chunk, 0, size)
                    out.write(chunk, 0, size)
                }
                val pct = ((extractor.sampleTime.toDouble() / totalUs) * 90.0 + 8.0).toInt().coerceIn(8, 98)
                if (pct - lastPct >= 3) {
                    lastPct = pct
                    onProgress(pct, statusLabel)
                }
                if (!extractor.advance()) break
            }
        }
    }

    private suspend fun extractRawFlac(
        extractor: MediaExtractor,
        audioFormat: MediaFormat,
        outFile: File,
        totalUs: Long,
        onProgress: (Int, String) -> Unit
    ) = kotlinx.coroutines.coroutineScope {
        val csd0 = audioFormat.getByteBuffer("csd-0")?.let { buf ->
            val dup = buf.duplicate()
            ByteArray(dup.remaining()).also { dup.get(it) }
        }
        val buffer = ByteBuffer.allocateDirect(512 * 1024)
        var chunk = ByteArray(64 * 1024)
        var lastPct = 5

        BufferedOutputStream(FileOutputStream(outFile), 64 * 1024).use { out ->
            if (csd0 != null && csd0.isNotEmpty()) {
                val hasMagic = csd0.size >= 4 &&
                    csd0[0] == 'f'.code.toByte() &&
                    csd0[1] == 'L'.code.toByte() &&
                    csd0[2] == 'a'.code.toByte() &&
                    csd0[3] == 'C'.code.toByte()
                if (!hasMagic) {
                    out.write("fLaC".toByteArray(Charsets.US_ASCII))
                    if (csd0.size == 34) {
                        // Single last metadata block (type 0 STREAMINFO, length 34)
                        out.write(byteArrayOf(0x80.toByte(), 0x00, 0x00, 0x22))
                    }
                }
                out.write(csd0)
            }
            while (true) {
                ensureActive()
                buffer.clear()
                val size = extractor.readSampleData(buffer, 0)
                if (size < 0) break
                if (size > 0) {
                    if (chunk.size < size) chunk = ByteArray(size)
                    buffer.rewind()
                    buffer.get(chunk, 0, size)
                    out.write(chunk, 0, size)
                }
                val pct = ((extractor.sampleTime.toDouble() / totalUs) * 90.0 + 8.0).toInt().coerceIn(8, 98)
                if (pct - lastPct >= 3) {
                    lastPct = pct
                    onProgress(pct, "Copying FLAC frames (0% loss)…")
                }
                if (!extractor.advance()) break
            }
        }
    }

    private suspend fun extractRawWav(
        extractor: MediaExtractor,
        audioFormat: MediaFormat,
        track: AudioTrackInfo,
        outFile: File,
        totalUs: Long,
        onProgress: (Int, String) -> Unit
    ) = kotlinx.coroutines.coroutineScope {
        val sampleRate = if (audioFormat.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
            audioFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE)
        } else track.sampleRate
        val channels = if (audioFormat.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
            audioFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
        } else track.channels
        val bitsPerSample = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N && audioFormat.containsKey(MediaFormat.KEY_PCM_ENCODING)) {
            when (audioFormat.getInteger(MediaFormat.KEY_PCM_ENCODING)) {
                android.media.AudioFormat.ENCODING_PCM_8BIT -> 8
                android.media.AudioFormat.ENCODING_PCM_24BIT_PACKED -> 24
                android.media.AudioFormat.ENCODING_PCM_32BIT -> 32
                else -> 16
            }
        } else 16

        val buffer = ByteBuffer.allocateDirect(512 * 1024)
        var chunk = ByteArray(64 * 1024)
        var totalPcmBytes = 0L
        var lastPct = 5

        BufferedOutputStream(FileOutputStream(outFile), 64 * 1024).use { out ->
            out.write(PureExtractLogic.buildWavHeader(0L, sampleRate, channels, bitsPerSample))
            while (true) {
                ensureActive()
                buffer.clear()
                val size = extractor.readSampleData(buffer, 0)
                if (size < 0) break
                if (size > 0) {
                    if (chunk.size < size) chunk = ByteArray(size)
                    buffer.rewind()
                    buffer.get(chunk, 0, size)
                    out.write(chunk, 0, size)
                    totalPcmBytes += size
                }
                val pct = ((extractor.sampleTime.toDouble() / totalUs) * 90.0 + 8.0).toInt().coerceIn(8, 98)
                if (pct - lastPct >= 3) {
                    lastPct = pct
                    onProgress(pct, "Writing lossless WAV PCM…")
                }
                if (!extractor.advance()) break
            }
        }

        // Patch exact RIFF/data byte lengths
        RandomAccessFile(outFile, "rw").use { raf ->
            raf.seek(0L)
            raf.write(PureExtractLogic.buildWavHeader(totalPcmBytes, sampleRate, channels, bitsPerSample))
        }
    }
}
