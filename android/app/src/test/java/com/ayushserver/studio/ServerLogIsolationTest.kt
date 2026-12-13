package com.ayushserver.studio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class ServerLogIsolationTest {

    @Before
    fun resetBuffers() {
        ServerStateBus.clearLogs()
        SimpleServerStateBus.clearLogs()
    }

    @Test
    fun mainAndSimpleServerLogsAreIsolated() {
        ServerStateBus.appendLog("[AndroidService] Ready at http://127.0.0.1:3000")
        SimpleServerStateBus.appendLog("[SimpleServer] Started on port 5000")

        val mainLogs = ServerStateBus.logs.value
        val simpleLogs = SimpleServerStateBus.logs.value

        assertEquals(1, mainLogs.size)
        assertTrue(mainLogs.first().contains("[AndroidService]"))
        assertFalse(mainLogs.any { it.contains("[SimpleServer]") })

        assertEquals(1, simpleLogs.size)
        assertTrue(simpleLogs.first().contains("[SimpleServer]"))
        assertFalse(simpleLogs.any { it.contains("[AndroidService]") })
    }

    @Test
    fun clearingOneLogBufferDoesNotClearTheOther() {
        ServerStateBus.appendLog("main line")
        SimpleServerStateBus.appendLog("simple line")

        SimpleServerStateBus.clearLogs()
        assertEquals(0, SimpleServerStateBus.logs.value.size)
        assertEquals(1, ServerStateBus.logs.value.size)
    }
}
