package com.ayushserver.studio

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.compressors.gzip.GzipCompressorInputStream
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL

data class ProjectCheckResult(
    val branch: String,
    val localCommitSha: String,
    val remoteCommitSha: String,
    val commitMessage: String,
    val commitDate: String,
    val changedRuntimeFiles: List<String>,
    val updateAvailable: Boolean
)

data class ProjectSyncResult(
    val updatedCommitSha: String,
    val filesUpdated: Int,
    val dependenciesChanged: Boolean
)

object ProjectCodeUpdater {

    private const val BRANCH = "main"

    private val RUNTIME_FILES = setOf(
        "server.js",
        "pdf-routes.js",
        "wake-lock.js",
        "package.json",
        "package-lock.json"
    )

    private val RUNTIME_DIRS = listOf(
        "public/",
        "services/",
        "utils/",
        "docs/",
        "database/migrations/"
    )

    fun isRuntimeProjectPath(relPath: String): Boolean {
        val clean = relPath.trimStart('/')
        if (clean in RUNTIME_FILES) return true
        if (clean == "database/database.js") return true
        if (clean.endsWith(".db") || clean.endsWith(".db-wal") || clean.endsWith(".db-shm")) return false
        return RUNTIME_DIRS.any { clean.startsWith(it) }
    }

    fun getLocalCommitSha(context: Context): String {
        val serverDir = File(context.filesDir, "server")
        val stamp = File(serverDir, ".project_commit_sha")
        if (stamp.exists()) {
            val v = stamp.readText().trim()
            if (v.isNotBlank()) return v
        }
        return try {
            val manifestText = context.assets.open("bundle_manifest.json").bufferedReader().use { it.readText() }
            JSONObject(manifestText).optString("gitCommit", "").trim()
        } catch (_: Exception) {
            ""
        }
    }

    suspend fun checkMainBranch(context: Context): ProjectCheckResult = withContext(Dispatchers.IO) {
        val repo = ServerPreferences(context).githubRepo
        val localSha = getLocalCommitSha(context)

        val commitJson = JSONObject(httpGet("https://api.github.com/repos/$repo/commits/$BRANCH"))
        val remoteSha = commitJson.optString("sha", "").trim()
        val commitObj = commitJson.optJSONObject("commit")
        val message = commitObj?.optString("message", "")?.lineSequence()?.firstOrNull()?.trim() ?: ""
        val date = commitObj?.optJSONObject("committer")?.optString("date", "") ?: ""

        if (remoteSha.isBlank()) {
            throw IllegalStateException("GitHub did not return a valid commit SHA for $BRANCH.")
        }

        if (localSha.isBlank()) {
            return@withContext ProjectCheckResult(
                branch = BRANCH,
                localCommitSha = "",
                remoteCommitSha = remoteSha,
                commitMessage = message,
                commitDate = date,
                changedRuntimeFiles = listOf("Full project source"),
                updateAvailable = true
            )
        }

        if (localSha == remoteSha) {
            return@withContext ProjectCheckResult(
                branch = BRANCH,
                localCommitSha = localSha,
                remoteCommitSha = remoteSha,
                commitMessage = message,
                commitDate = date,
                changedRuntimeFiles = emptyList(),
                updateAvailable = false
            )
        }

        // Compare localSha...main to check if any Node.js/web runtime files actually changed
        val changedRuntime = mutableListOf<String>()
        var compareWorked = false
        try {
            val cmp = JSONObject(httpGet("https://api.github.com/repos/$repo/compare/$localSha...$BRANCH"))
            val filesArr = cmp.optJSONArray("files")
            if (filesArr != null) {
                compareWorked = true
                for (i in 0 until filesArr.length()) {
                    val fname = filesArr.getJSONObject(i).optString("filename", "")
                    if (isRuntimeProjectPath(fname)) {
                        changedRuntime.add(fname)
                    }
                }
            }
        } catch (_: Exception) {
        }

        val hasUpdate = if (compareWorked) changedRuntime.isNotEmpty() else (localSha != remoteSha)

        ProjectCheckResult(
            branch = BRANCH,
            localCommitSha = localSha,
            remoteCommitSha = remoteSha,
            commitMessage = message,
            commitDate = date,
            changedRuntimeFiles = changedRuntime,
            updateAvailable = hasUpdate
        )
    }

