package com.ayushserver.studio

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.ayushserver.studio.databinding.ActivityAppSettingsBinding
import com.ayushserver.studio.databinding.DialogAboutBinding

class AppSettingsActivity : AppCompatActivity() {

    companion object {
        private const val WEBSITE_URL = "https://ayushserver.dpdns.org"
    }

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

        val initialCheckedId = when (prefs.themeMode) {
            ServerPreferences.THEME_LIGHT -> R.id.radioThemeLight
            ServerPreferences.THEME_SYSTEM -> R.id.radioThemeSystem
            else -> R.id.radioThemeBlack
        }
        binding.radioGroupTheme.check(initialCheckedId)
        updateThemeRowHighlights(initialCheckedId)

        binding.radioGroupTheme.setOnCheckedChangeListener { _, checkedId ->
            updateThemeRowHighlights(checkedId)
            val chosenMode = when (checkedId) {
                R.id.radioThemeLight -> ServerPreferences.THEME_LIGHT
                R.id.radioThemeSystem -> ServerPreferences.THEME_SYSTEM
                else -> ServerPreferences.THEME_BLACK
            }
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

        binding.btnOpenAbout.setOnClickListener {
            showAboutDialog(prefs.githubRepo, edition)
        }
    }

    private fun showAboutDialog(githubRepo: String, edition: String) {
        val aboutBinding = DialogAboutBinding.inflate(layoutInflater)
        val githubUrl = "https://github.com/$githubRepo"

        aboutBinding.txtAboutVersion.text =
            "v${BuildConfig.VERSION_NAME} (code ${BuildConfig.VERSION_CODE}) • $edition • MIT License"
        aboutBinding.txtAboutGithubUrl.text = githubUrl

        val dialog = AlertDialog.Builder(this)
            .setView(aboutBinding.root)
            .create()
        dialog.window?.setBackgroundDrawableResource(android.R.color.transparent)

        aboutBinding.btnAboutGithub.setOnClickListener {
            openExternalUrl(githubUrl)
        }
        aboutBinding.btnAboutWebsite.setOnClickListener {
            openExternalUrl(WEBSITE_URL)
        }
        aboutBinding.btnAboutClose.setOnClickListener {
            dialog.dismiss()
        }

        dialog.show()
    }

    private fun updateThemeRowHighlights(selectedId: Int) {
        val selectedText = ContextCompat.getColor(this, R.color.selected_fg)
        val normalText = ContextCompat.getColor(this, R.color.text_primary)
        val rows = listOf(
            binding.radioThemeSystem,
            binding.radioThemeBlack,
            binding.radioThemeLight
        )
        for (button in rows) {
            val isSelected = button.id == selectedId
            button.setBackgroundResource(
                if (isSelected) R.drawable.bg_selected_olive_row else R.drawable.bg_unselected_row
            )
            button.setTextColor(if (isSelected) selectedText else normalText)
        }
    }

    private fun openExternalUrl(url: String) {
        try {
            val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url))
            startActivity(intent)
        } catch (e: Exception) {
            Toast.makeText(this, "No browser found to open $url", Toast.LENGTH_SHORT).show()
        }
    }
}
