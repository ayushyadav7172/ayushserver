package com.ayushserver.studio

import android.content.Context
import android.net.Uri
import android.util.LruCache
import com.phlox.server.handlers.RequestHandler
import com.phlox.server.handlers.router.Router
import com.phlox.server.handlers.router.middleware.Middleware
import com.phlox.server.platform.MimeTypeMap
import com.phlox.server.request.Request
import com.phlox.server.request.RequestContext
import com.phlox.server.responses.Response
import com.phlox.server.responses.StandardResponses
import com.phlox.server.utils.HTTPUtils
import com.phlox.server.utils.docfile.DocumentFile
import com.phlox.server.utils.docfile.RawDocumentFile
import com.phlox.simpleserver.SHTTPSApp
import com.phlox.simpleserver.SHTTPSConfig
import com.phlox.simpleserver.auth.AuthManager
import com.phlox.simpleserver.auth.User
import com.phlox.simpleserver.handlers.files.StaticFileRequestHandler
import com.phlox.simpleserver.utils.DocumentFileUtils
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FileInputStream
import java.io.FilterInputStream
import java.io.InputStream
import java.net.InetAddress
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import kotlin.math.roundToInt

data class ShttpsVideoMeta(
    val codec: String,
    val width: Int,
    val height: Int,
    val fps: String,
    val pixFmt: String,
    val is10Bit: Boolean
)

data class ShttpsAudioTrackMeta(
    val streamIndex: Int,
    val audioIndex: Int,
    val language: String,
    val title: String,
    val codec: String,
    val channels: Int,
    val channelLayout: String,
    val sampleRate: String,
    val isDefault: Boolean
)

data class ShttpsSubtitleTrackMeta(
    val streamIndex: Int,
    val subIndex: Int,
    val language: String,
    val title: String,
    val codec: String,
    val isTextBased: Boolean,
    val isDefault: Boolean
)

data class ShttpsProbeSummary(
    val durationSec: Double,
    val formatName: String,
    val video: ShttpsVideoMeta?,
    val audioTracks: List<ShttpsAudioTrackMeta>,
    val subtitleTracks: List<ShttpsSubtitleTrackMeta>,
    val attachedPictures: Int
)

object ShttpsMediaRouter {

    private val internalRawToken: String = ByteArray(24).also { SecureRandom().nextBytes(it) }
        .joinToString("") { "%02x".format(it) }

    private val activeStreams = ConcurrentHashMap<String, Process>()
    private val probeCache = object : LruCache<String, JSONObject>(32) {}
    private val probePermits = java.util.concurrent.Semaphore(2, true)
    private const val SUB_LIMIT = 4 * 1024 * 1024
    private val subtitleCache = object : LruCache<String, ByteArray>(8 * 1024 * 1024) {
        override fun sizeOf(key: String, value: ByteArray) = value.size.coerceAtLeast(1024)
    }
    private val workers = java.util.concurrent.Semaphore(2, true)
    private val readers = java.util.concurrent.Semaphore(2, true)
    private val launchLock = Any()

    private fun readLimited(input: InputStream, limit: Int): ByteArray {
        val result = java.io.ByteArrayOutputStream()
        val buffer = ByteArray(16384)
        while (true) {
            val n = input.read(buffer)
            if (n < 0) return result.toByteArray()
            require(result.size() + n <= limit) { "Media metadata or subtitle too large" }
            result.write(buffer, 0, n)
        }
    }

    // Drain stdout concurrently so a blocked read cannot bypass the process timeout.
    private fun capture(pb: ProcessBuilder, seconds: Long, limit: Int): ByteArray {
        check(readers.tryAcquire(2, TimeUnit.SECONDS)) { "Media inspection busy" }
        try {
            pb.redirectError(ProcessBuilder.Redirect.to(File("/dev/null")))
            val proc = pb.start()
            val task = java.util.concurrent.FutureTask<ByteArray> {
                proc.inputStream.use { readLimited(it,limit) }
            }
            try {
                Thread(task, "media-output").start()
                val bytes = task.get(seconds,TimeUnit.SECONDS)
                check(proc.waitFor(2,TimeUnit.SECONDS) && proc.exitValue()==0) { "Media inspection failed" }
                return bytes
            } finally {
                destroyProcessQuietly(proc)
                task.cancel(true)
            }
        } finally { readers.release() }
    }

    private fun hardwareTiers(video: ShttpsVideoMeta?): JSONArray {
        val list = JSONArray()
        if (video == null || android.os.Build.VERSION.SDK_INT < 29 || video.width <= 0 || video.height <= 0) return list
        return runCatching {
            val encoders = android.media.MediaCodecList(android.media.MediaCodecList.REGULAR_CODECS).codecInfos
                .filter { it.isEncoder && it.isHardwareAccelerated && it.supportedTypes.contains("video/avc") }
            for (h in listOf(360,480,720,1080)) {
                val height = minOf(h, video.height) / 2 * 2
                val width = (video.width.toDouble() * height / video.height / 2).roundToInt() * 2
                if (encoders.any { it.getCapabilitiesForType("video/avc").videoCapabilities?.isSizeSupported(width,height) == true })
                    list.put("${h}p")
            }
            list
        }.getOrDefault(JSONArray())
    }

    private val textSubtitleCodecs = setOf(
        "subrip", "srt", "ass", "ssa", "webvtt", "vtt", "mov_text", "text", "ttml", "sami", "microdvd", "mpl2"
    )
    private val subtitleExtensions = setOf("srt", "vtt", "ass", "ssa")

