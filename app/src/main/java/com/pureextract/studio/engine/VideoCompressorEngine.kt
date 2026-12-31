package com.pureextract.studio.engine

import android.content.Context
import android.media.MediaCodecList
import android.os.Handler
import android.os.Looper
import androidx.annotation.OptIn
import androidx.media3.common.Effect
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.Presentation
import androidx.media3.transformer.Composition
import androidx.media3.transformer.DefaultEncoderFactory
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.Effects
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.ProgressHolder
import androidx.media3.transformer.Transformer
import androidx.media3.transformer.VideoEncoderSettings
import com.pureextract.studio.model.CompressionOptions
import com.pureextract.studio.model.CompressionResult
import com.pureextract.studio.model.PureExtractLogic
import com.pureextract.studio.model.VideoCodecOption
import com.pureextract.studio.model.VideoMetadata
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.math.roundToInt

/**
 * Hardware-accelerated on-device video compression powered by AndroidX Media3 Transformer.
 * Supports decimal-MB targets, trim clipping, rotation-safe smart downscaling,
 * HEVC capability probing with H.264 fallback, and overhead-aware 1-pass retry tighter.
 */
object VideoCompressorEngine {

    fun isHevcEncodeSupported(): Boolean {
        return try {
            val list = MediaCodecList(MediaCodecList.REGULAR_CODECS)
            list.codecInfos.any { info ->
                info.isEncoder && info.supportedTypes.any { it.equals("video/hevc", ignoreCase = true) }
            }
        } catch (_: Exception) {
            false
        }
    }

    @OptIn(UnstableApi::class)
    suspend fun compress(
        context: Context,
        meta: VideoMetadata,
        options: CompressionOptions,
        overrideVideoBps: Int? = null,
        retriedTighter: Boolean = false,
        onProgress: (Int, String) -> Unit
    ): CompressionResult {
        val outDir = File(context.cacheDir, "studio_outputs").apply { mkdirs() }
        val requestedHevc = options.codec == VideoCodecOption.HEVC
        val hevcFallback = requestedHevc && !isHevcEncodeSupported()
        val effectiveCodec = if (hevcFallback) VideoCodecOption.H264 else options.codec
        val effectiveOptions = options.copy(codec = effectiveCodec)

        val plan = PureExtractLogic.computeCompressionPlan(
            srcSizeBytes = meta.sizeBytes,
            durationMs = meta.durationMs,
            width = meta.width,
            height = meta.height,
            rotationDegrees = meta.rotationDegrees,
            fps = meta.fps,
            audioBitrateBps = meta.audioBitrateBps,
            hasAudio = meta.audioMime != null,
            options = effectiveOptions,
            overrideVideoBps = overrideVideoBps
        )

        val isTrimmed = plan.trimStartMs > 50L || plan.trimEndMs < meta.durationMs - 50L
        val outFile = File(outDir, PureExtractLogic.sanitizeFilename("${meta.baseName}_compressed_${System.currentTimeMillis()}.mp4"))
        val t0 = System.currentTimeMillis()

        try {
            runSinglePass(
                context = context,
                meta = meta,
                options = effectiveOptions,
                effectiveCodec = effectiveCodec,
                trimStartMs = plan.trimStartMs,
                trimEndMs = plan.trimEndMs,
                targetW = plan.targetWidth,
                targetH = plan.targetHeight,
                downscaled = plan.downscaled,
                videoBps = plan.targetVideoBps,
                outFile = outFile,
                onProgress = onProgress
            )
        } catch (ce: CancellationException) {
            outFile.delete()
            throw ce
        } catch (e: Exception) {
            outFile.delete()
            throw e
        }

        // Overhead-aware 1-pass tighter retry when output overshoots target cap
        if (plan.targetCapBytes > 0L && outFile.length() > plan.targetCapBytes && effectiveOptions.autoRetryTighter && overrideVideoBps == null) {
            val retryBps = PureExtractLogic.computeTighterRetryBitrate(
                actualBytes = outFile.length(),
                targetCapBytes = plan.targetCapBytes,
                usedVideoBps = plan.targetVideoBps,
                clipDurationSec = plan.clipDurationSec,
                headroomRatio = 0.90,
                minBps = 140_000
            )
            if (retryBps < (plan.targetVideoBps * 0.95).roundToInt()) {
                outFile.delete()
                onProgress(5, "Overshot cap — auto-retrying tighter (${retryBps / 1000} kbps)…")
                return compress(
                    context = context,
                    meta = meta,
                    options = effectiveOptions,
                    overrideVideoBps = retryBps,
                    retriedTighter = true,
                    onProgress = onProgress
                )
            }
        }

        val elapsedMs = (System.currentTimeMillis() - t0).coerceAtLeast(1L)
        return CompressionResult(
            file = outFile,
            sizeBytes = outFile.length(),
            srcSizeBytes = meta.sizeBytes,
            elapsedMs = elapsedMs,
            codecLabel = effectiveCodec.shortLabel,
            targetCapBytes = plan.targetCapBytes,
            usedVideoBps = plan.targetVideoBps,
            usedAudioBps = plan.audioBps,
            trimStartMs = plan.trimStartMs,
            trimEndMs = plan.trimEndMs,
            outWidth = plan.targetWidth,
            outHeight = plan.targetHeight,
            isTrimmed = isTrimmed,
            retriedTighter = retriedTighter,
            hevcFallbackToH264 = hevcFallback
        )
    }

