package com.hallmaster.app.diagnostics

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.Build
import android.util.Log
import androidx.core.content.FileProvider
import com.hallmaster.app.BuildConfig
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

enum class LogLevel(val badge: String) {
    INFO("INFO"),
    NET("NET"),
    WARN("WARN"),
    ERROR("ERR")
}

data class DiagnosticEntry(
    val timestamp: Long,
    val level: LogLevel,
    val tag: String,
    val message: String
) {
    fun formatLine(): String {
        val sdf = SimpleDateFormat("HH:mm:ss.SSS", Locale.US)
        return "[${sdf.format(Date(timestamp))}] [${level.badge}] [$tag] $message"
    }
}

object DebugLogger {
    private const val MAX_ENTRIES = 1000
    private val lock = Any()
    private val buffer = ArrayDeque<DiagnosticEntry>(MAX_ENTRIES)
    private val _entries = MutableStateFlow<List<DiagnosticEntry>>(emptyList())
    val entries: StateFlow<List<DiagnosticEntry>> = _entries.asStateFlow()

    fun info(tag: String, message: String) = append(LogLevel.INFO, tag, message)
    fun net(tag: String, message: String) = append(LogLevel.NET, tag, message)
    fun warn(tag: String, message: String) = append(LogLevel.WARN, tag, message)
    fun error(tag: String, message: String, throwable: Throwable? = null) {
        val full = if (throwable != null) "$message | ${throwable.javaClass.simpleName}: ${throwable.message}" else message
        append(LogLevel.ERROR, tag, full)
    }

    private fun append(level: LogLevel, tag: String, message: String) {
        val entry = DiagnosticEntry(System.currentTimeMillis(), level, tag, message)
        when (level) {
            LogLevel.ERROR -> Log.e("HallMaster/$tag", message)
            LogLevel.WARN -> Log.w("HallMaster/$tag", message)
            else -> Log.i("HallMaster/$tag", message)
        }
        synchronized(lock) {
            if (buffer.size >= MAX_ENTRIES) {
                buffer.removeFirst()
            }
            buffer.addLast(entry)
            _entries.value = buffer.toList()
        }
    }

    fun clear() {
        synchronized(lock) {
            buffer.clear()
            _entries.value = emptyList()
        }
    }

    fun exportAsText(): String {
        val header = buildString {
            appendLine("=== HallMaster Diagnostic Log ===")
            appendLine("App Version : ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})")
            appendLine("Device      : ${Build.MANUFACTURER} ${Build.MODEL} (Android ${Build.VERSION.RELEASE} / SDK ${Build.VERSION.SDK_INT})")
            appendLine("Exported At : ${SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date())}")
            appendLine("Entries     : ${_entries.value.size}")
            appendLine("=================================")
        }
        val body = synchronized(lock) {
            buffer.joinToString("\n") { it.formatLine() }
        }
        return header + "\n" + body
    }

    fun copyToClipboard(context: Context) {
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText("HallMaster Diagnostic Log", exportAsText()))
    }

    fun shareLogFile(context: Context) {
        val logsDir = File(context.cacheDir, "logs").apply { mkdirs() }
        val file = File(logsDir, "hallmaster_diagnostics.txt")
        file.writeText(exportAsText(), Charsets.UTF_8)

        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
        val shareIntent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_SUBJECT, "سجل تشخيص HallMaster")
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_TEXT, "مرفق سجل التشخيص من تطبيق HallMaster.")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(Intent.createChooser(shareIntent, "مشاركة سجل التشخيص").apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        })
    }
}
