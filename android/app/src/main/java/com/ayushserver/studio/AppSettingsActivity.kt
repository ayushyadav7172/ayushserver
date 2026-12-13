package com.ayushserver.studio

import android.content.Intent
import android.os.Bundle
import androidx.appcompat.app.AppCompatActivity
import com.ayushserver.studio.databinding.ActivityAppSettingsBinding

class AppSettingsActivity : AppCompatActivity() {

    private lateinit var binding: ActivityAppSettingsBinding

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityAppSettingsBinding.inflate(layoutInflater)
        setContentView(binding.root)

        val prefs = ServerPreferences(this)
        val edition = if (BuildConfig.IS_ULTRA_LITE) "Ultra-Lite" else "Full"
        binding.txtAppSettingsInfo.text =
            "Version: v${BuildConfig.VERSION_NAME} (code ${BuildConfig.VERSION_CODE}) • $edition\n" +
            "Repo: https://github.com/${prefs.githubRepo}"

        binding.btnOpenUpdateManager.setOnClickListener {
            startActivity(Intent(this, UpdateManagerActivity::class.java))
        }
    }
}
