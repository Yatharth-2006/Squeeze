package com.pureextract.studio.engine

import android.content.Context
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
import com.pureextract.studio.model.DECIMAL_MB
import com.pureextract.studio.model.VideoMetadata
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Hardware-accelerated on-device video compression powered by AndroidX Media3 Transformer.
 * Supports target decimal-MB budgets, smart resolution capping, trim, audio mute,
 * and automatic 1-pass overhead-aware tighter retry when output overshoots the MB cap.
 */
object VideoCompressorEngine {

    @OptIn(UnstableApi::class)
    suspend fun compress(
        context: Context,
        meta: VideoMetadata,
        options: CompressionOptions,
        overrideVideoBps: Int? = null,
        onProgress: (Int, String) -> Unit
    ): CompressionResult {
        val outDir = File(context.cacheDir, "studio_outputs").apply { mkdirs() }
        val targetMb = options.effectiveTargetMb
        val targetCapBytes = if (targetMb != null) (targetMb * DECIMAL_MB).toLong() else 0L

        val trimStartMs = (options.trimStartSec.coerceAtLeast(0.0) * 1000.0).toLong()
        val rawTrimEndMs = if (options.trimEndSec > 0.3) (options.trimEndSec * 1000.0).toLong() else meta.durationMs
        val trimEndMs = rawTrimEndMs.coerceIn((trimStartMs + 300L).coerceAtMost(meta.durationMs), meta.durationMs)
        val clipDurSec = ((trimEndMs - trimStartMs) / 1000.0).coerceAtLeast(0.3)

        val audioBps = if (options.muteAudio || meta.audioMime == null) 0 else meta.audioBitrateBps
        val computedVideoBps = overrideVideoBps ?: computeTargetVideoBps(meta, options, clipDurSec, targetCapBytes, audioBps)

        val outFile = File(outDir, "${meta.baseName}_compressed_${System.currentTimeMillis()}.mp4")
        val t0 = System.currentTimeMillis()

        runSinglePass(
            context = context,
            meta = meta,
            options = options,
            trimStartMs = trimStartMs,
            trimEndMs = trimEndMs,
            videoBps = computedVideoBps,
            outFile = outFile,
            onProgress = onProgress
        )

        // Overhead-aware 1-pass tighter retry if output overshoots target MB cap
        if (targetCapBytes > 0L && outFile.length() > targetCapBytes && options.autoRetryTighter && overrideVideoBps == null) {
            val estVideoBytes = ((computedVideoBps / 8.0) * clipDurSec).toLong()
            val fixedOverhead = max(0L, outFile.length() - estVideoBytes)
            val availVideoBytes = max(80_000L, (targetCapBytes * 0.90).toLong() - fixedOverhead)
            val retryBps = ((availVideoBytes * 8.0) / clipDurSec).roundToInt().coerceAtLeast(150_000)

            if (retryBps < (computedVideoBps * 0.95).roundToInt()) {
                outFile.delete()
                onProgress(5, "Overshot cap — auto-retrying tighter (${retryBps / 1000} kbps)…")
                return compress(context, meta, options, overrideVideoBps = retryBps, onProgress = onProgress)
            }
        }

        val elapsedMs = (System.currentTimeMillis() - t0).coerceAtLeast(1L)
        return CompressionResult(
            file = outFile,
            sizeBytes = outFile.length(),
            srcSizeBytes = meta.sizeBytes,
            elapsedMs = elapsedMs,
            codecLabel = options.codec.label,
            targetCapBytes = targetCapBytes,
            usedVideoBps = computedVideoBps
        )
    }

    private fun computeTargetVideoBps(
        meta: VideoMetadata,
        options: CompressionOptions,
        clipDurSec: Double,
        targetCapBytes: Long,
        audioBps: Int
    ): Int {
        if (targetCapBytes > 0L) {
            val audioBytes = ((audioBps / 8.0) * clipDurSec).toLong()
            val headroom = max(48_000L, (targetCapBytes * 0.09).toLong())
            val availVideoBytes = max((targetCapBytes * 0.18).toLong(), targetCapBytes - audioBytes - headroom)
            return ((availVideoBytes * 8.0) / clipDurSec).roundToInt().coerceIn(150_000, 28_000_000)
        }
        // Quality-based VBR heuristic
        val pixels = (meta.width.coerceAtLeast(640) * meta.height.coerceAtLeast(360)).toDouble()
        val bpp = 0.045 + (options.qualityPct.coerceIn(40, 96) - 40) / 56.0 * 0.12
        val codecFactor = if (options.codec.mimeType == "video/hevc") 0.72 else 1.0
        return (pixels * 30.0 * bpp * codecFactor).roundToInt().coerceIn(300_000, 32_000_000)
    }

    @OptIn(UnstableApi::class)
    private suspend fun runSinglePass(
        context: Context,
        meta: VideoMetadata,
        options: CompressionOptions,
        trimStartMs: Long,
        trimEndMs: Long,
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
            val srcW = meta.width.coerceAtLeast(640)
            val srcH = meta.height.coerceAtLeast(360)
            val srcShort = minOf(srcW, srcH)
            val resolvedShortSide = if (options.autoOptimize && options.effectiveTargetMb != null) {
                val estBppOrig = videoBps.toDouble() / (srcW.toDouble() * srcH.toDouble() * 30.0)
                when {
                    estBppOrig >= 0.042 -> null
                    srcShort > 1080 -> 1080
                    srcShort > 720 -> 720
                    else -> 480
                }
            } else {
                options.resolutionCap.maxShortSide
            }
            if (resolvedShortSide != null && srcShort > resolvedShortSide) {
                val scale = resolvedShortSide.toDouble() / srcShort.toDouble()
                val targetW = ((srcW * scale).roundToInt() / 2) * 2
                val targetH = ((srcH * scale).roundToInt() / 2) * 2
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
                .setVideoMimeType(options.codec.mimeType)
                .setEncoderFactory(encoderFactory)
                .addListener(object : Transformer.Listener {
                    override fun onCompleted(composition: Composition, exportResult: ExportResult) {
                        polling = false
                        onProgress(100, "Done")
                        if (cont.isActive) cont.resume(Unit)
                    }

                    override fun onError(
                        composition: Composition,
                        exportResult: ExportResult,
                        exportException: ExportException
                    ) {
                        polling = false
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
                            "Hardware encoding (${videoBps / 1000} kbps)…"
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
