package com.ayushserver.studio

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.webkit.MimeTypeMap
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL

data class StagedLocalFile(
    val path: String,
    val displayName: String,
    val sizeBytes: Long,
    val copiedToTemp: Boolean
)

object LocalStudioApiClient {

    private const val APP_SESSION_ID = "android_native_studio"

    suspend fun ensureServerRunning(
        context: Context,
        onStatus: ((String) -> Unit)? = null
    ) {
        val current = ServerStateBus.state.value
        if (current.status == ServerStatus.RUNNING && current.internalAppToken.isNotBlank()) {
            return
        }
        if (!BackendExtractor.isRuntimeReady(context)) {
            throw IllegalStateException("Core Runtime not installed yet. Open Settings → Update Manager first.")
        }

        if (current.status == ServerStatus.STOPPED || current.status == ServerStatus.ERROR) {
            onStatus?.invoke("Starting local Node.js engine...")
            withContext(Dispatchers.Main) {
                NodeForegroundService.startServer(context)
            }
        } else {
            onStatus?.invoke("Waiting for local engine...")
        }

        val deadline = System.currentTimeMillis() + 30_000L
        while (System.currentTimeMillis() < deadline) {
            val st = ServerStateBus.state.value
            if (st.status == ServerStatus.RUNNING && st.internalAppToken.isNotBlank()) {
                return
            }
            if (st.status == ServerStatus.ERROR) {
                throw IllegalStateException(st.statusDetail.ifBlank { "Local server failed to start." })
            }
            delay(250)
        }
        throw IllegalStateException("Timed out waiting for local server to become ready.")
    }

    suspend fun requestJson(
        method: String,
        path: String,
        body: JSONObject? = null,
        readTimeoutMs: Int = 180_000
    ): JSONObject = withContext(Dispatchers.IO) {
        val st = ServerStateBus.state.value
        val baseUrl = "http://127.0.0.1:${st.port}"
        val cleanPath = if (path.startsWith("/")) path else "/$path"
        val conn = (URL("$baseUrl$cleanPath").openConnection() as HttpURLConnection).apply {
            requestMethod = method.uppercase()
            connectTimeout = 10_000
            this.readTimeout = readTimeoutMs
            setRequestProperty("Accept", "application/json")
            setRequestProperty("x-session-id", APP_SESSION_ID)
            if (st.internalAppToken.isNotBlank()) {
                setRequestProperty("x-android-app-token", st.internalAppToken)
            }
        }
        val (code, raw) = try {
            if (body != null) {
                conn.doOutput = true
                conn.setRequestProperty("Content-Type", "application/json; charset=UTF-8")
                conn.outputStream.use { out ->
                    out.write(body.toString().toByteArray(Charsets.UTF_8))
                }
            }
            val respCode = conn.responseCode
            val bodyText = (if (respCode in 200..299) conn.inputStream else conn.errorStream)
                ?.bufferedReader()?.use { it.readText() } ?: "{}"
            respCode to bodyText
        } finally {
            conn.disconnect()
        }

        val json = try {
            JSONObject(raw)
        } catch (_: Exception) {
            JSONObject().put("error", raw.take(300))
        }

        if (code !in 200..299 || (json.has("success") && !json.optBoolean("success", true))) {
            val msg = json.optString("error").ifBlank {
                json.optString("message").ifBlank { "Request failed (HTTP $code)" }
            }
            throw IllegalStateException(msg)
        }
        json
    }

    suspend fun downloadToFile(
        relativeOrFullUrl: String,
        destFile: File
    ): File = withContext(Dispatchers.IO) {
        val st = ServerStateBus.state.value
        val fullUrl = if (relativeOrFullUrl.startsWith("http")) {
            relativeOrFullUrl
        } else {
            val p = if (relativeOrFullUrl.startsWith("/")) relativeOrFullUrl else "/$relativeOrFullUrl"
            "http://127.0.0.1:${st.port}$p"
        }
        val conn = (URL(fullUrl).openConnection() as HttpURLConnection).apply {
            connectTimeout = 15_000
            readTimeout = 120_000
            setRequestProperty("x-session-id", APP_SESSION_ID)
            if (st.internalAppToken.isNotBlank()) {
                setRequestProperty("x-android-app-token", st.internalAppToken)
            }
        }
        try {
            val code = conn.responseCode
            if (code !in 200..299) {
                throw IllegalStateException("Download failed (HTTP $code)")
            }
            destFile.parentFile?.mkdirs()
            val tmpFile = File(destFile.parentFile, "${destFile.name}.part")
            try {
                conn.inputStream.use { inp ->
                    FileOutputStream(tmpFile).use { out ->
                        inp.copyTo(out, 64 * 1024)
                    }
                }
                if (destFile.exists()) destFile.delete()
                if (!tmpFile.renameTo(destFile)) {
                    tmpFile.copyTo(destFile, overwrite = true)
                    tmpFile.delete()
                }
            } catch (t: Throwable) {
                tmpFile.delete()
                throw t
            }
        } finally {
            conn.disconnect()
        }
        destFile
    }

