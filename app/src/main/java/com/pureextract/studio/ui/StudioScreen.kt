package com.pureextract.studio.ui

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.pureextract.studio.model.*
import com.pureextract.studio.util.FileExportUtils
import com.pureextract.studio.viewmodel.StudioViewModel
import java.io.File
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun StudioScreen(state: StudioUiState, vm: StudioViewModel) {
    val context = LocalContext.current
    val snackbarHostState = remember { SnackbarHostState() }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isNotEmpty()) vm.onVideosPicked(uris)
    }

    val legacyPermLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        vm.onLegacyPermissionResult(granted)
    }

    val requestLegacyPerm = {
        legacyPermLauncher.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
    }

    LaunchedEffect(state.statusToast) {
        val msg = state.statusToast ?: return@LaunchedEffect
        snackbarHostState.showSnackbar(msg)
        vm.clearToast()
    }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbarHostState) },
        containerColor = MaterialTheme.colorScheme.surface,
        topBar = {
            TopAppBar(
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.surface
                ),
                title = {
                    Column {
                        Text("PureExtract Studio", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Icon(
                                Icons.Rounded.VerifiedUser,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.tertiary,
                                modifier = Modifier.size(13.dp)
                            )
                            Text(
                                "100% On-Device · Zero INTERNET permission",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.tertiary
                            )
                        }
                    }
                },
                actions = {
                    IconButton(onClick = { vm.toggleTheme() }) {
                        Icon(
                            imageVector = if (state.darkTheme) Icons.Rounded.LightMode else Icons.Rounded.DarkMode,
                            contentDescription = "Toggle light or dark theme"
                        )
                    }
                }
            )
        }
    ) { padding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
            contentAlignment = Alignment.TopCenter
        ) {
            Column(
                modifier = Modifier
                    .widthIn(max = 840.dp)
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                // Step 1: Picker & Video Metadata Card
                PickerCard(
                    state = state,
                    onPick = { picker.launch(arrayOf("video/*")) },
                    onSwitchToSplit = { capMb ->
                        vm.updateSplitCapMb(capMb)
                        vm.selectTab(StudioTab.SPLIT)
                    }
                )

                // Batch Queue Card (shown when 2+ videos selected)
                AnimatedVisibility(visible = state.queue.size >= 2) {
                    BatchQueueCard(state = state, vm = vm)
                }

                // Error Banner
                AnimatedVisibility(visible = state.errorMessage != null) {
                    state.errorMessage?.let { err ->
                        Surface(
                            shape = RoundedCornerShape(14.dp),
                            color = MaterialTheme.colorScheme.errorContainer
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth().padding(start = 14.dp, end = 6.dp, top = 8.dp, bottom = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Text(
                                    err,
                                    color = MaterialTheme.colorScheme.onErrorContainer,
                                    style = MaterialTheme.typography.bodySmall,
                                    modifier = Modifier.weight(1f)
                                )
                                IconButton(onClick = { vm.clearError() }) {
                                    Icon(
                                        Icons.Rounded.Close,
                                        contentDescription = "Dismiss error",
                                        tint = MaterialTheme.colorScheme.onErrorContainer
                                    )
                                }
                            }
                        }
                    }
                }

                // Step 2: 3-Tab Segmented Mode Switcher
                SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                    StudioTab.entries.forEachIndexed { idx, tab ->
                        SegmentedButton(
                            selected = state.activeTab == tab,
                            onClick = { vm.selectTab(tab) },
                            shape = SegmentedButtonDefaults.itemShape(idx, StudioTab.entries.size),
                            icon = {
                                val icon = when (tab) {
                                    StudioTab.COMPRESS -> Icons.Rounded.Compress
                                    StudioTab.SPLIT -> Icons.Rounded.ContentCut
                                    StudioTab.AUDIO -> Icons.Rounded.GraphicEq
                                }
                                Icon(icon, contentDescription = null, modifier = Modifier.size(16.dp))
                            }
                        ) {
                            Text(tab.label, fontWeight = FontWeight.SemiBold, maxLines = 1)
                        }
                    }
                }

                // Active Progress Card
                AnimatedVisibility(visible = state.isBusy) {
                    Surface(
                        shape = RoundedCornerShape(18.dp),
                        color = MaterialTheme.colorScheme.surfaceContainerLow,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
                    ) {
                        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                                Text(state.progressLabel, style = MaterialTheme.typography.labelLarge, modifier = Modifier.weight(1f))
                                Text("${state.progressPct}%", fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
                            }
                            LinearProgressIndicator(
                                progress = { (state.progressPct / 100f).coerceIn(0f, 1f) },
                                modifier = Modifier.fillMaxWidth()
                            )
                            TextButton(onClick = { vm.cancelActiveTask() }) {
                                Text("Cancel")
                            }
                        }
                    }
                }

                // Active Panel
                AnimatedContent(targetState = state.activeTab, label = "tabPanel") { tab ->
                    when (tab) {
                        StudioTab.COMPRESS -> CompressPanel(state, vm, context, requestLegacyPerm)
                        StudioTab.SPLIT -> SplitPanel(state, vm, context, requestLegacyPerm)
                        StudioTab.AUDIO -> AudioPanel(state, vm, context, requestLegacyPerm)
                    }
                }

                // Recent Outputs History
                AnimatedVisibility(visible = state.history.isNotEmpty()) {
                    HistoryCard(state = state, vm = vm, context = context, requestLegacyPerm = requestLegacyPerm)
                }

                // Footer
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                Row(
                    modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        "PureExtract Studio v1.0.0 · Offline",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    TextButton(
                        onClick = {
                            try {
                                val intent = Intent(Intent.ACTION_VIEW, Uri.parse("https://github.com/Yatharth-2006/PureExtractStudio"))
                                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                context.startActivity(intent)
                            } catch (_: ActivityNotFoundException) {
                                FileExportUtils.copyToClipboard(context, "Repo URL", "https://github.com/Yatharth-2006/PureExtractStudio")
                            }
                        }
                    ) {
                        Text("Yatharth · GitHub ↗", style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold)
                    }
                }
                Spacer(Modifier.height(16.dp))
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PickerCard(
    state: StudioUiState,
    onPick: () -> Unit,
    onSwitchToSplit: (Double) -> Unit
) {
    Surface(
        shape = RoundedCornerShape(20.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLowest,
        tonalElevation = 1.dp,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.7f))
    ) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = when {
                            state.isInspecting -> "Inspecting media…"
                            state.metadata != null -> state.metadata.displayName
                            else -> "Pick one or more videos"
                        },
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    if (state.metadata == null && !state.isInspecting) {
                        Text(
                            "Shrink to an exact MB limit, split losslessly at keyframes, or copy 0%-loss audio.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                Spacer(Modifier.width(10.dp))
                FilledTonalButton(
                    onClick = onPick,
                    modifier = Modifier.heightIn(min = 48.dp)
                ) {
                    Icon(Icons.Rounded.VideoFile, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(if (state.metadata == null) "Choose" else "Change")
                }
            }

            if (state.isInspecting) {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            }

            state.metadata?.let { m ->
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    InfoBadge(m.containerLabel)
                    InfoBadge(formatDecimalBytes(m.sizeBytes))
                    InfoBadge("${m.displayWidth}×${m.displayHeight}")
                    InfoBadge("${Math.round(m.fps)} fps")
                    InfoBadge(formatTimeSec(m.durationSec))
                    InfoBadge(PureExtractLogic.friendlyCodecName(m.videoMime))
                    m.activeAudio?.let { InfoBadge("Audio: ${it.codecLabel}") }
                }

                // Live plan-aware smart advisor
                val plan = remember(m, state.compressOptions) {
                    PureExtractLogic.computeCompressionPlan(
                        srcSizeBytes = m.sizeBytes,
                        durationMs = m.durationMs,
                        width = m.width,
                        height = m.height,
                        rotationDegrees = m.rotationDegrees,
                        fps = m.fps,
                        audioBitrateBps = m.audioBitrateBps,
                        hasAudio = m.audioMime != null,
                        options = state.compressOptions
                    )
                }
                val isAlreadySmall = plan.targetCapBytes > 0L && m.sizeBytes <= plan.targetCapBytes
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = when {
                        isAlreadySmall -> MaterialTheme.colorScheme.tertiaryContainer
                        plan.recommendSplit -> MaterialTheme.colorScheme.secondaryContainer
                        else -> MaterialTheme.colorScheme.primaryContainer
                    }
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            plan.advisorMessage,
                            style = MaterialTheme.typography.bodySmall,
                            color = when {
                                isAlreadySmall -> MaterialTheme.colorScheme.onTertiaryContainer
                                plan.recommendSplit -> MaterialTheme.colorScheme.onSecondaryContainer
                                else -> MaterialTheme.colorScheme.onPrimaryContainer
                            },
                            modifier = Modifier.weight(1f)
                        )
                        val splitTargetMb = state.compressOptions.effectiveTargetMb
                        if (plan.recommendSplit && splitTargetMb != null) {
                            TextButton(onClick = { onSwitchToSplit(splitTargetMb) }) {
                                Text("Split →")
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun InfoBadge(text: String) {
    Surface(
        shape = RoundedCornerShape(8.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
        )
    }
}

@Composable
private fun BatchQueueCard(state: StudioUiState, vm: StudioViewModel) {
    Surface(
        shape = RoundedCornerShape(18.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
    ) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Text("Batch Queue (${state.queue.size} videos)", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                TextButton(enabled = !state.isBatchRunning, onClick = { vm.clearQueue() }) { Text("Clear") }
            }
            Row(
                modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                state.queue.forEachIndexed { idx, item ->
                    val selected = idx == state.activeQueueIdx
                    val badgeText = when (item.status) {
                        QueueItemStatus.PENDING -> "Queued"
                        QueueItemStatus.RUNNING -> "Working…"
                        QueueItemStatus.DONE -> item.badge.ifBlank { "Done" }
                        QueueItemStatus.ERROR -> item.badge.ifBlank { "Error" }
                    }
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = if (selected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerLowest,
                        border = BorderStroke(
                            if (selected) 1.5.dp else 1.dp,
                            if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant
                        ),
                        modifier = Modifier.clickable(enabled = !state.isBatchRunning) { vm.selectQueueItem(idx) }
                    ) {
                        Column(modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp).widthIn(max = 160.dp)) {
                            Text(item.displayName, style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(
                                badgeText,
                                style = MaterialTheme.typography.labelSmall,
                                color = when (item.status) {
                                    QueueItemStatus.DONE -> MaterialTheme.colorScheme.tertiary
                                    QueueItemStatus.ERROR -> MaterialTheme.colorScheme.error
                                    else -> MaterialTheme.colorScheme.onSurfaceVariant
                                }
                            )
                        }
                    }
                }
            }
            val batchEnabled = !state.isBatchRunning && !state.isBusy && state.activeTab != StudioTab.SPLIT
            Button(
                enabled = batchEnabled,
                onClick = { vm.runBatchQueue() },
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
            ) {
                Text(
                    when {
                        state.isBatchRunning -> "Processing batch…"
                        state.activeTab == StudioTab.AUDIO -> "Extract All ${state.queue.size} Audio Tracks"
                        state.activeTab == StudioTab.SPLIT -> "Batch mode works on Shrink & Audio"
                        else -> "Shrink All ${state.queue.size} Videos"
                    },
                    fontWeight = FontWeight.Bold
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CompressPanel(
    state: StudioUiState,
    vm: StudioViewModel,
    context: Context,
    requestLegacyPerm: () -> Unit
) {
    var showAdvanced by remember { mutableStateOf(false) }
    val opts = state.compressOptions
    val meta = state.metadata

    Surface(
        shape = RoundedCornerShape(20.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLowest,
        tonalElevation = 1.dp,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.7f))
    ) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("Target destination", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)

            // 3x2 Preset Grid
            TargetPreset.entries.chunked(3).forEach { rowItems ->
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    rowItems.forEach { preset ->
                        val selected = opts.preset == preset
                        Surface(
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 56.dp)
                                .clickable { vm.selectPreset(preset) },
                            shape = RoundedCornerShape(14.dp),
                            color = if (selected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerLow,
                            border = BorderStroke(
                                if (selected) 1.5.dp else 1.dp,
                                if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant
                            )
                        ) {
                            Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.Center) {
                                Text(
                                    preset.title,
                                    style = MaterialTheme.typography.labelLarge,
                                    color = if (selected) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurface,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    preset.subtitle,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (selected) MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.8f) else MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                }
            }

            // Custom MB decimal field — keyed ONLY on preset so typing "12.5" never jumps cursor!
            if (opts.preset != TargetPreset.ARCHIVE_HQ) {
                var mbText by remember(opts.preset) {
                    mutableStateOf((opts.effectiveTargetMb ?: opts.customMb).toString())
                }
                val parsedMb = mbText.toDoubleOrNull()
                val invalidMb = parsedMb == null || parsedMb < 0.5 || parsedMb > 2000.0
                OutlinedTextField(
                    value = mbText,
                    onValueChange = { txt ->
                        mbText = txt
                        val v = txt.toDoubleOrNull()
                        if (v != null && v in 0.5..2000.0) {
                            vm.updateCompressOptions { it.copy(preset = TargetPreset.CUSTOM, customMb = v) }
                        }
                    },
                    isError = invalidMb,
                    label = { Text("Target Max Size (Decimal MB)") },
                    supportingText = {
                        Text(if (invalidMb) "Enter a number between 0.5 and 2000 MB" else "Uses decimal MB (1 MB = 1,000,000 bytes)")
                    },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            } else {
                // Quality slider for Archive HQ mode
                Column {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text("Visual Quality", style = MaterialTheme.typography.labelLarge)
                        Text(
                            "${opts.qualityPct}% · CRF ~${PureExtractLogic.qualityToCrfApprox(opts.qualityPct)}",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                    Slider(
                        value = opts.qualityPct.toFloat(),
                        onValueChange = { v -> vm.updateCompressOptions { it.copy(qualityPct = v.toInt()) } },
                        valueRange = 40f..96f
                    )
                }
            }

            // Live Pre-Compression Estimate
            meta?.let { m ->
                val plan = remember(m, opts) {
                    PureExtractLogic.computeCompressionPlan(
                        srcSizeBytes = m.sizeBytes,
                        durationMs = m.durationMs,
                        width = m.width,
                        height = m.height,
                        rotationDegrees = m.rotationDegrees,
                        fps = m.fps,
                        audioBitrateBps = m.audioBitrateBps,
                        hasAudio = m.audioMime != null,
                        options = opts
                    )
                }
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerLow
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(12.dp),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        EstimateCol("Est. Output", "~${formatDecimalBytes(plan.estimatedTotalBytes)}")
                        EstimateCol("Bitrate", formatBitrate(plan.targetVideoBps))
                        EstimateCol("Resolution", "${plan.targetWidth}×${plan.targetHeight}")
                    }
                }
            }

            // Auto-Optimize Switch
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(Modifier.weight(1f)) {
                    Text("Auto-Optimize Sharpness", style = MaterialTheme.typography.labelLarge)
                    Text(
                        "Automatically downscales only when bitrate is too low for native resolution",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Spacer(Modifier.width(8.dp))
                Switch(
                    checked = opts.autoOptimize,
                    onCheckedChange = { a -> vm.updateCompressOptions { it.copy(autoOptimize = a) } }
                )
            }

            // Collapsible Pro Controls (now includes REAL Trim slider + frame preview!)
            OutlinedButton(
                onClick = { showAdvanced = !showAdvanced },
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
            ) {
                Icon(
                    if (showAdvanced) Icons.Rounded.ExpandLess else Icons.Rounded.Tune,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(Modifier.width(8.dp))
                Text(if (showAdvanced) "Hide Pro Controls" else "Pro Controls (Trim, Codec, Resolution, Audio)")
            }

            AnimatedVisibility(visible = showAdvanced) {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    // Trim Controls
                    if (meta != null && meta.durationSec > 0.6) {
                        val maxDur = meta.durationSec.toFloat()
                        val trimStart = opts.trimStartSec.toFloat().coerceIn(0f, (maxDur - 0.3f).coerceAtLeast(0f))
                        val trimEnd = opts.trimEndSec.toFloat().let { if (it <= 0.3f) maxDur else it }
                            .coerceIn((trimStart + 0.3f).coerceAtMost(maxDur), maxDur)
                        var previewSec by remember(meta.uri) { mutableDoubleStateOf(trimStart.toDouble()) }

                        Surface(
                            shape = RoundedCornerShape(14.dp),
                            color = MaterialTheme.colorScheme.surfaceContainerLow
                        ) {
                            Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                                    Text("Trim Clip", style = MaterialTheme.typography.labelLarge)
                                    Text(
                                        "${formatTimeSec(trimStart.toDouble())} → ${formatTimeSec(trimEnd.toDouble())} (${formatTimeSec((trimEnd - trimStart).toDouble())})",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.primary
                                    )
                                }
                                TrimThumbnailPreview(uri = meta.uri, timeSec = previewSec)
                                RangeSlider(
                                    value = trimStart..trimEnd,
                                    onValueChange = { range ->
                                        val changedStart = kotlin.math.abs(range.start - trimStart) > 0.01f
                                        previewSec = (if (changedStart) range.start else range.endInclusive).toDouble()
                                        vm.updateCompressOptions {
                                            it.copy(
                                                trimStartSec = range.start.toDouble(),
                                                trimEndSec = range.endInclusive.toDouble()
                                            )
                                        }
                                    },
                                    valueRange = 0f..maxDur
                                )
                                TextButton(onClick = {
                                    previewSec = 0.0
                                    vm.updateCompressOptions { it.copy(trimStartSec = 0.0, trimEndSec = meta.durationSec) }
                                }) {
                                    Text("Reset Full Length")
                                }
                            }
                        }
                    }

                    // Codec selector with device HEVC probe note
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text("Video Codec", style = MaterialTheme.typography.labelLarge)
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            VideoCodecOption.entries.forEach { c ->
                                val disabledHevc = c == VideoCodecOption.HEVC && !state.hevcSupported
                                FilterChip(
                                    selected = opts.codec == c,
                                    onClick = { vm.updateCompressOptions { it.copy(codec = c) } },
                                    label = {
                                        Text(
                                            when {
                                                disabledHevc -> "H.265 (Fallback → H.264)"
                                                c == VideoCodecOption.H264 -> "H.264 (Fastest)"
                                                else -> "H.265 / HEVC (Smaller)"
                                            }
                                        )
                                    }
                                )
                            }
                        }
                    }

                    // Resolution Cap
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text("Max Resolution", style = MaterialTheme.typography.labelLarge)
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            ResolutionCap.entries.forEach { r ->
                                FilterChip(
                                    selected = opts.resolutionCap == r,
                                    onClick = { vm.updateCompressOptions { it.copy(resolutionCap = r) } },
                                    label = { Text(r.label) }
                                )
                            }
                        }
                    }

                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                        Text("Mute / remove audio track", style = MaterialTheme.typography.bodySmall)
                        Switch(checked = opts.muteAudio, onCheckedChange = { m -> vm.updateCompressOptions { it.copy(muteAudio = m) } })
                    }
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                        Text("Auto-retry tighter if over MB cap", style = MaterialTheme.typography.bodySmall)
                        Switch(checked = opts.autoRetryTighter, onCheckedChange = { a -> vm.updateCompressOptions { it.copy(autoRetryTighter = a) } })
                    }
                }
            }

            Button(
                onClick = { vm.runCompression() },
                enabled = meta != null && !state.isBusy,
                modifier = Modifier.fillMaxWidth().height(50.dp)
            ) {
                val label = opts.effectiveTargetMb?.let { "Shrink to ≤${String.format(Locale.US, "%.1f", it)} MB" } ?: "Shrink Video (Archive HQ)"
                Text(if (meta == null) "Pick a Video First" else label, fontWeight = FontWeight.Bold)
            }

            // Result Card with SSIM/PSNR + Split-Slider Frame Preview
            state.compressionResult?.let { res ->
                val bg = if (res.overCap) MaterialTheme.colorScheme.errorContainer else MaterialTheme.colorScheme.tertiaryContainer
                val fg = if (res.overCap) MaterialTheme.colorScheme.onErrorContainer else MaterialTheme.colorScheme.onTertiaryContainer
                Surface(shape = RoundedCornerShape(16.dp), color = bg) {
                    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text(
                            if (res.overCap) {
                                "Over cap: ${formatDecimalBytes(res.sizeBytes)} (target ${formatDecimalBytes(res.targetCapBytes)})"
                            } else {
                                "Ready: ${formatDecimalBytes(res.sizeBytes)} (${String.format(Locale.US, "%.1f%%", res.savedPct)} smaller)"
                            },
                            fontWeight = FontWeight.Bold,
                            color = fg
                        )
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            val timeStr = if (res.elapsedMs < 1000) "${res.elapsedMs} ms" else "${String.format(Locale.US, "%.1f", res.elapsedMs / 1000.0)} s"
                            InfoBadge("${res.codecLabel} · ${res.outWidth}×${res.outHeight}")
                            InfoBadge(formatBitrate(res.outputBitrateBps))
                            InfoBadge("In $timeStr")
                            res.qualityReport?.let { q ->
                                InfoBadge("SSIM ${String.format(Locale.US, "%.1f%%", q.ssimPct)}")
                                InfoBadge("PSNR ${String.format(Locale.US, "%.1f dB", q.psnrDb)}")
                            } ?: InfoBadge("Measuring SSIM…")
                        }
                        if (res.isTrimmed) {
                            Text("Trimmed clip: ${formatTimeSec(res.clipDurationSec)} (${formatTimeSec(res.trimStartMs / 1000.0)} → ${formatTimeSec(res.trimEndMs / 1000.0)})", style = MaterialTheme.typography.labelSmall, color = fg)
                        }

                        if (meta != null && res.file.exists()) {
                            SplitComparePreview(
                                origUri = meta.uri,
                                compFile = res.file,
                                trimStartMs = res.trimStartMs,
                                clipDurationMs = (res.trimEndMs - res.trimStartMs).coerceAtLeast(300L)
                            )
                        }

                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(onClick = { vm.saveFileToDownloads(res.file, res.file.name, "video/mp4", requestLegacyPerm) }) {
                                Text("Save")
                            }
                            FilledTonalButton(onClick = { FileExportUtils.shareFile(context, res.file, "video/mp4", "Share Video") }) {
                                Text("Share")
                            }
                            if (res.overCap) {
                                OutlinedButton(onClick = { vm.reencodeTighter() }) { Text("Retry Tighter") }
                            }
                        }
                        TextButton(onClick = { vm.handoffCompressedToSplit() }) {
                            Text("Split this compressed video into parts →")
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun EstimateCol(label: String, value: String) {
    Column {
        Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SplitPanel(
    state: StudioUiState,
    vm: StudioViewModel,
    context: Context,
    requestLegacyPerm: () -> Unit
) {
    Surface(
        shape = RoundedCornerShape(20.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLowest,
        tonalElevation = 1.dp,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.7f))
    ) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("Lossless Keyframe Splitter (0% Re-encode)", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)

            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                FilterChip(
                    selected = state.splitMode == SplitMode.MAX_SIZE_MB,
                    onClick = { vm.updateSplitMode(SplitMode.MAX_SIZE_MB) },
                    label = { Text("Max MB / Part") }
                )
                FilterChip(
                    selected = state.splitMode == SplitMode.FIXED_PARTS,
                    onClick = { vm.updateSplitMode(SplitMode.FIXED_PARTS) },
                    label = { Text("Fixed Parts") }
                )
            }

            if (state.splitMode == SplitMode.MAX_SIZE_MB) {
                var capText by remember { mutableStateOf(state.splitCapMb.toString()) }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf(8.0, 8.4, 9.5, 15.0, 24.5).forEach { mb ->
                        FilterChip(
                            selected = state.splitCapMb == mb,
                            onClick = {
                                capText = mb.toString()
                                vm.updateSplitCapMb(mb)
                            },
                            label = { Text("$mb MB") }
                        )
                    }
                }
                val parsed = capText.toDoubleOrNull()
                val invalid = parsed == null || parsed < 0.5 || parsed > 2000.0
                OutlinedTextField(
                    value = capText,
                    onValueChange = { txt ->
                        capText = txt
                        val v = txt.toDoubleOrNull()
                        if (v != null && v in 0.5..2000.0) vm.updateSplitCapMb(v)
                    },
                    isError = invalid,
                    label = { Text("Custom Max MB per Part") },
                    supportingText = { Text(if (invalid) "Enter 0.5–2000 MB" else "Post-mux midpoint GOP re-split enforces the cap") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            } else {
                // Keep raw text draft local so typing multi-digit numbers (e.g. "12") never snaps to "2"!
                var nText by remember { mutableStateOf(state.splitPartsCount.toString()) }
                val parsed = nText.toIntOrNull()
                val invalid = parsed == null || parsed !in 2..99
                OutlinedTextField(
                    value = nText,
                    onValueChange = { t ->
                        nText = t
                        val v = t.toIntOrNull()
                        if (v != null && v in 2..99) vm.updateSplitPartsCount(v)
                    },
                    isError = invalid,
                    label = { Text("Number of Parts (2–99)") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            }

            OutlinedTextField(
                value = state.splitBaseName,
                onValueChange = { vm.updateSplitBaseName(it) },
                label = { Text("Base Filename (renames files on disk)") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )

            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                NamingStyle.entries.forEach { st ->
                    FilterChip(
                        selected = state.splitNaming == st,
                        onClick = { vm.updateSplitNaming(st) },
                        label = { Text(st.label, maxLines = 1) }
                    )
                }
            }

            state.splitGopWarning?.let { w ->
                Surface(shape = RoundedCornerShape(12.dp), color = MaterialTheme.colorScheme.errorContainer) {
                    Text(
                        w,
                        modifier = Modifier.padding(12.dp),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onErrorContainer
                    )
                }
            }

            Button(
                onClick = { vm.runLosslessSplit() },
                enabled = state.metadata != null && !state.isBusy,
                modifier = Modifier.fillMaxWidth().height(50.dp)
            ) {
                Text(if (state.metadata == null) "Pick a Video First" else "Split Losslessly", fontWeight = FontWeight.Bold)
            }

            if (state.splitParts.isNotEmpty()) {
                val sentCount = state.splitParts.count { it.sent }
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        "$sentCount/${state.splitParts.size} marked sent",
                        style = MaterialTheme.typography.labelLarge,
                        modifier = Modifier.align(Alignment.CenterVertically)
                    )
                    FilledTonalButton(onClick = { vm.saveAllSplitParts(requestLegacyPerm) }) { Text("Save All") }
                    OutlinedButton(onClick = { vm.copySplitUploadNote() }) { Text("Copy Note") }
                    if (sentCount > 0) {
                        TextButton(onClick = { vm.clearSentFlags() }) { Text("Reset Sent") }
                    }
                }

                state.splitParts.forEach { part ->
                    val partColor = when {
                        part.overCap -> MaterialTheme.colorScheme.errorContainer
                        part.sent -> MaterialTheme.colorScheme.tertiaryContainer
                        else -> MaterialTheme.colorScheme.surfaceContainerLow
                    }
                    Surface(shape = RoundedCornerShape(14.dp), color = partColor) {
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                                modifier = Modifier.weight(1f)
                            ) {
                                FilledTonalIconButton(
                                    onClick = { vm.togglePartSent(part.index) },
                                    modifier = Modifier.size(44.dp)
                                ) {
                                    Text(
                                        if (part.sent) "✓" else (part.index + 1).toString().padStart(2, '0'),
                                        fontWeight = FontWeight.Bold
                                    )
                                }
                                Column {
                                    Text(part.filename, style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    Text(
                                        "${formatDecimalBytes(part.sizeBytes)} · ${formatTimeSec(part.startMs / 1000.0)} → ${formatTimeSec(part.endMs / 1000.0)}" +
                                            if (part.overCap) " · Over cap" else "",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = if (part.overCap) MaterialTheme.colorScheme.onErrorContainer else MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                            Row {
                                IconButton(onClick = { vm.saveFileToDownloads(part.file, part.filename, "video/mp4", requestLegacyPerm) }) {
                                    Icon(Icons.Rounded.Download, contentDescription = "Save ${part.filename}")
                                }
                                IconButton(onClick = { FileExportUtils.shareFile(context, part.file, "video/mp4", part.filename) }) {
                                    Icon(Icons.Rounded.Share, contentDescription = "Share ${part.filename}")
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AudioPanel(
    state: StudioUiState,
    vm: StudioViewModel,
    context: Context,
    requestLegacyPerm: () -> Unit
) {
    val meta = state.metadata
    val activeTrack = meta?.activeAudio

    Surface(
        shape = RoundedCornerShape(20.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLowest,
        tonalElevation = 1.dp,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.7f))
    ) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("0%-Loss Audio Extractor", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
            Text(
                "Copies raw audio frames without decoding or re-encoding: AAC → M4A/ADTS, MP3 → MP3, PCM → WAV, Opus → OGG, FLAC → FLAC.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            // Multi-track selector
            if (meta != null && meta.audioTracks.isNotEmpty()) {
                if (meta.audioTracks.size > 1) {
                    Text("Select Audio Track", style = MaterialTheme.typography.labelLarge)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        meta.audioTracks.forEachIndexed { idx, tr ->
                            FilterChip(
                                selected = idx == meta.selectedAudioTrackIdx,
                                onClick = { vm.selectAudioTrack(idx) },
                                label = {
                                    Text("#${tr.displayIndex}${tr.language?.let { " $it" } ?: ""} · ${tr.codecLabel}")
                                }
                            )
                        }
                    }
                }

                activeTrack?.let { tr ->
                    Surface(shape = RoundedCornerShape(12.dp), color = MaterialTheme.colorScheme.surfaceContainerLow) {
                        FlowRow(
                            modifier = Modifier.fillMaxWidth().padding(10.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            InfoBadge("Codec: ${tr.codecLabel}")
                            InfoBadge("${tr.sampleRate} Hz")
                            InfoBadge("${tr.channels} ch")
                            InfoBadge(formatBitrate(tr.bitrateBps))
                        }
                    }

                    Text("Output Container", style = MaterialTheme.typography.labelLarge)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        tr.supportedFormats.forEach { fmt ->
                            FilterChip(
                                selected = state.selectedAudioFormat == fmt,
                                onClick = { vm.selectAudioFormat(fmt) },
                                label = { Text(fmt.label) }
                            )
                        }
                    }
                }
            }

            Button(
                onClick = { vm.runAudioExtraction() },
                enabled = activeTrack != null && !state.isBusy,
                modifier = Modifier.fillMaxWidth().height(50.dp)
            ) {
                Text(
                    when {
                        meta == null -> "Pick a Video First"
                        activeTrack == null -> "No Audio Track Found"
                        else -> "Extract Lossless .${state.selectedAudioFormat.ext.uppercase(Locale.US)}"
                    },
                    fontWeight = FontWeight.Bold
                )
            }

            state.audioResult?.let { res ->
                Surface(shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.tertiaryContainer) {
                    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text(res.filename, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.onTertiaryContainer)
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            InfoBadge(formatDecimalBytes(res.sizeBytes))
                            InfoBadge("${res.codecLabel} · .${res.formatLabel}")
                            InfoBadge("${res.sampleRate} Hz · ${res.channels}ch")
                            InfoBadge("0% Loss · ${res.elapsedMs} ms")
                        }
                        if (res.file.exists()) {
                            InlineAudioPlayer(file = res.file)
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(onClick = { vm.saveFileToDownloads(res.file, res.filename, res.mimeType, requestLegacyPerm) }) {
                                Text("Save")
                            }
                            FilledTonalButton(onClick = { FileExportUtils.shareFile(context, res.file, res.mimeType, res.filename) }) {
                                Text("Share")
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun HistoryCard(
    state: StudioUiState,
    vm: StudioViewModel,
    context: Context,
    requestLegacyPerm: () -> Unit
) {
    Surface(
        shape = RoundedCornerShape(20.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
    ) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Text("Recent Outputs (${state.history.size})", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                TextButton(onClick = { vm.clearHistory() }) { Text("Clear") }
            }
            state.history.take(8).forEach { item ->
                val f = File(item.filePath)
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerLowest
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(start = 12.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(item.filename, style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(item.subtitle, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        IconButton(onClick = { vm.saveFileToDownloads(f, item.filename, item.mimeType, requestLegacyPerm) }) {
                            Icon(Icons.Rounded.Download, contentDescription = "Save ${item.filename}")
                        }
                        IconButton(onClick = { FileExportUtils.shareFile(context, f, item.mimeType, item.filename) }) {
                            Icon(Icons.Rounded.Share, contentDescription = "Share ${item.filename}")
                        }
                        IconButton(onClick = { vm.deleteHistoryEntry(item) }) {
                            Icon(Icons.Rounded.DeleteOutline, contentDescription = "Delete ${item.filename}")
                        }
                    }
                }
            }
        }
    }
}
