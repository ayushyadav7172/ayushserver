package com.ayushserver.studio

import android.content.Context
import android.system.Os
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.apache.commons.compress.archivers.ar.ArArchiveInputStream
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorInputStream
import org.apache.commons.compress.compressors.gzip.GzipCompressorInputStream
import org.json.JSONObject
import org.tukaani.xz.XZInputStream
import java.io.BufferedInputStream
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.zip.GZIPInputStream

data class AptPackageMeta(
    val name: String,
    val version: String,
    val depends: List<String>,
    val filename: String,
    val sha256: String,
    val sizeBytes: Long
)

data class ToolUpdateStatus(
    val packageName: String,
    val displayName: String,
    val installedVersion: String,
    val latestVersion: String,
    val source: String,
    val updateAvailable: Boolean
)

data class TermuxRepoCheckResult(
    val mirrorUrl: String,
    val tools: List<ToolUpdateStatus>,
    val anyUpdateAvailable: Boolean,
    val indexPackagesCount: Int
)

object TermuxAptUpdater {

    val DEFAULT_MIRRORS = listOf(
        "https://packages-cf.termux.dev/apt/termux-main",
        "https://packages.termux.dev/apt/termux-main",
        "https://mirror.fcix.net/termux/termux-main"
    )

    val MANAGED_TOOLS = listOf(
        "nodejs-lts" to "Node.js",
        "ffmpeg" to "FFmpeg + FFprobe",
        "qpdf" to "qpdf",
        "ghostscript" to "Ghostscript",
        "poppler" to "Poppler (pdftoppm/pdfinfo)"
    )

    private val BUNDLED_BASE_VERSIONS = mapOf(
        "nodejs-lts" to "24.22.3",
        "ffmpeg" to "9.1",
        "qpdf" to "12.4.2",
        "ghostscript" to "10.08.0",
        "poppler" to "26.11.0"
    )

    fun getUsrDir(context: Context): File = File(context.filesDir, "usr")

    fun getInstalledStateFile(context: Context): File = File(getUsrDir(context), ".apt_installed.json")

    private fun binRelForPackage(pkg: String): String = when (pkg) {
        "nodejs-lts" -> "bin/node"
        "ffmpeg" -> "bin/ffmpeg"
        "qpdf" -> "bin/qpdf"
        "ghostscript" -> "bin/gs"
        "poppler" -> "bin/pdftoppm"
        else -> ""
    }

    private fun bundledSoForPackage(pkg: String): String = when (pkg) {
        "nodejs-lts" -> "libayush_node.so"
        "ffmpeg" -> "libayush_ffmpeg.so"
        "qpdf" -> "libayush_qpdf.so"
        "ghostscript" -> "libayush_gs.so"
        "poppler" -> "libayush_pdftoppm.so"
        else -> ""
    }

    fun isToolInstalled(context: Context, pkg: String): Boolean {
        val binRel = binRelForPackage(pkg)
        if (binRel.isNotEmpty()) {
            val aptBin = File(getUsrDir(context), binRel)
            if (aptBin.exists() && aptBin.canExecute()) return true
        }
        val bundledSo = bundledSoForPackage(pkg)
        if (bundledSo.isNotEmpty()) {
            val nativeBin = File(context.applicationInfo.nativeLibraryDir, bundledSo)
            if (nativeBin.exists() && nativeBin.canExecute()) return true
        }
        return false
    }