    fun clearMediaCache(context: Context) {
        probeCache.evictAll()
        subtitleCache.evictAll()
        PersistentProbeCache.clear(context)
    }

    fun stopAllStreams() {
        val entries = activeStreams.entries.toList()
        activeStreams.clear()
        for ((_, proc) in entries) {
            destroyProcessQuietly(proc)
        }
    }

    fun mount(
        context: Context,
        router: Router,
        authMiddlewares: List<Middleware>
    ) {
        val appCtx = context.applicationContext
        val shttps = SHTTPSApp.getInstance()
        val config = shttps.config

        val playerHandler = RequestHandler { _, request ->
            servePlayerAsset(appCtx, request)
        }
        router.addRouteByPathPrefix("/shttps-static-public/player", playerHandler, authMiddlewares)
        router.addRoute("/shttps-player", setOf(Request.METHOD_GET, Request.METHOD_HEAD), playerHandler, authMiddlewares)

        router.addRoute("/api/shttps-media/probe", setOf(Request.METHOD_GET), RequestHandler { ctx, req ->
            handleProbe(appCtx, config, shttps.authManager, ctx, req)
        }, authMiddlewares)

        router.addRoute("/api/shttps-media/stream", setOf(Request.METHOD_GET, Request.METHOD_HEAD), RequestHandler { ctx, req ->
            handleStream(appCtx, config, shttps.authManager, ctx, req)
        }, authMiddlewares)

        router.addRoute("/api/shttps-media/subtitle", setOf(Request.METHOD_GET), RequestHandler { ctx, req ->
            handleSubtitle(appCtx, config, shttps.authManager, ctx, req)
        }, authMiddlewares)

        router.addRoute("/api/shttps-media/internal-raw", setOf(Request.METHOD_GET, Request.METHOD_HEAD), RequestHandler { ctx, req ->
            handleInternalRaw(config, ctx, req)
        })
    }

    private fun resolveUserAndFile(
        config: SHTTPSConfig,
        authManager: AuthManager?,
        context: RequestContext,
        rawPath: String?
    ): Triple<User?, DocumentFile?, Response?> {
        val user = if (config.getAuthMode() == SHTTPSConfig.AuthMode.NONE || authManager == null) {
            null
        } else {
            authManager.getAuthenticatedUser(context)
        }
        if (config.getAuthMode() != SHTTPSConfig.AuthMode.NONE && user == null) {
            return Triple(null, null, StandardResponses.FORBIDDEN())
        }
        val cleanPath = (rawPath ?: "").trim().let {
            if (it.isEmpty()) return Triple(user, null, StandardResponses.BAD_REQUEST("Missing path"))
            if (it.startsWith("/")) it else "/$it"
        }
        if (cleanPath.split("/").any { it == ".." }) {
            return Triple(user, null, StandardResponses.FORBIDDEN("Invalid path"))
        }
        if (config.getAuthMode() != SHTTPSConfig.AuthMode.NONE && authManager != null && user != null) {
            val allowed = try {
                authManager.getUserRightsEvaluator().checkIsFileOperationAllowed(
                    user,
                    config.isStoreUsersInDatabase(),
                    cleanPath,
                    StaticFileRequestHandler.DOWNLOAD_OPERATION,
                    null,
                    User.FileSystemRights.READ
                )
            } catch (_: Exception) {
                false
            }
            if (!allowed) return Triple(user, null, StandardResponses.FORBIDDEN())
        }

        val doc = DocumentFileUtils.findChildByPath(config.getRootDir(), cleanPath, user)
        if (doc == null || doc.isDirectory) {
            return Triple(user, null, StandardResponses.NOT_FOUND())
        }
        return Triple(user, doc, null)
    }

    private fun servePlayerAsset(context: Context, request: Request): Response {
        var rel = request.path
        rel = when {
            rel == "/shttps-player" || rel == "/shttps-player/" -> "index.html"
            rel.startsWith("/shttps-static-public/player/") -> rel.removePrefix("/shttps-static-public/player/")
            rel == "/shttps-static-public/player" -> "index.html"
            else -> "index.html"
        }.ifBlank { "index.html" }

        if (rel.contains("..")) return StandardResponses.FORBIDDEN()

        val syncedOverride = File(File(context.filesDir, "server/public/shttps-player"), rel)
        val mime = guessWebMime(rel)
        if (syncedOverride.exists() && syncedOverride.isFile) {
            return if (request.method == Request.METHOD_HEAD) {
                Response(mime, syncedOverride.length(), null)
            } else {
                val bytes = syncedOverride.readBytes()
                Response(mime, bytes.size.toLong(), ByteArrayInputStream(bytes)).apply {
                    headers.add(Response.HEADER_CACHE_CONTROL, "no-cache")
                }
            }
        }

        val assetPath = "shttps-static-public/player/$rel"
        val bytes = try {
            context.assets.open(assetPath).use { it.readBytes() }
        } catch (_: Exception) {
            return StandardResponses.NOT_FOUND()
        }
        val resp = if (request.method == Request.METHOD_HEAD) {
            Response(mime, bytes.size.toLong(), null)
        } else {
            Response(mime, bytes.size.toLong(), ByteArrayInputStream(bytes))
        }
        resp.headers.add(Response.HEADER_CACHE_CONTROL, "no-cache")
        return resp
    }

    private fun guessWebMime(name: String): String {
        val ext = name.substringAfterLast('.', "").lowercase(Locale.US)
        return when (ext) {
            "html", "htm" -> "text/html; charset=utf-8"
            "js" -> "application/javascript; charset=utf-8"
            "css" -> "text/css; charset=utf-8"
            "json" -> "application/json; charset=utf-8"
            else -> "application/octet-stream"
        }
    }

