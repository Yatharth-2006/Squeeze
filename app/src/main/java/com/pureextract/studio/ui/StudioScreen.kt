package com.pureextract.studio.ui

import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.pureextract.studio.model.*
import com.pureextract.studio.util.FileExportUtils
import com.pureextract.studio.viewmodel.StudioViewModel

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun StudioScreen(state: StudioUiState, vm: StudioViewModel) {
    val context = LocalContext.current
    val snackbarHostState = remember { SnackbarHostState() }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) vm.onVideoPicked(uri)
    }

    LaunchedEffect(state.statusToast) {
        val msg = state.statusToast ?: return@LaunchedEffect
        snackbarHostState.showSnackbar(msg)
        vm.clearToast()
    }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text("PureExtract Studio", fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleMedium)
                        Text(
                            "100% On-Device · No Internet Permission",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.tertiary
                        )
                    }
                },
                actions = {
                    IconButton(onClick = { vm.toggleTheme() }) {
                        Icon(
                            imageVector = if (state.darkTheme) Icons.Rounded.LightMode else Icons.Rounded.DarkMode,
                            contentDescription = "Toggle Theme"
                        )
                    }
                }
            )
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            // Step 1: Unified Video Picker Card
            ElevatedCard(
                shape = RoundedCornerShape(20.dp),
                colors = CardDefaults.elevatedCardColors(containerColor = MaterialTheme.colorScheme.surface)
            ) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = state.metadata?.displayName ?: "Pick a video to begin",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                        Spacer(Modifier.width(8.dp))
                        FilledTonalButton(onClick = { picker.launch(arrayOf("video/*")) }) {
                            Icon(Icons.Rounded.VideoFile, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(if (state.metadata == null) "Choose" else "Change")
                        }
                    }

                    state.metadata?.let { m ->
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            AssistChip(onClick = {}, label = { Text(formatDecimalBytes(m.sizeBytes)) })
                            AssistChip(onClick = {}, label = { Text("${m.width}×${m.height}") })
                            AssistChip(onClick = {}, label = { Text(formatTimeSec(m.durationSec)) })
                        }
                        // Plain-English Smart Advisor for Laymen
                        val capMb = state.compressOptions.effectiveTargetMb
                        if (capMb != null) {
                            val capBytes = (capMb * DECIMAL_MB).toLong()
                            val estParts = kotlin.math.ceil(m.sizeBytes / (capBytes * 0.92)).toInt().coerceAtLeast(2)
                            val estBps = ((capBytes * 0.85 * 8.0) / m.durationSec)
                            val estBpp = estBps / (m.width.coerceAtLeast(640) * m.height.coerceAtLeast(360) * 30.0)
                            val advisorMsg = when {
                                m.sizeBytes <= capBytes -> "Good news: Your video (${formatDecimalBytes(m.sizeBytes)}) already fits under $capMb MB!"
                                estBpp < 0.025 -> "Smart Tip: This video is long for $capMb MB. Splitting into $estParts parts keeps 100% original sharpness."
                                else -> "Smart Plan: Auto-Optimize will shrink this cleanly under $capMb MB while keeping it sharp."
                            }
                            Surface(
                                shape = RoundedCornerShape(12.dp),
                                color = if (m.sizeBytes <= capBytes) MaterialTheme.colorScheme.tertiaryContainer else MaterialTheme.colorScheme.primaryContainer
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth().padding(10.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Text(advisorMsg, style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                                    if (m.sizeBytes > capBytes && estBpp < 0.025) {
                                        TextButton(onClick = { vm.updateSplitCapMb(capMb); vm.selectTab(StudioTab.SPLIT) }) {
                                            Text("Split →")
                                        }
                                    }
                                }
                            }
                        }
                    } ?: Text(
                        "Pick once to Compress for any MB limit, Split losslessly at keyframes, or Extract 0%-loss audio.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            // Error banner
            state.errorMessage?.let { err ->
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = MaterialTheme.colorScheme.errorContainer
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(err, color = MaterialTheme.colorScheme.onErrorContainer, style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                        IconButton(onClick = { vm.clearError() }) {
                            Icon(Icons.Rounded.Close, contentDescription = "Dismiss")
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
                        shape = SegmentedButtonDefaults.itemShape(idx, StudioTab.entries.size)
                    ) {
                        Text(tab.label, fontWeight = FontWeight.SemiBold)
                    }
                }
            }

            // Active Progress Indicator
            if (state.isBusy) {
                ElevatedCard(shape = RoundedCornerShape(18.dp)) {
                    Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            Text(state.progressLabel, style = MaterialTheme.typography.labelLarge)
                            Text("${state.progressPct}%", fontWeight = FontWeight.Bold)
                        }
                        LinearProgressIndicator(
                            progress = { state.progressPct / 100f },
                            modifier = Modifier.fillMaxWidth()
                        )
                        TextButton(onClick = { vm.cancelActiveTask() }) {
                            Text("Cancel")
                        }
                    }
                }
            }

            // Tab Content
            when (state.activeTab) {
                StudioTab.COMPRESS -> CompressPanel(state, vm, context)
                StudioTab.SPLIT -> SplitPanel(state, vm, context)
                StudioTab.AUDIO -> AudioPanel(state, vm, context)
            }

            // Developer Credit Footer (opens browser via Intent — still 0 INTERNET permissions)
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            Row(
                modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    "PureExtract Studio · Offline",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                TextButton(
                    onClick = {
                        val intent = Intent(Intent.ACTION_VIEW, Uri.parse("https://github.com/Yatharth-2006"))
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        context.startActivity(intent)
                    }
                ) {
                    Text("Developed by Yatharth (GitHub) ↗", style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold)
                }
            }
            Spacer(Modifier.height(16.dp))
        }
    }
}

