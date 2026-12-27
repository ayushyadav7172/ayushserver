package com.ayushserver.studio

import android.content.Intent
import android.content.res.ColorStateList
import android.os.Bundle
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.lifecycle.lifecycleScope
import com.ayushserver.studio.databinding.ActivityMoreAppsBinding
import kotlinx.coroutines.launch

class MoreAppsActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMoreAppsBinding

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMoreAppsBinding.inflate(layoutInflater)
        setContentView(binding.root)

        binding.btnOpenSimpleServerApp.setOnClickListener {
            startActivity(
                Intent(this, MainActivity::class.java).addFlags(
                    Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
                )
            )
            finish()
        }

        lifecycleScope.launch {
            SimpleServerStateBus.state.collect { state ->
                val (label, dotColorRes) = when (state.status) {
                    ServerStatus.RUNNING -> "Running • :${state.port}" to R.color.status_green
                    ServerStatus.STARTING -> "Starting..." to R.color.status_amber
                    ServerStatus.ERROR -> "Error" to R.color.status_red
                    ServerStatus.STOPPED -> "Stopped • :${state.port}" to R.color.status_red
                }
                binding.txtSimpleAppBadge.text = label
                ViewCompat.setBackgroundTintList(
                    binding.simpleAppStatusDot,
                    ColorStateList.valueOf(ContextCompat.getColor(this@MoreAppsActivity, dotColorRes))
                )
            }
        }
    }
}