    fun getInstalledVersions(context: Context): Map<String, Pair<String, String>> {
        val usrDir = getUsrDir(context)
        val nativeDir = File(context.applicationInfo.nativeLibraryDir)
        val stateFile = getInstalledStateFile(context)
        val saved = if (stateFile.exists()) {
            try {
                JSONObject(stateFile.readText())
            } catch (_: Exception) {
                JSONObject()
            }
        } else {
            JSONObject()
        }

        val result = mutableMapOf<String, Pair<String, String>>()
        for ((pkg, _) in MANAGED_TOOLS) {
            val binRel = binRelForPackage(pkg)
            val aptInstalled = binRel.isNotEmpty() && File(usrDir, binRel).let { it.exists() && it.canExecute() }
            val bundledSo = bundledSoForPackage(pkg)
            val bundledInstalled = bundledSo.isNotEmpty() && File(nativeDir, bundledSo).let { it.exists() && it.canExecute() }
            val savedVer = saved.optString(pkg, "")
            when {
                aptInstalled && savedVer.isNotBlank() -> result[pkg] = savedVer to "Termux APT"
                aptInstalled -> result[pkg] = (BUNDLED_BASE_VERSIONS[pkg] ?: "installed") to "Termux APT"
                bundledInstalled -> result[pkg] = (BUNDLED_BASE_VERSIONS[pkg] ?: "1.0.0") to "Bundled APK"
                else -> result[pkg] = "Not installed" to "Not installed"
            }
        }
        return result
    }

    suspend fun checkTermuxRepo(context: Context): TermuxRepoCheckResult = withContext(Dispatchers.IO) {
        val (mirror, index) = fetchPackagesIndex()
        val installed = getInstalledVersions(context)

        val statuses = MANAGED_TOOLS.map { (pkg, label) ->
            val (curVer, source) = installed[pkg] ?: ("Not installed" to "Not installed")
            val remote = index[pkg]
            val remoteVer = remote?.version ?: curVer
            val hasUpdate = if (source == "Not installed") {
                remote != null
            } else {
                remote != null && compareDebVersions(remoteVer, curVer) > 0
            }
            ToolUpdateStatus(
                packageName = pkg,
                displayName = label,
                installedVersion = curVer,
                latestVersion = remoteVer,
                source = source,
                updateAvailable = hasUpdate
            )
        }

        TermuxRepoCheckResult(
            mirrorUrl = mirror,
            tools = statuses,
            anyUpdateAvailable = statuses.any { it.updateAvailable },
            indexPackagesCount = index.size
        )
    }

    suspend fun updateToolsFromTermuxRepo(
        context: Context,
        targetPackages: List<String>,
        onProgress: (String, Int) -> Unit
    ): Map<String, String> = withContext(Dispatchers.IO) {
        if (targetPackages.isEmpty()) return@withContext emptyMap()

        onProgress("Fetching Termux APT package index...", 5)
        val (mirror, index) = fetchPackagesIndex()

        val resolved = resolveDependencyClosure(targetPackages, index)
        if (resolved.isEmpty()) {
            throw IllegalStateException("No matching packages found in Termux APT index.")
        }

        val usrDir = getUsrDir(context)
        val stagingDir = File(context.filesDir, "usr_staging_${System.currentTimeMillis()}")
        val backupDir = File(context.filesDir, "usr_backup_${System.currentTimeMillis()}")
        val cacheDir = File(context.cacheDir, "apt_debs").apply { mkdirs() }

        try {
            if (usrDir.exists()) {
                copyDirectoryPreservingSymlinks(usrDir, stagingDir)
            } else {
                stagingDir.mkdirs()
                File(stagingDir, "bin").mkdirs()
                File(stagingDir, "lib").mkdirs()
            }

            val total = resolved.size
            resolved.forEachIndexed { idx, pkg ->
                val pct = 10 + ((idx * 70) / total)
                onProgress("Downloading ${pkg.name} ${pkg.version} (${idx + 1}/$total)...", pct)
                val debFile = downloadAndVerifyDeb(mirror, pkg, cacheDir)
                onProgress("Extracting ${pkg.name}...", pct + 2)
                extractDebToUsr(debFile, stagingDir)
            }

            onProgress("Verifying updated binaries...", 85)
            smokeTestStagedTools(stagingDir, targetPackages, context)

            onProgress("Activating updated tools...", 95)
            val stateJson = loadPackageState(File(stagingDir, ".apt_installed.json"))
            val updatedMap = mutableMapOf<String, String>()
            for (pkg in resolved) {
                stateJson.put(pkg.name, pkg.version)
                if (targetPackages.contains(pkg.name)) {
                    updatedMap[pkg.name] = pkg.version
                }
            }
            File(stagingDir, ".apt_installed.json").writeText(stateJson.toString(2))

            if (usrDir.exists()) {
                if (!usrDir.renameTo(backupDir)) {
                    throw IllegalStateException("Could not move existing usr directory for rollback")
                }
            }
            if (!stagingDir.renameTo(usrDir)) {
                if (backupDir.exists()) backupDir.renameTo(usrDir)
                throw IllegalStateException("Failed to activate updated tools directory")
            }
            if (backupDir.exists()) backupDir.deleteRecursively()

            onProgress("Native tools updated from Termux APT!", 100)
            updatedMap
        } catch (e: Exception) {
            if (!usrDir.exists() && backupDir.exists()) {
                backupDir.renameTo(usrDir)
            }
            stagingDir.deleteRecursively()
            throw e
        } finally {
            cacheDir.deleteRecursively()
        }
    }

