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
        LiveStyle.screen(binding.root,"UpdateManagerScreen")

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
        val ffmpegInstalled = TermuxAptUpdater.isToolInstalled(this, "ffmpeg")
        val showCard = BuildConfig.IS_ULTRA_LITE && !ffmpegInstalled
        binding.cardRuntimeSetup.visibility = if (showCard) View.VISIBLE else View.GONE
        if (!showCard) return

        binding.txtRuntimeSetupStatus.text = buildString {
            append("• FFmpeg + FFprobe (Media Streaming): ✗ Not installed\n")
            append("\nDownloaded tools stay preserved across future APK updates.")
        }

        binding.btnInstallCoreRuntime.visibility = View.VISIBLE
        binding.btnInstallCoreRuntime.isEnabled = true
        binding.btnInstallCoreRuntime.text = "Install FFmpeg + FFprobe (~18 MB)"
        binding.btnInstallFullRuntime.visibility = View.GONE
    }

    private fun installUltraLiteRuntime(@Suppress("UNUSED_PARAMETER") includeOptionalTools: Boolean) {
        binding.updateProgressBar.visibility = View.VISIBLE
        binding.updateProgressBar.progress = 0
        binding.btnInstallCoreRuntime.isEnabled = false
        binding.btnInstallFullRuntime.isEnabled = false

        lifecycleScope.launch {
            try {
                val pkgsToInstall = DynamicToolsCatalog.loadTools(this@UpdateManagerActivity)
                    .map { it.packageName }
                    .filter { !TermuxAptUpdater.isToolInstalled(this@UpdateManagerActivity, it) }

                if (pkgsToInstall.isNotEmpty()) {
                    TermuxAptUpdater.updateToolsFromTermuxRepo(
                        this@UpdateManagerActivity,
                        pkgsToInstall
                    ) { msg, pct ->
                        runOnUiThread {
                            binding.updateProgressBar.progress = pct
                            binding.txtRuntimeSetupStatus.text = msg
                        }
                    }
                }

                refreshCurrentVersionLabel()
                refreshSetupCard()
                refreshInstalledTermuxToolsLabel()
                Toast.makeText(
                    this@UpdateManagerActivity,
                    "FFmpeg tools installed!",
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
        binding.txtCurrentVersions.text =
            "Installed APK: v${BuildConfig.VERSION_NAME} (code ${BuildConfig.VERSION_CODE})\n" +
            "Engine: SHTTPS (Embedded Java HTTP + FFmpeg Player)\n" +
            "App Source: https://github.com/${prefs.githubRepo}/releases"
    }

    private fun refreshProjectSyncLabel() {
        val sha = ProjectCodeUpdater.getLocalCommitSha(this)
        val shortSha = if (sha.isNotBlank()) sha.take(7) else "bundled"
        binding.txtProjectSyncStatus.text =
            "Current Project Commit: $shortSha (branch: main)\n" +
            "Sync SHTTPS Media Player & app UI directly from GitHub without reinstalling the APK."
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

                if (prunedTools.isNotEmpty() && SimpleServerStateBus.state.value.status == ServerStatus.RUNNING) {
                    SimpleServerService.restartServer(this@UpdateManagerActivity)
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
                    append("SHTTPS settings & user files preserved.")
                }
                Toast.makeText(
                    this@UpdateManagerActivity,
                    "Player & UI synced to ${syncRes.updatedCommitSha.take(7)}!",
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
                val wasRunning = SimpleServerStateBus.state.value.status == ServerStatus.RUNNING
                if (wasRunning) {
                    binding.txtTermuxToolsStatus.text = "Stopping SHTTPS before updating FFmpeg..."
                    SimpleServerService.stopServer(this@UpdateManagerActivity)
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
                    SimpleServerService.startServer(this@UpdateManagerActivity)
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

    private fun downloadAndApplyBackend(@Suppress("UNUSED_PARAMETER") asset: ReleaseAssetInfo, @Suppress("UNUSED_PARAMETER") newVersion: String) {
        Toast.makeText(this, "Node backend bundle is removed; only SHTTPS APK updates apply.", Toast.LENGTH_SHORT).show()
    }
}
