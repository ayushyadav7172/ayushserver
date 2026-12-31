package com.ayushserver.studio

import com.phlox.server.DeviceIdentity
import com.phlox.server.TrafficMonitor
import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayOutputStream

class DeviceIdentityTest {
    @Test fun distinguishHintsFromUnknown() {
        assertEquals("Pixel 8 (Android model)", DeviceIdentity.fromUserAgent("Mozilla/5.0 (Linux; Android 14; Pixel 8 Build/UD1A) Mobile"))
        assertEquals("Android phone", DeviceIdentity.fromUserAgent("Mozilla/5.0 (Linux; Android 10; K) Mobile"))
        assertEquals("Windows PC", DeviceIdentity.fromUserAgent("Mozilla/5.0 (Windows NT 10.0; Win64; x64)"))
        assertEquals("iPhone", DeviceIdentity.fromUserAgent("Mozilla/5.0 (iPhone; CPU iPhone OS 18_0 like Mac OS X)"))
        assertEquals("", DeviceIdentity.fromUserAgent(null))
    }

    @Test fun monitorStoresHintButNotRawUserAgent() {
        val monitor=TrafficMonitor()
        monitor.start()
        monitor.begin("192.168.1.30","/movie","Mozilla/5.0 (Windows NT 10.0; Win64; x64)",ByteArrayOutputStream()).close()
        val row=monitor.snapshot().single()
        assertEquals("192.168.1.30",row.ip)
        assertEquals("Windows PC",row.deviceHint)
        monitor.begin("192.168.1.30","/",ByteArrayOutputStream()).close()
        assertEquals("Windows PC",monitor.snapshot().single().deviceHint)
    }
}
