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
        assertTrue(schema.uiVersion.startsWith("1.9."))
        assertEquals("#087669", schema.theme.switchOnColor)
        assertEquals("#687888", schema.theme.switchOffColor)
        assertEquals(2, schema.schemaVersion)
        assertEquals(3, schema.navigation.size)
        assertEquals(listOf("home", "logs", "dashboard"), schema.navigation.map { it.id })
        assertTrue(schema.home.blocks.isNotEmpty())
        assertTrue(schema.dashboard.blocks.isNotEmpty())
    }

    @Test
    fun `project code updater recognizes app-ui and shttps-player paths only`() {
        assertTrue(ProjectCodeUpdater.isRuntimeProjectPath("app-ui/studio-ui.json"))
        assertTrue(ProjectCodeUpdater.isRuntimeProjectPath("app-ui/tools-manifest.json"))
        assertTrue(ProjectCodeUpdater.isRuntimeProjectPath("public/shttps-player/index.html"))
        assertTrue(ProjectCodeUpdater.isRuntimeProjectPath("public/shttps-player/player.js"))
        assertTrue(ProjectCodeUpdater.isRuntimeProjectPath("public/shttps-webui/file-browser.html"))
        assertTrue(ProjectCodeUpdater.isRuntimeProjectPath("public/shttps-webui/shttps-static-public/common.css"))
        assertFalse(ProjectCodeUpdater.isRuntimeProjectPath("server.js"))
        assertFalse(ProjectCodeUpdater.isRuntimeProjectPath("android/app/build.gradle.kts"))
    }
}