@Composable
private fun CompressPanel(state: StudioUiState, vm: StudioViewModel, context: android.content.Context) {
    var showAdvanced by remember { mutableStateOf(false) }
    val opts = state.compressOptions

    ElevatedCard(shape = RoundedCornerShape(20.dp)) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("Where are you sending this video?", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)

            // 3x2 Preset Grid
            TargetPreset.entries.chunked(3).forEach { rowItems ->
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    rowItems.forEach { preset ->
                        val selected = opts.preset == preset
                        Surface(
                            modifier = Modifier
                                .weight(1f)
                                .clickable { vm.selectPreset(preset) },
                            shape = RoundedCornerShape(14.dp),
                            color = if (selected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant,
                            border = BorderStroke(
                                if (selected) 1.5.dp else 1.dp,
                                if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant
                            )
                        ) {
                            Column(modifier = Modifier.padding(10.dp)) {
                                Text(preset.title, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold, maxLines = 1)
                                Text(preset.subtitle, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    }
                }
            }

            if (opts.preset == TargetPreset.CUSTOM || opts.effectiveTargetMb != null) {
                var mbText by remember(opts.preset, opts.customMb) { mutableStateOf(opts.effectiveTargetMb?.toString() ?: "8.4") }
                OutlinedTextField(
                    value = mbText,
                    onValueChange = { txt ->
                        mbText = txt
                        txt.toDoubleOrNull()?.let { v ->
                            vm.updateCompressOptions { it.copy(preset = TargetPreset.CUSTOM, customMb = v) }
                        }
                    },
                    label = { Text("Target Max Size (Decimal MB)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            }

            // Layman Auto-Optimize Switch
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(Modifier.weight(1f)) {
                    Text("Auto-Optimize Sharpness", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold)
                    Text("Automatically picks best resolution & bitrate", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Switch(
                    checked = opts.autoOptimize,
                    onCheckedChange = { a -> vm.updateCompressOptions { it.copy(autoOptimize = a) } }
                )
            }

            // Collapsible Pro Controls
            OutlinedButton(
                onClick = { showAdvanced = !showAdvanced },
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(if (showAdvanced) "Hide Pro Controls" else "Pro Controls (Trim, Codec, Resolution, Audio)")
            }

            if (showAdvanced) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    VideoCodecOption.entries.forEach { c ->
                        FilterChip(
                            selected = opts.codec == c,
                            onClick = { vm.updateCompressOptions { it.copy(codec = c) } },
                            label = { Text(if (c == VideoCodecOption.H264) "H.264" else "H.265/HEVC") }
                        )
                    }
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    ResolutionCap.entries.forEach { r ->
                        FilterChip(
                            selected = opts.resolutionCap == r,
                            onClick = { vm.updateCompressOptions { it.copy(resolutionCap = r) } },
                            label = { Text(r.label.replace(" Max", "")) }
                        )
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

            Button(
                onClick = { vm.runCompression() },
                enabled = state.metadata != null && !state.isBusy,
                modifier = Modifier.fillMaxWidth().height(48.dp)
            ) {
                val label = opts.effectiveTargetMb?.let { "Compress to ≤$it MB" } ?: "Compress Video (HQ)"
                Text(if (state.metadata == null) "Pick a Video First" else label, fontWeight = FontWeight.Bold)
            }

            // Compression Result Card
            state.compressionResult?.let { res ->
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = MaterialTheme.colorScheme.tertiaryContainer
                ) {
                    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text(
                            "Ready: ${formatDecimalBytes(res.sizeBytes)} (${String.format(java.util.Locale.US, "%.1f%%", res.savedPct)} smaller)",
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onTertiaryContainer
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(onClick = { vm.saveFileToDownloads(res.file, res.file.name, "video/mp4") }) {
                                Text("Save")
                            }
                            FilledTonalButton(onClick = { FileExportUtils.shareFile(context, res.file, "video/mp4", "Share Video") }) {
                                Text("Share")
                            }
                            if (res.overCap) {
                                OutlinedButton(onClick = { vm.reencodeTighter() }) { Text("Tighter") }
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
private fun SplitPanel(state: StudioUiState, vm: StudioViewModel, context: android.content.Context) {
    ElevatedCard(shape = RoundedCornerShape(20.dp)) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("Lossless Keyframe Splitter (0% Re-encode)", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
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
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf(8.4, 8.0, 9.5, 24.5).forEach { mb ->
                        FilterChip(
                            selected = state.splitCapMb == mb,
                            onClick = { vm.updateSplitCapMb(mb) },
                            label = { Text("$mb MB") }
                        )
                    }
                }
            } else {
                var nText by remember(state.splitPartsCount) { mutableStateOf(state.splitPartsCount.toString()) }
                OutlinedTextField(
                    value = nText,
                    onValueChange = { t -> nText = t; t.toIntOrNull()?.let { vm.updateSplitPartsCount(it) } },
                    label = { Text("Number of Parts (2–99)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            }

            OutlinedTextField(
                value = state.splitBaseName,
                onValueChange = { vm.updateSplitBaseName(it) },
                label = { Text("Base Filename (live rename)") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )

            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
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
                    Text(w, modifier = Modifier.padding(12.dp), style = MaterialTheme.typography.bodySmall)
                }
            }

            Button(
                onClick = { vm.runLosslessSplit() },
                enabled = state.metadata != null && !state.isBusy,
                modifier = Modifier.fillMaxWidth().height(48.dp)
            ) {
                Text(if (state.metadata == null) "Pick a Video First" else "Split Losslessly", fontWeight = FontWeight.Bold)
            }

            if (state.splitParts.isNotEmpty()) {
                val sentCount = state.splitParts.count { it.sent }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Text("$sentCount/${state.splitParts.size} marked sent", style = MaterialTheme.typography.labelLarge)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilledTonalButton(onClick = { vm.saveAllSplitParts() }) { Text("Save All") }
                        OutlinedButton(onClick = { vm.copySplitUploadNote() }) { Text("Copy Note") }
                    }
                }

                state.splitParts.forEach { part ->
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = if (part.sent) MaterialTheme.colorScheme.tertiaryContainer else MaterialTheme.colorScheme.surfaceVariant
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                                modifier = Modifier.weight(1f)
                            ) {
                                FilledTonalIconButton(onClick = { vm.togglePartSent(part.index) }) {
                                    Text(if (part.sent) "✓" else (part.index + 1).toString().padStart(2, '0'), fontWeight = FontWeight.Bold)
                                }
                                Column {
                                    Text(part.filename, style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    Text(
                                        "${formatDecimalBytes(part.sizeBytes)} · ${formatTimeSec(part.startMs / 1000.0)} → ${formatTimeSec(part.endMs / 1000.0)}",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                IconButton(onClick = { vm.saveFileToDownloads(part.file, part.filename, "video/mp4") }) {
                                    Icon(Icons.Rounded.Download, contentDescription = "Save")
                                }
                                IconButton(onClick = { FileExportUtils.shareFile(context, part.file, "video/mp4", part.filename) }) {
                                    Icon(Icons.Rounded.Share, contentDescription = "Share")
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun AudioPanel(state: StudioUiState, vm: StudioViewModel, context: android.content.Context) {
    ElevatedCard(shape = RoundedCornerShape(20.dp)) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("0%-Loss Audio Extractor", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
            Text(
                "Direct bit-exact stream copy into .m4a via MediaExtractor + MediaMuxer. Instant with zero transcoding.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            Button(
                onClick = { vm.runAudioExtraction() },
                enabled = state.metadata?.audioMime != null && !state.isBusy,
                modifier = Modifier.fillMaxWidth().height(48.dp)
            ) {
                Text(
                    when {
                        state.metadata == null -> "Pick a Video First"
                        state.metadata.audioMime == null -> "No Audio Track Found"
                        else -> "Extract Lossless M4A Audio"
                    },
                    fontWeight = FontWeight.Bold
                )
            }

            state.audioResult?.let { res ->
                Surface(shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.tertiaryContainer) {
                    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(res.filename, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.onTertiaryContainer)
                        Text("${formatDecimalBytes(res.sizeBytes)} · ${res.sampleRate} Hz · ${res.channels}ch · 0% Loss", style = MaterialTheme.typography.bodySmall)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(onClick = { vm.saveFileToDownloads(res.file, res.filename, "audio/mp4") }) { Text("Save") }
                            FilledTonalButton(onClick = { FileExportUtils.shareFile(context, res.file, "audio/mp4", res.filename) }) { Text("Share") }
                        }
                    }
                }
            }
        }
    }
}