    private fun fetchPackagesIndex(): Pair<String, Map<String, AptPackageMeta>> {
        var lastError: Exception? = null
        for (mirror in DEFAULT_MIRRORS) {
            try {
                val map = HashMap<String, AptPackageMeta>(4096)
                for (archPath in listOf("binary-aarch64/Packages.gz", "binary-all/Packages.gz")) {
                    val url = "$mirror/dists/stable/main/$archPath"
                    val conn = (URL(url).openConnection() as HttpURLConnection).apply {
                        connectTimeout = 10_000
                        readTimeout = 20_000
                        instanceFollowRedirects = true
                        setRequestProperty("User-Agent", "AyushServer-AptClient/${BuildConfig.VERSION_NAME}")
                    }
                    val code = conn.responseCode
                    if (code !in 200..299) {
                        conn.disconnect()
                        if (archPath.contains("binary-all")) continue
                        throw IllegalStateException("HTTP $code from $url")
                    }
                    val text = GZIPInputStream(BufferedInputStream(conn.inputStream, 64 * 1024))
                        .bufferedReader(Charsets.UTF_8)
                        .use { it.readText() }
                    conn.disconnect()
                    parsePackagesText(text, map)
                }
                if (map.isNotEmpty()) {
                    return mirror to map
                }
            } catch (e: Exception) {
                lastError = e
            }
        }
        throw IllegalStateException("Unable to reach Termux APT repository: ${lastError?.message}")
    }

    internal fun parsePackagesText(raw: String, out: MutableMap<String, AptPackageMeta>) {
        var pkg = ""
        var ver = ""
        var depsRaw = ""
        var filename = ""
        var sha256 = ""
        var sizeBytes = 0L

        fun flush() {
            if (pkg.isNotBlank() && ver.isNotBlank() && filename.isNotBlank() && sha256.isNotBlank()) {
                val deps = depsRaw.split(",")
                    .mapNotNull { token ->
                        val alt = token.split("|").firstOrNull()?.trim() ?: return@mapNotNull null
                        val cleanName = alt.substringBefore("(").substringBefore(":").trim()
                        cleanName.takeIf { it.isNotEmpty() }
                    }
                val existing = out[pkg]
                if (existing == null || compareDebVersions(ver, existing.version) > 0) {
                    out[pkg] = AptPackageMeta(pkg, ver, deps, filename, sha256.lowercase(), sizeBytes)
                }
            }
            pkg = ""
            ver = ""
            depsRaw = ""
            filename = ""
            sha256 = ""
            sizeBytes = 0L
        }

        for (line in raw.lineSequence()) {
            if (line.isBlank()) {
                flush()
                continue
            }
            when {
                line.startsWith("Package: ") -> pkg = line.removePrefix("Package: ").trim()
                line.startsWith("Version: ") -> ver = line.removePrefix("Version: ").trim()
                line.startsWith("Depends: ") -> depsRaw = line.removePrefix("Depends: ").trim()
                line.startsWith("Filename: ") -> filename = line.removePrefix("Filename: ").trim()
                line.startsWith("SHA256: ") -> sha256 = line.removePrefix("SHA256: ").trim()
                line.startsWith("Size: ") -> sizeBytes = line.removePrefix("Size: ").trim().toLongOrNull() ?: 0L
            }
        }
        flush()
    }

