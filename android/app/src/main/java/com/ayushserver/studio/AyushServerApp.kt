package com.ayushserver.studio

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.os.Build
import java.io.File

class AyushServerApp : Application() {

    companion object {
        const val NOTIFICATION_CHANNEL_ID = "ayushserver_engine_channel"
    }

    override fun onCreate() {
        super.onCreate()
        ServerPreferences(this).applySavedTheme()
        createNotificationChannel()
        pruneStaleCacheInBackground()
    }

    private fun pruneStaleCacheInBackground() {
        Thread {
            try {
                BackendExtractor.ensureRuntimeDirs(this)
                val now = System.currentTimeMillis()
                val staleAgeMs = 60 * 60 * 1000L // 1 hour
                for (dirName in listOf("updates", "apt_debs")) {
                    val dir = File(cacheDir, dirName)
                    if (!dir.exists()) continue
                    dir.listFiles()?.forEach { f ->
                        if (now - f.lastModified() > staleAgeMs) {
                            f.deleteRecursively()
                        }
                    }
                }
                filesDir.listFiles()?.forEach { f ->
                    if (f.isDirectory &&
                        (f.name.startsWith("usr_staging_") ||
                            f.name.startsWith("server_sync_staging_") ||
                            f.name.startsWith("server_sync_rollback_")) &&
                        now - f.lastModified() > staleAgeMs
                    ) {
                        f.deleteRecursively()
                    }
                }
            } catch (_: Exception) {
            }
        }.start()
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                NOTIFICATION_CHANNEL_ID,
                getString(R.string.notif_channel_name),
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = getString(R.string.notif_channel_desc)
                setShowBadge(false)
            }
            val manager = getSystemService(NotificationManager::class.java)
            manager?.createNotificationChannel(channel)
        }
    }
}
