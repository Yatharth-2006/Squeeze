package com.pureextract.studio.viewmodel

import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.pureextract.studio.engine.AudioExtractorEngine
import com.pureextract.studio.engine.LosslessSplitterEngine
import com.pureextract.studio.engine.MediaInspector
import com.pureextract.studio.engine.QualityMetrics
import com.pureextract.studio.engine.VideoCompressorEngine
import com.pureextract.studio.model.*
import com.pureextract.studio.util.ExportResult
import com.pureextract.studio.util.FileExportUtils
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File
import java.util.UUID

class StudioViewModel(application: Application) : AndroidViewModel(application) {

    private val _ui = MutableStateFlow(
        StudioUiState(
            darkTheme = FileExportUtils.loadDarkTheme(application),
            hevcSupported = VideoCompressorEngine.isHevcEncodeSupported(),
            history = FileExportUtils.loadHistory(application)
        )
    )
    val ui: StateFlow<StudioUiState> = _ui.asStateFlow()

    private var activeJob: Job? = null
    private var batchJob: Job? = null
    private var metricsJob: Job? = null
    private var renameJob: Job? = null
    private val renameMutex = Mutex()
    private var pendingLegacySave: (() -> Unit)? = null

    init {
        viewModelScope.launch {
            FileExportUtils.pruneCache(getApplication(), protectedPaths())
        }
    }

    private fun protectedPaths(): Set<String> {
        val s = _ui.value
        return buildSet {
            s.compressionResult?.file?.absolutePath?.let(::add)
            s.audioResult?.file?.absolutePath?.let(::add)
            s.splitParts.forEach { add(it.file.absolutePath) }
            s.history.forEach { add(it.filePath) }
        }
    }

    fun toggleTheme() {
        val next = !_ui.value.darkTheme
        FileExportUtils.saveDarkTheme(getApplication(), next)
        _ui.update { it.copy(darkTheme = next) }
    }

    fun selectTab(tab: StudioTab) = _ui.update { it.copy(activeTab = tab, errorMessage = null) }
    fun clearToast() = _ui.update { it.copy(statusToast = null) }
    fun clearError() = _ui.update { it.copy(errorMessage = null) }

    fun onLegacyPermissionResult(granted: Boolean) {
        val pending = pendingLegacySave
        pendingLegacySave = null
        if (granted && pending != null) {
            pending.invoke()
        } else if (!granted) {
            _ui.update { it.copy(statusToast = "Storage permission denied — use Share instead.") }
        }
    }

    fun onVideosPicked(uris: List<Uri>) {
        if (uris.isEmpty()) return
        if (uris.size == 1) {
            _ui.update { it.copy(queue = emptyList(), activeQueueIdx = -1) }
            loadSingleVideo(uris.first(), resetResults = true)
            return
        }
        val items = uris.mapIndexed { idx, uri ->
            val label = uri.lastPathSegment?.substringAfterLast('/')?.ifBlank { "Video ${idx + 1}" } ?: "Video ${idx + 1}"
            QueueItem(id = UUID.randomUUID().toString(), uri = uri, displayName = label)
        }
        _ui.update { it.copy(queue = items, activeQueueIdx = 0, errorMessage = null) }
        loadSingleVideo(items.first().uri, resetResults = true)
    }

    fun selectQueueItem(index: Int) {
        if (_ui.value.isBatchRunning) return
        val item = _ui.value.queue.getOrNull(index) ?: return
        _ui.update { it.copy(activeQueueIdx = index) }
        loadSingleVideo(item.uri, resetResults = true)
    }

    fun clearQueue() {
        if (_ui.value.isBatchRunning) return
        _ui.update { it.copy(queue = emptyList(), activeQueueIdx = -1) }
    }

