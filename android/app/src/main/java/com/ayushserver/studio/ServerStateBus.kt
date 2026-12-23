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
    val wakeLockHeld: Boolean = false,
    val internalAppToken: String = ""
)

class ServerLogBuffer(private val maxLines: Int = 1500) {
    private val timeFmt = SimpleDateFormat("HH:mm:ss", Locale.US)
    private val _logs = MutableStateFlow<List<String>>(emptyList())
    val logs: StateFlow<List<String>> = _logs.asStateFlow()
    private val buffer = ArrayDeque<String>(maxLines)

    @Synchronized
    fun append(line: String) {
        val ts = timeFmt.format(Date())
        val formatted = "[$ts] $line"
        if (buffer.size >= maxLines) {
            buffer.removeFirst()
        }
        buffer.addLast(formatted)
        _logs.value = buffer.toList()
    }

    @Synchronized
    fun clear() {
        buffer.clear()
        _logs.value = emptyList()
    }
}

object ServerStateBus {

    private val logStore = ServerLogBuffer()

    private val _state = MutableStateFlow(ServerUiState())
    val state: StateFlow<ServerUiState> = _state.asStateFlow()

    val logs: StateFlow<List<String>> = logStore.logs

    fun updateState(transform: (ServerUiState) -> ServerUiState) {
        _state.value = transform(_state.value)
    }

    fun appendLog(line: String) = logStore.append(line)

    fun clearLogs() = logStore.clear()
}
