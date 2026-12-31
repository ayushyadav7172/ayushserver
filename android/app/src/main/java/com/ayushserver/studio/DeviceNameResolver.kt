package com.ayushserver.studio

import android.os.Build
import java.net.InetAddress
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

/** Reverse DNS for already-connected private clients only; no scanning or MAC collection. */
internal class DeviceNameResolver {
    private data class Answer(val name: String?, val expires: Long)
    private val cache = ConcurrentHashMap<String, Answer>()
    private val pending = ConcurrentHashMap.newKeySet<String>()
    private val workers = ThreadPoolExecutor(2,2,30,TimeUnit.SECONDS,ArrayBlockingQueue(16)).apply {
        allowCoreThreadTimeOut(true)
    }

    fun label(ip: String, hint: String): Pair<String,String> {
        if (ip == "127.0.0.1" || ip == "::1" || ip == "0:0:0:0:0:0:0:1") {
            return (Build.MODEL.takeIf { it.isNotBlank() } ?: "This device") to "This phone"
        }
        val answer = cache[ip]
        val now = android.os.SystemClock.elapsedRealtime()
        if (answer != null && answer.expires > now) {
            answer.name?.let { return it to "Network hostname" }
        } else if (pending.size < 18 && pending.add(ip)) {
            try {
                workers.execute {
                    var name: String? = null
                    try {
                        val numeric = ip.substringBefore('%')
                        if (numeric.matches(Regex("[0-9a-fA-F:.]+"))) {
                            val address = InetAddress.getByName(numeric)
                            val first = address.address.firstOrNull()?.toInt()?.and(255) ?: 0
                            if (address.isSiteLocalAddress || address.isLinkLocalAddress ||
                                (address.address.size == 16 && (first and 254) == 252)) {
                                val candidate = address.canonicalHostName.trimEnd('.')
                                if (candidate != numeric && candidate != address.hostAddress &&
                                    candidate.length in 1..120 && candidate.matches(Regex("[A-Za-z0-9_.-]+")) &&
                                    candidate.any { it.isLetter() }) name = candidate
                            }
                        }
                    } catch (_: Exception) {
                    } finally {
                        if (cache.size >= 64) cache.keys.firstOrNull()?.let { cache.remove(it) }
                        cache[ip] = Answer(name, android.os.SystemClock.elapsedRealtime() + 5*60_000L)
                        pending.remove(ip)
                    }
                }
            } catch (_: RuntimeException) { pending.remove(ip) }
        }
        return if (hint.isNotBlank()) hint to "Browser-reported type/model"
        else "Unknown device" to "Network name not available"
    }

    fun close() { workers.shutdownNow(); pending.clear(); cache.clear() }
}
