package com.pureextract.studio.ui

import android.graphics.Bitmap
import android.media.MediaPlayer
import android.net.Uri
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.SwapHoriz
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.pureextract.studio.engine.QualityMetrics
import com.pureextract.studio.model.formatTimeSec
import kotlinx.coroutines.delay
import java.io.File
import kotlin.math.roundToInt

/**
 * Interactive Original vs. Compressed split-slider frame comparison using real decoded frames
 * at selectable timeline positions.
 */
@Composable
fun SplitComparePreview(
    origUri: Uri,
    compFile: File,
    trimStartMs: Long,
    clipDurationMs: Long,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    var sampleFrac by remember(compFile.absolutePath) { mutableFloatStateOf(0.5f) }
    var splitPos by remember(compFile.absolutePath) { mutableFloatStateOf(0.5f) }
    var frames by remember(compFile.absolutePath, sampleFrac) {
        mutableStateOf<QualityMetrics.ComparisonFrames?>(null)
    }
    var isLoading by remember(compFile.absolutePath, sampleFrac) { mutableStateOf(true) }

    LaunchedEffect(origUri, compFile.absolutePath, sampleFrac) {
        isLoading = true
        val relMs = (clipDurationMs * sampleFrac).toLong().coerceAtLeast(0L)
        frames = QualityMetrics.extractComparisonFrames(context, origUri, compFile, trimStartMs, relMs, 720)
        isLoading = false
    }

    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        val loaded = frames
        if (isLoading) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(170.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(MaterialTheme.colorScheme.surfaceContainerHigh),
                contentAlignment = Alignment.Center
            ) {
                CircularProgressIndicator(modifier = Modifier.size(28.dp), strokeWidth = 2.5.dp)
            }
        } else if (loaded != null) {
            val origImg = remember(loaded.original) { loaded.original.asImageBitmap() }
            val compImg = remember(loaded.compressed) { loaded.compressed.asImageBitmap() }
            val aspect = (loaded.original.width.toFloat() / loaded.original.height.coerceAtLeast(1))
                .coerceIn(0.6f, 2.2f)

            BoxWithConstraints(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 160.dp, max = 260.dp)
                    .aspectRatio(aspect, matchHeightConstraintsFirst = false)
                    .clip(RoundedCornerShape(12.dp))
                    .background(Color.Black)
                    .semantics { contentDescription = "Original versus compressed split comparison slider" }
                    .pointerInput(Unit) {
                        detectTapGestures { pos ->
                            if (size.width > 0) splitPos = (pos.x / size.width).coerceIn(0.05f, 0.95f)
                        }
                    }
                    .pointerInput(Unit) {
                        detectHorizontalDragGestures { change, _ ->
                            change.consume()
                            if (size.width > 0) splitPos = (change.position.x / size.width).coerceIn(0.05f, 0.95f)
                        }
                    }
            ) {
                Canvas(modifier = Modifier.fillMaxSize()) {
                    val dst = IntSize(size.width.roundToInt(), size.height.roundToInt())
                    drawImage(image = compImg, dstSize = dst)
                    val dividerX = size.width * splitPos
                    clipRect(left = 0f, top = 0f, right = dividerX, bottom = size.height) {
                        drawImage(image = origImg, dstSize = dst)
                    }
                    drawLine(
                        color = Color.White,
                        start = Offset(dividerX, 0f),
                        end = Offset(dividerX, size.height),
                        strokeWidth = 3f
                    )
                }

                // Divider handle
                val boxWidthPx = constraints.maxWidth.toFloat()
                val handleHalfPx = with(androidx.compose.ui.platform.LocalDensity.current) { 16.dp.toPx() }
                Box(
                    modifier = Modifier
                        .align(Alignment.CenterStart)
                        .offset {
                            androidx.compose.ui.unit.IntOffset(
                                x = (boxWidthPx * splitPos - handleHalfPx).roundToInt(),
                                y = 0
                            )
                        }
                        .size(32.dp)
                        .clip(CircleShape)
                        .background(Color.White.copy(alpha = 0.92f)),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Rounded.SwapHoriz,
                        contentDescription = null,
                        tint = Color(0xFF1F1F1F),
                        modifier = Modifier.size(18.dp)
                    )
                }

                Surface(
                    shape = RoundedCornerShape(6.dp),
                    color = Color.Black.copy(alpha = 0.6f),
                    modifier = Modifier.align(Alignment.TopStart).padding(8.dp)
                ) {
                    Text("ORIG", style = MaterialTheme.typography.labelSmall, color = Color.White, modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp))
                }
                Surface(
                    shape = RoundedCornerShape(6.dp),
                    color = Color.Black.copy(alpha = 0.6f),
                    modifier = Modifier.align(Alignment.TopEnd).padding(8.dp)
                ) {
                    Text("COMP", style = MaterialTheme.typography.labelSmall, color = Color.White, modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp))
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("Frame:", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                listOf(0.2f to "20%", 0.5f to "50%", 0.8f to "80%").forEach { (frac, label) ->
                    FilterChip(
                        selected = sampleFrac == frac,
                        onClick = { sampleFrac = frac },
                        label = { Text(label) }
                    )
                }
            }
        }
    }
}

