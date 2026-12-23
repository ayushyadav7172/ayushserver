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
import com.google.android.material.materialswitch.MaterialSwitch
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import kotlin.math.roundToInt

class StudioMediaController(
    private val context: Context,
    private val scope: CoroutineScope,
    private val rootContainer: ViewGroup,
    private val onRequestPickMedia: () -> Unit
) {
    private var schema: UiMediaStudioSchema? = null
    private var selectedFile: StagedLocalFile? = null
    private var probedMeta: JSONObject? = null
    private val selectedAudioTracks = linkedSetOf<Int>()

    private val formController = DynamicFormController(context)
    private val opSwitches = linkedMapOf<String, MaterialSwitch>()
    private val opBodies = linkedMapOf<String, LinearLayout>()
    private val allFieldBindings = linkedMapOf<String, (Any?) -> Unit>()

    private var txtSelectedFile: TextView? = null
    private var txtProbeSummary: TextView? = null
    private var audioTracksRow: LinearLayout? = null
    private var customCmdEdit: TextInputEditText? = null
    private var progressCard: MaterialCardView? = null
    private var txtProgressTitle: TextView? = null
    private var progressBar: ProgressBar? = null
    private var txtProgressDetail: TextView? = null
    private var resultContainer: LinearLayout? = null
    private var btnRunMedia: MaterialButton? = null
    private var btnCancelJob: MaterialButton? = null

    private var activeJobId: String? = null
    private var monitorJob: Job? = null

    private val mediaExts = setOf(
        ".mp4", ".mkv", ".avi", ".mov", ".webm",
        ".mp3", ".wav", ".m4a", ".aac", ".flac", ".ogg", ".opus", ".ts", ".m4v", ".3gp"
    )

    fun bindSchema(mediaSchema: UiMediaStudioSchema) {
        this.schema = mediaSchema
        buildUi()
    }

    fun onPickedUris(uris: List<Uri>) {
        val uri = uris.firstOrNull() ?: return
        txtSelectedFile?.text = "Preparing selected file..."
        scope.launch {
            try {
                val staged = LocalStudioApiClient.stageUriToLocalFile(context, uri)
                setSelectedFile(staged)
            } catch (e: Exception) {
                txtSelectedFile?.text = "No media file selected"
                Toast.makeText(context, "File error: ${e.message}", Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun setSelectedFile(file: StagedLocalFile) {
        selectedFile = file
        probedMeta = null
        selectedAudioTracks.clear()
        txtSelectedFile?.text = "${file.displayName} (${LocalStudioApiClient.formatBytes(file.sizeBytes)})\n${file.path}"
        txtProbeSummary?.text = "Analyzing media streams with ffprobe..."
        audioTracksRow?.removeAllViews()
        resultContainer?.removeAllViews()

        scope.launch {
            try {
                LocalStudioApiClient.ensureServerRunning(context) { msg ->
                    txtProbeSummary?.text = msg
                }
                val res = LocalStudioApiClient.requestJson(
                    "POST",
                    "/api/probe-file",
                    JSONObject().put("filePath", file.path)
                )
                probedMeta = res
                renderProbeInfo(res)
            } catch (e: Exception) {
                txtProbeSummary?.text = "Probe info unavailable: ${e.message}"
            }
        }
    }

    private fun renderProbeInfo(probe: JSONObject) {
        val meta = probe.optJSONObject("meta") ?: probe
        val duration = meta.optString("durationFormatted", meta.optString("duration", "?"))
        val resText = meta.optString("resolution", "")
        val vCodec = meta.optString("videoCodec", "")
        val aTracks = meta.optJSONArray("audioStreams") ?: probe.optJSONArray("audioTracks") ?: JSONArray()
        val subs = meta.optJSONArray("subtitleStreams") ?: JSONArray()

        txtProbeSummary?.text = buildString {
            append("Duration: $duration")
            if (resText.isNotBlank()) append(" • $resText")
            if (vCodec.isNotBlank()) append(" • $vCodec")
            append(" • Audio tracks: ${aTracks.length()} • Subtitles: ${subs.length()}")
        }

        val row = audioTracksRow ?: return
        row.removeAllViews()
        selectedAudioTracks.clear()
        val density = context.resources.displayMetrics.density
        fun dp(v: Int): Int = (v * density).roundToInt()

        for (i in 0 until aTracks.length()) {
            val t = aTracks.optJSONObject(i) ?: continue
            val idx = t.optInt("index", i)
            val lang = t.optString("language", "und")
            val codec = t.optString("codec", "audio")
            selectedAudioTracks.add(idx)

            val sw = MaterialSwitch(context).apply {
                text = "Track #$idx ($lang • $codec)"
                textSize = 12f
                isChecked = true
                setOnCheckedChangeListener { _, checked ->
                    if (checked) selectedAudioTracks.add(idx) else selectedAudioTracks.remove(idx)
                }
            }
            row.addView(sw, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
    }

    private fun dp(v: Int): Int = (v * context.resources.displayMetrics.density).roundToInt()

    private fun buildUi() {
        val s = schema ?: return
        rootContainer.removeAllViews()
        opSwitches.clear()
        opBodies.clear()
        allFieldBindings.clear()

        // Title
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
            setPadding(0, dp(4), 0, dp(12))
        })

        // File Picker Card
        val fileCard = makeCard()
        val fileInner = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(14), dp(16), dp(14))
        }
        fileInner.addView(TextView(context).apply {
            text = s.selectTitle
            textSize = 15f
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            setTextColor(ContextCompat.getColor(context, R.color.text_primary))
        })
        val btnRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(10), 0, dp(8))
        }
        val btnPick = MaterialButton(context, null, com.google.android.material.R.attr.materialButtonStyle).apply {
            text = s.pickLabel
            setOnClickListener { onRequestPickMedia() }
        }
        val btnBrowse = MaterialButton(context, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
            text = s.browseLabel
            setOnClickListener {
                StorageBrowserDialog.show(context, scope, "Select Media File", mediaExts, false) { picked ->
                    picked.firstOrNull()?.let { setSelectedFile(it) }
                }
            }
        }
        btnRow.addView(btnPick, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(8) })
        btnRow.addView(btnBrowse, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        fileInner.addView(btnRow)

        txtSelectedFile = TextView(context).apply {
            text = selectedFile?.let { "${it.displayName} (${LocalStudioApiClient.formatBytes(it.sizeBytes)})" }
                ?: "No media file selected"
            textSize = 12.5f
            setTextColor(ContextCompat.getColor(context, R.color.text_primary))
        }
        fileInner.addView(txtSelectedFile)

        txtProbeSummary = TextView(context).apply {
            text = "Pick a media file to inspect streams and duration."
            textSize = 11.5f
            setTextColor(ContextCompat.getColor(context, R.color.text_secondary))
            setPadding(0, dp(4), 0, 0)
        }
        fileInner.addView(txtProbeSummary)

        audioTracksRow = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(6), 0, 0)
        }
        fileInner.addView(audioTracksRow)
        fileCard.addView(fileInner)
        rootContainer.addView(fileCard, cardLp())

        // Quick Presets Card
        if (s.quickPresets.isNotEmpty()) {
            val presetCard = makeCard()
            val presetInner = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(16), dp(14), dp(16), dp(14))
            }
            presetInner.addView(TextView(context).apply {
                text = s.presetsTitle
                textSize = 14f
                setTypeface(typeface, android.graphics.Typeface.BOLD)
                setTextColor(ContextCompat.getColor(context, R.color.text_primary))
                setPadding(0, 0, 0, dp(8))
            })
            val hScroll = HorizontalScrollView(context).apply { isHorizontalScrollBarEnabled = false }
            val hRow = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
            for (preset in s.quickPresets) {
                val b = MaterialButton(context, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
                    text = preset.label
                    textSize = 12f
                    backgroundTintList = ContextCompat.getColorStateList(context, R.color.button_tonal_bg)
                    setTextColor(ContextCompat.getColor(context, R.color.button_tonal_fg))
                    setOnClickListener {
                        applyQuickPreset(preset)
                        Toast.makeText(context, "Preset applied: ${preset.label}", Toast.LENGTH_SHORT).show()
                    }
                }
                hRow.addView(b, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(38)).apply { marginEnd = dp(8) })
            }
            hScroll.addView(hRow)
            presetInner.addView(hScroll)
            presetCard.addView(presetInner)
            rootContainer.addView(presetCard, cardLp())
        }

        // Dynamic Operations
        for (op in s.operations) {
            val opCard = makeCard()
            val opInner = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(16), dp(12), dp(16), dp(12))
            }

            val sw = MaterialSwitch(context).apply {
                text = if (op.tag.isNotBlank()) "${op.title}  [${op.tag}]" else op.title
                textSize = 15f
                setTypeface(typeface, android.graphics.Typeface.BOLD)
                isChecked = op.enabledByDefault
            }
            opSwitches[op.id] = sw
            opInner.addView(sw)

            val body = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                visibility = if (op.enabledByDefault) View.VISIBLE else View.GONE
                setPadding(0, dp(4), 0, 0)
            }
            opBodies[op.id] = body

            sw.setOnCheckedChangeListener { _, checked ->
                body.visibility = if (checked) View.VISIBLE else View.GONE
            }
            allFieldBindings["${op.id}.enabled"] = { v ->
                val b = (v as? Boolean) ?: v.toString().equals("true", true)
                sw.isChecked = b
                body.visibility = if (b) View.VISIBLE else View.GONE
            }

            val subController = DynamicFormController(context, prefix = op.id) {
                for ((k, v) in formController.values) {
                    // keep synced
                    val _unused = k to v
                }
            }
            // Share value storage in main formController via copying defaults and binding
            val opForm = DynamicFormController(context, prefix = op.id)
            opForm.renderFields(body, op.fields, allFieldBindings)
            // Keep reference in map by storing sub-controllers
            opFormControllers[op.id] = opForm

            opInner.addView(body)
            opCard.addView(opInner)
            rootContainer.addView(opCard, cardLp())
        }

        // Run Operations Button
        btnRunMedia = MaterialButton(context, null, com.google.android.material.R.attr.materialButtonStyle).apply {
            text = s.runLabel
            textSize = 15f
            setOnClickListener { runMultiOp() }
        }
        rootContainer.addView(
            btnRunMedia,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(52)).apply { topMargin = dp(12) }
        )

        // Custom FFmpeg Command Card
        val customCard = makeCard().apply {
            visibility = if (s.showCustomCommand) View.VISIBLE else View.GONE
        }
        val customInner = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(12), dp(16), dp(12))
        }
        customInner.addView(TextView(context).apply {
            text = s.customCommandTitle
            textSize = 14f
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            setTextColor(ContextCompat.getColor(context, R.color.text_primary))
        })
        if (s.customCommands.isNotEmpty()) {
            val tplScroll = HorizontalScrollView(context).apply {
                isHorizontalScrollBarEnabled = false
                setPadding(0, dp(8), 0, dp(4))
            }
            val tplRow = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
            for (tpl in s.customCommands) {
                val btn = MaterialButton(context, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
                    text = tpl.label
                    textSize = 11.5f
                    setOnClickListener { customCmdEdit?.setText(tpl.command) }
                }
                tplRow.addView(btn, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(34)).apply { marginEnd = dp(6) })
            }
            tplScroll.addView(tplRow)
            customInner.addView(tplScroll)
        }
        val til = TextInputLayout(context, null, com.google.android.material.R.attr.textInputStyle).apply {
            hint = "Use {input} and {output_dir}"
        }
        customCmdEdit = TextInputEditText(til.context).apply {
            setText("ffmpeg -i {input} -c copy -movflags +faststart {output_dir}/output.mp4")
            setTextColor(ContextCompat.getColor(context, R.color.text_primary))
            textSize = 12.5f
            minLines = 2
        }
        til.addView(customCmdEdit)
        customInner.addView(til, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(6) })
        val btnCustom = MaterialButton(context, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
            text = "Run Custom Command"
            setOnClickListener { runCustomCommand() }
        }
        customInner.addView(btnCustom, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(8) })
        customCard.addView(customInner)
        rootContainer.addView(customCard, cardLp())

        // Progress Card
        progressCard = makeCard().apply { visibility = View.GONE }
        val progInner = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(14), dp(16), dp(14))
        }
        txtProgressTitle = TextView(context).apply {
            text = "Processing..."
            textSize = 14f
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            setTextColor(ContextCompat.getColor(context, R.color.text_primary))
        }
        progressBar = ProgressBar(context, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            progress = 0
            setPadding(0, dp(8), 0, dp(8))
        }
        txtProgressDetail = TextView(context).apply {
            text = "Preparing..."
            textSize = 12f
            setTextColor(ContextCompat.getColor(context, R.color.text_secondary))
        }
        btnCancelJob = MaterialButton(context, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
            text = "Cancel Job"
            setOnClickListener { cancelActiveJob() }
        }
        progInner.addView(txtProgressTitle)
        progInner.addView(progressBar)
        progInner.addView(txtProgressDetail)
        progInner.addView(btnCancelJob, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(8) })
        progressCard?.addView(progInner)
        rootContainer.addView(progressCard, cardLp())

        // Result container
        resultContainer = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        rootContainer.addView(resultContainer)
    }

    private val opFormControllers = linkedMapOf<String, DynamicFormController>()

    private fun applyQuickPreset(preset: UiMediaQuickPreset) {
        for ((fullKey, value) in preset.values) {
            allFieldBindings[fullKey]?.invoke(value)
            val parts = fullKey.split(".", limit = 2)
            if (parts.size == 2) {
                opFormControllers[parts[0]]?.setValue(parts[1], value)
            }
        }
    }

    private fun runMultiOp() {
        val file = selectedFile
        if (file == null) {
            Toast.makeText(context, "Select a video or audio file first.", Toast.LENGTH_SHORT).show()
            return
        }

        val operations = JSONObject()
        var anyEnabled = false

        val formatEnabled = opSwitches["format"]?.isChecked == true
        val formatForm = opFormControllers["format"]
        if (formatEnabled && formatForm != null) {
            anyEnabled = true
            operations.put(
                "format",
                JSONObject()
                    .put("enabled", true)
                    .put("format", formatForm.getString("format", "mp4"))
                    .put("lossless", formatForm.getBoolean("lossless", false))
            )
        }

        val resizeEnabled = opSwitches["resize"]?.isChecked == true
        val resizeForm = opFormControllers["resize"]
        var hwAccel = false
        if (resizeEnabled && resizeForm != null) {
            anyEnabled = true
            val w = resizeForm.getString("width", "").toIntOrNull()
            val h = resizeForm.getString("height", "").toIntOrNull()
            val crf = resizeForm.getFloat("crf", 23f).roundToInt()
            hwAccel = resizeForm.getBoolean("hardwareAccel", false)
            val resizeObj = JSONObject()
                .put("enabled", true)
                .put("crf", crf)
                .put("hwBitrate", resizeForm.getString("hwBitrate", "2M"))
            if (w != null && w > 0) resizeObj.put("width", w)
            if (h != null && h > 0) resizeObj.put("height", h)
            operations.put("resize", resizeObj)
        }

        val trimEnabled = opSwitches["trim"]?.isChecked == true
        val trimForm = opFormControllers["trim"]
        if (trimEnabled && trimForm != null) {
            anyEnabled = true
            val start = trimForm.getString("start", "00:00:00").trim()
            val end = trimForm.getString("end", "").trim()
            val trimObj = JSONObject().put("enabled", true)
            if (start.isNotBlank()) trimObj.put("start", start)
            if (end.isNotBlank()) trimObj.put("end", end)
            operations.put("trim", trimObj)
        }

        val audioOnlyEnabled = opSwitches["audioOnly"]?.isChecked == true
        val audioOnlyForm = opFormControllers["audioOnly"]
        val muteAudio = audioOnlyForm?.getBoolean("muteAudio", false) ?: false
        if (audioOnlyEnabled) {
            anyEnabled = true
            operations.put("audioOnly", JSONObject().put("enabled", !muteAudio))
        }

        // Generic template-driven operations added dynamically via studio-ui.json
        val activeTemplateOp = schema?.operations?.firstOrNull { op ->
            op.commandTemplate.isNotBlank() && opSwitches[op.id]?.isChecked == true
        }
        if (activeTemplateOp != null && !anyEnabled) {
            var renderedCmd = activeTemplateOp.commandTemplate
            val opForm = opFormControllers[activeTemplateOp.id]
            if (opForm != null) {
                for (field in activeTemplateOp.fields) {
                    val v = opForm.values["${activeTemplateOp.id}.${field.key}"]?.toString()
                        ?: field.defaultValue?.toString()
                        ?: ""
                    renderedCmd = renderedCmd.replace("{${field.key}}", v)
                }
            }
            val tplPayload = JSONObject()
                .put("command", renderedCmd)
                .put("filePath", file.path)
            dispatchMediaJob("/api/run-custom", tplPayload)
            return
        }

        if (!anyEnabled) {
            Toast.makeText(context, "Enable at least one operation above.", Toast.LENGTH_SHORT).show()
            return
        }

        val lossless = formatForm?.getBoolean("lossless", false) ?: false
        val tracksArr = JSONArray().apply { selectedAudioTracks.forEach { put(it) } }
        val payload = JSONObject()
            .put("filePath", file.path)
            .put("operations", operations)
            .put("audioTracks", tracksArr)
            .put("hardwareAccel", hwAccel)
            .put("isLosslessCopy", lossless)
            .put("muteAudio", muteAudio)

        dispatchMediaJob("/api/process-direct", payload)
    }

    private fun runCustomCommand() {
        val cmd = customCmdEdit?.text?.toString()?.trim().orEmpty()
        if (cmd.isBlank()) {
            Toast.makeText(context, "Enter an FFmpeg command first.", Toast.LENGTH_SHORT).show()
            return
        }
        val payload = JSONObject().put("command", cmd)
        selectedFile?.let { payload.put("filePath", it.path) }
        dispatchMediaJob("/api/run-custom", payload)
    }

    private fun dispatchMediaJob(endpoint: String, payload: JSONObject) {
        resultContainer?.removeAllViews()
        progressCard?.visibility = View.VISIBLE
        progressBar?.isIndeterminate = true
        txtProgressTitle?.text = "Starting local engine..."
        txtProgressDetail?.text = "Dispatching job..."
        btnRunMedia?.isEnabled = false

        scope.launch {
            try {
                LocalStudioApiClient.ensureServerRunning(context) { msg ->
                    txtProgressTitle?.text = msg
                }
                val res = LocalStudioApiClient.requestJson("POST", endpoint, payload)
                val jobId = res.optString("jobId", "")
                val outPath = res.optString("outputPath", "")
                val name = res.optString("name", "Media Job")
                activeJobId = jobId
                txtProgressTitle?.text = name
                txtProgressDetail?.text = res.optString("commandString", "Running FFmpeg...")
                monitorJobProgress(jobId, outPath)
            } catch (e: Exception) {
                progressCard?.visibility = View.GONE
                btnRunMedia?.isEnabled = true
                Toast.makeText(context, "Media error: ${e.message}", Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun monitorJobProgress(jobId: String, fallbackOutputPath: String) {
        monitorJob?.cancel()
        monitorJob = scope.launch {
            while (true) {
                try {
                    val jobsRes = LocalStudioApiClient.requestJson("GET", "/api/jobs")
                    val arr = jobsRes.optJSONArray("jobs") ?: JSONArray()
                    var matched: JSONObject? = null
                    for (i in 0 until arr.length()) {
                        val j = arr.optJSONObject(i) ?: continue
                        if (j.optString("id") == jobId) {
                            matched = j
                            break
                        }
                    }

                    if (matched != null) {
                        val status = matched.optString("status", "")
                        val pct = matched.optInt("progress", 0).coerceIn(0, 100)
                        val speed = matched.optString("speed", "")
                        val curTime = matched.optString("currentTime", "")
                        val totalTime = matched.optString("totalDuration", "")

                        progressBar?.isIndeterminate = false
                        progressBar?.progress = pct
                        txtProgressDetail?.text = buildString {
                            append("Status: $status ($pct%)")
                            if (curTime.isNotBlank()) append(" • $curTime")
                            if (totalTime.isNotBlank()) append(" / $totalTime")
                            if (speed.isNotBlank()) append(" • $speed")
                        }

                        if (status == "completed") {
                            btnRunMedia?.isEnabled = true
                            progressCard?.visibility = View.GONE
                            val outPath = matched.optString("outputPath", fallbackOutputPath)
                            val outFile = File(outPath)
                            val sizeFmt = if (outFile.exists()) LocalStudioApiClient.formatBytes(outFile.length()) else ""
                            resultContainer?.let { rc ->
                                StudioResultUiHelper.renderOutputCard(
                                    context = context,
                                    scope = scope,
                                    container = rc,
                                    title = "Completed",
                                    summaryLine = "Saved to: $outPath",
                                    outputs = listOf(OutputFileEntry(outFile.name, outPath, sizeFmt))
                                )
                            }
                            break
                        } else if (status == "failed" || status == "error" || status == "cancelled" || status == "interrupted") {
                            btnRunMedia?.isEnabled = true
                            progressCard?.visibility = View.GONE
                            val err = matched.optString("error", "Job $status")
                            Toast.makeText(context, err, Toast.LENGTH_LONG).show()
                            break
                        }
                    }
                } catch (_: Exception) {
                }
                delay(650)
            }
        }
    }

    private fun cancelActiveJob() {
        val jid = activeJobId ?: return
        scope.launch {
            try {
                LocalStudioApiClient.requestJson("POST", "/api/cancel-job", JSONObject().put("jobId", jid))
                Toast.makeText(context, "Cancel requested", Toast.LENGTH_SHORT).show()
            } catch (e: Exception) {
                Toast.makeText(context, "Cancel failed: ${e.message}", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun makeCard(): MaterialCardView = MaterialCardView(context).apply {
        val dp1 = (1 * context.resources.displayMetrics.density).roundToInt()
        val r = (14 * context.resources.displayMetrics.density)
        setCardBackgroundColor(ContextCompat.getColor(context, R.color.bg_card))
        strokeColor = ContextCompat.getColor(context, R.color.stroke_subtle)
        strokeWidth = dp1
        radius = r
    }

    private fun cardLp(): LinearLayout.LayoutParams =
        LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = dp(10)
        }
}
