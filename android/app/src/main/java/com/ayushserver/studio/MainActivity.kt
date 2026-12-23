package com.ayushserver.studio

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.view.View
import android.widget.AdapterView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.lifecycle.lifecycleScope
import com.ayushserver.studio.databinding.ActivityMainBinding
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private lateinit var prefs: ServerPreferences
    private var latestAddresses: List<ServerAddressEntry> = emptyList()
    private var selectedIp: String = "127.0.0.1"
    private var suppressSpinnerCallback: Boolean = false

    private lateinit var currentSchema: StudioUiSchema
    private lateinit var mediaController: StudioMediaController
    private lateinit var pdfController: StudioToolController
    private lateinit var imageController: StudioToolController
    private lateinit var dashboardController: StudioDashboardController
    private var activePickerTarget: String = "media"
    private var isSyncingUi: Boolean = false

    private val notifPermLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { _ ->
        NodeForegroundService.startServer(this)
    }

    private val singleFilePickerLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            when (activePickerTarget) {
                "media" -> mediaController.onPickedUris(listOf(uri))
                "pdf" -> pdfController.onPickedUris(listOf(uri))
                "image" -> imageController.onPickedUris(listOf(uri))
            }
        }
    }

    private val multiFilePickerLauncher = registerForActivityResult(
        ActivityResultContracts.OpenMultipleDocuments()
    ) { uris ->
        if (!uris.isNullOrEmpty()) {
            when (activePickerTarget) {
                "pdf" -> pdfController.onPickedUris(uris)
                "image" -> imageController.onPickedUris(uris)
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        prefs = ServerPreferences(this)

        mediaController = StudioMediaController(
            context = this,
            scope = lifecycleScope,
            rootContainer = binding.mediaTabContainer,
            onRequestPickMedia = {
                activePickerTarget = "media"
                singleFilePickerLauncher.launch(arrayOf("video/*", "audio/*", "*/*"))
            }
        )
        pdfController = StudioToolController(
            context = this,
            scope = lifecycleScope,
            rootContainer = binding.pdfTabContainer,
            studioKind = "pdf",
            onRequestPickFiles = { mimes, multi ->
                activePickerTarget = "pdf"
                if (multi) multiFilePickerLauncher.launch(mimes) else singleFilePickerLauncher.launch(mimes)
            }
        )
        imageController = StudioToolController(
            context = this,
            scope = lifecycleScope,
            rootContainer = binding.imageTabContainer,
            studioKind = "image",
            onRequestPickFiles = { mimes, multi ->
                activePickerTarget = "image"
                if (multi) multiFilePickerLauncher.launch(mimes) else singleFilePickerLauncher.launch(mimes)
            }
        )
        dashboardController = StudioDashboardController(
            context = this,
            scope = lifecycleScope,
            rootContainer = binding.dashboardTabContainer,
            onSyncRequested = { syncDynamicUiFromGitHub() }
        )

        loadAndApplyDynamicSchema()
        setupBottomNavigation()

        binding.btnQuickMedia.setOnClickListener { binding.bottomNav.selectedItemId = R.id.nav_media }
        binding.btnQuickPdf.setOnClickListener { binding.bottomNav.selectedItemId = R.id.nav_pdf }
        binding.btnQuickImage.setOnClickListener { binding.bottomNav.selectedItemId = R.id.nav_image }

        binding.btnSyncUiHeader.setOnClickListener { syncDynamicUiFromGitHub() }
        binding.btnSyncDynamicUi.setOnClickListener { syncDynamicUiFromGitHub() }

        binding.btnStartServer.setOnClickListener { startServerWithNotificationCheck() }
        binding.btnStopServer.setOnClickListener { NodeForegroundService.stopServer(this) }
        binding.btnRestartServer.setOnClickListener { NodeForegroundService.restartServer(this) }

        binding.btnOpenBrowser.setOnClickListener {
            val st = ServerStateBus.state.value
            if (st.status != ServerStatus.RUNNING) {
                Toast.makeText(this, "Start the server first before opening the browser.", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            startActivity(Intent(this, WebViewActivity::class.java))
        }

        binding.btnLogs.setOnClickListener {
            startActivity(Intent(this, LogsActivity::class.java))
        }
        binding.btnAppSettings.setOnClickListener {
            startActivity(Intent(this, AppSettingsActivity::class.java))
        }
        binding.btnMoreApps.setOnClickListener {
            startActivity(Intent(this, MoreAppsActivity::class.java))
        }

        binding.spinnerAddressSelector.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                if (suppressSpinnerCallback) return
                val entry = latestAddresses.getOrNull(position) ?: return
                selectedIp = entry.ip
                updateNetworkHint(entry)
            }

            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }

        binding.btnCopyPrimaryUrl.setOnClickListener {
            val entry = getSelectedAddress()
            AddressUiHelper.copyUrlToClipboard(this, entry.url)
        }

        binding.btnQrPrimaryUrl.setOnClickListener {
            val addresses = latestAddresses.ifEmpty { NetworkAddressHelper.getAllIpv4Addresses(prefs.port) }
            AddressUiHelper.showQrDialog(
                context = this,
                layoutInflater = layoutInflater,
                initialEntry = getSelectedAddress(addresses),
                addresses = addresses,
                allowLan = prefs.allowNetworkAccess
            )
        }

        binding.btnRefreshIps.setOnClickListener {
            refreshIpv4Addresses(showToast = true)
        }

        lifecycleScope.launch {
            ServerStateBus.state.collect { state ->
                renderServerState(state)
            }
        }

        if (prefs.autoStartOnLaunch &&
            ServerStateBus.state.value.status == ServerStatus.STOPPED &&
            BackendExtractor.isRuntimeReady(this)
        ) {
            startServerWithNotificationCheck()
        }

        checkGitHubUiUpdateBadge()
    }

    override fun onResume() {
        super.onResume()
        loadAndApplyDynamicSchema()
        refreshRuntimeSummary()
        refreshIpv4Addresses(showToast = false)
    }

    private fun setupBottomNavigation() {
        binding.bottomNav.setOnItemSelectedListener { item ->
            binding.tabHome.visibility = if (item.itemId == R.id.nav_home) View.VISIBLE else View.GONE
            binding.tabMedia.visibility = if (item.itemId == R.id.nav_media) View.VISIBLE else View.GONE
            binding.tabPdf.visibility = if (item.itemId == R.id.nav_pdf) View.VISIBLE else View.GONE
            binding.tabImage.visibility = if (item.itemId == R.id.nav_image) View.VISIBLE else View.GONE
            binding.tabDashboard.visibility = if (item.itemId == R.id.nav_dashboard) View.VISIBLE else View.GONE

            if (item.itemId == R.id.nav_dashboard) {
                dashboardController.refreshData()
            }
            true
        }
    }

    private fun loadAndApplyDynamicSchema() {
        currentSchema = StudioUiRepository.loadSchema(this)
        binding.txtAppTitle.text = currentSchema.appTitle
        binding.txtSubtitle.text = currentSchema.appSubtitle

        if (currentSchema.announcement.isNotBlank()) {
            binding.txtDynamicAnnouncement.text = currentSchema.announcement
            binding.txtDynamicAnnouncement.visibility = View.VISIBLE
        } else {
            binding.txtDynamicAnnouncement.visibility = View.GONE
        }

        val sha = ProjectCodeUpdater.getLocalCommitSha(this).ifBlank { "bundled" }.take(7)
        binding.txtDynamicUiInfo.text =
            "UI Schema: v${currentSchema.uiVersion} (${currentSchema.sourceLabel})\n" +
            "Project Commit: $sha (branch: main)\n" +
            "Changes pushed to app-ui/studio-ui.json on GitHub update the native UI immediately on Sync."

        val navMap = currentSchema.navigation.associateBy { it.id }
        val menu = binding.bottomNav.menu
        navMap["home"]?.let { menu.findItem(R.id.nav_home)?.apply { title = it.title; isVisible = it.enabled } }
        navMap["media"]?.let { menu.findItem(R.id.nav_media)?.apply { title = it.title; isVisible = it.enabled } }
        navMap["pdf"]?.let { menu.findItem(R.id.nav_pdf)?.apply { title = it.title; isVisible = it.enabled } }
        navMap["image"]?.let { menu.findItem(R.id.nav_image)?.apply { title = it.title; isVisible = it.enabled } }
        navMap["dashboard"]?.let { menu.findItem(R.id.nav_dashboard)?.apply { title = it.title; isVisible = it.enabled } }

        mediaController.bindSchema(currentSchema.mediaStudio)
        pdfController.bindSchema(currentSchema.pdfStudio)
        imageController.bindSchema(currentSchema.imageStudio)
        dashboardController.bindSchema(currentSchema.dashboard)
    }

    private fun checkGitHubUiUpdateBadge() {
        lifecycleScope.launch {
            try {
                val res = ProjectCodeUpdater.checkMainBranch(this@MainActivity)
                if (res.updateAvailable) {
                    binding.btnSyncUiHeader.text = "Sync (${res.changedRuntimeFiles.size})"
                }
            } catch (_: Exception) {
            }
        }
    }

    private fun syncDynamicUiFromGitHub() {
        if (isSyncingUi) return
        isSyncingUi = true
        binding.btnSyncUiHeader.isEnabled = false
        binding.btnSyncDynamicUi.isEnabled = false
        binding.btnSyncUiHeader.text = "Syncing..."
        binding.txtDynamicUiInfo.text = "Checking GitHub main branch for UI & backend updates..."

        lifecycleScope.launch {
            try {
                val check = ProjectCodeUpdater.checkMainBranch(this@MainActivity)
                if (!check.updateAvailable) {
                    loadAndApplyDynamicSchema()
                    Toast.makeText(
                        this@MainActivity,
                        "Already up to date (${check.remoteCommitSha.take(7)})",
                        Toast.LENGTH_SHORT
                    ).show()
                } else {
                    val result = ProjectCodeUpdater.syncFromMainBranch(this@MainActivity, check) { msg, pct ->
                        runOnUiThread {
                            binding.txtDynamicUiInfo.text = "[$pct%] $msg"
                        }
                    }
                    loadAndApplyDynamicSchema()
                    val backendChanged = check.changedRuntimeFiles.any {
                        it.endsWith(".js") || it == "package.json"
                    }
                    if (backendChanged && ServerStateBus.state.value.status == ServerStatus.RUNNING) {
                        NodeForegroundService.restartServer(this@MainActivity)
                    }
                    Toast.makeText(
                        this@MainActivity,
                        "Synced ${result.filesUpdated} file(s) to ${result.updatedCommitSha.take(7)}!",
                        Toast.LENGTH_LONG
                    ).show()
                }
            } catch (e: Exception) {
                binding.txtDynamicUiInfo.text = "Sync failed: ${e.message}"
                Toast.makeText(this@MainActivity, "Sync error: ${e.message}", Toast.LENGTH_LONG).show()
            } finally {
                isSyncingUi = false
                binding.btnSyncUiHeader.isEnabled = true
                binding.btnSyncDynamicUi.isEnabled = true
                binding.btnSyncUiHeader.text = "Sync UI"
            }
        }
    }

    private fun startServerWithNotificationCheck() {
        if (!BackendExtractor.isRuntimeReady(this)) {
            Toast.makeText(
                this,
                "Download Node.js & Backend Bundle in Update Manager first.",
                Toast.LENGTH_LONG
            ).show()
            startActivity(Intent(this, UpdateManagerActivity::class.java))
            return
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            notifPermLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            NodeForegroundService.startServer(this)
        }
    }

    private fun renderServerState(state: ServerUiState) {
        val (title, dotColor) = when (state.status) {
            ServerStatus.STOPPED -> "Stopped" to ContextCompat.getColor(this, R.color.status_red)
            ServerStatus.STARTING -> "Starting..." to ContextCompat.getColor(this, R.color.status_amber)
            ServerStatus.RUNNING -> "Running" to ContextCompat.getColor(this, R.color.status_green)
            ServerStatus.ERROR -> "Error" to ContextCompat.getColor(this, R.color.status_red)
        }

        ViewCompat.setBackgroundTintList(binding.statusDot, ColorStateList.valueOf(dotColor))
        binding.txtStatusTitle.text = title
        binding.txtStatusDetail.text = state.statusDetail

        refreshIpv4Addresses(showToast = false)

        binding.txtWakeLockBadge.text = if (state.wakeLockHeld) "WakeLock: Active" else "WakeLock: Idle"
        val canStart = state.status == ServerStatus.STOPPED || state.status == ServerStatus.ERROR
        val canStop = state.status == ServerStatus.RUNNING || state.status == ServerStatus.STARTING
        val canRestart = state.status == ServerStatus.RUNNING
        binding.btnStartServer.isEnabled = canStart
        binding.btnStopServer.isEnabled = canStop
        binding.btnRestartServer.isEnabled = canRestart
        binding.btnOpenBrowser.isEnabled = canRestart
        binding.btnStartServer.alpha = if (canStart) 1f else 0.6f
        binding.btnStopServer.alpha = if (canStop) 1f else 0.6f
        binding.btnRestartServer.alpha = if (canRestart) 1f else 0.6f
        binding.btnOpenBrowser.alpha = if (canRestart) 1f else 0.6f
    }

    private fun refreshRuntimeSummary() {
        lifecycleScope.launch {
            val summary = withContext(Dispatchers.IO) {
                val nativeDir = File(applicationInfo.nativeLibraryDir)
                val usrDir = TermuxAptUpdater.getUsrDir(this@MainActivity)
                val tools = listOf(
                    Triple("Node.js", "bin/node", "libayush_node.so"),
                    Triple("FFmpeg", "bin/ffmpeg", "libayush_ffmpeg.so"),
                    Triple("FFprobe", "bin/ffprobe", "libayush_ffprobe.so"),
                    Triple("qpdf", "bin/qpdf", "libayush_qpdf.so"),
                    Triple("Ghostscript", "bin/gs", "libayush_gs.so"),
                    Triple("pdftoppm", "bin/pdftoppm", "libayush_pdftoppm.so"),
                    Triple("pdfinfo", "bin/pdfinfo", "libayush_pdfinfo.so")
                ).joinToString("\n") { (name, usrRel, so) ->
                    val aptOk = File(usrDir, usrRel).let { it.exists() && it.canExecute() }
                    val bundledOk = File(nativeDir, so).let { it.exists() && it.canExecute() }
                    val status = when {
                        aptOk -> "Ready (Termux APT)"
                        bundledOk -> "Ready (Bundled APK)"
                        else -> "Not installed (Update Manager)"
                    }
                    "• $name: $status"
                }

                val backendReady = BackendExtractor.isServerInstalled(this@MainActivity)
                val backendLabel = if (backendReady) {
                    "Ready (Files preserved)"
                } else if (BackendExtractor.hasBundledArchive(this@MainActivity)) {
                    "Bundled (Extracts on start)"
                } else {
                    "Not downloaded (Update Manager)"
                }

                val safCount = prefs.getSafFolders().size
                val allFiles = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    Environment.isExternalStorageManager()
                } else {
                    ContextCompat.checkSelfPermission(
                        this@MainActivity,
                        Manifest.permission.READ_EXTERNAL_STORAGE
                    ) == PackageManager.PERMISSION_GRANTED
                }
                val runtimePath = BackendExtractor.getRuntimeDataDir(this@MainActivity).absolutePath
                val modeTag = if (BuildConfig.IS_ULTRA_LITE) "Ultra-Lite" else "Full"
                "• Edition: $modeTag\n• Backend Bundle: $backendLabel\n$tools\n• Runtime Folder: $runtimePath\n• SAF Folders: $safCount granted\n• /sdcard All Files Access: ${if (allFiles) "Granted" else "Not granted (SAF available)"}"
            }
            binding.txtRuntimeSummary.text = summary
        }
    }

    private fun refreshIpv4Addresses(showToast: Boolean) {
        val port = prefs.port
        val allowLan = prefs.allowNetworkAccess
        lifecycleScope.launch {
            val addresses = withContext(Dispatchers.IO) {
                NetworkAddressHelper.getAllIpv4Addresses(port)
            }
            latestAddresses = addresses

            val selectedIdx = addresses.indexOfFirst { it.ip == selectedIp }.takeIf { it >= 0 } ?: 0
            selectedIp = addresses[selectedIdx].ip

            suppressSpinnerCallback = true
            binding.spinnerAddressSelector.adapter = AddressSpinnerAdapter(this@MainActivity, layoutInflater, addresses, allowLan)
            binding.spinnerAddressSelector.setSelection(selectedIdx, false)
            suppressSpinnerCallback = false

            updateNetworkHint(addresses[selectedIdx])
            if (showToast) {
                Toast.makeText(
                    this@MainActivity,
                    "Found ${addresses.size} IPv4 address(es).",
                    Toast.LENGTH_SHORT
                ).show()
            }
        }
    }

    private fun getSelectedAddress(fallbackList: List<ServerAddressEntry> = latestAddresses): ServerAddressEntry {
        val list = fallbackList.ifEmpty { NetworkAddressHelper.getAllIpv4Addresses(prefs.port) }
        val pos = binding.spinnerAddressSelector.selectedItemPosition
        return list.getOrNull(pos) ?: list.firstOrNull { it.ip == selectedIp } ?: list.first()
    }

    private fun updateNetworkHint(entry: ServerAddressEntry) {
        val allowLan = prefs.allowNetworkAccess
        val port = prefs.port
        binding.txtNetworkHint.text = when {
            !entry.isLoopback && !allowLan ->
                "LAN access is OFF in Settings — enable it to reach ${entry.ip}:$port from other devices"
            allowLan ->
                "LAN enabled (0.0.0.0:$port) • ${latestAddresses.size} IPv4 address(es) available"
            else ->
                "Loopback 127.0.0.1:$port (Cloudflare Tunnel compatible) • ${latestAddresses.size} IPv4 detected"
        }
    }
}
