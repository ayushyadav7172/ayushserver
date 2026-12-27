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

class ServerLogBuffer(private val maxLines: Int = 400) {
    private val lines = ArrayDeque<String>()
    private val _logs = MutableStateFlow<List<String>>(emptyList())
    val logs: StateFlow<List<String>> = _logs.asStateFlow()
    private val timeFmt = SimpleDateFormat("HH:mm:ss", Locale.US)

    @Synchronized
    fun append(line: String) {
        val stamp = timeFmt.format(Date())
        lines.addLast("[$stamp] $line")
        while (lines.size > maxLines) {
            lines.removeFirst()
        }
        _logs.value = lines.toList()
    }

    @Synchronized
    fun clear() {
        lines.clear()
        _logs.value = emptyList()
    }
}

data class SimpleServerUiState(
    val status: ServerStatus = ServerStatus.STOPPED,
    val statusDetail: String = "Simple HTTP Server is stopped",
    val port: Int = 5000,
    val allowLan: Boolean = false,
    val rootDirLabel: String = "/sdcard",
    val allowEditing: Boolean = true,
    val authMode: String = "NONE"
)

object SimpleServerStateBus {
    private val logStore = ServerLogBuffer()

    private val _state = MutableStateFlow(SimpleServerUiState())
    val state: StateFlow<SimpleServerUiState> = _state.asStateFlow()

    val logs: StateFlow<List<String>> = logStore.logs

    fun updateState(transform: (SimpleServerUiState) -> SimpleServerUiState) {
        _state.value = transform(_state.value)
    }

    fun appendLog(line: String) = logStore.append(line)

    fun clearLogs() = logStore.clear()
}
