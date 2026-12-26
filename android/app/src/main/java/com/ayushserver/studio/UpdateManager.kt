package com.ayushserver.studio

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

data class ReleaseAssetInfo(
    val name: String,
    val downloadUrl: String,
    val sizeBytes: Long,
    val expectedSha256: String?
)

data class UpdateCheckResult(
    val currentAppVersion: String,
    val currentBackendVersion: String,
    val latestTag: String,
    val releaseName: String,
    val publishedAt: String,
    val releaseNotes: String,
    val apkUpdateAvailable: Boolean,
    val backendUpdateAvailable: Boolean,
    val apkAsset: ReleaseAssetInfo?,
    val backendAsset: ReleaseAssetInfo?,
    val nativeToolsNote: String
)

object UpdateManager {

    suspend fun checkGitHubReleases(context: Context): UpdateCheckResult = withContext(Dispatchers.IO) {
        val prefs = ServerPreferences(context)
        val repo = prefs.githubRepo
        val apiUrl = "https://api.github.com/repos/$repo/releases/latest"
        val conn = (URL(apiUrl).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 8000
            readTimeout = 8000
            setRequestProperty("Accept", "application/vnd.github+json")
            setRequestProperty("User-Agent", "AyushServer-Android/${BuildConfig.VERSION_NAME}")
        }

        val (code, body) = try {
            val respCode = conn.responseCode
            val raw = (if (respCode in 200..299) conn.inputStream else conn.errorStream)
                ?.bufferedReader()?.use { it.readText() } ?: ""
            respCode to raw
        } finally {
            conn.disconnect()
        }

        if (code == 404) {
            throw IllegalStateException("No published GitHub Releases found yet for $repo.")
        }
        if (code !in 200..299) {
            throw IllegalStateException("GitHub API error HTTP $code")
        }

        val json = JSONObject(body)
        val tag = json.optString("tag_name", "v0.0.0")
        val latestClean = tag.removePrefix("v").removePrefix("V")
        val currentApp = BuildConfig.VERSION_NAME
        val currentBackend = prefs.backendVersionOverride.ifBlank { currentApp }

        val assetsArr = json.optJSONArray("assets")
        val checksumsMap = mutableMapOf<String, String>()
        var apkAsset: ReleaseAssetInfo? = null
        var backendAsset: ReleaseAssetInfo? = null

        if (assetsArr != null) {
            for (i in 0 until assetsArr.length()) {
                val a = assetsArr.getJSONObject(i)
                val name = a.optString("name")
                val url = a.optString("browser_download_url")
                if (name.equals("SHA256SUMS.txt", ignoreCase = true) || name.endsWith(".sha256", ignoreCase = true)) {
                    try {
                        val txt = downloadText(url)
                        parseSha256Sums(txt, checksumsMap)
                    } catch (_: Exception) {
                    }
                }
            }
            for (i in 0 until assetsArr.length()) {
                val a = assetsArr.getJSONObject(i)
                val name = a.optString("name")
                val url = a.optString("browser_download_url")
                val size = a.optLong("size", 0L)
                val sha = checksumsMap[name]
                if (name.endsWith(".apk", ignoreCase = true) && (name.contains("release", true) || apkAsset == null)) {
                    apkAsset = ReleaseAssetInfo(name, url, size, sha)
                } else if (name == "ayushserver_bundle.tgz" || name == "ayushserver_bundle.tar.gz") {
                    backendAsset = ReleaseAssetInfo(name, url, size, sha)
                }
            }
        }

        val apkUpdateAvailable = compareSemver(latestClean, currentApp) > 0
        val backendUpdateAvailable = compareSemver(latestClean, currentBackend) > 0
        val notes = json.optString("body", "No release notes provided.")

        UpdateCheckResult(
            currentAppVersion = currentApp,
            currentBackendVersion = currentBackend,
            latestTag = tag,
            releaseName = json.optString("name", tag),
            publishedAt = json.optString("published_at", ""),
            releaseNotes = notes,
            apkUpdateAvailable = apkUpdateAvailable,
            backendUpdateAvailable = backendUpdateAvailable,
            apkAsset = apkAsset,
            backendAsset = backendAsset,
            nativeToolsNote = "Native tools (Node.js, FFmpeg, qpdf, Ghostscript, Poppler) can be updated independently below from the official Termux APT repository."
        )
    }

    fun backupDatabaseBeforeUpdate(context: Context): File? {
        val dbFile = File(context.filesDir, "data/ayushserver.db")
        if (!dbFile.exists()) return null
        val backupsDir = File(BackendExtractor.getRuntimeDataDir(context), "backups").apply { mkdirs() }
        val snap = File(backupsDir, "pre-update-backup-${System.currentTimeMillis()}.db")
        dbFile.copyTo(snap, overwrite = true)
        return snap
    }

