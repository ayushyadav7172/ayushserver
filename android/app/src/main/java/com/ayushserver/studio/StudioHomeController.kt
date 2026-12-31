package com.ayushserver.studio

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.AdapterView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import com.ayushserver.studio.databinding.ViewShttpsHomeBinding
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.phlox.simpleserver.SHTTPSApp
import com.phlox.simpleserver.SHTTPSConfig
import com.phlox.simpleserver.auth.User
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.EnumSet
import java.util.Objects
import kotlin.math.roundToInt

class StudioHomeController(
    private val context: Context,
    private val layoutInflater: LayoutInflater,
    private val scope: CoroutineScope,
    private val rootContainer: ViewGroup,
    private val host: DynamicHostCallbacks,
    private val onRequestSafFolder: () -> Unit
) {
    private val prefs = ServerPreferences(context)
    private var schema: StudioUiSchema? = null
    private var homeBinding: ViewShttpsHomeBinding? = null

    private var latestAddresses: List<ServerAddressEntry> = emptyList()
    private var selectedIp: String = "127.0.0.1"
    private var suppressSpinnerCallback: Boolean = false
    private var lastAddressSignature: String = ""

    private var txtDynamicUiInfo: TextView? = null
    private var btnSyncCard: MaterialButton? = null
    private var syncCardIdleLabel: String = "Sync Now"

    private fun dp(v: Int): Int = (v * context.resources.displayMetrics.density).roundToInt()

    fun bindSchema(uiSchema: StudioUiSchema) {
        this.schema = uiSchema
        buildUi()
        renderSimpleServerState(SimpleServerStateBus.state.value)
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
            "Syncs SHTTPS Media Player & app UI directly from GitHub without rebuilding APK."
    }

    fun onSafTreePicked(treeUri: Uri) {
        val cfg = AyushServerApp.getShttpsConfig(context)
        cfg.setRootDir(treeUri.toString())
        homeBinding?.txtSimpleRootDir?.text = treeUri.toString()
        applyConfigAndRestartIfRunning("Root folder updated to SAF folder.")
    }

    fun renderSimpleServerState(state: SimpleServerUiState) {
        val b = homeBinding ?: return
        val (title, dotColorRes) = when (state.status) {
            ServerStatus.STOPPED -> "Stopped" to R.color.status_red
            ServerStatus.STARTING -> "Starting..." to R.color.status_amber
            ServerStatus.RUNNING -> "Running" to R.color.status_green
            ServerStatus.ERROR -> "Error" to R.color.status_red
        }

        ViewCompat.setBackgroundTintList(
            b.simpleStatusDot,
            ColorStateList.valueOf(ContextCompat.getColor(context, dotColorRes))
        )
        b.txtSimpleStatusTitle.text = title
        b.txtSimpleStatusDetail.text = state.statusDetail
        b.txtSimplePortBadge.text = "Port ${state.port}"

        val canStart = state.status == ServerStatus.STOPPED || state.status == ServerStatus.ERROR
        val canStop = state.status == ServerStatus.RUNNING || state.status == ServerStatus.STARTING
        val canRestart = state.status == ServerStatus.RUNNING

        b.btnSimpleStart.isEnabled = canStart
        b.btnSimpleStop.isEnabled = canStop
        b.btnSimpleRestart.isEnabled = canRestart
        b.btnOpenSimpleWebUi.isEnabled = canRestart
        b.btnOpenSimpleBrowser.isEnabled = canRestart

        // Keep only valid actions in the row, including during transitions.
        b.btnSimpleStart.visibility = if (canStart) View.VISIBLE else View.GONE
        b.btnSimpleStop.visibility = if (canStop) View.VISIBLE else View.GONE
        b.btnSimpleRestart.visibility = if (canRestart) View.VISIBLE else View.GONE
        b.btnOpenSimpleWebUi.visibility = if (canRestart) View.VISIBLE else View.GONE
        b.btnOpenSimpleBrowser.visibility = b.btnOpenSimpleWebUi.visibility

        if (state.status == ServerStatus.RUNNING || latestAddresses.isEmpty()) {
            refreshIpv4Addresses(showToast = false)
        }
    }

    fun refreshIpv4Addresses(showToast: Boolean) {
        val b = homeBinding ?: return
        val port = AyushServerApp.getShttpsConfig(context).port
        val allowLan = prefs.simpleServerAllowLan
        scope.launch {
            val addresses = withContext(Dispatchers.IO) {
                NetworkAddressHelper.getAllIpv4Addresses(port)
            }
            latestAddresses = addresses
            val selectedIdx = addresses.indexOfFirst { it.ip == selectedIp }.takeIf { it >= 0 } ?: 0
            selectedIp = addresses[selectedIdx].ip

            val sig = "$allowLan|${addresses.joinToString(",") { "${it.ip}:${it.networkType}" }}"
            if (sig != lastAddressSignature || b.spinnerSimpleAddress.adapter == null) {
                lastAddressSignature = sig
                suppressSpinnerCallback = true
                b.spinnerSimpleAddress.adapter =
                    AddressSpinnerAdapter(context, layoutInflater, addresses, allowLan)
                b.spinnerSimpleAddress.setSelection(selectedIdx, false)
                suppressSpinnerCallback = false
            }

            if (showToast) {
                Toast.makeText(context, "Found ${addresses.size} IPv4 address(es).", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun getSelectedAddress(fallbackList: List<ServerAddressEntry> = latestAddresses): ServerAddressEntry {
        val list = fallbackList.ifEmpty { NetworkAddressHelper.getAllIpv4Addresses(AyushServerApp.getShttpsConfig(context).port) }
        val pos = homeBinding?.spinnerSimpleAddress?.selectedItemPosition ?: 0
        return list.getOrNull(pos) ?: list.firstOrNull { it.ip == selectedIp } ?: list.first()
    }

    private fun buildUi() {
        val s = schema ?: return
        rootContainer.removeAllViews()
        homeBinding = null
        txtDynamicUiInfo = null
        btnSyncCard = null
        lastAddressSignature = ""

        val shttpsView = layoutInflater.inflate(R.layout.view_shttps_home, rootContainer, false)
        val b = ViewShttpsHomeBinding.bind(shttpsView)
        homeBinding = b
        rootContainer.addView(shttpsView)

        bindSimpleServerPanel(b)

        val radiusPx = dp(s.theme.cardCornerRadiusDp.roundToInt()).toFloat()
        for (block in s.home.blocks.filter { it.visible }) {
            when (block.type) {
                "sync_card" -> rootContainer.addView(buildSyncCard(block, radiusPx), blockLp(dp(12)))
                "button_row" -> rootContainer.addView(buildDynamicButtonRow(block), blockLp(dp(10)))
                "info_banner" -> rootContainer.addView(buildInfoBanner(block, radiusPx), blockLp(dp(12)))
            }
        }
    }

    private fun bindSimpleServerPanel(b: ViewShttpsHomeBinding) {
        loadCurrentConfigIntoUi(b)

        b.btnSimpleStart.setOnClickListener { host.onStartServerRequested() }
        b.btnSimpleStop.setOnClickListener { host.onStopServerRequested() }
        b.btnSimpleRestart.setOnClickListener { host.onRestartServerRequested() }

        b.btnOpenSimpleWebUi.setOnClickListener {
            val st = SimpleServerStateBus.state.value
            if (st.status != ServerStatus.RUNNING) {
                Toast.makeText(context, "Start SHTTPS Server first.", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            val intent = Intent(context, WebViewActivity::class.java).apply {
                putExtra(WebViewActivity.EXTRA_URL, "http://127.0.0.1:${st.port}/")
                putExtra(WebViewActivity.EXTRA_TITLE, "SHTTPS Server (:${st.port})")
            }
            context.startActivity(intent)
        }

        b.btnOpenSimpleBrowser.setOnClickListener {
            val st = SimpleServerStateBus.state.value
            if (st.status != ServerStatus.RUNNING) {
                Toast.makeText(context, "Start SHTTPS Server first.", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            val targetUrl = getSelectedAddress().url
            try {
                context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(targetUrl)))
            } catch (e: Exception) {
                Toast.makeText(context, "No browser found: ${e.message}", Toast.LENGTH_SHORT).show()
            }
        }

        b.btnSimpleRefreshIps.setOnClickListener { refreshIpv4Addresses(showToast = true) }

        b.spinnerSimpleAddress.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                if (suppressSpinnerCallback) return
                val entry = latestAddresses.getOrNull(position) ?: return
                selectedIp = entry.ip
            }

            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }

        b.btnSimpleCopyUrl.setOnClickListener {
            AddressUiHelper.copyUrlToClipboard(context, getSelectedAddress().url)
        }

        b.btnSimpleQrUrl.setOnClickListener {
            val cfg = AyushServerApp.getShttpsConfig(context)
            val addresses = latestAddresses.ifEmpty { NetworkAddressHelper.getAllIpv4Addresses(cfg.port) }
            AddressUiHelper.showQrDialog(
                context = context,
                layoutInflater = layoutInflater,
                initialEntry = getSelectedAddress(addresses),
                addresses = addresses,
                allowLan = prefs.simpleServerAllowLan
            )
        }

        b.btnSimplePickSaf.setOnClickListener { onRequestSafFolder() }

        b.btnSimpleUseSdcard.setOnClickListener {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && !Environment.isExternalStorageManager()) {
                Toast.makeText(
                    context,
                    "Grant All Files Access (/sdcard) in Settings or use Pick Folder.",
                    Toast.LENGTH_LONG
                ).show()
                return@setOnClickListener
            }
            val sdPath = Environment.getExternalStorageDirectory().absolutePath
            AyushServerApp.getShttpsConfig(context).setRootDir(sdPath)
            b.txtSimpleRootDir.text = sdPath
            applyConfigAndRestartIfRunning("Root folder set to $sdPath.")
        }

        b.btnSimpleUsePrivate.setOnClickListener {
            val appPath = context.filesDir.absolutePath
            AyushServerApp.getShttpsConfig(context).setRootDir(appPath)
            b.txtSimpleRootDir.text = appPath
            applyConfigAndRestartIfRunning("Root folder set to app private folder.")
        }

        b.radioGroupSimpleAuth.setOnCheckedChangeListener { _, checkedId ->
            b.layoutSimpleAuthCredentials.visibility =
                if (checkedId == R.id.radioSimpleAuthNone) View.GONE else View.VISIBLE
        }

        b.btnSimpleSaveConfig.setOnClickListener { saveConfigurationFromUi(b) }
    }

    private fun parseColorOrDefault(raw: String, fallbackColorRes: Int): Int {
        if (raw.isNotBlank()) {
            try {
                return Color.parseColor(raw.trim())
            } catch (_: Exception) {
            }
        }
        return ContextCompat.getColor(context, fallbackColorRes)
    }

    private fun applySwitchThemeColors(b: ViewShttpsHomeBinding, theme: UiThemeSchema) {
        val onColor = parseColorOrDefault(theme.switchOnColor, R.color.action_start_green)
        val offColor = parseColorOrDefault(theme.switchOffColor, R.color.action_stop_red)
        val states = arrayOf(
            intArrayOf(android.R.attr.state_checked),
            intArrayOf(-android.R.attr.state_checked)
        )
        val trackColors = ColorStateList(states, intArrayOf(onColor, offColor))
        val thumbColors = ColorStateList(states, intArrayOf(Color.WHITE, Color.WHITE))
        val switches = listOf(
            b.switchSimpleAllowEdit,
            b.switchSimpleRenderFolders,
            b.switchSimpleRedirectIndex,
            b.switchSimpleWebDav,
            b.switchSimpleDatabase,
            b.switchSimpleAllowLan,
            b.switchSimpleAutoStart
        )
        for (sw in switches) {
            sw.trackTintList = trackColors
            sw.trackDecorationTintList = trackColors
            sw.thumbTintList = thumbColors
        }
    }

    private fun loadCurrentConfigIntoUi(b: ViewShttpsHomeBinding) {
        schema?.theme?.let { applySwitchThemeColors(b, it) }
        val cfg = AyushServerApp.getShttpsConfig(context)
        b.edtSimplePort.setText(cfg.port.toString())
        b.txtSimpleRootDir.text = cfg.rootDir?.uri ?: context.filesDir.absolutePath
        b.switchSimpleAllowEdit.isChecked = cfg.allowEditing
        b.switchSimpleRenderFolders.isChecked = cfg.renderFolders
        b.switchSimpleRedirectIndex.isChecked = cfg.redirectToIndex
        b.switchSimpleWebDav.isChecked = cfg.webDavSupport
        b.switchSimpleDatabase.isChecked = cfg.isDatabaseEnabled
        b.switchSimpleAllowLan.isChecked = prefs.simpleServerAllowLan
        b.switchSimpleAutoStart.isChecked = prefs.simpleServerAutoStart

        val authId = when (cfg.authMode) {
            SHTTPSConfig.AuthMode.WEB -> R.id.radioSimpleAuthWeb
            SHTTPSConfig.AuthMode.BASIC_AUTH -> R.id.radioSimpleAuthBasic
            else -> R.id.radioSimpleAuthNone
        }
        b.radioGroupSimpleAuth.check(authId)
        b.layoutSimpleAuthCredentials.visibility =
            if (authId == R.id.radioSimpleAuthNone) View.GONE else View.VISIBLE
        val firstUser = cfg.users.firstOrNull()?.identity ?: "admin"
        b.edtSimpleAuthUser.setText(firstUser)
    }

    private fun saveConfigurationFromUi(b: ViewShttpsHomeBinding) {
        val portNum = b.edtSimplePort.text?.toString()?.trim()?.toIntOrNull()
        if (portNum == null || portNum !in 1024..65535) {
            Toast.makeText(context, "Enter a valid port between 1024 and 65535.", Toast.LENGTH_SHORT).show()
            return
        }

        val chosenAuthMode = when (b.radioGroupSimpleAuth.checkedRadioButtonId) {
            R.id.radioSimpleAuthWeb -> SHTTPSConfig.AuthMode.WEB
            R.id.radioSimpleAuthBasic -> SHTTPSConfig.AuthMode.BASIC_AUTH
            else -> SHTTPSConfig.AuthMode.NONE
        }

        val cfg = AyushServerApp.getShttpsConfig(context)
        if (chosenAuthMode != SHTTPSConfig.AuthMode.NONE) {
            val user = b.edtSimpleAuthUser.text?.toString()?.trim().orEmpty()
            val pass = b.edtSimpleAuthPass.text?.toString().orEmpty()
            if (user.isEmpty()) {
                Toast.makeText(context, "Enter a username for SHTTPS auth.", Toast.LENGTH_SHORT).show()
                return
            }
            val existingUsers = cfg.users
            if (pass.isNotEmpty()) {
                val hash = Objects.requireNonNull(com.phlox.simpleserver.utils.Utils.sha256(com.phlox.simpleserver.utils.Utils.hashFNV1a32(pass)))
                val newUser = User(
                    user,
                    hash,
                    null,
                    EnumSet.allOf(User.FileSystemRights::class.java),
                    EnumSet.allOf(User.DBRights::class.java),
                    "admin",
                    System.currentTimeMillis(),
                    null,
                    null,
                    EnumSet.allOf(User.SystemRights::class.java),
                    0L
                )
                val updated = existingUsers.filterNot { it.identity == user }.toMutableList()
                updated.add(newUser)
                cfg.setUsers(updated)
                b.edtSimpleAuthPass.setText("")
            } else if (existingUsers.none { it.identity == user }) {
                Toast.makeText(context, "Enter a password for user \"$user\".", Toast.LENGTH_SHORT).show()
                return
            }
        }

        val allowLan = b.switchSimpleAllowLan.isChecked
        prefs.simpleServerAllowLan = allowLan
        prefs.simpleServerAutoStart = b.switchSimpleAutoStart.isChecked

        cfg.port = portNum
        cfg.allowEditing = b.switchSimpleAllowEdit.isChecked
        cfg.renderFolders = b.switchSimpleRenderFolders.isChecked
        cfg.redirectToIndex = b.switchSimpleRedirectIndex.isChecked
        cfg.webDavSupport = b.switchSimpleWebDav.isChecked
        cfg.isDatabaseEnabled = b.switchSimpleDatabase.isChecked
        cfg.isAllowDatabaseTableDataEditingApi = b.switchSimpleDatabase.isChecked
        cfg.authMode = chosenAuthMode
        cfg.setAllowedNetworkInterfaces(if (allowLan) null else arrayOf("lo"))

        applyConfigAndRestartIfRunning("SHTTPS configuration saved.")
        refreshIpv4Addresses(showToast = false)
    }

    private fun applyConfigAndRestartIfRunning(successToast: String) {
        val app = SHTTPSApp.getInstance()
        if (app.isServerRunning) {
            SimpleServerService.restartServer(context)
            Toast.makeText(context, "$successToast Restarting SHTTPS...", Toast.LENGTH_SHORT).show()
        } else {
            try {
                app.notifyConfigChanged()
            } catch (_: Exception) {
            }
            Toast.makeText(context, successToast, Toast.LENGTH_SHORT).show()
        }
    }

    private fun buildSyncCard(block: UiDynamicBlock, radiusPx: Float): View {
        val card = makeCard(radiusPx)
        val inner = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(14), dp(16), dp(14))
        }
        val titleRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val heading = TextView(context).apply {
            text = block.title.ifBlank { "Dynamic UI & SHTTPS Player Live Sync" }
            textSize = 15f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(ContextCompat.getColor(context, R.color.text_primary))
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
        titleRow.addView(btnSyncCard, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        inner.addView(titleRow)

        txtDynamicUiInfo = TextView(context).apply {
            textSize = 12f
            setTextColor(ContextCompat.getColor(context, R.color.text_secondary))
            setPadding(0, dp(6), 0, 0)
        }
        inner.addView(txtDynamicUiInfo)
        card.addView(inner)
        return card
    }

    private fun buildDynamicButtonRow(block: UiDynamicBlock): View {
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val visibleButtons = block.buttons.filter { it.visible }
        visibleButtons.forEachIndexed { idx, spec ->
            val btn = DynamicActionExecutor.createStyledButton(context, spec).apply {
                            tag = "live:${spec.id}"
                setOnClickListener { DynamicActionExecutor.execute(context, scope, spec.action, host) }
            }
            val lp = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, spec.weight).apply {
                if (idx > 0) marginStart = dp(4)
                if (idx < visibleButtons.size - 1) marginEnd = dp(4)
            }
            row.addView(btn, lp)
        }
        return row
    }

    private fun buildInfoBanner(block: UiDynamicBlock, radiusPx: Float): View {
        val card = makeCard(radiusPx)
        val inner = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(12), dp(14), dp(12))
        }
        if (block.title.isNotBlank()) {
            inner.addView(TextView(context).apply {
                text = block.title
                textSize = 14f
                setTypeface(typeface, Typeface.BOLD)
                setTextColor(ContextCompat.getColor(context, R.color.text_primary))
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