    suspend fun postJsonDownloadBytes(
        path: String,
        body: JSONObject,
        destFile: File
    ): File = withContext(Dispatchers.IO) {
        val st = ServerStateBus.state.value
        val cleanPath = if (path.startsWith("/")) path else "/$path"
        val conn = (URL("http://127.0.0.1:${st.port}$cleanPath").openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = 15_000
            readTimeout = 120_000
            doOutput = true
            setRequestProperty("Content-Type", "application/json; charset=UTF-8")
            setRequestProperty("x-session-id", APP_SESSION_ID)
            if (st.internalAppToken.isNotBlank()) {
                setRequestProperty("x-android-app-token", st.internalAppToken)
            }
        }
        try {
            conn.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
            val code = conn.responseCode
            if (code !in 200..299) {
                val err = conn.errorStream?.bufferedReader()?.use { it.readText() } ?: "HTTP $code"
                throw IllegalStateException(err)
            }
            destFile.parentFile?.mkdirs()
            val tmpFile = File(destFile.parentFile, "${destFile.name}.part")
            try {
                conn.inputStream.use { inp ->
                    FileOutputStream(tmpFile).use { out ->
                        inp.copyTo(out, 64 * 1024)
                    }
                }
                if (destFile.exists()) destFile.delete()
                if (!tmpFile.renameTo(destFile)) {
                    tmpFile.copyTo(destFile, overwrite = true)
                    tmpFile.delete()
                }
            } catch (t: Throwable) {
                tmpFile.delete()
                throw t
            }
        } finally {
            conn.disconnect()
        }
        destFile
    }

    suspend fun stageUriToLocalFile(context: Context, uri: Uri): StagedLocalFile = withContext(Dispatchers.IO) {
        val displayName = queryDisplayName(context, uri)
        val directPath = tryResolveDirectStoragePath(uri)
        if (directPath != null) {
            val f = File(directPath)
            if (f.exists() && f.isFile && f.canRead()) {
                return@withContext StagedLocalFile(
                    path = f.absolutePath,
                    displayName = f.name,
                    sizeBytes = f.length(),
                    copiedToTemp = false
                )
            }
        }

        val dataDir = BackendExtractor.ensureRuntimeDirs(context)
        val uploadsDir = File(dataDir, "uploads").apply { mkdirs() }
        val safeName = displayName.replace(Regex("[^a-zA-Z0-9._-]"), "_")
        val outFile = File(uploadsDir, "app_${System.currentTimeMillis()}_$safeName")

        try {
            val inp = context.contentResolver.openInputStream(uri)
                ?: throw IllegalStateException("Cannot read selected file: $displayName")
            inp.use { stream ->
                FileOutputStream(outFile).use { out ->
                    stream.copyTo(out, 64 * 1024)
                }
            }
        } catch (t: Throwable) {
            outFile.delete()
            throw t
        }

        StagedLocalFile(
            path = outFile.absolutePath,
            displayName = displayName,
            sizeBytes = outFile.length(),
            copiedToTemp = true
        )
    }

