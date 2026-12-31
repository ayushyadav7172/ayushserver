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

    private val RUNTIME_FILES: Set<String> = emptySet()

    private val RUNTIME_DIRS = listOf(
        "app-ui/",
        "public/shttps-player/",
        "public/shttps-webui/"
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
        val truncatedByGitHub = totalCompareFiles >= 250
        val canUseDiff = compareWorked && !truncatedByGitHub && (cleanChanged.size + cleanRemoved.size) <= MAX_DIFF_FILES
        val hasUpdate = if (compareWorked && !truncatedByGitHub) (cleanChanged.isNotEmpty() || cleanRemoved.isNotEmpty()) else true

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

        onProgress("Preparing local sync directory...", 5)
        val serverDir = File(context.filesDir, "server").apply { mkdirs() }

        val previousUi = LiveConfig.source(context).first
        val useDiff = checkResult.diffMode &&
            (checkResult.changedRuntimeFiles.isNotEmpty() || checkResult.removedRuntimeFiles.isNotEmpty())

        val stagingDir = File(context.filesDir, "server_sync_staging_${System.currentTimeMillis()}")
        val rollbackDir = File(context.filesDir, "server_sync_rollback_${System.currentTimeMillis()}")
        stagingDir.mkdirs()

        var bytesDownloaded = 0L
        var filesUpdated = 0
        var filesToDownload: List<String> = emptyList()
        var recoveryStarted = false
        val filesToDelete = mutableListOf<String>()

        try {
            val expected = runtimeTree(repo, targetSha)
            filesToDownload = if (useDiff) {
                filesToDelete.addAll(checkResult.removedRuntimeFiles.filter { isRuntimeProjectPath(it) })
                checkResult.changedRuntimeFiles.filter { isRuntimeProjectPath(it) }
            } else {
                onProgress("Fetching lightweight runtime file list from $BRANCH...", 15)
                expected.keys.toList()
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
                val blob = java.security.MessageDigest.getInstance("SHA-1")
                blob.update("blob ${dest.length()}\u0000".toByteArray())
                dest.inputStream().buffered().use { stream ->
                    val buffer = ByteArray(16384)
                    while (true) {
                        val n = stream.read(buffer)
                        if (n < 0) break
                        blob.update(buffer,0,n)
                    }
                }
                val actual = blob.digest().joinToString("") { "%02x".format(it) }
                require(actual == expected[relPath]) { "GitHub file mismatch: $relPath" }
                filesUpdated++
            }

            val stagedPkg = File(stagingDir, "package.json")
            val depsChanged = if (stagedPkg.exists()) {
                dependenciesChanged(File(serverDir, "package.json"), stagedPkg)
            } else {
                false
            }

            onProgress("Checking UI compatibility...", 78)
            verifyJsSyntax(context, serverDir, stagingDir)

            require(LiveConfig.path in expected) { "Missing studio-ui.json" }
            fun candidate(rel:String):String {
                require(rel in expected) { "Missing UI module: $rel" }
                val downloaded=File(stagingDir,rel)
                val existing=File(serverDir,rel)
                return when {
                    downloaded.isFile -> downloaded.readText()
                    existing.isFile -> existing.readText()
                    else -> context.assets.open(rel).bufferedReader().use { it.readText() }
                }
            }
            val complete = LiveConfig.resolve(candidate(LiveConfig.path)) { candidate(it) }
            LiveConfig.validate(complete,BuildConfig.VERSION_CODE)
            onProgress("Applying verified files...", 90)
            RuntimeSyncRecovery.begin(context)
            recoveryStarted = true
            applyStagedFiles(stagingDir, serverDir, rollbackDir, filesToDownload, filesToDelete, fullRuntimeReplace = !useDiff)

            File(serverDir, ".project_commit_sha").writeText(targetSha)
            File(serverDir, ".project_sync_active").writeText("main:${targetSha.take(7)}")
            ServerPreferences(context).projectCommitSha = targetSha
            LiveConfig.synced(context,previousUi,targetSha,bytesDownloaded)
            RuntimeSyncRecovery.commit(context)
            recoveryStarted = false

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
            if (recoveryStarted) {
                try {
                    RuntimeSyncRecovery.recoverPending(context)
                } catch (recoveryError: Exception) {
                    e.addSuppressed(recoveryError)
                    // Keep the pending snapshot for startup recovery.
                }
            }
            rollbackDir.deleteRecursively()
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

    private fun runtimeTree(repo: String, targetSha: String): Map<String,String> {
        val treeJson = JSONObject(httpGet("https://api.github.com/repos/$repo/git/trees/$targetSha?recursive=1"))
        val treeArr = treeJson.optJSONArray("tree") ?: error("Missing GitHub tree")
        require(!treeJson.optBoolean("truncated")) { "Incomplete GitHub file list" }
        val paths = linkedMapOf<String,String>()
        for (i in 0 until treeArr.length()) {
            val item = treeArr.getJSONObject(i)
            if (item.optString("type") == "blob") {
                val path = item.optString("path", "")
                if (isRuntimeProjectPath(path)) {
                    paths[path] = item.getString("sha")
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
                        require(total <= if (relPath.startsWith("app-ui/")) 2_000_000L else 16_000_000L) { "Runtime asset too large: $relPath" }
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
        val _ignoredServerDir = serverDir
        if (_ignoredServerDir.path.isEmpty()) return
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
