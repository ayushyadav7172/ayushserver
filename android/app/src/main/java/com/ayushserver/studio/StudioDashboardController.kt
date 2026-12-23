package com.ayushserver.studio

import android.content.Context
import android.content.Intent
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.ContextCompat
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.roundToInt

class StudioDashboardController(
    private val context: Context,
    private val scope: CoroutineScope,
    private val rootContainer: ViewGroup,
    private val onSyncRequested: () -> Unit
) {
    private var schema: UiDashboardSchema? = null

    private var txtQueueInfo: TextView? = null
    private var txtJobsList: TextView? = null
    private var txtCleanupInfo: TextView? = null
    private var txtBackupsInfo: TextView? = null
    private var txtSimpleServerInfo: TextView? = null
    private var txtToolsInfo: TextView? = null

    fun bindSchema(dashSchema: UiDashboardSchema) {
        this.schema = dashSchema
        buildUi()
    }

    fun refreshData() {
        val st = ServerStateBus.state.value
        if (st.status != ServerStatus.RUNNING) {
            txtQueueInfo?.text = "Server is stopped. Start server or tap Refresh to start & load live metrics."
            return
        }
        scope.launch {
            try {
                val queue = LocalStudioApiClient.requestJson("GET", "/api/queue/status")
                txtQueueInfo?.text = "Active: ${queue.optInt("activeCount", 0)}/${queue.optInt("concurrency", 1)} • Queued: ${queue.optInt("queuedCount", 0)}"
            } catch (e: Exception) {
                txtQueueInfo?.text = "Queue unavailable: ${e.message}"
            }

            try {
                val jobsRes = LocalStudioApiClient.requestJson("GET", "/api/jobs")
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
            } catch (_: Exception) {
            }

            try {
                val cl = LocalStudioApiClient.requestJson("GET", "/api/cleanup/stats")
                val stats = cl.optJSONObject("stats") ?: cl
                txtCleanupInfo?.text = "Tracked temp files: ${stats.optInt("fileCount", 0)} • Used: ${stats.optString("totalSizeFormatted", "0 B")}"
            } catch (_: Exception) {
            }

            try {
                val bk = LocalStudioApiClient.requestJson("GET", "/api/backup/list")
                val list = bk.optJSONArray("backups") ?: JSONArray()
                txtBackupsInfo?.text = "SQLite backups stored: ${list.length()}"
            } catch (_: Exception) {
            }

            try {
                val shttp = LocalStudioApiClient.requestJson("GET", "/api/simpleserver-status")
                val running = shttp.optBoolean("running", false)
                val port = shttp.optInt("port", 8080)
                txtSimpleServerInfo?.text = if (running) "Running on port $port" else "Stopped (port $port)"
            } catch (_: Exception) {
            }

            try {
                val caps = LocalStudioApiClient.requestJson("GET", "/api/system/tools-info")
                val tools = caps.optJSONObject("tools") ?: caps
                txtToolsInfo?.text = "Node: ${caps.optString("nodeVersion", "ready")} • Engines: ${tools.toString().take(160)}"
            } catch (_: Exception) {
            }
        }
    }

    private fun dp(v: Int): Int = (v * context.resources.displayMetrics.density).roundToInt()

    private fun buildUi() {
        val s = schema ?: return
        rootContainer.removeAllViews()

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

        val topRow = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        val btnRefresh = MaterialButton(context, null, com.google.android.material.R.attr.materialButtonStyle).apply {
            text = "Refresh Metrics"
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
        val btnSync = MaterialButton(context, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
            text = "Sync UI (GitHub)"
            backgroundTintList = ContextCompat.getColorStateList(context, R.color.button_tonal_bg)
            setTextColor(ContextCompat.getColor(context, R.color.button_tonal_fg))
            setOnClickListener { onSyncRequested() }
        }
        topRow.addView(btnRefresh, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(8) })
        topRow.addView(btnSync, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        rootContainer.addView(topRow)

        if (s.showJobsCard) {
            val card = makeCard()
            val inner = makeInner()
            inner.addView(makeHeading("Queue & Recent Jobs"))
            txtQueueInfo = makeBody("Tap Refresh Metrics to inspect queue.")
            txtJobsList = makeBody("")
            inner.addView(txtQueueInfo)
            inner.addView(txtJobsList)
            val btnClear = MaterialButton(context, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
                text = "Clear Job History"
                setOnClickListener {
                    scope.launch {
                        try {
                            LocalStudioApiClient.ensureServerRunning(context)
                            LocalStudioApiClient.requestJson("DELETE", "/api/jobs")
                            refreshData()
                            Toast.makeText(context, "Job history cleared", Toast.LENGTH_SHORT).show()
                        } catch (e: Exception) {
                            Toast.makeText(context, e.message, Toast.LENGTH_SHORT).show()
                        }
                    }
                }
            }
            inner.addView(btnClear, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(8) })
            card.addView(inner)
            rootContainer.addView(card, cardLp())
        }

        if (s.showSimpleServerCard) {
            val card = makeCard()
            val inner = makeInner()
            inner.addView(makeHeading("Simple HTTP Server (SHTTPS)"))
            txtSimpleServerInfo = makeBody("Control embedded HTTP file server.")
            inner.addView(txtSimpleServerInfo)
            val row = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                setPadding(0, dp(8), 0, 0)
            }
            val bStart = MaterialButton(context, null, com.google.android.material.R.attr.materialButtonStyle).apply {
                text = "Start"
                setOnClickListener {
                    scope.launch {
                        try {
                            LocalStudioApiClient.ensureServerRunning(context)
                            LocalStudioApiClient.requestJson("POST", "/api/simpleserver/start", JSONObject())
                            refreshData()
                        } catch (e: Exception) {
                            Toast.makeText(context, e.message, Toast.LENGTH_SHORT).show()
                        }
                    }
                }
            }
            val bStop = MaterialButton(context, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
                text = "Stop"
                setOnClickListener {
                    scope.launch {
                        try {
                            LocalStudioApiClient.ensureServerRunning(context)
                            LocalStudioApiClient.requestJson("POST", "/api/simpleserver/stop", JSONObject())
                            refreshData()
                        } catch (e: Exception) {
                            Toast.makeText(context, e.message, Toast.LENGTH_SHORT).show()
                        }
                    }
                }
            }
            val bOpen = MaterialButton(context, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
                text = "Configure"
                setOnClickListener { context.startActivity(Intent(context, SimpleServerActivity::class.java)) }
            }
            row.addView(bStart, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(6) })
            row.addView(bStop, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(6) })
            row.addView(bOpen, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.2f))
            inner.addView(row)
            card.addView(inner)
            rootContainer.addView(card, cardLp())
        }

        if (s.showCleanupCard) {
            val card = makeCard()
            val inner = makeInner()
            inner.addView(makeHeading("Storage Cleanup"))
            txtCleanupInfo = makeBody("Clean temporary uploads & processed files.")
            inner.addView(txtCleanupInfo)
            val btnClean = MaterialButton(context, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
                text = "Run Cleanup Now"
                setOnClickListener {
                    scope.launch {
                        try {
                            LocalStudioApiClient.ensureServerRunning(context)
                            LocalStudioApiClient.requestJson("POST", "/api/cleanup/run", JSONObject())
                            refreshData()
                            Toast.makeText(context, "Cleanup complete", Toast.LENGTH_SHORT).show()
                        } catch (e: Exception) {
                            Toast.makeText(context, e.message, Toast.LENGTH_SHORT).show()
                        }
                    }
                }
            }
            inner.addView(btnClean, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(8) })
            card.addView(inner)
            rootContainer.addView(card, cardLp())
        }

        if (s.showBackupCard) {
            val card = makeCard()
            val inner = makeInner()
            inner.addView(makeHeading("SQLite Database Backups"))
            txtBackupsInfo = makeBody("Preserve job history & settings.")
            inner.addView(txtBackupsInfo)
            val btnBk = MaterialButton(context, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
                text = "Create Backup Now"
                setOnClickListener {
                    scope.launch {
                        try {
                            LocalStudioApiClient.ensureServerRunning(context)
                            LocalStudioApiClient.requestJson("POST", "/api/backup/run", JSONObject())
                            refreshData()
                            Toast.makeText(context, "Backup created", Toast.LENGTH_SHORT).show()
                        } catch (e: Exception) {
                            Toast.makeText(context, e.message, Toast.LENGTH_SHORT).show()
                        }
                    }
                }
            }
            inner.addView(btnBk, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(8) })
            card.addView(inner)
            rootContainer.addView(card, cardLp())
        }

        if (s.showToolsCard) {
            val card = makeCard()
            val inner = makeInner()
            inner.addView(makeHeading("System & Engines"))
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

        refreshData()
    }

    private fun makeHeading(title: String): TextView = TextView(context).apply {
        text = title
        textSize = 15f
        setTypeface(typeface, android.graphics.Typeface.BOLD)
        setTextColor(ContextCompat.getColor(context, R.color.text_primary))
    }

    private fun makeBody(msg: String): TextView = TextView(context).apply {
        text = msg
        textSize = 12.5f
        setTextColor(ContextCompat.getColor(context, R.color.text_secondary))
        setPadding(0, (4 * context.resources.displayMetrics.density).roundToInt(), 0, 0)
    }

    private fun makeCard(): MaterialCardView = MaterialCardView(context).apply {
        setCardBackgroundColor(ContextCompat.getColor(context, R.color.bg_card))
        strokeColor = ContextCompat.getColor(context, R.color.stroke_subtle)
        strokeWidth = dp(1)
        radius = dp(14).toFloat()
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
