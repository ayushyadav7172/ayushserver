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
import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.File
import java.io.FileOutputStream
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

class NodeForegroundService : Service() {

    companion object {
        const val ACTION_START = "com.ayushserver.studio.action.START"
        const val ACTION_STOP = "com.ayushserver.studio.action.STOP"
        const val ACTION_RESTART = "com.ayushserver.studio.action.RESTART"
        private const val NOTIFICATION_ID = 1001

        fun startServer(context: Context) {
            val intent = Intent(context, NodeForegroundService::class.java).setAction(ACTION_START)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }

        fun stopServer(context: Context) {
            val intent = Intent(context, NodeForegroundService::class.java).setAction(ACTION_STOP)
            context.startService(intent)
        }

        suspend fun stopAndWait(context: Context, timeoutMs: Long = 5_000L) {
            val cur = ServerStateBus.state.value.status
            if (cur == ServerStatus.STOPPED || cur == ServerStatus.ERROR) return
            stopServer(context)
            val deadline = System.currentTimeMillis() + timeoutMs
            while (System.currentTimeMillis() < deadline) {
                val st = ServerStateBus.state.value.status
                if (st == ServerStatus.STOPPED || st == ServerStatus.ERROR) return
                kotlinx.coroutines.delay(100)
            }
        }

        fun restartServer(context: Context) {
            val intent = Intent(context, NodeForegroundService::class.java).setAction(ACTION_RESTART)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }
    }

    private val workerExecutor = Executors.newSingleThreadExecutor()
    private val ioExecutor = Executors.newCachedThreadPool()
    private val isStopping = AtomicBoolean(false)

    @Volatile
    private var nodeProcess: Process? = null
    private var bridgeServer: AndroidBridgeServer? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val action = intent?.action ?: ACTION_START

        if (action == ACTION_STOP) {
            workerExecutor.execute {
                stopNodeProcess()
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
            }
            return START_NOT_STICKY
        }

        enterForeground("Starting AyushServer...")

        workerExecutor.execute {
            if (action == ACTION_RESTART) {
                ServerStateBus.appendLog("[AndroidService] Restarting AyushServer...")
                stopNodeProcess()
                Thread.sleep(400)
            }
            if (nodeProcess == null || !isProcessAlive(nodeProcess)) {
                startNodeProcess()
            }
        }

