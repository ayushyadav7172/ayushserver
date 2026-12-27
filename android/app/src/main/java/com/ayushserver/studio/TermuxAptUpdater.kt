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

data class InstalledNativeToolInfo(
    val packageName: String,
    val displayName: String,
    val isSystemTool: Boolean,
    val isInstalled: Boolean,
    val hasAptOverride: Boolean,
    val inManifest: Boolean,
    val installedVersion: String,
    val bundledVersion: String,
    val sourceLabel: String,
    val binaryNames: List<String>,
    val userDiskBytes: Long
)

object TermuxAptUpdater {

    val DEFAULT_MIRRORS = listOf(
        "https://packages-cf.termux.dev/apt/termux-main",
        "https://packages.termux.dev/apt/termux-main",
        "https://mirror.fcix.net/termux/termux-main"
    )

    fun getManagedTools(context: Context? = null): List<DynamicToolSpec> =
        DynamicToolsCatalog.loadTools(context)

    fun getUsrDir(context: Context): File = File(context.filesDir, "usr")

    fun getInstalledStateFile(context: Context): File = File(getUsrDir(context), ".apt_installed.json")

    fun getMetadataFile(context: Context): File = File(getUsrDir(context), ".apt_metadata.json")

    fun isBundledSystemTool(context: Context, spec: DynamicToolSpec): Boolean {
        val nativeDir = File(context.applicationInfo.nativeLibraryDir)
        return spec.binaries.any { bin ->
            bin.bundledSo.isNotBlank() &&
                File(nativeDir, bin.bundledSo).let { it.exists() && it.canExecute() }
        }
    }

    fun isBundledSystemPackage(context: Context, pkg: String): Boolean {
        val spec = getManagedTools(context).firstOrNull { it.packageName == pkg } ?: return false
        return isBundledSystemTool(context, spec)
    }

    fun getAllNativeToolsInfo(context: Context): List<InstalledNativeToolInfo> {
        val usrDir = getUsrDir(context)
        val specs = getManagedTools(context)
        val specMap = specs.associateBy { it.packageName }
        val installedState = loadPackageState(getInstalledStateFile(context))
        val metadataRoot = loadMetadataRoot(getMetadataFile(context))
        val pkgsObj = metadataRoot.optJSONObject("packages") ?: JSONObject()

        val result = mutableListOf<InstalledNativeToolInfo>()
        for (spec in specs) {
            val isSys = isBundledSystemTool(context, spec)
            val primary = spec.binaries.firstOrNull()
            val hasApt = primary != null && File(usrDir, primary.usrRelPath).let { it.exists() && it.canExecute() }
            val metaPkg = pkgsObj.optJSONObject(spec.packageName)
            val aptVer = metaPkg?.optString("version", "")?.takeIf { it.isNotBlank() }
                ?: installedState.optString(spec.packageName, "")
            val installed = isSys || hasApt
            val verLabel = when {
                hasApt && aptVer.isNotBlank() -> aptVer
                hasApt -> spec.bundledVersion.ifBlank { "installed" }
                isSys -> spec.bundledVersion.ifBlank { "1.0.0" }
                else -> "Not installed"
            }
            val srcLabel = when {
                isSys && hasApt -> "System APK + APT Update"
                isSys -> "Bundled APK (System)"
                hasApt -> "Termux APT (User)"
                else -> "Not installed"
            }
            val diskBytes = if (hasApt) computeRecordedDiskBytes(usrDir, metaPkg, spec.binaries.map { it.usrRelPath }) else 0L
            result.add(
                InstalledNativeToolInfo(
                    packageName = spec.packageName,
                    displayName = spec.displayName,
                    isSystemTool = isSys,
                    isInstalled = installed,
                    hasAptOverride = hasApt,
                    inManifest = true,
                    installedVersion = verLabel,
                    bundledVersion = spec.bundledVersion,
                    sourceLabel = srcLabel,
                    binaryNames = spec.binaries.map { it.name },
                    userDiskBytes = diskBytes
                )
            )
        }

        return result
    }