    private fun handleProbe(
        context: Context,
        config: SHTTPSConfig,
        authManager: AuthManager?,
        reqCtx: RequestContext,
        request: Request
    ): Response {
        val pathParam = request.queryParams.get("path") ?: return StandardResponses.BAD_REQUEST("Missing path")
        val normalizedPath = if (pathParam.startsWith("/")) pathParam else "/$pathParam"
        val (user, doc, err) = resolveUserAndFile(config, authManager, reqCtx, normalizedPath)
        if (err != null || doc == null) return err ?: StandardResponses.NOT_FOUND()

        val cacheKey = "${BuildConfig.VERSION_CODE}|${doc.uri}|${doc.length()}|${doc.lastModified()}|$normalizedPath"
        val extSubs = findSiblingSubtitles(config.getRootDir(), user, normalizedPath)
        val cached = probeCache.get(cacheKey) ?: if (doc.lastModified() > 0) PersistentProbeCache.get(context, cacheKey) else null
        if (cached != null) {
            if (doc.lastModified() > 0) probeCache.put(cacheKey, cached)
            val result = JSONObject(cached.toString())
            result.put("externalSubtitles", extSubs)
            return jsonResponse(200, result)
        }

        val ffprobeBin = resolveBinary(context, "bin/ffprobe", "libayush_ffprobe.so")
        val inputTarget = resolveFfmpegInputTarget(config, doc, normalizedPath, internalRawToken)
        val result = JSONObject().apply {
            put("fileName", doc.name)
            put("path", normalizedPath)
            put("sizeBytes", doc.length())
            if (doc.lastModified() > 0) put("mediaIdentity", PersistentProbeCache.digest("${doc.uri}|${doc.length()}|${doc.lastModified()}|$normalizedPath"))
            put("rawUrl", "/api/file/download?path=${urlEncode(normalizedPath)}")
            put("downloadUrl", "/api/file/download?path=${urlEncode(normalizedPath)}&download=true")
            put("externalSubtitles", extSubs)
        }

        if (ffprobeBin == null) {
            result.put("toolsAvailable", false)
            result.put("canDirectPlay", isContainerDirectPlayFallback(doc.name))
            result.put("duration", 0.0)
            result.put("audioTracks", JSONArray())
            result.put("subtitleTracks", JSONArray())
            result.put("warning", "FFprobe binary not installed yet. Install Media Tools in Update Manager or play Direct Raw.")
            return jsonResponse(200, result)
        }

        result.put("toolsAvailable", true)
        return try {
            val rawProbe = runFfprobe(context, ffprobeBin, inputTarget)
            val parsed = parseFfprobeJson(rawProbe, doc.name)
            result.put("duration", parsed.durationSec)
            result.put("format", parsed.formatName)
            result.put("attachedPictures", parsed.attachedPictures)
            result.put("canDirectPlay", isDirectPlayEligible(doc.name, parsed))
            result.put("canRemuxVideoCopy", canRemuxVideoCopy(parsed.video))
            result.put("hardwareTiers", hardwareTiers(parsed.video))

            if (parsed.video != null) {
                result.put(
                    "video",
                    JSONObject().apply {
                        put("codec", parsed.video.codec)
                        put("width", parsed.video.width)
                        put("height", parsed.video.height)
                        put("fps", parsed.video.fps)
                        put("pixFmt", parsed.video.pixFmt)
                        put("is10Bit", parsed.video.is10Bit)
                    }
                )
            }

            val aArr = JSONArray()
            for (t in parsed.audioTracks) {
                aArr.put(
                    JSONObject().apply {
                        put("streamIndex", t.streamIndex)
                        put("audioIndex", t.audioIndex)
                        put("language", t.language)
                        put("title", t.title)
                        put("codec", t.codec)
                        put("channels", t.channels)
                        put("channelLayout", t.channelLayout)
                        put("sampleRate", t.sampleRate)
                        put("isDefault", t.isDefault)
                    }
                )
            }
            result.put("audioTracks", aArr)

            val sArr = JSONArray()
            for (s in parsed.subtitleTracks) {
                sArr.put(
                    JSONObject().apply {
                        put("streamIndex", s.streamIndex)
                        put("subIndex", s.subIndex)
                        put("language", s.language)
                        put("title", s.title)
                        put("codec", s.codec)
                        put("isTextBased", s.isTextBased)
                        put("isDefault", s.isDefault)
                    }
                )
            }
            result.put("subtitleTracks", sArr)

            if (doc.lastModified() > 0) {
                val stored = JSONObject(result.toString()).apply { remove("externalSubtitles") }
                probeCache.put(cacheKey, stored)
                PersistentProbeCache.put(context, cacheKey, stored)
            }
            jsonResponse(200, result)
        } catch (e: Exception) {
            result.put("canDirectPlay", isContainerDirectPlayFallback(doc.name))
            result.put("duration", 0.0)
            result.put("audioTracks", JSONArray())
            result.put("subtitleTracks", JSONArray())
            result.put("probeError", e.message ?: "FFprobe failed")
            jsonResponse(200, result)
        }
    }

