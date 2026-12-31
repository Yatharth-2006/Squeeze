package com.pureextract.studio.engine

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.media.MediaMetadataRetriever
import android.net.Uri
import com.pureextract.studio.model.PureExtractLogic
import com.pureextract.studio.model.QualityReport
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.coroutines.coroutineContext

/**
 * On-device perceptual quality analyzer (luminance SSIM + PSNR) and preview frame extractor
 * for side-by-side Original vs Compressed split-slider inspection.
 */
object QualityMetrics {

    data class ComparisonFrames(
        val original: Bitmap,
        val compressed: Bitmap
    )

    suspend fun extractFrame(context: Context, uri: Uri, timeMs: Long, maxWidth: Int = 720): Bitmap? =
        withContext(Dispatchers.IO) {
            val mmr = MediaMetadataRetriever()
            try {
                mmr.setDataSource(context, uri)
                val raw = mmr.getFrameAtTime(
                    (timeMs * 1000L).coerceAtLeast(0L),
                    MediaMetadataRetriever.OPTION_CLOSEST_SYNC
                ) ?: return@withContext null
                scaleDown(raw, maxWidth)
            } catch (_: Exception) {
                null
            } finally {
                try { mmr.release() } catch (_: Exception) {}
            }
        }

    suspend fun extractComparisonFrames(
        context: Context,
        origUri: Uri,
        compFile: File,
        trimStartMs: Long,
        relativeMs: Long,
        maxWidth: Int = 720
    ): ComparisonFrames? = withContext(Dispatchers.IO) {
        val orig = extractFrame(context, origUri, trimStartMs + relativeMs, maxWidth) ?: return@withContext null
        val comp = extractFrame(context, Uri.fromFile(compFile), relativeMs, maxWidth) ?: return@withContext null
        ComparisonFrames(orig, comp)
    }

    suspend fun measureFidelity(
        context: Context,
        origUri: Uri,
        compFile: File,
        trimStartMs: Long,
        clipDurationMs: Long
    ): QualityReport? = withContext(Dispatchers.IO) {
        val origMmr = MediaMetadataRetriever()
        val compMmr = MediaMetadataRetriever()
        try {
            origMmr.setDataSource(context, origUri)
            compMmr.setDataSource(compFile.absolutePath)

            val dur = clipDurationMs.coerceAtLeast(300L)
            val fractions = if (dur >= 3000L) listOf(0.2, 0.5, 0.8) else listOf(0.5)
            val evalW = 160
            val evalH = 96
            var ssimAcc = 0.0
            var psnrAcc = 0.0
            var count = 0

            for (frac in fractions) {
                coroutineContext.ensureActive()
                val relUs = (dur * frac * 1000.0).toLong()
                val origRaw = origMmr.getFrameAtTime((trimStartMs * 1000L) + relUs, MediaMetadataRetriever.OPTION_CLOSEST)
                val compRaw = compMmr.getFrameAtTime(relUs, MediaMetadataRetriever.OPTION_CLOSEST)
                if (origRaw == null || compRaw == null) {
                    origRaw?.recycle()
                    compRaw?.recycle()
                    continue
                }
                val origScaled = Bitmap.createScaledBitmap(origRaw, evalW, evalH, true)
                val compScaled = Bitmap.createScaledBitmap(compRaw, evalW, evalH, true)
                if (origScaled !== origRaw) origRaw.recycle()
                if (compScaled !== compRaw) compRaw.recycle()

                val origLuma = toLumaArray(origScaled)
                val compLuma = toLumaArray(compScaled)
                origScaled.recycle()
                compScaled.recycle()

                val (ssimPct, psnrDb) = PureExtractLogic.computeSsimAndPsnr(origLuma, compLuma, evalW, evalH)
                ssimAcc += ssimPct
                psnrAcc += psnrDb
                count++
            }

            if (count == 0) null
            else QualityReport(ssimPct = ssimAcc / count, psnrDb = psnrAcc / count, samplesCount = count)
        } catch (_: Exception) {
            null
        } finally {
            try { origMmr.release() } catch (_: Exception) {}
            try { compMmr.release() } catch (_: Exception) {}
        }
    }

    private fun toLumaArray(bmp: Bitmap): FloatArray {
        val w = bmp.width
        val h = bmp.height
        val pixels = IntArray(w * h)
        bmp.getPixels(pixels, 0, w, 0, 0, w, h)
        val out = FloatArray(pixels.size)
        for (i in pixels.indices) {
            val c = pixels[i]
            out[i] = 0.299f * Color.red(c) + 0.587f * Color.green(c) + 0.114f * Color.blue(c)
        }
        return out
    }

    private fun scaleDown(src: Bitmap, maxWidth: Int): Bitmap {
        if (src.width <= maxWidth) return src
        val ratio = maxWidth.toFloat() / src.width.toFloat()
        val dstH = (src.height * ratio).toInt().coerceAtLeast(1)
        val scaled = Bitmap.createScaledBitmap(src, maxWidth, dstH, true)
        if (scaled !== src) src.recycle()
        return scaled
    }
}
