package com.ayushserver.studio

import android.content.ClipData
import android.content.ClipboardManager
import android.os.Bundle
import android.view.View
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.ayushserver.studio.databinding.ActivityLogsBinding
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class LogsActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_LOG_SOURCE = "log_source"
        const val SOURCE_SIMPLE = "simple"
    }

    private lateinit var binding: ActivityLogsBinding

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityLogsBinding.inflate(layoutInflater)
        setContentView(binding.root)
        LiveStyle.screen(binding.root,"LogsScreen")

        binding.txtLogsTitle.text = "SHTTPS Server Logs"

        binding.btnCopyLogs.setOnClickListener {
            val text = binding.txtLogsOutput.text.toString()
            val clipboard = getSystemService(ClipboardManager::class.java)
            clipboard?.setPrimaryClip(ClipData.newPlainText("SHTTPS Logs", text))
            Toast.makeText(this, "Logs copied to clipboard", Toast.LENGTH_SHORT).show()
        }

        binding.btnClearLogs.setOnClickListener {
            SimpleServerStateBus.clearLogs()
        }

        lifecycleScope.launch {
            SimpleServerStateBus.logs.collect { lines ->
                val text = if (lines.isEmpty()) {
                    "No SHTTPS logs yet. Start SHTTPS Server to view live lifecycle, HTTP, and FFmpeg request logs."
                } else {
                    withContext(Dispatchers.Default) { lines.joinToString("\n") }
                }
                binding.txtLogsOutput.text = text
                binding.logsScrollView.post {
                    binding.logsScrollView.fullScroll(View.FOCUS_DOWN)
                }
                delay(120L)
            }
        }
    }
}
