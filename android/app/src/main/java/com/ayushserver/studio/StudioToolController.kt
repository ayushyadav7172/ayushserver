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
    private var activeToolIndex: Int = 0
    private val selectedFiles = mutableListOf<StagedLocalFile>()
    private var formController = DynamicFormController(context)

    private var txtToolTitle: TextView? = null
    private var txtToolDesc: TextView? = null
    private var txtSelectedFiles: TextView? = null
    private var fieldsContainer: LinearLayout? = null
    private var btnSubmit: MaterialButton? = null
    private var progressBar: ProgressBar? = null
    private var txtStatus: TextView? = null
    private var resultContainer: LinearLayout? = null
    private val toolButtons = mutableListOf<MaterialButton>()

    private val pdfExts = setOf(".pdf")
    private val imageExts = setOf(".jpg", ".jpeg", ".png", ".webp", ".avif", ".tiff", ".tif")

    fun bindSchema(toolSchema: UiToolStudioSchema) {
        this.schema = toolSchema
        if (activeToolIndex >= toolSchema.tools.size) activeToolIndex = 0
        buildUi()
    }

    fun onPickedUris(uris: List<Uri>) {
        if (uris.isEmpty()) return
        txtSelectedFiles?.text = "Staging ${uris.size} file(s)..."
        scope.launch {
            try {
                val tool = currentTool()
                val multi = tool?.fileMode != "single_pdf"
                if (!multi) selectedFiles.clear()
                for (uri in uris) {
                    val staged = LocalStudioApiClient.stageUriToLocalFile(context, uri)
                    if (selectedFiles.none { it.path == staged.path }) {
                        selectedFiles.add(staged)
                    }
                }
                renderSelectedFilesSummary()
                if (studioKind == "image" && selectedFiles.isNotEmpty()) {
                    inspectSelectedImages()
                }
            } catch (e: Exception) {
                Toast.makeText(context, "File error: ${e.message}", Toast.LENGTH_LONG).show()
                renderSelectedFilesSummary()
            }
        }
    }

    private fun currentTool(): UiToolSpec? = schema?.tools?.getOrNull(activeToolIndex)

    private fun buildUi() {
        val s = schema ?: return
        rootContainer.removeAllViews()
        toolButtons.clear()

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
        val btnPick = MaterialButton(context, null, com.google.android.material.R.attr.materialButtonStyle).apply {
            text = s.pickLabel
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
        val btnBrowse = MaterialButton(context, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
            text = s.browseLabel
            setOnClickListener {
                val tool = currentTool() ?: return@setOnClickListener
                val multi = tool.fileMode != "single_pdf"
                val exts = if (tool.fileMode == "multi_image") imageExts else pdfExts
                StorageBrowserDialog.show(context, scope, tool.title, exts, multi) { picked ->
                    if (!multi) selectedFiles.clear()
                    for (p in picked) {
                        if (selectedFiles.none { it.path == p.path }) selectedFiles.add(p)
                    }
                    renderSelectedFilesSummary()
                    if (studioKind == "image" && selectedFiles.isNotEmpty()) {
                        inspectSelectedImages()
                    }
                }
            }
        }
        val btnClear = MaterialButton(context, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
            text = s.clearLabel
            visibility = if (s.showClearButton) View.VISIBLE else View.GONE
            setOnClickListener {
                selectedFiles.clear()
                renderSelectedFilesSummary()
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
            setPadding(0, dp(8), 0, dp(4))
        }
        inner.addView(txtSelectedFiles)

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

        btnSubmit = MaterialButton(context, null, com.google.android.material.R.attr.materialButtonStyle).apply {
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

        selectTool(activeToolIndex)
    }

    private fun selectTool(index: Int) {
        val tool = schema?.tools?.getOrNull(index) ?: return
        activeToolIndex = index
        toolButtons.forEachIndexed { idx, btn ->
            val selected = idx == index
            btn.setBackgroundColor(
                ContextCompat.getColor(context, if (selected) R.color.selected_bg else R.color.bg_secondary)
            )
            btn.setTextColor(
                ContextCompat.getColor(context, if (selected) R.color.selected_fg else R.color.text_primary)
            )
        }
        txtToolTitle?.text = if (tool.tag.isNotBlank()) "${tool.title}  [${tool.tag}]" else tool.title
        txtToolDesc?.text = tool.description
        btnSubmit?.text = tool.submitLabel
        resultContainer?.removeAllViews()

        formController = DynamicFormController(context)
        fieldsContainer?.let { formController.renderFields(it, tool.fields) }
        renderSelectedFilesSummary()
    }

    private fun renderSelectedFilesSummary() {
        val tool = currentTool()
        if (selectedFiles.isEmpty()) {
            txtSelectedFiles?.text = when (tool?.fileMode) {
                "multi_pdf" -> "Select 2 or more PDF files."
                "multi_image" -> "Select 1 or more images (JPG, PNG, WebP, AVIF)."
                else -> "No PDF selected yet."
            }
            return
        }
        txtSelectedFiles?.text = selectedFiles.joinToString("\n") {
            "• ${it.displayName} (${LocalStudioApiClient.formatBytes(it.sizeBytes)})"
        }
    }

    private fun inspectSelectedImages() {
        val paths = JSONArray().apply { selectedFiles.forEach { put(it.path) } }
        scope.launch {
            try {
                LocalStudioApiClient.ensureServerRunning(context)
                val res = LocalStudioApiClient.requestJson("POST", "/api/image/inspect", JSONObject().put("paths", paths))
                val arr = res.optJSONArray("results") ?: return@launch
                val lines = mutableListOf<String>()
                for (i in 0 until arr.length()) {
                    val item = arr.optJSONObject(i) ?: continue
                    if (item.optBoolean("success")) {
                        lines.add("• ${item.optString("name")} — ${item.optInt("width")}×${item.optInt("height")} (${item.optString("sizeFormatted")})")
                    }
                }
                if (lines.isNotEmpty()) {
                    txtSelectedFiles?.text = lines.joinToString("\n")
                }
            } catch (_: Exception) {
            }
        }
    }

    private fun executeActiveTool() {
        val tool = currentTool() ?: return
        if (selectedFiles.isEmpty()) {
            Toast.makeText(context, "Select at least one file first.", Toast.LENGTH_SHORT).show()
            return
        }
        if (tool.fileMode == "multi_pdf" && selectedFiles.size < 2) {
            Toast.makeText(context, "Select at least 2 PDF files to merge.", Toast.LENGTH_SHORT).show()
            return
        }

        val body = JSONObject()
        if (studioKind == "image") {
            body.put("operation", tool.operation)
            body.put("inputPaths", JSONArray().apply { selectedFiles.forEach { put(it.path) } })
        } else {
            when (tool.fileMode) {
                "multi_pdf" -> body.put("inputPaths", JSONArray().apply { selectedFiles.forEach { put(it.path) } })
                "multi_image" -> body.put("imagePaths", JSONArray().apply { selectedFiles.forEach { put(it.path) } })
                else -> body.put("inputPath", selectedFiles.first().path)
            }
        }

        // Populate dynamic field values cleanly
        for (field in tool.fields) {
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

        // Special mapping for resize mode in Image Studio
        if (studioKind == "image" && tool.operation == "resize") {
            val mode = formController.getString("resizeMode", "dimensions")
            if (mode == "percent") {
                body.remove("width")
                body.remove("height")
                body.put("percent", formController.getFloat("resizePercent", 50f).roundToInt())
            }
        }

        resultContainer?.removeAllViews()
        progressBar?.visibility = View.VISIBLE
        txtStatus?.visibility = View.VISIBLE
        txtStatus?.text = "Starting local engine..."
        btnSubmit?.isEnabled = false

        scope.launch {
            try {
                LocalStudioApiClient.ensureServerRunning(context) { msg ->
                    txtStatus?.text = msg
                }
                txtStatus?.text = "Processing locally..."
                val res = LocalStudioApiClient.requestJson("POST", tool.endpoint, body)
                handleToolSuccess(tool, res)
            } catch (e: Exception) {
                Toast.makeText(context, "Error: ${e.message}", Toast.LENGTH_LONG).show()
            } finally {
                progressBar?.visibility = View.GONE
                txtStatus?.visibility = View.GONE
                btnSubmit?.isEnabled = true
            }
        }
    }

    private fun handleToolSuccess(tool: UiToolSpec, res: JSONObject) {
        val rc = resultContainer ?: return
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
                val name = item.optString("fileName", File(p).name)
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
            Toast.makeText(context, summary, Toast.LENGTH_LONG).show()
            return
        }

        StudioResultUiHelper.renderOutputCard(
            context = context,
            scope = scope,
            container = rc,
            title = "${tool.shortTitle} Complete",
            summaryLine = summary,
            outputs = outputs,
            zipEndpoint = zipEndpoint
        )
    }
}
