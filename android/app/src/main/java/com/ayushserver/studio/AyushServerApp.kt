package com.ayushserver.studio

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.os.Build
import android.os.Environment
import com.phlox.server.utils.SHTTPSLoggerProxy
import com.phlox.simpleserver.SHTTPSApp
import com.phlox.simpleserver.SHTTPSConfigAndroid
import com.phlox.simpleserver.database.DatabaseFabricAndroid
import com.phlox.simpleserver.utils.AndroidLogger
import com.phlox.simpleserver.utils.PlatformUtilsAndroid
import com.phlox.simpleserver.utils.FolderSourcePolicy
import java.io.File

class AyushServerApp : Application() {

    companion object {
        const val NOTIFICATION_CHANNEL_ID = "ayushserver_engine_channel"
        private const val SHTTPS_PREFS_NAME = "shttps_prefs"
        private const val KEY_SHTTPS_INITIALIZED = "ayush_shttps_initialized"

        @Volatile
        private var shttpsConfig: SHTTPSConfigAndroid? = null

        @Volatile
        private var shttpsPlatformUtils: PlatformUtilsAndroid? = null

        init {
            val level = SHTTPSLoggerProxy.Logger.INFO or
                SHTTPSLoggerProxy.Logger.WARNING or
                SHTTPSLoggerProxy.Logger.ERROR
            SHTTPSLoggerProxy.setFactory { tag ->
                val androidLogger = AndroidLogger(tag, level)
                object : SHTTPSLoggerProxy.Logger {
                    override fun d(message: String) {
                        androidLogger.d(message)
                    }

                    override fun e(message: String) {
                        androidLogger.e(message)
                        SimpleServerStateBus.appendLog("[ERROR/$tag] $message")
                    }

                    override fun e(message: String, t: Throwable) {
                        androidLogger.e(message, t)
                        SimpleServerStateBus.appendLog("[ERROR/$tag] $message: ${t.message}")
                    }

                    override fun i(message: String) {
                        androidLogger.i(message)
                        SimpleServerStateBus.appendLog("[INFO/$tag] $message")
                    }

                    override fun w(message: String) {
                        androidLogger.w(message)
                        SimpleServerStateBus.appendLog("[WARN/$tag] $message")
                    }

                    override fun w(message: String, t: Throwable) {
                        androidLogger.w(message, t)
                        SimpleServerStateBus.appendLog("[WARN/$tag] $message: ${t.message}")
                    }

                    override fun stackTrace(t: Throwable) {
                        androidLogger.stackTrace(t)
                    }
                }
            }
        }

        fun getShttpsConfig(context: Context): SHTTPSConfigAndroid {
            val existing = shttpsConfig
            if (existing != null) return existing
            val appCtx = context.applicationContext
            val utils = shttpsPlatformUtils ?: PlatformUtilsAndroid(appCtx).also { shttpsPlatformUtils = it }
            return SHTTPSConfigAndroid(appCtx, SHTTPS_PREFS_NAME, utils).also { shttpsConfig = it }
        }
    }

    override fun onCreate() {
        super.onCreate()
        runCatching { RuntimeSyncRecovery.recoverPending(this) }
            .onFailure { SimpleServerStateBus.appendLog("Sync recovery failed: ${it.message}") }
        migrateStaleFilesOnUpgrade()
        ServerPreferences(this).applySavedTheme()
        createNotificationChannel()
        initEmbeddedSimpleServer()
        pruneStaleCacheInBackground()
    }

    private fun migrateStaleFilesOnUpgrade() {
        val prefs = ServerPreferences(this)
        if (prefs.lastExtractedVersionCode == BuildConfig.VERSION_CODE) return
        // Modern upgrades only invalidate cached UI overrides. Keep user data and installed tools.
        if (prefs.lastExtractedVersionCode >= 46) {
            val server = File(filesDir, "server")
            for (path in listOf("app-ui/studio-ui.json", "public/shttps-player/player.js", "public/shttps-player/index.html", ".project_commit_sha", ".project_sync_active")) {
                File(server, path).delete()
            }
            prefs.projectCommitSha = ""
            prefs.lastExtractedVersionCode = BuildConfig.VERSION_CODE
            return
        }
        try {
            // Remove pre-upgrade Port 3000 runtime files & stale cached app-ui schemas so APK's clean UI takes effect immediately
            val serverDir = File(filesDir, "server")
            if (serverDir.exists()) {
                for (name in listOf(
                    "server.js", "pdf-routes.js", "wake-lock.js", "package.json",
                    "package-lock.json", "node_modules", "services", "utils",
                    "database", "docs", "app-ui", ".project_commit_sha", ".project_sync_active"
                )) {
                    File(serverDir, name).deleteRecursively()
                }
                val pubDir = File(serverDir, "public")
                if (pubDir.exists()) {
                    pubDir.listFiles()?.forEach { child ->
                        if (child.name != "shttps-player") child.deleteRecursively()
                    }
                }
            }
            prefs.projectCommitSha = ""
            TermuxAptUpdater.pruneUnusedToolsSync(this)
            prefs.lastExtractedVersionCode = BuildConfig.VERSION_CODE
        } catch (_: Exception) {
        }
    }

    private fun initEmbeddedSimpleServer() {
        try {
            val utils = PlatformUtilsAndroid(this)
            shttpsPlatformUtils = utils
            val config = SHTTPSConfigAndroid(this, SHTTPS_PREFS_NAME, utils)
            shttpsConfig = config

            val rawPrefs = getSharedPreferences(SHTTPS_PREFS_NAME, Context.MODE_PRIVATE)
            val appPrefs = ServerPreferences(this)
            if (!rawPrefs.getBoolean(KEY_SHTTPS_INITIALIZED, false)) {
                config.port = 5000
                config.allowEditing = true
                config.renderFolders = true
                config.redirectToIndex = false
                config.webDavSupport = true
                config.isDatabaseEnabled = true
                config.isAllowDatabaseTableDataEditingApi = true
                val defaultRoot = if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R || Environment.isExternalStorageManager()) {
                    Environment.getExternalStorageDirectory().absolutePath
                } else {
                    filesDir.absolutePath
                }
                config.setRootDir(defaultRoot)
                config.setAllowedNetworkInterfaces(if (appPrefs.simpleServerAllowLan) null else arrayOf("lo"))
                rawPrefs.edit().putBoolean(KEY_SHTTPS_INITIALIZED, true).apply()
            } else if (config.rootDir == null) {
                config.setRootDir(filesDir.absolutePath)
            }

            FolderSourcePolicy.releaseDrivePermissions(this)
            val databaseFabric = DatabaseFabricAndroid(this, utils)
            SHTTPSApp.init(config, utils, databaseFabric)

            SimpleServerStateBus.updateState {
                it.copy(
                    port = config.port,
                    allowLan = appPrefs.simpleServerAllowLan,
                    rootDirLabel = config.rootDir?.uri ?: filesDir.absolutePath,
                    allowEditing = config.allowEditing,
                    authMode = config.authMode.name
                )
            }
        } catch (e: Exception) {
            SimpleServerStateBus.appendLog("[SimpleServer] Init error: ${e.message}")
        }
    }

    private fun pruneStaleCacheInBackground() {
        Thread {
            try {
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
