package com.ayushserver.studio

import android.app.Dialog
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.LayoutInflater
import android.view.ViewGroup
import android.view.Window
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.ayushserver.studio.databinding.ActivityAppSettingsBinding
import com.ayushserver.studio.databinding.DialogAboutBinding

class AppSettingsActivity : AppCompatActivity() {

    companion object {
        private const val WEBSITE_URL = "https://ayushserver.dpdns.org"

        fun showAboutDialog(context: Context) {
            val activity = context as? android.app.Activity
            if (activity == null || activity.isFinishing || activity.isDestroyed) {
                openUrl(context, WEBSITE_URL)
                return
            }
            val prefs = ServerPreferences(context)
            val edition = if (BuildConfig.IS_ULTRA_LITE) "Ultra-Lite" else "Full"
            val aboutBinding = DialogAboutBinding.inflate(LayoutInflater.from(context))
            val githubUrl = "https://github.com/${prefs.githubRepo}"

            aboutBinding.txtAboutVersion.text =
                "v${BuildConfig.VERSION_NAME} (code ${BuildConfig.VERSION_CODE}) • $edition • MIT License"
            aboutBinding.txtAboutGithubUrl.text = githubUrl

            val dialog = Dialog(context).apply {
                requestWindowFeature(Window.FEATURE_NO_TITLE)
                setContentView(aboutBinding.root)
                setCancelable(true)
                setCanceledOnTouchOutside(true)
                window?.setBackgroundDrawableResource(android.R.color.transparent)
                val widthPx = (context.resources.displayMetrics.widthPixels * 0.92).toInt()
                window?.setLayout(widthPx, ViewGroup.LayoutParams.WRAP_CONTENT)
            }

            aboutBinding.btnAboutGithub.setOnClickListener {
                openUrl(context, githubUrl)
            }
            aboutBinding.btnAboutWebsite.setOnClickListener {
                openUrl(context, WEBSITE_URL)
            }
            aboutBinding.btnAboutClose.setOnClickListener {
                dialog.dismiss()
            }

            dialog.show()
        }

        private fun openUrl(context: Context, url: String) {
            try {
                val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url))
                if (context !is android.app.Activity) {
                    intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                context.startActivity(intent)
            } catch (e: Exception) {
                Toast.makeText(context, "No browser found to open $url", Toast.LENGTH_SHORT).show()
            }
        }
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
}
