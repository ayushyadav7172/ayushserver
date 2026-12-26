package com.ayushserver.studio

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Environment
import androidx.core.content.ContextCompat
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.compressors.gzip.GzipCompressorInputStream
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.File
import java.io.FileOutputStream

data class ExtractedEnvironment(
    val serverDir: File,
    val dataDir: File,
    val dbFile: File,
    val backupsDir: File,
    val shareDir: File,
    val backendVersion: String
)

object BackendExtractor {

    private const val BUNDLE_ASSET = "ayushserver_bundle.tgz"
    private const val MANIFEST_ASSET = "bundle_manifest.json"
    private const val NATIVE_SHARE_ASSET = "native_share"

    fun hasBundledArchive(context: Context): Boolean {
        return try {
            context.assets.list("")?.contains(BUNDLE_ASSET) == true
        } catch (_: Exception) {
            false
        }
    }

    fun isServerInstalled(context: Context): Boolean {
        val serverDir = File(context.filesDir, "server")
        return File(serverDir, "server.js").exists() && File(serverDir, "node_modules").exists()
    }

    fun isNodeInstalled(context: Context): Boolean {
        return TermuxAptUpdater.isToolInstalled(context, "nodejs-lts")
    }

    fun isRuntimeReady(context: Context): Boolean {
        return isNodeInstalled(context) && (isServerInstalled(context) || hasBundledArchive(context))
    }

