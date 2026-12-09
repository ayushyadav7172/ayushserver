package com.ayushserver.studio

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

enum class ServerStatus {
    STOPPED,
    STARTING,
    RUNNING,
    ERROR
}

data class ServerUiState(
    val status: ServerStatus = ServerStatus.STOPPED,
    val statusDetail: String = "Server is stopped",
    val localUrl: String = "http://127.0.0.1:3000",
    val bindHost: String = "127.0.0.1",
    val port: Int = 3000,
    val startedAtMs: Long = 0L,
    val wakeLockHeld: Boolean = false
)

object ServerStateBus {

    private const val MAX_LOG_LINES = 1500
    private val timeFmt = SimpleDateFormat("HH:mm:ss", Locale.US)

    private val _state = MutableStateFlow(ServerUiState())
    val state: StateFlow<ServerUiState> = _state.asStateFlow()

    private val _logs = MutableStateFlow<List<String>>(emptyList())
    val logs: StateFlow<List<String>> = _logs.asStateFlow()

    private val logBuffer = ArrayDeque<String>(MAX_LOG_LINES)

    fun updateState(transform: (ServerUiState) -> ServerUiState) {
        _state.value = transform(_state.value)
    }

    @Synchronized
    fun appendLog(line: String) {
        val ts = timeFmt.format(Date())
        val formatted = "[$ts] $line"
        if (logBuffer.size >= MAX_LOG_LINES) {
            logBuffer.removeFirst()
        }
        logBuffer.addLast(formatted)
        _logs.value = logBuffer.toList()
    }

    @Synchronized
    fun clearLogs() {
        logBuffer.clear()
        _logs.value = emptyList()
    }
}
