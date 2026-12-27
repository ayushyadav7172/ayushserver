package com.ayushserver.studio

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Typeface
import android.os.Build
import android.os.Environment
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import com.google.android.material.card.MaterialCardView
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.roundToInt

class StudioDashboardController(
    private val context: Context,
    private val scope: CoroutineScope,
    private val rootContainer: ViewGroup,
    private val host: DynamicHostCallbacks
) {
    private var schema: UiDashboardSchema? = null
    private var cardCornerRadiusDp: Float = 14f
    private var txtToolsSummary: TextView? = null

    fun bindSchema(dashSchema: UiDashboardSchema, cardRadiusDp: Float = 14f) {
        this.schema = dashSchema
        this.cardCornerRadiusDp = cardRadiusDp
        buildUi()
        refreshData()
    }

    fun refreshData(@Suppress("UNUSED_PARAMETER") force: Boolean = false) {
        scope.launch {
            val summary = withContext(Dispatchers.IO) {
                val nativeDir = File(context.applicationInfo.nativeLibraryDir)
                val usrDir = TermuxAptUpdater.getUsrDir(context)
                val toolsLines = DynamicToolsCatalog.loadTools(context)
                    .flatMap { it.binaries }
                    .joinToString("\n") { bin ->
                        val aptOk = File(usrDir, bin.usrRelPath).let { it.exists() && it.canExecute() }
                        val bundledOk = bin.bundledSo.isNotBlank() &&
                            File(nativeDir, bin.bundledSo).let { it.exists() && it.canExecute() }
                        val status = when {
                            aptOk -> "Ready (Termux APT override)"
                            bundledOk -> "Ready (Bundled in APK)"
                            else -> "Not installed (check Update Manager)"
                        }
                        "• ${bin.shortName}: $status"
                    }

                val allFiles = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    Environment.isExternalStorageManager()
                } else {
                    ContextCompat.checkSelfPermission(
                        context,
                        Manifest.permission.READ_EXTERNAL_STORAGE
                    ) == PackageManager.PERMISSION_GRANTED
                }
                val cfg = AyushServerApp.getShttpsConfig(context)
                val st = SimpleServerStateBus.state.value
                val commitSha = ProjectCodeUpdater.getLocalCommitSha(context).ifBlank { "bundled" }.take(7)

                buildString {
                    append("• SHTTPS Status: ${st.status.name} (Port :${cfg.port})\n")
                    append("• Player Sync Commit: $commitSha (main)\n")
                    append("• /sdcard All Files Access: ${if (allFiles) "Granted" else "Not granted (SAF active)"}\n")
                    if (toolsLines.isNotBlank()) {
                        append(toolsLines)
                    }
                }
            }
            txtToolsSummary?.text = summary
        }
    }

    private fun dp(v: Int): Int = (v * context.resources.displayMetrics.density).roundToInt()

    private fun buildUi() {
        val s = schema ?: return
        rootContainer.removeAllViews()
        txtToolsSummary = null

        rootContainer.addView(TextView(context).apply {
            text = s.title
            textSize = 18f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(ContextCompat.getColor(context, R.color.text_primary))
        })
        if (s.subtitle.isNotBlank()) {
            rootContainer.addView(TextView(context).apply {
                text = s.subtitle
                textSize = 12.5f
                setTextColor(ContextCompat.getColor(context, R.color.text_secondary))
                setPadding(0, dp(3), 0, dp(8))
            })
        }

        for (block in s.blocks.filter { it.visible }) {
            when (block.type) {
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
                                DynamicActionExecutor.execute(context, scope, spec.action, host)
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
            }
        }

        // Always display live SHTTPS + FFmpeg media engine readiness card cleanly
        val card = makeCard()
        val inner = makeInner()
        inner.addView(makeHeading("SHTTPS Media Engine & Storage Status"))
        txtToolsSummary = makeBody("Checking FFmpeg & FFprobe engines...")
        inner.addView(txtToolsSummary)
        val btnNetwork = DynamicActionExecutor.createStyledButton(
            context,
            UiButtonSpec(label = "Storage & Network Setup", style = "outlined")
        ).apply {
            setOnClickListener { context.startActivity(Intent(context, SettingsActivity::class.java)) }
        }
        inner.addView(
            btnNetwork,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(10)
            }
        )
        card.addView(inner)
        rootContainer.addView(card, cardLp())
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
        setPadding(0, dp(6), 0, 0)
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