    private fun handleStream(
        context: Context,
        config: SHTTPSConfig,
        authManager: AuthManager?,
        reqCtx: RequestContext,
        request: Request
    ): Response {
        val pathParam = request.queryParams.get("path") ?: return StandardResponses.BAD_REQUEST("Missing path")
        val normalizedPath = if (pathParam.startsWith("/")) pathParam else "/$pathParam"
        val (_, doc, err) = resolveUserAndFile(config, authManager, reqCtx, normalizedPath)
        if (err != null || doc == null) return err ?: StandardResponses.NOT_FOUND()

        val quality = (request.queryParams.get("quality") ?: "auto").lowercase(Locale.US)
        if (quality == "direct") {
            return serveDirectDocument(doc, request, forceDownload = false)
        }

        val ffmpegBin = resolveBinary(context, "bin/ffmpeg", "libayush_ffmpeg.so")
            ?: return serveDirectDocument(doc, request, forceDownload = false)

        val startSec = (request.queryParams.get("start")?.toDoubleOrNull() ?: 0.0).coerceAtLeast(0.0)
        val audioIndex = request.queryParams.get("audio")?.toIntOrNull()
        val sid = request.queryParams.get("sid")?.takeIf { it.isNotBlank() } ?: java.util.UUID.randomUUID().toString()

        val cacheKey = "${BuildConfig.VERSION_CODE}|${doc.uri}|${doc.length()}|${doc.lastModified()}|$normalizedPath"
        var metaSummary: ShttpsProbeSummary? = (probeCache.get(cacheKey) ?: PersistentProbeCache.get(context, cacheKey))?.let { jsonToSummary(it) }
        if (metaSummary == null) {
            val ffprobeBin = resolveBinary(context, "bin/ffprobe", "libayush_ffprobe.so")
            if (ffprobeBin != null) {
                try {
                    val target = resolveFfmpegInputTarget(config, doc, normalizedPath, internalRawToken)
                    metaSummary = parseFfprobeJson(runFfprobe(context, ffprobeBin, target), doc.name)
                } catch (_: Exception) {
                }
            }
        }

        val isAudioOnly = (metaSummary?.video == null) && isAudioOnlyExtension(doc.name)
        if (request.method == Request.METHOD_HEAD) {
            return Response(if (isAudioOnly) "audio/mp4" else "video/mp4", 0L, null).apply {
                headers.add(Response.HEADER_CACHE_CONTROL, "no-store")
            }
        }

        if (request.queryParams.get("copyOnly") == "1" && !isAudioOnly &&
            !canRemuxVideoCopy(metaSummary?.video)) return StandardResponses.BAD_REQUEST("Video copy unavailable")

        val inputTarget = resolveFfmpegInputTarget(config, doc, normalizedPath, internalRawToken)
        val args = buildFfmpegStreamCommand(
            ffmpegPath = ffmpegBin.absolutePath,
            inputTarget = inputTarget,
            meta = metaSummary,
            audioIndex = audioIndex,
            startSec = startSec,
            quality = quality,
            isAudioOnlyFile = isAudioOnly,
            hardware = request.queryParams.get("hw") == "1" && quality in setOf("360p","480p","720p","1080p")
        )

        val pb = ProcessBuilder(args)
        applyToolEnv(context, pb.environment())
        pb.redirectErrorStream(false)
        val proc = synchronized(launchLock) {
            activeStreams.remove(sid)?.let { destroyProcessQuietly(it) }
            if (!workers.tryAcquire(1500,TimeUnit.MILLISECONDS)) {
                return jsonResponse(503,JSONObject().put("error","Both conversion slots are busy"))
            }
            try {
                pb.start().also { activeStreams[sid] = it }
            } catch(e: Exception) {
                workers.release()
                throw e
            }
        }

        // Drain stderr asynchronously so FFmpeg never blocks on stderr pipe buffer
        val stderrCollector = StringBuilder()
        Thread {
            try {
                proc.errorStream.bufferedReader().use { r ->
                    val lineBuf = CharArray(2048)
                    while (true) {
                        val n = r.read(lineBuf)
                        if (n <= 0) break
                        if (stderrCollector.length < 4096) {
                            stderrCollector.append(lineBuf, 0, minOf(n, 4096 - stderrCollector.length))
                        }
                    }
                }
                val code = proc.waitFor()
                if (code != 0 && stderrCollector.isNotBlank()) {
                    SimpleServerStateBus.appendLog("[SHTTPS-FFmpeg] exit=$code: ${stderrCollector.toString().trim().take(300)}")
                }
            } catch (_: Exception) {
                destroyProcessQuietly(proc)
            } finally {
                activeStreams.remove(sid, proc)
                workers.release()
            }
        }.start()

        val stream = ProcessPipeInputStream(proc, sid)
        return Response(stream).apply {
            setContentType(if (isAudioOnly) "audio/mp4" else "video/mp4")
            headers.add(Response.HEADER_CACHE_CONTROL, "no-store, no-cache, must-revalidate")
            headers.add(Response.HEADER_ACCEPT_RANGES, "none")
        }
    }

