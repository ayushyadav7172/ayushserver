package com.ayushserver.studio

import android.graphics.Bitmap
import android.graphics.Color
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import java.net.Inet4Address
import java.net.NetworkInterface

data class ServerAddressEntry(
    val ip: String,
    val url: String,
    val interfaceName: String,
    val networkType: String,
    val isLoopback: Boolean
)

object NetworkAddressHelper {

    /**
     * Collects loopback (127.0.0.1) and every active IPv4 address on the device
     * with a human-readable network type label.
     */
    fun getAllIpv4Addresses(port: Int): List<ServerAddressEntry> {
        val entries = mutableListOf<ServerAddressEntry>()
        val seenIps = HashSet<String>()

        entries.add(
            ServerAddressEntry(
                ip = "127.0.0.1",
                url = "http://127.0.0.1:$port",
                interfaceName = "lo",
                networkType = "Localhost (Loopback • This Phone / Tunnel)",
                isLoopback = true
            )
        )
        seenIps.add("127.0.0.1")

        try {
            val interfaces = NetworkInterface.getNetworkInterfaces()?.toList().orEmpty()
            val discovered = mutableListOf<ServerAddressEntry>()
            for (intf in interfaces) {
                if (!intf.isUp || intf.isLoopback) continue
                val ifaceName = intf.name ?: "unknown"
                for (addr in intf.inetAddresses) {
                    if (addr is Inet4Address && !addr.isLoopbackAddress) {
                        val ip = addr.hostAddress ?: continue
                        if (!seenIps.add(ip)) continue
                        discovered.add(
                            ServerAddressEntry(
                                ip = ip,
                                url = "http://$ip:$port",
                                interfaceName = ifaceName,
                                networkType = classifyNetworkType(ifaceName, ip),
                                isLoopback = false
                            )
                        )
                    }
                }
            }
            discovered.sortWith(compareBy<ServerAddressEntry> { sortPriority(it.interfaceName) }.thenBy { it.ip })
            entries.addAll(discovered)
        } catch (_: Exception) {
        }

        return entries
    }

    /**
     * Maps an Android Linux network interface name and IPv4 address to a readable network type.
     */
    fun classifyNetworkType(interfaceName: String, ip: String): String {
        val name = interfaceName.lowercase()
        return when {
            name == "lo" || ip == "127.0.0.1" -> "Localhost (Loopback)"
            name.startsWith("ap") || name.startsWith("swlan") || name.startsWith("softap") ->
                "Hotspot (Wi-Fi AP • $interfaceName)"
            name.startsWith("p2p") ->
                "Wi-Fi Direct ($interfaceName)"
            name.startsWith("wlan") || name.startsWith("wifi") -> {
                if (ip.startsWith("192.168.43.") || ip.startsWith("192.168.137.")) {
                    "Hotspot / Wi-Fi ($interfaceName)"
                } else {
                    "Wi-Fi (LAN • $interfaceName)"
                }
            }
            name.startsWith("rndis") || name.startsWith("usb") || name.startsWith("ncm") ->
                "USB Tethering ($interfaceName)"
            name.startsWith("bt-pan") || name.startsWith("bnep") ->
                "Bluetooth Tethering ($interfaceName)"
            name.startsWith("eth") || name.startsWith("en") ->
                "Ethernet (LAN • $interfaceName)"
            name.startsWith("tun") || name.startsWith("tap") || name.startsWith("wg") ||
                name.startsWith("ppp") || name.startsWith("tailscale") ->
                "VPN / Tunnel ($interfaceName)"
            name.startsWith("rmnet") || name.startsWith("ccmni") || name.startsWith("wwan") ||
                name.startsWith("clat") || name.startsWith("v4-rmnet") ->
                "Mobile Data (Cellular • $interfaceName)"
            else -> "Network ($interfaceName)"
        }
    }

    private fun sortPriority(interfaceName: String): Int {
        val name = interfaceName.lowercase()
        return when {
            name.startsWith("wlan") || name.startsWith("wifi") -> 1
            name.startsWith("ap") || name.startsWith("swlan") || name.startsWith("softap") -> 2
            name.startsWith("eth") || name.startsWith("en") -> 3
            name.startsWith("rndis") || name.startsWith("usb") || name.startsWith("ncm") -> 4
            name.startsWith("bt-pan") || name.startsWith("bnep") -> 5
            name.startsWith("tun") || name.startsWith("tap") || name.startsWith("wg") -> 6
            name.startsWith("rmnet") || name.startsWith("ccmni") || name.startsWith("wwan") -> 7
            else -> 8
        }
    }

    fun encodeQrMatrix(content: String, sizePx: Int = 640): com.google.zxing.common.BitMatrix {
        val hints = mapOf(
            EncodeHintType.ERROR_CORRECTION to ErrorCorrectionLevel.M,
            EncodeHintType.MARGIN to 2,
            EncodeHintType.CHARACTER_SET to "UTF-8"
        )
        return QRCodeWriter().encode(content, BarcodeFormat.QR_CODE, sizePx, sizePx, hints)
    }

    /**
     * Generates a high-contrast QR code Bitmap (black modules on white background with quiet zone)
     * so mobile cameras can scan reliably even on AMOLED black themes.
     */
    fun generateQrBitmap(content: String, sizePx: Int = 640): Bitmap {
        val matrix = encodeQrMatrix(content, sizePx)
        val w = matrix.width
        val h = matrix.height
        val pixels = IntArray(w * h)
        for (y in 0 until h) {
            val offset = y * w
            for (x in 0 until w) {
                pixels[offset + x] = if (matrix[x, y]) Color.BLACK else Color.WHITE
            }
        }
        return Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).apply {
            setPixels(pixels, 0, w, 0, 0, w, h)
        }
    }
}
