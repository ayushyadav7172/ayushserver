package com.ayushserver.studio

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONObject

data class StudioResultSnapshot(
    val title: String,
    val summaryLine: String,
    val outputs: List<OutputFileEntry>,
    val zipEndpoint: String? = null
)

data class MediaSessionSnapshot(
    val selectedFile: StagedLocalFile? = null,
    val probedMeta: JSONObject? = null,
    val probeSummary: String = "Pick a media file to inspect streams and duration.",
    val isRunning: Boolean = false,
    val activeJobId: String? = null,
    val activeJobTitle: String = "Processing...",
    val progressPct: Int = 0,
    val progressIndeterminate: Boolean = true,
    val progressDetail: String = "",
    val errorMessage: String? = null,
    val lastResult: StudioResultSnapshot? = null
)

data class ToolSessionSnapshot(
    val activeToolIndex: Int = 0,
    val selectedFiles: List<StagedLocalFile> = emptyList(),
    val inspectedSummary: String? = null,
    val isRunning: Boolean = false,
    val statusText: String = "",
    val errorMessage: String? = null,
    val lastResult: StudioResultSnapshot? = null
)

object StudioSessionState {
    val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private val _media = MutableStateFlow(MediaSessionSnapshot())
    val media: StateFlow<MediaSessionSnapshot> = _media.asStateFlow()

    private val _pdf = MutableStateFlow(ToolSessionSnapshot())
    val pdf: StateFlow<ToolSessionSnapshot> = _pdf.asStateFlow()

    private val _image = MutableStateFlow(ToolSessionSnapshot())
    val image: StateFlow<ToolSessionSnapshot> = _image.asStateFlow()

    fun updateMedia(transform: (MediaSessionSnapshot) -> MediaSessionSnapshot) {
        _media.value = transform(_media.value)
    }

    fun toolFlow(kind: String): StateFlow<ToolSessionSnapshot> =
        if (kind == "image") image else pdf

    fun updateTool(kind: String, transform: (ToolSessionSnapshot) -> ToolSessionSnapshot) {
        if (kind == "image") {
            _image.value = transform(_image.value)
        } else {
            _pdf.value = transform(_pdf.value)
        }
    }
}