    private fun handleSubtitle(
        context: Context,
        config: SHTTPSConfig,
        authManager: AuthManager?,
        reqCtx: RequestContext,
        request: Request
    ): Response {
        val extPath = request.queryParams.get("extPath")?.trim()
        val rawPath = if (!extPath.isNullOrBlank()) extPath else request.queryParams.get("path")
        val normalizedPath = (rawPath ?: "").let {
            if (it.isBlank()) return StandardResponses.BAD_REQUEST("Missing path")
            if (it.startsWith("/")) it else "/$it"
        }
        val (_, doc, err) = resolveUserAndFile(config, authManager, reqCtx, normalizedPath)
        if (err != null || doc == null) return err ?: StandardResponses.NOT_FOUND()

        val subIdx = (request.queryParams.get("sub")?.toIntOrNull() ?: 0).coerceAtLeast(0)
        val isExternal = !extPath.isNullOrBlank()
        val subCacheKey = "${doc.uri}|${doc.length()}|${doc.lastModified()}|$isExternal|$subIdx"
        subtitleCache.get(subCacheKey)?.let { cachedBytes ->
            return Response("text/vtt; charset=utf-8", cachedBytes.size.toLong(), ByteArrayInputStream(cachedBytes)).apply {
                headers.add(Response.HEADER_CACHE_CONTROL, "private, max-age=3600")
            }
        }

        // If external file is already WebVTT, serve bytes directly
        if (isExternal && doc.name.lowercase(Locale.US).endsWith(".vtt")) {
            val bytes = runCatching { SHTTPSApp.getInstance().platformUtils.openInputStream(doc.uri).use { readLimited(it,SUB_LIMIT) } }.getOrNull() ?: return StandardResponses.BAD_REQUEST("VTT unavailable or over 4 MiB")
            subtitleCache.put(subCacheKey, bytes)
            return Response("text/vtt; charset=utf-8", bytes.size.toLong(), ByteArrayInputStream(bytes))
        }

        val ffmpegBin = resolveBinary(context, "bin/ffmpeg", "libayush_ffmpeg.so")
            ?: return StandardResponses.INTERNAL_SERVER_ERROR("FFmpeg required for subtitle conversion")

        val inputTarget = resolveFfmpegInputTarget(config, doc, normalizedPath, internalRawToken)
        val cmd = mutableListOf(ffmpegBin.absolutePath, "-hide_banner", "-loglevel", "error")
        if (inputTarget.startsWith("http://")) {
            cmd.addAll(listOf("-seekable", "1"))
        }
        cmd.addAll(listOf("-i", inputTarget))
        if (!isExternal) {
            cmd.addAll(listOf("-map", "0:s:$subIdx"))
        } else {
            cmd.addAll(listOf("-map", "0:0"))
        }
        cmd.addAll(listOf("-c:s", "webvtt", "-f", "webvtt", "pipe:1"))

        val pb = ProcessBuilder(cmd)
        applyToolEnv(context, pb.environment())
        pb.redirectErrorStream(false)
        val vttBytes = runCatching { capture(pb,20,SUB_LIMIT) }.getOrNull()
        if (vttBytes == null || vttBytes.isEmpty()) return StandardResponses.NOT_FOUND()
        subtitleCache.put(subCacheKey, vttBytes)
        return Response("text/vtt; charset=utf-8", vttBytes.size.toLong(), ByteArrayInputStream(vttBytes)).apply {
            headers.add(Response.HEADER_CACHE_CONTROL, "private, max-age=3600")
        }
    }

    private fun handleInternalRaw(
        config: SHTTPSConfig,
        reqCtx: RequestContext,
        request: Request
    ): Response {
        val remoteIp = request.hostAddress ?: ""
        val isLoopback = try {
            InetAddress.getByName(remoteIp).isLoopbackAddress
        } catch (_: Exception) {
            false
        }
        if (!isLoopback) {
            return StandardResponses.FORBIDDEN("Loopback only")
        }
        val reqToken = request.queryParams.get("token") ?: ""
        val okToken = MessageDigest.isEqual(
            reqToken.toByteArray(StandardCharsets.UTF_8),
            internalRawToken.toByteArray(StandardCharsets.UTF_8)
        )
        if (!okToken) {
            return StandardResponses.FORBIDDEN("Invalid token")
        }
        val rawPath = request.queryParams.get("path") ?: return StandardResponses.BAD_REQUEST("Missing path")
        val cleanPath = if (rawPath.startsWith("/")) rawPath else "/$rawPath"
        if (cleanPath.split("/").any { it == ".." }) return StandardResponses.FORBIDDEN()

        val doc = DocumentFileUtils.findChildByPath(config.getRootDir(), cleanPath, null)
        if (doc == null || doc.isDirectory) return StandardResponses.NOT_FOUND()
        return serveDirectDocument(doc, request, forceDownload = false)
    }

    private fun serveDirectDocument(doc: DocumentFile, request: Request, forceDownload: Boolean): Response {
        val ext = doc.name?.substringAfterLast('.', "")?.lowercase(Locale.US)?.takeIf { it.isNotBlank() }
            ?: MimeTypeMap.getInstance().getFileExtensionFromUrl(doc.uri)
        val type = doc.type
            ?: ext?.let { MimeTypeMap.getInstance().getMimeTypeFromExtension(it) }
            ?: "application/octet-stream"

        return StaticFileRequestHandler.makeFileResponse(doc, type, request).apply {
            if (forceDownload && !request.queryParams.containsKey("download")) {
                headers.add(Response.HEADER_CONTENT_DISPOSITION, "attachment")
            }
        }
    }

    private fun findSiblingSubtitles(root: DocumentFile, user: User?, mediaPath: String): JSONArray {
        val arr = JSONArray()
        val lastSlash = mediaPath.lastIndexOf('/')
        val parentPath = if (lastSlash <= 0) "/" else mediaPath.substring(0, lastSlash)
        val fileName = mediaPath.substring(lastSlash + 1)
        val baseName = fileName.substringBeforeLast('.', fileName).lowercase(Locale.US)
        val parentDoc = DocumentFileUtils.findChildByPath(root, parentPath, user) ?: return arr
        if (!parentDoc.isDirectory) return arr
        val prefix = if (parentPath.endsWith("/")) parentPath else "$parentPath/"

        for (child in parentDoc.listFiles()) {
            if (child.isDirectory) continue
            val name = child.name ?: continue
            val ext = name.substringAfterLast('.', "").lowercase(Locale.US)
            if (ext !in subtitleExtensions) continue
            val subBase = name.substringBeforeLast('.', "").lowercase(Locale.US)
            if (subBase == baseName || subBase.startsWith("$baseName.")) {
                val langTag = if (subBase.length > baseName.length + 1) {
                    subBase.removePrefix("$baseName.").uppercase(Locale.US)
                } else {
                    "EXTERNAL"
                }
                arr.put(
                    JSONObject().apply {
                        put("name", name)
                        put("extPath", "$prefix$name")
                        put("language", langTag)
                        put("codec", ext.uppercase(Locale.US))
                    }
                )
            }
        }
        return arr
    }

