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

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityUpdateManagerBinding.inflate(layoutInflater)
        setContentView(binding.root)

        refreshCurrentVersionLabel()
        refreshInstalledTermuxToolsLabel()

        binding.btnBackupDbNow.setOnClickListener {
            val backup = UpdateManager.backupDatabaseBeforeUpdate(this)
            if (backup != null) {
                Toast.makeText(this, "Database backed up: ${backup.name}", Toast.LENGTH_LONG).show()
            } else {
                Toast.makeText(this, "No database file exists yet to back up.", Toast.LENGTH_SHORT).show()
            }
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

    private fun refreshCurrentVersionLabel() {
        val prefs = ServerPreferences(this)
        val backendVer = prefs.backendVersionOverride.ifBlank { BuildConfig.VERSION_NAME }
        binding.txtCurrentVersions.text =
            "Installed APK: v${BuildConfig.VERSION_NAME} (code ${BuildConfig.VERSION_CODE})\n" +
            "Backend Bundle: v$backendVer\n" +
            "App Source: https://github.com/${prefs.githubRepo}/releases"
    }

    private fun refreshInstalledTermuxToolsLabel() {
        val installed = TermuxAptUpdater.getInstalledVersions(this)
        binding.txtTermuxToolsStatus.text = TermuxAptUpdater.MANAGED_TOOLS.joinToString("\n") { (pkg, label) ->
            val (ver, src) = installed[pkg] ?: ("unknown" to "Bundled APK")
            "• $label: $ver ($src)"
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
                    NodeForegroundService.stopServer(this@UpdateManagerActivity)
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
                    NodeForegroundService.stopServer(this@UpdateManagerActivity)
                }
                val ok = BackendExtractor.installDownloadedBundle(this@UpdateManagerActivity, file, newVersion)
                if (ok) {
                    refreshCurrentVersionLabel()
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
