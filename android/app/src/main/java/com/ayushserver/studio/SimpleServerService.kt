package com.ayushserver.studio

import android.app.Notification
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.BatteryManager
import android.os.SystemClock
import android.content.IntentFilter
import com.phlox.server.TrafficMonitor
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import android.os.IBinder
import androidx.core.app.NotificationCompat
import com.phlox.server.handlers.router.Router
import com.phlox.server.handlers.router.middleware.Middleware
import com.phlox.simpleserver.SHTTPSApp
import com.phlox.simpleserver.utils.ServerLogsCollector
import java.util.concurrent.Executors

class SimpleServerService : Service() {

    companion object {
        const val ACTION_START = "com.ayushserver.studio.action.SHTTPS_START"
        const val ACTION_STOP = "com.ayushserver.studio.action.SHTTPS_STOP"
        const val ACTION_RESTART = "com.ayushserver.studio.action.SHTTPS_RESTART"
        private const val NOTIFICATION_ID = 1002
        private const val ACTION_POLICY_CHANGED = "com.ayushserver.studio.action.POLICY_CHANGED"
        @Volatile var autoStopAtElapsed: Long = 0L
            private set

        fun refreshPolicy(context: Context) {
            if (SimpleServerStateBus.state.value.status == ServerStatus.RUNNING) {
                context.startService(Intent(context, SimpleServerService::class.java).apply { action = ACTION_POLICY_CHANGED })
            }
        }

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

    private val worker = Executors.newSingleThreadScheduledExecutor()
    @Volatile private var guardTask: ScheduledFuture<*>? = null
    @Volatile
    private var ioInitialized = false
    @Volatile
    private var isRestarting = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action ?: ACTION_START) {
            ACTION_START -> {
                promoteToForeground("Starting Simple HTTP Server...")
                worker.execute { startInternal(minStartingDelayMs = 350L) }
            }
            ACTION_POLICY_CHANGED -> worker.execute {
                if (SHTTPSApp.getInstance().isServerRunning) configureProtection()
            }
            ACTION_STOP -> {
                worker.execute {
                    isRestarting = false
                    stopInternal()
                    stopForegroundCompat()
                    stopSelf()
                }
            }
            ACTION_RESTART -> {
                promoteToForeground("Restarting Simple HTTP Server...")
                worker.execute {
                    isRestarting = true
                    SimpleServerStateBus.appendLog("[SimpleServer] Restarting Simple HTTP Server...")
                    stopInternal()
                    try {
                        Thread.sleep(400)
                    } catch (_: InterruptedException) {
                    }
                    startInternal(minStartingDelayMs = 450L)
                }
            }
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        isRestarting = false
        worker.execute { stopInternal() }
        worker.shutdown()
        super.onDestroy()
    }

