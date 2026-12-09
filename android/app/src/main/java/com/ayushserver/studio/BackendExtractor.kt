package com.ayushserver.studio

import android.content.Context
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

    fun prepare(context: Context): ExtractedEnvironment {
        val filesDir = context.filesDir
        val serverDir = File(filesDir, "server")
        val dataRoot = File(filesDir, "runtime")
        val dbDir = File(filesDir, "data")
        val dbFile = File(dbDir, "ayushserver.db")
        val backupsDir = File(dataRoot, "backups")
        val shareDir = File(filesDir, "native_share")

        listOf(
            dbDir,
            dataRoot,
            File(dataRoot, "uploads"),
            File(dataRoot, "processed"),
            File(dataRoot, "temp_thumbs"),
            File(dataRoot, "logs"),
            backupsDir
        ).forEach { dir ->
            if (!dir.exists()) dir.mkdirs()
        }

        // Read embedded bundle manifest
        val manifestJson = context.assets.open(MANIFEST_ASSET).bufferedReader().use { it.readText() }
        val manifest = JSONObject(manifestJson)
        val bundleSha = manifest.optString("sha256", "")
        val assetVersion = manifest.optString("version", "1.0.0")
        val assetGitCommit = manifest.optString("gitCommit", "")

        val prefs = ServerPreferences(context)
        val stampFile = File(serverDir, ".bundle_sha256")
        val commitStampFile = File(serverDir, ".project_commit_sha")
        val installedSha = if (stampFile.exists()) stampFile.readText().trim() else ""
        val customStamp = File(serverDir, ".custom_update_active")
        if (customStamp.exists() && UpdateManager.compareSemver(BuildConfig.VERSION_NAME, prefs.backendVersionOverride) > 0) {
            customStamp.delete()
            prefs.backendVersionOverride = ""
        }

        val serverJs = File(serverDir, "server.js")
        if (!serverJs.exists() || (!customStamp.exists() && installedSha != bundleSha)) {
            ServerStateBus.appendLog("[Extractor] Extracting AyushServer backend v$assetVersion...")
            extractTarGzAsset(context, BUNDLE_ASSET, serverDir)
            stampFile.writeText(bundleSha)
            if (assetGitCommit.isNotBlank()) {
                commitStampFile.writeText(assetGitCommit)
            }
            ServerStateBus.appendLog("[Extractor] Backend extracted to ${serverDir.absolutePath}")
        } else if (!commitStampFile.exists() && assetGitCommit.isNotBlank()) {
            commitStampFile.writeText(assetGitCommit)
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
            ServerPreferences(context).backendVersionOverride = newVersion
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
