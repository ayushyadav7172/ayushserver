package com.ayushserver.studio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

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
        assertTrue(ProjectCodeUpdater.isRuntimeProjectPath("server.js"))
        assertTrue(ProjectCodeUpdater.isRuntimeProjectPath("public/media.html"))
        assertTrue(ProjectCodeUpdater.isRuntimeProjectPath("docs/openapi.yaml"))
        assertTrue(ProjectCodeUpdater.isRuntimeProjectPath("database/migrations/001_initial_schema.js"))
        assertTrue(!ProjectCodeUpdater.isRuntimeProjectPath("docs/ANDROID_BUILD_AND_TEST_REPORT.md"))
        assertTrue(!ProjectCodeUpdater.isRuntimeProjectPath("database/ayushserver.db"))
        assertTrue(!ProjectCodeUpdater.isRuntimeProjectPath("node_modules/express/index.js"))
        assertTrue(!ProjectCodeUpdater.isRuntimeProjectPath("android/app/build.gradle.kts"))
    }
}
