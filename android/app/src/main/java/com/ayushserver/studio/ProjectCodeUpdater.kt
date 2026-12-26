package com.ayushserver.studio

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

data class ProjectCheckResult(
    val branch: String,
    val localCommitSha: String,
    val remoteCommitSha: String,
    val commitMessage: String,
    val commitDate: String,
    val changedRuntimeFiles: List<String>,
    val removedRuntimeFiles: List<String>,
    val diffMode: Boolean,
    val updateAvailable: Boolean
)

data class ProjectSyncResult(
    val updatedCommitSha: String,
    val filesUpdated: Int,
    val filesRemoved: Int,
    val bytesDownloaded: Long,
    val dependenciesChanged: Boolean,
    val usedDiffSync: Boolean
)

object ProjectCodeUpdater {

    private const val BRANCH = "main"
    private const val MAX_DIFF_FILES = 80

    private val RUNTIME_FILES = setOf(
        "server.js",
        "pdf-routes.js",
        "wake-lock.js",
        "package.json",
        "package-lock.json",
        "database/database.js",
        "docs/openapi.yaml"
    )

    private val RUNTIME_DIRS = listOf(
        "app-ui/",
        "public/",
        "services/",
        "utils/",
        "database/migrations/"
    )

    fun isRuntimeProjectPath(relPath: String): Boolean {
        val clean = relPath.trimStart('/')
        if (clean.isBlank()) return false
        if (clean.contains("..") || clean.startsWith("android/") || clean.startsWith("node_modules/")) return false
        if (clean.endsWith(".db") || clean.endsWith(".db-wal") || clean.endsWith(".db-shm")) return false
        if (clean in RUNTIME_FILES) return true
        return RUNTIME_DIRS.any { clean.startsWith(it) }
    }

