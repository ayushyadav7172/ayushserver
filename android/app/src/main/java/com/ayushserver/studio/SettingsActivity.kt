package com.ayushserver.studio

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.Settings
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.documentfile.provider.DocumentFile
import com.ayushserver.studio.databinding.ActivitySettingsBinding

class SettingsActivity : AppCompatActivity() {

    private lateinit var binding: ActivitySettingsBinding
    private lateinit var prefs: ServerPreferences

    private val safTreeLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocumentTree()
    ) { uri: Uri? ->
        if (uri != null) {
            try {
                val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                contentResolver.takePersistableUriPermission(uri, flags)
            } catch (_: Exception) {
                try {
                    contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                } catch (_: Exception) {
                }
            }
            val doc = DocumentFile.fromTreeUri(this, uri)
            val label = doc?.name ?: uri.lastPathSegment ?: "Storage Folder"
            val entry = prefs.addSafFolder(uri.toString(), label)
            Toast.makeText(this, "Added SAF folder: ${entry.displayName} (/saf/${entry.id})", Toast.LENGTH_SHORT).show()
            renderSafFolders()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivitySettingsBinding.inflate(layoutInflater)
        setContentView(binding.root)

        prefs = ServerPreferences(this)

        val cfg = AyushServerApp.getShttpsConfig(this)
        binding.edtPort.setText(cfg.port.toString())
        binding.switchNetworkAccess.isChecked = prefs.simpleServerAllowLan
        binding.switchAutoStart.isChecked = prefs.simpleServerAutoStart
        binding.switchStartOnBoot.isChecked = prefs.simpleServerAutoStart

        binding.btnSaveSettings.setOnClickListener {
            val portVal = binding.edtPort.text?.toString()?.trim()?.toIntOrNull()
            if (portVal == null || portVal !in 1024..65535) {
                Toast.makeText(this, "Enter a valid port between 1024 and 65535.", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            val allowLan = binding.switchNetworkAccess.isChecked
            val autoStart = binding.switchAutoStart.isChecked || binding.switchStartOnBoot.isChecked
            prefs.simpleServerAllowLan = allowLan
            prefs.simpleServerAutoStart = autoStart
            cfg.port = portVal
            cfg.setAllowedNetworkInterfaces(if (allowLan) null else arrayOf("lo"))
            if (com.phlox.simpleserver.SHTTPSApp.getInstance().isServerRunning) {
                SimpleServerService.restartServer(this)
                Toast.makeText(this, "SHTTPS settings saved. Restarting server...", Toast.LENGTH_SHORT).show()
            } else {
                Toast.makeText(this, "SHTTPS settings saved.", Toast.LENGTH_SHORT).show()
            }
        }

        binding.btnAddSafFolder.setOnClickListener {
            safTreeLauncher.launch(null)
        }

        binding.btnClearSafFolders.setOnClickListener {
            for (folder in prefs.getSafFolders()) {
                try {
                    contentResolver.releasePersistableUriPermission(
                        Uri.parse(folder.uriString),
                        Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                    )
                } catch (_: Exception) {
                }
                prefs.removeSafFolder(folder.id)
            }
            renderSafFolders()
            Toast.makeText(this, "Cleared persisted SAF folders.", Toast.LENGTH_SHORT).show()
        }

        binding.btnAllFilesAccess.setOnClickListener {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                if (Environment.isExternalStorageManager()) {
                    Toast.makeText(this, "All Files Access is already granted.", Toast.LENGTH_SHORT).show()
                } else {
                    val intent = Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION).apply {
                        data = Uri.parse("package:$packageName")
                    }
                    startActivity(intent)
                }
            } else {
                val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                    data = Uri.parse("package:$packageName")
                }
                startActivity(intent)
            }
        }

        renderSafFolders()
    }

    override fun onResume() {
        super.onResume()
        renderSafFolders()
    }

    private fun renderSafFolders() {
        val folders = prefs.getSafFolders()
        val allFilesOk = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            Environment.isExternalStorageManager()
        } else {
            false
        }
        val header = "Direct /sdcard All Files Access: ${if (allFilesOk) "Granted" else "Not granted"}\n"
        if (folders.isEmpty()) {
            binding.txtSafFolders.text = header + "No SAF folders selected yet. Tap 'Add SAF Folder' to grant persistent read/write access to Downloads, DCIM, Movies, or Documents."
        } else {
            val list = folders.joinToString("\n") { "• ${it.displayName}  →  /saf/${it.id}" }
            binding.txtSafFolders.text = header + "Persisted SAF Folders (available inside File Browser under /saf):\n" + list
        }
    }
}
