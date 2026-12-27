package com.ayushserver.studio

import android.Manifest
import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.view.View
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.ayushserver.studio.databinding.ActivityMainBinding
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : AppCompatActivity(), DynamicHostCallbacks {

    private lateinit var binding: ActivityMainBinding
    private lateinit var prefs: ServerPreferences

    private lateinit var currentSchema: StudioUiSchema
    private lateinit var homeController: StudioHomeController
    private lateinit var dashboardController: StudioDashboardController
    private var isSyncingUi: Boolean = false
    private var lastLoadedSchemaSignature: String = ""
    private var lastBackPressedAtMs: Long = 0L
    private var activeTabId: Int = R.id.nav_home
    private var dashboardBound: Boolean = false
    private var skipNextOnResumeRefresh: Boolean = false

    companion object {
        private const val KEY_ACTIVE_TAB = "ayush_active_tab_id"
    }

    private val notifPermLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { _ ->
        SimpleServerService.startServer(this)
    }

    private val safFolderPicker = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            val treeUri = result.data?.data ?: return@registerForActivityResult
            val flags = (result.data?.flags ?: 0) and
                (Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
            try {
                contentResolver.takePersistableUriPermission(
                    treeUri,
                    if (flags != 0) flags else (Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
                )
            } catch (_: Exception) {
            }
            homeController.onSafTreePicked(treeUri)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        prefs = ServerPreferences(this)
        if (savedInstanceState != null) {
            activeTabId = savedInstanceState.getInt(KEY_ACTIVE_TAB, R.id.nav_home)
        }

        homeController = StudioHomeController(
            context = this,
            layoutInflater = layoutInflater,
            scope = lifecycleScope,
            rootContainer = binding.homeTabContainer,
            host = this,
            onRequestSafFolder = {
                val intent = Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).apply {
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
                    addFlags(Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
                }
                safFolderPicker.launch(intent)
            }
        )
        dashboardController = StudioDashboardController(
            context = this,
            scope = lifecycleScope,
            rootContainer = binding.dashboardTabContainer,
            host = this
        )

        setupLogsTab()
        loadAndApplyDynamicSchema()
        skipNextOnResumeRefresh = true
        setupBottomNavigation()
        if (binding.bottomNav.selectedItemId != activeTabId) {
            binding.bottomNav.selectedItemId = activeTabId
        } else {
            applyTabVisibilityImmediate(activeTabId)
        }
        setupBackNavigation()

        binding.btnSyncUiHeader.setOnClickListener { syncDynamicUiFromGitHub() }

        lifecycleScope.launch {
            SimpleServerStateBus.state.collect { state ->
                homeController.renderSimpleServerState(state)
            }
        }

        if (prefs.simpleServerAutoStart &&
            SimpleServerStateBus.state.value.status == ServerStatus.STOPPED
        ) {
            onStartServerRequested()
        }

        if (currentSchema.header.autoCheckSyncOnLaunch) {
            checkGitHubUiUpdateBadge()
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putInt(KEY_ACTIVE_TAB, activeTabId)
        super.onSaveInstanceState(outState)
    }

    override fun onResume() {
        super.onResume()
        if (skipNextOnResumeRefresh) {
            skipNextOnResumeRefresh = false
            return
        }
        val sig = computeSchemaSignature()
        if (sig != lastLoadedSchemaSignature) {
            loadAndApplyDynamicSchema()
        } else {
            homeController.refreshIpv4Addresses(showToast = false)
            if (dashboardBound) {
                dashboardController.refreshData(force = false)
            }
        }
    }

    private fun setupLogsTab() {
        binding.btnMainCopyLogs.setOnClickListener {
            val text = binding.txtMainLogsOutput.text.toString()
            val clipboard = getSystemService(ClipboardManager::class.java)
            clipboard?.setPrimaryClip(ClipData.newPlainText("SHTTPS Logs", text))
            Toast.makeText(this, "Logs copied to clipboard", Toast.LENGTH_SHORT).show()
        }

        binding.btnMainClearLogs.setOnClickListener {
            SimpleServerStateBus.clearLogs()
        }

        lifecycleScope.launch {
            SimpleServerStateBus.logs.collect { lines ->
                val text = if (lines.isEmpty()) {
                    "Start SHTTPS Server to view live HTTP, file browser, and FFmpeg logs."
                } else {
                    withContext(Dispatchers.Default) { lines.joinToString("\n") }
                }
                binding.txtMainLogsOutput.text = text
                binding.mainLogsScrollView.post {
                    binding.mainLogsScrollView.fullScroll(View.FOCUS_DOWN)
                }
                delay(120L)
            }
        }
    }

    private fun computeSchemaSignature(): String {
        val synced = java.io.File(java.io.File(filesDir, "server"), "app-ui/studio-ui.json")
        val sha = ProjectCodeUpdater.getLocalCommitSha(this)
        val stamp = if (synced.exists()) "${synced.length()}_${synced.lastModified()}" else "asset"
        return "$sha|$stamp"
    }

    override fun onSwitchTab(tabId: String) {
        val menuId = when (tabId.lowercase()) {
            "home" -> R.id.nav_home
            "logs" -> R.id.nav_logs
            "dashboard", "settings" -> R.id.nav_dashboard
            else -> return
        }
        binding.bottomNav.selectedItemId = menuId
    }

    override fun onSyncRequested() {
        syncDynamicUiFromGitHub()
    }

    override fun onStartServerRequested() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            notifPermLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            SimpleServerService.startServer(this)
        }
    }

    override fun onStopServerRequested() {
        SimpleServerService.stopServer(this)
    }

    override fun onRestartServerRequested() {
        SimpleServerService.restartServer(this)
    }

    override fun onRefreshDashboardRequested() {
        ensureTabBound(R.id.nav_dashboard)
        dashboardController.refreshData(force = true)
    }

    private fun setupBackNavigation() {
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (binding.bottomNav.selectedItemId != R.id.nav_home) {
                    binding.bottomNav.selectedItemId = R.id.nav_home
                    return
                }
                val now = System.currentTimeMillis()
                if (now - lastBackPressedAtMs < 2000L) {
                    finish()
                } else {
                    lastBackPressedAtMs = now
                    Toast.makeText(this@MainActivity, "Press back again to exit", Toast.LENGTH_SHORT).show()
                }
            }
        })
    }

    private fun tabViewFor(itemId: Int): View? = when (itemId) {
        R.id.nav_home -> binding.tabHome
        R.id.nav_logs -> binding.tabLogs
        R.id.nav_dashboard -> binding.tabDashboard
        else -> null
    }

    private fun applyTabVisibilityImmediate(targetId: Int) {
        ensureTabBound(targetId)
        val tabs = listOf(binding.tabHome, binding.tabLogs, binding.tabDashboard)
        val targetView = tabViewFor(targetId) ?: binding.tabHome
        for (v in tabs) {
            v.animate().cancel()
            v.alpha = 1f
            v.translationY = 0f
            v.visibility = if (v === targetView) View.VISIBLE else View.GONE
        }
    }

    private fun ensureTabBound(itemId: Int) {
        if (!::currentSchema.isInitialized) return
        if (itemId == R.id.nav_dashboard && !dashboardBound) {
            dashboardController.bindSchema(
                currentSchema.dashboard,
                currentSchema.theme.cardCornerRadiusDp,
                currentSchema.uiVersion,
                currentSchema.sourceLabel
            )
            dashboardBound = true
        }
    }

    private fun setupBottomNavigation() {
        val density = resources.displayMetrics.density
        binding.bottomNav.setOnItemSelectedListener { item ->
            val nextView = tabViewFor(item.itemId) ?: return@setOnItemSelectedListener false
            if (item.itemId == activeTabId && nextView.visibility == View.VISIBLE) {
                return@setOnItemSelectedListener true
            }
            activeTabId = item.itemId
            ensureTabBound(item.itemId)

            val allTabs = listOf(binding.tabHome, binding.tabLogs, binding.tabDashboard)
            for (v in allTabs) {
                v.animate().cancel()
                if (v !== nextView && v.visibility == View.VISIBLE) {
                    v.visibility = View.GONE
                    v.alpha = 1f
                    v.translationY = 0f
                }
            }

            nextView.visibility = View.VISIBLE
            nextView.alpha = 0f
            nextView.translationY = 8f * density
            nextView.animate()
                .alpha(1f)
                .translationY(0f)
                .setDuration(150L)
                .start()

            if (item.itemId == R.id.nav_dashboard) {
                dashboardController.refreshData(force = false)
            }
            true
        }
    }

    private fun resolveNavIconRes(iconKey: String, defaultRes: Int): Int = when (iconKey.trim().lowercase()) {
        "home" -> R.drawable.ic_nav_home
        "logs", "media" -> R.drawable.ic_nav_media
        "dashboard", "stats", "settings" -> R.drawable.ic_nav_dashboard
        else -> defaultRes
    }

    private fun loadAndApplyDynamicSchema() {
        lastLoadedSchemaSignature = computeSchemaSignature()
        currentSchema = StudioUiRepository.loadSchema(this)
        binding.txtAppTitle.text = currentSchema.appTitle
        binding.txtSubtitle.text = currentSchema.appSubtitle
        binding.particleBackground.visibility = if (currentSchema.theme.showParticles) View.VISIBLE else View.GONE

        binding.btnSyncUiHeader.visibility = if (currentSchema.header.showSyncButton) View.VISIBLE else View.GONE
        if (!isSyncingUi) {
            binding.btnSyncUiHeader.text = currentSchema.header.syncButtonText
        }

        if (currentSchema.announcement.isNotBlank()) {
            binding.txtDynamicAnnouncement.text = currentSchema.announcement
            binding.txtDynamicAnnouncement.visibility = View.VISIBLE
        } else {
            binding.txtDynamicAnnouncement.visibility = View.GONE
        }

        val navMap = currentSchema.navigation.associateBy { it.id }
        val menu = binding.bottomNav.menu
        navMap["home"]?.let {
            menu.findItem(R.id.nav_home)?.apply {
                title = it.title
                isVisible = it.enabled
                setIcon(resolveNavIconRes(it.icon, R.drawable.ic_nav_home))
            }
        }
        navMap["logs"]?.let {
            menu.findItem(R.id.nav_logs)?.apply {
                title = it.title
                isVisible = it.enabled
                setIcon(resolveNavIconRes(it.icon, R.drawable.ic_nav_media))
            }
        }
        (navMap["dashboard"] ?: navMap["settings"])?.let {
            menu.findItem(R.id.nav_dashboard)?.apply {
                title = it.title
                isVisible = it.enabled
                setIcon(resolveNavIconRes(it.icon, R.drawable.ic_nav_dashboard))
            }
        }

        homeController.bindSchema(currentSchema)
        dashboardBound = false
        ensureTabBound(activeTabId)
    }

    private fun checkGitHubUiUpdateBadge() {
        lifecycleScope.launch {
            try {
                val res = ProjectCodeUpdater.checkMainBranch(this@MainActivity)
                if (res.updateAvailable && !isSyncingUi) {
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
        binding.btnSyncUiHeader.text = "Syncing..."
        dashboardController.setSyncing(true, "Checking GitHub main branch for UI & player updates...")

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
                            dashboardController.setSyncing(true, "[$pct%] $msg")
                        }
                    }
                    val prunedTools = TermuxAptUpdater.pruneRemovedToolsAfterSync(this@MainActivity)
                    loadAndApplyDynamicSchema()
                    if (prunedTools.isNotEmpty() && SimpleServerStateBus.state.value.status == ServerStatus.RUNNING) {
                        SimpleServerService.restartServer(this@MainActivity)
                    }
                    val extraNote = if (prunedTools.isNotEmpty()) {
                        " Removed ${prunedTools.size} old tool(s)."
                    } else {
                        ""
                    }
                    Toast.makeText(
                        this@MainActivity,
                        "Synced ${result.filesUpdated} file(s) to ${result.updatedCommitSha.take(7)}!$extraNote",
                        Toast.LENGTH_LONG
                    ).show()
                }
            } catch (e: Exception) {
                dashboardController.setSyncing(false, "Sync failed: ${e.message}")
                Toast.makeText(this@MainActivity, "Sync error: ${e.message}", Toast.LENGTH_LONG).show()
            } finally {
                isSyncingUi = false
                binding.btnSyncUiHeader.isEnabled = true
                binding.btnSyncUiHeader.text = currentSchema.header.syncButtonText
                dashboardController.setSyncing(false)
            }
        }
    }
}