    suspend fun downloadAndVerify(
        context: Context,
        asset: ReleaseAssetInfo,
        onProgress: (Int) -> Unit
    ): Pair<File, String> = withContext(Dispatchers.IO) {
        val updatesDir = File(context.cacheDir, "updates").apply { mkdirs() }
        val targetFile = File(updatesDir, asset.name)
        if (targetFile.exists()) targetFile.delete()

        val conn = (URL(asset.downloadUrl).openConnection() as HttpURLConnection).apply {
            connectTimeout = 15_000
            readTimeout = 30_000
            instanceFollowRedirects = true
            setRequestProperty("User-Agent", "AyushServer-Android/${BuildConfig.VERSION_NAME}")
        }
        val tmpFile = File(updatesDir, "${asset.name}.part")
        if (tmpFile.exists()) tmpFile.delete()
        val digest = MessageDigest.getInstance("SHA-256")
        try {
            val code = conn.responseCode
            if (code !in 200..299) {
                throw IllegalStateException("Download failed HTTP $code for ${asset.name}")
            }
            val total = conn.contentLengthLong.takeIf { it > 0 } ?: asset.sizeBytes
            var downloaded = 0L

            conn.inputStream.use { inp ->
                FileOutputStream(tmpFile).use { out ->
                    val buf = ByteArray(32 * 1024)
                    while (true) {
                        val read = inp.read(buf)
                        if (read == -1) break
                        out.write(buf, 0, read)
                        digest.update(buf, 0, read)
                        downloaded += read
                        if (total > 0) {
                            onProgress(((downloaded * 100) / total).toInt().coerceIn(0, 100))
                        }
                    }
                }
            }
        } catch (t: Throwable) {
            tmpFile.delete()
            throw t
        } finally {
            conn.disconnect()
        }

        val actualSha = digest.digest().joinToString("") { "%02x".format(it) }
        if (!asset.expectedSha256.isNullOrBlank() && !actualSha.equals(asset.expectedSha256, ignoreCase = true)) {
            tmpFile.delete()
            throw SecurityException("SHA-256 verification failed! Expected ${asset.expectedSha256}, got $actualSha")
        }
        if (!tmpFile.renameTo(targetFile)) {
            tmpFile.copyTo(targetFile, overwrite = true)
            tmpFile.delete()
        }

        targetFile to actualSha
    }

    fun launchApkInstaller(context: Context, apkFile: File): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !context.packageManager.canRequestPackageInstalls()) {
            val permIntent = Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES).apply {
                data = Uri.parse("package:${context.packageName}")
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(permIntent)
            return false
        }

        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", apkFile)
        val installIntent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(installIntent)
        return true
    }

    fun compareSemver(a: String, b: String): Int {
        val cleanA = a.trim().removePrefix("v").removePrefix("V")
        val cleanB = b.trim().removePrefix("v").removePrefix("V")
        val coreA = cleanA.substringBefore("-")
        val coreB = cleanB.substringBefore("-")
        val preA = if (cleanA.contains("-")) cleanA.substringAfter("-") else ""
        val preB = if (cleanB.contains("-")) cleanB.substringAfter("-") else ""

        val pa = coreA.split(".").map { it.filter(Char::isDigit).toIntOrNull() ?: 0 }
        val pb = coreB.split(".").map { it.filter(Char::isDigit).toIntOrNull() ?: 0 }
        val len = maxOf(pa.size, pb.size)
        for (i in 0 until len) {
            val va = pa.getOrElse(i) { 0 }
            val vb = pb.getOrElse(i) { 0 }
            if (va != vb) return va.compareTo(vb)
        }
        if (preA.isEmpty() && preB.isNotEmpty()) return 1
        if (preA.isNotEmpty() && preB.isEmpty()) return -1
        return preA.compareTo(preB)
    }

    private fun downloadText(urlStr: String): String {
        val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
            connectTimeout = 6000
            readTimeout = 6000
            instanceFollowRedirects = true
        }
        return try {
            conn.inputStream.bufferedReader().use { it.readText() }
        } finally {
            conn.disconnect()
        }
    }

    private fun parseSha256Sums(content: String, out: MutableMap<String, String>) {
        for (line in content.lines()) {
            val parts = line.trim().split(Regex("\\s+"), limit = 2)
            if (parts.size == 2 && parts[0].length == 64) {
                val filename = parts[1].removePrefix("*").substringAfterLast('/')
                out[filename] = parts[0].lowercase()
            }
        }
    }
}