    suspend fun syncFromMainBranch(
        context: Context,
        targetSha: String,
        onProgress: (String, Int) -> Unit
    ): ProjectSyncResult = withContext(Dispatchers.IO) {
        val repo = ServerPreferences(context).githubRepo
        val serverDir = File(context.filesDir, "server")
        if (!File(serverDir, "node_modules").exists()) {
            BackendExtractor.prepare(context)
        }

        val archiveUrl = "https://codeload.github.com/$repo/tar.gz/refs/heads/$BRANCH"
        val tmpTar = File(context.cacheDir, "project_main_${System.currentTimeMillis()}.tar.gz")
        val stagingDir = File(context.filesDir, "server_sync_staging_${System.currentTimeMillis()}")
        val rollbackDir = File(context.filesDir, "server_sync_rollback_${System.currentTimeMillis()}")

        try {
            onProgress("Downloading latest project files from $BRANCH...", 15)
            downloadFile(archiveUrl, tmpTar)

            onProgress("Extracting web UI & Node.js backend files...", 45)
            stagingDir.mkdirs()
            val extractedCount = extractRuntimeFiles(tmpTar, stagingDir)
            if (extractedCount == 0 || !File(stagingDir, "server.js").exists()) {
                throw IllegalStateException("Downloaded archive did not contain valid AyushServer files.")
            }

            val depsChanged = dependenciesChanged(
                File(serverDir, "package.json"),
                File(stagingDir, "package.json")
            )

            onProgress("Verifying JavaScript syntax...", 70)
            verifyJsSyntax(context, serverDir, stagingDir)

            onProgress("Applying update (preserving DB & node_modules)...", 85)
            applyStagedRuntimeFiles(stagingDir, serverDir, rollbackDir)
            File(serverDir, ".project_commit_sha").writeText(targetSha)
            File(serverDir, ".custom_update_active").writeText("main:${targetSha.take(7)}")

            if (rollbackDir.exists()) rollbackDir.deleteRecursively()
            onProgress("Project updated to ${targetSha.take(7)}!", 100)

            ProjectSyncResult(
                updatedCommitSha = targetSha,
                filesUpdated = extractedCount,
                dependenciesChanged = depsChanged
            )
        } catch (e: Exception) {
            if (rollbackDir.exists()) {
                try {
                    restoreRollback(rollbackDir, serverDir)
                } catch (_: Exception) {
                }
                rollbackDir.deleteRecursively()
            }
            throw e
        } finally {
            tmpTar.delete()
            stagingDir.deleteRecursively()
        }
    }

    internal fun dependenciesChanged(oldPkgFile: File, newPkgFile: File): Boolean {
        if (!oldPkgFile.exists() || !newPkgFile.exists()) return false
        return try {
            val oldDeps = JSONObject(oldPkgFile.readText()).optJSONObject("dependencies")?.toString() ?: "{}"
            val newDeps = JSONObject(newPkgFile.readText()).optJSONObject("dependencies")?.toString() ?: "{}"
            oldDeps != newDeps
        } catch (_: Exception) {
            false
        }
    }

    private fun extractRuntimeFiles(tarGzFile: File, stagingDir: File): Int {
        val canonicalRoot = stagingDir.canonicalPath
        var count = 0
        BufferedInputStream(tarGzFile.inputStream(), 64 * 1024).use { bis ->
            GzipCompressorInputStream(bis).use { gzis ->
                TarArchiveInputStream(gzis).use { tis ->
                    var entry = tis.nextEntry
                    val buf = ByteArray(32 * 1024)
                    while (entry != null) {
                        val rawName = entry.name
                        val slashIdx = rawName.indexOf('/')
                        if (slashIdx > 0 && slashIdx < rawName.length - 1) {
                            val relPath = rawName.substring(slashIdx + 1)
                            if (!entry.isDirectory && !entry.isSymbolicLink && isRuntimeProjectPath(relPath)) {
                                val outFile = File(stagingDir, relPath)
                                val canonicalOut = outFile.canonicalPath
                                if (!canonicalOut.startsWith(canonicalRoot + File.separator)) {
                                    throw SecurityException("Blocked unsafe tar path: $relPath")
                                }
                                outFile.parentFile?.mkdirs()
                                FileOutputStream(outFile).use { fos ->
                                    while (true) {
                                        val r = tis.read(buf)
                                        if (r == -1) break
                                        fos.write(buf, 0, r)
                                    }
                                }
                                count++
                            }
                        }
                        entry = tis.nextEntry
                    }
                }
            }
        }
        return count
    }

