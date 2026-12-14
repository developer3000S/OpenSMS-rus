package com.example.data

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

class LogService(private val logDir: File) {

    private val lock = Any()
    private val formatter = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")
    private val logFile: File by lazy {
        if (!logDir.exists()) logDir.mkdirs()
        File(logDir, "api_logs.json")
    }

    private val _logs = MutableStateFlow<List<String>>(emptyList())
    val logs: StateFlow<List<String>> = _logs.asStateFlow()

    init {
        refresh()
    }

    fun writeLog(message: String) {
        val timestamp = LocalDateTime.now().format(formatter)
        val line = "[$timestamp] $message"
        synchronized(lock) {
            try {
                logFile.appendText("$line\n")
            } catch (_: Exception) {
                // Logging must never crash the API server
            }
        }
        refresh()
    }

    fun getApiLogs(): List<String> = synchronized(lock) {
        try {
            if (logFile.exists()) {
                logFile.readLines().map { it.trim() }.filter { it.isNotEmpty() }
            } else {
                emptyList()
            }
        } catch (_: Exception) {
            emptyList()
        }
    }

    fun refresh() {
        _logs.value = getApiLogs().asReversed()
    }

    fun clearLogs() {
        synchronized(lock) {
            try {
                logFile.writeText("")
            } catch (_: Exception) {
                // Ignore
            }
        }
        _logs.value = emptyList()
    }
}
