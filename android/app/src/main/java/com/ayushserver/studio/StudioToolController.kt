package com.ayushserver.studio

import android.content.Context
import android.net.Uri
import android.view.View
import android.view.ViewGroup
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.ContextCompat
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import kotlin.math.roundToInt

class StudioToolController(
    private val context: Context,
    private val scope: CoroutineScope,
    private val rootContainer: ViewGroup,
    private val studioKind: String, // "pdf" or "image"
    private val onRequestPickFiles: (mimeTypes: Array<String>, multi: Boolean) -> Unit
) {
    private var schema: UiToolStudioSchema? = null
    private var formController = DynamicFormController(context)

    private var txtToolTitle: TextView? = null
    private var txtToolDesc: TextView? = null
    private var txtSelectedFiles: TextView? = null
    private var txtOutputPathHint: TextView? = null
    private var fieldsContainer: LinearLayout? = null
    private var btnSubmit: MaterialButton? = null
    private var progressBar: ProgressBar? = null
    private var txtStatus: TextView? = null
    private var txtErrorBanner: TextView? = null
    private var resultContainer: LinearLayout? = null
    private val toolButtons = mutableListOf<MaterialButton>()

    private var lastRenderedResult: StudioResultSnapshot? = null
    private var collectorStarted: Boolean = false
    private var submitIdleLabel: String = "Run"

    private val pdfExts = setOf(".pdf")
    private val imageExts = setOf(".jpg", ".jpeg", ".png", ".webp", ".avif", ".tiff", ".tif")

    fun bindSchema(toolSchema: UiToolStudioSchema) {
        this.schema = toolSchema
        val curIdx = StudioSessionState.toolFlow(studioKind).value.activeToolIndex
        if (curIdx >= toolSchema.tools.size) {
            StudioSessionState.updateTool(studioKind) { it.copy(activeToolIndex = 0) }
        }
        buildUi()
        ensureCollectorStarted()
        applySnapshot(StudioSessionState.toolFlow(studioKind).value, forceResult = true)
    }

    private fun ensureCollectorStarted() {
        if (collectorStarted) return
        collectorStarted = true
        scope.launch {
            StudioSessionState.toolFlow(studioKind).collect { snap ->
                applySnapshot(snap, forceResult = false)
            }
        }
    }

    fun onPickedUris(uris: List<Uri>) {
        if (uris.isEmpty()) return
        txtSelectedFiles?.text = "Staging ${uris.size} file(s)..."
        StudioSessionState.appScope.launch {
            try {
                val tool = currentTool()
                val multi = tool?.fileMode != "single_pdf"
                val current = if (multi) StudioSessionState.toolFlow(studioKind).value.selectedFiles.toMutableList() else mutableListOf()
                for (uri in uris) {
                    val staged = LocalStudioApiClient.stageUriToLocalFile(context, uri)
                    if (current.none { it.path == staged.path }) {
                        current.add(staged)
                    }
                }
                StudioSessionState.updateTool(studioKind) {
                    it.copy(
                        selectedFiles = current,
                        inspectedSummary = null,
                        errorMessage = null,
                        lastResult = null
                    )
                }
                if (studioKind == "image" && current.isNotEmpty()) {
                    inspectSelectedImages(current)
                }
            } catch (e: Exception) {
                Toast.makeText(context, "File error: ${e.message}", Toast.LENGTH_LONG).show()
                applySnapshot(StudioSessionState.toolFlow(studioKind).value, forceResult = false)
            }
        }
    }

    private fun currentTool(): UiToolSpec? {
        val idx = StudioSessionState.toolFlow(studioKind).value.activeToolIndex
        return schema?.tools?.getOrNull(idx)
    }

    private fun buildUi() {
        val s = schema ?: return
        rootContainer.removeAllViews()
        toolButtons.clear()
        lastRenderedResult = null

        val density = context.resources.displayMetrics.density
        fun dp(v: Int): Int = (v * density).roundToInt()

        rootContainer.addView(TextView(context).apply {
            text = s.title
            textSize = 20f
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            setTextColor(ContextCompat.getColor(context, R.color.text_primary))
        })
        rootContainer.addView(TextView(context).apply {
            text = s.subtitle
            textSize = 12.5f
            setTextColor(ContextCompat.getColor(context, R.color.text_secondary))
            setPadding(0, dp(4), 0, dp(10))
        })

        // Tool Tabs Horizontal Scroll
        val scroll = HorizontalScrollView(context).apply {
            isHorizontalScrollBarEnabled = false
            setPadding(0, 0, 0, dp(10))
        }
        val tabRow = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        s.tools.forEachIndexed { idx, tool ->
            val btn = MaterialButton(context, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
                text = tool.shortTitle
                textSize = 12.5f
                setOnClickListener { selectTool(idx) }
            }
            toolButtons.add(btn)
            tabRow.addView(btn, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(40)).apply { marginEnd = dp(8) })
        }
        scroll.addView(tabRow)
        rootContainer.addView(scroll)

        // Active Tool Card
        val card = MaterialCardView(context).apply {
            setCardBackgroundColor(ContextCompat.getColor(context, R.color.bg_card))
            strokeColor = ContextCompat.getColor(context, R.color.stroke_subtle)
            strokeWidth = dp(1)
            radius = dp(14).toFloat()
        }
        val inner = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(14), dp(16), dp(14))
        }

        txtToolTitle = TextView(context).apply {
            textSize = 17f
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            setTextColor(ContextCompat.getColor(context, R.color.text_primary))
        }
        txtToolDesc = TextView(context).apply {
            textSize = 12.5f
            setTextColor(ContextCompat.getColor(context, R.color.text_secondary))
            setPadding(0, dp(3), 0, dp(10))
        }
        inner.addView(txtToolTitle)
        inner.addView(txtToolDesc)

        // File Picker Row
        val pickRow = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        val btnPick = DynamicActionExecutor.createStyledButton(
            context,
            UiButtonSpec(label = s.pickLabel, style = "primary")
        ).apply {
            setOnClickListener {
                val tool = currentTool() ?: return@setOnClickListener
                val multi = tool.fileMode != "single_pdf"
                val mimes = when (tool.fileMode) {
                    "multi_image" -> arrayOf("image/*")
                    else -> arrayOf("application/pdf")
                }
                onRequestPickFiles(mimes, multi)
            }
        }
        val btnBrowse = DynamicActionExecutor.createStyledButton(
            context,
            UiButtonSpec(label = s.browseLabel, style = "outlined")
        ).apply {
            setOnClickListener {
                val tool = currentTool() ?: return@setOnClickListener
                val multi = tool.fileMode != "single_pdf"
                val exts = if (tool.fileMode == "multi_image") imageExts else pdfExts
                StorageBrowserDialog.show(context, scope, tool.title, exts, multi) { picked ->
                    val current = if (multi) StudioSessionState.toolFlow(studioKind).value.selectedFiles.toMutableList() else mutableListOf()
                    for (p in picked) {
                        if (current.none { it.path == p.path }) current.add(p)
                    }
                    StudioSessionState.updateTool(studioKind) {
                        it.copy(
                            selectedFiles = current,
                            inspectedSummary = null,
                            errorMessage = null,
                            lastResult = null
                        )
                    }
                    if (studioKind == "image" && current.isNotEmpty()) {
                        inspectSelectedImages(current)
                    }
                }
            }
        }
        val btnClear = DynamicActionExecutor.createStyledButton(
            context,
            UiButtonSpec(label = s.clearLabel, style = "outlined")
        ).apply {
            visibility = if (s.showClearButton) View.VISIBLE else View.GONE
            setOnClickListener {
                StudioSessionState.updateTool(studioKind) {
                    it.copy(
                        selectedFiles = emptyList(),
                        inspectedSummary = null,
                        errorMessage = null,
                        lastResult = null
                    )
                }
            }
        }
        pickRow.addView(btnPick, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.2f).apply { marginEnd = dp(6) })
        pickRow.addView(btnBrowse, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.3f).apply {
            if (s.showClearButton) marginEnd = dp(6)
        })
        if (s.showClearButton) {
            pickRow.addView(btnClear, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        inner.addView(pickRow)

        txtSelectedFiles = TextView(context).apply {
            textSize = 12f
            setTextColor(ContextCompat.getColor(context, R.color.text_secondary))
            setPadding(0, dp(8), 0, dp(2))
        }
        inner.addView(txtSelectedFiles)

        txtOutputPathHint = TextView(context).apply {
            textSize = 11.5f
            setTextColor(ContextCompat.getColor(context, R.color.accent_text))
            setPadding(0, dp(2), 0, dp(4))
            visibility = View.GONE
        }
        inner.addView(txtOutputPathHint)

        fieldsContainer = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        inner.addView(fieldsContainer)

        progressBar = ProgressBar(context, null, android.R.attr.progressBarStyleHorizontal).apply {
            isIndeterminate = true
            visibility = View.GONE
            setPadding(0, dp(8), 0, dp(4))
        }
        inner.addView(progressBar)

        txtStatus = TextView(context).apply {
            textSize = 12f
            setTextColor(ContextCompat.getColor(context, R.color.accent_text))
            visibility = View.GONE
        }
        inner.addView(txtStatus)

        txtErrorBanner = TextView(context).apply {
            textSize = 12f
            setTextColor(ContextCompat.getColor(context, R.color.status_red))
            setPadding(0, dp(6), 0, 0)
            visibility = View.GONE
        }
        inner.addView(txtErrorBanner)

        btnSubmit = DynamicActionExecutor.createStyledButton(
            context,
            UiButtonSpec(label = submitIdleLabel, style = "action_red")
        ).apply {
            textSize = 15f
            setOnClickListener { executeActiveTool() }
        }
        inner.addView(
            btnSubmit,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(50)).apply { topMargin = dp(12) }
        )

        card.addView(inner)
        rootContainer.addView(card)

        resultContainer = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        rootContainer.addView(resultContainer)

        renderToolHeaderAndFields(StudioSessionState.toolFlow(studioKind).value.activeToolIndex)
    }

    private fun selectTool(index: Int) {
        val wasRunning = StudioSessionState.toolFlow(studioKind).value.isRunning
        StudioSessionState.updateTool(studioKind) {
            it.copy(
                activeToolIndex = index,
                errorMessage = if (wasRunning) it.errorMessage else null,
                lastResult = if (wasRunning) it.lastResult else null
            )
        }
        renderToolHeaderAndFields(index)
    }

    private fun renderToolHeaderAndFields(index: Int) {
        val tool = schema?.tools?.getOrNull(index) ?: return
        val density = context.resources.displayMetrics.density
        toolButtons.forEachIndexed { idx, btn ->
            val selected = idx == index
            btn.backgroundTintList = ContextCompat.getColorStateList(
                context,
                if (selected) R.color.selected_bg else R.color.bg_elevated
            )
            btn.setTextColor(
                ContextCompat.getColor(context, if (selected) R.color.selected_fg else R.color.text_primary)
            )
            btn.strokeColor = ContextCompat.getColorStateList(
                context,
                if (selected) R.color.selected_bg else R.color.stroke_subtle
            )
            btn.strokeWidth = (1.2f * density).toInt()
        }
        txtToolTitle?.text = if (tool.tag.isNotBlank()) "${tool.title}  [${tool.tag}]" else tool.title
        txtToolDesc?.text = tool.description
        submitIdleLabel = tool.submitLabel
        btnSubmit?.let { btn ->
            if (!StudioSessionState.toolFlow(studioKind).value.isRunning) {
                DynamicActionExecutor.setActionPhase(context, btn, ActionButtonPhase.IDLE, submitIdleLabel)
            }
        }

        formController = DynamicFormController(context)
        fieldsContainer?.let { formController.renderFields(it, tool.fields) }
    }

    private fun applySnapshot(snap: ToolSessionSnapshot, forceResult: Boolean) {
        val tool = schema?.tools?.getOrNull(snap.activeToolIndex)
        if (snap.selectedFiles.isEmpty()) {
            txtSelectedFiles?.text = when (tool?.fileMode) {
                "multi_pdf" -> "Select 2 or more PDF files."
                "multi_image" -> "Select 1 or more images (JPG, PNG, WebP, AVIF)."
                else -> "No PDF selected yet."
            }
            txtOutputPathHint?.visibility = View.GONE
        } else {
            txtSelectedFiles?.text = snap.inspectedSummary ?: snap.selectedFiles.joinToString("\n") {
                "• ${it.displayName} (${LocalStudioApiClient.formatBytes(it.sizeBytes)})"
            }
            val predictedDir = LocalStudioApiClient.predictOutputFolder(context, snap.selectedFiles, studioKind)
            txtOutputPathHint?.text = "Output folder: $predictedDir"
            txtOutputPathHint?.visibility = View.VISIBLE
        }

        progressBar?.visibility = if (snap.isRunning) View.VISIBLE else View.GONE
        if (snap.isRunning) {
            txtStatus?.visibility = View.VISIBLE
            txtStatus?.text = snap.statusText.ifBlank { "Processing locally..." }
        } else {
            txtStatus?.visibility = View.GONE
        }
        btnSubmit?.let { btn ->
            if (snap.isRunning) {
                DynamicActionExecutor.setActionPhase(context, btn, ActionButtonPhase.WORKING_GREEN, "Working...")
            } else {
                DynamicActionExecutor.setActionPhase(context, btn, ActionButtonPhase.IDLE, submitIdleLabel)
            }
        }

        if (!snap.errorMessage.isNullOrBlank()) {
            txtErrorBanner?.text = snap.errorMessage
            txtErrorBanner?.visibility = View.VISIBLE
        } else {
            txtErrorBanner?.visibility = View.GONE
        }

        if (forceResult || snap.lastResult !== lastRenderedResult) {
            lastRenderedResult = snap.lastResult
            val rc = resultContainer ?: return
            val res = snap.lastResult
            if (res == null) {
                rc.removeAllViews()
            } else {
                StudioResultUiHelper.renderOutputCard(
                    context = context,
                    scope = scope,
                    container = rc,
                    title = res.title,
                    summaryLine = res.summaryLine,
                    outputs = res.outputs,
                    zipEndpoint = res.zipEndpoint
                )
            }
        }
    }

    private fun inspectSelectedImages(files: List<StagedLocalFile>) {
        val targetPaths = files.map { it.path }
        val paths = JSONArray().apply { files.forEach { put(it.path) } }
        StudioSessionState.appScope.launch {
            try {
                LocalStudioApiClient.ensureServerRunning(context)
                val res = LocalStudioApiClient.requestJson("POST", "/api/image/inspect", JSONObject().put("paths", paths))
                val currentPaths = StudioSessionState.toolFlow(studioKind).value.selectedFiles.map { it.path }
                if (currentPaths != targetPaths) return@launch
                val arr = res.optJSONArray("results") ?: return@launch
                val lines = mutableListOf<String>()
                for (i in 0 until arr.length()) {
                    val item = arr.optJSONObject(i) ?: continue
                    if (item.optBoolean("success")) {
                        lines.add("• ${item.optString("name")} — ${item.optInt("width")}×${item.optInt("height")} (${item.optString("sizeFormatted")})")
                    }
                }
                if (lines.isNotEmpty()) {
                    StudioSessionState.updateTool(studioKind) {
                        if (it.selectedFiles.map { f -> f.path } != targetPaths) it
                        else it.copy(inspectedSummary = lines.joinToString("\n"))
                    }
                }
            } catch (_: Exception) {
            }
        }
    }

    private fun executeActiveTool() {
        val snap = StudioSessionState.toolFlow(studioKind).value
        if (snap.isRunning) {
            Toast.makeText(context, "A task is already running. Please wait for completion.", Toast.LENGTH_SHORT).show()
            return
        }
        val tool = currentTool() ?: return
        val files = snap.selectedFiles
        if (files.isEmpty()) {
            Toast.makeText(context, "Select at least one file first.", Toast.LENGTH_SHORT).show()
            return
        }
        if (tool.fileMode == "multi_pdf" && files.size < 2) {
            Toast.makeText(context, "Select at least 2 PDF files to merge.", Toast.LENGTH_SHORT).show()
            return
        }

        val body = JSONObject()
        if (studioKind == "image") {
            body.put("operation", tool.operation)
            body.put("inputPaths", JSONArray().apply { files.forEach { put(it.path) } })
        } else {
            when (tool.fileMode) {
                "multi_pdf" -> body.put("inputPaths", JSONArray().apply { files.forEach { put(it.path) } })
                "multi_image" -> body.put("imagePaths", JSONArray().apply { files.forEach { put(it.path) } })
                else -> body.put("inputPath", files.first().path)
            }
        }

        for (field in tool.fields) {
            if (field.type == "row" && field.children.isNotEmpty()) {
                for (child in field.children) {
                    putDynamicFieldValue(body, child)
                }
            } else {
                putDynamicFieldValue(body, field)
            }
        }

        if (studioKind == "image" && tool.operation == "resize") {
            val mode = formController.getString("resizeMode", "dimensions")
            if (mode == "percent") {
                body.remove("width")
                body.remove("height")
                body.put("percent", formController.getFloat("resizePercent", 50f).roundToInt())
            }
        }

        StudioSessionState.updateTool(studioKind) {
            it.copy(
                isRunning = true,
                statusText = "Starting local engine...",
                errorMessage = null,
                lastResult = null
            )
        }

        StudioSessionState.appScope.launch {
            try {
                LocalStudioApiClient.ensureServerRunning(context) { msg ->
                    StudioSessionState.updateTool(studioKind) { it.copy(statusText = msg) }
                }
                StudioSessionState.updateTool(studioKind) { it.copy(statusText = "Processing ${files.size} file(s) locally...") }
                val res = LocalStudioApiClient.requestJson("POST", tool.endpoint, body)
                val snapshot = buildResultSnapshot(tool, res)
                StudioSessionState.updateTool(studioKind) {
                    it.copy(
                        isRunning = false,
                        statusText = "",
                        lastResult = snapshot
                    )
                }
            } catch (e: Exception) {
                StudioSessionState.updateTool(studioKind) {
                    it.copy(
                        isRunning = false,
                        statusText = "",
                        errorMessage = "Error: ${e.message}"
                    )
                }
            }
        }
    }

    private fun putDynamicFieldValue(body: JSONObject, field: UiFieldSpec) {
        if (field.type in setOf("divider", "notice", "presets", "row")) return
        val raw = formController.values[field.key]
        when (field.type) {
            "slider" -> {
                val f = (raw as? Number)?.toFloat() ?: raw?.toString()?.toFloatOrNull() ?: field.defaultValue?.toString()?.toFloatOrNull() ?: 0f
                if (field.scaleDivide != 1f) {
                    body.put(field.key, (f / field.scaleDivide).toDouble())
                } else {
                    body.put(field.key, f.roundToInt())
                }
            }
            "switch" -> {
                val b = (raw as? Boolean) ?: raw?.toString()?.equals("true", true) ?: false
                body.put(field.key, b)
            }
            "number" -> {
                val s = raw?.toString()?.trim().orEmpty()
                if (s.isNotBlank()) {
                    s.toIntOrNull()?.let { body.put(field.key, it) }
                }
            }
            else -> {
                val s = raw?.toString() ?: ""
                if (s.isNotBlank() || field.key == "password") {
                    body.put(field.key, s)
                }
            }
        }
    }

    private fun buildResultSnapshot(tool: UiToolSpec, res: JSONObject): StudioResultSnapshot? {
        val outputs = mutableListOf<OutputFileEntry>()
        var zipEndpoint: String? = null
        var summary = res.optString("message", "Completed")

        if (studioKind == "image") {
            zipEndpoint = "/api/image/download-zip"
            val sumObj = res.optJSONObject("summary")
            if (sumObj != null) {
                val orig = sumObj.optString("totalOriginalSizeFormatted", "")
                val out = sumObj.optString("totalOutputSizeFormatted", "")
                val pct = sumObj.optInt("savedPercent", 0)
                if (orig.isNotBlank() && out.isNotBlank()) {
                    summary = "$summary\n$orig → $out (${pct}% saved)"
                }
            }
            val arr = res.optJSONArray("results") ?: JSONArray()
            for (i in 0 until arr.length()) {
                val item = arr.optJSONObject(i) ?: continue
                if (!item.optBoolean("success")) continue
                val p = item.optString("outputPath", "")
                val name = item.optString("outputFileName").ifBlank {
                    item.optString("fileName", File(p).name)
                }
                val sizeFmt = item.optString("sizeFormatted", "")
                val note = item.optString("note", "")
                if (p.isNotBlank()) outputs.add(OutputFileEntry(name, p, sizeFmt, note))
            }
        } else {
            val filesArr = res.optJSONArray("files")
            if (filesArr != null && filesArr.length() > 0) {
                zipEndpoint = "/api/pdf/download-zip"
                for (i in 0 until filesArr.length()) {
                    val f = filesArr.optJSONObject(i) ?: continue
                    val p = f.optString("path", "")
                    val name = f.optString("name", File(p).name)
                    val sizeFmt = f.optString("sizeFormatted", "")
                    if (p.isNotBlank()) outputs.add(OutputFileEntry(name, p, sizeFmt))
                }
            } else {
                val outPath = res.optString("outputPath", "")
                if (outPath.isNotBlank()) {
                    val f = File(outPath)
                    val sizeFmt = res.optString("sizeFormatted", if (f.exists()) LocalStudioApiClient.formatBytes(f.length()) else "")
                    outputs.add(OutputFileEntry(f.name, outPath, sizeFmt))
                }
            }
        }

        if (outputs.isEmpty()) {
            return null
        }
        return StudioResultSnapshot(
            title = "${tool.shortTitle} Complete",
            summaryLine = summary,
            outputs = outputs,
            zipEndpoint = zipEndpoint
        )
    }
}