    private fun startInternal(minStartingDelayMs: Long = 350L) {
        val cfg = AyushServerApp.getShttpsConfig(applicationContext)
        val allowLan = ServerPreferences(applicationContext).simpleServerAllowLan
        cfg.setAllowedNetworkInterfaces(if (allowLan) null else arrayOf("lo"))

        val startedAtMs = System.currentTimeMillis()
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
            app.logsCollector.listener = ServerLogsCollector.Listener { entry ->
                SimpleServerStateBus.appendLog("[${entry.hostAddress}] ${entry.method} ${entry.path} -> ${entry.responseCode}")
            }
            if (app.isServerRunning) {
                isRestarting = false
                publishRunningState(cfg)
                return
            }
            if (!ioInitialized && cfg.isDatabaseEnabled) {
                app.initIO()
                ioInitialized = true
            }
            app.callback = object : SHTTPSApp.Callback {
                override fun onRouterPrepared(
                    router: Router,
                    filesRequestHandlerMiddlewares: MutableList<Middleware>
                ) {
                    ShttpsMediaRouter.mount(applicationContext, router, filesRequestHandlerMiddlewares)
                }

                override fun onServerStopped() {
                    ShttpsMediaRouter.stopAllStreams()
                    TrafficMonitor.INSTANCE.stop()
                    cancelProtection()
                    if (isRestarting) return
                    SimpleServerStateBus.updateState {
                        it.copy(
                            status = ServerStatus.STOPPED,
                            statusDetail = "Simple HTTP Server is stopped"
                        )
                    }
                }
            }
            TrafficMonitor.INSTANCE.start()
            app.startServer()
            val elapsed = System.currentTimeMillis() - startedAtMs
            val remainingDelay = minStartingDelayMs - elapsed
            if (remainingDelay > 0) {
                try {
                    Thread.sleep(remainingDelay)
                } catch (_: InterruptedException) {
                }
            }
            isRestarting = false
            if (app.isServerRunning) {
                publishRunningState(cfg)
                SimpleServerStateBus.appendLog("[SimpleServer] Started on port ${cfg.port} (${if (allowLan) "0.0.0.0" else "127.0.0.1"})")
            } else {
                throw IllegalStateException("Listener failed to start on port ${cfg.port}")
            }
        } catch (e: Exception) {
            isRestarting = false
            TrafficMonitor.INSTANCE.stop()
            cancelProtection()
            val msg = e.message ?: "Failed to start Simple HTTP Server"
            SimpleServerStateBus.appendLog("[SimpleServer] Start failed: $msg")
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
        configureProtection()
    }

    private fun stopInternal() {
        cancelProtection()
        TrafficMonitor.INSTANCE.stop()
        ShttpsMediaRouter.stopAllStreams()
        try {
            val app = SHTTPSApp.getInstance()
            app.logsCollector.listener = null
            if (app.isServerRunning) {
                app.stopServer()
                SimpleServerStateBus.appendLog("[SimpleServer] Stopped.")
            }
        } catch (e: Exception) {
            SimpleServerStateBus.appendLog("[SimpleServer] Stop error: ${e.message}")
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

    private fun cancelProtection() {
        guardTask?.cancel(false)
        guardTask = null
        autoStopAtElapsed = 0L
    }

    private fun configureProtection() {
        cancelProtection()
        val prefs = ServerPreferences(applicationContext)
        val duration = prefs.autoStopMinutes
        if (duration > 0) autoStopAtElapsed = SystemClock.elapsedRealtime() + duration * 60_000L
        if (!prefs.batteryProtection && duration == 0) return
        guardTask = worker.scheduleWithFixedDelay({
            try {
                if (!SHTTPSApp.getInstance().isServerRunning) return@scheduleWithFixedDelay
                val current = ServerPreferences(applicationContext)
                val battery = if (current.batteryProtection) registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED)) else null
                val level = battery?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
                val scale = battery?.getIntExtra(BatteryManager.EXTRA_SCALE, -1) ?: -1
                val percent = if (level >= 0 && scale > 0) level * 100 / scale else null
                val status = battery?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
                val charging = status == BatteryManager.BATTERY_STATUS_CHARGING || status == BatteryManager.BATTERY_STATUS_FULL
                val temp = battery?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, Int.MIN_VALUE)?.takeIf { it != Int.MIN_VALUE }
                val reason = ServerProtectionPolicy.reason(SystemClock.elapsedRealtime(), autoStopAtElapsed,
                    current.batteryProtection, percent, charging, temp, current.batteryMinimumPercent, current.batteryMaximumTemp)
                if (reason != null) {
                    SimpleServerStateBus.appendLog("[Protection] $reason")
                    stopInternal()
                    SimpleServerStateBus.updateState { it.copy(statusDetail = reason) }
                    stopForegroundCompat()
                    stopSelf()
                }
            } catch (e: Exception) {
                SimpleServerStateBus.appendLog("[Protection] Check failed: ${e.message}")
            }
        }, 0L, 30L, TimeUnit.SECONDS)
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
        val openIntent = Intent(this, MainActivity::class.java)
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
