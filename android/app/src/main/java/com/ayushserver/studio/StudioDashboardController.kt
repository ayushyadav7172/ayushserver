package com.ayushserver.studio

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Typeface
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import com.google.android.material.button.MaterialButton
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
    private var uiVersionLabel: String = BuildConfig.VERSION_NAME
    private var uiSourceLabel: String = "Bundled APK"
    private var cardCornerRadiusDp: Float = 14f

    private var txtToolsSummary: TextView? = null
    private var txtDynamicUiInfo: TextView? = null
    private var btnSyncCard: MaterialButton? = null
    private var syncCardIdleLabel: String = "Sync Now"

    fun bindSchema(
        dashSchema: UiDashboardSchema,
        cardRadiusDp: Float = 14f,
        uiVersion: String = BuildConfig.VERSION_NAME,
        sourceLabel: String = "Bundled APK"
    ) {
        this.schema = dashSchema
        this.cardCornerRadiusDp = cardRadiusDp
        this.uiVersionLabel = uiVersion
        this.uiSourceLabel = sourceLabel
        buildUi()
        refreshData()
        refreshSyncInfo()
    }

    fun setSyncing(syncing: Boolean, progressText: String? = null) {
        btnSyncCard?.let { btn ->
            if (syncing) {
                DynamicActionExecutor.setActionPhase(context, btn, ActionButtonPhase.WORKING_BLUE, "Syncing...")
            } else {
                DynamicActionExecutor.setActionPhase(context, btn, ActionButtonPhase.IDLE_GREEN, syncCardIdleLabel)
            }
        }
        if (!progressText.isNullOrBlank()) {
            txtDynamicUiInfo?.text = progressText
        } else if (!syncing) {
            refreshSyncInfo()
        }
    }

    fun refreshSyncInfo() {
        val sha = ProjectCodeUpdater.getLocalCommitSha(context).ifBlank { "bundled" }.take(7)
        txtDynamicUiInfo?.text =
            "UI Schema: v$uiVersionLabel ($uiSourceLabel)\n" +
            "Project Commit: $sha (branch: main)\n" +
            "Sync app screens, web files and player controls from GitHub."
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
                            aptOk -> "Ready (Termux APT)"
                            bundledOk -> "Ready (Bundled APK)"
                            else -> "Not installed"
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

                buildString {
                    append("• SHTTPS Status: ${st.status.name} (Port :${cfg.port})\n")
                    append("• /sdcard All Files Access: ${if (allFiles) "Granted" else "Not granted (SAF active)"}")
                    if (toolsLines.isNotBlank()) {
                        append("\n").append(toolsLines)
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
        txtDynamicUiInfo = null
        btnSyncCard = null

        rootContainer.addView(TextView(context).apply {
            text = s.title
            textSize = 22f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(ContextCompat.getColor(context, R.color.text_primary))
        })
        if (s.subtitle.isNotBlank()) {
            rootContainer.addView(TextView(context).apply {
                text = s.subtitle
                textSize = 14f
                setTextColor(ContextCompat.getColor(context, R.color.text_secondary))
                setPadding(0, dp(3), 0, dp(6))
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
                    btns.forEachIndexed { idx, spec ->
                        val b = DynamicActionExecutor.createStyledButton(context, spec).apply {
                            tag = "live:${spec.id}"
                            textSize = 14f
                            maxLines = 3
                            ellipsize = android.text.TextUtils.TruncateAt.END
                            gravity = Gravity.CENTER
                            insetTop = 0
                            insetBottom = 0
                            minWidth = 0
                            minimumWidth = 0
                            minHeight = dp(56)
                            minimumHeight = dp(56)
                            setPadding(dp(8), dp(12), dp(8), dp(12))
                            setOnClickListener {
                                DynamicActionExecutor.execute(context, scope, spec.action, host)
                            }
                        }
                        val slotWeight = if (fixedCols > 0) 1f else spec.weight
                        row.addView(b, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, slotWeight).apply {
                            if (fixedCols > 0) {
                                marginStart = dp(4)
                                marginEnd = dp(4)
                            } else {
                                if (idx > 0) marginStart = dp(4)
                                if (idx < btns.size - 1) marginEnd = dp(4)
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

                "sync_card" -> {
                    val card = makeCard()
                    val inner = makeInner()
                    val titleRow = LinearLayout(context).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = Gravity.CENTER_VERTICAL
                    }
                    val heading = makeHeading(block.title.ifBlank { "GitHub Live Sync (Player & UI)" }).apply {
                        layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                            marginEnd = dp(8)
                        }
                    }
                    val syncSpec = block.buttons.firstOrNull() ?: UiButtonSpec(
                        label = "Sync Now",
                        style = "action_green",
                        action = "sync_github"
                    )
                    syncCardIdleLabel = syncSpec.label
                    btnSyncCard = DynamicActionExecutor.createCompactActionButton(
                        context,
                        syncSpec.label,
                        idleGreen = true
                    ).apply {
                        setOnClickListener { DynamicActionExecutor.execute(context, scope, syncSpec.action, host) }
                    }
                    titleRow.addView(heading)
                    titleRow.addView(btnSyncCard)
                    inner.addView(titleRow)
                    txtDynamicUiInfo = makeBody("Checking local player sync state...")
                    inner.addView(txtDynamicUiInfo)
                    card.addView(inner)
                    rootContainer.addView(card, cardLp())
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

        // Single Storage Permission & FFmpeg Readiness Card
        val card = makeCard()
        val inner = makeInner()
        inner.addView(makeHeading("FFmpeg Engine & Storage Permission"))
        txtToolsSummary = makeBody("Checking FFmpeg & storage permissions...")
        inner.addView(txtToolsSummary)

        val btnAllFiles = DynamicActionExecutor.createStyledButton(
            context,
            UiButtonSpec(label = "Manage All Files Access (/sdcard)", style = "outlined")
        ).apply {
            setOnClickListener {
                val intent = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION).apply {
                        data = Uri.parse("package:${context.packageName}")
                    }
                } else {
                    Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                        data = Uri.parse("package:${context.packageName}")
                    }
                }
                context.startActivity(intent)
            }
        }
        inner.addView(
            btnAllFiles,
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
        textSize = 14f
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
