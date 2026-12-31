package com.ayushserver.studio

import android.content.Context
import android.net.Uri
import org.json.JSONObject

/** Portable, versioned non-secret settings. Access grants and credentials stay device-local. */
internal object SettingsBackup {
    private const val MAX_BYTES = 64 * 1024
    data class Values(val port: Int, val theme: String, val autoStart: Boolean,
        val renderFolders: Boolean, val redirectIndex: Boolean, val batteryProtection: Boolean,
        val minimumBattery: Int, val maxTemperature: Int, val autoStopMinutes: Int)

    fun export(c: Context, uri: Uri) {
        val p = ServerPreferences(c)
        val cfg = AyushServerApp.getShttpsConfig(c)
        val raw = JSONObject().put("format", "AyushServer.settings").put("formatVersion", 1)
            .put("port", cfg.port).put("theme", p.themeMode).put("autoStart", p.simpleServerAutoStart)
            .put("renderFolders", cfg.renderFolders).put("redirectIndex", cfg.redirectToIndex)
            .put("batteryProtection", p.batteryProtection).put("minimumBattery", p.batteryMinimumPercent)
            .put("maxTemperature", p.batteryMaximumTemp).put("autoStopMinutes", p.autoStopMinutes)
        val output = c.contentResolver.openOutputStream(uri, "wt") ?: error("Cannot open backup file")
        output.use { it.write(raw.toString(2).toByteArray(Charsets.UTF_8)) }
    }

    fun read(c: Context, uri: Uri): Values {
        val input = c.contentResolver.openInputStream(uri) ?: error("Cannot open backup file")
        val bytes = input.use {
            val out = java.io.ByteArrayOutputStream()
            val buffer = ByteArray(4096)
            while (true) {
                val n = it.read(buffer)
                if (n < 0) break
                require(out.size() + n <= MAX_BYTES) { "Backup exceeds 64 KB" }
                out.write(buffer, 0, n)
            }
            out.toByteArray()
        }
        return parse(String(bytes, Charsets.UTF_8))
    }

    fun parse(raw: String): Values {
        require(raw.length <= MAX_BYTES) { "Backup exceeds 64 KB" }
        val j = JSONObject(raw)
        require(j.getString("format") == "AyushServer.settings" && j.getInt("formatVersion") == 1) { "Unsupported backup format" }
        val port = j.getInt("port").also { require(it in 1024..65535) }
        val theme = j.getString("theme").also { require(it in setOf("system", "black", "light")) }
        val minimum = j.getInt("minimumBattery").also { require(it in 5..50) }
        val maximum = j.getInt("maxTemperature").also { require(it in 35..55) }
        val timer = j.getInt("autoStopMinutes").also { require(it in 0..1440) }
        return Values(port, theme, j.getBoolean("autoStart"), j.getBoolean("renderFolders"),
            j.getBoolean("redirectIndex"), j.getBoolean("batteryProtection"), minimum, maximum, timer)
    }

    fun apply(c: Context, v: Values) {
        val p = ServerPreferences(c)
        val cfg = AyushServerApp.getShttpsConfig(c)
        cfg.port = v.port
        cfg.renderFolders = v.renderFolders
        cfg.redirectToIndex = v.redirectIndex
        p.themeMode = v.theme
        p.simpleServerAutoStart = v.autoStart
        p.batteryProtection = v.batteryProtection
        p.batteryMinimumPercent = v.minimumBattery
        p.batteryMaximumTemp = v.maxTemperature
        p.autoStopMinutes = v.autoStopMinutes
    }
}
