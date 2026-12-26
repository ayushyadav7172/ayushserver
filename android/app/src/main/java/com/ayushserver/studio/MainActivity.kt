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
        setupBottomNavigation()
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

    override fun onResume() {
        super.onResume()
        val sig = computeSchemaSignature()
        if (sig != lastLoadedSchemaSignature) {
            loadAndApplyDynamicSchema()
        }
        homeController.refreshRuntimeSummary()
        homeController.refreshIpv4Addresses(showToast = false)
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
        dashboardController.refreshData()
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
        mediaController.bindSchema(currentSchema.mediaStudio)
        pdfController.bindSchema(currentSchema.pdfStudio)
        imageController.bindSchema(currentSchema.imageStudio)
        dashboardController.bindSchema(currentSchema.dashboard, currentSchema.theme.cardCornerRadiusDp)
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
