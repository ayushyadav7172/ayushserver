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
        assertEquals("2.0.1-dev1", schema.uiVersion)
        val config = LiveConfig.validate(file.readText(),51)
        assertEquals("#C32D40",config.getJSONObject("live").getJSONObject("views").getJSONObject("btnSimpleStart").getString("background"))
        assertTrue(runCatching { LiveConfig.validate(file.readText(),50) }.isFailure)
        for (bad in listOf(file.readText().replace("#C32D40","red"),org.json.JSONObject(file.readText()).apply {
            getJSONObject("live").getJSONObject("pages").getJSONObject("monitor")
                .getJSONArray("children").put(org.json.JSONObject().put("type","unknown"))
        }.toString())) {
            assertTrue(runCatching { LiveConfig.validate(bad,51) }.isFailure)
        }
        assertEquals("#087669", schema.theme.switchOnColor)
        assertEquals("#687888", schema.theme.switchOffColor)
        assertEquals(2, schema.schemaVersion)
        assertEquals(4, schema.navigation.size)
        assertEquals(listOf("home", "monitor", "logs", "dashboard"), schema.navigation.map { it.id })
        assertTrue(schema.home.blocks.isNotEmpty())
        assertTrue(schema.dashboard.blocks.isNotEmpty())
    }

    @Test
    fun separateModulesAreResolvedBeforeValidation() {
        val raw = """{"modules":{"views":"components/buttons.json"}}"""
        val resolved = LiveConfig.resolve(raw) { path ->
            assertEquals("app-ui/components/buttons.json",path)
            """{"btnSimpleStart":{"text":"Go"}}"""
        }
        assertTrue(resolved.contains("btnSimpleStart"))
        assertTrue(runCatching { LiveConfig.resolve(raw.replace("components","..")) { "{}" } }.isFailure)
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