    fun hasAllFilesAccess(context: Context): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            Environment.isExternalStorageManager()
        } else {
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.WRITE_EXTERNAL_STORAGE
            ) == PackageManager.PERMISSION_GRANTED
        }
    }

    fun getRuntimeDataDir(context: Context): File {
        if (hasAllFilesAccess(context)) {
            try {
                val publicRuntime = File(Environment.getExternalStorageDirectory(), "AyushServer/runtime")
                if (publicRuntime.exists() || publicRuntime.mkdirs()) {
                    return publicRuntime
                }
            } catch (_: Exception) {
            }
        }
        val extFiles = try {
            context.getExternalFilesDir(null)
        } catch (_: Exception) {
            null
        }
        val base = if (extFiles != null && (extFiles.exists() || extFiles.mkdirs())) {
            extFiles
        } else {
            context.filesDir
        }
        return File(base, "runtime")
    }

    fun ensureRuntimeDirs(context: Context): File {
        val dataRoot = getRuntimeDataDir(context)
        val uploadsDir = File(dataRoot, "uploads")
        val tempThumbsDir = File(dataRoot, "temp_thumbs")
        val backupsDir = File(dataRoot, "backups")
        listOf(
            dataRoot,
            uploadsDir,
            File(dataRoot, "processed"),
            tempThumbsDir,
            File(dataRoot, "logs"),
            backupsDir
        ).forEach { dir ->
            if (!dir.exists()) dir.mkdirs()
        }
        for (noMediaParent in listOf(uploadsDir, tempThumbsDir)) {
            val noMedia = File(noMediaParent, ".nomedia")
            if (!noMedia.exists()) {
                try { noMedia.createNewFile() } catch (_: Exception) {}
            }
        }

        // Migrate previous backups from internal or Android/data runtime once
        val candidateOldRoots = buildList {
            add(File(context.filesDir, "runtime"))
            try {
                context.getExternalFilesDir(null)?.let { add(File(it, "runtime")) }
            } catch (_: Exception) {
            }
        }
        for (oldRoot in candidateOldRoots) {
            val oldBackups = File(oldRoot, "backups")
            if (oldBackups.exists() && oldBackups.canonicalPath != backupsDir.canonicalPath) {
                oldBackups.listFiles()?.forEach { oldFile ->
                    if (oldFile.isFile) {
                        val dest = File(backupsDir, oldFile.name)
                        if (!dest.exists()) {
                            try {
                                oldFile.copyTo(dest, overwrite = false)
                                oldFile.delete()
                            } catch (_: Exception) {
                            }
                        }
                    }
                }
            }
        }
        return dataRoot
    }

    @Synchronized
    fun prepare(context: Context): ExtractedEnvironment {
        val filesDir = context.filesDir
        val serverDir = File(filesDir, "server")
        val dataRoot = ensureRuntimeDirs(context)
        val dbDir = File(filesDir, "data")
        val dbFile = File(dbDir, "ayushserver.db")
        val backupsDir = File(dataRoot, "backups")
        val shareDir = File(filesDir, "native_share")

        if (!dbDir.exists()) dbDir.mkdirs()

        // Read embedded bundle manifest
        val manifestJson = context.assets.open(MANIFEST_ASSET).bufferedReader().use { it.readText() }
        val manifest = JSONObject(manifestJson)
        val bundleSha = manifest.optString("sha256", "")
        val assetVersion = manifest.optString("version", "1.0.0")
        val assetGitCommit = manifest.optString("gitCommit", "")

        val prefs = ServerPreferences(context)
        val stampFile = File(serverDir, ".bundle_sha256")
        val commitStampFile = File(serverDir, ".project_commit_sha")
        val projectSyncStamp = File(serverDir, ".project_sync_active")
        val installedSha = if (stampFile.exists()) stampFile.readText().trim() else ""
        val customStamp = File(serverDir, ".custom_update_active")
        if (customStamp.exists() &&
            prefs.backendVersionOverride.isNotBlank() &&
            UpdateManager.compareSemver(BuildConfig.VERSION_NAME, prefs.backendVersionOverride) > 0
        ) {
            customStamp.delete()
            prefs.backendVersionOverride = ""
        }

        val apkUpgraded = prefs.lastExtractedVersionCode > 0 && BuildConfig.VERSION_CODE > prefs.lastExtractedVersionCode
        val hasBundleOverride = customStamp.exists() && prefs.backendVersionOverride.isNotBlank()
        val hasProjectSync = projectSyncStamp.exists()
        val hasBundled = hasBundledArchive(context)
        val serverReady = isServerInstalled(context)

        if (!hasBundled) {
            if (!serverReady) {
                throw IllegalStateException(
                    "Ultra-Lite runtime not installed yet. Open Update Manager and tap 'Install Core Runtime'."
                )
            }
            if (prefs.lastExtractedVersionCode != BuildConfig.VERSION_CODE) {
                prefs.lastExtractedVersionCode = BuildConfig.VERSION_CODE
            }
            if (!commitStampFile.exists()) {
                val fallbackSha = prefs.projectCommitSha.ifBlank { assetGitCommit }
                if (fallbackSha.isNotBlank()) {
                    commitStampFile.writeText(fallbackSha)
                    prefs.projectCommitSha = fallbackSha
                }
            }
        } else if (!serverReady || (!hasBundleOverride && !hasProjectSync && (installedSha != bundleSha || apkUpgraded))) {
            ServerStateBus.appendLog("[Extractor] Extracting AyushServer backend v$assetVersion...")
            extractTarGzAsset(context, BUNDLE_ASSET, serverDir)
            stampFile.writeText(bundleSha)
            prefs.lastExtractedVersionCode = BuildConfig.VERSION_CODE
            if (projectSyncStamp.exists()) projectSyncStamp.delete()
            if (assetGitCommit.isNotBlank()) {
                commitStampFile.writeText(assetGitCommit)
                prefs.projectCommitSha = assetGitCommit
            }
            ServerStateBus.appendLog("[Extractor] Backend extracted to ${serverDir.absolutePath}")
        } else {
            if (prefs.lastExtractedVersionCode != BuildConfig.VERSION_CODE) {
                prefs.lastExtractedVersionCode = BuildConfig.VERSION_CODE
            }
            if (!commitStampFile.exists()) {
                val fallbackSha = prefs.projectCommitSha.ifBlank { assetGitCommit }
                if (fallbackSha.isNotBlank()) {
                    commitStampFile.writeText(fallbackSha)
                    prefs.projectCommitSha = fallbackSha
                }
            }
        }

        val shareStamp = File(shareDir, ".share_version")
        val targetShareVersion = "${BuildConfig.VERSION_CODE}_${bundleSha.take(12)}"
        if (!shareDir.exists() || !shareStamp.exists() || shareStamp.readText().trim() != targetShareVersion) {
            ServerStateBus.appendLog("[Extractor] Extracting native runtime support assets...")
            if (shareDir.exists()) shareDir.deleteRecursively()
            copyAssetDir(context, NATIVE_SHARE_ASSET, shareDir)
            shareStamp.writeText(targetShareVersion)
        }

        val effectiveVersion = prefs.backendVersionOverride.ifBlank { BuildConfig.VERSION_NAME }

        return ExtractedEnvironment(
            serverDir = serverDir,
            dataDir = dataRoot,
            dbFile = dbFile,
            backupsDir = backupsDir,
            shareDir = shareDir,
            backendVersion = effectiveVersion
        )
    }

    @Synchronized
    fun installDownloadedBundle(context: Context, tarGzFile: File, newVersion: String): Boolean {
        val serverDir = File(context.filesDir, "server")
        val backupDir = File(context.filesDir, "server_rollback")
        val stagingDir = File(context.filesDir, "server_staging")

        return try {
            if (stagingDir.exists()) stagingDir.deleteRecursively()
            stagingDir.mkdirs()

            tarGzFile.inputStream().use { raw ->
                extractTarGzStream(raw, stagingDir)
            }

            if (!File(stagingDir, "server.js").exists() || !File(stagingDir, "package.json").exists()) {
                stagingDir.deleteRecursively()
                return false
            }

            if (backupDir.exists()) backupDir.deleteRecursively()
            if (serverDir.exists()) {
                serverDir.renameTo(backupDir)
            }

            if (!stagingDir.renameTo(serverDir)) {
                if (backupDir.exists()) backupDir.renameTo(serverDir)
                return false
            }

            File(serverDir, ".custom_update_active").writeText(newVersion)
            File(serverDir, ".project_commit_sha").delete()
            File(serverDir, ".project_sync_active").delete()
            ServerPreferences(context).apply {
                backendVersionOverride = newVersion
                projectCommitSha = ""
            }
            if (backupDir.exists()) backupDir.deleteRecursively()
            true
        } catch (e: Exception) {
            if (!serverDir.exists() && backupDir.exists()) {
                backupDir.renameTo(serverDir)
            }
            if (stagingDir.exists()) stagingDir.deleteRecursively()
            false
        }
    }

    private fun extractTarGzAsset(context: Context, assetName: String, targetDir: File) {
        val staging = File(targetDir.parentFile, "${targetDir.name}_staging_${System.currentTimeMillis()}")
        if (staging.exists()) staging.deleteRecursively()
        staging.mkdirs()
        try {
            context.assets.open(assetName).use { raw ->
                extractTarGzStream(raw, staging)
            }
            if (targetDir.exists()) targetDir.deleteRecursively()
            if (!staging.renameTo(targetDir)) {
                throw IllegalStateException("Failed to move extracted backend into ${targetDir.absolutePath}")
            }
        } catch (e: Exception) {
            staging.deleteRecursively()
            throw e
        }
    }

    private fun extractTarGzStream(rawStream: java.io.InputStream, targetDir: File) {
        val canonicalRoot = targetDir.canonicalPath
        BufferedInputStream(rawStream, 64 * 1024).use { bis ->
            GzipCompressorInputStream(bis).use { gzis ->
                TarArchiveInputStream(gzis).use { tis ->
                    var entry = tis.nextEntry
                    val buffer = ByteArray(32 * 1024)
                    while (entry != null) {
                        val outFile = File(targetDir, entry.name)
                        val canonicalOut = outFile.canonicalPath
                        if (!canonicalOut.startsWith(canonicalRoot + File.separator) && canonicalOut != canonicalRoot) {
                            throw SecurityException("Blocked unsafe tar entry: ${entry.name}")
                        }
                        if (entry.isDirectory) {
                            outFile.mkdirs()
                        } else if (!entry.isSymbolicLink) {
                            outFile.parentFile?.mkdirs()
                            FileOutputStream(outFile).use { fos ->
                                while (true) {
                                    val read = tis.read(buffer)
                                    if (read == -1) break
                                    fos.write(buffer, 0, read)
                                }
                            }
                        }
                        entry = tis.nextEntry
                    }
                }
            }
        }
    }

    private fun copyAssetDir(context: Context, assetPath: String, destDir: File) {
        val children = context.assets.list(assetPath) ?: emptyArray()
        if (children.isEmpty()) {
            destDir.parentFile?.mkdirs()
            context.assets.open(assetPath).use { input ->
                FileOutputStream(destDir).use { output ->
                    input.copyTo(output)
                }
            }
        } else {
            destDir.mkdirs()
            for (child in children) {
                copyAssetDir(context, "$assetPath/$child", File(destDir, child))
            }
        }
    }
}
