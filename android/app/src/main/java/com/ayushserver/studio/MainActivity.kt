package com.ayushserver.studio

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.AdapterView
import android.widget.BaseAdapter
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.lifecycle.lifecycleScope
import com.ayushserver.studio.databinding.ActivityMainBinding
import com.ayushserver.studio.databinding.DialogQrCodeBinding
import com.ayushserver.studio.databinding.ItemAddressSpinnerDropdownBinding
import com.ayushserver.studio.databinding.ItemAddressSpinnerSelectedBinding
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
        binding.btnAppSettings.setOnClickListener {
            startActivity(Intent(this, AppSettingsActivity::class.java))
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
            copyUrlToClipboard(entry.url)
        }

        binding.btnQrPrimaryUrl.setOnClickListener {
            val addresses = latestAddresses.ifEmpty { NetworkAddressHelper.getAllIpv4Addresses(prefs.port) }
            showQrDialog(getSelectedAddress(addresses), addresses)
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
            binding.spinnerAddressSelector.adapter = AddressSpinnerAdapter(addresses, allowLan)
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
        dialog.window?.setBackgroundDrawableResource(android.R.color.transparent)

        fun renderSelected(entry: ServerAddressEntry) {
            currentEntry = entry
            dialogBinding.txtQrUrl.text = entry.url
            val showLanWarn = !entry.isLoopback && !allowLan
            dialogBinding.txtQrLanWarning.visibility = if (showLanWarn) View.VISIBLE else View.GONE
            try {
                dialogBinding.imgQrCode.setImageBitmap(NetworkAddressHelper.generateQrBitmap(entry.url))
            } catch (e: Exception) {
                Toast.makeText(this, "QR generation failed: ${e.message}", Toast.LENGTH_SHORT).show()
            }
        }

        val initialIndex = addresses.indexOfFirst { it.ip == initialEntry.ip }.takeIf { it >= 0 } ?: 0
        dialogBinding.spinnerQrAddress.adapter = AddressSpinnerAdapter(addresses, allowLan)
        dialogBinding.spinnerQrAddress.setSelection(initialIndex, false)
        dialogBinding.spinnerQrAddress.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                val chosen = addresses.getOrNull(position) ?: return
                renderSelected(chosen)
            }

            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }

        renderSelected(addresses[initialIndex])

        dialogBinding.btnQrCopyUrl.setOnClickListener {
            copyUrlToClipboard(currentEntry.url)
        }
        dialogBinding.btnQrClose.setOnClickListener {
            dialog.dismiss()
        }

        dialog.show()
    }

    private inner class AddressSpinnerAdapter(
        private val items: List<ServerAddressEntry>,
        private val allowLan: Boolean
    ) : BaseAdapter() {

        private val inflater = LayoutInflater.from(this@MainActivity)

        override fun getCount(): Int = items.size
        override fun getItem(position: Int): ServerAddressEntry = items[position]
        override fun getItemId(position: Int): Long = position.toLong()

        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
            val viewBinding = if (convertView == null) {
                ItemAddressSpinnerSelectedBinding.inflate(inflater, parent, false)
            } else {
                ItemAddressSpinnerSelectedBinding.bind(convertView)
            }
            val item = items[position]
            viewBinding.txtSelectedNetworkType.text = item.networkType
            viewBinding.txtSelectedUrl.text = item.url
            val (label, colorRes) = reachabilityLabel(item)
            viewBinding.txtSelectedReachable.text = label
            viewBinding.txtSelectedReachable.setTextColor(ContextCompat.getColor(this@MainActivity, colorRes))
            return viewBinding.root
        }

        override fun getDropDownView(position: Int, convertView: View?, parent: ViewGroup): View {
            val viewBinding = if (convertView == null) {
                ItemAddressSpinnerDropdownBinding.inflate(inflater, parent, false)
            } else {
                ItemAddressSpinnerDropdownBinding.bind(convertView)
            }
            val item = items[position]
            viewBinding.txtDropNetworkType.text = item.networkType
            viewBinding.txtDropUrl.text = item.url
            val (label, colorRes) = reachabilityLabel(item)
            viewBinding.txtDropReachable.text = label
            viewBinding.txtDropReachable.setTextColor(ContextCompat.getColor(this@MainActivity, colorRes))
            return viewBinding.root
        }

        private fun reachabilityLabel(item: ServerAddressEntry): Pair<String, Int> {
            return when {
                item.isLoopback -> "Local / Tunnel" to R.color.status_green
                allowLan -> "LAN Active" to R.color.status_green
                else -> "LAN OFF" to R.color.status_amber
            }
        }
    }
}
