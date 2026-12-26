package com.ayushserver.studio

import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.roundToInt

class LiveAnalyticsActivity : AppCompatActivity() {

    private lateinit var rootContainer: LinearLayout
    private var autoRefreshJob: Job? = null
    private var autoIntervalSec: Int = 10
    private var isFetching: Boolean = false

    // Top controls & status
    private var txtHeaderStatus: TextView? = null
    private var btnRefreshNow: MaterialButton? = null
    private var btnCleanupNow: MaterialButton? = null
    private val autoRateButtons = linkedMapOf<Int, MaterialButton>()

    // 2x2 KPI Summary
    private var txtKpiCompleted: TextView? = null
    private var txtKpiSuccessRate: TextView? = null
    private var txtKpiWorkers: TextView? = null
    private var txtKpiQueued: TextView? = null
    private var txtKpiRam: TextView? = null
    private var txtKpiHeap: TextView? = null
    private var txtKpiFreeStorage: TextView? = null
    private var txtKpiTotalStorage: TextView? = null

    // Health & Queue
    private var txtHealthBody: TextView? = null
    private var ramProgress: ProgressBar? = null
    private var txtQueueBody: TextView? = null
    private var edtConcurrency: EditText? = null
    private var btnSetConcurrency: MaterialButton? = null

    // Image & PDF Studios
    private var txtImageStudioBody: TextView? = null
    private var txtPdfStudioBody: TextView? = null

    // Storage & Quota
    private var txtStorageBody: TextView? = null
    private var edtStorageQuota: EditText? = null
    private var btnSetStorageQuota: MaterialButton? = null

    // Warnings & Errors
    private var txtWarningsBadge: TextView? = null
    private var btnClearWarnings: MaterialButton? = null
    private var warningsContainer: LinearLayout? = null

    // Guest Access & Quota
    private var txtGuestSummary: TextView? = null
    private var btnGuestEnable: MaterialButton? = null
    private var btnGuestDisable: MaterialButton? = null
    private var btnForceLogoutGuests: MaterialButton? = null
    private var edtGuestConcurrent: EditText? = null
    private var btnSetGuestConcurrent: MaterialButton? = null
    private var edtGuestMaxMb: EditText? = null
    private var btnSetGuestMaxMb: MaterialButton? = null
    private var txtGuestFeedback: TextView? = null

    // Admin Sessions & Credentials
    private var txtAdminSummary: TextView? = null
    private var btnForceLogoutOtherAdmins: MaterialButton? = null
    private var btnForceLogoutAllAdmins: MaterialButton? = null
    private var edtAdminMaxSessions: EditText? = null
    private var btnSetAdminMaxSessions: MaterialButton? = null
    private var txtAdminFeedback: TextView? = null
    private var edtCurrentPwd: EditText? = null
    private var edtNewUsername: EditText? = null
    private var edtNewPwd: EditText? = null
    private var chkLogoutOthers: CheckBox? = null
    private var btnChangeCreds: MaterialButton? = null

    // Live Active Sessions
    private var txtSessionsBadge: TextView? = null
    private var btnRefreshSessions: MaterialButton? = null
    private var sessionsContainer: LinearLayout? = null