    private fun verifyJsSyntax(context: Context, serverDir: File, stagingDir: File) {
        val usrNode = File(TermuxAptUpdater.getUsrDir(context), "bin/node")
        val nativeDir = File(context.applicationInfo.nativeLibraryDir)
        val nodeBin = if (usrNode.exists() && usrNode.canExecute()) usrNode else File(nativeDir, "libayush_node.so")
        if (!nodeBin.exists()) return

        val usrLib = File(TermuxAptUpdater.getUsrDir(context), "lib")
        val ldPath = if (usrLib.exists()) "${usrLib.absolutePath}:${nativeDir.absolutePath}" else nativeDir.absolutePath

        for (jsFile in listOf("server.js", "pdf-routes.js", "wake-lock.js")) {
            val target = File(stagingDir, jsFile)
            if (!target.exists()) continue
            val pb = ProcessBuilder(nodeBin.absolutePath, "-c", target.absolutePath)
            pb.directory(serverDir)
            pb.redirectErrorStream(true)
            pb.environment()["LD_LIBRARY_PATH"] = ldPath
            val proc = pb.start()
            val out = proc.inputStream.bufferedReader().readText()
            if (proc.waitFor() != 0) {
                throw IllegalStateException("Syntax verification failed for $jsFile: ${out.take(300)}")
            }
        }
    }

    private fun applyStagedRuntimeFiles(stagingDir: File, serverDir: File, rollbackDir: File) {
        rollbackDir.mkdirs()

        // 1. Backup existing runtime targets
        for (fileName in RUNTIME_FILES) {
            val cur = File(serverDir, fileName)
            if (cur.exists()) cur.copyTo(File(rollbackDir, fileName), overwrite = true)
        }
        val curDbJs = File(serverDir, "database/database.js")
        if (curDbJs.exists()) {
            File(rollbackDir, "database").mkdirs()
            curDbJs.copyTo(File(rollbackDir, "database/database.js"), overwrite = true)
        }
        for (dirRel in RUNTIME_DIRS) {
            val cleanDir = dirRel.trimEnd('/')
            val curDir = File(serverDir, cleanDir)
            if (curDir.exists()) {
                curDir.copyRecursively(File(rollbackDir, cleanDir), overwrite = true)
            }
        }

        // 2. Replace with staged files (never touching node_modules or *.db)
        for (fileName in RUNTIME_FILES) {
            val staged = File(stagingDir, fileName)
            if (staged.exists()) {
                staged.copyTo(File(serverDir, fileName), overwrite = true)
            }
        }
        val stagedDbJs = File(stagingDir, "database/database.js")
        if (stagedDbJs.exists()) {
            File(serverDir, "database").mkdirs()
            stagedDbJs.copyTo(File(serverDir, "database/database.js"), overwrite = true)
        }
        for (dirRel in RUNTIME_DIRS) {
            val cleanDir = dirRel.trimEnd('/')
            val stagedDir = File(stagingDir, cleanDir)
            val destDir = File(serverDir, cleanDir)
            if (stagedDir.exists()) {
                if (destDir.exists()) destDir.deleteRecursively()
                stagedDir.copyRecursively(destDir, overwrite = true)
            }
        }
    }

    private fun restoreRollback(rollbackDir: File, serverDir: File) {
        for (fileName in RUNTIME_FILES) {
            val bk = File(rollbackDir, fileName)
            if (bk.exists()) bk.copyTo(File(serverDir, fileName), overwrite = true)
        }
        val bkDbJs = File(rollbackDir, "database/database.js")
        if (bkDbJs.exists()) {
            File(serverDir, "database").mkdirs()
            bkDbJs.copyTo(File(serverDir, "database/database.js"), overwrite = true)
        }
        for (dirRel in RUNTIME_DIRS) {
            val cleanDir = dirRel.trimEnd('/')
            val bkDir = File(rollbackDir, cleanDir)
            val destDir = File(serverDir, cleanDir)
            if (bkDir.exists()) {
                if (destDir.exists()) destDir.deleteRecursively()
                bkDir.copyRecursively(destDir, overwrite = true)
            }
        }
    }

    private fun httpGet(urlStr: String): String {
        val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 8000
            readTimeout = 10_000
            setRequestProperty("Accept", "application/vnd.github+json")
            setRequestProperty("User-Agent", "AyushServer-ProjectSync/${BuildConfig.VERSION_NAME}")
        }
        val code = conn.responseCode
        val text = (if (code in 200..299) conn.inputStream else conn.errorStream)
            ?.bufferedReader()?.use { it.readText() } ?: ""
        conn.disconnect()
        if (code !in 200..299) {
            throw IllegalStateException("GitHub API HTTP $code")
        }
        return text
    }

    private fun downloadFile(urlStr: String, outFile: File) {
        val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
            connectTimeout = 15_000
            readTimeout = 30_000
            instanceFollowRedirects = true
            setRequestProperty("User-Agent", "AyushServer-ProjectSync/${BuildConfig.VERSION_NAME}")
        }
        if (conn.responseCode !in 200..299) {
            val code = conn.responseCode
            conn.disconnect()
            throw IllegalStateException("Archive download HTTP $code")
        }
        conn.inputStream.use { inp ->
            FileOutputStream(outFile).use { out ->
                inp.copyTo(out, 32 * 1024)
            }
        }
        conn.disconnect()
    }
}