    fun getLocalCommitSha(context: Context): String {
        val serverDir = File(context.filesDir, "server")
        val stamp = File(serverDir, ".project_commit_sha")
        if (stamp.exists()) {
            val v = stamp.readText().trim()
            if (v.isNotBlank()) return v
        }
        val prefSha = ServerPreferences(context).projectCommitSha
        if (prefSha.isNotBlank()) return prefSha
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
                changedRuntimeFiles = listOf("All project runtime files (~1.2 MB)"),
                removedRuntimeFiles = emptyList(),
                diffMode = false,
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
                removedRuntimeFiles = emptyList(),
                diffMode = true,
                updateAvailable = false
            )
        }

        val changedRuntime = mutableListOf<String>()
        val removedRuntime = mutableListOf<String>()
        var compareWorked = false
        var totalCompareFiles = 0

        try {
            val cmp = JSONObject(httpGet("https://api.github.com/repos/$repo/compare/$localSha...$BRANCH"))
            val status = cmp.optString("status", "")
            val filesArr = cmp.optJSONArray("files")
            if (filesArr != null && (status == "ahead" || status == "identical")) {
                compareWorked = true
                totalCompareFiles = filesArr.length()
                for (i in 0 until filesArr.length()) {
                    val f = filesArr.getJSONObject(i)
                    val fname = f.optString("filename", "")
                    val fStatus = f.optString("status", "")
                    if (fStatus == "removed") {
                        if (isRuntimeProjectPath(fname)) {
                            removedRuntime.add(fname)
                        }
                    } else {
                        if (isRuntimeProjectPath(fname)) {
                            changedRuntime.add(fname)
                        }
                        if (fStatus == "renamed") {
                            val prev = f.optString("previous_filename", "")
                            if (prev.isNotBlank() && isRuntimeProjectPath(prev) && prev != fname) {
                                removedRuntime.add(prev)
                            }
                        }
                    }
                }
            }
        } catch (_: Exception) {
        }

        val cleanChanged = changedRuntime.distinct()
        val cleanRemoved = removedRuntime.distinct().filterNot { it in cleanChanged }
        val canUseDiff = compareWorked && totalCompareFiles < 250 && (cleanChanged.size + cleanRemoved.size) <= MAX_DIFF_FILES
        val hasUpdate = if (compareWorked) (cleanChanged.isNotEmpty() || cleanRemoved.isNotEmpty()) else true

        ProjectCheckResult(
            branch = BRANCH,
            localCommitSha = localSha,
            remoteCommitSha = remoteSha,
            commitMessage = message,
            commitDate = date,
            changedRuntimeFiles = cleanChanged,
            removedRuntimeFiles = cleanRemoved,
            diffMode = canUseDiff,
            updateAvailable = hasUpdate
        )
    }

    suspend fun syncFromMainBranch(
        context: Context,
        checkResult: ProjectCheckResult,
        onProgress: (String, Int) -> Unit
    ): ProjectSyncResult = withContext(Dispatchers.IO) {
        val repo = ServerPreferences(context).githubRepo
        val targetSha = checkResult.remoteCommitSha

        // Ensure APK's own bundle extraction has already run cleanly BEFORE layering synced code
        // so future Start Server calls never overwrite synced runtime files.
        onProgress("Preparing local runtime baseline...", 5)
        val prepared = BackendExtractor.prepare(context)
        val serverDir = prepared.serverDir

        val useDiff = checkResult.diffMode &&
            (checkResult.changedRuntimeFiles.isNotEmpty() || checkResult.removedRuntimeFiles.isNotEmpty())

        val stagingDir = File(context.filesDir, "server_sync_staging_${System.currentTimeMillis()}")
        val rollbackDir = File(context.filesDir, "server_sync_rollback_${System.currentTimeMillis()}")
        stagingDir.mkdirs()

        var bytesDownloaded = 0L
        var filesUpdated = 0
        var filesToDownload: List<String> = emptyList()
        val filesToDelete = mutableListOf<String>()

        try {
            filesToDownload = if (useDiff) {
                filesToDelete.addAll(checkResult.removedRuntimeFiles.filter { isRuntimeProjectPath(it) })
                checkResult.changedRuntimeFiles.filter { isRuntimeProjectPath(it) }
            } else {
                onProgress("Fetching lightweight runtime file list from $BRANCH...", 15)
                fetchRuntimePathsFromTree(repo, targetSha)
            }

            if (!useDiff && filesToDownload.isEmpty()) {
                throw IllegalStateException("GitHub tree did not return valid AyushServer runtime files.")
            }

            val totalCount = filesToDownload.size.coerceAtLeast(1)
            for ((idx, relPath) in filesToDownload.withIndex()) {
                val pct = 20 + (((idx + 1) * 50) / totalCount)
                onProgress("Downloading ${relPath.substringAfterLast('/')} (${idx + 1}/$totalCount)...", pct)
                val dest = safeResolve(stagingDir, relPath)
                dest.parentFile?.mkdirs()
                bytesDownloaded += downloadRawFile(repo, targetSha, relPath, dest)
                filesUpdated++
            }

            val stagedPkg = File(stagingDir, "package.json")
            val depsChanged = if (stagedPkg.exists()) {
                dependenciesChanged(File(serverDir, "package.json"), stagedPkg)
            } else {
                false
            }

            onProgress("Verifying JavaScript syntax...", 78)
            verifyJsSyntax(context, serverDir, stagingDir)

            onProgress("Applying update (preserving DB & node_modules)...", 90)
            applyStagedFiles(stagingDir, serverDir, rollbackDir, filesToDownload, filesToDelete, fullRuntimeReplace = !useDiff)

            File(serverDir, ".project_commit_sha").writeText(targetSha)
            File(serverDir, ".project_sync_active").writeText("main:${targetSha.take(7)}")
            ServerPreferences(context).projectCommitSha = targetSha

            if (rollbackDir.exists()) rollbackDir.deleteRecursively()
            onProgress("Project synced to ${targetSha.take(7)}!", 100)

            ProjectSyncResult(
                updatedCommitSha = targetSha,
                filesUpdated = filesUpdated,
                filesRemoved = filesToDelete.size,
                bytesDownloaded = bytesDownloaded,
                dependenciesChanged = depsChanged,
                usedDiffSync = useDiff
            )
        } catch (e: Exception) {
            if (rollbackDir.exists()) {
                try {
                    restoreRollback(rollbackDir, serverDir, filesToDownload + filesToDelete)
                } catch (_: Exception) {
                }
                rollbackDir.deleteRecursively()
            }
            throw e
        } finally {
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

    private fun fetchRuntimePathsFromTree(repo: String, targetSha: String): List<String> {
        val treeJson = JSONObject(httpGet("https://api.github.com/repos/$repo/git/trees/$targetSha?recursive=1"))
        val treeArr = treeJson.optJSONArray("tree") ?: return emptyList()
        val paths = mutableListOf<String>()
        for (i in 0 until treeArr.length()) {
            val item = treeArr.getJSONObject(i)
            if (item.optString("type") == "blob") {
                val path = item.optString("path", "")
                if (isRuntimeProjectPath(path)) {
                    paths.add(path)
                }
            }
        }
        return paths
    }

    private fun downloadRawFile(repo: String, commitSha: String, relPath: String, outFile: File): Long {
        val encodedPath = relPath.split("/").joinToString("/") { segment ->
            URLEncoder.encode(segment, "UTF-8").replace("+", "%20")
        }
        val rawUrl = "https://raw.githubusercontent.com/$repo/$commitSha/$encodedPath"
        val conn = (URL(rawUrl).openConnection() as HttpURLConnection).apply {
            connectTimeout = 10_000
            readTimeout = 20_000
            instanceFollowRedirects = true
            setRequestProperty("User-Agent", "AyushServer-ProjectSync/${BuildConfig.VERSION_NAME}")
        }
        var total = 0L
        try {
            val code = conn.responseCode
            if (code !in 200..299) {
                throw IllegalStateException("Download HTTP $code for $relPath")
            }
            val buf = ByteArray(16 * 1024)
            conn.inputStream.use { inp ->
                FileOutputStream(outFile).use { out ->
                    while (true) {
                        val r = inp.read(buf)
                        if (r == -1) break
                        out.write(buf, 0, r)
                        total += r
                    }
                }
            }
        } finally {
            conn.disconnect()
        }
        return total
    }

    private fun safeResolve(root: File, relPath: String): File {
        val clean = relPath.trimStart('/')
        val out = File(root, clean)
        val canonicalRoot = root.canonicalPath
        val canonicalOut = out.canonicalPath
        if (!canonicalOut.startsWith(canonicalRoot + File.separator)) {
            throw SecurityException("Blocked unsafe path: $relPath")
        }
        return out
    }

    private fun verifyJsSyntax(context: Context, serverDir: File, stagingDir: File) {
        // Validate any staged JSON schemas (e.g. app-ui/studio-ui.json) before applying
        val jsonFiles = stagingDir.walkTopDown()
            .filter { it.isFile && it.extension.equals("json", ignoreCase = true) }
            .toList()
        for (jf in jsonFiles) {
            try {
                val text = jf.readText().trim()
                if (text.startsWith("[")) {
                    org.json.JSONArray(text)
                } else {
                    JSONObject(text)
                }
            } catch (e: Exception) {
                throw IllegalStateException("Invalid JSON in ${jf.name}: ${e.message}")
            }
        }

        val usrNode = File(TermuxAptUpdater.getUsrDir(context), "bin/node")
        val nativeDir = File(context.applicationInfo.nativeLibraryDir)
        val nodeBin = if (usrNode.exists() && usrNode.canExecute()) usrNode else File(nativeDir, "libayush_node.so")
        if (!nodeBin.exists()) return

        val usrLib = File(TermuxAptUpdater.getUsrDir(context), "lib")
        val ldPath = if (usrLib.exists()) "${usrLib.absolutePath}:${nativeDir.absolutePath}" else nativeDir.absolutePath

        val jsFiles = stagingDir.walkTopDown()
            .filter { it.isFile && it.extension.equals("js", ignoreCase = true) }
            .toList()

        val openSslConf = listOf(
            File(TermuxAptUpdater.getUsrDir(context), "etc/tls/openssl.cnf"),
            File(context.filesDir, "native_share/ssl/openssl.cnf")
        ).firstOrNull { it.exists() }
        val emptyOsslDir = File(context.cacheDir, "ossl_empty").apply { mkdirs() }

        for (target in jsFiles) {
            val pb = ProcessBuilder(nodeBin.absolutePath, "-c", target.absolutePath)
            pb.directory(serverDir)
            pb.redirectErrorStream(true)
            val env = pb.environment()
            env["LD_LIBRARY_PATH"] = ldPath
            env["HOME"] = context.filesDir.absolutePath
            env["TMPDIR"] = context.cacheDir.absolutePath
            if (openSslConf != null) env["OPENSSL_CONF"] = openSslConf.absolutePath
            env["OPENSSL_MODULES"] = emptyOsslDir.absolutePath
            env["OPENSSL_ENGINES"] = emptyOsslDir.absolutePath
            val proc = pb.start()
            val out = StringBuilder()
            val readerThread = Thread {
                try {
                    proc.inputStream.bufferedReader().use { r ->
                        val text = r.readText()
                        if (text.isNotEmpty()) out.append(text.take(600))
                    }
                } catch (_: Exception) {
                }
            }.apply { start() }
            val finished = proc.waitFor(20, java.util.concurrent.TimeUnit.SECONDS)
            if (!finished) {
                proc.destroyForcibly()
                readerThread.join(500)
                throw IllegalStateException("Syntax check timed out for ${target.name}")
            }
            readerThread.join(1000)
            if (proc.exitValue() != 0) {
                throw IllegalStateException("Syntax check failed for ${target.name}: ${out.toString().take(300)}")
            }
        }
    }

    private fun applyStagedFiles(
        stagingDir: File,
        serverDir: File,
        rollbackDir: File,
        updatedPaths: List<String>,
        removedPaths: List<String>,
        fullRuntimeReplace: Boolean
    ) {
        rollbackDir.mkdirs()

        // 1. Back up affected files cleanly
        for (relPath in (updatedPaths + removedPaths).distinct()) {
            val cur = safeResolve(serverDir, relPath)
            if (cur.exists() && cur.isFile) {
                val bk = safeResolve(rollbackDir, relPath)
                bk.parentFile?.mkdirs()
                cur.copyTo(bk, overwrite = true)
            }
        }

        // 2. If full tree sync, remove stale files in RUNTIME_DIRS not present in target tree
        if (fullRuntimeReplace) {
            val expectedSet = updatedPaths.toSet()
            for (dirRel in RUNTIME_DIRS) {
                val cleanDir = dirRel.trimEnd('/')
                val curDir = File(serverDir, cleanDir)
                if (curDir.exists()) {
                    curDir.walkBottomUp().forEach { f ->
                        if (f.isFile) {
                            val rel = f.relativeTo(serverDir).path.replace(File.separatorChar, '/')
                            if (rel !in expectedSet) {
                                val bk = safeResolve(rollbackDir, rel)
                                bk.parentFile?.mkdirs()
                                f.copyTo(bk, overwrite = true)
                                f.delete()
                            }
                        }
                    }
                }
            }
        }

        // 3. Apply staged files and explicit deletions
        for (relPath in updatedPaths) {
            val staged = safeResolve(stagingDir, relPath)
            if (staged.exists() && staged.isFile) {
                val dest = safeResolve(serverDir, relPath)
                dest.parentFile?.mkdirs()
                staged.copyTo(dest, overwrite = true)
            }
        }

        for (relPath in removedPaths) {
            val target = safeResolve(serverDir, relPath)
            if (target.exists() && target.isFile) {
                target.delete()
            }
        }
    }

    private fun restoreRollback(rollbackDir: File, serverDir: File, touchedPaths: List<String>) {
        // Delete newly added files that didn't exist before
        for (relPath in touchedPaths) {
            val bk = safeResolve(rollbackDir, relPath)
            val dest = safeResolve(serverDir, relPath)
            if (!bk.exists() && dest.exists()) {
                dest.delete()
            }
        }
        rollbackDir.walkTopDown().filter { it.isFile }.forEach { bk ->
            val rel = bk.relativeTo(rollbackDir).path.replace(File.separatorChar, '/')
            val dest = safeResolve(serverDir, rel)
            dest.parentFile?.mkdirs()
            bk.copyTo(dest, overwrite = true)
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
}
