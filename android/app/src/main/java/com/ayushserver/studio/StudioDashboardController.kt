package com.ayushserver.studio

import android.content.Context
import android.content.Intent
import android.graphics.Typeface
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.ContextCompat
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.roundToInt

class StudioDashboardController(
    private val context: Context,
    private val scope: CoroutineScope,
    private val rootContainer: ViewGroup,
    private val host: DynamicHostCallbacks
) {
    private var schema: UiDashboardSchema? = null
    private var cardCornerRadiusDp: Float = 14f

    private var txtQueueInfo: TextView? = null
    private var txtJobsList: TextView? = null
    private var txtCleanupInfo: TextView? = null
    private var txtBackupsInfo: TextView? = null
    private var txtSimpleServerInfo: TextView? = null
    private var txtToolsInfo: TextView? = null
    private var isRefreshing: Boolean = false
    private var lastRefreshedAtMs: Long = 0L

    fun bindSchema(dashSchema: UiDashboardSchema, cardRadiusDp: Float = 14f) {
        this.schema = dashSchema
        this.cardCornerRadiusDp = cardRadiusDp
        buildUi()
    }

    fun refreshData(force: Boolean = false) {
        val st = ServerStateBus.state.value
        if (st.status != ServerStatus.RUNNING) {
            txtQueueInfo?.text = "Server is stopped. Start server or tap Refresh to start & load live metrics."
            return
        }
        val now = System.currentTimeMillis()
        if (isRefreshing || (!force && now - lastRefreshedAtMs < 3_000L)) {
            return
        }
        scope.launch {
            refreshDataNow()
        }
    }

    private suspend fun refreshDataNow() {
        if (isRefreshing) return
        isRefreshing = true
        try {
            coroutineScope {
                val qDef = async { runCatching { LocalStudioApiClient.requestJson("GET", "/api/queue/status") } }
                val jDef = async { runCatching { LocalStudioApiClient.requestJson("GET", "/api/jobs") } }
                val cDef = async { runCatching { LocalStudioApiClient.requestJson("GET", "/api/cleanup/stats") } }
                val bDef = async { runCatching { LocalStudioApiClient.requestJson("GET", "/api/backup/list") } }
                val sDef = async { runCatching { LocalStudioApiClient.requestJson("GET", "/api/simpleserver-status") } }
                val tDef = async { runCatching { LocalStudioApiClient.requestJson("GET", "/api/system/tools-info") } }

                qDef.await().fold(
                    onSuccess = { queue ->
                        txtQueueInfo?.text = "Active: ${queue.optInt("activeCount", 0)}/${queue.optInt("concurrency", 1)} • Queued: ${queue.optInt("queuedCount", 0)}"
                    },
                    onFailure = { e ->
                        txtQueueInfo?.text = "Queue unavailable: ${e.message}"
                    }
                )

                jDef.await().onSuccess { jobsRes ->
                    val arr = jobsRes.optJSONArray("jobs") ?: JSONArray()
                    if (arr.length() == 0) {
                        txtJobsList?.text = "No jobs recorded yet."
                    } else {
                        val lines = mutableListOf<String>()
                        for (i in 0 until minOf(8, arr.length())) {
                            val j = arr.optJSONObject(i) ?: continue
                            lines.add("• ${j.optString("name")} — ${j.optString("status")} (${j.optInt("progress", 0)}%)")
                        }
                        txtJobsList?.text = lines.joinToString("\n")
                    }
                }

                cDef.await().onSuccess { cl ->
                    val stats = cl.optJSONObject("stats") ?: cl
                    txtCleanupInfo?.text = "Tracked temp files: ${stats.optInt("fileCount", 0)} • Used: ${stats.optString("totalSizeFormatted", "0 B")}"
                }

                bDef.await().onSuccess { bk ->
                    val list = bk.optJSONArray("backups") ?: JSONArray()
                    txtBackupsInfo?.text = "SQLite backups stored: ${list.length()}"
                }

                sDef.await().onSuccess { shttp ->
                    val running = shttp.optBoolean("online", shttp.optBoolean("running", false))
                    val port = shttp.optInt("port", 5000)
                    txtSimpleServerInfo?.text = if (running) "Running on port $port" else "Stopped (port $port)"
                }

                tDef.await().onSuccess { caps ->
                    val tools = caps.optJSONObject("tools") ?: caps
                    txtToolsInfo?.text = "Node: ${caps.optString("nodeVersion", "ready")} • Engines: ${tools.toString().take(160)}"
                }
            }
            lastRefreshedAtMs = System.currentTimeMillis()
        } finally {
            isRefreshing = false
        }
    }

    private fun dp(v: Int): Int = (v * context.resources.displayMetrics.density).roundToInt()

    private fun buildUi() {
        val s = schema ?: return
        rootContainer.removeAllViews()
        txtQueueInfo = null
        txtJobsList = null
        txtCleanupInfo = null
        txtBackupsInfo = null
        txtSimpleServerInfo = null
        txtToolsInfo = null

        rootContainer.addView(TextView(context).apply {
            text = s.title
            textSize = 20f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(ContextCompat.getColor(context, R.color.text_primary))
        })
        rootContainer.addView(TextView(context).apply {
            text = s.subtitle
            textSize = 12.5f
            setTextColor(ContextCompat.getColor(context, R.color.text_secondary))
            setPadding(0, dp(4), 0, dp(10))
        })

        if (s.showRefreshButton || s.showSyncButton) {
            val topRow = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
            if (s.showRefreshButton) {
                val btnRefresh = DynamicActionExecutor.createStyledButton(
                    context,
                    UiButtonSpec(label = "Refresh Metrics", style = "primary")
                ).apply {
                    setOnClickListener {
                        scope.launch {
                            try {
                                LocalStudioApiClient.ensureServerRunning(context)
                                refreshData()
                            } catch (e: Exception) {
                                Toast.makeText(context, e.message, Toast.LENGTH_LONG).show()
                            }
                        }
                    }
                }
                topRow.addView(
                    btnRefresh,
                    LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                        if (s.showSyncButton) marginEnd = dp(8)
                    }
                )
            }
            if (s.showSyncButton) {
                val btnSync = DynamicActionExecutor.createStyledButton(
                    context,
                    UiButtonSpec(label = "Sync UI (GitHub)", style = "tonal", action = "sync_github")
                ).apply {
                    setOnClickListener { host.onSyncRequested() }
                }
                topRow.addView(btnSync, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            }
            rootContainer.addView(topRow)
        }

        val blocks = s.blocks.filter { it.visible }
        for (block in blocks) {
            when (block.type) {
                "jobs" -> {
                    val card = makeCard()
                    val inner = makeInner()
                    val (hdr, btnClear) = makeInlineActionHeader(block.title.ifBlank { "Queue & Recent Jobs" }, "Clear")
                    btnClear.setOnClickListener {
                        scope.launch {
                            DynamicActionExecutor.setActionPhase(context, btnClear, ActionButtonPhase.WORKING_BLUE, "Clearing...")
                            try {
                                LocalStudioApiClient.ensureServerRunning(context)
                                LocalStudioApiClient.requestJson("DELETE", "/api/jobs")
                                refreshDataNow()
                                Toast.makeText(context, "Job history cleared", Toast.LENGTH_SHORT).show()
                            } catch (e: Exception) {
                                Toast.makeText(context, e.message, Toast.LENGTH_SHORT).show()
                            } finally {
                                DynamicActionExecutor.setActionPhase(context, btnClear, ActionButtonPhase.IDLE, "Clear")
                            }
                        }
                    }
                    inner.addView(hdr)
                    txtQueueInfo = makeBody("Tap Refresh Metrics to inspect queue.")
                    txtJobsList = makeBody("")
                    inner.addView(txtQueueInfo)
                    inner.addView(txtJobsList)
                    card.addView(inner)
                    rootContainer.addView(card, cardLp())
                }

                "simpleserver" -> {
                    val card = makeCard()
                    val inner = makeInner()
                    inner.addView(makeHeading(block.title.ifBlank { "Simple HTTP Server (SHTTPS)" }))
                    txtSimpleServerInfo = makeBody("Control embedded HTTP file server.")
                    inner.addView(txtSimpleServerInfo)
                    val row = LinearLayout(context).apply {
                        orientation = LinearLayout.HORIZONTAL
                        setPadding(0, dp(8), 0, 0)
                    }
                    val bStart = DynamicActionExecutor.createStyledButton(context, UiButtonSpec(label = "Start", style = "primary")).apply {
                        setOnClickListener { DynamicActionExecutor.execute(context, scope, "simpleserver:start", host) }
                    }
                    val bStop = DynamicActionExecutor.createStyledButton(context, UiButtonSpec(label = "Stop", style = "outlined")).apply {
                        setOnClickListener { DynamicActionExecutor.execute(context, scope, "simpleserver:stop", host) }
                    }
                    val bOpen = DynamicActionExecutor.createStyledButton(context, UiButtonSpec(label = "Configure", style = "outlined")).apply {
                        setOnClickListener { context.startActivity(Intent(context, SimpleServerActivity::class.java)) }
                    }
                    row.addView(bStart, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(6) })
                    row.addView(bStop, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(6) })
                    row.addView(bOpen, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.2f))
                    inner.addView(row)
                    card.addView(inner)
                    rootContainer.addView(card, cardLp())
                }

                "cleanup" -> {
                    val card = makeCard()
                    val inner = makeInner()
                    val (hdr, btnClean) = makeInlineActionHeader(block.title.ifBlank { "Storage Cleanup" }, "Clean Now")
                    btnClean.setOnClickListener {
                        scope.launch {
                            DynamicActionExecutor.setActionPhase(context, btnClean, ActionButtonPhase.WORKING_GREEN, "Cleaning...")
                            try {
                                LocalStudioApiClient.ensureServerRunning(context)
                                LocalStudioApiClient.requestJson("POST", "/api/cleanup/run", JSONObject())
                                refreshDataNow()
                                Toast.makeText(context, "Cleanup complete", Toast.LENGTH_SHORT).show()
                            } catch (e: Exception) {
                                Toast.makeText(context, e.message, Toast.LENGTH_SHORT).show()
                            } finally {
                                DynamicActionExecutor.setActionPhase(context, btnClean, ActionButtonPhase.IDLE, "Clean Now")
                            }
                        }
                    }
                    inner.addView(hdr)
                    txtCleanupInfo = makeBody("Clean temporary uploads & processed files.")
                    inner.addView(txtCleanupInfo)
                    card.addView(inner)
                    rootContainer.addView(card, cardLp())
                }

                "backup" -> {
                    val card = makeCard()
                    val inner = makeInner()
                    val (hdr, btnBk) = makeInlineActionHeader(block.title.ifBlank { "SQLite Database Backups" }, "Backup Now")
                    btnBk.setOnClickListener {
                        scope.launch {
                            DynamicActionExecutor.setActionPhase(context, btnBk, ActionButtonPhase.WORKING_BLUE, "Backing up...")
                            try {
                                LocalStudioApiClient.ensureServerRunning(context)
                                LocalStudioApiClient.requestJson("POST", "/api/backup/run", JSONObject())
                                refreshDataNow()
                                Toast.makeText(context, "Backup created", Toast.LENGTH_SHORT).show()
                            } catch (e: Exception) {
                                Toast.makeText(context, e.message, Toast.LENGTH_SHORT).show()
                            } finally {
                                DynamicActionExecutor.setActionPhase(context, btnBk, ActionButtonPhase.IDLE, "Backup Now")
                            }
                        }
                    }
                    inner.addView(hdr)
                    txtBackupsInfo = makeBody("Preserve job history & settings.")
                    inner.addView(txtBackupsInfo)
                    card.addView(inner)
                    rootContainer.addView(card, cardLp())
                }

                "tools" -> {
                    val card = makeCard()
                    val inner = makeInner()
                    inner.addView(makeHeading(block.title.ifBlank { "System & Engines" }))
                    txtToolsInfo = makeBody("Tap Refresh Metrics to inspect native tools.")
                    inner.addView(txtToolsInfo)
                    val btnUpd = MaterialButton(context, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
                        text = "Open Update Manager"
                        setOnClickListener { context.startActivity(Intent(context, UpdateManagerActivity::class.java)) }
                    }
                    inner.addView(btnUpd, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(8) })
                    card.addView(inner)
                    rootContainer.addView(card, cardLp())
                }

                "button_row" -> {
                    val fixedCols = (block.config["columns"] as? Number)?.toInt() ?: 0
                    val row = LinearLayout(context).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = Gravity.CENTER_VERTICAL
                        isBaselineAligned = false
                    }
                    val btns = block.buttons.filter { it.visible }
                    val totalSlots = maxOf(btns.size, fixedCols.coerceAtLeast(1))
                    val uniformRow = fixedCols > 0 || btns.size >= 3
                    btns.forEachIndexed { idx, spec ->
                        val b = DynamicActionExecutor.createStyledButton(context, spec).apply {
                            textSize = if (uniformRow) 11.5f else 13f
                            maxLines = 2
                            ellipsize = android.text.TextUtils.TruncateAt.END
                            gravity = Gravity.CENTER
                            insetTop = 0
                            insetBottom = 0
                            minWidth = 0
                            minimumWidth = 0
                            minHeight = 0
                            minimumHeight = 0
                            setPadding(dp(6), dp(2), dp(6), dp(2))
                            setOnClickListener {
                                if (spec.action.trim() == "dashboard:refresh") {
                                    scope.launch {
                                        DynamicActionExecutor.setActionPhase(
                                            context,
                                            this@apply,
                                            ActionButtonPhase.WORKING_BLUE,
                                            "Refreshing..."
                                        )
                                        try {
                                            LocalStudioApiClient.ensureServerRunning(context)
                                            refreshDataNow()
                                        } catch (e: Exception) {
                                            Toast.makeText(context, e.message ?: "Refresh failed", Toast.LENGTH_LONG).show()
                                        } finally {
                                            DynamicActionExecutor.setActionPhase(
                                                context,
                                                this@apply,
                                                if (spec.style.equals("action_green", true)) ActionButtonPhase.IDLE_GREEN else ActionButtonPhase.IDLE,
                                                spec.label
                                            )
                                        }
                                    }
                                } else {
                                    DynamicActionExecutor.execute(context, scope, spec.action, host)
                                }
                            }
                        }
                        val slotWeight = if (fixedCols > 0) 1f else spec.weight
                        val slotHeight = if (uniformRow) dp(48) else ViewGroup.LayoutParams.WRAP_CONTENT
                        row.addView(b, LinearLayout.LayoutParams(0, slotHeight, slotWeight).apply {
                            if (fixedCols > 0) {
                                marginStart = dp(4)
                                marginEnd = dp(4)
                            } else {
                                if (idx > 0) marginStart = dp(5)
                                if (idx < btns.size - 1) marginEnd = dp(5)
                            }
                        })
                    }
                    if (fixedCols > btns.size) {
                        for (i in btns.size until totalSlots) {
                            val spacer = View(context).apply { visibility = View.INVISIBLE }
                            row.addView(spacer, LinearLayout.LayoutParams(0, dp(48), 1f).apply {
                                marginStart = dp(4)
                                marginEnd = dp(4)
                            })
                        }
                    }
                    rootContainer.addView(row, cardLp())
                }

                "info_banner" -> {
                    val card = makeCard()
                    val inner = makeInner()
                    if (block.title.isNotBlank()) inner.addView(makeHeading(block.title))
                    if (block.subtitle.isNotBlank()) inner.addView(makeBody(block.subtitle))
                    card.addView(inner)
                    rootContainer.addView(card, cardLp())
                }

                "api_card" -> {
                    val card = makeCard()
                    val inner = makeInner()
                    val (hdr, fetchBtn) = makeInlineActionHeader(block.title.ifBlank { "Live Endpoint" }, "Fetch")
                    val body = makeBody(block.subtitle.ifBlank { "Tap Fetch to load ${block.endpoint}" })
                    fetchBtn.setOnClickListener {
                        scope.launch {
                            DynamicActionExecutor.setActionPhase(context, fetchBtn, ActionButtonPhase.WORKING_BLUE, "Loading...")
                            try {
                                LocalStudioApiClient.ensureServerRunning(context)
                                val res = LocalStudioApiClient.requestJson("GET", block.endpoint)
                                body.text = res.toString(2).take(600)
                            } catch (e: Exception) {
                                body.text = "Error: ${e.message}"
                            } finally {
                                DynamicActionExecutor.setActionPhase(context, fetchBtn, ActionButtonPhase.IDLE, "Fetch")
                            }
                        }
                    }
                    inner.addView(hdr)
                    inner.addView(body)
                    card.addView(inner)
                    rootContainer.addView(card, cardLp())
                }
            }
        }

        refreshData()
    }

    private fun makeInlineActionHeader(title: String, idleLabel: String): Pair<LinearLayout, MaterialButton> {
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val heading = makeHeading(title).apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = dp(8)
            }
        }
        val btn = DynamicActionExecutor.createCompactActionButton(context, idleLabel)
        row.addView(heading)
        row.addView(btn, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        return row to btn
    }

    private fun makeHeading(title: String): TextView = TextView(context).apply {
        text = title
        textSize = 15f
        setTypeface(typeface, Typeface.BOLD)
        setTextColor(ContextCompat.getColor(context, R.color.text_primary))
    }

    private fun makeBody(msg: String): TextView = TextView(context).apply {
        text = msg
        textSize = 12.5f
        setTextColor(ContextCompat.getColor(context, R.color.text_secondary))
        setPadding(0, dp(4), 0, 0)
    }

    private fun makeCard(): MaterialCardView = MaterialCardView(context).apply {
        setCardBackgroundColor(ContextCompat.getColor(context, R.color.bg_card))
        strokeColor = ContextCompat.getColor(context, R.color.stroke_subtle)
        strokeWidth = dp(1)
        radius = dp(cardCornerRadiusDp.roundToInt()).toFloat()
    }

    private fun makeInner(): LinearLayout = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(16), dp(14), dp(16), dp(14))
    }

    private fun cardLp(): LinearLayout.LayoutParams =
        LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = dp(10)
        }
}