    fun isToolInstalled(context: Context, pkg: String): Boolean {
        val spec = getManagedTools(context).firstOrNull { it.packageName == pkg } ?: return false
        return spec.binaries.any { bin ->
            val aptBin = File(getUsrDir(context), bin.usrRelPath)
            val aptOk = aptBin.exists() && aptBin.canExecute()
            val bundledOk = bin.bundledSo.isNotBlank() &&
                File(context.applicationInfo.nativeLibraryDir, bin.bundledSo).let { it.exists() && it.canExecute() }
            aptOk || bundledOk
        }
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
        for (spec in getManagedTools(context)) {
            val primary = spec.binaries.firstOrNull()
            val aptInstalled = primary != null && File(usrDir, primary.usrRelPath).let { it.exists() && it.canExecute() }
            val bundledInstalled = primary != null && primary.bundledSo.isNotBlank() &&
                File(nativeDir, primary.bundledSo).let { it.exists() && it.canExecute() }
            val savedVer = saved.optString(spec.packageName, "")
            when {
                aptInstalled && savedVer.isNotBlank() -> result[spec.packageName] = savedVer to "Termux APT"
                aptInstalled -> result[spec.packageName] = spec.bundledVersion.ifBlank { "installed" } to "Termux APT"
                bundledInstalled -> result[spec.packageName] = spec.bundledVersion.ifBlank { "1.0.0" } to "Bundled APK"
                else -> result[spec.packageName] = "Not installed" to "Not installed"
            }
        }
        return result
    }