        return START_STICKY
    }

    override fun onDestroy() {
        isStopping.set(true)
        stopNodeProcess()
        bridgeServer?.stop()
        bridgeServer = null
        workerExecutor.shutdownNow()
        ioExecutor.shutdownNow()
        super.onDestroy()
    }

    private fun enterForeground(contentText: String) {
        val notification = buildNotification(contentText)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun buildNotification(contentText: String): Notification {
        val openAppIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val openBrowserIntent = PendingIntent.getActivity(
            this,
            1,
            Intent(this, WebViewActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val stopIntent = PendingIntent.getService(
            this,
            2,
            Intent(this, NodeForegroundService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        return NotificationCompat.Builder(this, AyushServerApp.NOTIFICATION_CHANNEL_ID)
            .setContentTitle("AyushServer Studio")
            .setContentText(contentText)
            .setSmallIcon(R.drawable.ic_notification)
            .setOngoing(true)
            .setContentIntent(openAppIntent)
            .addAction(0, "Open Browser", openBrowserIntent)
            .addAction(0, "Stop", stopIntent)
            .build()
    }

    private fun updateNotification(contentText: String) {
        val mgr = getSystemService(android.app.NotificationManager::class.java)
        mgr?.notify(NOTIFICATION_ID, buildNotification(contentText))
    }

    private fun startNodeProcess() {
        isStopping.set(false)
        val prefs = ServerPreferences(this)
        val port = prefs.port
        val bindHost = prefs.getBindHost()
        val localUrl = "http://127.0.0.1:$port"

        ServerStateBus.updateState {
            it.copy(
                status = ServerStatus.STARTING,
                statusDetail = "Preparing runtime & native binaries...",
                localUrl = localUrl,
                bindHost = bindHost,
                port = port
            )
        }

        try {
            val envData = BackendExtractor.prepare(this)
            if (bridgeServer == null) {
                bridgeServer = AndroidBridgeServer(this, envData.dataDir).apply { start() }
            }
            val bridge = bridgeServer!!
            ServerStateBus.updateState { it.copy(internalAppToken = bridge.token) }

            val nativeDir = File(applicationInfo.nativeLibraryDir)
            val usrDir = TermuxAptUpdater.getUsrDir(this)

            fun resolveTool(usrRel: String, fallbackSo: String): File? {
                val aptBin = File(usrDir, usrRel)
                if (aptBin.exists() && aptBin.canExecute()) return aptBin
                val nativeBin = File(nativeDir, fallbackSo)
                return if (nativeBin.exists() && nativeBin.canExecute()) nativeBin else null
            }

            val nodeBin = resolveTool("bin/node", "libayush_node.so")
                ?: throw IllegalStateException(
                    "Node.js runtime not installed yet. Open Update Manager and install Core Runtime."
                )

            val serverJs = File(envData.serverDir, "server.js")
            val shareDir = envData.shareDir
            val usrGsDir = File(usrDir, "share/ghostscript")
            val gsBaseDir = if (File(usrDir, "bin/gs").exists() && usrGsDir.exists()) {
                usrGsDir.listFiles()?.firstOrNull { it.isDirectory } ?: File(shareDir, "ghostscript")
            } else {
                File(shareDir, "ghostscript")
            }
            val gsLib = listOf(
                File(gsBaseDir, "lib"),
                File(gsBaseDir, "Resource/Init"),
                File(gsBaseDir, "Resource/Font"),
                File(gsBaseDir, "iccprofiles")
            ).filter { it.exists() }.joinToString(":") { it.absolutePath }

            val pb = ProcessBuilder(nodeBin.absolutePath, serverJs.absolutePath)
            pb.directory(envData.serverDir)
            pb.redirectErrorStream(true)

            val usrLibDir = File(usrDir, "lib")
            val ldLibraryPath = if (usrLibDir.exists()) {
                "${usrLibDir.absolutePath}:${nativeDir.absolutePath}"
            } else {
                nativeDir.absolutePath
            }

            val env = pb.environment()
            val emptyOsslDir = File(cacheDir, "ossl_empty").apply { mkdirs() }
            val fcCacheDir = File(cacheDir, "fontconfig").apply { mkdirs() }

            env["PORT"] = port.toString()
            env["HOST"] = bindHost
            env["HOME"] = filesDir.absolutePath
            env["SHELL"] = "/system/bin/sh"
            env["TMPDIR"] = cacheDir.absolutePath
            env["TEMP"] = cacheDir.absolutePath
            env["TMP"] = cacheDir.absolutePath
            env["SQLITE_TMPDIR"] = cacheDir.absolutePath
            env["XDG_CACHE_HOME"] = cacheDir.absolutePath
            env["XDG_DATA_HOME"] = shareDir.absolutePath
            env["XDG_CONFIG_HOME"] = shareDir.absolutePath
            env["XDG_DATA_DIRS"] = listOf(File(usrDir, "share"), shareDir).joinToString(":") { it.absolutePath }
            env["XDG_CONFIG_DIRS"] = listOf(File(usrDir, "etc/xdg"), shareDir).joinToString(":") { it.absolutePath }
            env["LD_LIBRARY_PATH"] = ldLibraryPath
            env["AYUSHSERVER_ANDROID_APP"] = "1"
            env["AYUSHSERVER_APP_VERSION"] = BuildConfig.VERSION_NAME
            env["AYUSHSERVER_BACKEND_VERSION"] = envData.backendVersion
            env["AYUSHSERVER_DATA_DIR"] = envData.dataDir.absolutePath
            env["AYUSHSERVER_DB_PATH"] = envData.dbFile.absolutePath
            env["AYUSHSERVER_BACKUPS_DIR"] = envData.backupsDir.absolutePath
            val usrBinDir = File(usrDir, "bin")
            val existingPath = env["PATH"] ?: "/system/bin:/system/xbin"
            env["PATH"] = "${usrBinDir.absolutePath}:${nativeDir.absolutePath}:$existingPath"
            env["AYUSHSERVER_NATIVE_BIN_DIR"] = nativeDir.absolutePath
            DynamicToolsCatalog.loadTools(this)
                .flatMap { it.binaries }
                .forEach { bin ->
                    if (bin.envVar.isNotBlank()) {
                        resolveTool(bin.usrRelPath, bin.bundledSo)?.let { env[bin.envVar] = it.absolutePath }
                    }
                }
            env["AYUSHSERVER_BRIDGE_URL"] = "http://127.0.0.1:${bridge.port}"
            env["AYUSHSERVER_BRIDGE_TOKEN"] = bridge.token
            if (gsLib.isNotBlank()) env["GS_LIB"] = gsLib

            val popplerData = File(usrDir, "share/poppler")
            if (popplerData.exists()) env["POPPLER_DATADIR"] = popplerData.absolutePath

            val fontConf = listOf(File(usrDir, "etc/fonts/fonts.conf"), File(shareDir, "fontconfig/fonts.conf")).firstOrNull { it.exists() }
            if (fontConf != null) {
                env["FONTCONFIG_FILE"] = fontConf.absolutePath
                env["FONTCONFIG_PATH"] = fontConf.parentFile?.absolutePath ?: shareDir.absolutePath
            }
            env["FC_CACHEDIR"] = fcCacheDir.absolutePath

            val openSslConf = listOf(File(usrDir, "etc/tls/openssl.cnf"), File(shareDir, "ssl/openssl.cnf")).firstOrNull { it.exists() }
            if (openSslConf != null) {
                env["OPENSSL_CONF"] = openSslConf.absolutePath
            }
            val osslModules = File(usrDir, "lib/ossl-modules").takeIf { it.exists() } ?: emptyOsslDir
            val osslEngines = File(usrDir, "lib/engines-3").takeIf { it.exists() } ?: emptyOsslDir
            env["OPENSSL_MODULES"] = osslModules.absolutePath
            env["OPENSSL_ENGINES"] = osslEngines.absolutePath

            val caCert = listOf(File(usrDir, "etc/tls/cert.pem"), File(shareDir, "ssl/cacert.pem")).firstOrNull { it.exists() }
            if (caCert != null) {
                env["SSL_CERT_FILE"] = caCert.absolutePath
                env["SSL_CERT_DIR"] = caCert.parentFile?.absolutePath ?: shareDir.absolutePath
                env["NODE_EXTRA_CA_CERTS"] = caCert.absolutePath
                env["CURL_CA_BUNDLE"] = caCert.absolutePath
            }

            ServerStateBus.appendLog("[AndroidService] Starting Node.js (${nodeBin.name}) on $bindHost:$port")
            val proc = pb.start()
            nodeProcess = proc

            // Stream process output to live UI log buffer + buffered rotating file
            val logFile = File(envData.dataDir, "logs/android-server.log")
            ioExecutor.execute {
                var writer: BufferedWriter? = null
                try {
                    logFile.parentFile?.mkdirs()
                    writer = BufferedWriter(OutputStreamWriter(FileOutputStream(logFile, true), Charsets.UTF_8), 8192)
                    var approxBytes = logFile.length()
                    BufferedReader(InputStreamReader(proc.inputStream)).use { reader ->
                        while (true) {
                            val line = reader.readLine() ?: break
                            ServerStateBus.appendLog(line)
                            try {
                                if (approxBytes > 2 * 1024 * 1024) {
                                    writer?.close()
                                    val rotated = File(logFile.parentFile, "android-server.log.1")
                                    if (rotated.exists()) rotated.delete()
                                    logFile.renameTo(rotated)
                                    writer = BufferedWriter(OutputStreamWriter(FileOutputStream(logFile, false), Charsets.UTF_8), 8192)
                                    approxBytes = 0L
                                }
                                writer?.write(line)
                                writer?.newLine()
                                writer?.flush()
                                approxBytes += line.length + 1
                            } catch (_: Exception) {
                            }
                        }
                    }
                } catch (_: Exception) {
                } finally {
                    try { writer?.close() } catch (_: Exception) {}
                }
            }

            // Monitor exit asynchronously
            ioExecutor.execute {
                val exitCode = try {
                    proc.waitFor()
                } catch (_: InterruptedException) {
                    -1
                }
                val isCurrentProcess = (nodeProcess === proc)
                if (isCurrentProcess) {
                    nodeProcess = null
                    bridge.forceReleaseWakeLock()
                    if (!isStopping.get()) {
                        ServerStateBus.appendLog("[AndroidService] Server exited unexpectedly (code=$exitCode)")
                        ServerStateBus.updateState {
                            it.copy(
                                status = ServerStatus.ERROR,
                                statusDetail = "Server exited with code $exitCode",
                                startedAtMs = 0L
                            )
                        }
                        updateNotification("Stopped (exit $exitCode)")
                    }
                }
            }

            // Wait for /api/health/live readiness
            val ready = waitForServerReady(port, proc)
            if (ready) {
                val now = System.currentTimeMillis()
                ServerStateBus.updateState {
                    it.copy(
                        status = ServerStatus.RUNNING,
                        statusDetail = "Running on $bindHost:$port",
                        localUrl = localUrl,
                        bindHost = bindHost,
                        port = port,
                        startedAtMs = now
                    )
                }
                updateNotification("Running at $localUrl")
                ServerStateBus.appendLog("[AndroidService] Ready at $localUrl")
            } else {
                // Kill unresponsive/unhealthy child process so port never remains leaked
                if (nodeProcess === proc) nodeProcess = null
                terminateProcess(proc)
                bridge.forceReleaseWakeLock()
                if (!isStopping.get()) {
                    ServerStateBus.appendLog("[AndroidService] Startup health probe timed out on port $port; stopped hung process.")
                    ServerStateBus.updateState {
                        it.copy(
                            status = ServerStatus.ERROR,
                            statusDetail = "Server failed health probe on port $port",
                            startedAtMs = 0L
                        )
                    }
                    updateNotification("Failed to start on port $port")
                }
            }
        } catch (e: Exception) {
            nodeProcess?.let { stale ->
                nodeProcess = null
                terminateProcess(stale)
            }
            bridgeServer?.forceReleaseWakeLock()
            ServerStateBus.appendLog("[AndroidService] Startup failed: ${e.message}")
            ServerStateBus.updateState {
                it.copy(
                    status = ServerStatus.ERROR,
                    statusDetail = e.message ?: "Failed to start server",
                    startedAtMs = 0L
                )
            }
            updateNotification("Error: ${e.message}")
        }
    }

    private fun waitForServerReady(port: Int, proc: Process): Boolean {
        val deadline = System.currentTimeMillis() + 20_000L
        while (System.currentTimeMillis() < deadline && !isStopping.get() && isProcessAlive(proc)) {
            try {
                val conn = (URL("http://127.0.0.1:$port/api/health/live").openConnection() as HttpURLConnection).apply {
                    connectTimeout = 800
                    readTimeout = 800
                    requestMethod = "GET"
                }
                val code = conn.responseCode
                conn.disconnect()
                if (code == 200) return true
            } catch (_: Exception) {
            }
            try {
                Thread.sleep(300)
            } catch (_: InterruptedException) {
                return false
            }
        }
        return false
    }

    private fun terminateProcess(proc: Process?) {
        if (proc != null && isProcessAlive(proc)) {
            proc.destroy()
            val deadline = System.currentTimeMillis() + 3000L
            while (isProcessAlive(proc) && System.currentTimeMillis() < deadline) {
                try {
                    Thread.sleep(100)
                } catch (_: InterruptedException) {
                    break
                }
            }
            if (isProcessAlive(proc)) {
                proc.destroyForcibly()
            }
        }
    }

    private fun stopNodeProcess() {
        isStopping.set(true)
        val proc = nodeProcess
        nodeProcess = null
        bridgeServer?.forceReleaseWakeLock()

        if (proc != null && isProcessAlive(proc)) {
            ServerStateBus.appendLog("[AndroidService] Stopping Node.js server...")
            terminateProcess(proc)
        }

        ServerStateBus.updateState {
            it.copy(
                status = ServerStatus.STOPPED,
                statusDetail = "Server is stopped",
                startedAtMs = 0L,
                wakeLockHeld = false
            )
        }
    }

    private fun isProcessAlive(proc: Process?): Boolean {
        if (proc == null) return false
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            proc.isAlive
        } else {
            try {
                proc.exitValue()
                false
            } catch (_: IllegalThreadStateException) {
                true
            }
        }
    }
}