    @OptIn(UnstableApi::class)
    private suspend fun runSinglePass(
        context: Context,
        meta: VideoMetadata,
        options: CompressionOptions,
        effectiveCodec: VideoCodecOption,
        trimStartMs: Long,
        trimEndMs: Long,
        targetW: Int,
        targetH: Int,
        downscaled: Boolean,
        videoBps: Int,
        outFile: File,
        onProgress: (Int, String) -> Unit
    ) = withContext(Dispatchers.Main) {
        suspendCancellableCoroutine<Unit> { cont ->
            val mediaItemBuilder = MediaItem.Builder().setUri(meta.uri)
            if (trimStartMs > 50L || trimEndMs < meta.durationMs - 50L) {
                mediaItemBuilder.setClippingConfiguration(
                    MediaItem.ClippingConfiguration.Builder()
                        .setStartPositionMs(trimStartMs)
                        .setEndPositionMs(trimEndMs)
                        .build()
                )
            }

            val videoEffects = mutableListOf<Effect>()
            if (downscaled) {
                videoEffects.add(
                    Presentation.createForWidthAndHeight(
                        targetW.coerceAtLeast(160),
                        targetH.coerceAtLeast(160),
                        Presentation.LAYOUT_SCALE_TO_FIT
                    )
                )
            }

            val editedItem = EditedMediaItem.Builder(mediaItemBuilder.build())
                .setRemoveAudio(options.muteAudio)
                .setEffects(Effects(emptyList(), videoEffects))
                .build()

            val encoderFactory = DefaultEncoderFactory.Builder(context)
                .setRequestedVideoEncoderSettings(
                    VideoEncoderSettings.Builder()
                        .setBitrate(videoBps)
                        .build()
                )
                .build()

            val handler = Handler(Looper.getMainLooper())
            val progressHolder = ProgressHolder()
            var polling = true

            val transformer = Transformer.Builder(context)
                .setVideoMimeType(effectiveCodec.mimeType)
                .setEncoderFactory(encoderFactory)
                .addListener(object : Transformer.Listener {
                    override fun onCompleted(composition: Composition, exportResult: ExportResult) {
                        polling = false
                        handler.removeCallbacksAndMessages(null)
                        onProgress(100, "Done")
                        if (cont.isActive) cont.resume(Unit)
                    }

                    override fun onError(
                        composition: Composition,
                        exportResult: ExportResult,
                        exportException: ExportException
                    ) {
                        polling = false
                        handler.removeCallbacksAndMessages(null)
                        if (cont.isActive) cont.resumeWithException(exportException)
                    }
                })
                .build()

            val pollRunnable = object : Runnable {
                override fun run() {
                    if (!polling) return
                    val state = transformer.getProgress(progressHolder)
                    if (state == Transformer.PROGRESS_STATE_AVAILABLE) {
                        onProgress(
                            progressHolder.progress.coerceIn(1, 99),
                            "Hardware encoding (${effectiveCodec.shortLabel} · ${videoBps / 1000} kbps)…"
                        )
                    }
                    handler.postDelayed(this, 200L)
                }
            }

            cont.invokeOnCancellation {
                polling = false
                handler.removeCallbacks(pollRunnable)
                transformer.cancel()
                outFile.delete()
            }

            onProgress(2, "Starting hardware encoder…")
            transformer.start(editedItem, outFile.absolutePath)
            handler.postDelayed(pollRunnable, 200L)
        }
    }
}