    // System Capabilities & Native Tools
    private var txtCapsBadge: TextView? = null
    private var capsContainer: LinearLayout? = null

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).roundToInt()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val scroll = ScrollView(this).apply {
            setBackgroundColor(ContextCompat.getColor(this@LiveAnalyticsActivity, R.color.bg_primary))
            isFillViewport = true
        }
        rootContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(16), dp(16), dp(28))
        }
        scroll.addView(
            rootContainer,
            ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        )
        setContentView(scroll)

        buildUi()
        fetchAllData(showWorkingState = false)
    }

    override fun onResume() {
        super.onResume()
        restartAutoRefreshLoop()
    }

    override fun onPause() {
        super.onPause()
        autoRefreshJob?.cancel()
        autoRefreshJob = null
    }

    private fun restartAutoRefreshLoop() {
        autoRefreshJob?.cancel()
        autoRefreshJob = null
        updateRateChips()
        if (autoIntervalSec <= 0) return
        autoRefreshJob = lifecycleScope.launch {
            while (isActive) {
                delay(autoIntervalSec * 1000L)
                fetchAllData(showWorkingState = false)
            }
        }
    }

    private fun updateRateChips() {
        autoRateButtons.forEach { (sec, btn) ->
            val selected = sec == autoIntervalSec
            btn.backgroundTintList = ContextCompat.getColorStateList(
                this,
                if (selected) R.color.selected_bg else R.color.bg_elevated
            )
            btn.setTextColor(
                ContextCompat.getColor(this, if (selected) R.color.selected_fg else R.color.text_primary)
            )
            btn.strokeColor = ContextCompat.getColorStateList(
                this,
                if (selected) R.color.selected_bg else R.color.stroke_subtle
            )
            btn.strokeWidth = dp(1)
        }
    }

    private fun buildUi() {
        rootContainer.removeAllViews()
        autoRateButtons.clear()

        // 1. Top Header
        val hdr = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val titleCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = dp(8)
            }
        }
        titleCol.addView(TextView(this).apply {
            text = "Live Analytics"
            textSize = 20f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(ContextCompat.getColor(this@LiveAnalyticsActivity, R.color.text_primary))
        })
        txtHeaderStatus = TextView(this).apply {
            text = "Connecting to local Node server..."
            textSize = 12f
            setTextColor(ContextCompat.getColor(this@LiveAnalyticsActivity, R.color.text_secondary))
            setPadding(0, dp(2), 0, 0)
        }
        titleCol.addView(txtHeaderStatus)

        val btnClose = DynamicActionExecutor.createStyledButton(
            this,
            UiButtonSpec(label = "Close", style = "outlined")
        ).apply {
            textSize = 12f
            minWidth = 0
            minimumWidth = 0
            setOnClickListener { finish() }
        }
        hdr.addView(titleCol)
        hdr.addView(btnClose)
        rootContainer.addView(hdr)

        // Controls Card
        val ctrlCard = makeCard()
        val ctrlInner = makeInner()
        val ctrlTopRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        ctrlTopRow.addView(TextView(this).apply {
            text = "Auto-Refresh & Quick Actions"
            textSize = 14.5f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(ContextCompat.getColor(this@LiveAnalyticsActivity, R.color.text_primary))
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(8) }
        })
        btnRefreshNow = DynamicActionExecutor.createCompactActionButton(this, "Refresh").apply {
            setOnClickListener { fetchAllData(showWorkingState = true) }
        }
        btnCleanupNow = DynamicActionExecutor.createCompactActionButton(this, "Cleanup").apply {
            setOnClickListener { runCleanup() }
        }
        ctrlTopRow.addView(btnRefreshNow, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginEnd = dp(6) })
        ctrlTopRow.addView(btnCleanupNow)
        ctrlInner.addView(ctrlTopRow)

        val rateRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(10), 0, 0)
        }
        listOf(5 to "5s", 10 to "10s", 30 to "30s", 0 to "Off").forEachIndexed { idx, (sec, lbl) ->
            val chip = DynamicActionExecutor.createStyledButton(
                this,
                UiButtonSpec(label = if (sec > 0) "Auto $lbl" else "Auto Off", style = "outlined")
            ).apply {
                textSize = 11.5f
                minHeight = dp(34)
                minimumHeight = dp(34)
                setPadding(dp(8), dp(2), dp(8), dp(2))
                setOnClickListener {
                    autoIntervalSec = sec
                    restartAutoRefreshLoop()
                }
            }
            autoRateButtons[sec] = chip
            rateRow.addView(chip, LinearLayout.LayoutParams(0, dp(34), 1f).apply {
                if (idx > 0) marginStart = dp(4)
                if (idx < 3) marginEnd = dp(4)
            })
        }
        ctrlInner.addView(rateRow)
        ctrlCard.addView(ctrlInner)
        rootContainer.addView(ctrlCard, cardLp())
        updateRateChips()

        // 2. 2x2 KPI Cards
        val kpiRow1 = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val (c1, v1, s1) = makeKpiCard("Completed Jobs")
        txtKpiCompleted = v1
        txtKpiSuccessRate = s1
        val (c2, v2, s2) = makeKpiCard("Active Workers")
        txtKpiWorkers = v2
        txtKpiQueued = s2
        kpiRow1.addView(c1, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(5) })
        kpiRow1.addView(c2, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = dp(5) })
        rootContainer.addView(kpiRow1, cardLp())

        val kpiRow2 = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val (c3, v3, s3) = makeKpiCard("Process RAM")
        txtKpiRam = v3
        txtKpiHeap = s3
        val (c4, v4, s4) = makeKpiCard("Free Storage")
        txtKpiFreeStorage = v4
        txtKpiTotalStorage = s4
        kpiRow2.addView(c3, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(5) })
        kpiRow2.addView(c4, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = dp(5) })
        rootContainer.addView(kpiRow2, cardLp())

        // 3. Server & System Health
        val healthCard = makeCard()
        val healthInner = makeInner()
        healthInner.addView(makeHeading("Server & System Health"))
        txtHealthBody = makeBody("Loading system health metrics...")
        healthInner.addView(txtHealthBody)
        ramProgress = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            progress = 0
            setPadding(0, dp(8), 0, dp(2))
        }
        healthInner.addView(ramProgress, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        healthCard.addView(healthInner)
        rootContainer.addView(healthCard, cardLp())

        // 4. FFmpeg Queue & Concurrency Control
        val queueCard = makeCard()
        val queueInner = makeInner()
        queueInner.addView(makeHeading("FFmpeg Queue & Concurrency"))
        txtQueueBody = makeBody("Loading queue status...")
        queueInner.addView(txtQueueBody)
        val concRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(8), 0, 0)
        }
        concRow.addView(makeBody("Max Concurrency (1–10):").apply {
            setPadding(0, 0, dp(8), 0)
        })
        edtConcurrency = makeCompactNumberInput("1", 60)
        btnSetConcurrency = DynamicActionExecutor.createCompactActionButton(this, "Set").apply {
            setOnClickListener { updateConcurrency() }
        }
        concRow.addView(edtConcurrency, LinearLayout.LayoutParams(dp(64), dp(38)).apply { marginEnd = dp(8) })
        concRow.addView(btnSetConcurrency)
        queueInner.addView(concRow)
        queueCard.addView(queueInner)
        rootContainer.addView(queueCard, cardLp())

        // 5. Image & PDF Studio Analytics
        val imgCard = makeCard()
        val imgInner = makeInner()
        imgInner.addView(makeHeading("Image Studio Analytics (Sharp)"))
        txtImageStudioBody = makeBody("Loading Image Studio stats...")
        imgInner.addView(txtImageStudioBody)
        imgCard.addView(imgInner)
        rootContainer.addView(imgCard, cardLp())

        val pdfCard = makeCard()
        val pdfInner = makeInner()
        pdfInner.addView(makeHeading("PDF Studio Analytics (qpdf & Ghostscript)"))
        txtPdfStudioBody = makeBody("Loading PDF Studio stats...")
        pdfInner.addView(txtPdfStudioBody)
        pdfCard.addView(pdfInner)
        rootContainer.addView(pdfCard, cardLp())

        // 6. Storage Footprint & Quota
        val storeCard = makeCard()
        val storeInner = makeInner()
        storeInner.addView(makeHeading("Application Storage Footprint & Quota"))
        txtStorageBody = makeBody("Calculating uploads, processed & thumbnail footprint...")
        storeInner.addView(txtStorageBody)
        val quotaRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(8), 0, 0)
        }
        quotaRow.addView(makeBody("Max Quota MB (0=∞):").apply { setPadding(0, 0, dp(8), 0) })
        edtStorageQuota = makeCompactNumberInput("0", 90)
        btnSetStorageQuota = DynamicActionExecutor.createCompactActionButton(this, "Set Quota").apply {
            setOnClickListener { updateStorageQuota() }
        }
        quotaRow.addView(edtStorageQuota, LinearLayout.LayoutParams(dp(92), dp(38)).apply { marginEnd = dp(8) })
        quotaRow.addView(btnSetStorageQuota)
        storeInner.addView(quotaRow)
        storeCard.addView(storeInner)
        rootContainer.addView(storeCard, cardLp())

        // 7. System Warnings & Errors
        val warnCard = makeCard()
        val warnInner = makeInner()
        val warnHdr = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val warnLeft = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(8) }
        }
        warnLeft.addView(makeHeading("System Warnings & Errors"))
        txtWarningsBadge = makeBody("0 Issue(s)")
        warnLeft.addView(txtWarningsBadge)
        btnClearWarnings = DynamicActionExecutor.createCompactActionButton(this, "Clear Warnings").apply {
            setOnClickListener { clearWarnings() }
        }
        warnHdr.addView(warnLeft)
        warnHdr.addView(btnClearWarnings)
        warnInner.addView(warnHdr)
        warningsContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(6), 0, 0)
        }
        warnInner.addView(warningsContainer)
        warnCard.addView(warnInner)
        rootContainer.addView(warnCard, cardLp())

        // 8. Guest Access & Upload Quota Control
        val guestCard = makeCard()
        val guestInner = makeInner()
        val guestHdr = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        guestHdr.addView(makeHeading("Guest Access & Upload Quota").apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(8) }
        })
        btnForceLogoutGuests = DynamicActionExecutor.createCompactActionButton(this, "Force Logout").apply {
            setOnClickListener { forceLogoutGuests() }
        }
        guestHdr.addView(btnForceLogoutGuests)
        guestInner.addView(guestHdr)
        txtGuestSummary = makeBody("Loading guest policy...")
        guestInner.addView(txtGuestSummary)

        val guestToggleRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(8), 0, 0)
        }
        btnGuestEnable = DynamicActionExecutor.createStyledButton(this, UiButtonSpec(label = "Enable Guest", style = "outlined")).apply {
            textSize = 12f
            minHeight = dp(36)
            minimumHeight = dp(36)
            setOnClickListener { updateGuestLimits(allowGuest = true) }
        }
        btnGuestDisable = DynamicActionExecutor.createStyledButton(this, UiButtonSpec(label = "Disable Guest", style = "outlined")).apply {
            textSize = 12f
            minHeight = dp(36)
            minimumHeight = dp(36)
            setOnClickListener { updateGuestLimits(allowGuest = false) }
        }
        guestToggleRow.addView(btnGuestEnable, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(5) })
        guestToggleRow.addView(btnGuestDisable, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = dp(5) })
        guestInner.addView(guestToggleRow)

        val gConcRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(8), 0, 0)
        }
        gConcRow.addView(makeBody("Max Guest Concurrent Jobs:").apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            setPadding(0, 0, dp(6), 0)
        })
        edtGuestConcurrent = makeCompactNumberInput("1", 60)
        btnSetGuestConcurrent = DynamicActionExecutor.createCompactActionButton(this, "Set").apply {
            setOnClickListener {
                val v = edtGuestConcurrent?.text?.toString()?.trim()?.toIntOrNull() ?: 1
                updateGuestLimits(maxConcurrent = v)
            }
        }
        gConcRow.addView(edtGuestConcurrent, LinearLayout.LayoutParams(dp(60), dp(36)).apply { marginEnd = dp(8) })
        gConcRow.addView(btnSetGuestConcurrent)
        guestInner.addView(gConcRow)

        val gSizeRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(8), 0, 0)
        }
        gSizeRow.addView(makeBody("Guest Max MB (0=∞):").apply { setPadding(0, 0, dp(6), 0) })
        edtGuestMaxMb = makeCompactNumberInput("100", 85)
        btnSetGuestMaxMb = DynamicActionExecutor.createCompactActionButton(this, "Set Limit").apply {
            setOnClickListener {
                val raw = edtGuestMaxMb?.text?.toString()?.trim() ?: "100"
                val v = raw.toDoubleOrNull() ?: 0.0
                updateGuestLimits(maxUploadMb = v)
            }
        }
        gSizeRow.addView(edtGuestMaxMb, LinearLayout.LayoutParams(0, dp(36), 1f).apply { marginEnd = dp(8) })
        gSizeRow.addView(btnSetGuestMaxMb)
        guestInner.addView(gSizeRow)

        val presetRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(8), 0, 0)
        }
        listOf("No Upload" to "no-upload", "100MB" to 100, "500MB" to 500, "2GB" to 2048, "∞" to 0).forEachIndexed { i, (lbl, valAny) ->
            val pBtn = DynamicActionExecutor.createStyledButton(this, UiButtonSpec(label = lbl, style = "outlined")).apply {
                textSize = 11f
                minWidth = 0
                minimumWidth = 0
                minHeight = dp(32)
                minimumHeight = dp(32)
                setPadding(dp(4), dp(2), dp(4), dp(2))
                setOnClickListener { updateGuestLimits(maxUploadMb = valAny) }
            }
            presetRow.addView(pBtn, LinearLayout.LayoutParams(0, dp(32), 1f).apply {
                if (i > 0) marginStart = dp(3)
                if (i < 4) marginEnd = dp(3)
            })
        }
        guestInner.addView(presetRow)
        txtGuestFeedback = makeBody("")
        guestInner.addView(txtGuestFeedback)
        guestCard.addView(guestInner)
        rootContainer.addView(guestCard, cardLp())

        // 9. Admin Sessions & Multi-Login Control
        val adminCard = makeCard()
        val adminInner = makeInner()
        val adminHdr = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        adminHdr.addView(makeHeading("Admin Sessions & Multi-Login").apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(8) }
        })
        btnForceLogoutOtherAdmins = DynamicActionExecutor.createCompactActionButton(this, "Logout Others").apply {
            setOnClickListener { forceLogoutAdmins("others") }
        }
        btnForceLogoutAllAdmins = DynamicActionExecutor.createCompactActionButton(this, "Logout All").apply {
            setOnClickListener { forceLogoutAdmins("all") }
        }
        adminHdr.addView(btnForceLogoutOtherAdmins, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginEnd = dp(6) })
        adminHdr.addView(btnForceLogoutAllAdmins)
        adminInner.addView(adminHdr)
        txtAdminSummary = makeBody("Loading admin sessions summary...")
        adminInner.addView(txtAdminSummary)

        val adminLimitRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(8), 0, 0)
        }
        adminLimitRow.addView(makeBody("Max Logins (0=∞):").apply { setPadding(0, 0, dp(8), 0) })
        edtAdminMaxSessions = makeCompactNumberInput("0", 70)
        btnSetAdminMaxSessions = DynamicActionExecutor.createCompactActionButton(this, "Set Limit").apply {
            setOnClickListener {
                val n = edtAdminMaxSessions?.text?.toString()?.trim()?.toIntOrNull() ?: 0
                updateAdminMaxSessions(n)
            }
        }
        adminLimitRow.addView(edtAdminMaxSessions, LinearLayout.LayoutParams(dp(72), dp(36)).apply { marginEnd = dp(8) })
        adminLimitRow.addView(btnSetAdminMaxSessions)
        adminInner.addView(adminLimitRow)

        val credTitle = TextView(this).apply {
            text = "Change Admin Password / Username"
            textSize = 13f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(ContextCompat.getColor(this@LiveAnalyticsActivity, R.color.text_primary))
            setPadding(0, dp(12), 0, dp(4))
        }
        adminInner.addView(credTitle)
        edtCurrentPwd = makeTextInput("Current password", true)
        edtNewUsername = makeTextInput("New username (optional)", false)
        edtNewPwd = makeTextInput("New password (min 6 chars)", true)
        adminInner.addView(edtCurrentPwd, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(40)).apply { topMargin = dp(4) })
        adminInner.addView(edtNewUsername, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(40)).apply { topMargin = dp(6) })
        adminInner.addView(edtNewPwd, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(40)).apply { topMargin = dp(6) })

        val credActionRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(8), 0, 0)
        }
        chkLogoutOthers = CheckBox(this).apply {
            text = "Logout other admins"
            textSize = 12f
            setTextColor(ContextCompat.getColor(this@LiveAnalyticsActivity, R.color.text_secondary))
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        btnChangeCreds = DynamicActionExecutor.createCompactActionButton(this, "Update").apply {
            setOnClickListener { changeAdminCredentials() }
        }
        credActionRow.addView(chkLogoutOthers)
        credActionRow.addView(btnChangeCreds)
        adminInner.addView(credActionRow)
        txtAdminFeedback = makeBody("")
        adminInner.addView(txtAdminFeedback)
        adminCard.addView(adminInner)
        rootContainer.addView(adminCard, cardLp())

        // 10. Live Active Sessions Viewer
        val sessCard = makeCard()
        val sessInner = makeInner()
        val sessHdr = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val sessLeft = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(8) }
        }
        sessLeft.addView(makeHeading("Live Active Sessions (Admin & Guest)"))
        txtSessionsBadge = makeBody("0 active")
        sessLeft.addView(txtSessionsBadge)
        btnRefreshSessions = DynamicActionExecutor.createCompactActionButton(this, "Refresh").apply {
            setOnClickListener { fetchSessionsOnly(showWorking = true) }
        }
        sessHdr.addView(sessLeft)
        sessHdr.addView(btnRefreshSessions)
        sessInner.addView(sessHdr)
        sessionsContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(6), 0, 0)
        }
        sessInner.addView(sessionsContainer)
        sessCard.addView(sessInner)
        rootContainer.addView(sessCard, cardLp())

        // 11. System Capabilities & Native Tools Matrix (Read-only, SYSTEM vs USER badges)
        val capsCard = makeCard()
        val capsInner = makeInner()
        capsInner.addView(makeHeading("System Capabilities & Native Tools"))
        txtCapsBadge = makeBody("Probing native engines...")
        capsInner.addView(txtCapsBadge)
        capsContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(6), 0, 0)
        }
        capsInner.addView(capsContainer)
        capsCard.addView(capsInner)
        rootContainer.addView(capsCard, cardLp())
    }

    private fun fetchAllData(showWorkingState: Boolean) {
        if (isFetching && !showWorkingState) return
        lifecycleScope.launch {
            isFetching = true
            val btn = btnRefreshNow
            if (showWorkingState && btn != null) {
                DynamicActionExecutor.setActionPhase(this@LiveAnalyticsActivity, btn, ActionButtonPhase.WORKING_BLUE, "Refreshing...")
            }
            try {
                LocalStudioApiClient.ensureServerRunning(this@LiveAnalyticsActivity)
                val ts = System.currentTimeMillis()
                coroutineScope {
                    val statsDef = async { runCatching { LocalStudioApiClient.requestJson("GET", "/api/analytics/stats?t=$ts") } }
                    val sessDef = async { runCatching { LocalStudioApiClient.requestJson("GET", "/api/analytics/sessions?t=$ts") } }
                    val capDef = async { runCatching { LocalStudioApiClient.requestJson("GET", "/api/system/capabilities") } }

                    statsDef.await().getOrThrow().let { renderStats(it) }
                    sessDef.await().onSuccess { renderSessions(it.optJSONArray("sessions") ?: JSONArray()) }
                    capDef.await().onSuccess { it.optJSONObject("capabilities")?.let { c -> renderCapabilities(c) } }
                }
            } catch (e: Exception) {
                txtHeaderStatus?.text = "Server unavailable: ${e.message}"
                if (showWorkingState) {
                    Toast.makeText(this@LiveAnalyticsActivity, e.message ?: "Failed to load analytics", Toast.LENGTH_LONG).show()
                }
            } finally {
                isFetching = false
                if (showWorkingState && btn != null) {
                    DynamicActionExecutor.setActionPhase(this@LiveAnalyticsActivity, btn, ActionButtonPhase.IDLE, "Refresh")
                }
            }
        }
    }

    private fun fetchSessionsOnly(showWorking: Boolean) {
        lifecycleScope.launch {
            val btn = btnRefreshSessions
            if (showWorking && btn != null) {
                DynamicActionExecutor.setActionPhase(this@LiveAnalyticsActivity, btn, ActionButtonPhase.WORKING_BLUE, "Loading...")
            }
            try {
                LocalStudioApiClient.ensureServerRunning(this@LiveAnalyticsActivity)
                val sessRes = LocalStudioApiClient.requestJson("GET", "/api/analytics/sessions?t=${System.currentTimeMillis()}")
                renderSessions(sessRes.optJSONArray("sessions") ?: JSONArray())
            } catch (e: Exception) {
                Toast.makeText(this@LiveAnalyticsActivity, e.message, Toast.LENGTH_SHORT).show()
            } finally {
                if (showWorking && btn != null) {
                    DynamicActionExecutor.setActionPhase(this@LiveAnalyticsActivity, btn, ActionButtonPhase.IDLE, "Refresh")
                }
            }
        }
    }

    private fun renderStats(data: JSONObject) {
        val srv = data.optJSONObject("server") ?: JSONObject()
        val proc = data.optJSONObject("processing") ?: JSONObject()
        val ffm = data.optJSONObject("ffmpeg") ?: JSONObject()
        val img = data.optJSONObject("image") ?: JSONObject()
        val pdf = data.optJSONObject("pdf") ?: JSONObject()
        val storage = data.optJSONObject("storage") ?: JSONObject()

        val uptimeSec = srv.optLong("uptimeSeconds", 0L)
        txtHeaderStatus?.text = "Online  •  Uptime: ${formatDuration(uptimeSec)}"

        // KPI 1: Jobs
        val comp = proc.optInt("completedJobs", 0)
        val total = proc.optInt("totalJobs", 0)
        val rate = if (total > 0) ((comp * 100.0) / total).roundToInt() else 100
        txtKpiCompleted?.text = comp.toString()
        txtKpiSuccessRate?.text = "Success: $rate% ($total total)"

        // KPI 2: Workers
        val activeW = ffm.optInt("activeWorkers", 0)
        val maxConc = ffm.optInt("maxConcurrency", 1)
        val queued = proc.optInt("queuedJobs", 0)
        txtKpiWorkers?.text = "$activeW / $maxConc"
        txtKpiQueued?.text = "$queued queued"
        if (edtConcurrency?.hasFocus() == false) {
            edtConcurrency?.setText(maxConc.toString())
        }

        // KPI 3: RAM
        val procMem = srv.optJSONObject("processMemory") ?: JSONObject()
        txtKpiRam?.text = procMem.optString("rssFormatted", "0 MB")
        txtKpiHeap?.text = "Heap: ${procMem.optString("heapUsedFormatted", "0 MB")}"

        // KPI 4: Storage
        val disk = storage.optJSONObject("diskStorage") ?: JSONObject()
        txtKpiFreeStorage?.text = disk.optString("freeFormatted", "0 GB")
        txtKpiTotalStorage?.text = "Total: ${disk.optString("totalFormatted", "0 GB")}"

        // Health card
        val sysMem = srv.optJSONObject("systemMemory") ?: JSONObject()
        val memPct = sysMem.optInt("usedPercent", 0).coerceIn(0, 100)
        ramProgress?.progress = memPct
        val envTag = if (srv.optBoolean("isAndroidApp", false)) "(Android App)" else if (srv.optBoolean("isTermux", false)) "(Termux)" else ""
        val batt = data.optJSONObject("battery")
        val battText = if (batt != null && batt.optBoolean("available", false)) {
            val pct = batt.optInt("percentage", 0)
            val st = batt.optString("status", "")
            val temp = if (!batt.isNull("temperatureC")) " · ${batt.optDouble("temperatureC")}°C" else ""
            "$pct% ($st$temp)"
        } else {
            "Not available"
        }
        txtHealthBody?.text =
            "Platform: ${srv.optString("platform", "linux")} $envTag\n" +
            "Node.js: ${srv.optString("nodeVersion", "-")}\n" +
            "System RAM Load: $memPct% (${sysMem.optString("freeFormatted", "0 MB")} free)\n" +
            "SQLite WAL: Healthy  •  Battery: $battText"

        // Queue & Media
        txtQueueBody?.text =
            "Queued Jobs: $queued  •  Active Processes: $activeW\n" +
            "Avg Processing Time: ${proc.optString("avgProcessingTimeSeconds", "0")}s\n" +
            "Processed Media Volume: ${proc.optString("totalProcessedMediaSize", "0 B")}"

        // Image Studio
        val imgState = if (img.optBoolean("isProcessing", false)) {
            "Active (${img.optString("currentOperation", "processing")})"
        } else {
            "Idle"
        }
        txtImageStudioBody?.text =
            "Status: $imgState\n" +
            "Processed: ${img.optInt("totalProcessed", 0)}  •  Failed: ${img.optInt("failed", 0)}\n" +
            "Avg Time: ${img.optString("avgProcessingTimeSeconds", "0")}s  •  Volume: ${img.optString("totalProcessedSize", "0 B")}"

        // PDF Studio
        val pdfState = if (pdf.optBoolean("isProcessing", false)) {
            "Active (${pdf.optString("currentTool", "processing")})"
        } else {
            "Idle"
        }
        txtPdfStudioBody?.text =
            "Status: $pdfState\n" +
            "Processed: ${pdf.optInt("totalProcessed", 0)}  •  Failed: ${pdf.optInt("failed", 0)}\n" +
            "Avg Time: ${pdf.optString("avgProcessingTimeSeconds", "0")}s  •  Volume: ${pdf.optString("totalProcessedSize", "0 B")}"

        // App Storage Breakdown & Quota
        val totalApp = storage.optJSONObject("totalAppStorage")?.optString("formatted", "0 B") ?: "0 B"
        val uploadsSz = storage.optJSONObject("tempUploads")?.optString("formatted", "0 B") ?: "0 B"
        val procSz = storage.optJSONObject("processed")?.optString("formatted", "0 B") ?: "0 B"
        val thumbsSz = storage.optJSONObject("tempThumbs")?.optString("formatted", "0 B") ?: "0 B"
        val quotaObj = data.optJSONObject("storageQuota")
        val quotaText = if (quotaObj != null && !quotaObj.optBoolean("isUnlimited", true)) {
            "${quotaObj.optDouble("maxStorageMb", 0.0).toInt()} MB"
        } else {
            "Unlimited"
        }
        if (quotaObj != null && edtStorageQuota?.hasFocus() == false) {
            val qVal = if (quotaObj.optBoolean("isUnlimited", true)) 0 else quotaObj.optDouble("maxStorageMb", 0.0).toInt()
            edtStorageQuota?.setText(qVal.toString())
        }
        txtStorageBody?.text =
            "App Storage Used: $totalApp (Quota: $quotaText)\n" +
            "Uploads: $uploadsSz  •  Processed: $procSz\n" +
            "Thumbnails: $thumbsSz  •  Retention: ${storage.optInt("retentionMinutes", 30)} min"

        // Warnings / Errors
        val recentErrs = proc.optJSONArray("recentErrors") ?: JSONArray()
        txtWarningsBadge?.text = "${recentErrs.length()} Issue(s)"
        renderWarnings(recentErrs)

        // Guest limits
        data.optJSONObject("guestLimits")?.let { gl ->
            val allow = gl.optBoolean("allowGuest", false)
            val isBlocked = gl.optBoolean("isUploadBlocked", false)
            val isUnlim = gl.optBoolean("isUnlimited", false)
            val maxMbLabel = when {
                isBlocked -> "No Upload (blocked)"
                isUnlim -> "Unlimited"
                else -> "${gl.optDouble("maxUploadMb", 100.0).toInt()} MB"
            }
            txtGuestSummary?.text =
                "Guest Login: ${if (allow) "Enabled" else "Disabled"}  •  Source: ${gl.optString("source", "default")}\n" +
                "Max Upload Limit: $maxMbLabel  •  Max Concurrent: ${gl.optInt("maxConcurrentJobs", 1)}"
            if (edtGuestConcurrent?.hasFocus() == false) {
                edtGuestConcurrent?.setText(gl.optInt("maxConcurrentJobs", 1).toString())
            }
            if (edtGuestMaxMb?.hasFocus() == false) {
                edtGuestMaxMb?.setText(
                    when {
                        isBlocked -> ""
                        isUnlim -> "0"
                        else -> gl.optDouble("maxUploadMb", 100.0).toInt().toString()
                    }
                )
            }
        }

        // Admin session limits
        data.optJSONObject("adminSessionLimits")?.let { al ->
            val unlim = al.optBoolean("isUnlimited", true)
            val maxSess = al.optInt("maxAdminSessions", 0)
            val activeCount = al.optInt("activeAdminSessions", 1)
            txtAdminSummary?.text =
                "Active Admin Logins: $activeCount  •  Max Limit: ${if (unlim) "Unlimited" else "$maxSess devices"}\n" +
                "Source: ${al.optString("source", "default")}"
            if (edtAdminMaxSessions?.hasFocus() == false) {
                edtAdminMaxSessions?.setText(if (unlim) "0" else maxSess.toString())
            }
        }
    }

    private fun renderWarnings(arr: JSONArray) {
        val c = warningsContainer ?: return
        c.removeAllViews()
        if (arr.length() == 0) {
            c.addView(makeBody("No recent warnings or errors. Server is running smoothly."))
            return
        }
        for (i in 0 until minOf(10, arr.length())) {
            val err = arr.optJSONObject(i) ?: continue
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                background = ContextCompat.getDrawable(this@LiveAnalyticsActivity, R.drawable.bg_surface_rounded)
                setPadding(dp(10), dp(8), dp(10), dp(8))
            }
            row.addView(TextView(this).apply {
                text = "${err.optString("name", "Job issue")} (${err.optString("operation", "process")})"
                textSize = 12.5f
                setTypeface(typeface, Typeface.BOLD)
                setTextColor(ContextCompat.getColor(this@LiveAnalyticsActivity, R.color.text_primary))
            })
            row.addView(TextView(this).apply {
                text = err.optString("error", "Interrupted or failed")
                textSize = 11.5f
                setTextColor(ContextCompat.getColor(this@LiveAnalyticsActivity, R.color.status_red))
                setPadding(0, dp(2), 0, 0)
            })
            c.addView(row, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(6)
            })
        }
    }

    private fun renderSessions(arr: JSONArray) {
        txtSessionsBadge?.text = "${arr.length()} active session(s)"
        val c = sessionsContainer ?: return
        c.removeAllViews()
        if (arr.length() == 0) {
            c.addView(makeBody("No active Admin or Guest sessions."))
            return
        }
        for (i in 0 until arr.length()) {
            val s = arr.optJSONObject(i) ?: continue
            val sid = s.optString("sessionId", "")
            val role = s.optString("role", "guest").uppercase()
            val user = s.optString("username", role)
            val isCur = s.optBoolean("isCurrent", false)
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                background = ContextCompat.getDrawable(this@LiveAnalyticsActivity, R.drawable.bg_surface_rounded)
                setPadding(dp(10), dp(8), dp(10), dp(8))
            }
            val infoCol = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(8) }
            }
            infoCol.addView(TextView(this).apply {
                text = "$role · $user${if (isCur) " (This Device)" else ""}"
                textSize = 12.5f
                setTypeface(typeface, Typeface.BOLD)
                setTextColor(ContextCompat.getColor(this@LiveAnalyticsActivity, R.color.text_primary))
            })
            infoCol.addView(TextView(this).apply {
                text = "ID: $sid"
                textSize = 11f
                setTextColor(ContextCompat.getColor(this@LiveAnalyticsActivity, R.color.text_secondary))
            })
            row.addView(infoCol)
            if (sid.isNotBlank()) {
                val kickBtn = DynamicActionExecutor.createCompactActionButton(this, if (isCur) "Logout" else "Kick").apply {
                    setOnClickListener { kickSession(sid, this) }
                }
                row.addView(kickBtn)
            }
            c.addView(row, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(6)
            })
        }
    }

    private fun renderCapabilities(caps: JSONObject) {
        val c = capsContainer ?: return
        c.removeAllViews()

        val items = mutableListOf<Triple<String, JSONObject, String>>()
        listOf(
            "Node.js" to "nodejs",
            "SQLite (WAL)" to "sqlite",
            "Sharp" to "sharp",
            "Sharp WASM" to "sharpWasm"
        ).forEach { (label, key) ->
            caps.optJSONObject(key)?.let { items.add(Triple(label, it, "system")) }
        }

        val dynArr = caps.optJSONArray("dynamicTools")
        if (dynArr != null && dynArr.length() > 0) {
            for (i in 0 until dynArr.length()) {
                val obj = dynArr.optJSONObject(i) ?: continue
                if (obj.optString("id", "").equals("node", ignoreCase = true)) continue
                items.add(Triple(obj.optString("label", obj.optString("id", "tool")), obj, obj.optString("toolType", "system")))
            }
        } else {
            listOf(
                "FFmpeg" to "ffmpeg",
                "FFprobe" to "ffprobe",
                "qpdf" to "qpdf",
                "Ghostscript" to "ghostscript",
                "Poppler" to "poppler",
                "pdftoppm" to "pdftoppm",
                "pdfinfo" to "pdfinfo"
            ).forEach { (label, key) ->
                caps.optJSONObject(key)?.let { items.add(Triple(label, it, it.optString("toolType", "system"))) }
            }
        }

        val readyCount = items.count { (_, obj, _) -> obj.optBoolean("available", false) }
        txtCapsBadge?.text = "$readyCount/${items.size} Engines & Tools Ready"

        for ((label, obj, toolType) in items) {
            val ok = obj.optBoolean("available", false)
            val rawVer = obj.optString("version", "").trim()
            val verLabel = when {
                rawVer.isNotEmpty() && !rawVer.equals("null", true) -> "v${rawVer.removePrefix("v")}"
                ok -> "Ready"
                else -> "Not installed"
            }

            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                background = ContextCompat.getDrawable(this@LiveAnalyticsActivity, R.drawable.bg_surface_rounded)
                setPadding(dp(10), dp(8), dp(10), dp(8))
            }
            val leftRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(8) }
            }
            leftRow.addView(TextView(this).apply {
                text = label
                textSize = 13f
                setTypeface(typeface, Typeface.BOLD)
                setTextColor(ContextCompat.getColor(this@LiveAnalyticsActivity, R.color.text_primary))
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginEnd = dp(6) }
            })
            val isUser = toolType.equals("user", ignoreCase = true)
            val badgeFg = if (isUser) {
                ContextCompat.getColor(this@LiveAnalyticsActivity, R.color.selected_fg)
            } else {
                Color.WHITE
            }
            leftRow.addView(TextView(this).apply {
                text = if (isUser) "USER" else "SYSTEM"
                textSize = 9.5f
                setTypeface(typeface, Typeface.BOLD)
                setTextColor(badgeFg)
                background = GradientDrawable().apply {
                    setColor(ContextCompat.getColor(this@LiveAnalyticsActivity, if (isUser) R.color.selected_bg else R.color.action_restart_blue))
                    cornerRadius = dp(5).toFloat()
                }
                setPadding(dp(6), dp(2), dp(6), dp(2))
            })
            row.addView(leftRow)
            row.addView(TextView(this).apply {
                text = "${if (ok) "✓ " else "✕ "}$verLabel"
                textSize = 12f
                setTypeface(typeface, Typeface.BOLD)
                setTextColor(ContextCompat.getColor(this@LiveAnalyticsActivity, if (ok) R.color.status_green else R.color.status_red))
            })
            c.addView(row, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(5)
            })
        }
    }

    private fun runCleanup() {
        val btn = btnCleanupNow ?: return
        lifecycleScope.launch {
            DynamicActionExecutor.setActionPhase(this@LiveAnalyticsActivity, btn, ActionButtonPhase.WORKING_GREEN, "Cleaning...")
            try {
                LocalStudioApiClient.ensureServerRunning(this@LiveAnalyticsActivity)
                val res = LocalStudioApiClient.requestJson("POST", "/api/cleanup/run", JSONObject())
                Toast.makeText(this@LiveAnalyticsActivity, "Cleanup done: ${res.optInt("totalDeleted", 0)} files deleted", Toast.LENGTH_SHORT).show()
                fetchAllData(showWorkingState = false)
            } catch (e: Exception) {
                Toast.makeText(this@LiveAnalyticsActivity, e.message, Toast.LENGTH_SHORT).show()
            } finally {
                DynamicActionExecutor.setActionPhase(this@LiveAnalyticsActivity, btn, ActionButtonPhase.IDLE, "Cleanup")
            }
        }
    }

    private fun updateConcurrency() {
        val btn = btnSetConcurrency ?: return
        val limit = edtConcurrency?.text?.toString()?.trim()?.toIntOrNull() ?: 1
        lifecycleScope.launch {
            DynamicActionExecutor.setActionPhase(this@LiveAnalyticsActivity, btn, ActionButtonPhase.WORKING_BLUE, "Saving...")
            try {
                LocalStudioApiClient.ensureServerRunning(this@LiveAnalyticsActivity)
                LocalStudioApiClient.requestJson("POST", "/api/queue/concurrency", JSONObject().put("limit", limit.coerceIn(1, 10)))
                Toast.makeText(this@LiveAnalyticsActivity, "Concurrency updated", Toast.LENGTH_SHORT).show()
                fetchAllData(showWorkingState = false)
            } catch (e: Exception) {
                Toast.makeText(this@LiveAnalyticsActivity, e.message, Toast.LENGTH_LONG).show()
            } finally {
                DynamicActionExecutor.setActionPhase(this@LiveAnalyticsActivity, btn, ActionButtonPhase.IDLE, "Set")
            }
        }
    }

    private fun updateStorageQuota() {
        val btn = btnSetStorageQuota ?: return
        val mb = edtStorageQuota?.text?.toString()?.trim()?.toDoubleOrNull() ?: 0.0
        lifecycleScope.launch {
            DynamicActionExecutor.setActionPhase(this@LiveAnalyticsActivity, btn, ActionButtonPhase.WORKING_BLUE, "Saving...")
            try {
                LocalStudioApiClient.ensureServerRunning(this@LiveAnalyticsActivity)
                val res = LocalStudioApiClient.requestJson("POST", "/api/analytics/storage-quota", JSONObject().put("maxStorageMb", mb))
                Toast.makeText(this@LiveAnalyticsActivity, res.optString("message", "Storage quota saved"), Toast.LENGTH_SHORT).show()
                fetchAllData(showWorkingState = false)
            } catch (e: Exception) {
                Toast.makeText(this@LiveAnalyticsActivity, e.message, Toast.LENGTH_LONG).show()
            } finally {
                DynamicActionExecutor.setActionPhase(this@LiveAnalyticsActivity, btn, ActionButtonPhase.IDLE, "Set Quota")
            }
        }
    }

    private fun clearWarnings() {
        val btn = btnClearWarnings ?: return
        lifecycleScope.launch {
            DynamicActionExecutor.setActionPhase(this@LiveAnalyticsActivity, btn, ActionButtonPhase.WORKING_BLUE, "Clearing...")
            try {
                LocalStudioApiClient.ensureServerRunning(this@LiveAnalyticsActivity)
                LocalStudioApiClient.requestJson("POST", "/api/analytics/clear-errors", JSONObject())
                fetchAllData(showWorkingState = false)
                Toast.makeText(this@LiveAnalyticsActivity, "Warnings cleared", Toast.LENGTH_SHORT).show()
            } catch (e: Exception) {
                Toast.makeText(this@LiveAnalyticsActivity, e.message, Toast.LENGTH_SHORT).show()
            } finally {
                DynamicActionExecutor.setActionPhase(this@LiveAnalyticsActivity, btn, ActionButtonPhase.IDLE, "Clear Warnings")
            }
        }
    }

    private fun updateGuestLimits(allowGuest: Boolean? = null, maxConcurrent: Int? = null, maxUploadMb: Any? = null) {
        lifecycleScope.launch {
            try {
                LocalStudioApiClient.ensureServerRunning(this@LiveAnalyticsActivity)
                val body = JSONObject()
                if (allowGuest != null) body.put("allowGuest", allowGuest)
                if (maxConcurrent != null) body.put("maxConcurrentJobs", maxConcurrent)
                if (maxUploadMb != null) body.put("maxUploadMb", maxUploadMb)
                val res = LocalStudioApiClient.requestJson("POST", "/api/analytics/guest-limits", body)
                txtGuestFeedback?.text = res.optString("message", "Guest settings updated.")
                fetchAllData(showWorkingState = false)
            } catch (e: Exception) {
                txtGuestFeedback?.text = "Error: ${e.message}"
            }
        }
    }

    private fun forceLogoutGuests() {
        val btn = btnForceLogoutGuests ?: return
        AlertDialog.Builder(this)
            .setTitle("Force Logout All Guests?")
            .setMessage("Immediately logs out active guests and stops active guest jobs.")
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Force Logout") { _, _ ->
                lifecycleScope.launch {
                    DynamicActionExecutor.setActionPhase(this@LiveAnalyticsActivity, btn, ActionButtonPhase.WORKING_BLUE, "Logging out...")
                    try {
                        LocalStudioApiClient.ensureServerRunning(this@LiveAnalyticsActivity)
                        val res = LocalStudioApiClient.requestJson("POST", "/api/analytics/force-logout-guests", JSONObject())
                        txtGuestFeedback?.text = res.optString("message", "All guests logged out.")
                        fetchAllData(showWorkingState = false)
                    } catch (e: Exception) {
                        txtGuestFeedback?.text = "Error: ${e.message}"
                    } finally {
                        DynamicActionExecutor.setActionPhase(this@LiveAnalyticsActivity, btn, ActionButtonPhase.IDLE, "Force Logout")
                    }
                }
            }
            .show()
    }

    private fun updateAdminMaxSessions(limit: Int) {
        val btn = btnSetAdminMaxSessions ?: return
        lifecycleScope.launch {
            DynamicActionExecutor.setActionPhase(this@LiveAnalyticsActivity, btn, ActionButtonPhase.WORKING_BLUE, "Saving...")
            try {
                LocalStudioApiClient.ensureServerRunning(this@LiveAnalyticsActivity)
                val res = LocalStudioApiClient.requestJson("POST", "/api/analytics/admin-limits", JSONObject().put("maxAdminSessions", limit))
                txtAdminFeedback?.text = res.optString("message", "Admin session limit saved.")
                fetchAllData(showWorkingState = false)
            } catch (e: Exception) {
                txtAdminFeedback?.text = "Error: ${e.message}"
            } finally {
                DynamicActionExecutor.setActionPhase(this@LiveAnalyticsActivity, btn, ActionButtonPhase.IDLE, "Set Limit")
            }
        }
    }

    private fun forceLogoutAdmins(scope: String) {
        val btn = if (scope == "others") btnForceLogoutOtherAdmins else btnForceLogoutAllAdmins
        AlertDialog.Builder(this)
            .setTitle(if (scope == "others") "Logout Other Admins?" else "Force Logout ALL Admins?")
            .setMessage("Revoke active browser/remote admin login sessions.")
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Confirm") { _, _ ->
                lifecycleScope.launch {
                    btn?.let { DynamicActionExecutor.setActionPhase(this@LiveAnalyticsActivity, it, ActionButtonPhase.WORKING_BLUE, "Revoking...") }
                    try {
                        LocalStudioApiClient.ensureServerRunning(this@LiveAnalyticsActivity)
                        val res = LocalStudioApiClient.requestJson("POST", "/api/analytics/force-logout-admins", JSONObject().put("scope", scope))
                        txtAdminFeedback?.text = res.optString("message", "Admin sessions revoked.")
                        fetchAllData(showWorkingState = false)
                    } catch (e: Exception) {
                        txtAdminFeedback?.text = "Error: ${e.message}"
                    } finally {
                        btn?.let {
                            DynamicActionExecutor.setActionPhase(
                                this@LiveAnalyticsActivity,
                                it,
                                ActionButtonPhase.IDLE,
                                if (scope == "others") "Logout Others" else "Logout All"
                            )
                        }
                    }
                }
            }
            .show()
    }

    private fun changeAdminCredentials() {
        val btn = btnChangeCreds ?: return
        val cur = edtCurrentPwd?.text?.toString() ?: ""
        val newU = edtNewUsername?.text?.toString()?.trim() ?: ""
        val newP = edtNewPwd?.text?.toString() ?: ""
        if (cur.isBlank()) {
            txtAdminFeedback?.text = "Enter current admin password first."
            return
        }
        lifecycleScope.launch {
            DynamicActionExecutor.setActionPhase(this@LiveAnalyticsActivity, btn, ActionButtonPhase.WORKING_BLUE, "Saving...")
            try {
                LocalStudioApiClient.ensureServerRunning(this@LiveAnalyticsActivity)
                val body = JSONObject().put("currentPassword", cur)
                if (newU.isNotBlank()) body.put("newUsername", newU)
                if (newP.isNotBlank()) body.put("newPassword", newP)
                body.put("logoutOthers", chkLogoutOthers?.isChecked == true)
                val res = LocalStudioApiClient.requestJson("POST", "/api/auth/change-password", body)
                txtAdminFeedback?.text = res.optString("message", "Credentials updated.")
                edtCurrentPwd?.setText("")
                edtNewPwd?.setText("")
            } catch (e: Exception) {
                txtAdminFeedback?.text = "Error: ${e.message}"
            } finally {
                DynamicActionExecutor.setActionPhase(this@LiveAnalyticsActivity, btn, ActionButtonPhase.IDLE, "Update")
            }
        }
    }

    private fun kickSession(sid: String, btn: MaterialButton) {
        val originalLabel = btn.text?.toString() ?: "Kick"
        lifecycleScope.launch {
            DynamicActionExecutor.setActionPhase(this@LiveAnalyticsActivity, btn, ActionButtonPhase.WORKING_BLUE, "Removing...")
            try {
                LocalStudioApiClient.ensureServerRunning(this@LiveAnalyticsActivity)
                LocalStudioApiClient.requestJson("POST", "/api/analytics/sessions/$sid/kick", JSONObject())
                fetchSessionsOnly(showWorking = false)
            } catch (e: Exception) {
                Toast.makeText(this@LiveAnalyticsActivity, e.message, Toast.LENGTH_SHORT).show()
                DynamicActionExecutor.setActionPhase(this@LiveAnalyticsActivity, btn, ActionButtonPhase.IDLE, originalLabel)
            }
        }
    }

    private fun formatDuration(sec: Long): String {
        val h = sec / 3600
        val m = (sec % 3600) / 60
        val s = sec % 60
        return buildString {
            if (h > 0) append("${h}h ")
            if (m > 0 || h > 0) append("${m}m ")
            append("${s}s")
        }
    }

    private fun makeKpiCard(title: String): Triple<MaterialCardView, TextView, TextView> {
        val card = makeCard()
        val inner = makeInner()
        inner.addView(TextView(this).apply {
            text = title
            textSize = 11.5f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(ContextCompat.getColor(this@LiveAnalyticsActivity, R.color.text_secondary))
        })
        val valTxt = TextView(this).apply {
            text = "0"
            textSize = 20f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(ContextCompat.getColor(this@LiveAnalyticsActivity, R.color.text_primary))
            setPadding(0, dp(4), 0, dp(2))
        }
        val subTxt = TextView(this).apply {
            text = "-"
            textSize = 11f
            setTextColor(ContextCompat.getColor(this@LiveAnalyticsActivity, R.color.text_secondary))
        }
        inner.addView(valTxt)
        inner.addView(subTxt)
        card.addView(inner)
        return Triple(card, valTxt, subTxt)
    }

    private fun makeCompactNumberInput(defVal: String, widthDp: Int): EditText = EditText(this).apply {
        setText(defVal)
        inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
        textSize = 13f
        gravity = Gravity.CENTER
        setTextColor(ContextCompat.getColor(this@LiveAnalyticsActivity, R.color.text_primary))
        background = ContextCompat.getDrawable(this@LiveAnalyticsActivity, R.drawable.bg_surface_rounded)
        setPadding(dp(8), dp(4), dp(8), dp(4))
        minWidth = dp(widthDp)
    }

    private fun makeTextInput(hintText: String, password: Boolean): EditText = EditText(this).apply {
        hint = hintText
        inputType = if (password) {
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        } else {
            InputType.TYPE_CLASS_TEXT
        }
        textSize = 12.5f
        setTextColor(ContextCompat.getColor(this@LiveAnalyticsActivity, R.color.text_primary))
        setHintTextColor(ContextCompat.getColor(this@LiveAnalyticsActivity, R.color.text_secondary))
        background = ContextCompat.getDrawable(this@LiveAnalyticsActivity, R.drawable.bg_surface_rounded)
        setPadding(dp(10), dp(6), dp(10), dp(6))
    }

    private fun makeHeading(title: String): TextView = TextView(this).apply {
        text = title
        textSize = 14.5f
        setTypeface(typeface, Typeface.BOLD)
        setTextColor(ContextCompat.getColor(this@LiveAnalyticsActivity, R.color.text_primary))
    }

    private fun makeBody(msg: String): TextView = TextView(this).apply {
        text = msg
        textSize = 12f
        setTextColor(ContextCompat.getColor(this@LiveAnalyticsActivity, R.color.text_secondary))
        setPadding(0, dp(4), 0, 0)
    }

    private fun makeCard(): MaterialCardView = MaterialCardView(this).apply {
        setCardBackgroundColor(ContextCompat.getColor(this@LiveAnalyticsActivity, R.color.bg_card))
        strokeColor = ContextCompat.getColor(this@LiveAnalyticsActivity, R.color.stroke_subtle)
        strokeWidth = dp(1)
        radius = dp(14).toFloat()
    }

    private fun makeInner(): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(14), dp(12), dp(14), dp(12))
    }

    private fun cardLp(): LinearLayout.LayoutParams =
        LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = dp(10)
        }
}
