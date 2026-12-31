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
import android.widget.LinearLayout
import android.widget.ScrollView
import androidx.appcompat.app.AlertDialog
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.repeatOnLifecycle
import org.json.JSONObject
import kotlin.coroutines.resume
import kotlinx.coroutines.suspendCancellableCoroutine
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.ayushserver.studio.databinding.ActivityMainBinding
import com.phlox.simpleserver.utils.FolderSourcePolicy
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : AppCompatActivity(), DynamicHostCallbacks {

    private lateinit var binding: ActivityMainBinding
    private lateinit var panel: LivePanel
    private val extraTabs = linkedMapOf<Int,ScrollView>()
    private val tabNames = mutableMapOf<String,Int>()
    private val syncOptions by lazy { getSharedPreferences("sync_options",MODE_PRIVATE) }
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

    private val backupPicker = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            val uri = result.data?.data ?: return@registerForActivityResult
            if (FolderSourcePolicy.isGoogleDrive(this, uri)) {
                Toast.makeText(this, "Choose a local backup location", Toast.LENGTH_LONG).show()
                return@registerForActivityResult
            }
            lifecycleScope.launch {
                try {
                    withContext(Dispatchers.IO) { SettingsBackup.export(applicationContext, uri) }
                    Toast.makeText(this@MainActivity, "Settings backup saved", Toast.LENGTH_LONG).show()
                } catch (e: Exception) {
                    Toast.makeText(this@MainActivity, "Backup failed: ${e.message}", Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    private val restorePicker = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            val uri = result.data?.data ?: return@registerForActivityResult
            if (FolderSourcePolicy.isGoogleDrive(this, uri)) {
                Toast.makeText(this, "Choose a local backup file", Toast.LENGTH_LONG).show()
                return@registerForActivityResult
            }
            lifecycleScope.launch {
                try {
                    val values = withContext(Dispatchers.IO) { SettingsBackup.read(applicationContext, uri) }
                    AlertDialog.Builder(this@MainActivity).setTitle("Restore saved settings?")
                        .setMessage("Port: ${values.port}\nTheme: ${values.theme}\nBattery protection: ${if(values.batteryProtection) "On" else "Off"}\nAuto-stop: ${values.autoStopMinutes} min\n\nExisting account, shared folder, LAN and file-access permissions stay unchanged. An active server will restart.")
                        .setNegativeButton("Cancel", null)
                        .setPositiveButton("Restore") { _, _ ->
                            val oldTheme = prefs.themeMode
                            SettingsBackup.apply(this@MainActivity, values)
                            if (SimpleServerStateBus.state.value.status == ServerStatus.RUNNING)
                                SimpleServerService.restartServer(this@MainActivity)
                            else runCatching { com.phlox.simpleserver.SHTTPSApp.getInstance().notifyConfigChanged() }
                            Toast.makeText(this@MainActivity, "Settings restored", Toast.LENGTH_SHORT).show()
                            if (oldTheme != prefs.themeMode) prefs.applySavedTheme() else loadAndApplyDynamicSchema()
                        }.show()
                } catch (e: Exception) {
                    Toast.makeText(this@MainActivity, "Restore failed: ${e.message}", Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    private val safFolderPicker = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            val treeUri = result.data?.data ?: return@registerForActivityResult
            if (FolderSourcePolicy.isGoogleDrive(this, treeUri)) {
                Toast.makeText(this, "Google Drive folders are not supported. Choose a local folder.", Toast.LENGTH_LONG).show()
                return@registerForActivityResult
            }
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
                    putExtra(Intent.EXTRA_LOCAL_ONLY, true)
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
                panel.refresh()
            }
        }

        if (savedInstanceState == null && prefs.simpleServerAutoStart &&
            SimpleServerStateBus.state.value.status == ServerStatus.STOPPED
        ) {
            onStartServerRequested()
        }

        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                while (true) {
                    panel.tick()
                    delay(3000)
                }
            }
        }
        if (syncOptions.getBoolean("auto",false)) {
            syncDynamicUiFromGitHub(automatic=true)
        } else if (currentSchema.header.autoCheckSyncOnLaunch) {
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
        val menuId = tabNames[tabId] ?: when (tabId.lowercase()) {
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
        else -> extraTabs[itemId]
    }

    private fun applyTabVisibilityImmediate(targetId: Int) {
        ensureTabBound(targetId)
        val tabs = listOf(binding.tabHome, binding.tabLogs, binding.tabDashboard) + extraTabs.values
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
            panel.add(binding.dashboardTabContainer,panel.style.live.optJSONObject("settings"))
            panel.style.applyTree(binding.dashboardTabContainer)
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

            val allTabs = listOf(binding.tabHome, binding.tabLogs, binding.tabDashboard) + extraTabs.values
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
                .setDuration(panel.style.live.optLong("transitionMs",150L).coerceIn(0L,800L))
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
        else -> panel.style.icon(iconKey).takeIf { it != 0 } ?: defaultRes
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

        val live = JSONObject(LiveConfig.source(this).first).optJSONObject("live") ?: JSONObject()
        panel = LivePanel(this, LiveStyle(this, live))
        panel.tick()
        val bar = binding.bottomNav
        bar.setOnItemSelectedListener(null)
        bar.menu.clear()
        val frame = binding.tabHome.parent as android.view.ViewGroup
        extraTabs.values.forEach { frame.removeView(it) }
        extraTabs.clear()
        tabNames.clear()
        currentSchema.navigation.filter { it.enabled }.forEachIndexed { index, spec ->
            val id = when(spec.id) {
                "home" -> R.id.nav_home
                "logs" -> R.id.nav_logs
                "dashboard","settings" -> R.id.nav_dashboard
                else -> {
                    val code = 4100 + index
                    val scroll = ScrollView(this).apply {
                        visibility = View.GONE
                        addView(panel.page(spec.id))
                    }
                    frame.addView(scroll,-1,-1)
                    extraTabs[code] = scroll
                    code
                }
            }
            tabNames[spec.id] = id
            bar.menu.add(0,id,index,spec.title).setIcon(resolveNavIconRes(spec.icon,R.drawable.ic_nav_dashboard))
        }
        if (activeTabId !in tabNames.values) activeTabId=R.id.nav_home
        homeController.bindSchema(currentSchema)
        panel.add(binding.homeTabContainer,live.optJSONObject("home"))
        dashboardBound = false
        binding.dashboardTabContainer.removeAllViews()
        binding.root.tag="live:mainScreen"
        panel.style.applyTree(binding.root)
        panel.watchNative(binding.homeTabContainer)
        binding.txtAppTitle.visibility=View.VISIBLE
        binding.txtAppTitle.setOnLongClickListener { showUiHistory(); true }
        val colors=panel.style.palette
        if(colors.has("statusColor")) window.statusBarColor=android.graphics.Color.parseColor(colors.getString("statusColor"))
        if(colors.has("navigationColor")) window.navigationBarColor=android.graphics.Color.parseColor(colors.getString("navigationColor"))
        bar.selectedItemId=activeTabId
        setupBottomNavigation()
        applyTabVisibilityImmediate(activeTabId)
        panel.refresh()
    }

    fun openServerTools() = ServerToolsDialog.show(this)
    fun openConnectedDevices() = ServerToolsDialog.devices(this)

    fun launchSettingsBackup() {
        AlertDialog.Builder(this).setTitle("Backup settings")
            .setMessage("Save portable app and server preferences as JSON. Passwords, account credentials, LAN permissions, shared folders and personal files are not exported.")
            .setNegativeButton("Cancel",null).setPositiveButton("Choose location") { _,_ ->
                runCatching {
                    backupPicker.launch(Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
                        type="application/json"
                        addCategory(Intent.CATEGORY_OPENABLE)
                        putExtra(Intent.EXTRA_LOCAL_ONLY,true)
                        putExtra(Intent.EXTRA_TITLE,"AyushServer-settings.json")
                    })
                }.onFailure { Toast.makeText(this,"No backup file picker available",Toast.LENGTH_SHORT).show() }
            }.show()
    }

    fun launchSettingsRestore() {
        runCatching {
            restorePicker.launch(Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                type="application/json"
                addCategory(Intent.CATEGORY_OPENABLE)
                putExtra(Intent.EXTRA_LOCAL_ONLY,true)
            })
        }.onFailure { Toast.makeText(this,"No restore file picker available",Toast.LENGTH_SHORT).show() }
    }

    fun confirmRuntimeRollback() {
        if (isSyncingUi) return
        if (!RuntimeSyncRecovery.available(this)) {
            Toast.makeText(this,"No full sync snapshot yet. It will be created before the next update.",Toast.LENGTH_LONG).show()
            return
        }
        AlertDialog.Builder(this).setTitle("Rollback last GitHub sync?")
            .setMessage("Restores the previous UI, WebUI and media player runtime files. App settings, user files and installed native tools stay unchanged. Auto sync will be disabled.")
            .setNegativeButton("Cancel",null).setPositiveButton("Rollback") { _,_ ->
                isSyncingUi=true
                binding.btnSyncUiHeader.isEnabled=false
                lifecycleScope.launch {
                    try {
                        withContext(Dispatchers.IO) { RuntimeSyncRecovery.rollback(applicationContext) }
                        syncOptions.edit().putBoolean("auto",false).apply()
                        loadAndApplyDynamicSchema()
                        Toast.makeText(this@MainActivity,"Previous runtime restored. Reload open browsers.",Toast.LENGTH_LONG).show()
                    } catch (e: Exception) {
                        Toast.makeText(this@MainActivity,"Rollback failed: ${e.message}",Toast.LENGTH_LONG).show()
                    } finally {
                        isSyncingUi=false
                        binding.btnSyncUiHeader.isEnabled=true
                    }
                }
            }.show()
    }

    fun openLivePage(id:String) = panel.showPage(id)

    fun showUiHistory() {
        if (isSyncingUi) return
        val history=LiveConfig.snapshots(this)
        val auto=syncOptions.getBoolean("auto",false)
        val labels=listOf("Use bundled UI","Use latest synced UI",if(auto) "Disable auto sync" else "Enable auto sync on launch","Check changes before syncing") +
            history.map {
                val stamp=java.text.DateFormat.getDateTimeInstance().format(java.util.Date(it.getLong("time")))
                "Restore UI before ${it.getString("sha")} • $stamp • ${it.getLong("bytes") / 1024} KB"
            }
        AlertDialog.Builder(this).setTitle("UI history and recovery")
            .setItems(labels.toTypedArray()) { _,i ->
                when(i) {
                    2 -> syncOptions.edit().putBoolean("auto",!auto).apply()
                    3 -> syncDynamicUiFromGitHub(preview=true)
                    else -> {
                        val raw=when(i) {
                            0 -> LiveConfig.bundled(this)
                            1 -> null
                            else -> history[i-4].getString("raw")
                        }
                        LiveConfig.use(this,raw)
                        syncOptions.edit().putBoolean("auto",false).apply()
                        recreate()
                    }
                }
            }.setNegativeButton("Cancel",null).show()
    }

    private suspend fun previewChanges(check: ProjectCheckResult):Boolean = suspendCancellableCoroutine { result ->
        val names = check.changedRuntimeFiles + check.removedRuntimeFiles.map { "Remove: $it" }
        val body = if (check.diffMode) names.joinToString("\n") else "Download the full UI, web interface and player."
        val dialog = AlertDialog.Builder(this).setTitle("Sync main • ${check.remoteCommitSha.take(7)}")
            .setMessage(body).setPositiveButton("Apply") { _,_ -> if(result.isActive) result.resume(true) }
            .setNegativeButton("Cancel",null).setOnDismissListener { if(result.isActive) result.resume(false) }.show()
        result.invokeOnCancellation { runOnUiThread { dialog.dismiss() } }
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

    private fun syncDynamicUiFromGitHub(automatic:Boolean=false, preview:Boolean=false) {
        if (isSyncingUi) return
        isSyncingUi = true
        binding.btnSyncUiHeader.isEnabled = false
        binding.btnSyncUiHeader.text = "Syncing..."
        dashboardController.setSyncing(true, "Checking GitHub main branch for UI & player updates...")

        lifecycleScope.launch {
            try {
                val check = ProjectCodeUpdater.checkMainBranch(this@MainActivity)
                if (automatic && (!check.diffMode || check.removedRuntimeFiles.isNotEmpty() ||
                    check.changedRuntimeFiles.any { it != LiveConfig.path })) return@launch
                if (!check.updateAvailable) {
                    if (automatic) return@launch
                    LiveConfig.use(this@MainActivity,null)
                    loadAndApplyDynamicSchema()
                    Toast.makeText(
                        this@MainActivity,
                        "Already up to date (${check.remoteCommitSha.take(7)})",
                        Toast.LENGTH_SHORT
                    ).show()
                } else {
                    if (preview && !previewChanges(check)) return@launch
                    val result = ProjectCodeUpdater.syncFromMainBranch(this@MainActivity, check) { msg, pct ->
                        runOnUiThread {
                            dashboardController.setSyncing(true, "[$pct%] $msg")
                        }
                    }
                    val prunedTools = if (automatic) emptyList() else TermuxAptUpdater.pruneRemovedToolsAfterSync(this@MainActivity)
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
