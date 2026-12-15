package com.samsungimaging.mobilelink.network

import android.util.Log
import com.samsungimaging.mobilelink.model.LogEntry
import com.samsungimaging.mobilelink.model.LogLevel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

object AppLogger {
    private const val LOGCAT_TAG = "MobileLink"
    private const val MAX_ENTRIES = 400
    private val _logs = MutableStateFlow<List<LogEntry>>(emptyList())
    val logs: StateFlow<List<LogEntry>> = _logs.asStateFlow()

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
    }
}