/**
 * Shows a debounced thumbnail frame for the selected trim playhead position.
 */
@Composable
fun TrimThumbnailPreview(uri: Uri, timeSec: Double, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    var bmp by remember(uri) { mutableStateOf<Bitmap?>(null) }
    LaunchedEffect(uri, (timeSec * 2).roundToInt()) {
        delay(120L)
        val next = QualityMetrics.extractFrame(context, uri, (timeSec * 1000.0).toLong(), 480)
        if (next != null) bmp = next
    }
    bmp?.let { bitmap ->
        val img = remember(bitmap) { bitmap.asImageBitmap() }
        Image(
            bitmap = img,
            contentDescription = "Trim preview frame at ${formatTimeSec(timeSec)}",
            contentScale = ContentScale.Crop,
            modifier = modifier
                .fillMaxWidth()
                .height(132.dp)
                .clip(RoundedCornerShape(12.dp))
                .background(MaterialTheme.colorScheme.surfaceContainerHigh)
        )
    }
}

/**
 * Minimal offline MediaPlayer preview control for extracted audio files.
 */
@Composable
fun InlineAudioPlayer(file: File, modifier: Modifier = Modifier) {
    var isPlaying by remember(file.absolutePath) { mutableStateOf(false) }
    var posMs by remember(file.absolutePath) { mutableIntStateOf(0) }
    var durMs by remember(file.absolutePath) { mutableIntStateOf(1) }
    var errorMsg by remember(file.absolutePath) { mutableStateOf<String?>(null) }

    val player = remember(file.absolutePath) {
        MediaPlayer().apply {
            try {
                setDataSource(file.absolutePath)
                prepare()
                durMs = duration.coerceAtLeast(1)
                setOnCompletionListener {
                    isPlaying = false
                    posMs = 0
                }
            } catch (e: Exception) {
                errorMsg = "Preview unavailable for this container (${e.javaClass.simpleName})."
            }
        }
    }

    DisposableEffect(player) {
        onDispose {
            try {
                if (player.isPlaying) player.stop()
            } catch (_: Exception) {}
            try { player.release() } catch (_: Exception) {}
        }
    }

    LaunchedEffect(isPlaying) {
        while (isPlaying) {
            posMs = try { player.currentPosition } catch (_: Exception) { posMs }
            delay(200L)
        }
    }

    if (errorMsg != null) {
        Text(errorMsg!!, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        return
    }

    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(MaterialTheme.colorScheme.surfaceContainerLowest)
            .padding(horizontal = 8.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        FilledIconButton(
            onClick = {
                try {
                    if (isPlaying) {
                        player.pause()
                        isPlaying = false
                    } else {
                        player.start()
                        isPlaying = true
                    }
                } catch (_: Exception) {
                    errorMsg = "Could not play preview."
                }
            },
            modifier = Modifier.size(44.dp)
        ) {
            Icon(
                imageVector = if (isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                contentDescription = if (isPlaying) "Pause preview" else "Play preview"
            )
        }
        Column(modifier = Modifier.weight(1f)) {
            Slider(
                value = (posMs.toFloat() / durMs.coerceAtLeast(1)).coerceIn(0f, 1f),
                onValueChange = { frac ->
                    val target = (frac * durMs).toInt()
                    posMs = target
                    try { player.seekTo(target) } catch (_: Exception) {}
                },
                modifier = Modifier.fillMaxWidth().height(28.dp)
            )
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text(formatTimeSec(posMs / 1000.0), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(formatTimeSec(durMs / 1000.0), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}
