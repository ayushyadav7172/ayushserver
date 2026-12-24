package com.ayushserver.studio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class StudioUiSchemaTest {

    @Test
    fun `parses bundled studio-ui json completely`() {
        val candidates = listOf(
            File("../app-ui/studio-ui.json"),
            File("../../app-ui/studio-ui.json"),
            File("app-ui/studio-ui.json")
        )
        val file = candidates.firstOrNull { it.exists() }
            ?: throw IllegalStateException("Could not locate app-ui/studio-ui.json from ${File(".").absolutePath}")

        val schema = StudioUiRepository.parseSchema(file.readText(), "Test")
        assertTrue(schema.uiVersion.startsWith("1.8.2"))
        assertEquals(2, schema.schemaVersion)
        assertEquals(5, schema.navigation.size)
        assertEquals(6, schema.home.blocks.size)
        assertEquals(6, schema.dashboard.blocks.size)
        assertTrue(schema.mediaStudio.quickPresets.isNotEmpty())
        assertTrue(schema.mediaStudio.operations.size >= 5)
        val audioOp = schema.mediaStudio.operations.firstOrNull { it.id == "audio" }
        assertTrue(audioOp != null && audioOp.enabledByDefault)
        val audioKeys = audioOp?.fields?.map { it.key }.orEmpty()
        assertTrue(audioKeys.containsAll(listOf("codec", "qualityPreset", "bitrate", "sampleRate", "channels", "volume")))
        assertEquals(8, schema.pdfStudio.tools.size)
        assertEquals(5, schema.imageStudio.tools.size)
    }

    @Test
    fun `project code updater recognizes app-ui dynamic schema path`() {
        assertTrue(ProjectCodeUpdater.isRuntimeProjectPath("app-ui/studio-ui.json"))
        assertTrue(ProjectCodeUpdater.isRuntimeProjectPath("server.js"))
        assertFalse(ProjectCodeUpdater.isRuntimeProjectPath("android/app/build.gradle.kts"))
    }
}
