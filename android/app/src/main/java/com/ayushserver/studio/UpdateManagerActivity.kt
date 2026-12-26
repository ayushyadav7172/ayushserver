package com.ayushserver.studio

import android.os.Bundle
import android.view.View
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.ayushserver.studio.databinding.ActivityUpdateManagerBinding
import kotlinx.coroutines.launch

class UpdateManagerActivity : AppCompatActivity() {

    private lateinit var binding: ActivityUpdateManagerBinding
    private var latestResult: UpdateCheckResult? = null
    private var latestTermuxResult: TermuxRepoCheckResult? = null
    private var latestProjectResult: ProjectCheckResult? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityUpdateManagerBinding.inflate(layoutInflater)
        setContentView(binding.root)

        refreshCurrentVersionLabel()
        refreshSetupCard()
        refreshProjectSyncLabel()
        refreshInstalledTermuxToolsLabel()

        binding.btnInstallCoreRuntime.setOnClickListener {
            installUltraLiteRuntime(includeOptionalTools = false)
        }
        binding.btnInstallFullRuntime.setOnClickListener {
            installUltraLiteRuntime(includeOptionalTools = true)
        }

        binding.btnBackupDbNow.setOnClickListener {
            val backup = UpdateManager.backupDatabaseBeforeUpdate(this)
            if (backup != null) {
                Toast.makeText(this, "Database backed up: ${backup.name}", Toast.LENGTH_LONG).show()
            } else {
                Toast.makeText(this, "No database file exists yet to back up.", Toast.LENGTH_SHORT).show()
            }
        }

        binding.btnCheckProjectSync.setOnClickListener {
            binding.btnCheckProjectSync.isEnabled = false
            binding.btnApplyProjectSync.visibility = View.GONE
            binding.txtProjectSyncStatus.text = "Checking GitHub main branch..."
            lifecycleScope.launch {
                try {
                    val res = ProjectCodeUpdater.checkMainBranch(this@UpdateManagerActivity)
                    latestProjectResult = res
                    renderProjectCheckResult(res)
                } catch (e: Exception) {
                    binding.txtProjectSyncStatus.text = "Project check failed: ${e.message}"
                } finally {
                    binding.btnCheckProjectSync.isEnabled = true
                }
            }
        }

        binding.btnApplyProjectSync.setOnClickListener {
            val res = latestProjectResult ?: return@setOnClickListener
            if (!res.updateAvailable) return@setOnClickListener
            applyProjectSync(res)
        }

        binding.btnCheckUpdates.setOnClickListener {
            binding.btnCheckUpdates.isEnabled = false
            binding.btnInstallApkUpdate.visibility = View.GONE
            binding.btnInstallBackendUpdate.visibility = View.GONE
            binding.txtUpdateStatus.text = "Checking GitHub Releases..."
            lifecycleScope.launch {
                try {
                    val res = UpdateManager.checkGitHubReleases(this@UpdateManagerActivity)
                    latestResult = res
                    renderCheckResult(res)
                } catch (e: Exception) {
                    binding.txtUpdateStatus.text = "Update check failed: ${e.message}"
                } finally {
                    binding.btnCheckUpdates.isEnabled = true
                }
            }
        }

        binding.btnInstallApkUpdate.setOnClickListener {
            val res = latestResult ?: return@setOnClickListener
            val asset = res.apkAsset ?: return@setOnClickListener
            if (!res.apkUpdateAvailable) return@setOnClickListener
            downloadAndInstallApk(asset)
        }

        binding.btnInstallBackendUpdate.setOnClickListener {
            val res = latestResult ?: return@setOnClickListener
            val asset = res.backendAsset ?: return@setOnClickListener
            if (!res.backendUpdateAvailable) return@setOnClickListener
            val tag = res.latestTag.removePrefix("v").removePrefix("V")
            downloadAndApplyBackend(asset, tag)
        }

