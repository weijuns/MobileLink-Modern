package com.samsungimaging.mobilelink.network

import android.content.Context
import android.util.Log
import com.samsungimaging.mobilelink.model.LogEntry
import com.samsungimaging.mobilelink.model.LogLevel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.io.File
import java.io.FileWriter

object AppLogger {
    private const val LOGCAT_TAG = "MobileLink"
    private const val MAX_ENTRIES = 400
    private const val MAX_FILE_BYTES = 256 * 1024L
    private val _logs = MutableStateFlow<List<LogEntry>>(emptyList())
    val logs: StateFlow<List<LogEntry>> = _logs.asStateFlow()

    @Volatile
    private var logFile: File? = null
    private val fileLock = Any()

    fun init(context: Context) {
        val dir = context.applicationContext.getExternalFilesDir(null) ?: context.applicationContext.filesDir
        val file = File(dir, "last_session.log")
        synchronized(fileLock) {
            logFile = file
            try {
                if (file.exists() && file.length() > MAX_FILE_BYTES) {
                    val tail = file.readText().takeLast(64 * 1024)
                    file.writeText(tail)
                }
                FileWriter(file, true).use {
                    it.append("\n=== SESSION START ${System.currentTimeMillis()} ===\n")
                }
            } catch (_: Exception) {
            }
        }
    }

    fun i(tag: String, message: String) {
        Log.i(LOGCAT_TAG, "[$tag] $message")
        append(LogLevel.INFO, tag, message)
    }

    fun w(tag: String, message: String) {
        Log.w(LOGCAT_TAG, "[$tag] $message")
        append(LogLevel.WARN, tag, message)
    }

    fun e(tag: String, message: String, throwable: Throwable? = null) {
        Log.e(LOGCAT_TAG, "[$tag] $message", throwable)
        val detail = if (throwable != null) "$message (${throwable.javaClass.simpleName}: ${throwable.message})" else message
        append(LogLevel.ERROR, tag, detail)
    }

    fun clear() {
        _logs.value = emptyList()
    }

    fun exportText(): String {
        return _logs.value.joinToString("\n") { entry ->
            "[${entry.formattedTime()}] [${entry.level.name}] [${entry.tag}] ${entry.message}"
        }
    }

    private fun append(level: LogLevel, tag: String, message: String) {
        val entry = LogEntry(level = level, tag = tag, message = message)
        _logs.update { current ->
            val next = current + entry
            if (next.size > MAX_ENTRIES) next.takeLast(MAX_ENTRIES) else next
        }
        val file = logFile ?: return
        val line = "[${entry.formattedTime()}] [${entry.level.name}] [${entry.tag}] ${entry.message}\n"
        synchronized(fileLock) {
            try {
                FileWriter(file, true).use { it.append(line) }
            } catch (_: Exception) {
            }
        }
    }
}
