package com.ayushserver.studio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class UpdateManagerTest {

    @Test
    fun compareSemverHandlesNewerEqualAndPrereleaseVersions() {
        assertTrue(UpdateManager.compareSemver("v1.2.0", "1.0.0") > 0)
        assertTrue(UpdateManager.compareSemver("2.0.0", "1.9.9") > 0)
        assertEquals(0, UpdateManager.compareSemver("v1.0.0", "1.0.0"))
        assertTrue(UpdateManager.compareSemver("1.0.0", "1.0.1") < 0)
        assertTrue(UpdateManager.compareSemver("1.0.0", "1.0.0-beta") > 0)
    }

    @Test
    fun compareDebVersionsHandlesRevisionsAndEpochs() {
        assertTrue(TermuxAptUpdater.compareDebVersions("12.4.3", "12.4.2") > 0)
        assertTrue(TermuxAptUpdater.compareDebVersions("9.1-3", "9.1") > 0)
        assertTrue(TermuxAptUpdater.compareDebVersions("1:2.0", "9.9") > 0)
        assertEquals(0, TermuxAptUpdater.compareDebVersions("24.23.0", "24.23.0"))
    }

    @Test
    fun parsePackagesTextExtractsStanzasAndDependencies() {
        val sample = """
            Package: qpdf
            Version: 12.4.3
            Depends: libc++, libjpeg-turbo (>= 3.0), zlib
            Filename: pool/main/q/qpdf/qpdf_12.4.3_aarch64.deb
            Size: 915800
            SHA256: 55d4ef6435381534490ea09193b53e6c4d98fd74f86f54ed5d3897a53518ea73

        """.trimIndent()
        val map = mutableMapOf<String, AptPackageMeta>()
        TermuxAptUpdater.parsePackagesText(sample, map)
        val qpdf = map["qpdf"]!!
        assertEquals("12.4.3", qpdf.version)
        assertEquals(listOf("libc++", "libjpeg-turbo", "zlib"), qpdf.depends)
        assertEquals("pool/main/q/qpdf/qpdf_12.4.3_aarch64.deb", qpdf.filename)
    }

    @Test
    fun projectCodeUpdaterFiltersRuntimeFilesSafely() {
        assertTrue(ProjectCodeUpdater.isRuntimeProjectPath("public/shttps-player/index.html"))
        assertTrue(ProjectCodeUpdater.isRuntimeProjectPath("public/shttps-player/player.js"))
        assertTrue(ProjectCodeUpdater.isRuntimeProjectPath("public/shttps-webui/file-browser.html"))
        assertTrue(ProjectCodeUpdater.isRuntimeProjectPath("public/shttps-webui/shttps-static-public/common.css"))
        assertTrue(ProjectCodeUpdater.isRuntimeProjectPath("app-ui/studio-ui.json"))
        assertTrue(ProjectCodeUpdater.isRuntimeProjectPath("app-ui/tools-manifest.json"))
        assertTrue(!ProjectCodeUpdater.isRuntimeProjectPath("server.js"))
        assertTrue(!ProjectCodeUpdater.isRuntimeProjectPath("docs/ANDROID_BUILD_AND_TEST_REPORT.md"))
        assertTrue(!ProjectCodeUpdater.isRuntimeProjectPath("database/ayushserver.db"))
        assertTrue(!ProjectCodeUpdater.isRuntimeProjectPath("node_modules/express/index.js"))
        assertTrue(!ProjectCodeUpdater.isRuntimeProjectPath("android/app/build.gradle.kts"))
    }

    @Test
    fun parsesDynamicToolsManifestAndCustomToolAdditions() {
        val candidates = listOf(
            File("../app-ui/tools-manifest.json"),
            File("../../app-ui/tools-manifest.json"),
            File("app-ui/tools-manifest.json")
        )
        val file = candidates.firstOrNull { it.exists() }
            ?: throw IllegalStateException("Could not locate app-ui/tools-manifest.json")
        val tools = DynamicToolsCatalog.parseTools(file.readText())
        assertEquals(1, tools.size)
        assertTrue(tools.any { it.packageName == "ffmpeg" && it.required && it.binaries.size == 2 })

        val customJson = """
            {
              "schemaVersion": 1,
              "tools": [
                {
                  "packageName": "7zip",
                  "displayName": "7-Zip",
                  "required": false,
                  "includeInFullApk": true,
                  "bundledVersion": "24.09",
                  "binaries": [
                    { "name": "7z", "shortName": "7-Zip", "usrRelPath": "bin/7z", "bundledSo": "libayush_7z.so", "envVar": "AYUSHSERVER_BIN_7Z", "smokeArg": "-h" }
                  ]
                }
              ]
            }
        """.trimIndent()
        val custom = DynamicToolsCatalog.parseTools(customJson)
        assertEquals(1, custom.size)
        assertEquals("7zip", custom[0].packageName)
        assertEquals("AYUSHSERVER_BIN_7Z", custom[0].binaries[0].envVar)
    }

    @Test
    fun computePrunablePackagesDeletesExclusiveDepsAndKeepsSharedDeps() {
        val meta = org.json.JSONObject(
            """
            {
              "packages": {
                "7zip": { "version": "24.09", "userRequested": true, "depends": ["libc++", "lib7zonly"] },
                "yt-dlp": { "version": "2026.1", "userRequested": true, "depends": ["libc++", "python-yt"] },
                "libc++": { "version": "27c", "userRequested": false, "depends": [] },
                "lib7zonly": { "version": "1.0", "userRequested": false, "depends": [] },
                "python-yt": { "version": "3.12", "userRequested": false, "depends": [] }
              }
            }
            """.trimIndent()
        )
        val prunable = TermuxAptUpdater.computePrunablePackages(meta, setOf("7zip"))
        assertTrue(prunable.contains("7zip"))
        assertTrue(prunable.contains("lib7zonly"))
        assertTrue(!prunable.contains("libc++"))
        assertTrue(!prunable.contains("yt-dlp"))
        assertTrue(!prunable.contains("python-yt"))
    }

    @Test
    fun sanitizeSliderHandlesInvalidRangesAndNonDivisibleSteps() {
        val (from1, to1, step1) = DynamicFormController.sanitizeSliderBounds(1f, 10f, 4f)
        assertEquals(1f, from1)
        assertEquals(10f, to1)
        assertEquals(0f, step1)

        val (from2, to2, step2) = DynamicFormController.sanitizeSliderBounds(5f, 5f, 1f)
        assertEquals(5f, from2)
        assertEquals(6f, to2)
        assertEquals(1f, step2)

        val (from3, to3, step3) = DynamicFormController.sanitizeSliderBounds(0f, 50f, 5f)
        assertEquals(5f, step3)
        assertEquals(15f, DynamicFormController.snapSliderValue(14.2f, from3, to3, step3))
        assertEquals(50f, DynamicFormController.snapSliderValue(999f, from3, to3, step3))
    }
}