    private fun resolveDependencyClosure(
        roots: List<String>,
        index: Map<String, AptPackageMeta>
    ): List<AptPackageMeta> {
        val seen = LinkedHashMap<String, AptPackageMeta>()
        val queue = ArrayDeque(roots)
        while (queue.isNotEmpty()) {
            val name = queue.removeFirst()
            if (seen.containsKey(name)) continue
            val meta = index[name] ?: continue
            seen[name] = meta
            for (dep in meta.depends) {
                if (!seen.containsKey(dep) && index.containsKey(dep)) {
                    queue.addLast(dep)
                }
            }
        }
        return seen.values.toList()
    }

    private fun downloadAndVerifyDeb(mirror: String, pkg: AptPackageMeta, cacheDir: File): File {
        val debFile = File(cacheDir, "${pkg.name}_${pkg.version.replace(':', '_')}.deb")
        if (debFile.exists()) debFile.delete()

        val url = "$mirror/${pkg.filename}"
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 15_000
            readTimeout = 45_000
            instanceFollowRedirects = true
            setRequestProperty("User-Agent", "AyushServer-AptClient/${BuildConfig.VERSION_NAME}")
        }
        if (conn.responseCode !in 200..299) {
            val code = conn.responseCode
            conn.disconnect()
            throw IllegalStateException("Failed downloading ${pkg.name}: HTTP $code")
        }

        val digest = MessageDigest.getInstance("SHA-256")
        conn.inputStream.use { inp ->
            FileOutputStream(debFile).use { out ->
                val buf = ByteArray(32 * 1024)
                while (true) {
                    val read = inp.read(buf)
                    if (read == -1) break
                    out.write(buf, 0, read)
                    digest.update(buf, 0, read)
                }
            }
        }
        conn.disconnect()

