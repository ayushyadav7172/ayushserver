package com.ayushserver.studio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class NetworkAddressHelperTest {

    @Test
    fun classifyNetworkTypeLabelsInterfacesClearly() {
        assertEquals("Localhost (Loopback)", NetworkAddressHelper.classifyNetworkType("lo", "127.0.0.1"))
        assertEquals("Wi-Fi (LAN • wlan0)", NetworkAddressHelper.classifyNetworkType("wlan0", "192.168.1.42"))
        assertEquals("Hotspot / Wi-Fi (wlan0)", NetworkAddressHelper.classifyNetworkType("wlan0", "192.168.43.1"))
        assertEquals("Hotspot (Wi-Fi AP • ap0)", NetworkAddressHelper.classifyNetworkType("ap0", "192.168.198.1"))
        assertEquals("USB Tethering (rndis0)", NetworkAddressHelper.classifyNetworkType("rndis0", "192.168.42.129"))
        assertEquals("Ethernet (LAN • eth0)", NetworkAddressHelper.classifyNetworkType("eth0", "10.0.0.5"))
        assertEquals("VPN / Tunnel (tun0)", NetworkAddressHelper.classifyNetworkType("tun0", "10.8.0.2"))
        assertEquals("Mobile Data (Cellular • rmnet_data0)", NetworkAddressHelper.classifyNetworkType("rmnet_data0", "100.64.0.1"))
    }

    @Test
    fun getAllIpv4AddressesAlwaysIncludesLoopbackAndFormatsUrls() {
        val list = NetworkAddressHelper.getAllIpv4Addresses(3000)
        assertTrue(list.isNotEmpty())
        val first = list.first()
        assertTrue(first.isLoopback)
        assertEquals("127.0.0.1", first.ip)
        assertEquals("http://127.0.0.1:3000", first.url)
        assertEquals(list.map { it.ip }.distinct().size, list.size)
    }

    @Test
    fun encodeQrMatrixGeneratesNonEmptyQrCodeForUrls() {
        val matrix = NetworkAddressHelper.encodeQrMatrix("http://192.168.1.25:3000", 256)
        assertEquals(256, matrix.width)
        assertEquals(256, matrix.height)
        var darkModules = 0
        for (y in 0 until matrix.height) {
            for (x in 0 until matrix.width) {
                if (matrix[x, y]) darkModules++
            }
        }
        assertTrue(darkModules > 100)
    }
}