        binding.btnCheckTermuxTools.setOnClickListener {
            binding.btnCheckTermuxTools.isEnabled = false
            binding.btnUpdateTermuxTools.visibility = View.GONE
            binding.txtTermuxToolsStatus.text = "Fetching Termux APT package index..."
            lifecycleScope.launch {
                try {
                    val res = TermuxAptUpdater.checkTermuxRepo(this@UpdateManagerActivity)
                    latestTermuxResult = res
                    renderTermuxCheckResult(res)
                } catch (e: Exception) {
                    binding.txtTermuxToolsStatus.text = "Termux repo check failed: ${e.message}"
                } finally {
                    binding.btnCheckTermuxTools.isEnabled = true
                }
            }
        }

        binding.btnUpdateTermuxTools.setOnClickListener {
            val res = latestTermuxResult ?: return@setOnClickListener
            val targets = res.tools.filter { it.updateAvailable }.map { it.packageName }
            if (targets.isEmpty()) return@setOnClickListener
            updateToolsFromTermuxRepo(targets)
        }
    }

    private fun refreshSetupCard() {
        val hasNode = BackendExtractor.isNodeInstalled(this)
        val hasServer = BackendExtractor.isServerInstalled(this)
        val hasBundled = BackendExtractor.hasBundledArchive(this)
        val optionalTools = DynamicToolsCatalog.loadTools(this)
            .filter { !it.required }
            .map { it.packageName }
        val missingOptional = optionalTools
            .filter { !TermuxAptUpdater.isToolInstalled(this, it) }

        val showCard = BuildConfig.IS_ULTRA_LITE || !hasNode || (!hasServer && !hasBundled) || missingOptional.isNotEmpty()
        binding.cardRuntimeSetup.visibility = if (showCard) View.VISIBLE else View.GONE
        if (!showCard) return

        val backendStatus = when {
            hasServer -> "✓ Installed (preserved on update)"
            hasBundled -> "✓ Bundled in APK (extracts locally, 0 MB download)"
            else -> "✗ Missing (~10 MB)"
        }
        binding.txtRuntimeSetupStatus.text = buildString {
            append("• Backend + node_modules: $backendStatus\n")
            append("• Node.js Engine: ${if (hasNode) "✓ Installed" else "✗ Missing (~15 MB)"}\n")
            append("• Media/PDF Tools: ${if (missingOptional.isEmpty()) "✓ All installed" else "Missing (${missingOptional.joinToString(", ")})"}\n")
            append("\nDownloaded tools & synced code stay preserved across future APK updates.")
        }

        val coreMissing = !hasNode || (!hasServer && !hasBundled)
        binding.btnInstallCoreRuntime.visibility = if (coreMissing) View.VISIBLE else View.GONE
        binding.btnInstallCoreRuntime.isEnabled = coreMissing
        val anyMissing = coreMissing || missingOptional.isNotEmpty()
        binding.btnInstallFullRuntime.visibility = if (anyMissing) View.VISIBLE else View.GONE
        binding.btnInstallFullRuntime.isEnabled = anyMissing
        binding.btnInstallFullRuntime.text = if (coreMissing) {
            "Install Everything (Core + FFmpeg + PDF Tools)"
        } else {
            "Install Remaining Media/PDF Tools (${missingOptional.size})"
        }
    }

    private fun installUltraLiteRuntime(includeOptionalTools: Boolean) {
        binding.updateProgressBar.visibility = View.VISIBLE
        binding.updateProgressBar.progress = 0
        binding.btnInstallCoreRuntime.isEnabled = false
        binding.btnInstallFullRuntime.isEnabled = false

        lifecycleScope.launch {
            try {
                if (!BackendExtractor.isServerInstalled(this@UpdateManagerActivity)) {
                    if (BackendExtractor.hasBundledArchive(this@UpdateManagerActivity)) {
                        binding.txtRuntimeSetupStatus.text = "Extracting bundled Backend + node_modules from APK..."
                        binding.updateProgressBar.progress = 20
                        BackendExtractor.prepare(this@UpdateManagerActivity)
                        binding.updateProgressBar.progress = 45
                    } else {
                        binding.txtRuntimeSetupStatus.text = "Fetching latest Backend Bundle release from GitHub..."
                        val res = UpdateManager.checkGitHubReleases(this@UpdateManagerActivity)
                        val asset = res.backendAsset
                            ?: throw IllegalStateException("No ayushserver_bundle.tgz found in latest GitHub Release (${res.latestTag}).")
                        val (file, sha) = UpdateManager.downloadAndVerify(this@UpdateManagerActivity, asset) { pct ->
                            runOnUiThread { binding.updateProgressBar.progress = (pct * 0.45).toInt() }
                        }
                        val ver = res.latestTag.removePrefix("v").removePrefix("V")
                        binding.txtRuntimeSetupStatus.text = "Extracting Backend Bundle (${sha.take(10)}...)..."
                        val ok = BackendExtractor.installDownloadedBundle(this@UpdateManagerActivity, file, ver)
                        if (!ok) {
                            throw IllegalStateException("Backend bundle verification failed.")
                        }
                    }
                }

                val pkgsToInstall = mutableListOf<String>()
                if (!BackendExtractor.isNodeInstalled(this@UpdateManagerActivity)) {
                    pkgsToInstall.add("nodejs-lts")
                }
                if (includeOptionalTools) {
                    DynamicToolsCatalog.loadTools(this@UpdateManagerActivity)
                        .filter { !it.required }
                        .map { it.packageName }
                        .forEach { pkg ->
                            if (!TermuxAptUpdater.isToolInstalled(this@UpdateManagerActivity, pkg)) {
                                pkgsToInstall.add(pkg)
                            }
                        }
                }

                if (pkgsToInstall.isNotEmpty()) {
                    TermuxAptUpdater.updateToolsFromTermuxRepo(
                        this@UpdateManagerActivity,
                        pkgsToInstall
                    ) { msg, pct ->
                        runOnUiThread {
                            binding.updateProgressBar.progress = 45 + ((pct * 55) / 100)
                            binding.txtRuntimeSetupStatus.text = msg
                        }
                    }
                }

                BackendExtractor.prepare(this@UpdateManagerActivity)
                refreshCurrentVersionLabel()
                refreshSetupCard()
                refreshInstalledTermuxToolsLabel()
                Toast.makeText(
                    this@UpdateManagerActivity,
                    "Runtime installed! You can now start the server.",
                    Toast.LENGTH_LONG
                ).show()
            } catch (e: Exception) {
                binding.txtRuntimeSetupStatus.text = "Setup failed: ${e.message}"
                refreshSetupCard()
            } finally {
                binding.updateProgressBar.visibility = View.GONE
            }
        }
    }

    private fun refreshCurrentVersionLabel() {
        val prefs = ServerPreferences(this)
        val backendVer = prefs.backendVersionOverride.ifBlank { BuildConfig.VERSION_NAME }
        binding.txtCurrentVersions.text =
            "Installed APK: v${BuildConfig.VERSION_NAME} (code ${BuildConfig.VERSION_CODE})\n" +
            "Backend Bundle: v$backendVer\n" +
            "App Source: https://github.com/${prefs.githubRepo}/releases"
    }

    private fun refreshProjectSyncLabel() {
        val sha = ProjectCodeUpdater.getLocalCommitSha(this)
        val shortSha = if (sha.isNotBlank()) sha.take(7) else "bundled"
        binding.txtProjectSyncStatus.text =
            "Current Project Commit: $shortSha (branch: main)\n" +
            "Sync webpages, server.js, pdf-routes.js, and studios directly without reinstalling the APK."
    }

    private fun renderProjectCheckResult(res: ProjectCheckResult) {
        val localShort = if (res.localCommitSha.isNotBlank()) res.localCommitSha.take(7) else "unknown"
        val remoteShort = res.remoteCommitSha.take(7)
        binding.txtProjectSyncStatus.text = buildString {
            append("Local: $localShort  |  Latest (main): $remoteShort\n")
            if (res.commitMessage.isNotBlank()) {
                append("Commit: ${res.commitMessage}\n")
            }
            if (res.updateAvailable) {
                val allNames = res.changedRuntimeFiles + res.removedRuntimeFiles.map { "[-] $it" }
                val filesPreview = allNames.take(8).joinToString(", ")
                val more = if (allNames.size > 8) " (+${allNames.size - 8} more)" else ""
                val modeLabel = if (res.diffMode) "Fast diff sync" else "Full runtime sync (~1.2 MB max)"
                append("\nUpdate available ($modeLabel, ${allNames.size} file(s)): $filesPreview$more")
            } else {
                append("\n✓ Project code & Web UI are already up to date!")
            }
        }
        binding.btnApplyProjectSync.visibility = if (res.updateAvailable) View.VISIBLE else View.GONE
        binding.btnApplyProjectSync.isEnabled = res.updateAvailable
        if (res.updateAvailable) {
            binding.btnApplyProjectSync.text = "Sync Project Code ($remoteShort) — Lightweight"
        }
    }

    private fun applyProjectSync(checkResult: ProjectCheckResult) {
        binding.updateProgressBar.visibility = View.VISIBLE
        binding.updateProgressBar.progress = 0
        binding.btnApplyProjectSync.isEnabled = false
        binding.btnCheckProjectSync.isEnabled = false

        lifecycleScope.launch {
            try {
                UpdateManager.backupDatabaseBeforeUpdate(this@UpdateManagerActivity)
                val wasRunning = ServerStateBus.state.value.status == ServerStatus.RUNNING
                if (wasRunning) {
                    binding.txtProjectSyncStatus.text = "Stopping running server safely..."
                    NodeForegroundService.stopAndWait(this@UpdateManagerActivity)
                }

                val syncRes = ProjectCodeUpdater.syncFromMainBranch(
                    this@UpdateManagerActivity,
                    checkResult
                ) { msg, pct ->
                    runOnUiThread {
                        binding.updateProgressBar.progress = pct
                        binding.txtProjectSyncStatus.text = msg
                    }
                }
                val prunedTools = TermuxAptUpdater.pruneRemovedToolsAfterSync(this@UpdateManagerActivity)
                refreshInstalledTermuxToolsLabel()
                refreshSetupCard()

                if (wasRunning) {
                    NodeForegroundService.startServer(this@UpdateManagerActivity)
                }

                latestProjectResult = checkResult.copy(
                    localCommitSha = syncRes.updatedCommitSha,
                    changedRuntimeFiles = emptyList(),
                    removedRuntimeFiles = emptyList(),
                    updateAvailable = false
                )
                binding.btnApplyProjectSync.visibility = View.GONE
                binding.btnApplyProjectSync.isEnabled = false
                val sizeLabel = if (syncRes.bytesDownloaded >= 1024 * 1024) {
                    String.format("%.2f MB", syncRes.bytesDownloaded / (1024.0 * 1024.0))
                } else {
                    "${(syncRes.bytesDownloaded / 1024.0).coerceAtLeast(1.0).toInt()} KB"
                }
                binding.txtProjectSyncStatus.text = buildString {
                    append("✓ Synced ${syncRes.filesUpdated} updated")
                    if (syncRes.filesRemoved > 0) append(", ${syncRes.filesRemoved} removed")
                    append(" file(s) ($sizeLabel) to ${syncRes.updatedCommitSha.take(7)}!\n")
                    if (prunedTools.isNotEmpty()) {
                        append("Removed deleted User Tools from storage: ${prunedTools.joinToString(", ")}\n")
                    }
                    append("Database, node_modules, and user files preserved.")
                    if (syncRes.dependenciesChanged) {
                        append("\n\nNote: package.json dependencies changed. If new npm modules are required, apply a Backend Bundle (.tgz) update.")
                    }
                }
                Toast.makeText(
                    this@UpdateManagerActivity,
                    "Project code updated to ${syncRes.updatedCommitSha.take(7)}!",
                    Toast.LENGTH_LONG
                ).show()
            } catch (e: Exception) {
                binding.txtProjectSyncStatus.text = "Project sync failed safely (rolled back): ${e.message}"
                binding.btnApplyProjectSync.isEnabled = true
            } finally {
                binding.updateProgressBar.visibility = View.GONE
                binding.btnCheckProjectSync.isEnabled = true
            }
        }
    }

    private fun refreshInstalledTermuxToolsLabel() {
        val installed = TermuxAptUpdater.getInstalledVersions(this)
        binding.txtTermuxToolsStatus.text = TermuxAptUpdater.getManagedTools(this).joinToString("\n") { spec ->
            val (ver, src) = installed[spec.packageName] ?: ("unknown" to "Bundled APK")
            "• ${spec.displayName}: $ver ($src)"
        } + "\n\nRepo: https://packages-cf.termux.dev/apt/termux-main"
    }

    private fun renderTermuxCheckResult(res: TermuxRepoCheckResult) {
        val updatableCount = res.tools.count { it.updateAvailable }
        val lines = res.tools.joinToString("\n") { item ->
            if (item.updateAvailable) {
                "• ${item.displayName}: ${item.installedVersion} → ${item.latestVersion} (UPDATE)"
            } else {
                "• ${item.displayName}: ${item.installedVersion} (Latest, ${item.source})"
            }
        }
        binding.txtTermuxToolsStatus.text = buildString {
            append("Mirror: ${res.mirrorUrl} (${res.indexPackagesCount} pkgs)\n\n")
            append(lines)
            append("\n\n")
            if (updatableCount > 0) {
                append("$updatableCount tool update(s) available from Termux APT.")
            } else {
                append("✓ All native tools are already on the latest Termux versions.")
            }
        }

        binding.btnUpdateTermuxTools.visibility = if (updatableCount > 0) View.VISIBLE else View.GONE
        binding.btnUpdateTermuxTools.isEnabled = updatableCount > 0
        if (updatableCount > 0) {
            binding.btnUpdateTermuxTools.text = "Update $updatableCount Tool(s) from Termux Repo"
        }
    }

    private fun updateToolsFromTermuxRepo(targets: List<String>) {
        binding.updateProgressBar.visibility = View.VISIBLE
        binding.updateProgressBar.progress = 0
        binding.btnUpdateTermuxTools.isEnabled = false
        binding.btnCheckTermuxTools.isEnabled = false

        lifecycleScope.launch {
            try {
                UpdateManager.backupDatabaseBeforeUpdate(this@UpdateManagerActivity)
                val wasRunning = ServerStateBus.state.value.status == ServerStatus.RUNNING
                if (wasRunning) {
                    binding.txtTermuxToolsStatus.text = "Stopping server before updating native binaries..."
                    NodeForegroundService.stopAndWait(this@UpdateManagerActivity)
                }

                val updated = TermuxAptUpdater.updateToolsFromTermuxRepo(
                    this@UpdateManagerActivity,
                    targets
                ) { msg, pct ->
                    runOnUiThread {
                        binding.updateProgressBar.progress = pct
                        binding.txtTermuxToolsStatus.text = msg
                    }
                }

                if (wasRunning) {
                    NodeForegroundService.startServer(this@UpdateManagerActivity)
                }

                val summary = updated.entries.joinToString(", ") { "${it.key}=${it.value}" }
                refreshSetupCard()
                refreshInstalledTermuxToolsLabel()
                binding.btnUpdateTermuxTools.visibility = View.GONE
                binding.btnUpdateTermuxTools.isEnabled = false
                Toast.makeText(
                    this@UpdateManagerActivity,
                    "Updated from Termux APT: $summary",
                    Toast.LENGTH_LONG
                ).show()
            } catch (e: Exception) {
                binding.txtTermuxToolsStatus.text = "Termux tool update failed safely (rolled back): ${e.message}"
            } finally {
                binding.updateProgressBar.visibility = View.GONE
                binding.btnCheckTermuxTools.isEnabled = true
            }
        }
    }

    private fun renderCheckResult(res: UpdateCheckResult) {
        val anyUpdate = res.apkUpdateAvailable || res.backendUpdateAvailable
        binding.txtUpdateStatus.text = buildString {
            append("Latest Release: ${res.releaseName} (${res.latestTag})\n")
            if (anyUpdate) {
                append("Status: New update available (${res.latestTag})!")
            } else {
                append("Status: ✓ You are already on the latest version (${res.latestTag}).")
            }
            append("\n\n${res.nativeToolsNote}")
        }
        binding.txtReleaseNotes.text = res.releaseNotes

        val canApkUpdate = res.apkUpdateAvailable && res.apkAsset != null
        val canBackendUpdate = res.backendUpdateAvailable && res.backendAsset != null

        binding.btnInstallApkUpdate.visibility = if (canApkUpdate) View.VISIBLE else View.GONE
        binding.btnInstallApkUpdate.isEnabled = canApkUpdate
        if (canApkUpdate) {
            binding.btnInstallApkUpdate.text = "Download & Install APK (${res.latestTag})"
        }

        binding.btnInstallBackendUpdate.visibility = if (canBackendUpdate) View.VISIBLE else View.GONE
        binding.btnInstallBackendUpdate.isEnabled = canBackendUpdate
        if (canBackendUpdate) {
            binding.btnInstallBackendUpdate.text = "Download & Apply Backend Bundle (${res.latestTag})"
        }
    }

    private fun downloadAndInstallApk(asset: ReleaseAssetInfo) {
        binding.updateProgressBar.visibility = View.VISIBLE
        binding.updateProgressBar.progress = 0
        binding.btnInstallApkUpdate.isEnabled = false

        lifecycleScope.launch {
            try {
                UpdateManager.backupDatabaseBeforeUpdate(this@UpdateManagerActivity)
                val (file, sha) = UpdateManager.downloadAndVerify(this@UpdateManagerActivity, asset) { pct ->
                    runOnUiThread { binding.updateProgressBar.progress = pct }
                }
                binding.txtUpdateStatus.text = "Verified SHA-256 (${sha.take(12)}...). Launching Android Package Installer..."
                val launched = UpdateManager.launchApkInstaller(this@UpdateManagerActivity, file)
                if (!launched) {
                    Toast.makeText(
                        this@UpdateManagerActivity,
                        "Allow 'Install unknown apps' for AyushServer Studio, then tap again.",
                        Toast.LENGTH_LONG
                    ).show()
                }
            } catch (e: Exception) {
                binding.txtUpdateStatus.text = "APK update failed safely (no data modified): ${e.message}"
            } finally {
                binding.updateProgressBar.visibility = View.GONE
                val res = latestResult
                binding.btnInstallApkUpdate.isEnabled = res != null && res.apkUpdateAvailable && res.apkAsset != null
            }
        }
    }

    private fun downloadAndApplyBackend(asset: ReleaseAssetInfo, newVersion: String) {
        binding.updateProgressBar.visibility = View.VISIBLE
        binding.updateProgressBar.progress = 0
        binding.btnInstallBackendUpdate.isEnabled = false

        lifecycleScope.launch {
            try {
                UpdateManager.backupDatabaseBeforeUpdate(this@UpdateManagerActivity)
                val (file, sha) = UpdateManager.downloadAndVerify(this@UpdateManagerActivity, asset) { pct ->
                    runOnUiThread { binding.updateProgressBar.progress = pct }
                }
                val wasRunning = ServerStateBus.state.value.status == ServerStatus.RUNNING
                if (wasRunning) {
                    binding.txtUpdateStatus.text = "Stopping server before applying backend bundle..."
                    NodeForegroundService.stopAndWait(this@UpdateManagerActivity)
                }
                val ok = BackendExtractor.installDownloadedBundle(this@UpdateManagerActivity, file, newVersion)
                if (ok) {
                    refreshCurrentVersionLabel()
                    refreshSetupCard()
                    latestResult = latestResult?.copy(
                        currentBackendVersion = newVersion,
                        backendUpdateAvailable = false
                    )
                    latestResult?.let { renderCheckResult(it) }
                    binding.txtUpdateStatus.text = "Backend updated to v$newVersion (SHA-256 ${sha.take(12)}...). Database & user data preserved."
                    if (wasRunning) {
                        NodeForegroundService.startServer(this@UpdateManagerActivity)
                    }
                } else {
                    binding.txtUpdateStatus.text = "Backend update failed verification and was rolled back safely."
                }
            } catch (e: Exception) {
                binding.txtUpdateStatus.text = "Backend update error: ${e.message}"
            } finally {
                binding.updateProgressBar.visibility = View.GONE
                val res = latestResult
                val stillAvailable = res != null && res.backendUpdateAvailable && res.backendAsset != null
                binding.btnInstallBackendUpdate.isEnabled = stillAvailable
                binding.btnInstallBackendUpdate.visibility = if (stillAvailable) View.VISIBLE else View.GONE
            }
        }
    }
}
