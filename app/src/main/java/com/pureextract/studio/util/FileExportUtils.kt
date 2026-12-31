package com.pureextract.studio.util

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import com.pureextract.studio.model.OutputHistoryEntry
import com.pureextract.studio.model.PureExtractLogic
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

sealed class ExportResult {
    data class Saved(val filename: String, val location: String) : ExportResult()
    data class NeedsLegacyPermission(val message: String) : ExportResult()
    data class Failed(val message: String) : ExportResult()
}

object FileExportUtils {

    private const val PREFS_NAME = "pureextract_studio_prefs"
    private const val KEY_HISTORY = "recent_outputs_v1"
    private const val KEY_DARK_THEME = "dark_theme"
    private const val MAX_HISTORY = 30
    private const val MAX_CACHE_BYTES = 2_000_000_000L // 2 GB safety cap

    fun hasLegacyWritePermission(context: Context): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) return true
        return ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.WRITE_EXTERNAL_STORAGE
        ) == PackageManager.PERMISSION_GRANTED
    }

    suspend fun saveToDownloads(
        context: Context,
        file: File,
        filename: String,
        mimeType: String
    ): ExportResult = withContext(Dispatchers.IO) {
        if (!file.exists()) return@withContext ExportResult.Failed("Source file is no longer in cache.")
        val safeName = PureExtractLogic.sanitizeFilename(filename)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val resolver = context.contentResolver
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, safeName)
                put(MediaStore.Downloads.MIME_TYPE, mimeType)
                put(MediaStore.Downloads.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/PureExtractStudio")
                put(MediaStore.Downloads.IS_PENDING, 1)
            }
            val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                ?: return@withContext ExportResult.Failed("Could not create MediaStore entry.")

            return@withContext try {
                val outStream = resolver.openOutputStream(uri)
                    ?: throw IllegalStateException("Could not open output stream.")
                outStream.use { out ->
                    file.inputStream().use { inp -> inp.copyTo(out) }
                }
                values.clear()
                values.put(MediaStore.Downloads.IS_PENDING, 0)
                resolver.update(uri, values, null, null)
                ExportResult.Saved(safeName, "Downloads/PureExtractStudio/$safeName")
            } catch (e: Exception) {
                // Always clean up orphaned IS_PENDING entry on write failure
                try { resolver.delete(uri, null, null) } catch (_: Exception) {}
                ExportResult.Failed(e.message ?: "Could not save file.")
            }
        } else {
            if (!hasLegacyWritePermission(context)) {
                return@withContext ExportResult.NeedsLegacyPermission(
                    "Storage permission required on Android 8–9 to save into Downloads. Tap Save again after allowing, or use Share."
                )
            }
            return@withContext try {
                @Suppress("DEPRECATION")
                val dir = File(
                    Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
                    "PureExtractStudio"
                )
                if (!dir.exists() && !dir.mkdirs()) {
                    return@withContext ExportResult.Failed("Could not create Downloads/PureExtractStudio folder.")
                }
                file.copyTo(File(dir, safeName), overwrite = true)
                ExportResult.Saved(safeName, "Downloads/PureExtractStudio/$safeName")
            } catch (e: Exception) {
                ExportResult.Failed(e.message ?: "Could not save file.")
            }
        }
    }

    fun shareFile(context: Context, file: File, mimeType: String, title: String): Boolean {
        if (!file.exists()) return false
        return try {
            val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
            val intent = Intent(Intent.ACTION_SEND).apply {
                type = mimeType
                putExtra(Intent.EXTRA_STREAM, uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            context.startActivity(Intent.createChooser(intent, title).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            true
        } catch (_: Exception) {
            false
        }
    }

    fun copyToClipboard(context: Context, label: String, text: String) {
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
        cm.setPrimaryClip(ClipData.newPlainText(label, text))
    }

    /**
     * Removes stale files under cacheDir/studio_outputs while keeping any paths explicitly
     * referenced by active UI state or recent history.
     */
    suspend fun pruneCache(context: Context, protectedPaths: Set<String>) = withContext(Dispatchers.IO) {
        val root = File(context.cacheDir, "studio_outputs")
        if (!root.exists()) return@withContext
        val allFiles = root.walkBottomUp().filter { it.isFile }.toList()
        var totalBytes = allFiles.sumOf { it.length() }

        // Remove unreferenced tmp files older than 30 minutes first
        val cutoffTmp = System.currentTimeMillis() - 30 * 60 * 1000L
        allFiles.filter {
            it.name.startsWith("tmp_") && it.absolutePath !in protectedPaths && it.lastModified() < cutoffTmp
        }.forEach { f ->
            totalBytes -= f.length()
            f.delete()
        }

        // If total cache exceeds budget, drop oldest unreferenced outputs
        if (totalBytes > MAX_CACHE_BYTES) {
            allFiles
                .filter { it.exists() && it.absolutePath !in protectedPaths }
                .sortedBy { it.lastModified() }
                .forEach { f ->
                    if (totalBytes <= MAX_CACHE_BYTES) return@forEach
                    totalBytes -= f.length()
                    f.delete()
                }
        }

        // Clean empty split subdirectories
        root.listFiles()?.filter { it.isDirectory && (it.listFiles()?.isEmpty() == true) }?.forEach { it.delete() }
    }

    fun loadDarkTheme(context: Context): Boolean =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getBoolean(KEY_DARK_THEME, false)

    fun saveDarkTheme(context: Context, dark: Boolean) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_DARK_THEME, dark)
            .apply()
    }

    fun loadHistory(context: Context): List<OutputHistoryEntry> {
        val raw = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString(KEY_HISTORY, null) ?: return emptyList()
        return try {
            val arr = JSONArray(raw)
            buildList {
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val path = o.optString("filePath")
                    val f = File(path)
                    if (!f.exists()) continue
                    add(
                        OutputHistoryEntry(
                            id = o.optString("id"),
                            kind = o.optString("kind"),
                            filename = o.optString("filename"),
                            filePath = path,
                            mimeType = o.optString("mimeType"),
                            sizeBytes = f.length(),
                            subtitle = o.optString("subtitle"),
                            createdAtMs = o.optLong("createdAtMs")
                        )
                    )
                }
            }
        } catch (_: Exception) {
            emptyList()
        }
    }

    fun saveHistory(context: Context, items: List<OutputHistoryEntry>) {
        val arr = JSONArray()
        items.take(MAX_HISTORY).forEach { e ->
            arr.put(
                JSONObject().apply {
                    put("id", e.id)
                    put("kind", e.kind)
                    put("filename", e.filename)
                    put("filePath", e.filePath)
                    put("mimeType", e.mimeType)
                    put("sizeBytes", e.sizeBytes)
                    put("subtitle", e.subtitle)
                    put("createdAtMs", e.createdAtMs)
                }
            )
        }
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_HISTORY, arr.toString())
            .apply()
    }
}
