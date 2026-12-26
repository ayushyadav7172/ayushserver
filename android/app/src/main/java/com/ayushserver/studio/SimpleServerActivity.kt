package com.ayushserver.studio

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.view.View
import android.widget.AdapterView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.lifecycle.lifecycleScope
import com.ayushserver.studio.databinding.ActivitySimpleServerBinding
import com.phlox.simpleserver.SHTTPSApp
import com.phlox.simpleserver.SHTTPSConfig
import com.phlox.simpleserver.auth.User
import com.phlox.simpleserver.utils.Utils
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.EnumSet
import java.util.Objects

class SimpleServerActivity : AppCompatActivity() {

    private lateinit var binding: ActivitySimpleServerBinding
    private lateinit var prefs: ServerPreferences
    private var latestAddresses: List<ServerAddressEntry> = emptyList()
    private var selectedIp: String = "127.0.0.1"
    private var suppressSpinnerCallback: Boolean = false
    private var lastAddressSignature: String = ""

    private val safFolderPicker = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            val treeUri = result.data?.data ?: return@registerForActivityResult
            val flags = (result.data?.flags ?: 0) and
                (Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
            try {
                contentResolver.takePersistableUriPermission(
                    treeUri,
                    if (flags != 0) flags else (Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
                )
            } catch (_: Exception) {
            }
            val cfg = AyushServerApp.getShttpsConfig(this)
            cfg.setRootDir(treeUri.toString())
            binding.txtSimpleRootDir.text = treeUri.toString()
            applyConfigAndRestartIfRunning("Root folder updated to SAF folder.")
        }
    }

    private val notifPermLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { _ ->
        SimpleServerService.startServer(this)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivitySimpleServerBinding.inflate(layoutInflater)
        setContentView(binding.root)

        prefs = ServerPreferences(this)
        loadCurrentConfigIntoUi()

        binding.btnSimpleStart.setOnClickListener { startSimpleServerWithNotifCheck() }
        binding.btnSimpleStop.setOnClickListener { SimpleServerService.stopServer(this) }
        binding.btnSimpleRestart.setOnClickListener { SimpleServerService.restartServer(this) }

        binding.btnOpenSimpleWebUi.setOnClickListener {
            val st = SimpleServerStateBus.state.value
            if (st.status != ServerStatus.RUNNING) {
                Toast.makeText(this, "Start Simple HTTP Server first.", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            val intent = Intent(this, WebViewActivity::class.java).apply {
                putExtra(WebViewActivity.EXTRA_URL, "http://127.0.0.1:${st.port}/")
                putExtra(WebViewActivity.EXTRA_TITLE, "Simple HTTP Server (:${st.port})")
            }
            startActivity(intent)
        }

        binding.btnSimpleLogs.setOnClickListener {
            val intent = Intent(this, LogsActivity::class.java).apply {
                putExtra(LogsActivity.EXTRA_LOG_SOURCE, LogsActivity.SOURCE_SIMPLE)
            }
            startActivity(intent)
        }

        binding.btnSimpleRefreshIps.setOnClickListener {
            refreshIpv4Addresses(showToast = true)
        }

        binding.spinnerSimpleAddress.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                if (suppressSpinnerCallback) return
                val entry = latestAddresses.getOrNull(position) ?: return
                selectedIp = entry.ip
            }

            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }

        binding.btnSimpleCopyUrl.setOnClickListener {
            AddressUiHelper.copyUrlToClipboard(this, getSelectedAddress().url)
        }

        binding.btnSimpleQrUrl.setOnClickListener {
            val cfg = AyushServerApp.getShttpsConfig(this)
            val addresses = latestAddresses.ifEmpty { NetworkAddressHelper.getAllIpv4Addresses(cfg.port) }
            AddressUiHelper.showQrDialog(
                context = this,
                layoutInflater = layoutInflater,
                initialEntry = getSelectedAddress(addresses),
                addresses = addresses,
                allowLan = prefs.simpleServerAllowLan
            )
        }

        binding.btnSimplePickSaf.setOnClickListener {
            val intent = Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).apply {
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
                addFlags(Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
            }
            safFolderPicker.launch(intent)
        }

        binding.btnSimpleUseSdcard.setOnClickListener {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && !Environment.isExternalStorageManager()) {
                Toast.makeText(this, "Grant All Files Access (/sdcard) in Network Setup or use Pick Folder (SAF).", Toast.LENGTH_LONG).show()
                return@setOnClickListener
            }
            val sdPath = Environment.getExternalStorageDirectory().absolutePath
            AyushServerApp.getShttpsConfig(this).setRootDir(sdPath)
            binding.txtSimpleRootDir.text = sdPath
            applyConfigAndRestartIfRunning("Root folder set to $sdPath.")
        }