    private fun resolveFfmpegInputTarget(
        config: SHTTPSConfig,
        doc: DocumentFile,
        normalizedPath: String,
        token: String
    ): String {
        val rawFile = RawDocumentFile.getFile(doc)
        if (rawFile != null && rawFile.exists() && rawFile.canRead()) {
            return rawFile.absolutePath
        }
        val uriStr = doc.uri
        if (uriStr.startsWith("file://")) {
            val f = Uri.parse(uriStr).path?.let { File(it) }
            if (f != null && f.exists() && f.canRead()) {
                return f.absolutePath
            }
        }
        val port = config.port
        return "http://127.0.0.1:$port/api/shttps-media/internal-raw?token=${urlEncode(token)}&path=${urlEncode(normalizedPath)}"
    }

    private fun resolveBinary(context: Context, usrRel: String, bundledSo: String): File? {
        val aptBin = File(TermuxAptUpdater.getUsrDir(context), usrRel)
        if (aptBin.exists() && aptBin.canExecute()) return aptBin
        val nativeBin = File(context.applicationInfo.nativeLibraryDir, bundledSo)
        return if (nativeBin.exists() && nativeBin.canExecute()) nativeBin else null
    }

    private fun applyToolEnv(context: Context, env: MutableMap<String, String>) {
        val usrDir = TermuxAptUpdater.getUsrDir(context)
        val nativeDir = File(context.applicationInfo.nativeLibraryDir)
        val usrLib = File(usrDir, "lib")
        env["LD_LIBRARY_PATH"] = if (usrLib.exists()) {
            "${usrLib.absolutePath}:${nativeDir.absolutePath}"
        } else {
            nativeDir.absolutePath
        }
        env["HOME"] = context.filesDir.absolutePath
        env["TMPDIR"] = context.cacheDir.absolutePath
        env["XDG_CACHE_HOME"] = context.cacheDir.absolutePath
        val fcCache = File(context.cacheDir, "fontconfig").apply { mkdirs() }
        env["FC_CACHEDIR"] = fcCache.absolutePath
        val fontConf = listOf(
            File(usrDir, "etc/fonts/fonts.conf"),
            File(context.filesDir, "native_share/fontconfig/fonts.conf")
        ).firstOrNull { it.exists() }
        if (fontConf != null) {
            env["FONTCONFIG_FILE"] = fontConf.absolutePath
        }
    }

    private fun runFfprobe(context: Context, ffprobeBin: File, inputTarget: String): JSONObject {
        val cmd = mutableListOf(
            ffprobeBin.absolutePath,
            "-v", "quiet",
            "-print_format", "json",
            "-show_format",
            "-show_streams"
        )
        if (inputTarget.startsWith("http://")) {
            cmd.addAll(listOf("-seekable", "1"))
        }
        cmd.add(inputTarget)

        if (!probePermits.tryAcquire()) throw IllegalStateException("Media metadata workers are busy")
        try {
            val pb = ProcessBuilder(cmd)
            applyToolEnv(context, pb.environment())
            return JSONObject(String(capture(pb,15,2 * 1024 * 1024),Charsets.UTF_8))
        } finally {
            probePermits.release()
        }
    }

    private fun jsonToSummary(obj: JSONObject): ShttpsProbeSummary {
        val vObj = obj.optJSONObject("video")
        val vMeta = if (vObj != null) {
            ShttpsVideoMeta(
                codec = vObj.optString("codec", ""),
                width = vObj.optInt("width", 0),
                height = vObj.optInt("height", 0),
                fps = vObj.optString("fps", ""),
                pixFmt = vObj.optString("pixFmt", ""),
                is10Bit = vObj.optBoolean("is10Bit", false)
            )
        } else null

        val aList = mutableListOf<ShttpsAudioTrackMeta>()
        val aArr = obj.optJSONArray("audioTracks")
        if (aArr != null) {
            for (i in 0 until aArr.length()) {
                val a = aArr.optJSONObject(i) ?: continue
                aList.add(
                    ShttpsAudioTrackMeta(
                        streamIndex = a.optInt("streamIndex", i),
                        audioIndex = a.optInt("audioIndex", i),
                        language = a.optString("language", "und"),
                        title = a.optString("title", ""),
                        codec = a.optString("codec", ""),
                        channels = a.optInt("channels", 2),
                        channelLayout = a.optString("channelLayout", ""),
                        sampleRate = a.optString("sampleRate", ""),
                        isDefault = a.optBoolean("isDefault", i == 0)
                    )
                )
            }
        }
        return ShttpsProbeSummary(
            durationSec = obj.optDouble("duration", 0.0),
            formatName = obj.optString("format", ""),
            video = vMeta,
            audioTracks = aList,
            subtitleTracks = emptyList(),
            attachedPictures = obj.optInt("attachedPictures", 0)
        )
    }

