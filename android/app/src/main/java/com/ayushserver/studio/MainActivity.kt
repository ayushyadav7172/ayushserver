package com.ayushserver.studio

import android.Manifest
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
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

class MainActivity : AppCompatActivity(), DynamicHostCallbacks {

    private lateinit var binding: ActivityMainBinding
    private lateinit var prefs: ServerPreferences

    private lateinit var currentSchema: StudioUiSchema
    private lateinit var homeController: StudioHomeController
    private lateinit var mediaController: StudioMediaController
    private lateinit var pdfController: StudioToolController
    private lateinit var imageController: StudioToolController
    private lateinit var dashboardController: StudioDashboardController
    private var activePickerTarget: String = "media"
    private var isSyncingUi: Boolean = false
    private var lastLoadedSchemaSignature: String = ""
    private var lastBackPressedAtMs: Long = 0L
    private var activeTabId: Int = R.id.nav_home

    companion object {
        private const val KEY_ACTIVE_TAB = "ayush_active_tab_id"
    }
    private var mediaBound: Boolean = false
    private var pdfBound: Boolean = false
    private var imageBound: Boolean = false
    private var dashboardBound: Boolean = false
    private var prewarmJob: Job? = null
    private var skipNextOnResumeRefresh: Boolean = false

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
                "media" -> {
                    ensureTabBound(R.id.nav_media)
                    mediaController.onPickedUris(listOf(uri))
                }
                "pdf" -> {
                    ensureTabBound(R.id.nav_pdf)
                    pdfController.onPickedUris(listOf(uri))
                }
                "image" -> {
                    ensureTabBound(R.id.nav_image)
                    imageController.onPickedUris(listOf(uri))
                }
            }
        }
    }

    private val multiFilePickerLauncher = registerForActivityResult(
        ActivityResultContracts.OpenMultipleDocuments()
    ) { uris ->
        if (!uris.isNullOrEmpty()) {
            when (activePickerTarget) {
                "pdf" -> {
                    ensureTabBound(R.id.nav_pdf)
                    pdfController.onPickedUris(uris)
                }
                "image" -> {
                    ensureTabBound(R.id.nav_image)
                    imageController.onPickedUris(uris)
                }
            }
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
            host = this
        )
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
            host = this
        )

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
            ServerStateBus.state.collect { state ->
                homeController.renderServerState(state)
            }
        }

        if (prefs.autoStartOnLaunch &&
            ServerStateBus.state.value.status == ServerStatus.STOPPED &&
            BackendExtractor.isRuntimeReady(this)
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
            homeController.refreshRuntimeSummary()
            homeController.refreshIpv4Addresses(showToast = false)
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
            "media" -> R.id.nav_media
            "pdf" -> R.id.nav_pdf
            "image" -> R.id.nav_image
            "dashboard" -> R.id.nav_dashboard
            else -> return
        }
        binding.bottomNav.selectedItemId = menuId
    }

    override fun onSyncRequested() {
        syncDynamicUiFromGitHub()
    }

    override fun onStartServerRequested() {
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

    override fun onStopServerRequested() {
        NodeForegroundService.stopServer(this)
    }

    override fun onRestartServerRequested() {
        NodeForegroundService.restartServer(this)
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
        R.id.nav_media -> binding.tabMedia
        R.id.nav_pdf -> binding.tabPdf
        R.id.nav_image -> binding.tabImage
        R.id.nav_dashboard -> binding.tabDashboard
        else -> null
    }

    private fun applyTabVisibilityImmediate(targetId: Int) {
        ensureTabBound(targetId)
        val tabs = listOf(binding.tabHome, binding.tabMedia, binding.tabPdf, binding.tabImage, binding.tabDashboard)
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
        when (itemId) {
            R.id.nav_media -> if (!mediaBound) {
                mediaController.bindSchema(currentSchema.mediaStudio)
                mediaBound = true
            }
            R.id.nav_pdf -> if (!pdfBound) {
                pdfController.bindSchema(currentSchema.pdfStudio)
                pdfBound = true
            }
            R.id.nav_image -> if (!imageBound) {
                imageController.bindSchema(currentSchema.imageStudio)
                imageBound = true
            }
            R.id.nav_dashboard -> if (!dashboardBound) {
                dashboardController.bindSchema(currentSchema.dashboard, currentSchema.theme.cardCornerRadiusDp)
                dashboardBound = true
            }
        }
    }

    private fun setupBottomNavigation() {
        binding.bottomNav.setOnItemSelectedListener { item ->
            val targetId = item.itemId
            ensureTabBound(targetId)

            if (targetId == activeTabId) {
                if (targetId == R.id.nav_dashboard) {
                    dashboardController.refreshData(force = false)
                }
                return@setOnItemSelectedListener true
            }

            val prevView = tabViewFor(activeTabId)
            val nextView = tabViewFor(targetId)
            activeTabId = targetId

            prevView?.let {
                it.animate().cancel()
                it.visibility = View.GONE
                it.alpha = 1f
                it.translationY = 0f
            }

            nextView?.let { v ->
                val shiftPx = 6f * resources.displayMetrics.density
                v.animate().cancel()
                v.alpha = 0f
                v.translationY = shiftPx
                v.visibility = View.VISIBLE
                v.animate()
                    .alpha(1f)
                    .translationY(0f)
                    .setDuration(115L)
                    .withLayer()
                    .start()
            }

            if (targetId == R.id.nav_dashboard) {
                dashboardController.refreshData(force = false)
            }
            true
        }
    }

    private fun resolveNavIconRes(iconKey: String, defaultRes: Int): Int = when (iconKey.lowercase()) {
        "home" -> R.drawable.ic_nav_home
        "media", "video" -> R.drawable.ic_nav_media
        "pdf", "docs" -> R.drawable.ic_nav_pdf
        "image", "photo" -> R.drawable.ic_nav_image
        "dashboard", "stats" -> R.drawable.ic_nav_dashboard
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
        navMap["media"]?.let {
            menu.findItem(R.id.nav_media)?.apply {
                title = it.title
                isVisible = it.enabled
                setIcon(resolveNavIconRes(it.icon, R.drawable.ic_nav_media))
            }
        }
        navMap["pdf"]?.let {
            menu.findItem(R.id.nav_pdf)?.apply {
                title = it.title
                isVisible = it.enabled
                setIcon(resolveNavIconRes(it.icon, R.drawable.ic_nav_pdf))
            }
        }
        navMap["image"]?.let {
            menu.findItem(R.id.nav_image)?.apply {
                title = it.title
                isVisible = it.enabled
                setIcon(resolveNavIconRes(it.icon, R.drawable.ic_nav_image))
            }
        }
        navMap["dashboard"]?.let {
            menu.findItem(R.id.nav_dashboard)?.apply {
                title = it.title
                isVisible = it.enabled
                setIcon(resolveNavIconRes(it.icon, R.drawable.ic_nav_dashboard))
            }
        }

        homeController.bindSchema(currentSchema)
        mediaBound = false
        pdfBound = false
        imageBound = false
        dashboardBound = false
        ensureTabBound(activeTabId)

        prewarmJob?.cancel()
        prewarmJob = lifecycleScope.launch {
            val order = listOf(R.id.nav_media, R.id.nav_pdf, R.id.nav_image, R.id.nav_dashboard)
            for (tabId in order) {
                if (!isActive) break
                delay(120L)
                ensureTabBound(tabId)
            }
        }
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
        homeController.setSyncing(true, "Checking GitHub main branch for UI & backend updates...")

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
                            homeController.setSyncing(true, "[$pct%] $msg")
                        }
                    }
                    val prunedTools = TermuxAptUpdater.pruneRemovedToolsAfterSync(this@MainActivity)
                    loadAndApplyDynamicSchema()
                    val backendChanged = check.changedRuntimeFiles.any {
                        it.endsWith(".js") || it == "package.json"
                    }
                    if ((backendChanged || prunedTools.isNotEmpty()) && ServerStateBus.state.value.status == ServerStatus.RUNNING) {
                        NodeForegroundService.restartServer(this@MainActivity)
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
                homeController.setSyncing(false, "Sync failed: ${e.message}")
                Toast.makeText(this@MainActivity, "Sync error: ${e.message}", Toast.LENGTH_LONG).show()
            } finally {
                isSyncingUi = false
                binding.btnSyncUiHeader.isEnabled = true
                binding.btnSyncUiHeader.text = currentSchema.header.syncButtonText
                homeController.setSyncing(false)
            }
        }
    }
}
