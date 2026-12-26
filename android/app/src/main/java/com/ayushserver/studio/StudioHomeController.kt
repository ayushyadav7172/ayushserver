package com.ayushserver.studio

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.os.Build
import android.os.Environment
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.AdapterView
import android.widget.LinearLayout
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.roundToInt

class StudioHomeController(
    private val context: Context,
    private val layoutInflater: LayoutInflater,
    private val scope: CoroutineScope,
    private val rootContainer: ViewGroup,
    private val host: DynamicHostCallbacks
) {
    private val prefs = ServerPreferences(context)
    private var schema: StudioUiSchema? = null

    private var latestAddresses: List<ServerAddressEntry> = emptyList()
    private var selectedIp: String = "127.0.0.1"
    private var suppressSpinnerCallback: Boolean = false
    private var lastAddressSignature: String = ""
    private var lastAddressesFetchedAtMs: Long = 0L
    private var lastStatusForAddresses: ServerStatus? = null
    private var lastRuntimeSummaryText: String = ""

    private var statusDot: View? = null
    private var txtStatusTitle: TextView? = null
    private var txtStatusDetail: TextView? = null
    private var txtWakeLockBadge: TextView? = null
    private var txtNetworkHint: TextView? = null
    private var spinnerAddress: Spinner? = null
    private var btnStart: MaterialButton? = null
    private var btnStop: MaterialButton? = null
    private var btnRestart: MaterialButton? = null
    private var btnWebFallback: MaterialButton? = null
    private var txtDynamicUiInfo: TextView? = null
    private var txtRuntimeSummary: TextView? = null
    private var btnSyncCard: MaterialButton? = null
    private var syncCardIdleLabel: String = "Sync Now"

    private fun dp(v: Int): Int = (v * context.resources.displayMetrics.density).roundToInt()

    fun bindSchema(uiSchema: StudioUiSchema) {
        this.schema = uiSchema
        buildUi()
        renderServerState(ServerStateBus.state.value)
        refreshRuntimeSummary()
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
        val s = schema ?: return
        val sha = ProjectCodeUpdater.getLocalCommitSha(context).ifBlank { "bundled" }.take(7)
        txtDynamicUiInfo?.text =
            "UI Schema: v${s.uiVersion} (${s.sourceLabel})\n" +
            "Project Commit: $sha (branch: main)\n" +
            "Changes pushed to app-ui/studio-ui.json on GitHub update the native UI immediately on Sync."
    }

    fun renderServerState(state: ServerUiState) {
        val (title, dotColor) = when (state.status) {
            ServerStatus.STOPPED -> "Stopped" to ContextCompat.getColor(context, R.color.status_red)
            ServerStatus.STARTING -> "Starting..." to ContextCompat.getColor(context, R.color.status_amber)
            ServerStatus.RUNNING -> "Running" to ContextCompat.getColor(context, R.color.status_green)
            ServerStatus.ERROR -> "Error" to ContextCompat.getColor(context, R.color.status_red)
        }

        statusDot?.let { ViewCompat.setBackgroundTintList(it, ColorStateList.valueOf(dotColor)) }
        txtStatusTitle?.text = title
        txtStatusDetail?.text = state.statusDetail

        val now = System.currentTimeMillis()
        if (state.status != lastStatusForAddresses || now - lastAddressesFetchedAtMs > 5_000L) {
            lastStatusForAddresses = state.status
            refreshIpv4Addresses(showToast = false)
        }

        txtWakeLockBadge?.text = if (state.wakeLockHeld) "WakeLock: Active" else "WakeLock: Idle"
        val canStart = state.status == ServerStatus.STOPPED || state.status == ServerStatus.ERROR
        val canStop = state.status == ServerStatus.RUNNING || state.status == ServerStatus.STARTING
        val canRestart = state.status == ServerStatus.RUNNING

        btnStart?.apply { isEnabled = canStart; alpha = if (canStart) 1f else 0.6f }
        btnStop?.apply { isEnabled = canStop; alpha = if (canStop) 1f else 0.6f }
        btnRestart?.apply { isEnabled = canRestart; alpha = if (canRestart) 1f else 0.6f }
        btnWebFallback?.apply { isEnabled = canRestart; alpha = if (canRestart) 1f else 0.6f }
    }

    fun refreshRuntimeSummary() {
        scope.launch {
            val summary = withContext(Dispatchers.IO) {
                val nativeDir = File(context.applicationInfo.nativeLibraryDir)
                val usrDir = TermuxAptUpdater.getUsrDir(context)
                val tools = DynamicToolsCatalog.loadTools(context)
                    .flatMap { it.binaries }
                    .joinToString("\n") { bin ->
                        val aptOk = File(usrDir, bin.usrRelPath).let { it.exists() && it.canExecute() }
                        val bundledOk = bin.bundledSo.isNotBlank() &&
                            File(nativeDir, bin.bundledSo).let { it.exists() && it.canExecute() }
                        val status = when {
                            aptOk -> "Ready (Termux APT)"
                            bundledOk -> "Ready (Bundled APK)"
                            else -> "Not installed (Update Manager)"
                        }
                        "• ${bin.shortName}: $status"
                    }

                val backendReady = BackendExtractor.isServerInstalled(context)
                val backendLabel = if (backendReady) {
                    "Ready (Files preserved)"
                } else if (BackendExtractor.hasBundledArchive(context)) {
                    "Bundled (Extracts on start)"
                } else {
                    "Not downloaded (Update Manager)"
                }

                val safCount = prefs.getSafFolders().size
                val allFiles = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    Environment.isExternalStorageManager()
                } else {
                    ContextCompat.checkSelfPermission(
                        context,
                        Manifest.permission.READ_EXTERNAL_STORAGE
                    ) == PackageManager.PERMISSION_GRANTED
                }
                val runtimePath = BackendExtractor.getRuntimeDataDir(context).absolutePath
                val modeTag = if (BuildConfig.IS_ULTRA_LITE) "Ultra-Lite" else "Full"
                "• Edition: $modeTag\n• Backend Bundle: $backendLabel\n$tools\n• Runtime Folder: $runtimePath\n• SAF Folders: $safCount granted\n• /sdcard All Files Access: ${if (allFiles) "Granted" else "Not granted (SAF available)"}"
            }
            if (summary != lastRuntimeSummaryText) {
                lastRuntimeSummaryText = summary
                txtRuntimeSummary?.text = summary
            }
        }
    }

    fun refreshIpv4Addresses(showToast: Boolean) {
        val port = prefs.port
        val allowLan = prefs.allowNetworkAccess
        scope.launch {
            val addresses = withContext(Dispatchers.IO) {
                NetworkAddressHelper.getAllIpv4Addresses(port)
            }
            latestAddresses = addresses
            lastAddressesFetchedAtMs = System.currentTimeMillis()

            val selectedIdx = addresses.indexOfFirst { it.ip == selectedIp }.takeIf { it >= 0 } ?: 0
            selectedIp = addresses[selectedIdx].ip

            val sig = "$allowLan|${addresses.joinToString(",") { "${it.ip}:${it.networkType}" }}"
            if (sig != lastAddressSignature || spinnerAddress?.adapter == null) {
                lastAddressSignature = sig
                suppressSpinnerCallback = true
                spinnerAddress?.adapter = AddressSpinnerAdapter(context, layoutInflater, addresses, allowLan)
                spinnerAddress?.setSelection(selectedIdx, false)
                suppressSpinnerCallback = false
            }

            updateNetworkHint(addresses[selectedIdx])
            if (showToast) {
                Toast.makeText(
                    context,
                    "Found ${addresses.size} IPv4 address(es).",
                    Toast.LENGTH_SHORT
                ).show()
            }
        }
    }

    private fun getSelectedAddress(fallbackList: List<ServerAddressEntry> = latestAddresses): ServerAddressEntry {
        val list = fallbackList.ifEmpty { NetworkAddressHelper.getAllIpv4Addresses(prefs.port) }
        val pos = spinnerAddress?.selectedItemPosition ?: 0
        return list.getOrNull(pos) ?: list.firstOrNull { it.ip == selectedIp } ?: list.first()
    }

    private fun updateNetworkHint(entry: ServerAddressEntry) {
        val allowLan = prefs.allowNetworkAccess
        val port = prefs.port
        txtNetworkHint?.text = when {
            !entry.isLoopback && !allowLan ->
                "LAN access is OFF in Settings — enable it to reach ${entry.ip}:$port from other devices"
            allowLan ->
                "LAN enabled (0.0.0.0:$port) • ${latestAddresses.size} IPv4 address(es) available"
            else ->
                "Loopback 127.0.0.1:$port (Cloudflare Tunnel compatible) • ${latestAddresses.size} IPv4 detected"
        }
    }

    private fun buildUi() {
        val s = schema ?: return
        rootContainer.removeAllViews()
        statusDot = null
        txtStatusTitle = null
        txtStatusDetail = null
        txtWakeLockBadge = null
        txtNetworkHint = null
        spinnerAddress = null
        btnStart = null
        btnStop = null
        btnRestart = null
        btnWebFallback = null
        txtDynamicUiInfo = null
        txtRuntimeSummary = null
        btnSyncCard = null
        lastAddressSignature = ""
        lastRuntimeSummaryText = ""

        val radiusPx = dp(s.theme.cardCornerRadiusDp.roundToInt()).toFloat()

        s.home.blocks.filter { it.visible }.forEachIndexed { idx, block ->
            val topGap = if (idx == 0) 0 else dp(12)
            when (block.type) {
                "server_status" -> rootContainer.addView(buildServerStatusCard(block, radiusPx), blockLp(topGap))
                "server_actions" -> rootContainer.addView(buildButtonRow(block), blockLp(dp(14)))
                "button_row" -> rootContainer.addView(buildButtonRow(block), blockLp(dp(10)))
                "sync_card" -> rootContainer.addView(buildSyncCard(block, radiusPx), blockLp(dp(14)))
                "runtime_card" -> rootContainer.addView(buildRuntimeCard(block, radiusPx), blockLp(dp(14)))
                "info_banner" -> rootContainer.addView(buildInfoBanner(block, radiusPx), blockLp(dp(12)))
                "api_card" -> rootContainer.addView(buildApiCard(block, radiusPx), blockLp(dp(12)))
            }
        }
    }

    private fun buildServerStatusCard(block: UiDynamicBlock, radiusPx: Float): View {
        val card = makeCard(radiusPx)
        val inner = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(16), dp(16), dp(16))
        }

        val headerRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        statusDot = View(context).apply {
            background = ContextCompat.getDrawable(context, R.drawable.shape_status_dot)
            layoutParams = LinearLayout.LayoutParams(dp(12), dp(12))
        }
        txtStatusTitle = TextView(context).apply {
            text = "Stopped"
            textSize = 18f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(ContextCompat.getColor(context, R.color.text_primary))
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginStart = dp(10)
            }
        }
        txtWakeLockBadge = TextView(context).apply {
            text = "WakeLock: Idle"
            textSize = 11f
            setTextColor(ContextCompat.getColor(context, R.color.text_secondary))
            background = ContextCompat.getDrawable(context, R.drawable.bg_surface_rounded)
            setPadding(dp(10), dp(4), dp(10), dp(4))
        }
        headerRow.addView(statusDot)
        headerRow.addView(txtStatusTitle)
        headerRow.addView(txtWakeLockBadge)
        inner.addView(headerRow)

        txtStatusDetail = TextView(context).apply {
            text = "Server is stopped"
            textSize = 13f
            setTextColor(ContextCompat.getColor(context, R.color.text_secondary))
            setPadding(0, dp(8), 0, 0)
        }
        inner.addView(txtStatusDetail)

        val showAddress = (block.config["showAddressControls"] as? Boolean) ?: true
        if (showAddress) {
            val urlHeader = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, dp(10), 0, 0)
            }
            urlHeader.addView(TextView(context).apply {
                text = "Select Server URL (IPv4)"
                textSize = 12f
                setTypeface(typeface, Typeface.BOLD)
                setTextColor(ContextCompat.getColor(context, R.color.text_secondary))
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            })
            val btnRefresh = MaterialButton(context, null, com.google.android.material.R.attr.borderlessButtonStyle).apply {
                text = "Refresh"
                textSize = 12f
                setTextColor(ContextCompat.getColor(context, R.color.accent_text))
                setPadding(dp(8), 0, dp(8), 0)
                minWidth = 0
                minimumWidth = 0
                setOnClickListener { refreshIpv4Addresses(showToast = true) }
            }
            urlHeader.addView(btnRefresh, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(28)))
            inner.addView(urlHeader)

            spinnerAddress = Spinner(context).apply {
                background = ContextCompat.getDrawable(context, R.drawable.bg_surface_rounded)
                setPopupBackgroundResource(R.color.bg_secondary)
                onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
                    override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                        if (suppressSpinnerCallback) return
                        val entry = latestAddresses.getOrNull(position) ?: return
                        selectedIp = entry.ip
                        updateNetworkHint(entry)
                    }
                    override fun onNothingSelected(parent: AdapterView<*>?) {}
                }
            }
            inner.addView(
                spinnerAddress,
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    topMargin = dp(4)
                }
            )

            val addrBtnRow = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                setPadding(0, dp(8), 0, 0)
            }
            val btnCopy = DynamicActionExecutor.createStyledButton(
                context,
                UiButtonSpec(label = "Copy URL", style = "outlined")
            ).apply {
                textSize = 12f
                setOnClickListener { AddressUiHelper.copyUrlToClipboard(context, getSelectedAddress().url) }
            }
            val btnQr = DynamicActionExecutor.createStyledButton(
                context,
                UiButtonSpec(label = "QR Code", style = "tonal")
            ).apply {
                textSize = 12f
                setOnClickListener {
                    val addresses = latestAddresses.ifEmpty { NetworkAddressHelper.getAllIpv4Addresses(prefs.port) }
                    AddressUiHelper.showQrDialog(
                        context = context,
                        layoutInflater = layoutInflater,
                        initialEntry = getSelectedAddress(addresses),
                        addresses = addresses,
                        allowLan = prefs.allowNetworkAccess
                    )
                }
            }
            addrBtnRow.addView(btnCopy, LinearLayout.LayoutParams(0, dp(38), 1f).apply { marginEnd = dp(6) })
            addrBtnRow.addView(btnQr, LinearLayout.LayoutParams(0, dp(38), 1f).apply { marginStart = dp(6) })
            inner.addView(addrBtnRow)

            txtNetworkHint = TextView(context).apply {
                text = "Loopback only (Cloudflare Tunnel compatible)"
                textSize = 12f
                setTextColor(ContextCompat.getColor(context, R.color.text_secondary))
                setPadding(0, dp(6), 0, 0)
            }
            inner.addView(txtNetworkHint)
        }

        card.addView(inner)
        return card
    }

    private fun buildButtonRow(block: UiDynamicBlock): View {
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
        }
        val visibleButtons = block.buttons.filter { it.visible }
        visibleButtons.forEachIndexed { idx, spec ->
            val btn = DynamicActionExecutor.createStyledButton(context, spec).apply {
                setOnClickListener { DynamicActionExecutor.execute(context, scope, spec.action, host) }
            }
            when (spec.action.trim()) {
                "server:start" -> btnStart = btn
                "server:stop" -> btnStop = btn
                "server:restart" -> btnRestart = btn
                else -> if (spec.action.trim().startsWith("open_webview:")) btnWebFallback = btn
            }
            val lp = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, spec.weight).apply {
                if (idx > 0) marginStart = dp(6)
                if (idx < visibleButtons.size - 1) marginEnd = dp(6)
            }
            row.addView(btn, lp)
        }
        return row
    }

    private fun buildSyncCard(block: UiDynamicBlock, radiusPx: Float): View {
        val card = makeCard(radiusPx)
        val inner = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(16), dp(16), dp(16))
        }
        val btnSpec = block.buttons.firstOrNull() ?: UiButtonSpec(
            label = "Sync Now",
            style = "action_red",
            action = "sync_github"
        )
        syncCardIdleLabel = if (btnSpec.label.length > 16) "Sync Now" else btnSpec.label
        val hdrRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        hdrRow.addView(TextView(context).apply {
            text = block.title.ifBlank { "Dynamic UI & GitHub Live Sync" }
            textSize = 15f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(ContextCompat.getColor(context, R.color.text_primary))
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = dp(8)
            }
        })
        btnSyncCard = DynamicActionExecutor.createCompactActionButton(
            context,
            syncCardIdleLabel,
            idleGreen = true
        ).apply {
            setOnClickListener { DynamicActionExecutor.execute(context, scope, btnSpec.action, host) }
        }
        hdrRow.addView(btnSyncCard, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        inner.addView(hdrRow)

        txtDynamicUiInfo = TextView(context).apply {
            text = "Loading UI schema status..."
            textSize = 12f
            setTextColor(ContextCompat.getColor(context, R.color.text_secondary))
            setPadding(0, dp(6), 0, 0)
        }
        inner.addView(txtDynamicUiInfo)
        card.addView(inner)
        return card
    }

    private fun buildRuntimeCard(block: UiDynamicBlock, radiusPx: Float): View {
        val card = makeCard(radiusPx)
        val inner = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(16), dp(16), dp(16))
        }
        inner.addView(TextView(context).apply {
            text = block.title.ifBlank { "Embedded Runtime & Storage" }
            textSize = 15f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(ContextCompat.getColor(context, R.color.text_primary))
        })
        txtRuntimeSummary = TextView(context).apply {
            text = "Checking bundled engines..."
            textSize = 12f
            typeface = Typeface.MONOSPACE
            setTextColor(ContextCompat.getColor(context, R.color.text_secondary))
            setPadding(0, dp(8), 0, 0)
        }
        inner.addView(txtRuntimeSummary)
        card.addView(inner)
        return card
    }

    private fun buildInfoBanner(block: UiDynamicBlock, radiusPx: Float): View {
        val card = makeCard(radiusPx)
        val inner = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(14), dp(16), dp(14))
        }
        if (block.title.isNotBlank()) {
            inner.addView(TextView(context).apply {
                text = block.title
                textSize = 14.5f
                setTypeface(typeface, Typeface.BOLD)
                setTextColor(ContextCompat.getColor(context, R.color.accent_text))
            })
        }
        if (block.subtitle.isNotBlank()) {
            inner.addView(TextView(context).apply {
                text = block.subtitle
                textSize = 12.5f
                setTextColor(ContextCompat.getColor(context, R.color.text_secondary))
                setPadding(0, dp(4), 0, 0)
            })
        }
        if (block.buttons.isNotEmpty()) {
            inner.addView(buildButtonRow(block), LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(8)
            })
        }
        card.addView(inner)
        return card
    }

    private fun buildApiCard(block: UiDynamicBlock, radiusPx: Float): View {
        val card = makeCard(radiusPx)
        val inner = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(14), dp(16), dp(14))
        }
        val (hdrRow, btn) = run {
            val row = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            val title = TextView(context).apply {
                text = block.title.ifBlank { "Live Status" }
                textSize = 15f
                setTypeface(typeface, Typeface.BOLD)
                setTextColor(ContextCompat.getColor(context, R.color.text_primary))
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginEnd = dp(8)
                }
            }
            val compactBtn = DynamicActionExecutor.createCompactActionButton(context, "Fetch")
            row.addView(title)
            row.addView(compactBtn)
            row to compactBtn
        }
        inner.addView(hdrRow)
        val txtBody = TextView(context).apply {
            text = block.subtitle.ifBlank { "Tap Fetch to load ${block.endpoint}" }
            textSize = 12f
            typeface = Typeface.MONOSPACE
            setTextColor(ContextCompat.getColor(context, R.color.text_secondary))
            setPadding(0, dp(6), 0, 0)
        }
        inner.addView(txtBody)
        btn.setOnClickListener {
            scope.launch {
                DynamicActionExecutor.setActionPhase(context, btn, ActionButtonPhase.WORKING_BLUE, "Loading...")
                try {
                    LocalStudioApiClient.ensureServerRunning(context)
                    val res = LocalStudioApiClient.requestJson("GET", block.endpoint)
                    txtBody.text = res.toString(2).take(600)
                } catch (e: Exception) {
                    txtBody.text = "Error: ${e.message}"
                } finally {
                    DynamicActionExecutor.setActionPhase(context, btn, ActionButtonPhase.IDLE, "Fetch")
                }
            }
        }
        card.addView(inner)
        return card
    }

    private fun makeCard(radiusPx: Float): MaterialCardView = MaterialCardView(context).apply {
        setCardBackgroundColor(ContextCompat.getColor(context, R.color.bg_card))
        strokeColor = ContextCompat.getColor(context, R.color.stroke_subtle)
        strokeWidth = dp(1)
        radius = radiusPx
    }

    private fun blockLp(topMarginPx: Int): LinearLayout.LayoutParams =
        LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = topMarginPx
        }
}
