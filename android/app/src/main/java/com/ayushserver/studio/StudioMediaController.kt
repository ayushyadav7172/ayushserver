package com.ayushserver.studio

import android.content.Context
import android.net.Uri
import android.view.View
import android.view.ViewGroup
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.Spinner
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

    private val selectedAudioTracks = linkedSetOf<String>()
    private val selectedSubtitleTracks = linkedSetOf<String>()
    private var audioTrackSwitches = mutableListOf<MaterialSwitch>()
    private var subtitleTrackSwitches = mutableListOf<MaterialSwitch>()
    private var defaultAudioTrackIndex: String? = null
    private var subtitleMode: String = "keep" // "keep" | "burn"
    private var subtitleBurnIndex: Int = 0

    private val opSwitches = linkedMapOf<String, MaterialSwitch>()
    private val opBodies = linkedMapOf<String, LinearLayout>()
    private val allFieldBindings = linkedMapOf<String, (Any?) -> Unit>()
    private val opFormControllers = linkedMapOf<String, DynamicFormController>()

    private var txtSelectedFile: TextView? = null
    private var txtOutputPathHint: TextView? = null
    private var txtProbeSummary: TextView? = null
    private var txtProbeStatusBadge: TextView? = null

    private var tracksCard: MaterialCardView? = null
    private var audioTracksRow: LinearLayout? = null
    private var defaultAudioSpinner: Spinner? = null
    private var defaultAudioRow: LinearLayout? = null
    private var subtitleCard: MaterialCardView? = null
    private var subtitleTracksRow: LinearLayout? = null
    private var subtitleModeSwitch: MaterialSwitch? = null
    private var subtitleBurnSpinner: Spinner? = null
    private var subtitleBurnRow: LinearLayout? = null

    private var txtConversionSummary: TextView? = null
    private var txtCompatWarnings: TextView? = null

    private var customCmdEdit: TextInputEditText? = null
    private var progressCard: MaterialCardView? = null
    private var txtProgressTitle: TextView? = null
    private var progressBar: ProgressBar? = null
    private var txtProgressDetail: TextView? = null
    private var txtErrorBanner: TextView? = null
    private var resultContainer: LinearLayout? = null
    private var btnRunMedia: MaterialButton? = null
    private var btnCustomRun: MaterialButton? = null
    private var btnCancelJob: MaterialButton? = null
    private var runMediaIdleLabel: String = "Run Media Operations"

    private var lastRenderedResult: StudioResultSnapshot? = null
    private var lastRenderedProbe: JSONObject? = null
    private var lastRenderedFile: StagedLocalFile? = null
    private var lastRenderedProbeSummary: String? = null
    private var collectorStarted: Boolean = false
    private var suppressingTrackEvents: Boolean = false

    private val mediaExts = setOf(
        ".mp4", ".mkv", ".avi", ".mov", ".webm",
        ".mp3", ".wav", ".m4a", ".aac", ".flac", ".ogg", ".opus", ".ts", ".m4v", ".3gp"
    )

    companion object {
        private var monitorJob: Job? = null
    }

    fun bindSchema(mediaSchema: UiMediaStudioSchema) {
        this.schema = mediaSchema
        buildUi()
        ensureCollectorStarted()
        applySnapshot(StudioSessionState.media.value, forceResult = true)
    }

    private fun ensureCollectorStarted() {
        if (collectorStarted) return
        collectorStarted = true
        scope.launch {
            StudioSessionState.media.collect { snap ->
                applySnapshot(snap, forceResult = false)
            }
        }
    }

    fun onPickedUris(uris: List<Uri>) {
        val uri = uris.firstOrNull() ?: return
        txtSelectedFile?.text = "Staging selected file safely..."
        txtProbeSummary?.text = "Reading file stream metadata..."
        StudioSessionState.appScope.launch {
            try {
                val staged = LocalStudioApiClient.stageUriToLocalFile(context, uri)
                setSelectedFile(staged)
            } catch (e: Exception) {
                Toast.makeText(context, "File error: ${e.message}", Toast.LENGTH_LONG).show()
                StudioSessionState.updateMedia {
                    it.copy(errorMessage = "Could not open selected file: ${e.message}")
                }
                applySnapshot(StudioSessionState.media.value, forceResult = false)
            }
        }
    }

    private fun extractProbeMeta(res: JSONObject?): JSONObject {
        if (res == null) return JSONObject()
        return res.optJSONObject("file")?.optJSONObject("metadata")
            ?: res.optJSONObject("metadata")
            ?: res.optJSONObject("meta")
            ?: res
    }

    private fun setSelectedFile(file: StagedLocalFile) {
        monitorJob?.cancel()
        monitorJob = null
        selectedAudioTracks.clear()
        selectedSubtitleTracks.clear()
        defaultAudioTrackIndex = null
        lastRenderedProbe = null
        lastRenderedResult = null
        lastRenderedFile = null
        lastRenderedProbeSummary = null
        StudioSessionState.updateMedia {
            it.copy(
                selectedFile = file,
                isRunning = false,
                activeJobId = null,
                probedMeta = null,
                probeSummary = "Inspecting container & streams with FFprobe...",
                errorMessage = null,
                lastResult = null
            )
        }

        StudioSessionState.appScope.launch {
            try {
                LocalStudioApiClient.ensureServerRunning(context) { msg ->
                    StudioSessionState.updateMedia { it.copy(probeSummary = msg) }
                }
                val res = LocalStudioApiClient.requestJson(
                    "POST",
                    "/api/probe-file",
                    JSONObject().put("filePath", file.path)
                )
                val meta = extractProbeMeta(res)
                if (!meta.has("audioStreams") && !meta.has("video") && !meta.has("duration")) {
                    throw IllegalStateException("FFprobe returned incomplete metadata.")
                }

                val duration = meta.optString("durationFormatted", meta.optString("duration", "?"))
                val fmtName = meta.optString("format", "").substringBefore(",")
                val vObj = meta.optJSONObject("video")
                val resText = if (vObj != null && vObj.optInt("width", 0) > 0) {
                    "${vObj.optInt("width")}x${vObj.optInt("height")}${
                        vObj.optString("fps", "").let { if (it.isNotBlank() && it != "0") " @ ${it}fps" else "" }
                    }"
                } else {
                    ""
                }
                val vCodec = if (vObj != null) {
                    vObj.optString("codec", meta.optString("videoCodec", "")).uppercase()
                } else {
                    meta.optString("videoCodec", "None")
                }
                val aTracks = meta.optJSONArray("audioStreams") ?: JSONArray()
                val sTracks = meta.optJSONArray("subtitleStreams") ?: JSONArray()
                val attachedCount = meta.optInt("attachedPictureCount", 0)

                val summary = buildString {
                    if (fmtName.isNotBlank()) append("${fmtName.uppercase()} • ")
                    append("Duration: $duration")
                    if (resText.isNotBlank()) append(" • $resText")
                    if (vCodec.isNotBlank()) append(" • Video: $vCodec")
                    append(" • Audio: ${aTracks.length()} • Subtitles: ${sTracks.length()}")
                    if (attachedCount > 0) append(" • Cover Art: $attachedCount (excluded)")
                }
                StudioSessionState.updateMedia {
                    it.copy(
                        probedMeta = meta,
                        probeSummary = summary,
                        errorMessage = null
                    )
                }
            } catch (e: Exception) {
                StudioSessionState.updateMedia {
                    it.copy(
                        probedMeta = null,
                        probeSummary = "FFprobe inspection failed: ${e.message}",
                        errorMessage = "Media detection error: ${e.message}"
                    )
                }
            }
        }
    }

    private fun applySnapshot(snap: MediaSessionSnapshot, forceResult: Boolean) {
        val file = snap.selectedFile
        val fileChanged = forceResult || file !== lastRenderedFile
        if (fileChanged) {
            lastRenderedFile = file
            if (file == null) {
                txtSelectedFile?.text = "No media file selected"
                txtOutputPathHint?.visibility = View.GONE
                txtProbeStatusBadge?.visibility = View.GONE
            } else {
                txtSelectedFile?.text = "${file.displayName} (${LocalStudioApiClient.formatBytes(file.sizeBytes)})\n${file.path}"
                val predictedDir = LocalStudioApiClient.predictOutputFolder(context, listOf(file), "media")
                txtOutputPathHint?.text = "Output folder: $predictedDir"
                txtOutputPathHint?.visibility = View.VISIBLE
                txtProbeStatusBadge?.visibility = View.VISIBLE
            }
        }
        if (file != null) {
            val badgeText = if (snap.probedMeta == null && !snap.probeSummary.contains("failed", true)) {
                "Inspecting..."
            } else if (snap.probedMeta != null) {
                "FFprobe Ready"
            } else {
                "Probe Failed"
            }
            if (txtProbeStatusBadge?.text != badgeText) {
                txtProbeStatusBadge?.text = badgeText
            }
        }

        if (lastRenderedProbeSummary != snap.probeSummary) {
            lastRenderedProbeSummary = snap.probeSummary
            txtProbeSummary?.text = snap.probeSummary
        }

        var summaryNeedsRefresh = fileChanged
        if (snap.probedMeta != null && snap.probedMeta !== lastRenderedProbe) {
            lastRenderedProbe = snap.probedMeta
            renderTrackSelectors(snap.probedMeta)
            summaryNeedsRefresh = true
        } else if (snap.probedMeta == null && lastRenderedProbe != null) {
            lastRenderedProbe = null
            audioTracksRow?.removeAllViews()
            subtitleTracksRow?.removeAllViews()
            tracksCard?.visibility = View.GONE
            subtitleCard?.visibility = View.GONE
            summaryNeedsRefresh = true
        }

        if (summaryNeedsRefresh) {
            updateConversionSummary()
        }

        btnRunMedia?.let { btn ->
            if (snap.isRunning) {
                DynamicActionExecutor.setActionPhase(context, btn, ActionButtonPhase.WORKING_GREEN, "Working...")
            } else {
                DynamicActionExecutor.setActionPhase(context, btn, ActionButtonPhase.IDLE, runMediaIdleLabel)
            }
        }
        btnCustomRun?.let { btn ->
            if (snap.isRunning) {
                DynamicActionExecutor.setActionPhase(context, btn, ActionButtonPhase.WORKING_BLUE, "Running...")
            } else {
                DynamicActionExecutor.setActionPhase(context, btn, ActionButtonPhase.IDLE, "Run")
            }
        }
        if (snap.isRunning) {
            progressCard?.visibility = View.VISIBLE
            txtProgressTitle?.text = snap.activeJobTitle
            progressBar?.isIndeterminate = snap.progressIndeterminate
            progressBar?.progress = snap.progressPct
            txtProgressDetail?.text = snap.progressDetail
        } else {
            progressCard?.visibility = View.GONE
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

    private fun formatChannelLabel(ch: Int, layout: String): String = when {
        layout.isNotBlank() && ch > 2 -> "$ch ch ($layout)"
        ch == 1 -> "Mono"
        ch == 2 -> "Stereo"
        ch == 6 -> "5.1"
        ch > 0 -> "${ch}ch"
        else -> ""
    }

    private fun renderTrackSelectors(rawProbe: JSONObject) {
        val meta = extractProbeMeta(rawProbe)
        val aTracks = meta.optJSONArray("audioStreams") ?: JSONArray()
        val sTracks = meta.optJSONArray("subtitleStreams") ?: JSONArray()

        // --- Audio Tracks ---
        val aRow = audioTracksRow
        aRow?.removeAllViews()
        audioTrackSwitches.clear()
        selectedAudioTracks.clear()
        defaultAudioTrackIndex = null

        tracksCard?.visibility = View.VISIBLE
        if (aTracks.length() == 0) {
            defaultAudioRow?.visibility = View.GONE
            aRow?.addView(TextView(context).apply {
                text = "No audio tracks detected in this file."
                textSize = 12f
                setTextColor(ContextCompat.getColor(context, R.color.status_red))
                setPadding(0, dp(4), 0, dp(4))
            })
        } else {
            val defaultChoices = mutableListOf<Pair<String?, String>>()
            defaultChoices.add(null to "First Selected Track")

            for (i in 0 until aTracks.length()) {
                val t = aTracks.optJSONObject(i) ?: continue
                val streamIdx = t.optInt("streamIndex", -1)
                val spec = t.optString("index", "").ifBlank {
                    if (streamIdx >= 0) "0:$streamIdx" else "0:a:$i"
                }
                val lang = t.optString("language", "").ifBlank { "und" }
                val title = t.optString("title", "").trim()
                val codec = t.optString("codec", "audio").uppercase()
                val channels = t.optInt("channels", 0)
                val layout = t.optString("channelLayout", "")
                val chLabel = formatChannelLabel(channels, layout)
                val sRate = t.optString("sampleRate", "")
                val brText = t.optString("bitrate", "")
                val isDef = t.optBoolean("isDefault", i == 0)

                selectedAudioTracks.add(spec)
                if (isDef && defaultAudioTrackIndex == null) {
                    defaultAudioTrackIndex = spec
                }

                val descParts = listOfNotNull(
                    title.takeIf { it.isNotBlank() && !it.equals(lang, true) },
                    codec,
                    lang.uppercase(),
                    chLabel.takeIf { it.isNotBlank() },
                    sRate.takeIf { it.isNotBlank() },
                    brText.takeIf { it.isNotBlank() },
                    if (isDef) "Default" else null
                )
                val labelText = "Track #${i + 1} ($spec) • ${descParts.joinToString(" · ")}"
                defaultChoices.add(spec to "Track #${i + 1} ($spec) — ${lang.uppercase()} $codec")

                val sw = MaterialSwitch(context).apply {
                    text = labelText
                    tag = spec
                    textSize = 12f
                    isChecked = true
                    setOnCheckedChangeListener { _, checked ->
                        if (suppressingTrackEvents) return@setOnCheckedChangeListener
                        if (checked) selectedAudioTracks.add(spec) else selectedAudioTracks.remove(spec)
                        updateConversionSummary()
                    }
                }
                audioTrackSwitches.add(sw)
                aRow?.addView(sw, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            }

            if (aTracks.length() > 1) {
                defaultAudioRow?.visibility = View.VISIBLE
                val spinner = defaultAudioSpinner
                if (spinner != null) {
                    val adapter = ArrayAdapter(context, android.R.layout.simple_spinner_item, defaultChoices.map { it.second }).apply {
                        setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
                    }
                    spinner.adapter = adapter
                    val initPos = defaultChoices.indexOfFirst { it.first == defaultAudioTrackIndex }.takeIf { it >= 0 } ?: 0
                    spinner.setSelection(initPos, false)
                    spinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
                        override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                            defaultAudioTrackIndex = defaultChoices.getOrNull(position)?.first
                            updateConversionSummary()
                        }
                        override fun onNothingSelected(parent: AdapterView<*>?) {}
                    }
                }
            } else {
                defaultAudioRow?.visibility = View.GONE
            }
        }

        // --- Subtitle Tracks ---
        val sRow = subtitleTracksRow
        sRow?.removeAllViews()
        subtitleTrackSwitches.clear()
        selectedSubtitleTracks.clear()

        if (sTracks.length() == 0) {
            subtitleCard?.visibility = View.GONE
        } else {
            subtitleCard?.visibility = View.VISIBLE
            val burnChoices = mutableListOf<Pair<Int, String>>()
            for (i in 0 until sTracks.length()) {
                val t = sTracks.optJSONObject(i) ?: continue
                val streamIdx = t.optInt("streamIndex", -1)
                val spec = t.optString("index", "").ifBlank {
                    if (streamIdx >= 0) "0:$streamIdx" else "0:s:$i"
                }
                val subIdx = t.optInt("subIndex", i)
                val lang = t.optString("language", "").ifBlank { "und" }
                val codec = t.optString("codec", "sub").uppercase()
                val isText = t.optBoolean("isTextBased", true)
                val isDef = t.optBoolean("isDefault", false)
                selectedSubtitleTracks.add(spec)

                val kindTag = if (isText) "Text" else "Bitmap"
                val labelText = "Sub #${i + 1} ($spec) • $codec • ${lang.uppercase()} • $kindTag" +
                    if (isDef) " • Default" else ""
                burnChoices.add(subIdx to "Sub #${i + 1} ($spec) — $codec (${lang.uppercase()})")

                val sw = MaterialSwitch(context).apply {
                    text = labelText
                    tag = spec
                    textSize = 12f
                    isChecked = true
                    setOnCheckedChangeListener { _, checked ->
                        if (suppressingTrackEvents) return@setOnCheckedChangeListener
                        if (checked) selectedSubtitleTracks.add(spec) else selectedSubtitleTracks.remove(spec)
                        updateConversionSummary()
                    }
                }
                subtitleTrackSwitches.add(sw)
                sRow?.addView(sw, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            }

            val bSpin = subtitleBurnSpinner
            if (bSpin != null) {
                val adapter = ArrayAdapter(context, android.R.layout.simple_spinner_item, burnChoices.map { it.second }).apply {
                    setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
                }
                bSpin.adapter = adapter
                bSpin.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
                    override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                        subtitleBurnIndex = burnChoices.getOrNull(position)?.first ?: 0
                        updateConversionSummary()
                    }
                    override fun onNothingSelected(parent: AdapterView<*>?) {}
                }
            }
        }
    }

    private fun dp(v: Int): Int = (v * context.resources.displayMetrics.density).roundToInt()

    private fun buildUi() {
        val s = schema ?: return
        rootContainer.removeAllViews()
        opSwitches.clear()
        opBodies.clear()
        allFieldBindings.clear()
        opFormControllers.clear()
        audioTrackSwitches.clear()
        subtitleTrackSwitches.clear()
        lastRenderedProbe = null
        lastRenderedResult = null
        lastRenderedFile = null
        lastRenderedProbeSummary = null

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

        // File Picker + Probe Card
        val fileCard = makeCard()
        val fileInner = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(14), dp(16), dp(14))
        }
        val fileHeaderRow = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        fileHeaderRow.addView(TextView(context).apply {
            text = s.selectTitle
            textSize = 15f
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            setTextColor(ContextCompat.getColor(context, R.color.text_primary))
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        txtProbeStatusBadge = TextView(context).apply {
            textSize = 11f
            setTextColor(ContextCompat.getColor(context, R.color.accent_text))
            visibility = View.GONE
        }
        fileHeaderRow.addView(txtProbeStatusBadge)
        fileInner.addView(fileHeaderRow)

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
            text = "No media file selected"
            textSize = 12.5f
            setTextColor(ContextCompat.getColor(context, R.color.text_primary))
        }
        fileInner.addView(txtSelectedFile)

        txtOutputPathHint = TextView(context).apply {
            textSize = 11.5f
            setTextColor(ContextCompat.getColor(context, R.color.accent_text))
            setPadding(0, dp(4), 0, 0)
            visibility = View.GONE
        }
        fileInner.addView(txtOutputPathHint)

        txtProbeSummary = TextView(context).apply {
            text = "Pick a media file to inspect streams and duration."
            textSize = 11.5f
            setTextColor(ContextCompat.getColor(context, R.color.text_secondary))
            setPadding(0, dp(4), 0, 0)
        }
        fileInner.addView(txtProbeSummary)
        fileCard.addView(fileInner)
        rootContainer.addView(fileCard, cardLp())

        // Audio Tracks Management Card
        tracksCard = makeCard().apply { visibility = View.GONE }
        val aCardInner = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(12), dp(16), dp(12))
        }
        val aHdr = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        aHdr.addView(TextView(context).apply {
            text = "Audio Tracks"
            textSize = 14f
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            setTextColor(ContextCompat.getColor(context, R.color.text_primary))
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        aHdr.addView(MaterialButton(context, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
            text = "Select All"
            textSize = 11f
            setOnClickListener { setAllSwitches(audioTrackSwitches, selectedAudioTracks, true) }
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(32)).apply { marginEnd = dp(6) })
        aHdr.addView(MaterialButton(context, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
            text = "Clear"
            textSize = 11f
            setOnClickListener { setAllSwitches(audioTrackSwitches, selectedAudioTracks, false) }
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(32)))
        aCardInner.addView(aHdr)

        audioTracksRow = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(6), 0, 0)
        }
        aCardInner.addView(audioTracksRow)

        defaultAudioRow = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(8), 0, 0)
            visibility = View.GONE
        }
        defaultAudioRow?.addView(TextView(context).apply {
            text = "Default / Primary Audio Track"
            textSize = 12f
            setTextColor(ContextCompat.getColor(context, R.color.text_secondary))
        })
        defaultAudioSpinner = Spinner(context).apply {
            background = ContextCompat.getDrawable(context, R.drawable.bg_surface_rounded)
            setPopupBackgroundResource(R.color.bg_secondary)
        }
        defaultAudioRow?.addView(defaultAudioSpinner)
        aCardInner.addView(defaultAudioRow)
        tracksCard?.addView(aCardInner)
        rootContainer.addView(tracksCard, cardLp())

        // Subtitles Card
        subtitleCard = makeCard().apply { visibility = View.GONE }
        val sCardInner = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(12), dp(16), dp(12))
        }
        val sHdr = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        sHdr.addView(TextView(context).apply {
            text = "Subtitle Tracks"
            textSize = 14f
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            setTextColor(ContextCompat.getColor(context, R.color.text_primary))
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        sHdr.addView(MaterialButton(context, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
            text = "Select All"
            textSize = 11f
            setOnClickListener { setAllSwitches(subtitleTrackSwitches, selectedSubtitleTracks, true) }
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(32)).apply { marginEnd = dp(6) })
        sHdr.addView(MaterialButton(context, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
            text = "Clear"
            textSize = 11f
            setOnClickListener { setAllSwitches(subtitleTrackSwitches, selectedSubtitleTracks, false) }
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(32)))
        sCardInner.addView(sHdr)

        subtitleTracksRow = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(6), 0, 0)
        }
        sCardInner.addView(subtitleTracksRow)

        subtitleModeSwitch = MaterialSwitch(context).apply {
            text = "Burn subtitles into video (re-encodes video)"
            textSize = 12.5f
            isChecked = false
            setOnCheckedChangeListener { _, checked ->
                subtitleMode = if (checked) "burn" else "keep"
                subtitleBurnRow?.visibility = if (checked) View.VISIBLE else View.GONE
                updateConversionSummary()
            }
        }
        sCardInner.addView(subtitleModeSwitch)

        subtitleBurnRow = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
        }
        subtitleBurnSpinner = Spinner(context).apply {
            background = ContextCompat.getDrawable(context, R.drawable.bg_surface_rounded)
            setPopupBackgroundResource(R.color.bg_secondary)
        }
        subtitleBurnRow?.addView(subtitleBurnSpinner)
        sCardInner.addView(subtitleBurnRow)
        subtitleCard?.addView(sCardInner)
        rootContainer.addView(subtitleCard, cardLp())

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
                        updateConversionSummary()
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

        // Dynamic Operations (Format/Output, Video Settings, Independent Audio Settings, Trim, Audio-Only)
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
                updateConversionSummary()
            }
            allFieldBindings["${op.id}.enabled"] = { v ->
                val b = (v as? Boolean) ?: v.toString().equals("true", true)
                sw.isChecked = b
                body.visibility = if (b) View.VISIBLE else View.GONE
            }

            val opForm = DynamicFormController(context, prefix = op.id) {
                updateConversionSummary()
            }
            opForm.renderFields(body, op.fields, allFieldBindings)
            opFormControllers[op.id] = opForm

            opInner.addView(body)
            opCard.addView(opInner)
            rootContainer.addView(opCard, cardLp())
        }

        // Live Conversion Summary Card
        val summaryCard = makeCard()
        val summaryInner = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(12), dp(16), dp(12))
        }
        summaryInner.addView(TextView(context).apply {
            text = "Conversion Summary (Effective Settings)"
            textSize = 14f
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            setTextColor(ContextCompat.getColor(context, R.color.text_primary))
        })
        txtConversionSummary = TextView(context).apply {
            text = "Select a media file to preview conversion plan."
            textSize = 12f
            setTextColor(ContextCompat.getColor(context, R.color.text_secondary))
            setPadding(0, dp(6), 0, 0)
        }
        summaryInner.addView(txtConversionSummary)
        txtCompatWarnings = TextView(context).apply {
            textSize = 11.5f
            setTextColor(ContextCompat.getColor(context, R.color.accent_text))
            setPadding(0, dp(6), 0, 0)
            visibility = View.GONE
        }
        summaryInner.addView(txtCompatWarnings)
        summaryCard.addView(summaryInner)
        rootContainer.addView(summaryCard, cardLp())

        // Run Operations Button
        runMediaIdleLabel = s.runLabel.ifBlank { "Run Media Operations" }
        btnRunMedia = DynamicActionExecutor.createStyledButton(
            context,
            UiButtonSpec(label = runMediaIdleLabel, style = "action_red")
        ).apply {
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
        val customHdr = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.CENTER_VERTICAL
        }
        customHdr.addView(TextView(context).apply {
            text = s.customCommandTitle
            textSize = 14f
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            setTextColor(ContextCompat.getColor(context, R.color.text_primary))
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(8) }
        })
        btnCustomRun = DynamicActionExecutor.createCompactActionButton(context, "Run").apply {
            setOnClickListener { runCustomCommand() }
        }
        customHdr.addView(btnCustomRun)
        customInner.addView(customHdr)
        if (s.customCommands.isNotEmpty()) {
            val tplScroll = HorizontalScrollView(context).apply {
                isHorizontalScrollBarEnabled = false
                setPadding(0, dp(8), 0, dp(4))
            }
            val tplRow = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
            for (tpl in s.customCommands) {
                val btn = DynamicActionExecutor.createStyledButton(
                    context,
                    UiButtonSpec(label = tpl.label, style = "outlined")
                ).apply {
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

        txtErrorBanner = TextView(context).apply {
            textSize = 12.5f
            setTextColor(ContextCompat.getColor(context, R.color.status_red))
            background = ContextCompat.getDrawable(context, R.drawable.bg_surface_rounded)
            setPadding(dp(12), dp(10), dp(12), dp(10))
            visibility = View.GONE
        }
        rootContainer.addView(txtErrorBanner, cardLp())

        // Result container
        resultContainer = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        rootContainer.addView(resultContainer)
    }

    private fun setAllSwitches(
        switches: List<MaterialSwitch>,
        targetSet: MutableSet<String>,
        checked: Boolean
    ) {
        suppressingTrackEvents = true
        try {
            if (!checked) targetSet.clear()
            for (sw in switches) {
                sw.isChecked = checked
                val spec = sw.tag as? String
                if (checked && !spec.isNullOrBlank()) {
                    targetSet.add(spec)
                }
            }
        } finally {
            suppressingTrackEvents = false
        }
        updateConversionSummary()
    }

    private fun applyQuickPreset(preset: UiMediaQuickPreset) {
        for ((fullKey, value) in preset.values) {
            val parts = fullKey.split(".", limit = 2)
            if (parts.size == 2 && opFormControllers.containsKey(parts[0]) && parts[1] != "enabled") {
                opFormControllers[parts[0]]?.setValue(parts[1], value)
            } else {
                allFieldBindings[fullKey]?.invoke(value)
            }
        }
        updateConversionSummary()
    }

    private fun buildOperationsPayload(file: StagedLocalFile): Pair<JSONObject, Boolean>? {
        val operations = JSONObject()
        var anyEnabled = false

        val formatEnabled = opSwitches["format"]?.isChecked == true
        val formatForm = opFormControllers["format"]
        val targetFmt = if (formatEnabled && formatForm != null) {
            formatForm.getString("format", "mp4").lowercase()
        } else {
            file.displayName.substringAfterLast('.', "mp4").lowercase().ifBlank { "mp4" }
        }
        val browserCompat = formatForm?.getBoolean("browserCompatible", true) ?: true
        val lossless = formatForm?.getBoolean("lossless", false) ?: false

        if (formatEnabled && formatForm != null) {
            anyEnabled = true
            operations.put(
                "format",
                JSONObject()
                    .put("enabled", true)
                    .put("format", targetFmt)
                    .put("lossless", lossless)
            )
        }

        val resizeEnabled = opSwitches["resize"]?.isChecked == true
        val resizeForm = opFormControllers["resize"]
        var hwAccel = false
        if (resizeEnabled && resizeForm != null) {
            anyEnabled = true
            val vCodec = resizeForm.getString("videoCodec", "auto")
            val qPreset = resizeForm.getString("qualityPreset", "custom")
            val resPreset = resizeForm.getString("resolution", "original")
            val w = resizeForm.getString("width", "").toIntOrNull()
            val h = resizeForm.getString("height", "").toIntOrNull()
            val fps = resizeForm.getString("fps", "original")
            val pixFmt = resizeForm.getString("pixelFormat", "auto")
            val brMode = resizeForm.getString("videoBitrateMode", "auto")
            val brCustom = resizeForm.getString("videoBitrateCustom", "").trim()
            val crf = resizeForm.getFloat("crf", 23f).roundToInt()
            hwAccel = resizeForm.getBoolean("hardwareAccel", false)

            val resizeObj = JSONObject()
                .put("enabled", true)
                .put("crf", crf)
                .put("hwBitrate", resizeForm.getString("hwBitrate", "2M"))
            if (resPreset != "original" && resPreset != "custom") resizeObj.put("preset", resPreset)
            if (w != null && w > 0) resizeObj.put("width", w)
            if (h != null && h > 0) resizeObj.put("height", h)
            operations.put("resize", resizeObj)

            val videoObj = JSONObject()
                .put("enabled", true)
                .put("codec", vCodec)
                .put("qualityPreset", qPreset)
                .put("resolution", resPreset)
                .put("fps", fps)
                .put("pixelFormat", pixFmt)
                .put("hwAccel", hwAccel)
            if (qPreset == "custom") videoObj.put("crf", crf)
            if (brMode == "custom" && brCustom.isNotBlank()) videoObj.put("bitrate", brCustom) else videoObj.put("bitrate", "auto")
            if (w != null && w > 0) videoObj.put("width", w)
            if (h != null && h > 0) videoObj.put("height", h)
            operations.put("video", videoObj)
        }

        val audioEnabled = opSwitches["audio"]?.isChecked == true
        val audioForm = opFormControllers["audio"]
        val audioOnlyEnabled = opSwitches["audioOnly"]?.isChecked == true
        val audioOnlyForm = opFormControllers["audioOnly"]
        val muteAudioSwitch = audioOnlyForm?.getBoolean("muteAudio", false) ?: false
        val isAudioCodecMute = audioEnabled && audioForm?.getString("codec", "auto") == "mute"
        val muteAudio = muteAudioSwitch || isAudioCodecMute || (audioTrackSwitches.isNotEmpty() && selectedAudioTracks.isEmpty())

        val keepMultiMp4 = audioForm?.getBoolean("keepMultipleTracksInMp4", false) ?: false
        val preserveMeta = audioForm?.getBoolean("preserveMetadata", true) ?: true

        operations.put(
            "output",
            JSONObject()
                .put("format", targetFmt)
                .put("browserCompatible", browserCompat)
                .put("faststart", targetFmt in setOf("mp4", "mov", "m4a"))
                .put("preserveMetadata", preserveMeta)
                .put("singleDefaultAudioOnly", targetFmt == "mp4" && browserCompat && !keepMultiMp4)
        )

        if (audioEnabled && audioForm != null) {
            anyEnabled = true
            val aCodec = audioForm.getString("codec", "auto")
            val aPreset = audioForm.getString("qualityPreset", "high")
            val aBrRaw = audioForm.getString("bitrate", "auto")
            val aBitrate = if (aBrRaw == "custom") {
                audioForm.getString("bitrateCustom", "192k").ifBlank { "192k" }
            } else {
                aBrRaw
            }
            val aSampleRate = audioForm.getString("sampleRate", "original")
            val aChannels = audioForm.getString("channels", "original")
            val aVolRaw = audioForm.getString("volume", "1.0")
            val aVol = if (aVolRaw == "custom") {
                val pct = audioForm.getString("volumeCustom", "100").toFloatOrNull()?.coerceIn(10f, 400f) ?: 100f
                String.format("%.2f", pct / 100f)
            } else {
                aVolRaw
            }

            val audioObj = JSONObject()
                .put("enabled", true)
                .put("codec", aCodec)
                .put("qualityPreset", aPreset)
                .put("bitrate", aBitrate)
                .put("sampleRate", aSampleRate)
                .put("channels", aChannels)
                .put("volume", aVol)
                .put("preserveMetadata", preserveMeta)
                .put("singleDefaultTrackOnly", targetFmt == "mp4" && browserCompat && !keepMultiMp4)
            if (!defaultAudioTrackIndex.isNullOrBlank()) {
                audioObj.put("defaultTrack", defaultAudioTrackIndex)
            }
            operations.put("audio", audioObj)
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

        val audioContainer = targetFmt in setOf("mp3", "m4a", "aac", "flac", "wav", "opus", "ogg")
        if (audioOnlyEnabled || audioContainer) {
            anyEnabled = true
            operations.put("audioOnly", JSONObject().put("enabled", !muteAudioSwitch))
        }

        if (!anyEnabled) return null

        val tracksArr = JSONArray().apply { selectedAudioTracks.forEach { put(it) } }
        val subArr = JSONArray().apply { selectedSubtitleTracks.forEach { put(it) } }
        val subCfg = JSONObject()
            .put("mode", subtitleMode)
            .put("tracks", subArr)
            .put("burnIndex", subtitleBurnIndex)

        val payload = JSONObject()
            .put("filePath", file.path)
            .put("operations", operations)
            .put("audioTracks", tracksArr)
            .put("subtitleConfig", subCfg)
            .put("hardwareAccel", hwAccel)
            .put("isLosslessCopy", lossless)
            .put("muteAudio", muteAudio)

        return payload to hwAccel
    }

    private fun updateConversionSummary() {
        val summaryView = txtConversionSummary ?: return
        val warnView = txtCompatWarnings ?: return
        val snap = StudioSessionState.media.value
        val file = snap.selectedFile
        if (file == null) {
            summaryView.text = "Select a media file to inspect input/output conversion summary."
            warnView.visibility = View.GONE
            return
        }

        val meta = snap.probedMeta
        val built = buildOperationsPayload(file)?.first
        val ops = built?.optJSONObject("operations")
        val outObj = ops?.optJSONObject("output")
        val vidObj = ops?.optJSONObject("video")
        val audObj = ops?.optJSONObject("audio")
        val targetFmt = outObj?.optString("format", "mp4")?.uppercase() ?: "MP4"
        val browserCompat = outObj?.optBoolean("browserCompatible", true) ?: true

        val vMeta = meta?.optJSONObject("video")
        val aArr = meta?.optJSONArray("audioStreams") ?: JSONArray()
        val sArr = meta?.optJSONArray("subtitleStreams") ?: JSONArray()

        val inVideo = if (vMeta != null) {
            "${vMeta.optString("codec", "").uppercase()} (${vMeta.optInt("width")}x${vMeta.optInt("height")})"
        } else {
            "None"
        }
        val a0 = aArr.optJSONObject(0)
        val inAudio = if (a0 != null) {
            "${a0.optString("codec", "").uppercase()} (${a0.optInt("channels", 2)}ch, ${a0.optString("sampleRate", "?")})"
        } else {
            "None (0 tracks)"
        }

        val vSummary = when {
            ops?.optJSONObject("audioOnly")?.optBoolean("enabled", false) == true -> "Audio-only (-vn)"
            vidObj != null -> "${vidObj.optString("codec", "auto").uppercase()} • ${vidObj.optString("resolution", "original")} • ${vidObj.optString("pixelFormat", "auto")} • ${if (vidObj.optString("bitrate", "auto") != "auto") vidObj.optString("bitrate") else "CRF ${vidObj.optInt("crf", 23)}"}"
            built?.optBoolean("isLosslessCopy", false) == true -> "Smart Copy / Auto"
            else -> "H.264 (yuv420p)"
        }
        val volRaw = audObj?.optString("volume", "1.0")?.toFloatOrNull() ?: 1.0f
        val volLabel = "${(volRaw * 100).roundToInt()}%"
        val aSummary = if (built?.optBoolean("muteAudio", false) == true || aArr.length() == 0) {
            "Muted / No Audio"
        } else if (audObj != null) {
            "${audObj.optString("codec", "auto").uppercase()} • ${audObj.optString("bitrate", "auto")} • ${audObj.optString("sampleRate", "original")} • ${audObj.optString("channels", "original")}"
        } else {
            "AAC-LC Auto"
        }

        summaryView.text = buildString {
            appendLine("Input: ${file.displayName} (${LocalStudioApiClient.formatBytes(file.sizeBytes)}, ${meta?.optString("durationFormatted", "?") ?: "?"})")
            appendLine("Detected: Video=$inVideo | Audio=$inAudio | Tracks: ${aArr.length()}A / ${sArr.length()}S")
            appendLine("Output Container: $targetFmt${if (targetFmt == "MP4") " (+faststart)" else ""}")
            appendLine("Output Video: $vSummary")
            appendLine("Output Audio: $aSummary • Volume: $volLabel")
            append("Selected: ${selectedAudioTracks.size} Audio (${defaultAudioTrackIndex ?: "first"}) / ${selectedSubtitleTracks.size} Subtitle")
        }

        val warnings = mutableListOf<String>()
        var hasMultich = false
        val inAudioCodecs = mutableListOf<String>()
        for (i in 0 until aArr.length()) {
            val st = aArr.optJSONObject(i) ?: continue
            val c = st.optString("codec", "").lowercase()
            if (c.isNotBlank()) inAudioCodecs.add(c)
            if (st.optInt("channels", 2) > 2) hasMultich = true
        }
        if (targetFmt == "MP4" && browserCompat && inAudioCodecs.any { it !in setOf("aac", "mp3") }) {
            warnings.add("⚠️ Incompatible source audio (${inAudioCodecs.joinToString(", ").uppercase()}) will auto-transcode to AAC-LC for browser MP4.")
        }
        if (targetFmt == "MP4" && browserCompat && hasMultich && (audObj?.optString("channels", "original") == "original")) {
            warnings.add("⚠️ 5.1/multichannel source audio will auto-downmix to Stereo AAC-LC 48kHz for browser playback.")
        }
        if (targetFmt == "MP4" && browserCompat && selectedAudioTracks.size > 1) {
            val keepMulti = audObj?.optBoolean("singleDefaultTrackOnly", true) == false
            warnings.add(
                if (keepMulti) "⚠️ MP4 includes ${selectedAudioTracks.size} audio tracks; some browsers play only the default track."
                else "ℹ️ Browser Safe MP4 keeps primary/default audio track (${defaultAudioTrackIndex ?: selectedAudioTracks.firstOrNull()}) out of ${selectedAudioTracks.size}."
            )
        }
        if (meta != null && aArr.length() == 0) {
            warnings.add("⚠️ Input has no audio track; output will contain no sound.")
        }
        val picCount = meta?.optInt("attachedPictureCount", 0) ?: 0
        if (picCount > 0 && ops?.optJSONObject("audioOnly")?.optBoolean("enabled", false) != true) {
            warnings.add("ℹ️ Detected $picCount cover picture stream(s) — excluded from video stream (-map 0:V:0?).")
        }

        if (warnings.isEmpty()) {
            warnView.visibility = View.GONE
        } else {
            warnView.text = warnings.joinToString("\n")
            warnView.visibility = View.VISIBLE
        }
    }

    private fun runMultiOp() {
        val file = StudioSessionState.media.value.selectedFile
        if (file == null) {
            Toast.makeText(context, "Select a video or audio file first.", Toast.LENGTH_SHORT).show()
            return
        }

        val activeTemplateOp = schema?.operations?.firstOrNull { op ->
            op.commandTemplate.isNotBlank() && opSwitches[op.id]?.isChecked == true
        }
        if (activeTemplateOp != null) {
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

        val built = buildOperationsPayload(file)
        if (built == null) {
            Toast.makeText(context, "Enable at least one operation above.", Toast.LENGTH_SHORT).show()
            return
        }

        dispatchMediaJob("/api/process-direct", built.first)
    }

    private fun runCustomCommand() {
        val cmd = customCmdEdit?.text?.toString()?.trim().orEmpty()
        if (cmd.isBlank()) {
            Toast.makeText(context, "Enter an FFmpeg command first.", Toast.LENGTH_SHORT).show()
            return
        }
        val payload = JSONObject().put("command", cmd)
        StudioSessionState.media.value.selectedFile?.let { payload.put("filePath", it.path) }
        dispatchMediaJob("/api/run-custom", payload)
    }

    private fun dispatchMediaJob(endpoint: String, payload: JSONObject) {
        if (StudioSessionState.media.value.isRunning) {
            Toast.makeText(context, "A media job is already running. Cancel or wait for completion.", Toast.LENGTH_SHORT).show()
            return
        }
        StudioSessionState.updateMedia {
            it.copy(
                isRunning = true,
                activeJobTitle = "Starting local engine...",
                progressIndeterminate = true,
                progressPct = 0,
                progressDetail = "Dispatching job...",
                errorMessage = null,
                lastResult = null
            )
        }

        StudioSessionState.appScope.launch {
            try {
                LocalStudioApiClient.ensureServerRunning(context) { msg ->
                    StudioSessionState.updateMedia { it.copy(activeJobTitle = msg) }
                }
                val res = LocalStudioApiClient.requestJson("POST", endpoint, payload)
                val jobId = res.optString("jobId", "")
                val outPath = res.optString("outputPath", "")
                val name = res.optString("name", "Media Job")
                val cmdStr = res.optString("commandString", "Running FFmpeg...")
                StudioSessionState.updateMedia {
                    it.copy(
                        activeJobId = jobId,
                        activeJobTitle = name,
                        progressDetail = cmdStr
                    )
                }
                monitorJobProgress(jobId, outPath)
            } catch (e: Exception) {
                StudioSessionState.updateMedia {
                    it.copy(
                        isRunning = false,
                        errorMessage = "Media error: ${e.message}"
                    )
                }
            }
        }
    }

    private fun monitorJobProgress(jobId: String, fallbackOutputPath: String) {
        monitorJob?.cancel()
        monitorJob = StudioSessionState.appScope.launch {
            var consecutiveErrors = 0
            while (true) {
                try {
                    val jobsRes = LocalStudioApiClient.requestJson("GET", "/api/jobs")
                    consecutiveErrors = 0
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

                        val detail = buildString {
                            append("Status: $status ($pct%)")
                            if (curTime.isNotBlank()) append(" • $curTime")
                            if (totalTime.isNotBlank()) append(" / $totalTime")
                            if (speed.isNotBlank()) append(" • $speed")
                        }
                        StudioSessionState.updateMedia {
                            it.copy(
                                progressIndeterminate = false,
                                progressPct = pct,
                                progressDetail = detail
                            )
                        }

                        if (status == "completed") {
                            val outObj = matched.optJSONObject("outputFile")
                            val outPath = outObj?.optString("path")?.ifBlank { fallbackOutputPath } ?: fallbackOutputPath
                            val outFile = File(outPath)
                            val sizeFmt = if (outFile.exists()) LocalStudioApiClient.formatBytes(outFile.length()) else ""
                            val ver = outObj?.optJSONObject("verification")
                            val warnArr = outObj?.optJSONArray("warnings")
                            val verLine = if (ver != null) {
                                buildString {
                                    if (ver.optBoolean("hasVideo", false)) {
                                        append("Video: ${ver.optString("videoCodec", "").uppercase()}")
                                        ver.optString("pixelFormat", "").takeIf { it.isNotBlank() }?.let { append(" ($it)") }
                                    }
                                    if (ver.optBoolean("hasAudio", false)) {
                                        if (isNotEmpty()) append(" • ")
                                        append("Audio: ${ver.optString("audioCodec", "").uppercase()} (${ver.optInt("channels", 2)}ch ${ver.optInt("sampleRate", 0)}Hz)")
                                    } else {
                                        if (isNotEmpty()) append(" • ")
                                        append("No Audio")
                                    }
                                    append(if (ver.optBoolean("browserPlayable", false)) " • ✅ Browser Playable" else "")
                                }
                            } else {
                                ""
                            }

                            val warnList = mutableListOf<String>()
                            if (warnArr != null) {
                                for (k in 0 until warnArr.length()) {
                                    warnArr.optString(k).takeIf { it.isNotBlank() }?.let { warnList.add(it) }
                                }
                            }
                            val verValid = ver?.optBoolean("valid", true) ?: true
                            val titleText = if (verValid) "Completed (FFprobe Verified)" else "Completed with Stream Warnings"
                            val extra = listOfNotNull(verLine.takeIf { it.isNotBlank() }, warnList.joinToString("\n").takeIf { it.isNotBlank() }).joinToString("\n")
                            val snapshot = StudioResultSnapshot(
                                title = titleText,
                                summaryLine = "Saved to: $outPath",
                                outputs = listOf(OutputFileEntry(outFile.name, outPath, sizeFmt, extra))
                            )
                            StudioSessionState.updateMedia {
                                it.copy(
                                    isRunning = false,
                                    activeJobId = null,
                                    errorMessage = if (!verValid && warnList.isNotEmpty()) warnList.joinToString(" | ") else null,
                                    lastResult = snapshot
                                )
                            }
                            break
                        } else if (status == "failed" || status == "error" || status == "cancelled" || status == "interrupted") {
                            var err = matched.optString("error", "Job $status")
                            try {
                                val logRes = LocalStudioApiClient.requestJson("GET", "/api/jobs/$jobId/logs")
                                val rawLogs = logRes.optString("stderr", logRes.optString("logs", "")).trim()
                                val tail = rawLogs.lines().map { it.trim() }.filter { it.isNotBlank() }.takeLast(4).joinToString("\n")
                                if (tail.isNotBlank() && !err.contains(tail.take(40))) {
                                    err = "$err\n\nFFmpeg log tail:\n$tail"
                                }
                            } catch (_: Exception) {}
                            StudioSessionState.updateMedia {
                                it.copy(
                                    isRunning = false,
                                    activeJobId = null,
                                    errorMessage = err
                                )
                            }
                            break
                        }
                    }
                } catch (_: Exception) {
                    consecutiveErrors++
                    val srvStatus = ServerStateBus.state.value.status
                    if (consecutiveErrors >= 25 || (consecutiveErrors >= 3 && (srvStatus == ServerStatus.STOPPED || srvStatus == ServerStatus.ERROR))) {
                        StudioSessionState.updateMedia {
                            it.copy(
                                isRunning = false,
                                activeJobId = null,
                                errorMessage = "Lost connection to local processing engine while monitoring job."
                            )
                        }
                        break
                    }
                }
                delay(650)
            }
        }
    }

    private fun cancelActiveJob() {
        val jid = StudioSessionState.media.value.activeJobId ?: return
        StudioSessionState.appScope.launch {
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
