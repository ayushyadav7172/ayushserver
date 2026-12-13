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

        val initialCheckedId = if (prefs.themeMode == "light") {
            R.id.radioThemeLight
        } else {
            R.id.radioThemeBlack
        }
        binding.radioGroupTheme.check(initialCheckedId)

        binding.radioGroupTheme.setOnCheckedChangeListener { _, checkedId ->
            val chosenMode = if (checkedId == R.id.radioThemeLight) "light" else "black"
            if (prefs.themeMode != chosenMode) {
                prefs.themeMode = chosenMode
                prefs.applySavedTheme()
            }
        }

        binding.btnOpenNetworkSetup.setOnClickListener {
            startActivity(Intent(this, SettingsActivity::class.java))
        }

        binding.btnOpenUpdateManager.setOnClickListener {
            startActivity(Intent(this, UpdateManagerActivity::class.java))
        }
    }
}
