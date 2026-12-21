package org.localmesh.router

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.localmesh.router.core.Formatters
import org.localmesh.router.core.NetworkInspector
import org.localmesh.router.core.NicRole
import org.localmesh.router.core.PublicDownloadsExporter

class NetworkInspectorTest {

    @Test
    fun classifyInterfacesProperly() {
        assertEquals(NicRole.HOTSPOT_AP, NetworkInspector.classifyInterface("ap0", "192.168.43.1"))
        assertEquals(NicRole.HOTSPOT_AP, NetworkInspector.classifyInterface("wlan1", "192.168.137.1"))
        assertEquals(NicRole.HOTSPOT_AP, NetworkInspector.classifyInterface("swlan0", "192.168.50.1"))
        assertEquals(NicRole.USB_TETHER, NetworkInspector.classifyInterface("rndis0", "192.168.42.129"))
        assertEquals(NicRole.USB_TETHER, NetworkInspector.classifyInterface("ncm0", "192.168.42.1"))
        assertEquals(NicRole.UPSTREAM_WIFI, NetworkInspector.classifyInterface("wlan0", "10.10.2.88"))
    }

    @Test
    fun privateIpv4Detection() {
        assertTrue(NetworkInspector.isPrivateOrLinkLocalIpv4("10.0.0.1"))
        assertTrue(NetworkInspector.isPrivateOrLinkLocalIpv4("172.16.5.4"))
        assertTrue(NetworkInspector.isPrivateOrLinkLocalIpv4("192.168.43.1"))
        assertTrue(NetworkInspector.isPrivateOrLinkLocalIpv4("169.254.1.2"))
        assertFalse(NetworkInspector.isPrivateOrLinkLocalIpv4("8.8.8.8"))
        assertFalse(NetworkInspector.isPrivateOrLinkLocalIpv4("172.32.0.1"))
        assertFalse(NetworkInspector.isPrivateOrLinkLocalIpv4("invalid"))
    }

    @Test
    fun parsePairingPayloads() {
        val uriPair = Formatters.parsePairingPayload("localmesh://pair?addr=192.168.43.1:7777&code=654321")
        assertNotNull(uriPair)
        assertEquals("192.168.43.1:7777", uriPair!!.first)
        assertEquals("654321", uriPair.second)

        val jsonPair = Formatters.parsePairingPayload("""{"addr":"10.0.0.5:7777","pairing_code":"112233"}""")
        assertEquals("10.0.0.5:7777" to "112233", jsonPair)

        val pipePair = Formatters.parsePairingPayload("192.168.1.10:7777|998877")
        assertEquals("192.168.1.10:7777" to "998877", pipePair)
    }

    @Test
    fun wifiQrPayloadEscapesSpecialCharacters() {
        assertEquals(
            "WIFI:T:WPA;S:My\\;Net\\,1\\:A;P:pa\\\\ss\\;word;;",
            Formatters.buildWifiQrPayload("My;Net,1:A", "pa\\ss;word"),
        )
        assertEquals(
            "WIFI:T:nopass;S:OpenMesh;;",
            Formatters.buildWifiQrPayload("OpenMesh", ""),
        )
    }

    @Test
    fun classifyWlan2AsHotspotAndSanitizeDropFileName() {
        assertEquals(NicRole.HOTSPOT_AP, NetworkInspector.classifyInterface("wlan2", "10.42.0.1"))
        assertEquals(NicRole.UPSTREAM_WIFI, NetworkInspector.classifyInterface("wlan0", "10.20.30.40"))
        assertEquals("evil.txt", PublicDownloadsExporter.sanitizeDropFileName("../../evil.txt"))
        assertEquals("photo.jpg", PublicDownloadsExporter.sanitizeDropFileName(".photo.jpg"))
        assertEquals("a.bin:128", PublicDownloadsExporter.dedupKey("a.bin", 128L))
    }
}
