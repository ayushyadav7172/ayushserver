package com.ayushserver.studio

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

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
