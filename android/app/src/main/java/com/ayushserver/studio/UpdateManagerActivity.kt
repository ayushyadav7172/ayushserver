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

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityUpdateManagerBinding.inflate(layoutInflater)
        setContentView(binding.root)

        val prefs = ServerPreferences(this)
        val backendVer = prefs.backendVersionOverride.ifBlank { BuildConfig.VERSION_NAME }
        binding.txtCurrentVersions.text =
            "Installed APK: v${BuildConfig.VERSION_NAME} (code ${BuildConfig.VERSION_CODE})\n" +
            "Backend Bundle: v$backendVer\n" +
            "Source: https://github.com/${prefs.githubRepo}/releases"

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
            binding.txtUpdateStatus.text = "Checking GitHub Releases..."
            lifecycleScope.launch {
                try {
                    val res = UpdateManager.checkGitHubReleases(this@UpdateManagerActivity)
                    latestResult = res
                    binding.txtUpdateStatus.text = buildString {
                        append("Latest Release: ${res.releaseName} (${res.latestTag})\n")
                        append(
                            if (res.apkUpdateAvailable) "Status: New update available!"
                            else "Status: You are on the latest version."
                        )
                        append("\n\n${res.nativeToolsNote}")
                    }
                    binding.txtReleaseNotes.text = res.releaseNotes
                    binding.btnInstallApkUpdate.isEnabled = res.apkAsset != null
                    binding.btnInstallBackendUpdate.isEnabled = res.backendAsset != null
                } catch (e: Exception) {
                    binding.txtUpdateStatus.text = "Update check failed: ${e.message}"
                } finally {
                    binding.btnCheckUpdates.isEnabled = true
                }
            }
        }

        binding.btnInstallApkUpdate.setOnClickListener {
            val asset = latestResult?.apkAsset ?: return@setOnClickListener
            downloadAndInstallApk(asset)
        }

        binding.btnInstallBackendUpdate.setOnClickListener {
            val asset = latestResult?.backendAsset ?: return@setOnClickListener
            val tag = latestResult?.latestTag?.removePrefix("v") ?: "custom"
            downloadAndApplyBackend(asset, tag)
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
                binding.btnInstallApkUpdate.isEnabled = true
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
                binding.btnInstallBackendUpdate.isEnabled = true
            }
        }
    }
}