        val actualSha = digest.digest().joinToString("") { "%02x".format(it) }
        if (!actualSha.equals(pkg.sha256, ignoreCase = true)) {
            debFile.delete()
            throw SecurityException("SHA-256 mismatch for ${pkg.name}: expected ${pkg.sha256}, got $actualSha")
        }
        return debFile
    }

    private fun extractDebToUsr(debFile: File, usrDir: File) {
        val canonicalUsr = usrDir.canonicalPath
        FileInputStream(debFile).use { fis ->
            ArArchiveInputStream(BufferedInputStream(fis, 64 * 1024)).use { ar ->
                var arEntry = ar.nextEntry
                while (arEntry != null) {
                    val name = arEntry.name
                    if (name.startsWith("data.tar")) {
                        val decompressed: InputStream = when {
                            name.endsWith(".xz") -> XZInputStream(ar)
                            name.endsWith(".gz") -> GzipCompressorInputStream(ar)
                            name.endsWith(".bz2") -> BZip2CompressorInputStream(ar)
                            else -> ar
                        }
                        extractDataTar(decompressed, usrDir, canonicalUsr)
                        break
                    }
                    arEntry = ar.nextEntry
                }
            }
        }
    }

    private fun extractDataTar(stream: InputStream, usrDir: File, canonicalUsr: String) {
        val prefixes = listOf(
            "./data/data/com.termux/files/usr/",
            "data/data/com.termux/files/usr/"
        )
        TarArchiveInputStream(BufferedInputStream(stream, 64 * 1024)).use { tar ->
            var entry = tar.nextEntry
            val buf = ByteArray(32 * 1024)
            while (entry != null) {
                var relPath: String? = null
                for (prefix in prefixes) {
                    if (entry.name.startsWith(prefix)) {
                        relPath = entry.name.removePrefix(prefix)
                        break
                    }
                }
                if (!relPath.isNullOrBlank()) {
                    val dest = File(usrDir, relPath)
                    val canonicalDest = dest.canonicalPath
                    if (!canonicalDest.startsWith(canonicalUsr + File.separator) && canonicalDest != canonicalUsr) {
                        throw SecurityException("Blocked unsafe deb tar path: ${entry.name}")
                    }
                    when {
                        entry.isDirectory -> dest.mkdirs()
                        entry.isSymbolicLink -> {
                            dest.parentFile?.mkdirs()
                            if (dest.exists() || isSymlink(dest)) dest.delete()
                            val targetUsr = File(usrDir.parentFile, "usr")
                            val linkTarget = if (entry.linkName.startsWith("/data/data/com.termux/files/usr/")) {
                                File(targetUsr, entry.linkName.removePrefix("/data/data/com.termux/files/usr/")).absolutePath
                            } else {
                                entry.linkName
                            }
                            Os.symlink(linkTarget, dest.absolutePath)
                        }
                        entry.isFile -> {
                            dest.parentFile?.mkdirs()
                            if (dest.exists() || isSymlink(dest)) dest.delete()
                            FileOutputStream(dest).use { out ->
                                while (true) {
                                    val read = tar.read(buf)
                                    if (read == -1) break
                                    out.write(buf, 0, read)
                                }
                            }
                            if ((entry.mode and 0b001_000_000) != 0 || relPath.startsWith("bin/") || relPath.contains(".so")) {
                                dest.setExecutable(true, false)
                            }
                        }
                    }
                }
                entry = tar.nextEntry
            }
        }
    }

    private fun smokeTestStagedTools(stagingDir: File, targetPackages: List<String>, context: Context) {
        val nativeDir = File(context.applicationInfo.nativeLibraryDir)
        val ldPath = "${File(stagingDir, "lib").absolutePath}:${nativeDir.absolutePath}"
        val checks = listOf(
            "nodejs-lts" to Pair("bin/node", "-v"),
            "ffmpeg" to Pair("bin/ffmpeg", "-version"),
            "qpdf" to Pair("bin/qpdf", "--version"),
            "ghostscript" to Pair("bin/gs", "--version"),
            "poppler" to Pair("bin/pdftoppm", "-v")
        )
        for ((pkg, cmdPair) in checks) {
            if (!targetPackages.contains(pkg)) continue
            val binFile = File(stagingDir, cmdPair.first)
            if (!binFile.exists() || !binFile.canExecute()) {
                throw IllegalStateException("Updated binary missing or non-executable: ${cmdPair.first}")
            }
            val pb = ProcessBuilder(binFile.absolutePath, cmdPair.second)
            pb.redirectErrorStream(true)
            val env = pb.environment()
            val emptyOsslDir = File(context.cacheDir, "ossl_empty").apply { mkdirs() }
            env["LD_LIBRARY_PATH"] = ldPath
            env["HOME"] = context.filesDir.absolutePath
            env["SHELL"] = "/system/bin/sh"
            env["TMPDIR"] = context.cacheDir.absolutePath
            env["SQLITE_TMPDIR"] = context.cacheDir.absolutePath
            env["XDG_CACHE_HOME"] = context.cacheDir.absolutePath
            val osslConf = listOf(
                File(stagingDir, "etc/tls/openssl.cnf"),
                File(context.filesDir, "native_share/ssl/openssl.cnf")
            ).firstOrNull { it.exists() }
            if (osslConf != null) env["OPENSSL_CONF"] = osslConf.absolutePath
            env["OPENSSL_MODULES"] = File(stagingDir, "lib/ossl-modules").takeIf { it.exists() }?.absolutePath ?: emptyOsslDir.absolutePath
            env["OPENSSL_ENGINES"] = File(stagingDir, "lib/engines-3").takeIf { it.exists() }?.absolutePath ?: emptyOsslDir.absolutePath
            val fontConf = listOf(
                File(stagingDir, "etc/fonts/fonts.conf"),
                File(context.filesDir, "native_share/fontconfig/fonts.conf")
            ).firstOrNull { it.exists() }
            if (fontConf != null) env["FONTCONFIG_FILE"] = fontConf.absolutePath
            val gsShare = File(stagingDir, "share/ghostscript")
            if (gsShare.exists()) {
                val gsSub = gsShare.listFiles()?.firstOrNull { it.isDirectory }
                if (gsSub != null) {
                    env["GS_LIB"] = "${gsSub.absolutePath}/lib:${gsSub.absolutePath}/Resource/Init:${gsSub.absolutePath}/Resource/Font:${gsSub.absolutePath}/iccprofiles"
                }
            }
            val proc = pb.start()
            val out = proc.inputStream.bufferedReader().readText()
            val code = proc.waitFor()
            if (code != 0) {
                throw IllegalStateException("Smoke test failed for $pkg (exit $code): ${out.take(300)}")
            }
        }
    }

    private fun copyDirectoryPreservingSymlinks(src: File, dst: File) {
        dst.mkdirs()
        val children = src.listFiles() ?: return
        for (child in children) {
            val target = File(dst, child.name)
            if (isSymlink(child)) {
                val linkTarget = Os.readlink(child.absolutePath)
                Os.symlink(linkTarget, target.absolutePath)
            } else if (child.isDirectory) {
                copyDirectoryPreservingSymlinks(child, target)
            } else {
                child.copyTo(target, overwrite = true)
                if (child.canExecute()) target.setExecutable(true, false)
            }
        }
    }

    private fun isSymlink(file: File): Boolean {
        return try {
            val st = Os.lstat(file.absolutePath)
            (st.st_mode and 0xF000) == 0xA000 // S_IFLNK
        } catch (_: Exception) {
            false
        }
    }

    private fun loadPackageState(file: File): JSONObject {
        return if (file.exists()) {
            try {
                JSONObject(file.readText())
            } catch (_: Exception) {
                JSONObject()
            }
        } else {
            JSONObject()
        }
    }

    /**
     * Compares Debian/Termux package version strings (handling optional epoch and -revision).
     */
    fun compareDebVersions(a: String, b: String): Int {
        val (epochA, restA) = splitEpoch(a)
        val (epochB, restB) = splitEpoch(b)
        if (epochA != epochB) return epochA.compareTo(epochB)

        val (upA, revA) = splitRevision(restA)
        val (upB, revB) = splitRevision(restB)
        val upCmp = compareDebSegment(upA, upB)
        if (upCmp != 0) return upCmp
        return compareDebSegment(revA, revB)
    }

    private fun splitEpoch(v: String): Pair<Int, String> {
        val idx = v.indexOf(':')
        return if (idx > 0) {
            (v.substring(0, idx).toIntOrNull() ?: 0) to v.substring(idx + 1)
        } else {
            0 to v
        }
    }

    private fun splitRevision(v: String): Pair<String, String> {
        val idx = v.lastIndexOf('-')
        return if (idx > 0) {
            v.substring(0, idx) to v.substring(idx + 1)
        } else {
            v to ""
        }
    }

    private fun compareDebSegment(a: String, b: String): Int {
        var i = 0
        var j = 0
        while (i < a.length || j < b.length) {
            while (i < a.length && !a[i].isDigit() || j < b.length && !b[j].isDigit()) {
                val ca = if (i < a.length && !a[i].isDigit()) a[i++] else '\u0000'
                val cb = if (j < b.length && !b[j].isDigit()) b[j++] else '\u0000'
                if (ca != cb) {
                    if (ca == '~') return -1
                    if (cb == '~') return 1
                    return ca.compareTo(cb)
                }
            }
            val startI = i
            while (i < a.length && a[i].isDigit()) i++
            val startJ = j
            while (j < b.length && b[j].isDigit()) j++
            val numA = a.substring(startI, i).toBigIntegerOrNull() ?: java.math.BigInteger.ZERO
            val numB = b.substring(startJ, j).toBigIntegerOrNull() ?: java.math.BigInteger.ZERO
            val cmp = numA.compareTo(numB)
            if (cmp != 0) return cmp
        }
        return 0
    }
}
