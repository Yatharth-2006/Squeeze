package com.pureextract.studio.viewmodel

import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.pureextract.studio.engine.AudioExtractorEngine
import com.pureextract.studio.engine.LosslessSplitterEngine
import com.pureextract.studio.engine.MediaInspector
import com.pureextract.studio.engine.VideoCompressorEngine
import com.pureextract.studio.model.*
import com.pureextract.studio.util.FileExportUtils
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlin.math.max
import kotlin.math.roundToInt

class StudioViewModel(application: Application) : AndroidViewModel(application) {

    private val _ui = MutableStateFlow(StudioUiState())
    val ui: StateFlow<StudioUiState> = _ui.asStateFlow()

    private var activeJob: Job? = null

    fun toggleTheme() = _ui.update { it.copy(darkTheme = !it.darkTheme) }
    fun selectTab(tab: StudioTab) = _ui.update { it.copy(activeTab = tab, errorMessage = null) }
    fun clearToast() = _ui.update { it.copy(statusToast = null) }
    fun clearError() = _ui.update { it.copy(errorMessage = null) }

    fun onVideoPicked(uri: Uri) {
        activeJob?.cancel()
        viewModelScope.launch {
            _ui.update {
                it.copy(
                    isInspecting = true,
                    errorMessage = null,
                    compressionResult = null,
                    splitParts = emptyList(),
                    splitGopWarning = null,
                    audioResult = null
                )
            }
            try {
                val meta = MediaInspector.inspect(getApplication(), uri)
                _ui.update {
                    it.copy(
                        metadata = meta,
                        isInspecting = false,
                        splitBaseName = meta.baseName,
                        compressOptions = it.compressOptions.copy(
                            trimStartSec = 0.0,
                            trimEndSec = meta.durationSec
                        )
                    )
                }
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
            _ui.update { it.copy(isBusy = true, progressPct = 2, progressLabel = "Preparing hardware encoder…", errorMessage = null) }
            try {
                val res = VideoCompressorEngine.compress(
                    context = getApplication(),
                    meta = meta,
                    options = opts,
                    overrideVideoBps = overrideVideoBps
                ) { pct, msg ->
                    _ui.update { it.copy(progressPct = pct, progressLabel = msg) }
                }
                _ui.update {
                    it.copy(
                        isBusy = false,
                        compressionResult = res,
                        statusToast = "Compressed to ${formatDecimalBytes(res.sizeBytes)}"
                    )
                }
            } catch (e: Exception) {
                _ui.update {
                    it.copy(
                        isBusy = false,
                        errorMessage = e.message ?: "Compression failed."
                    )
                }
            }
        }
    }

    fun reencodeTighter() {
        val rec = _ui.value.compressionResult ?: return
        val meta = _ui.value.metadata ?: return
        if (rec.targetCapBytes <= 0L) return
        val estVid = ((rec.usedVideoBps / 8.0) * meta.durationSec).toLong()
        val overhead = max(0L, rec.sizeBytes - estVid)
        val avail = max(80_000L, (rec.targetCapBytes * 0.88).toLong() - overhead)
        val tighterBps = ((avail * 8.0) / meta.durationSec).roundToInt().coerceAtLeast(140_000)
        runCompression(overrideVideoBps = tighterBps)
    }

    fun handoffCompressedToSplit() {
        val rec = _ui.value.compressionResult ?: return
        onVideoPicked(Uri.fromFile(rec.file))
        _ui.update { it.copy(activeTab = StudioTab.SPLIT) }
    }

    fun updateSplitMode(mode: SplitMode) = _ui.update { it.copy(splitMode = mode) }
    fun updateSplitCapMb(mb: Double) = _ui.update { it.copy(splitCapMb = mb) }
    fun updateSplitPartsCount(n: Int) = _ui.update { it.copy(splitPartsCount = n.coerceIn(2, 99)) }
    fun updateSplitBaseName(name: String) = _ui.update { state ->
        val renamed = state.splitParts.map { p ->
            p.copy(filename = makeSerialPartName(name, p.index, p.total, state.splitNaming))
        }
        state.copy(splitBaseName = name, splitParts = renamed)
    }
    fun updateSplitNaming(style: NamingStyle) = _ui.update { state ->
        val renamed = state.splitParts.map { p ->
            p.copy(filename = makeSerialPartName(state.splitBaseName, p.index, p.total, style))
        }
        state.copy(splitNaming = style, splitParts = renamed)
    }

    fun togglePartSent(index: Int) = _ui.update { state ->
        state.copy(splitParts = state.splitParts.map { if (it.index == index) it.copy(sent = !it.sent) else it })
    }

    fun runLosslessSplit() {
        val meta = _ui.value.metadata ?: return
        if (_ui.value.isBusy) return
        val s = _ui.value
        activeJob = viewModelScope.launch {
            _ui.update { it.copy(isBusy = true, progressPct = 4, progressLabel = "Scanning keyframes…", errorMessage = null, splitGopWarning = null) }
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
            } catch (e: Exception) {
                _ui.update { it.copy(isBusy = false, errorMessage = e.message ?: "Lossless split failed.") }
            }
        }
    }

    fun runAudioExtraction() {
        val meta = _ui.value.metadata ?: return
        if (_ui.value.isBusy) return
        activeJob = viewModelScope.launch {
            _ui.update { it.copy(isBusy = true, progressPct = 5, progressLabel = "Copying audio stream…", errorMessage = null) }
            try {
                val res = AudioExtractorEngine.extractLosslessAudio(getApplication(), meta) { pct, msg ->
                    _ui.update { it.copy(progressPct = pct, progressLabel = msg) }
                }
                _ui.update {
                    it.copy(
                        isBusy = false,
                        audioResult = res,
                        statusToast = "Extracted ${res.filename} (0% loss)"
                    )
                }
            } catch (e: Exception) {
                _ui.update { it.copy(isBusy = false, errorMessage = e.message ?: "Audio extraction failed.") }
            }
        }
    }

    fun cancelActiveTask() {
        activeJob?.cancel()
        _ui.update { it.copy(isBusy = false, statusToast = "Cancelled") }
    }

    fun saveFileToDownloads(file: java.io.File, filename: String, mimeType: String) {
        viewModelScope.launch {
            val ok = FileExportUtils.saveToDownloads(getApplication(), file, filename, mimeType)
            _ui.update {
                it.copy(statusToast = if (ok) "Saved to Downloads/PureExtractStudio/$filename" else "Could not save file")
            }
        }
    }

    fun saveAllSplitParts() {
        val parts = _ui.value.splitParts
        if (parts.isEmpty()) return
        viewModelScope.launch {
            var saved = 0
            for (p in parts) {
                if (FileExportUtils.saveToDownloads(getApplication(), p.file, p.filename, "video/mp4")) saved++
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
}
