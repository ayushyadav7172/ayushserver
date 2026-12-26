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
        const val SOURCE_MAIN = "main"
        const val SOURCE_SIMPLE = "simple"
    }

    private lateinit var binding: ActivityLogsBinding

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityLogsBinding.inflate(layoutInflater)
        setContentView(binding.root)

        val isSimple = intent.getStringExtra(EXTRA_LOG_SOURCE) == SOURCE_SIMPLE
        binding.txtLogsTitle.text = if (isSimple) "Simple Server Logs" else "Server Logs"

        binding.btnCopyLogs.setOnClickListener {
            val text = binding.txtLogsOutput.text.toString()
            val clipboard = getSystemService(ClipboardManager::class.java)
            val label = if (isSimple) "Simple Server Logs" else "AyushServer Logs"
            clipboard?.setPrimaryClip(ClipData.newPlainText(label, text))
            Toast.makeText(this, "Logs copied to clipboard", Toast.LENGTH_SHORT).show()
        }

        binding.btnClearLogs.setOnClickListener {
            if (isSimple) {
                SimpleServerStateBus.clearLogs()
            } else {
                ServerStateBus.clearLogs()
            }
        }

        val logFlow = if (isSimple) SimpleServerStateBus.logs else ServerStateBus.logs
        val emptyText = if (isSimple) {
            "No Simple Server logs yet. Start Simple HTTP Server to view live SHTTPS lifecycle and request logs."
        } else {
            "No logs yet. Start the server to view live Node.js, FFmpeg, PDF, and Image Studio output."
        }

        lifecycleScope.launch {
            logFlow.collect { lines ->
                val text = if (lines.isEmpty()) {
                    emptyText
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