        binding.btnSimpleUsePrivate.setOnClickListener {
            val appPath = filesDir.absolutePath
            AyushServerApp.getShttpsConfig(this).setRootDir(appPath)
            binding.txtSimpleRootDir.text = appPath
            applyConfigAndRestartIfRunning("Root folder set to app private folder.")
        }

        binding.radioGroupSimpleAuth.setOnCheckedChangeListener { _, checkedId ->
            binding.layoutSimpleAuthCredentials.visibility =
                if (checkedId == R.id.radioSimpleAuthNone) View.GONE else View.VISIBLE
        }

        binding.btnSimpleSaveConfig.setOnClickListener {
            saveConfigurationFromUi()
        }

        lifecycleScope.launch {
            SimpleServerStateBus.state.collect { state ->
                renderState(state)
            }
        }
    }

    override fun onResume() {
        super.onResume()
        refreshIpv4Addresses(showToast = false)
    }

    private fun loadCurrentConfigIntoUi() {
        val cfg = AyushServerApp.getShttpsConfig(this)
        binding.edtSimplePort.setText(cfg.port.toString())
        binding.txtSimpleRootDir.text = cfg.rootDir?.uri ?: filesDir.absolutePath
        binding.switchSimpleAllowEdit.isChecked = cfg.allowEditing
        binding.switchSimpleRenderFolders.isChecked = cfg.renderFolders
        binding.switchSimpleRedirectIndex.isChecked = cfg.redirectToIndex
        binding.switchSimpleWebDav.isChecked = cfg.webDavSupport
        binding.switchSimpleDatabase.isChecked = cfg.isDatabaseEnabled
        binding.switchSimpleAllowLan.isChecked = prefs.simpleServerAllowLan
        binding.switchSimpleAutoStart.isChecked = prefs.simpleServerAutoStart

        val authId = when (cfg.authMode) {
            SHTTPSConfig.AuthMode.WEB -> R.id.radioSimpleAuthWeb
            SHTTPSConfig.AuthMode.BASIC_AUTH -> R.id.radioSimpleAuthBasic
            else -> R.id.radioSimpleAuthNone
        }
        binding.radioGroupSimpleAuth.check(authId)
        binding.layoutSimpleAuthCredentials.visibility =
            if (authId == R.id.radioSimpleAuthNone) View.GONE else View.VISIBLE
        val firstUser = cfg.users.firstOrNull()?.identity ?: "admin"
        binding.edtSimpleAuthUser.setText(firstUser)
    }

    private fun saveConfigurationFromUi() {
        val portNum = binding.edtSimplePort.text?.toString()?.trim()?.toIntOrNull()
        if (portNum == null || portNum !in 1024..65535) {
            Toast.makeText(this, "Enter a valid port between 1024 and 65535.", Toast.LENGTH_SHORT).show()
            return
        }
        if (portNum == prefs.port) {
            Toast.makeText(this, "Port $portNum conflicts with main AyushServer port.", Toast.LENGTH_SHORT).show()
            return
        }

        val chosenAuthMode = when (binding.radioGroupSimpleAuth.checkedRadioButtonId) {
            R.id.radioSimpleAuthWeb -> SHTTPSConfig.AuthMode.WEB
            R.id.radioSimpleAuthBasic -> SHTTPSConfig.AuthMode.BASIC_AUTH
            else -> SHTTPSConfig.AuthMode.NONE
        }

        val cfg = AyushServerApp.getShttpsConfig(this)
        if (chosenAuthMode != SHTTPSConfig.AuthMode.NONE) {
            val user = binding.edtSimpleAuthUser.text?.toString()?.trim().orEmpty()
            val pass = binding.edtSimpleAuthPass.text?.toString().orEmpty()
            if (user.isEmpty()) {
                Toast.makeText(this, "Enter a username for Simple Server auth.", Toast.LENGTH_SHORT).show()
                return
            }
            val existingUsers = cfg.users
            if (pass.isNotEmpty()) {
                val hash = Objects.requireNonNull(Utils.sha256(Utils.hashFNV1a32(pass)))
                val newUser = User(
                    user,
                    hash,
                    null,
                    EnumSet.allOf(User.FileSystemRights::class.java),
                    EnumSet.allOf(User.DBRights::class.java),
                    "admin",
                    System.currentTimeMillis(),
                    null,
                    null,
                    EnumSet.allOf(User.SystemRights::class.java),
                    0L
                )
                val updated = existingUsers.filterNot { it.identity == user }.toMutableList()
                updated.add(newUser)
                cfg.setUsers(updated)
                binding.edtSimpleAuthPass.setText("")
            } else if (existingUsers.none { it.identity == user }) {
                Toast.makeText(this, "Enter a password for user \"$user\".", Toast.LENGTH_SHORT).show()
                return
            }
        }

        val allowLan = binding.switchSimpleAllowLan.isChecked
        prefs.simpleServerAllowLan = allowLan
        prefs.simpleServerAutoStart = binding.switchSimpleAutoStart.isChecked

        cfg.port = portNum
        cfg.allowEditing = binding.switchSimpleAllowEdit.isChecked
        cfg.renderFolders = binding.switchSimpleRenderFolders.isChecked
        cfg.redirectToIndex = binding.switchSimpleRedirectIndex.isChecked
        cfg.webDavSupport = binding.switchSimpleWebDav.isChecked
        cfg.isDatabaseEnabled = binding.switchSimpleDatabase.isChecked
        cfg.isAllowDatabaseTableDataEditingApi = binding.switchSimpleDatabase.isChecked
        cfg.authMode = chosenAuthMode
        cfg.setAllowedNetworkInterfaces(if (allowLan) null else arrayOf("lo"))

        applyConfigAndRestartIfRunning("Simple Server configuration saved.")
        refreshIpv4Addresses(showToast = false)
    }

    private fun applyConfigAndRestartIfRunning(successToast: String) {
        val app = SHTTPSApp.getInstance()
        if (app.isServerRunning) {
            SimpleServerService.restartServer(this)
            Toast.makeText(this, "$successToast Restarting server...", Toast.LENGTH_SHORT).show()
        } else {
            try {
                app.notifyConfigChanged()
            } catch (_: Exception) {
            }
            Toast.makeText(this, successToast, Toast.LENGTH_SHORT).show()
        }
    }

    private fun startSimpleServerWithNotifCheck() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            notifPermLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            SimpleServerService.startServer(this)
        }
    }

    private fun renderState(state: SimpleServerUiState) {
        val (title, dotColorRes) = when (state.status) {
            ServerStatus.STOPPED -> "Stopped" to R.color.status_red
            ServerStatus.STARTING -> "Starting..." to R.color.status_amber
            ServerStatus.RUNNING -> "Running" to R.color.status_green
            ServerStatus.ERROR -> "Error" to R.color.status_red
        }

        ViewCompat.setBackgroundTintList(
            binding.simpleStatusDot,
            ColorStateList.valueOf(ContextCompat.getColor(this, dotColorRes))
        )
        binding.txtSimpleStatusTitle.text = title
        binding.txtSimpleStatusDetail.text = state.statusDetail
        binding.txtSimplePortBadge.text = "Port :${state.port}"

        val canStart = state.status == ServerStatus.STOPPED || state.status == ServerStatus.ERROR
        val canStop = state.status == ServerStatus.RUNNING || state.status == ServerStatus.STARTING
        val canRestart = state.status == ServerStatus.RUNNING
        binding.btnSimpleStart.isEnabled = canStart
        binding.btnSimpleStop.isEnabled = canStop
        binding.btnSimpleRestart.isEnabled = canRestart
        binding.btnOpenSimpleWebUi.isEnabled = canRestart
        binding.btnSimpleStart.alpha = if (canStart) 1f else 0.6f
        binding.btnSimpleStop.alpha = if (canStop) 1f else 0.6f
        binding.btnSimpleRestart.alpha = if (canRestart) 1f else 0.6f
        binding.btnOpenSimpleWebUi.alpha = if (canRestart) 1f else 0.6f

        if (state.status == ServerStatus.RUNNING || latestAddresses.isEmpty()) {
            refreshIpv4Addresses(showToast = false)
        }
    }

    private fun refreshIpv4Addresses(showToast: Boolean) {
        val port = AyushServerApp.getShttpsConfig(this).port
        val allowLan = prefs.simpleServerAllowLan
        lifecycleScope.launch {
            val addresses = withContext(Dispatchers.IO) {
                NetworkAddressHelper.getAllIpv4Addresses(port)
            }
            latestAddresses = addresses
            val selectedIdx = addresses.indexOfFirst { it.ip == selectedIp }.takeIf { it >= 0 } ?: 0
            selectedIp = addresses[selectedIdx].ip

            val sig = "$allowLan|${addresses.joinToString(",") { "${it.ip}:${it.networkType}" }}"
            if (sig != lastAddressSignature || binding.spinnerSimpleAddress.adapter == null) {
                lastAddressSignature = sig
                suppressSpinnerCallback = true
                binding.spinnerSimpleAddress.adapter =
                    AddressSpinnerAdapter(this@SimpleServerActivity, layoutInflater, addresses, allowLan)
                binding.spinnerSimpleAddress.setSelection(selectedIdx, false)
                suppressSpinnerCallback = false
            }

            if (showToast) {
                Toast.makeText(this@SimpleServerActivity, "Found ${addresses.size} IPv4 address(es).", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun getSelectedAddress(fallbackList: List<ServerAddressEntry> = latestAddresses): ServerAddressEntry {
        val list = fallbackList.ifEmpty { NetworkAddressHelper.getAllIpv4Addresses(AyushServerApp.getShttpsConfig(this).port) }
        val pos = binding.spinnerSimpleAddress.selectedItemPosition
        return list.getOrNull(pos) ?: list.firstOrNull { it.ip == selectedIp } ?: list.first()
    }
}
