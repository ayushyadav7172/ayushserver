package com.ayushserver.studio

import com.phlox.server.TrafficMonitor
import com.phlox.server.request.Request
import com.phlox.server.responses.Response
import com.phlox.server.utils.docfile.DocumentFile
import com.phlox.simpleserver.handlers.files.StaticFileRequestHandler
import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File

class ServerToolsTest {
    @Test fun batteryRulesAreOptInAndDoNotStopChargingAtLowBattery() {
        fun reason(enabled:Boolean, percent:Int?, charging:Boolean, temp:Int?, now:Long=1000, deadline:Long=0) =
            ServerProtectionPolicy.reason(now,deadline,enabled,percent,charging,temp,20,45)
        assertNull(reason(false,1,false,600))
        assertNull(reason(true,10,true,350))
        assertNull(reason(true,null,false,null))
        assertNotNull(reason(true,20,false,350))
        assertNotNull(reason(true,80,true,450))
        assertNull(reason(false,100,false,250,999,1000))
        assertNotNull(reason(false,100,false,250,1000,1000))
    }

    @Test fun backupFormatRejectsInvalidOrOversizedInput() {
        val valid = """{"format":"AyushServer.settings","formatVersion":1,"port":5000,"theme":"black","autoStart":false,"renderFolders":true,"redirectIndex":false,"batteryProtection":true,"minimumBattery":20,"maxTemperature":45,"autoStopMinutes":30}"""
        val values=SettingsBackup.parse(valid)
        assertEquals(5000,values.port)
        assertEquals(30,values.autoStopMinutes)
        assertTrue(values.batteryProtection)
        assertTrue(runCatching { SettingsBackup.parse(valid.replace("5000","99999")) }.isFailure)
        assertTrue(runCatching { SettingsBackup.parse(valid.replace("45","90")) }.isFailure)
        assertTrue(runCatching { SettingsBackup.parse(valid.replace("formatVersion\":1","formatVersion\":2")) }.isFailure)
        assertTrue(runCatching { SettingsBackup.parse(" ".repeat(70000)) }.isFailure)
    }

    @Test fun trafficCountsActualWritesAndBoundsDeviceRecords() {
        val m=TrafficMonitor()
        val target=ByteArrayOutputStream()
        m.start()
        val transfer=m.begin("192.168.1.2","/movie",target)
        transfer.write(byteArrayOf(1,2,3))
        assertEquals(3L,m.snapshot().single().bytes)
        assertEquals(1,m.snapshot().single().active)
        transfer.close()
        assertEquals(0,m.snapshot().single().active)
        assertArrayEquals(byteArrayOf(1,2,3),target.toByteArray())
        repeat(100) { m.begin("device-$it","/",target).close() }
        assertTrue(m.snapshot().size<=64)
        m.stop()
        assertTrue(m.snapshot().isEmpty())
    }

    @Test fun rangeResumeHonorsLastModifiedAndReturnsExactBytes() {
        val f=File.createTempFile("ayush-range", ".bin")
        try {
            f.writeBytes(ByteArray(100) { it.toByte() })
            fun request(range:String?, validator:String?=null, method:String="GET") = Request().apply {
                this.method=method
                range?.let { headers.add(Request.HEADER_RANGE,it) }
                validator?.let { headers.add("if-range",it) }
            }
            fun create(r:Request) = StaticFileRequestHandler.makeFileResponse(DocumentFile.fromFile(f),"application/octet-stream",r)
            val head=create(request(null, method="HEAD"))
            val lm=head.headers.get(Response.HEADER_LAST_MODIFIED)
            assertNotNull(lm)
            val ranged=create(request("bytes=90-99",lm))
            assertEquals(206,ranged.code)
            assertEquals("bytes 90-99/100",ranged.headers.get(Response.HEADER_CONTENT_RANGE))
            val out=ByteArrayOutputStream()
            ranged.writeOut(out)
            assertArrayEquals(ByteArray(10){(90+it).toByte()},out.toByteArray().takeLast(10).toByteArray())
            val stale=create(request("bytes=90-99","invalid"))
            assertEquals(200,stale.code)
            stale.stream.close()
            val unsatisfiable=create(request("bytes=100-"))
            assertEquals(416,unsatisfiable.code)
            assertEquals("bytes */100",unsatisfiable.headers.get(Response.HEADER_CONTENT_RANGE))
        } finally { f.delete() }
    }
}