    private fun queryDisplayName(context: Context, uri: Uri): String {
        try {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) {
                    val idx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (idx >= 0) {
                        val name = c.getString(idx)
                        if (!name.isNullOrBlank()) return name
                    }
                }
            }
        } catch (_: Exception) {
        }
        return uri.lastPathSegment?.substringAfterLast('/')?.ifBlank { "selected_file" } ?: "selected_file"
    }

    private fun tryResolveDirectStoragePath(uri: Uri): String? {
        if ("file".equals(uri.scheme, ignoreCase = true)) {
            return uri.path
        }
        if ("com.android.externalstorage.documents" == uri.authority) {
            return try {
                val docId = DocumentsContract.getDocumentId(uri)
                val split = docId.split(":")
                if (split.size >= 2 && "primary".equals(split[0], ignoreCase = true)) {
                    "${Environment.getExternalStorageDirectory().absolutePath}/${split.drop(1).joinToString(":")}"
                } else {
                    null
                }
            } catch (_: Exception) {
                null
            }
        }
        return null
    }

    suspend fun saveFileToDownloads(context: Context, localFile: File): String = withContext(Dispatchers.IO) {
        if (!localFile.exists() || !localFile.isFile) {
            throw IllegalStateException("Output file not found: ${localFile.name}")
        }
        val mime = guessMimeType(localFile.name)
        val fileName = localFile.name
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, fileName)
                put(MediaStore.Downloads.MIME_TYPE, mime)
                put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/AyushServer")
                put(MediaStore.Downloads.IS_PENDING, 1)
            }
            val resolver = context.contentResolver
            val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                ?: throw IllegalStateException("Could not create entry in Downloads/AyushServer")
            try {
                val outStream = resolver.openOutputStream(uri)
                    ?: throw IllegalStateException("Could not open Downloads output stream for $fileName")
                outStream.use { out ->
                    FileInputStream(localFile).use { inp -> inp.copyTo(out, 64 * 1024) }
                }
                values.clear()
                values.put(MediaStore.Downloads.IS_PENDING, 0)
                resolver.update(uri, values, null, null)
            } catch (t: Throwable) {
                try { resolver.delete(uri, null, null) } catch (_: Exception) {}
                throw t
            }
        } else {
            @Suppress("DEPRECATION")
            val dir = File(
                Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
                "AyushServer"
            ).apply { mkdirs() }
            val dest = File(dir, fileName)
            localFile.copyTo(dest, overwrite = true)
        }
        "Downloads/AyushServer/$fileName"
    }

    fun shareFile(context: Context, localFile: File) {
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", localFile)
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = guessMimeType(localFile.name)
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(Intent.createChooser(intent, "Share ${localFile.name}"))
    }

    fun openFile(context: Context, localFile: File) {
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", localFile)
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, guessMimeType(localFile.name))
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(Intent.createChooser(intent, "Open ${localFile.name}"))
    }

    fun guessMimeType(fileName: String): String {
        val ext = fileName.substringAfterLast('.', "").lowercase()
        return MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) ?: when (ext) {
            "mp4" -> "video/mp4"
            "mkv" -> "video/x-matroska"
            "mp3" -> "audio/mpeg"
            "wav" -> "audio/wav"
            "pdf" -> "application/pdf"
            "jpg", "jpeg" -> "image/jpeg"
            "png" -> "image/png"
            "webp" -> "image/webp"
            "avif" -> "image/avif"
            "zip" -> "application/zip"
            else -> "application/octet-stream"
        }
    }

    fun predictOutputFolder(context: Context, files: List<StagedLocalFile>, kind: String): String {
        if (files.isEmpty()) return ""
        val first = files.first()
        val dataDir = BackendExtractor.getRuntimeDataDir(context)
        val uploadsDir = File(dataDir, "uploads").canonicalPath
        val fileCanonical = try { File(first.path).canonicalPath } catch (_: Exception) { first.path }
        val isStaged = first.copiedToTemp || fileCanonical.startsWith(uploadsDir)
        if (!isStaged) {
            val parent = File(first.path).parentFile
            if (parent != null && parent.canWrite()) {
                return parent.absolutePath
            }
            val sdDl = File("/sdcard/Download")
            if (sdDl.exists() && sdDl.canWrite()) return sdDl.absolutePath
        }
        return if (kind == "media") {
            File(dataDir, "processed").absolutePath
        } else {
            File(dataDir, "processed").absolutePath
        }
    }

    fun formatBytes(bytes: Long): String {
        if (bytes < 1024L) return "$bytes B"
        val kb = bytes / 1024.0
        if (kb < 1024.0) return String.format("%.1f KB", kb)
        val mb = kb / 1024.0
        if (mb < 1024.0) return String.format("%.2f MB", mb)
        return String.format("%.2f GB", mb / 1024.0)
    }
}
