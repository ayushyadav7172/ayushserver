package com.ayushserver.studio

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.ayushserver.studio.databinding.ActivityMainBinding
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.net.Inet4Address
import java.net.NetworkInterface

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private lateinit var prefs: ServerPreferences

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

        lifecycleScope.launch {
            ServerStateBus.state.collect { state ->
                renderServerState(state)
            }
        }

        if (prefs.autoStartOnLaunch && ServerStateBus.state.value.status == ServerStatus.STOPPED) {
            startServerWithNotificationCheck()
        }
    }

    override fun onResume() {
        super.onResume()
        refreshRuntimeSummary()
    }

    private fun startServerWithNotificationCheck() {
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

        if (prefs.allowNetworkAccess) {
            val lanIp = findLanIpv4()
            binding.txtNetworkHint.text = if (lanIp != null) {
                "LAN enabled: http://$lanIp:$port (and 127.0.0.1:$port)"
            } else {
                "LAN enabled (0.0.0.0:$port)"
            }
        } else {
            binding.txtNetworkHint.text = "Loopback 127.0.0.1:$port (Cloudflare Tunnel compatible)"
        }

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
                val tools = listOf(
                    "Node.js" to "libayush_node.so",
                    "FFmpeg" to "libayush_ffmpeg.so",
                    "FFprobe" to "libayush_ffprobe.so",
                    "qpdf" to "libayush_qpdf.so",
                    "Ghostscript" to "libayush_gs.so",
                    "pdftoppm" to "libayush_pdftoppm.so",
                    "pdfinfo" to "libayush_pdfinfo.so"
                ).joinToString("\n") { (name, so) ->
                    val f = File(nativeDir, so)
                    val ok = f.exists() && f.canExecute()
                    "• $name: ${if (ok) "Bundled & Executable" else "Missing"}"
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
                "$tools\n• SAF Folders: $safCount granted\n• /sdcard All Files Access: ${if (allFiles) "Granted" else "Not granted (SAF available)"}"
            }
            binding.txtRuntimeSummary.text = summary
        }
    }

    private fun findLanIpv4(): String? {
        return try {
            val interfaces = NetworkInterface.getNetworkInterfaces() ?: return null
            for (intf in interfaces) {
                if (!intf.isUp || intf.isLoopback) continue
                for (addr in intf.inetAddresses) {
                    if (addr is Inet4Address && !addr.isLoopbackAddress) {
                        return addr.hostAddress
                    }
                }
            }
            null
        } catch (_: Exception) {
            null
        }
    }
}
