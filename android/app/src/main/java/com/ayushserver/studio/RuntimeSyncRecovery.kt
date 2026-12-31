package com.ayushserver.studio

import android.content.Context
import org.json.JSONObject
import java.io.File

/**
 * Keep one complete pre-sync runtime snapshot. Pending snapshots are recovered
 * after an interruption. No user files, auth credentials, or native binaries are copied.
 */
internal object RuntimeSyncRecovery {
    private val dirs = listOf("app-ui", "public/shttps-player", "public/shttps-webui")
    private val stamps = listOf(".project_commit_sha", ".project_sync_active")
    private const val LIMIT = 24L * 1024 * 1024
    private fun base(c: Context) = File(c.filesDir, "runtime-recovery")
    private fun active(c: Context) = File(c.filesDir, "server").apply { mkdirs() }
    private fun pending(c: Context) = File(base(c), "pending")
    private fun last(c: Context) = File(base(c), "last")
    private fun stage(c: Context) = File(base(c), "snapshot.tmp")
    private fun checkCopy(source: File, target: File) {
        require(source.copyRecursively(target, overwrite = true)) { "Recovery copy failed: ${source.name}" }
    }
    private fun capture(c: Context, dest: File) {
        val source = active(c)
        dest.deleteRecursively()
        require(dest.mkdirs())
        var total = 0L
        for (path in dirs + stamps) {
            val f = File(source, path)
            if (!f.exists()) continue
            for (item in f.walkTopDown().filter { it.isFile }) {
                total += item.length()
                require(total <= LIMIT) { "Runtime snapshot exceeds recovery limit" }
            }
            checkCopy(f, File(dest, path))
        }
        File(dest, "snapshot.json").writeText(JSONObject()
            .put("sha", ServerPreferences(c).projectCommitSha)
            .put("ui", LiveConfig.source(c).first).toString())
    }
    private fun restore(c: Context, source: File) {
        require(File(source, "snapshot.json").isFile) { "Incomplete runtime snapshot" }
        val meta = JSONObject(File(source, "snapshot.json").readText())
        val ui = meta.getString("ui")
        LiveConfig.validate(ui, BuildConfig.VERSION_CODE)
        val target = active(c)
        for (path in dirs + stamps) {
            val f = File(target, path)
            require(!f.exists() || f.deleteRecursively()) { "Could not clear runtime path: $path" }
            val backup = File(source, path)
            if (backup.exists()) checkCopy(backup, f)
        }
        ServerPreferences(c).projectCommitSha = meta.optString("sha")
        LiveConfig.use(c, ui)
    }
    @Synchronized fun begin(c: Context) {
        require(!pending(c).exists()) { "An unfinished runtime sync requires recovery" }
        capture(c, stage(c))
        require(stage(c).renameTo(pending(c))) { "Could not initialize recovery snapshot" }
    }
    @Synchronized fun commit(c: Context) {
        val previous = File(base(c), "previous")
        previous.deleteRecursively()
        if (last(c).exists()) require(last(c).renameTo(previous))
        if (!pending(c).renameTo(last(c))) {
            if (previous.exists()) previous.renameTo(last(c))
            error("Could not finalize recovery snapshot")
        }
        previous.deleteRecursively()
    }
    @Synchronized fun recoverPending(c: Context): Boolean {
        val source = pending(c)
        if (!source.exists()) return false
        restore(c, source)
        require(source.deleteRecursively())
        return true
    }
    @Synchronized fun available(c: Context) = File(last(c), "snapshot.json").isFile
    @Synchronized fun rollback(c: Context) {
        require(available(c)) { "No previous full sync snapshot yet" }
        // Snapshot the current working runtime too, so a failed/interrupted restore is reversible.
        begin(c)
        try {
            restore(c, last(c))
            commit(c)
        } catch (e: Exception) {
            recoverPending(c)
            throw e
        }
    }
}
