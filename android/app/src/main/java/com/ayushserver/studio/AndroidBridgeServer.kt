package com.ayushserver.studio

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.Uri
import android.os.BatteryManager
import android.os.PowerManager
import androidx.documentfile.provider.DocumentFile
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

class AndroidBridgeServer(
    private val context: Context,
    private val appDataRoot: File
) {

    val token: String = ByteArray(24).also { SecureRandom().nextBytes(it) }
        .joinToString("") { "%02x".format(it) }

    var port: Int = 0
        private set

    private var serverSocket: ServerSocket? = null
    private val running = AtomicBoolean(false)
    private val executor = Executors.newCachedThreadPool()

    private val powerManager = context.getSystemService(Context.POWER_SERVICE) as PowerManager
    private val wakeLock: PowerManager.WakeLock = powerManager.newWakeLock(
        PowerManager.PARTIAL_WAKE_LOCK,
        "AyushServer::ProcessingWakeLock"
    ).apply { setReferenceCounted(false) }

    private val wakeLockRefs = AtomicInteger(0)

    fun start() {
        if (running.getAndSet(true)) return
        val ss = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
        serverSocket = ss
        port = ss.localPort

        executor.execute {
            while (running.get() && !ss.isClosed) {
                try {
                    val client = ss.accept()
                    executor.execute { handleClient(client) }
                } catch (_: Exception) {
                    if (!running.get()) break
                }
            }
        }
    }

    fun stop() {
        running.set(false)
        forceReleaseWakeLock()
        try {
            serverSocket?.close()
        } catch (_: Exception) {
        }
        serverSocket = null
        executor.shutdownNow()
    }

    @Synchronized
    fun acquireWakeLock() {
        wakeLockRefs.incrementAndGet()
        if (!wakeLock.isHeld) {
            wakeLock.acquire(30 * 60 * 1000L) // 30-minute safety timeout
        }
        ServerStateBus.updateState { it.copy(wakeLockHeld = true) }
    }

    @Synchronized
    fun releaseWakeLock() {
        val next = wakeLockRefs.decrementAndGet().coerceAtLeast(0)
        wakeLockRefs.set(next)
        if (next == 0 && wakeLock.isHeld) {
            try {
                wakeLock.release()
            } catch (_: Exception) {
            }
            ServerStateBus.updateState { it.copy(wakeLockHeld = false) }
        }
    }

    @Synchronized
    fun forceReleaseWakeLock() {
        wakeLockRefs.set(0)
        if (wakeLock.isHeld) {
            try {
                wakeLock.release()
            } catch (_: Exception) {
            }
        }
        ServerStateBus.updateState { it.copy(wakeLockHeld = false) }
    }

    private fun handleClient(socket: Socket) {
        socket.use { sock ->
            sock.soTimeout = 10_000
            val input = BufferedInputStream(sock.getInputStream())
            val output = BufferedOutputStream(sock.getOutputStream())

            val requestLine = readLine(input) ?: return
            val parts = requestLine.split(" ")
            if (parts.size < 2) {
                writeJson(output, 400, JSONObject().put("error", "Malformed request"))
                return
            }
            val method = parts[0].uppercase()
            val fullTarget = parts[1]
            val qIdx = fullTarget.indexOf('?')
            val path = if (qIdx >= 0) fullTarget.substring(0, qIdx) else fullTarget
            val query = if (qIdx >= 0) parseQuery(fullTarget.substring(qIdx + 1)) else emptyMap()

            val headers = mutableMapOf<String, String>()
            while (true) {
                val line = readLine(input) ?: break
                if (line.isEmpty()) break
                val colon = line.indexOf(':')
                if (colon > 0) {
                    headers[line.substring(0, colon).trim().lowercase()] =
                        line.substring(colon + 1).trim()
                }
            }

            if (headers["x-bridge-token"] != token) {
                writeJson(output, 401, JSONObject().put("error", "Unauthorized bridge access"))
                return
            }

            val contentLength = headers["content-length"]?.toIntOrNull()?.coerceIn(0, 1024 * 1024) ?: 0
            val bodyStr = if (contentLength > 0) {
                val buf = ByteArray(contentLength)
                var offset = 0
                while (offset < contentLength) {
                    val read = input.read(buf, offset, contentLength - offset)
                    if (read <= 0) break
                    offset += read
                }
                String(buf, 0, offset, Charsets.UTF_8)
            } else {
                "{}"
            }
            val bodyJson = try {
                JSONObject(bodyStr.ifBlank { "{}" })
            } catch (_: Exception) {
                JSONObject()
            }

            try {
                when {
                    method == "POST" && path == "/bridge/wakelock/acquire" -> {
                        acquireWakeLock()
                        writeJson(output, 200, JSONObject().put("success", true).put("held", wakeLock.isHeld))
                    }
                    method == "POST" && path == "/bridge/wakelock/release" -> {
                        releaseWakeLock()
                        writeJson(output, 200, JSONObject().put("success", true).put("held", wakeLock.isHeld))
                    }
                    method == "GET" && path == "/bridge/battery" -> {
                        writeJson(output, 200, readBatteryInfo())
                    }
                    method == "GET" && path == "/bridge/saf/roots" -> {
                        writeJson(output, 200, JSONObject().put("roots", listSafRootsJson()))
                    }
                    method == "GET" && path == "/bridge/saf/browse" -> {
                        val vPath = query["path"] ?: "/saf"
                        writeJson(output, 200, browseSafPath(vPath))
                    }
                    method == "POST" && path == "/bridge/saf/stage-in" -> {
                        val vPath = bodyJson.optString("path", "")
                        val targetDir = bodyJson.optString("targetDir", "")
                        writeJson(output, 200, stageSafFile(vPath, targetDir))
                    }
                    method == "POST" && path == "/bridge/saf/export" -> {
                        val localPath = bodyJson.optString("localPath", "")
                        val targetSafDir = bodyJson.optString("targetSafDir", "")
                        val filename = bodyJson.optString("filename", "")
                        writeJson(output, 200, exportSafFile(localPath, targetSafDir, filename))
                    }
                    method == "GET" && path == "/bridge/simpleserver/status" -> {
                        val st = SimpleServerStateBus.state.value
                        val cfg = AyushServerApp.getShttpsConfig(context)
                        writeJson(
                            output,
                            200,
                            JSONObject()
                                .put("running", st.status == ServerStatus.RUNNING)
                                .put("status", st.status.name.lowercase())
                                .put("port", cfg.port)
                                .put("allowLan", ServerPreferences(context).simpleServerAllowLan)
                                .put("rootDir", cfg.rootDir?.uri ?: "")
                                .put("allowEditing", cfg.allowEditing)
                                .put("authMode", cfg.authMode.name)
                        )
                    }
                    method == "POST" && path == "/bridge/simpleserver/start" -> {
                        SimpleServerService.startServer(context)
                        val cfg = AyushServerApp.getShttpsConfig(context)
                        writeJson(output, 200, JSONObject().put("success", true).put("port", cfg.port))
                    }
                    method == "POST" && path == "/bridge/simpleserver/stop" -> {
                        SimpleServerService.stopServer(context)
                        writeJson(output, 200, JSONObject().put("success", true))
                    }
                    else -> {
                        writeJson(output, 404, JSONObject().put("error", "Unknown bridge route"))
                    }
                }
            } catch (e: SecurityException) {
                writeJson(output, 403, JSONObject().put("error", e.message ?: "Forbidden"))
            } catch (e: IllegalArgumentException) {
                writeJson(output, 400, JSONObject().put("error", e.message ?: "Bad request"))
            } catch (e: Exception) {
                writeJson(output, 500, JSONObject().put("error", e.message ?: "Bridge error"))
            }
        }
    }

    private fun readBatteryInfo(): JSONObject {
        val intent = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val level = intent?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = intent?.getIntExtra(BatteryManager.EXTRA_SCALE, 100) ?: 100
        val tempTenths = intent?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, -1) ?: -1
        val statusCode = intent?.getIntExtra(BatteryManager.EXTRA_STATUS, BatteryManager.BATTERY_STATUS_UNKNOWN)
            ?: BatteryManager.BATTERY_STATUS_UNKNOWN
        val pluggedCode = intent?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) ?: 0

        val pct = if (level >= 0 && scale > 0) ((level * 100f) / scale).toInt() else JSONObject.NULL
        val tempC = if (tempTenths > 0) tempTenths / 10.0 else JSONObject.NULL

        val statusStr = when (statusCode) {
            BatteryManager.BATTERY_STATUS_CHARGING -> "CHARGING"
            BatteryManager.BATTERY_STATUS_FULL -> "FULL"
            BatteryManager.BATTERY_STATUS_DISCHARGING -> "DISCHARGING"
            BatteryManager.BATTERY_STATUS_NOT_CHARGING -> "NOT_CHARGING"
            else -> "UNKNOWN"
        }
        val pluggedStr = when (pluggedCode) {
            BatteryManager.BATTERY_PLUGGED_AC -> "PLUGGED_AC"
            BatteryManager.BATTERY_PLUGGED_USB -> "PLUGGED_USB"
            BatteryManager.BATTERY_PLUGGED_WIRELESS -> "PLUGGED_WIRELESS"
            else -> "UNPLUGGED"
        }

        return JSONObject().apply {
            put("percentage", pct)
            put("temperature", tempC)
            put("status", statusStr)
            put("plugged", pluggedStr)
            put("health", "GOOD")
        }
    }

    private fun getActiveSafFolders(): List<SafFolderEntry> {
        val persistedUris = context.contentResolver.persistedUriPermissions
            .filter { it.isReadPermission }
            .map { it.uri.toString() }
            .toSet()
        return ServerPreferences(context).getSafFolders().filter { persistedUris.contains(it.uriString) }
    }

    private fun listSafRootsJson(): JSONArray {
        val arr = JSONArray()
        for (entry in getActiveSafFolders()) {
            arr.put(
                JSONObject().apply {
                    put("id", entry.id)
                    put("name", entry.displayName)
                    put("path", "/saf/${entry.id}")
                }
            )
        }
        return arr
    }

    private fun resolveSafDocument(virtualPath: String): Pair<SafFolderEntry, DocumentFile> {
        val clean = virtualPath.trim().trimEnd('/')
        if (!clean.startsWith("/saf/")) {
            throw IllegalArgumentException("Invalid SAF path: $virtualPath")
        }
        val segments = clean.removePrefix("/saf/").split('/').filter { it.isNotEmpty() }
        if (segments.isEmpty() || segments.any { it == "." || it == ".." || it.contains("\\") }) {
            throw SecurityException("Unsafe SAF path traversal rejected")
        }
        val rootId = segments[0]
        val rootEntry = getActiveSafFolders().find { it.id == rootId }
            ?: throw IllegalArgumentException("SAF folder permission not found for $rootId")

        var doc = DocumentFile.fromTreeUri(context, Uri.parse(rootEntry.uriString))
            ?: throw IllegalArgumentException("Could not open SAF folder ${rootEntry.displayName}")

        for (i in 1 until segments.size) {
            val childName = segments[i]
            val child = doc.findFile(childName)
                ?: throw IllegalArgumentException("SAF path not found: $virtualPath")
            doc = child
        }
        return rootEntry to doc
    }

    private fun browseSafPath(virtualPath: String): JSONObject {
        val clean = virtualPath.trim().replace(Regex("/+"), "/").ifEmpty { "/saf" }
        val items = JSONArray()

        if (clean == "/saf" || clean == "/saf/") {
            val roots = getActiveSafFolders()
            for (root in roots) {
                items.put(
                    JSONObject().apply {
                        put("name", root.displayName)
                        put("path", "/saf/${root.id}")
                        put("isDirectory", true)
                    }
                )
            }
            return JSONObject().apply {
                put("currentDir", "/saf")
                put("parentDir", JSONObject.NULL)
                put("items", items)
                if (roots.isEmpty()) {
                    put("error", "No SAF folders selected yet. Open AyushServer App → Settings → Add Storage Folder (SAF).")
                }
            }
        }

        val (_, doc) = resolveSafDocument(clean)
        if (!doc.isDirectory) {
            throw IllegalArgumentException("SAF path is not a directory: $clean")
        }

        val normalizedClean = clean.trimEnd('/')
        val parentDir = normalizedClean.substringBeforeLast('/', "/saf").ifEmpty { "/saf" }

        for (child in doc.listFiles()) {
            val name = child.name ?: continue
            if (name.startsWith(".")) continue
            val childPath = "$normalizedClean/$name"
            items.put(
                JSONObject().apply {
                    put("name", name)
                    put("path", childPath)
                    put("isDirectory", child.isDirectory)
                    if (!child.isDirectory) {
                        put("size", child.length())
                        put("mtime", child.lastModified())
                    }
                }
            )
        }

        return JSONObject().apply {
            put("currentDir", normalizedClean)
            put("parentDir", parentDir)
            put("items", items)
        }
    }

    private fun stageSafFile(virtualPath: String, targetDirRaw: String): JSONObject {
        val (_, doc) = resolveSafDocument(virtualPath)
        if (!doc.isFile) {
            throw IllegalArgumentException("SAF path is not a file: $virtualPath")
        }

        val uploadsRoot = File(appDataRoot, "uploads").canonicalFile
        val targetDir = if (targetDirRaw.isNotBlank()) File(targetDirRaw).canonicalFile else uploadsRoot
        if (targetDir != uploadsRoot && !targetDir.path.startsWith(uploadsRoot.path + File.separator)) {
            throw SecurityException("SAF stage target must remain inside app-private uploads directory")
        }
        if (!targetDir.exists()) targetDir.mkdirs()

        val rawName = (doc.name ?: "saf_input").replace(Regex("[^a-zA-Z0-9._-]"), "_")
        val pathHash = MessageDigest.getInstance("SHA-256")
            .digest("${virtualPath}_${doc.lastModified()}_${doc.length()}".toByteArray())
            .joinToString("") { "%02x".format(it) }
            .take(10)

        val stagedFile = File(targetDir, "saf_${pathHash}_$rawName")
        val stagedTmp = File(targetDir, "saf_${pathHash}_${rawName}.tmp")
        if (!stagedFile.exists() || (doc.length() > 0L && stagedFile.length() != doc.length())) {
            try {
                context.contentResolver.openInputStream(doc.uri)?.use { input ->
                    FileOutputStream(stagedTmp).use { output ->
                        input.copyTo(output, 64 * 1024)
                    }
                } ?: throw IllegalStateException("Failed to open SAF input stream for $virtualPath")
                if (stagedFile.exists()) stagedFile.delete()
                if (!stagedTmp.renameTo(stagedFile)) {
                    stagedTmp.copyTo(stagedFile, overwrite = true)
                    stagedTmp.delete()
                }
            } catch (e: Exception) {
                stagedTmp.delete()
                throw e
            }
        }

        return JSONObject().apply {
            put("success", true)
            put("localPath", stagedFile.absolutePath)
            put("size", stagedFile.length())
            put("name", doc.name ?: rawName)
        }
    }

    private fun exportSafFile(localPathRaw: String, targetSafDir: String, requestedName: String): JSONObject {
        val localFile = File(localPathRaw).canonicalFile
        val canonicalRoot = appDataRoot.canonicalFile
        if (!localFile.path.startsWith(canonicalRoot.path + File.separator) || !localFile.isFile) {
            throw SecurityException("Only files inside app-private runtime storage can be exported to SAF")
        }

        val (_, destDir) = resolveSafDocument(targetSafDir)
        if (!destDir.isDirectory) {
            throw IllegalArgumentException("Destination SAF path is not a directory")
        }

        val outName = requestedName.ifBlank { localFile.name }.replace(Regex("[/\\\\]"), "_")
        destDir.findFile(outName)?.delete()
        val created = destDir.createFile("application/octet-stream", outName)
            ?: throw IllegalStateException("Failed to create output file in SAF folder")

        context.contentResolver.openOutputStream(created.uri)?.use { out ->
            FileInputStream(localFile).use { inp ->
                inp.copyTo(out, 64 * 1024)
            }
        } ?: throw IllegalStateException("Failed to open SAF output stream")

        return JSONObject().apply {
            put("success", true)
            put("exportedUri", created.uri.toString())
            put("fileName", outName)
        }
    }

    private fun readLine(input: BufferedInputStream): String? {
        val sb = StringBuilder()
        var b = input.read()
        if (b == -1) return null
        while (b != -1) {
            if (b == '\n'.code) break
            if (b != '\r'.code) {
                if (sb.length >= 16_384) {
                    throw IllegalArgumentException("HTTP header line too long")
                }
                sb.append(b.toChar())
            }
            b = input.read()
        }
        return sb.toString()
    }

    private fun parseQuery(q: String): Map<String, String> {
        val map = mutableMapOf<String, String>()
        for (pair in q.split("&")) {
            if (pair.isBlank()) continue
            val idx = pair.indexOf('=')
            val key = URLDecoder.decode(if (idx >= 0) pair.substring(0, idx) else pair, "UTF-8")
            val value = if (idx >= 0) URLDecoder.decode(pair.substring(idx + 1), "UTF-8") else ""
            map[key] = value
        }
        return map
    }

    private fun writeJson(output: BufferedOutputStream, status: Int, obj: JSONObject) {
        val bytes = obj.toString().toByteArray(Charsets.UTF_8)
        val statusText = when (status) {
            200 -> "OK"
            400 -> "Bad Request"
            401 -> "Unauthorized"
            403 -> "Forbidden"
            404 -> "Not Found"
            else -> "Internal Server Error"
        }
        val headers = "HTTP/1.1 $status $statusText\r\n" +
            "Content-Type: application/json; charset=utf-8\r\n" +
            "Content-Length: ${bytes.size}\r\n" +
            "Connection: close\r\n\r\n"
        output.write(headers.toByteArray(Charsets.UTF_8))
        output.write(bytes)
        output.flush()
    }
}