    private fun destroyProcessQuietly(proc: Process) {
        try {
            proc.destroy()
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
                if (proc.isAlive) proc.destroyForcibly()
            } else {
                proc.destroy()
            }
        } catch (_: Exception) {
        }
    }

    private fun urlEncode(v: String): String =
        URLEncoder.encode(v, "UTF-8").replace("+", "%20")

    private fun jsonResponse(code: Int, json: JSONObject): Response {
        val bytes = json.toString().toByteArray(StandardCharsets.UTF_8)
        return Response("application/json; charset=utf-8", bytes.size.toLong(), ByteArrayInputStream(bytes)).apply {
            this.code = code
            phrase = if (code == 200) "OK" else "Error"
            headers.add(Response.HEADER_CACHE_CONTROL, "no-store")
        }
    }

    private class ProcessPipeInputStream(
        private val proc: Process,
        private val sid: String?
    ) : FilterInputStream(BufferedInputStream(proc.inputStream, 32 * 1024)) {
        @Volatile
        private var closed = false

        override fun close() {
            if (closed) return
            closed = true
            try {
                super.close()
            } catch (_: Exception) {
            }
            if (sid != null) {
                activeStreams.remove(sid, proc)
            }
            destroyProcessQuietly(proc)
        }
    }

    private val browserDirectVideoExts = setOf("mp4", "m4v", "webm")
        private val browserDirectAudioExts = setOf("mp3", "m4a", "wav", "ogg", "opus", "aac", "flac")
        private val audioOnlyExts = setOf("mp3", "m4a", "wav", "ogg", "opus", "aac", "flac", "wma", "ac3", "dts", "alac", "mka")

        fun isAudioOnlyExtension(fileName: String): Boolean =
            fileName.substringAfterLast('.', "").lowercase(Locale.US) in audioOnlyExts

        fun isContainerDirectPlayFallback(fileName: String): Boolean {
            val ext = fileName.substringAfterLast('.', "").lowercase(Locale.US)
            return ext in browserDirectVideoExts || ext in browserDirectAudioExts
        }

        fun canRemuxVideoCopy(video: ShttpsVideoMeta?): Boolean {
            if (video == null) return false
            val c = video.codec.lowercase(Locale.US)
            return c == "h264" && !video.is10Bit
        }

        fun isDirectPlayEligible(fileName: String, summary: ShttpsProbeSummary): Boolean {
            val ext = fileName.substringAfterLast('.', "").lowercase(Locale.US)
            if (summary.video == null) {
                if (ext !in setOf("mp3", "wav", "ogg", "opus", "m4a", "aac", "flac")) return false
                val a0 = summary.audioTracks.firstOrNull() ?: return true
                val ac = a0.codec.lowercase(Locale.US)
                return ac in setOf("mp3", "aac", "opus", "vorbis", "flac", "pcm_s16le", "pcm_u8") && a0.channels <= 2
            }
            if (ext !in browserDirectVideoExts) return false
            val vCodec = summary.video.codec.lowercase(Locale.US)
            val vOk = if (ext == "webm") {
                vCodec in setOf("vp8", "vp9", "av1")
            } else {
                vCodec == "h264" && !summary.video.is10Bit
            }
            if (!vOk) return false
            if (summary.audioTracks.size > 1) return false
            val a0 = summary.audioTracks.firstOrNull() ?: return true
            val ac = a0.codec.lowercase(Locale.US)
            return if (ext == "webm") {
                ac in setOf("opus", "vorbis") && a0.channels <= 2
            } else {
                ac in setOf("aac", "mp3") && a0.channels <= 2
            }
        }

        fun parseFfprobeJson(raw: JSONObject, fileName: String = ""): ShttpsProbeSummary {
            val fmt = raw.optJSONObject("format")
            val duration = fmt?.optString("duration")?.toDoubleOrNull() ?: 0.0
            val fmtName = fmt?.optString("format_name", "")?.substringBefore(",") ?: ""
            val streams = raw.optJSONArray("streams") ?: JSONArray()

            var video: ShttpsVideoMeta? = null
            val audioList = mutableListOf<ShttpsAudioTrackMeta>()
            val subList = mutableListOf<ShttpsSubtitleTrackMeta>()
            var attachedPics = 0
            var audioSeq = 0
            var subSeq = 0

            for (i in 0 until streams.length()) {
                val st = streams.optJSONObject(i) ?: continue
                val type = st.optString("codec_type", "")
                val disp = st.optJSONObject("disposition")
                val attached = disp?.optInt("attached_pic", 0) == 1
                val isDef = disp?.optInt("default", 0) == 1
                val tags = st.optJSONObject("tags")
                val lang = tags?.optString("language", "")?.ifBlank { "und" } ?: "und"
                val title = tags?.optString("title", "")?.trim() ?: ""

                when (type) {
                    "video" -> {
                        if (attached) {
                            attachedPics++
                        } else if (video == null) {
                            val pixFmt = st.optString("pix_fmt", "")
                            val is10 = pixFmt.contains("10") || pixFmt.contains("12") ||
                                st.optString("profile", "").contains("10", ignoreCase = true)
                            val rFps = st.optString("avg_frame_rate", st.optString("r_frame_rate", ""))
                            val fpsVal = parseFps(rFps)
                            video = ShttpsVideoMeta(
                                codec = st.optString("codec_name", ""),
                                width = st.optInt("width", 0),
                                height = st.optInt("height", 0),
                                fps = fpsVal,
                                pixFmt = pixFmt,
                                is10Bit = is10
                            )
                        }
                    }
                    "audio" -> {
                        audioList.add(
                            ShttpsAudioTrackMeta(
                                streamIndex = st.optInt("index", i),
                                audioIndex = audioSeq++,
                                language = lang,
                                title = title,
                                codec = st.optString("codec_name", ""),
                                channels = st.optInt("channels", 2),
                                channelLayout = st.optString("channel_layout", ""),
                                sampleRate = st.optString("sample_rate", ""),
                                isDefault = isDef
                            )
                        )
                    }
                    "subtitle" -> {
                        val subCodec = st.optString("codec_name", "").lowercase(Locale.US)
                        val isText = subCodec in setOf(
                            "subrip", "srt", "ass", "ssa", "webvtt", "vtt",
                            "mov_text", "text", "ttml", "sami", "microdvd", "mpl2"
                        )
                        subList.add(
                            ShttpsSubtitleTrackMeta(
                                streamIndex = st.optInt("index", i),
                                subIndex = subSeq++,
                                language = lang,
                                title = title,
                                codec = subCodec,
                                isTextBased = isText,
                                isDefault = isDef
                            )
                        )
                    }
                }
            }

            return ShttpsProbeSummary(
                durationSec = duration,
                formatName = fmtName,
                video = video,
                audioTracks = audioList,
                subtitleTracks = subList,
                attachedPictures = attachedPics
            )
        }

        private fun parseFps(raw: String): String {
            if (raw.isBlank() || raw == "0/0") return ""
            val parts = raw.split("/")
            if (parts.size == 2) {
                val n = parts[0].toDoubleOrNull() ?: return raw
                val d = parts[1].toDoubleOrNull() ?: return raw
                if (d > 0.0) {
                    val v = n / d
                    return if (kotlin.math.abs(v - v.roundToInt()) < 0.02) {
                        v.roundToInt().toString()
                    } else {
                        String.format(Locale.US, "%.2f", v)
                    }
                }
            }
            return raw
        }

        fun buildFfmpegStreamCommand(
            ffmpegPath: String,
            inputTarget: String,
            meta: ShttpsProbeSummary?,
            audioIndex: Int?,
            startSec: Double,
            quality: String,
            isAudioOnlyFile: Boolean,
            hardware: Boolean = false
        ): List<String> {
            val cmd = mutableListOf(ffmpegPath, "-hide_banner", "-loglevel", "error")
            if (inputTarget.startsWith("http://")) {
                cmd.addAll(listOf("-seekable", "1"))
            }
            if (startSec > 0.05) {
                cmd.addAll(listOf("-ss", String.format(Locale.US, "%.3f", startSec)))
            }
            cmd.addAll(listOf("-i", inputTarget))

            val hasVideo = !isAudioOnlyFile && (meta == null || meta.video != null)
            val audioTracks = meta?.audioTracks ?: emptyList()
            val selectedAudio = when {
                audioIndex != null && audioIndex < 0 -> -1
                audioIndex != null && audioTracks.isNotEmpty() -> audioIndex.coerceIn(0, audioTracks.size - 1)
                audioTracks.isNotEmpty() -> {
                    val def = audioTracks.indexOfFirst { it.isDefault }
                    if (def >= 0) def else 0
                }
                audioIndex != null && audioIndex >= 0 -> audioIndex
                else -> 0
            }
            val mapAudio = selectedAudio >= 0 && (meta == null || audioTracks.isNotEmpty())

            if (hasVideo) {
                cmd.addAll(listOf("-map", "0:V:0?"))
            } else {
                cmd.add("-vn")
            }

            if (mapAudio) {
                cmd.addAll(listOf("-map", "0:a:$selectedAudio?"))
            } else {
                cmd.add("-an")
            }

            if (hasVideo) {
                val forceHeight = when (quality) {
                    "1080p" -> 1080
                    "720p" -> 720
                    "480p" -> 480
                    "360p" -> 360
                    else -> 0
                }
                val canCopyVideo = forceHeight == 0 &&
                    quality in setOf("auto", "remux", "original") &&
                    (meta?.video != null && canRemuxVideoCopy(meta.video))

                if (canCopyVideo) {
                    cmd.addAll(listOf("-c:v", "copy"))
                } else {
                    val srcH = meta?.video?.height ?: 0
                    val vf = if (forceHeight > 0 && (srcH == 0 || srcH > forceHeight)) {
                        "scale=-2:$forceHeight"
                    } else {
                        "scale=trunc(iw/2)*2:trunc(ih/2)*2"
                    }
                    if (hardware) {
                    val bitrate = when (forceHeight) { 360 -> "900k"; 480 -> "1500k"; 720 -> "3000k"; else -> "5500k" }
                    cmd.addAll(listOf("-c:v","h264_mediacodec","-ndk_codec","1","-b:v",bitrate,
                        "-pix_fmt","nv12","-vf",vf,"-g","60"))
                } else {
                    cmd.addAll(listOf("-c:v","libx264","-preset","ultrafast","-tune","zerolatency",
                        "-threads","2","-crf","23","-pix_fmt","yuv420p","-vf",vf))
                }
                }
            }

            if (mapAudio) {
                cmd.addAll(
                    listOf(
                        "-c:a", "aac",
                        "-profile:a", "aac_low",
                        "-ac", "2",
                        "-ar", "48000",
                        "-b:a", "192k"
                    )
                )
            }

            cmd.addAll(
                listOf(
                    "-sn",
                    "-avoid_negative_ts", "make_zero",
                    "-f", "mp4",
                    "-movflags", "frag_keyframe+empty_moov+default_base_moof",
                    "pipe:1"
                )
            )
            return cmd
        }
}
