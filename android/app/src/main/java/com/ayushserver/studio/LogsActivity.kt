package com.ayushserver.studio

import android.content.ClipData
import android.content.ClipboardManager
import android.os.Bundle
import android.view.View
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.ayushserver.studio.databinding.ActivityLogsBinding
import kotlinx.coroutines.launch

class LogsActivity : AppCompatActivity() {

    private lateinit var binding: ActivityLogsBinding

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityLogsBinding.inflate(layoutInflater)
        setContentView(binding.root)

        binding.btnCopyLogs.setOnClickListener {
            val text = binding.txtLogsOutput.text.toString()
            val clipboard = getSystemService(ClipboardManager::class.java)
            clipboard?.setPrimaryClip(ClipData.newPlainText("AyushServer Logs", text))
            Toast.makeText(this, "Logs copied to clipboard", Toast.LENGTH_SHORT).show()
        }

        binding.btnClearLogs.setOnClickListener {
            ServerStateBus.clearLogs()
        }

        lifecycleScope.launch {
            ServerStateBus.logs.collect { lines ->
                binding.txtLogsOutput.text = if (lines.isEmpty()) {
                    "No logs yet. Start the server to view live Node.js, FFmpeg, PDF, and Image Studio output."
                } else {
                    lines.joinToString("\n")
                }
                binding.logsScrollView.post {
                    binding.logsScrollView.fullScroll(View.FOCUS_DOWN)
                }
            }
        }
    }
}
