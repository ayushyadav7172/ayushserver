package com.ayushserver.studio

import android.content.Context
import android.content.SharedPreferences
import androidx.appcompat.app.AppCompatDelegate
import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest

data class SafFolderEntry(
    val id: String,
    val uriString: String,
    val displayName: String
)

class ServerPreferences(context: Context) {

    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences("ayushserver_prefs", Context.MODE_PRIVATE)

    var port: Int
        get() = prefs.getInt("server_port", 3000).coerceIn(1024, 65535)
        set(value) = prefs.edit().putInt("server_port", value.coerceIn(1024, 65535)).apply()

    var allowNetworkAccess: Boolean
        get() = prefs.getBoolean("allow_network_access", false)
        set(value) = prefs.edit().putBoolean("allow_network_access", value).apply()

    var autoStartOnLaunch: Boolean
        get() = prefs.getBoolean("auto_start_on_launch", false)
        set(value) = prefs.edit().putBoolean("auto_start_on_launch", value).apply()

    var startOnBoot: Boolean
        get() = prefs.getBoolean("start_on_boot", false)
        set(value) = prefs.edit().putBoolean("start_on_boot", value).apply()

    var simpleServerAllowLan: Boolean
        get() = prefs.getBoolean("simple_server_allow_lan", false)
        set(value) = prefs.edit().putBoolean("simple_server_allow_lan", value).apply()

    var simpleServerAutoStart: Boolean
        get() = prefs.getBoolean("simple_server_auto_start", false)
        set(value) = prefs.edit().putBoolean("simple_server_auto_start", value).apply()

    var batteryProtection: Boolean
        get() = prefs.getBoolean("battery_protection", false)
        set(value) = prefs.edit().putBoolean("battery_protection", value).apply()

    var batteryMinimumPercent: Int
        get() = prefs.getInt("battery_minimum_percent", 20).coerceIn(5, 50)
        set(value) = prefs.edit().putInt("battery_minimum_percent", value.coerceIn(5, 50)).apply()

    var batteryMaximumTemp: Int
        get() = prefs.getInt("battery_maximum_temp", 45).coerceIn(35, 55)
        set(value) = prefs.edit().putInt("battery_maximum_temp", value.coerceIn(35, 55)).apply()

    var autoStopMinutes: Int
        get() = prefs.getInt("auto_stop_minutes", 0).coerceIn(0, 1440)
        set(value) = prefs.edit().putInt("auto_stop_minutes", value.coerceIn(0, 1440)).apply()

    var githubRepo: String
        get() = prefs.getString("github_repo", "ayushyadav7172/ayushserver") ?: "ayushyadav7172/ayushserver"
        set(value) = prefs.edit().putString("github_repo", value.trim().ifEmpty { "ayushyadav7172/ayushserver" }).apply()

    var backendVersionOverride: String
        get() = prefs.getString("backend_version_override", "") ?: ""
        set(value) = prefs.edit().putString("backend_version_override", value).apply()

    var projectCommitSha: String
        get() = prefs.getString("project_commit_sha", "") ?: ""
        set(value) = prefs.edit().putString("project_commit_sha", value.trim()).apply()

    var lastExtractedVersionCode: Int
        get() = prefs.getInt("last_extracted_version_code", 0)
        set(value) = prefs.edit().putInt("last_extracted_version_code", value).apply()

    var themeMode: String
        get() = normalizeThemeMode(prefs.getString("app_theme_mode", "black"))
        set(value) = prefs.edit().putString("app_theme_mode", normalizeThemeMode(value)).apply()

    fun applySavedTheme() {
        AppCompatDelegate.setDefaultNightMode(resolveNightMode(themeMode))
    }

    companion object {
        const val THEME_SYSTEM = "system"
        const val THEME_BLACK = "black"
        const val THEME_LIGHT = "light"

        fun normalizeThemeMode(mode: String?): String = when (mode?.trim()?.lowercase()) {
            THEME_LIGHT -> THEME_LIGHT
            THEME_SYSTEM -> THEME_SYSTEM
            else -> THEME_BLACK
        }

        fun resolveNightMode(mode: String?): Int = when (normalizeThemeMode(mode)) {
            THEME_LIGHT -> AppCompatDelegate.MODE_NIGHT_NO
            THEME_SYSTEM -> AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM
            else -> AppCompatDelegate.MODE_NIGHT_YES
        }
    }

    fun getBindHost(): String = if (allowNetworkAccess) "0.0.0.0" else "127.0.0.1"

    fun getLocalServerUrl(): String = "http://127.0.0.1:$port"

    fun getSafFolders(): List<SafFolderEntry> {
        val raw = prefs.getString("saf_folders_json", "[]") ?: "[]"
        val list = mutableListOf<SafFolderEntry>()
        try {
            val arr = JSONArray(raw)
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val id = obj.optString("id")
                val uri = obj.optString("uri")
                val name = obj.optString("name")
                if (id.isNotBlank() && uri.isNotBlank()) {
                    list.add(SafFolderEntry(id, uri, name.ifBlank { id }))
                }
            }
        } catch (_: Exception) {
        }
        return list
    }

    fun addSafFolder(uriString: String, displayName: String): SafFolderEntry {
        val id = shortSha256(uriString)
        val current = getSafFolders().filterNot { it.uriString == uriString }.toMutableList()
        val entry = SafFolderEntry(id, uriString, displayName.ifBlank { "Folder $id" })
        current.add(entry)
        saveSafFolders(current)
        return entry
    }

    fun removeSafFolder(id: String) {
        val remaining = getSafFolders().filterNot { it.id == id }
        saveSafFolders(remaining)
    }

    private fun saveSafFolders(entries: List<SafFolderEntry>) {
        val arr = JSONArray()
        for (item in entries) {
            arr.put(
                JSONObject().apply {
                    put("id", item.id)
                    put("uri", item.uriString)
                    put("name", item.displayName)
                }
            )
        }
        prefs.edit().putString("saf_folders_json", arr.toString()).apply()
    }

    private fun shortSha256(value: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(value.toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }.take(10)
    }
}