    suspend fun checkTermuxRepo(context: Context): TermuxRepoCheckResult = withContext(Dispatchers.IO) {
        val (mirror, index) = fetchPackagesIndex()
        val installed = getInstalledVersions(context)

        val statuses = getManagedTools(context).map { spec ->
            val (curVer, source) = installed[spec.packageName] ?: ("Not installed" to "Not installed")
            val remote = index[spec.packageName]
            val remoteVer = remote?.version ?: curVer
            val hasUpdate = if (source == "Not installed") {
                remote != null
            } else {
                remote != null && compareDebVersions(remoteVer, curVer) > 0
            }
            ToolUpdateStatus(
                packageName = spec.packageName,
                displayName = spec.displayName,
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
            val extractedByPkg = linkedMapOf<String, List<String>>()
            resolved.forEachIndexed { idx, pkg ->
                val pct = 10 + ((idx * 70) / total)
                onProgress("Downloading ${pkg.name} ${pkg.version} (${idx + 1}/$total)...", pct)
                val debFile = downloadAndVerifyDeb(mirror, pkg, cacheDir)
                onProgress("Extracting ${pkg.name}...", pct + 2)
                extractedByPkg[pkg.name] = extractDebToUsr(debFile, stagingDir)
            }

            onProgress("Verifying updated binaries...", 85)
            smokeTestStagedTools(stagingDir, targetPackages, context)

            onProgress("Activating updated tools...", 95)
            val stateJson = loadPackageState(File(stagingDir, ".apt_installed.json"))
            val metadataRoot = loadMetadataRoot(File(stagingDir, ".apt_metadata.json"))
            val pkgsObj = metadataRoot.optJSONObject("packages") ?: JSONObject().also { metadataRoot.put("packages", it) }

            val updatedMap = mutableMapOf<String, String>()
            for (pkg in resolved) {
                stateJson.put(pkg.name, pkg.version)
                val prevObj = pkgsObj.optJSONObject(pkg.name)
                val wasUserReq = prevObj?.optBoolean("userRequested", false) ?: false
                val isUserReq = targetPackages.contains(pkg.name) || wasUserReq
                val entryObj = JSONObject()
                entryObj.put("version", pkg.version)
                entryObj.put("userRequested", isUserReq)
                entryObj.put("depends", org.json.JSONArray(pkg.depends))
                entryObj.put("files", org.json.JSONArray(extractedByPkg[pkg.name] ?: emptyList<String>()))
                pkgsObj.put(pkg.name, entryObj)

                if (targetPackages.contains(pkg.name)) {
                    updatedMap[pkg.name] = pkg.version
                }
            }
            File(stagingDir, ".apt_installed.json").writeText(stateJson.toString(2))
            File(stagingDir, ".apt_metadata.json").writeText(metadataRoot.toString(2))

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
                    val text = try {
                        val code = conn.responseCode
                        if (code !in 200..299) {
                            if (archPath.contains("binary-all")) {
                                null
                            } else {
                                throw IllegalStateException("HTTP $code from $url")
                            }
                        } else {
                            GZIPInputStream(BufferedInputStream(conn.inputStream, 64 * 1024))
                                .bufferedReader(Charsets.UTF_8)
                                .use { it.readText() }
                        }
                    } finally {
                        conn.disconnect()
                    }
                    if (text != null) {
                        parsePackagesText(text, map)
                    }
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
        val digest = MessageDigest.getInstance("SHA-256")
        try {
            val code = conn.responseCode
            if (code !in 200..299) {
                throw IllegalStateException("Failed downloading ${pkg.name}: HTTP $code")
            }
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
        } catch (t: Throwable) {
            debFile.delete()
            throw t
        } finally {
            conn.disconnect()
        }

        val actualSha = digest.digest().joinToString("") { "%02x".format(it) }
        if (!actualSha.equals(pkg.sha256, ignoreCase = true)) {
            debFile.delete()
            throw SecurityException("SHA-256 mismatch for ${pkg.name}: expected ${pkg.sha256}, got $actualSha")
        }
        return debFile
    }

    private fun extractDebToUsr(debFile: File, usrDir: File): List<String> {
        val canonicalUsr = usrDir.canonicalPath
        val extracted = mutableListOf<String>()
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
                        extractDataTar(decompressed, usrDir, canonicalUsr, extracted)
                        break
                    }
                    arEntry = ar.nextEntry
                }
            }
        }
        return extracted
    }

    private fun extractDataTar(
        stream: InputStream,
        usrDir: File,
        canonicalUsr: String,
        extractedOut: MutableList<String>
    ) {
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
                            extractedOut.add(relPath)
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
                            extractedOut.add(relPath)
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
        val specs = getManagedTools(context)
        for (spec in specs) {
            if (!targetPackages.contains(spec.packageName)) continue
            val primary = spec.binaries.firstOrNull() ?: continue
            val binFile = File(stagingDir, primary.usrRelPath)
            if (!binFile.exists() || !binFile.canExecute()) {
                throw IllegalStateException("Updated binary missing or non-executable: ${primary.usrRelPath}")
            }
            if (primary.smokeArg.isBlank()) continue
            val pb = ProcessBuilder(binFile.absolutePath, primary.smokeArg)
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
                throw IllegalStateException("Smoke test timed out for ${spec.packageName}")
            }
            readerThread.join(1000)
            val code = proc.exitValue()
            if (code != 0) {
                throw IllegalStateException("Smoke test failed for ${spec.packageName} (exit $code): ${out.toString().take(300)}")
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

    private fun loadMetadataRoot(file: File): JSONObject {
        if (!file.exists()) return JSONObject().put("packages", JSONObject())
        return try {
            val root = JSONObject(file.readText())
            if (!root.has("packages")) root.put("packages", JSONObject())
            root
        } catch (_: Exception) {
            JSONObject().put("packages", JSONObject())
        }
    }

    private fun computeRecordedDiskBytes(
        usrDir: File,
        pkgObj: JSONObject?,
        fallbackRelPaths: List<String>
    ): Long {
        var total = 0L
        val arr = pkgObj?.optJSONArray("files")
        if (arr != null && arr.length() > 0) {
            for (i in 0 until arr.length()) {
                val rel = arr.optString(i, "")
                if (rel.isBlank()) continue
                val f = File(usrDir, rel)
                if (f.exists() && f.isFile && !isSymlink(f)) {
                    total += f.length()
                }
            }
            return total
        }
        for (rel in fallbackRelPaths) {
            val f = File(usrDir, rel)
            if (f.exists() && f.isFile && !isSymlink(f)) {
                total += f.length()
            }
        }
        return total
    }

    internal fun computePrunablePackages(metadataRoot: JSONObject, removeRoots: Set<String>): Set<String> {
        val pkgsObj = metadataRoot.optJSONObject("packages") ?: return emptySet()
        val allNames = mutableListOf<String>()
        val keys = pkgsObj.keys()
        while (keys.hasNext()) allNames.add(keys.next())

        val activeRoots = allNames.filter { name ->
            !removeRoots.contains(name) && (pkgsObj.optJSONObject(name)?.optBoolean("userRequested", false) == true)
        }
        val reachable = HashSet<String>()
        val queue = ArrayDeque(activeRoots)
        while (queue.isNotEmpty()) {
            val cur = queue.removeFirst()
            if (!reachable.add(cur)) continue
            val depsArr = pkgsObj.optJSONObject(cur)?.optJSONArray("depends") ?: continue
            for (i in 0 until depsArr.length()) {
                val d = depsArr.optString(i, "").trim()
                if (d.isNotEmpty() && pkgsObj.has(d) && !reachable.contains(d)) {
                    queue.addLast(d)
                }
            }
        }
        val prunable = linkedSetOf<String>()
        for (name in allNames) {
            if (!reachable.contains(name)) prunable.add(name)
        }
        return prunable
    }

    suspend fun uninstallTool(context: Context, packageName: String): Int = withContext(Dispatchers.IO) {
        val usrDir = getUsrDir(context)
        if (!usrDir.exists()) return@withContext 0

        val metaFile = getMetadataFile(context)
        val stateFile = getInstalledStateFile(context)
        val metadataRoot = loadMetadataRoot(metaFile)
        val pkgsObj = metadataRoot.optJSONObject("packages") ?: JSONObject()
        val stateJson = loadPackageState(stateFile)

        val prunable = computePrunablePackages(metadataRoot, setOf(packageName)).toMutableSet()
        prunable.add(packageName)

        val protectedFiles = HashSet<String>()
        val allKeys = pkgsObj.keys()
        while (allKeys.hasNext()) {
            val name = allKeys.next()
            if (prunable.contains(name)) continue
            val filesArr = pkgsObj.optJSONObject(name)?.optJSONArray("files") ?: continue
            for (i in 0 until filesArr.length()) {
                val rel = filesArr.optString(i, "")
                if (rel.isNotBlank()) protectedFiles.add(rel)
            }
        }

        val pathsToDelete = linkedSetOf<String>()
        for (pkg in prunable) {
            val filesArr = pkgsObj.optJSONObject(pkg)?.optJSONArray("files")
            if (filesArr != null) {
                for (i in 0 until filesArr.length()) {
                    val rel = filesArr.optString(i, "")
                    if (rel.isNotBlank() && !protectedFiles.contains(rel)) {
                        pathsToDelete.add(rel)
                    }
                }
            }
        }
        // Fallback if binaries were installed before file tracking was added
        getManagedTools(context).firstOrNull { it.packageName == packageName }?.binaries?.forEach { bin ->
            if (!protectedFiles.contains(bin.usrRelPath)) {
                pathsToDelete.add(bin.usrRelPath)
            }
        }

        var deletedCount = 0
        val canonicalUsr = usrDir.canonicalPath
        for (rel in pathsToDelete) {
            val f = File(usrDir, rel)
            val parent = f.parentFile
            if (f.canonicalPath.startsWith(canonicalUsr + File.separator) && (f.exists() || isSymlink(f))) {
                if (f.delete()) deletedCount++
                var dir = parent
                while (dir != null && dir.canonicalPath != canonicalUsr && dir.canonicalPath.startsWith(canonicalUsr + File.separator)) {
                    val children = dir.listFiles()
                    if (children != null && children.isEmpty()) {
                        dir.delete()
                        dir = dir.parentFile
                    } else {
                        break
                    }
                }
            }
        }

        for (pkg in prunable) {
            pkgsObj.remove(pkg)
            stateJson.remove(pkg)
        }
        metadataRoot.put("packages", pkgsObj)
        metaFile.writeText(metadataRoot.toString(2))
        stateFile.writeText(stateJson.toString(2))
        deletedCount
    }

    fun pruneUnusedToolsSync(context: Context) {
        val usrDir = getUsrDir(context)
        if (!usrDir.exists()) return
        val keepPkgs = getManagedTools(context).map { it.packageName }.toSet()
        val metaFile = getMetadataFile(context)
        val stateFile = getInstalledStateFile(context)
        val metadataRoot = loadMetadataRoot(metaFile)
        val pkgsObj = metadataRoot.optJSONObject("packages") ?: JSONObject()

        val hasFfmpegApt = keepPkgs.any { pkgsObj.has(it) } &&
            getManagedTools(context).any { spec ->
                spec.binaries.any { bin -> File(usrDir, bin.usrRelPath).let { it.exists() && it.canExecute() } }
            }
        if (!hasFfmpegApt) {
            usrDir.deleteRecursively()
            return
        }

        // Remove unused binaries/packages (node, qpdf, gs, poppler, jq, etc.) while preserving FFmpeg APT deps
        val stateJson = loadPackageState(stateFile)
        val toRemove = mutableListOf<String>()
        val keys = pkgsObj.keys()
        while (keys.hasNext()) {
            val name = keys.next()
            if (!keepPkgs.contains(name) && pkgsObj.optJSONObject(name)?.optBoolean("userRequested", false) == true) {
                toRemove.add(name)
            }
        }
        if (toRemove.isNotEmpty()) {
            val prunable = computePrunablePackages(metadataRoot, toRemove.toSet()).toMutableSet()
            prunable.addAll(toRemove)
            val protected = HashSet<String>()
            val k2 = pkgsObj.keys()
            while (k2.hasNext()) {
                val n = k2.next()
                if (prunable.contains(n)) continue
                val arr = pkgsObj.optJSONObject(n)?.optJSONArray("files") ?: continue
                for (i in 0 until arr.length()) {
                    arr.optString(i, "").takeIf { it.isNotBlank() }?.let { protected.add(it) }
                }
            }
            val canonicalUsr = usrDir.canonicalPath
            for (pkg in prunable) {
                val arr = pkgsObj.optJSONObject(pkg)?.optJSONArray("files")
                if (arr != null) {
                    for (i in 0 until arr.length()) {
                        val rel = arr.optString(i, "")
                        if (rel.isNotBlank() && !protected.contains(rel)) {
                            val f = File(usrDir, rel)
                            if (f.canonicalPath.startsWith(canonicalUsr + File.separator) && (f.exists() || isSymlink(f))) {
                                f.delete()
                            }
                        }
                    }
                }
                pkgsObj.remove(pkg)
                stateJson.remove(pkg)
            }
            metadataRoot.put("packages", pkgsObj)
            metaFile.writeText(metadataRoot.toString(2))
            stateFile.writeText(stateJson.toString(2))
        }
    }

    suspend fun pruneRemovedToolsAfterSync(context: Context): List<String> = withContext(Dispatchers.IO) {
        val usrDir = getUsrDir(context)
        if (!usrDir.exists()) return@withContext emptyList()
        val manifestPkgs = getManagedTools(context).map { it.packageName }.toSet()
        val metadataRoot = loadMetadataRoot(getMetadataFile(context))
        val pkgsObj = metadataRoot.optJSONObject("packages") ?: return@withContext emptyList()
        val toRemove = mutableListOf<String>()
        val keys = pkgsObj.keys()
        while (keys.hasNext()) {
            val pkgName = keys.next()
            val obj = pkgsObj.optJSONObject(pkgName) ?: continue
            if (!manifestPkgs.contains(pkgName) && !isBundledSystemPackage(context, pkgName) &&
                (obj.optBoolean("userRequested", false) || computePrunablePackages(metadataRoot, emptySet()).contains(pkgName))
            ) {
                toRemove.add(pkgName)
            }
        }
        val removed = mutableListOf<String>()
        for (pkg in toRemove) {
            uninstallTool(context, pkg)
            removed.add(pkg)
        }
        removed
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