    private fun loadSingleVideo(uri: Uri, resetResults: Boolean) {
        activeJob?.cancel()
        metricsJob?.cancel()
        viewModelScope.launch {
            _ui.update {
                it.copy(
                    isInspecting = true,
                    errorMessage = null,
                    compressionResult = if (resetResults) null else it.compressionResult,
                    splitParts = if (resetResults) emptyList() else it.splitParts,
                    splitGopWarning = if (resetResults) null else it.splitGopWarning,
                    audioResult = if (resetResults) null else it.audioResult
                )
            }
            try {
                val meta = MediaInspector.inspect(getApplication(), uri)
                val defaultFormat = meta.activeAudio?.supportedFormats?.firstOrNull() ?: AudioOutputFormat.M4A
                _ui.update { state ->
                    val updatedQueue = if (state.activeQueueIdx in state.queue.indices) {
                        state.queue.mapIndexed { idx, q ->
                            if (idx == state.activeQueueIdx) q.copy(displayName = meta.displayName) else q
                        }
                    } else state.queue
                    state.copy(
                        metadata = meta,
                        queue = updatedQueue,
                        isInspecting = false,
                        splitBaseName = meta.baseName,
                        selectedAudioFormat = defaultFormat,
                        compressOptions = state.compressOptions.copy(
                            trimStartSec = 0.0,
                            trimEndSec = meta.durationSec
                        )
                    )
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                _ui.update {
                    it.copy(
                        isInspecting = false,
                        errorMessage = e.message ?: "Could not inspect selected video."
                    )
                }
            }
        }
    }

    fun selectAudioTrack(idx: Int) {
        _ui.update { state ->
            val meta = state.metadata ?: return@update state
            val clamped = idx.coerceIn(0, (meta.audioTracks.size - 1).coerceAtLeast(0))
            val updated = meta.copy(selectedAudioTrackIdx = clamped)
            val nextFmt = updated.activeAudio?.supportedFormats?.firstOrNull() ?: AudioOutputFormat.M4A
            state.copy(metadata = updated, selectedAudioFormat = nextFmt)
        }
    }

    fun selectAudioFormat(format: AudioOutputFormat) {
        _ui.update { it.copy(selectedAudioFormat = format) }
    }

    fun updateCompressOptions(transform: (CompressionOptions) -> CompressionOptions) {
        _ui.update { it.copy(compressOptions = transform(it.compressOptions)) }
    }

    fun selectPreset(preset: TargetPreset) {
        _ui.update {
            val nextMb = preset.targetMb ?: it.compressOptions.customMb
            it.copy(compressOptions = it.compressOptions.copy(preset = preset, customMb = nextMb))
        }
    }

    fun runCompression(overrideVideoBps: Int? = null) {
        val meta = _ui.value.metadata ?: return
        if (_ui.value.isBusy) return
        val opts = _ui.value.compressOptions
        activeJob = viewModelScope.launch {
            executeCompressionFor(meta, opts, overrideVideoBps)
        }
    }

    private suspend fun executeCompressionFor(
        meta: VideoMetadata,
        opts: CompressionOptions,
        overrideVideoBps: Int? = null
    ): Boolean {
        _ui.update { it.copy(isBusy = true, progressPct = 2, progressLabel = "Preparing hardware encoder…", errorMessage = null) }
        return try {
            val res = VideoCompressorEngine.compress(
                context = getApplication(),
                meta = meta,
                options = opts,
                overrideVideoBps = overrideVideoBps
            ) { pct, msg ->
                _ui.update { it.copy(progressPct = pct, progressLabel = msg) }
            }
            val savedBadge = if (res.savedPct > 0) "-${String.format(java.util.Locale.US, "%.0f%%", res.savedPct)}" else "Done"
            addHistory(
                OutputHistoryEntry(
                    id = UUID.randomUUID().toString(),
                    kind = "video",
                    filename = res.file.name,
                    filePath = res.file.absolutePath,
                    mimeType = "video/mp4",
                    sizeBytes = res.sizeBytes,
                    subtitle = "${res.codecLabel} · ${formatDecimalBytes(res.sizeBytes)} (${savedBadge})",
                    createdAtMs = System.currentTimeMillis()
                )
            )
            _ui.update { state ->
                val note = when {
                    res.hevcFallbackToH264 -> "HEVC unavailable on device — encoded with H.264 (${formatDecimalBytes(res.sizeBytes)})"
                    res.retriedTighter -> "Auto-retried tighter to ${formatDecimalBytes(res.sizeBytes)}"
                    else -> "Compressed to ${formatDecimalBytes(res.sizeBytes)}"
                }
                val q = if (state.activeQueueIdx in state.queue.indices) {
                    state.queue.mapIndexed { idx, item ->
                        if (idx == state.activeQueueIdx) item.copy(status = QueueItemStatus.DONE, badge = savedBadge) else item
                    }
                } else state.queue
                state.copy(isBusy = false, compressionResult = res, queue = q, statusToast = note)
            }

            // Compute genuine on-device SSIM/PSNR asynchronously
            metricsJob?.cancel()
            val clipDurMs = (res.trimEndMs - res.trimStartMs).coerceAtLeast(300L)
            metricsJob = viewModelScope.launch {
                val report = QualityMetrics.measureFidelity(getApplication(), meta.uri, res.file, res.trimStartMs, clipDurMs)
                if (report != null) {
                    _ui.update { s ->
                        if (s.compressionResult?.file?.absolutePath == res.file.absolutePath) {
                            s.copy(compressionResult = s.compressionResult.copy(qualityReport = report))
                        } else s
                    }
                }
            }
            FileExportUtils.pruneCache(getApplication(), protectedPaths())
            true
        } catch (ce: CancellationException) {
            _ui.update { it.copy(isBusy = false) }
            throw ce
        } catch (e: Exception) {
            _ui.update { state ->
                val q = if (state.activeQueueIdx in state.queue.indices) {
                    state.queue.mapIndexed { idx, item ->
                        if (idx == state.activeQueueIdx) item.copy(status = QueueItemStatus.ERROR, badge = "Error") else item
                    }
                } else state.queue
                state.copy(isBusy = false, queue = q, errorMessage = e.message ?: "Compression failed.")
            }
            false
        }
    }

    /**
     * Fixed in v1: computes tighter retry bitrate using the actual trimmed clip duration
     * from CompressionResult (previously divided by full meta.durationSec).
     */
    fun reencodeTighter() {
        val rec = _ui.value.compressionResult ?: return
        if (rec.targetCapBytes <= 0L) return
        val tighterBps = PureExtractLogic.computeTighterRetryBitrate(
            actualBytes = rec.sizeBytes,
            targetCapBytes = rec.targetCapBytes,
            usedVideoBps = rec.usedVideoBps,
            clipDurationSec = rec.clipDurationSec,
            headroomRatio = 0.88,
            minBps = 140_000
        )
        runCompression(overrideVideoBps = tighterBps)
    }

    fun handoffCompressedToSplit() {
        val rec = _ui.value.compressionResult ?: return
        _ui.update { it.copy(activeTab = StudioTab.SPLIT) }
        loadSingleVideo(Uri.fromFile(rec.file), resetResults = false)
    }

    fun updateSplitMode(mode: SplitMode) = _ui.update { it.copy(splitMode = mode) }
    fun updateSplitCapMb(mb: Double) = _ui.update { it.copy(splitCapMb = mb.coerceIn(0.5, 2000.0)) }
    fun updateSplitPartsCount(n: Int) = _ui.update { it.copy(splitPartsCount = n.coerceIn(2, 99)) }

    fun updateSplitBaseName(name: String) {
        _ui.update { state ->
            val preview = state.splitParts.map { p ->
                p.copy(filename = makeSerialPartName(name, p.index, p.total, state.splitNaming))
            }
            state.copy(splitBaseName = name, splitParts = preview)
        }
        scheduleDiskRename()
    }

    fun updateSplitNaming(style: NamingStyle) {
        _ui.update { state ->
            val preview = state.splitParts.map { p ->
                p.copy(filename = makeSerialPartName(state.splitBaseName, p.index, p.total, style))
            }
            state.copy(splitNaming = style, splitParts = preview)
        }
        scheduleDiskRename()
    }

    private fun scheduleDiskRename() {
        if (_ui.value.splitParts.isEmpty()) return
        renameJob?.cancel()
        renameJob = viewModelScope.launch {
            delay(180L)
            renameMutex.withLock {
                val s = _ui.value
                val renamed = LosslessSplitterEngine.renamePartsOnDisk(s.splitParts, s.splitBaseName, s.splitNaming)
                _ui.update { it.copy(splitParts = renamed) }
            }
        }
    }

    fun togglePartSent(index: Int) = _ui.update { state ->
        state.copy(splitParts = state.splitParts.map { if (it.index == index) it.copy(sent = !it.sent) else it })
    }

    fun clearSentFlags() = _ui.update { state ->
        state.copy(splitParts = state.splitParts.map { it.copy(sent = false) })
    }

    fun runLosslessSplit() {
        val meta = _ui.value.metadata ?: return
        if (_ui.value.isBusy) return
        val s = _ui.value
        activeJob = viewModelScope.launch {
            _ui.update {
                it.copy(
                    isBusy = true,
                    progressPct = 4,
                    progressLabel = "Scanning keyframes…",
                    errorMessage = null,
                    splitGopWarning = null
                )
            }
            try {
                val out = LosslessSplitterEngine.split(
                    context = getApplication(),
                    meta = meta,
                    mode = s.splitMode,
                    capMb = s.splitCapMb,
                    fixedParts = s.splitPartsCount,
                    baseName = s.splitBaseName,
                    namingStyle = s.splitNaming
                ) { pct, msg ->
                    _ui.update { it.copy(progressPct = pct, progressLabel = msg) }
                }
                _ui.update {
                    it.copy(
                        isBusy = false,
                        splitParts = out.parts,
                        splitGopWarning = out.gopWarning,
                        statusToast = "Split into ${out.parts.size} lossless parts"
                    )
                }
                FileExportUtils.pruneCache(getApplication(), protectedPaths())
            } catch (ce: CancellationException) {
                _ui.update { it.copy(isBusy = false) }
                throw ce
            } catch (e: Exception) {
                _ui.update { it.copy(isBusy = false, errorMessage = e.message ?: "Lossless split failed.") }
            }
        }
    }

    fun runAudioExtraction() {
        val meta = _ui.value.metadata ?: return
        if (_ui.value.isBusy) return
        val fmt = _ui.value.selectedAudioFormat
        activeJob = viewModelScope.launch {
            executeAudioExtractionFor(meta, fmt)
        }
    }

    private suspend fun executeAudioExtractionFor(meta: VideoMetadata, preferredFmt: AudioOutputFormat?): Boolean {
        _ui.update { it.copy(isBusy = true, progressPct = 5, progressLabel = "Copying audio stream…", errorMessage = null) }
        return try {
            val res = AudioExtractorEngine.extractLosslessAudio(
                context = getApplication(),
                meta = meta,
                track = meta.activeAudio,
                outputFormat = preferredFmt
            ) { pct, msg ->
                _ui.update { it.copy(progressPct = pct, progressLabel = msg) }
            }
            addHistory(
                OutputHistoryEntry(
                    id = UUID.randomUUID().toString(),
                    kind = "audio",
                    filename = res.filename,
                    filePath = res.file.absolutePath,
                    mimeType = res.mimeType,
                    sizeBytes = res.sizeBytes,
                    subtitle = "${res.codecLabel} · .${res.formatLabel} · ${formatDecimalBytes(res.sizeBytes)}",
                    createdAtMs = System.currentTimeMillis()
                )
            )
            _ui.update { state ->
                val q = if (state.activeQueueIdx in state.queue.indices) {
                    state.queue.mapIndexed { idx, item ->
                        if (idx == state.activeQueueIdx) item.copy(status = QueueItemStatus.DONE, badge = res.formatLabel) else item
                    }
                } else state.queue
                state.copy(isBusy = false, audioResult = res, queue = q, statusToast = "Extracted ${res.filename} (0% loss)")
            }
            FileExportUtils.pruneCache(getApplication(), protectedPaths())
            true
        } catch (ce: CancellationException) {
            _ui.update { it.copy(isBusy = false) }
            throw ce
        } catch (e: Exception) {
            _ui.update { state ->
                val q = if (state.activeQueueIdx in state.queue.indices) {
                    state.queue.mapIndexed { idx, item ->
                        if (idx == state.activeQueueIdx) item.copy(status = QueueItemStatus.ERROR, badge = "Error") else item
                    }
                } else state.queue
                state.copy(isBusy = false, queue = q, errorMessage = e.message ?: "Audio extraction failed.")
            }
            false
        }
    }

    fun runBatchQueue() {
        val snapshot = _ui.value
        if (snapshot.isBatchRunning || snapshot.queue.size < 2 || snapshot.isBusy) return
        val mode = snapshot.activeTab
        val optsSnapshot = snapshot.compressOptions

        batchJob = viewModelScope.launch {
            _ui.update { it.copy(isBatchRunning = true, errorMessage = null) }
            var okCount = 0
            var totalOutBytes = 0L
            var totalSrcBytes = 0L

            try {
                for (i in snapshot.queue.indices) {
                    _ui.update { state ->
                        state.copy(
                            activeQueueIdx = i,
                            queue = state.queue.mapIndexed { idx, q ->
                                if (idx == i) q.copy(status = QueueItemStatus.RUNNING, badge = "…") else q
                            }
                        )
                    }
                    val meta = try {
                        MediaInspector.inspect(getApplication(), snapshot.queue[i].uri)
                    } catch (ce: CancellationException) {
                        throw ce
                    } catch (_: Exception) {
                        _ui.update { state ->
                            state.copy(queue = state.queue.mapIndexed { idx, q ->
                                if (idx == i) q.copy(status = QueueItemStatus.ERROR, badge = "Unreadable") else q
                            })
                        }
                        continue
                    }

                    _ui.update { it.copy(metadata = meta, splitBaseName = meta.baseName) }
                    val itemOpts = optsSnapshot.copy(trimStartSec = 0.0, trimEndSec = meta.durationSec)
                    val ok = when (mode) {
                        StudioTab.AUDIO -> executeAudioExtractionFor(meta, null)
                        else -> executeCompressionFor(meta, itemOpts)
                    }
                    if (ok) {
                        okCount++
                        totalSrcBytes += meta.sizeBytes
                        totalOutBytes += when (mode) {
                            StudioTab.AUDIO -> _ui.value.audioResult?.sizeBytes ?: 0L
                            else -> _ui.value.compressionResult?.sizeBytes ?: 0L
                        }
                    }
                }
                val summary = if (mode == StudioTab.AUDIO) {
                    "Batch done: $okCount/${snapshot.queue.size} audio tracks (${formatDecimalBytes(totalOutBytes)})"
                } else {
                    val saved = (totalSrcBytes - totalOutBytes).coerceAtLeast(0L)
                    val pct = if (totalSrcBytes > 0) (saved * 100.0 / totalSrcBytes) else 0.0
                    "Batch done: $okCount/${snapshot.queue.size} · Saved ${formatDecimalBytes(saved)} (${String.format(java.util.Locale.US, "%.0f%%", pct)})"
                }
                _ui.update { it.copy(isBatchRunning = false, statusToast = summary) }
            } catch (ce: CancellationException) {
                _ui.update { it.copy(isBatchRunning = false, isBusy = false, statusToast = "Batch cancelled") }
                throw ce
            }
        }
    }

    fun cancelActiveTask() {
        batchJob?.cancel()
        activeJob?.cancel()
        metricsJob?.cancel()
        _ui.update { it.copy(isBusy = false, isBatchRunning = false, statusToast = "Cancelled") }
    }

    fun saveFileToDownloads(
        file: File,
        filename: String,
        mimeType: String,
        requestLegacyPermission: () -> Unit = {}
    ) {
        viewModelScope.launch {
            when (val res = FileExportUtils.saveToDownloads(getApplication(), file, filename, mimeType)) {
                is ExportResult.Saved ->
                    _ui.update { it.copy(statusToast = "Saved ${res.location}") }
                is ExportResult.NeedsLegacyPermission -> {
                    pendingLegacySave = { saveFileToDownloads(file, filename, mimeType, requestLegacyPermission) }
                    _ui.update { it.copy(statusToast = res.message) }
                    requestLegacyPermission()
                }
                is ExportResult.Failed ->
                    _ui.update { it.copy(errorMessage = res.message) }
            }
        }
    }

    fun saveAllSplitParts(requestLegacyPermission: () -> Unit = {}) {
        val parts = _ui.value.splitParts
        if (parts.isEmpty()) return
        viewModelScope.launch {
            var saved = 0
            for (p in parts) {
                when (val res = FileExportUtils.saveToDownloads(getApplication(), p.file, p.filename, "video/mp4")) {
                    is ExportResult.Saved -> saved++
                    is ExportResult.NeedsLegacyPermission -> {
                        pendingLegacySave = { saveAllSplitParts(requestLegacyPermission) }
                        _ui.update { it.copy(statusToast = res.message) }
                        requestLegacyPermission()
                        return@launch
                    }
                    is ExportResult.Failed -> {}
                }
            }
            _ui.update { it.copy(statusToast = "Saved $saved/${parts.size} parts to Downloads/PureExtractStudio") }
        }
    }

    fun copySplitUploadNote() {
        val parts = _ui.value.splitParts
        if (parts.isEmpty()) return
        val note = buildString {
            appendLine("Video split losslessly into ${parts.size} parts (in order):")
            parts.forEachIndexed { idx, p ->
                val num = (idx + 1).toString().padStart(2, '0')
                appendLine("$num. ${p.filename} (${formatDecimalBytes(p.sizeBytes)}, ${formatTimeSec((p.endMs - p.startMs) / 1000.0)})")
            }
        }
        FileExportUtils.copyToClipboard(getApplication(), "Split parts", note)
        _ui.update { it.copy(statusToast = "Copied numbered part list") }
    }

    private fun addHistory(entry: OutputHistoryEntry) {
        val next = (listOf(entry) + _ui.value.history.filterNot { it.filePath == entry.filePath }).take(30)
        FileExportUtils.saveHistory(getApplication(), next)
        _ui.update { it.copy(history = next) }
    }

    fun deleteHistoryEntry(entry: OutputHistoryEntry) {
        viewModelScope.launch {
            val activePaths = buildSet {
                _ui.value.compressionResult?.file?.absolutePath?.let(::add)
                _ui.value.audioResult?.file?.absolutePath?.let(::add)
                _ui.value.splitParts.forEach { add(it.file.absolutePath) }
            }
            if (entry.filePath !in activePaths) {
                try { File(entry.filePath).delete() } catch (_: Exception) {}
            }
            val next = _ui.value.history.filterNot { it.id == entry.id }
            FileExportUtils.saveHistory(getApplication(), next)
            _ui.update { it.copy(history = next, statusToast = "Removed from history") }
        }
    }

    fun clearHistory() {
        val activePaths = buildSet {
            _ui.value.compressionResult?.file?.absolutePath?.let(::add)
            _ui.value.audioResult?.file?.absolutePath?.let(::add)
            _ui.value.splitParts.forEach { add(it.file.absolutePath) }
        }
        _ui.value.history.forEach { entry ->
            if (entry.filePath !in activePaths) {
                try { File(entry.filePath).delete() } catch (_: Exception) {}
            }
        }
        FileExportUtils.saveHistory(getApplication(), emptyList())
        _ui.update { it.copy(history = emptyList(), statusToast = "History cleared") }
    }
}
