package com.ayushserver.studio

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.view.LayoutInflater
import android.view.View
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.ayushserver.studio.databinding.ActivityMainBinding
import com.ayushserver.studio.databinding.DialogQrCodeBinding
import com.ayushserver.studio.databinding.ItemServerAddressBinding
import com.google.android.material.button.MaterialButton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private lateinit var prefs: ServerPreferences
    private var latestAddresses: List<ServerAddressEntry> = emptyList()

    private val notifPermLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { _ ->
        NodeForegroundService.startServer(this)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        prefs = ServerPreferences(this)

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
        binding.btnSettings.setOnClickListener {
            startActivity(Intent(this, SettingsActivity::class.java))
        }
        binding.btnUpdates.setOnClickListener {
            startActivity(Intent(this, UpdateManagerActivity::class.java))
        }

        binding.btnCopyPrimaryUrl.setOnClickListener {
            copyUrlToClipboard(binding.txtLocalUrl.text.toString())
        }

        binding.btnQrPrimaryUrl.setOnClickListener {
            val addresses = latestAddresses.ifEmpty { NetworkAddressHelper.getAllIpv4Addresses(prefs.port) }
            val defaultEntry = if (prefs.allowNetworkAccess) {
                addresses.firstOrNull { !it.isLoopback } ?: addresses.first()
            } else {
                addresses.first()
            }
            showQrDialog(defaultEntry, addresses)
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
    }

    override fun onResume() {
        super.onResume()
        refreshRuntimeSummary()
        refreshIpv4Addresses(showToast = false)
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

        binding.statusDot.setBackgroundColor(dotColor)
        binding.txtStatusTitle.text = title
        binding.txtStatusDetail.text = state.statusDetail

        val port = prefs.port
        val localUrl = "http://127.0.0.1:$port"
        binding.txtLocalUrl.text = localUrl

        refreshIpv4Addresses(showToast = false)

        binding.txtWakeLockBadge.text = if (state.wakeLockHeld) "WakeLock: Active" else "WakeLock: Idle"
        binding.btnStartServer.isEnabled = state.status == ServerStatus.STOPPED || state.status == ServerStatus.ERROR
        binding.btnStopServer.isEnabled = state.status == ServerStatus.RUNNING || state.status == ServerStatus.STARTING
        binding.btnRestartServer.isEnabled = state.status == ServerStatus.RUNNING
        binding.btnOpenBrowser.isEnabled = state.status == ServerStatus.RUNNING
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

            val lanEntry = addresses.firstOrNull { !it.isLoopback }
            binding.txtNetworkHint.text = if (allowLan) {
                if (lanEntry != null) {
                    "LAN enabled: ${lanEntry.url} (${lanEntry.networkType})"
                } else {
                    "LAN enabled (0.0.0.0:$port)"
                }
            } else {
                "Loopback 127.0.0.1:$port (Cloudflare Tunnel compatible)"
            }

            renderIpv4AddressList(addresses, allowLan)
            if (showToast) {
                Toast.makeText(
                    this@MainActivity,
                    "Found ${addresses.size} IPv4 address(es).",
                    Toast.LENGTH_SHORT
                ).show()
            }
        }
    }

    private fun renderIpv4AddressList(addresses: List<ServerAddressEntry>, allowLan: Boolean) {
        val container = binding.containerIpv4Addresses
        container.removeAllViews()
        val inflater = LayoutInflater.from(this)

        for (entry in addresses) {
            val itemBinding = ItemServerAddressBinding.inflate(inflater, container, false)
            itemBinding.txtAddressNetworkType.text = entry.networkType
            itemBinding.txtAddressUrl.text = entry.url

            val reachable = entry.isLoopback || allowLan
            if (reachable) {
                itemBinding.txtAddressReachable.text = if (entry.isLoopback) "Local / Tunnel" else "LAN Active"
                itemBinding.txtAddressReachable.setTextColor(ContextCompat.getColor(this, R.color.status_green))
            } else {
                itemBinding.txtAddressReachable.text = "LAN OFF in Settings"
                itemBinding.txtAddressReachable.setTextColor(ContextCompat.getColor(this, R.color.status_amber))
            }

            itemBinding.btnCopyAddress.setOnClickListener {
                copyUrlToClipboard(entry.url)
            }
            itemBinding.btnQrAddress.setOnClickListener {
                showQrDialog(entry, addresses)
            }
            container.addView(itemBinding.root)
        }
    }

    private fun copyUrlToClipboard(url: String) {
        val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        clipboard.setPrimaryClip(ClipData.newPlainText("AyushServer URL", url))
        Toast.makeText(this, "Copied: $url", Toast.LENGTH_SHORT).show()
    }

    private fun showQrDialog(initialEntry: ServerAddressEntry, addresses: List<ServerAddressEntry>) {
        val dialogBinding = DialogQrCodeBinding.inflate(layoutInflater)
        val allowLan = prefs.allowNetworkAccess
        var currentEntry = initialEntry

        val dialog = AlertDialog.Builder(this)
            .setView(dialogBinding.root)
            .create()

        fun renderSelected(entry: ServerAddressEntry) {
            currentEntry = entry
            dialogBinding.txtQrNetworkType.text = entry.networkType
            dialogBinding.txtQrUrl.text = entry.url
            val showLanWarn = !entry.isLoopback && !allowLan
            dialogBinding.txtQrLanWarning.visibility = if (showLanWarn) View.VISIBLE else View.GONE
            try {
                dialogBinding.imgQrCode.setImageBitmap(NetworkAddressHelper.generateQrBitmap(entry.url))
            } catch (e: Exception) {
                Toast.makeText(this, "QR generation failed: ${e.message}", Toast.LENGTH_SHORT).show()
            }
        }

        val switchButtons = mutableListOf<Pair<ServerAddressEntry, MaterialButton>>()
        dialogBinding.qrAddressListContainer.removeAllViews()
        for (entry in addresses) {
            val btn = MaterialButton(
                this,
                null,
                com.google.android.material.R.attr.materialButtonOutlinedStyle
            ).apply {
                text = "${entry.networkType} — ${entry.ip}"
                textSize = 12f
                isAllCaps = false
                setOnClickListener {
                    renderSelected(entry)
                    switchButtons.forEach { (item, b) ->
                        b.strokeColor = ContextCompat.getColorStateList(
                            this@MainActivity,
                            if (item.ip == entry.ip) R.color.accent_blue else R.color.stroke_subtle
                        )
                    }
                }
            }
            switchButtons.add(entry to btn)
            dialogBinding.qrAddressListContainer.addView(btn)
        }

        renderSelected(initialEntry)
        switchButtons.forEach { (item, b) ->
            b.strokeColor = ContextCompat.getColorStateList(
                this@MainActivity,
                if (item.ip == initialEntry.ip) R.color.accent_blue else R.color.stroke_subtle
            )
        }

        dialogBinding.btnQrCopyUrl.setOnClickListener {
            copyUrlToClipboard(currentEntry.url)
        }
        dialogBinding.btnQrClose.setOnClickListener {
            dialog.dismiss()
        }

        dialog.show()
    }
}
