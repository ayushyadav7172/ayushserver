package com.ayushserver.studio

import android.app.Notification
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import com.phlox.simpleserver.SHTTPSApp
import java.util.concurrent.Executors

class SimpleServerService : Service() {

    companion object {
        const val ACTION_START = "com.ayushserver.studio.action.SHTTPS_START"
        const val ACTION_STOP = "com.ayushserver.studio.action.SHTTPS_STOP"
        const val ACTION_RESTART = "com.ayushserver.studio.action.SHTTPS_RESTART"
        private const val NOTIFICATION_ID = 1002

        fun startServer(context: Context) {
            val intent = Intent(context, SimpleServerService::class.java).apply { action = ACTION_START }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }

        fun stopServer(context: Context) {
            val intent = Intent(context, SimpleServerService::class.java).apply { action = ACTION_STOP }
            context.startService(intent)
        }

        fun restartServer(context: Context) {
            val intent = Intent(context, SimpleServerService::class.java).apply { action = ACTION_RESTART }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }
    }

    private val worker = Executors.newSingleThreadExecutor()
    @Volatile
    private var ioInitialized = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action ?: ACTION_START) {
            ACTION_START -> {
                promoteToForeground("Starting Simple HTTP Server...")
                worker.execute { startInternal() }
            }
            ACTION_STOP -> {
                worker.execute {
                    stopInternal()
                    stopForegroundCompat()
                    stopSelf()
                }
            }
            ACTION_RESTART -> {
                promoteToForeground("Restarting Simple HTTP Server...")
                worker.execute {
                    stopInternal()
                    startInternal()
                }
            }
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        worker.execute { stopInternal() }
        worker.shutdown()
        super.onDestroy()
    }

    private fun startInternal() {
        val cfg = AyushServerApp.getShttpsConfig(applicationContext)
        val allowLan = ServerPreferences(applicationContext).simpleServerAllowLan
        cfg.setAllowedNetworkInterfaces(if (allowLan) null else arrayOf("lo"))

        SimpleServerStateBus.updateState {
            it.copy(
                status = ServerStatus.STARTING,
                statusDetail = "Starting Simple HTTP Server on port ${cfg.port}...",
                port = cfg.port,
                allowLan = allowLan,
                rootDirLabel = cfg.rootDir?.uri ?: filesDir.absolutePath,
                allowEditing = cfg.allowEditing,
                authMode = cfg.authMode.name
            )
        }

        try {
            val app = SHTTPSApp.getInstance()
            if (app.isServerRunning) {
                publishRunningState(cfg)
                return
            }
            if (!ioInitialized && cfg.isDatabaseEnabled) {
                app.initIO()
                ioInitialized = true
            }
            app.callback = object : SHTTPSApp.Callback {
                override fun onServerStopped() {
                    SimpleServerStateBus.updateState {
                        it.copy(
                            status = ServerStatus.STOPPED,
                            statusDetail = "Simple HTTP Server is stopped"
                        )
                    }
                }
            }
            app.startServer()
            if (app.isServerRunning) {
                publishRunningState(cfg)
                ServerStateBus.appendLog("[SimpleServer] Started on port ${cfg.port} (${if (allowLan) "0.0.0.0" else "127.0.0.1"})")
            } else {
                throw IllegalStateException("Listener failed to start on port ${cfg.port}")
            }
        } catch (e: Exception) {
            val msg = e.message ?: "Failed to start Simple HTTP Server"
            ServerStateBus.appendLog("[SimpleServer] Start failed: $msg")
            SimpleServerStateBus.updateState {
                it.copy(
                    status = ServerStatus.ERROR,
                    statusDetail = msg
                )
            }
            stopForegroundCompat()
            stopSelf()
        }
    }

    private fun publishRunningState(cfg: com.phlox.simpleserver.SHTTPSConfig) {
        val allowLan = ServerPreferences(applicationContext).simpleServerAllowLan
        val hostLabel = if (allowLan) "0.0.0.0" else "127.0.0.1"
        SimpleServerStateBus.updateState {
            it.copy(
                status = ServerStatus.RUNNING,
                statusDetail = "Running on http://$hostLabel:${cfg.port}",
                port = cfg.port,
                allowLan = allowLan,
                rootDirLabel = cfg.rootDir?.uri ?: filesDir.absolutePath,
                allowEditing = cfg.allowEditing,
                authMode = cfg.authMode.name
            )
        }
        promoteToForeground("Simple Server active on http://127.0.0.1:${cfg.port}")
    }

    private fun stopInternal() {
        try {
            val app = SHTTPSApp.getInstance()
            if (app.isServerRunning) {
                app.stopServer()
                ServerStateBus.appendLog("[SimpleServer] Stopped.")
            }
        } catch (e: Exception) {
            ServerStateBus.appendLog("[SimpleServer] Stop error: ${e.message}")
        }
        val cfg = AyushServerApp.getShttpsConfig(applicationContext)
        SimpleServerStateBus.updateState {
            it.copy(
                status = ServerStatus.STOPPED,
                statusDetail = "Simple HTTP Server is stopped",
                port = cfg.port,
                allowLan = ServerPreferences(applicationContext).simpleServerAllowLan,
                rootDirLabel = cfg.rootDir?.uri ?: filesDir.absolutePath,
                allowEditing = cfg.allowEditing,
                authMode = cfg.authMode.name
            )
        }
    }

    private fun promoteToForeground(text: String) {
        val notification = buildNotification(text)
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun stopForegroundCompat() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            stopForeground(STOP_FOREGROUND_REMOVE)
        } else {
            @Suppress("DEPRECATION")
            stopForeground(true)
        }
    }

    private fun buildNotification(text: String): Notification {
        val openIntent = Intent(this, SimpleServerActivity::class.java)
        val pendingOpen = PendingIntent.getActivity(
            this,
            2,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, AyushServerApp.NOTIFICATION_CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle("Simple HTTP Server (SHTTPS)")
            .setContentText(text)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(pendingOpen)
            .build()
    }
}
