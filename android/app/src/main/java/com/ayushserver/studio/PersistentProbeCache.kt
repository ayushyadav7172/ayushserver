package com.ayushserver.studio

import android.content.Context
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest

/** Small restart-safe cache of successful media metadata only. Never writes video data. */
internal object PersistentProbeCache {
    private const val MAX_ENTRY = 64 * 1024L
    private const val MAX_TOTAL = 2 * 1024 * 1024L
    private const val MAX_AGE = 7 * 24 * 60 * 60 * 1000L
    private const val MAX_FILES = 64
    private fun root(c: Context) = File(c.cacheDir, "media-probe-v1")
    fun digest(key: String): String = MessageDigest.getInstance("SHA-256")
        .digest(key.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
    @Synchronized fun get(c: Context, key: String): JSONObject? = runCatching {
        val f = File(root(c), digest(key) + ".json")
        if (!f.isFile || f.length() > MAX_ENTRY || System.currentTimeMillis()-f.lastModified() > MAX_AGE) {
            f.delete()
            null
        } else {
            JSONObject(f.readText()).also { f.setLastModified(System.currentTimeMillis()) }
        }
    }.getOrNull()
    @Synchronized fun put(c: Context, key: String, value: JSONObject) {
        runCatching {
            val raw = value.toString().toByteArray(Charsets.UTF_8)
            if (raw.size > MAX_ENTRY) return
            val dir = root(c).apply { mkdirs() }
            val target = File(dir, digest(key) + ".json")
            val temporary = File(dir, target.name + ".tmp")
            temporary.writeBytes(raw)
            if (!temporary.renameTo(target)) temporary.delete()
            val files = dir.listFiles()?.filter { it.isFile }?.sortedByDescending { it.lastModified() }.orEmpty()
            var bytes = 0L
            files.forEachIndexed { index, f ->
                bytes += f.length()
                if (index >= MAX_FILES || bytes > MAX_TOTAL || System.currentTimeMillis()-f.lastModified() > MAX_AGE) f.delete()
            }
        }
    }
    @Synchronized fun clear(c: Context) { root(c).deleteRecursively() }
}
