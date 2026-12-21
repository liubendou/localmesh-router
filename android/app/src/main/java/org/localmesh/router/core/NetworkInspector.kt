package org.localmesh.router.core

import androidx.compose.runtime.Immutable
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toImmutableList
import java.net.Inet4Address
import java.net.NetworkInterface

enum class NicRole(val label: String) {
    UPSTREAM_WIFI("上游 Wi-Fi"),
    HOTSPOT_AP("手机热点 AP"),
    USB_TETHER("USB-C 有线共享"),
    OTHER_LAN("局域网接口"),
}

@Immutable
data class NicAddress(
    val name: String,
    val ipv4: String,
    val role: NicRole,
)

@Immutable
data class NetworkSnapshot(
    val interfaces: ImmutableList<NicAddress> = persistentListOf(),
) {
    val upstreamIp: String?
        get() = interfaces.firstOrNull { it.role == NicRole.UPSTREAM_WIFI }?.ipv4

    val hotspotIp: String?
        get() = interfaces.firstOrNull { it.role == NicRole.HOTSPOT_AP }?.ipv4

    val usbTetherIp: String?
        get() = interfaces.firstOrNull { it.role == NicRole.USB_TETHER }?.ipv4

    /**
     * Preferred IP shown to downstream clients (prefer hotspot AP, then USB tether, then upstream LAN).
     */
    val preferredClientIp: String
        get() = hotspotIp ?: usbTetherIp ?: upstreamIp ?: interfaces.firstOrNull()?.ipv4 ?: "127.0.0.1"

    val hasHotspot: Boolean get() = hotspotIp != null
    val hasUsbTether: Boolean get() = usbTetherIp != null
}

/**
 * Pure read-only enumerator for active local private IPv4 interfaces.
 * Distinguishes upstream Wi-Fi (wlan0), hotspot AP (wlan1/ap0/swlan0), and USB tether (rndis0/ncm0/usb0).
 */
object NetworkInspector {

    fun snapshot(): NetworkSnapshot {
        val list = ArrayList<NicAddress>()
        val nics = try {
            NetworkInterface.getNetworkInterfaces()
        } catch (_: Exception) {
            null
        } ?: return NetworkSnapshot()

        while (nics.hasMoreElements()) {
            val nic = nics.nextElement()
            val isUp = try {
                nic.isUp && !nic.isLoopback
            } catch (_: Exception) {
                false
            }
            if (!isUp) continue

            val name = nic.name ?: continue
            val addrs = nic.inetAddresses
            while (addrs.hasMoreElements()) {
                val addr = addrs.nextElement()
                if (addr is Inet4Address && !addr.isLoopbackAddress) {
                    val ip = addr.hostAddress ?: continue
                    if (isPrivateOrLinkLocalIpv4(ip)) {
                        list.add(
                            NicAddress(
                                name = name,
                                ipv4 = ip,
                                role = classifyInterface(name, ip),
                            )
                        )
                    }
                }
            }
        }

        val sorted = list.sortedWith(
            compareBy<NicAddress> {
                when (it.role) {
                    NicRole.HOTSPOT_AP -> 0
                    NicRole.USB_TETHER -> 1
                    NicRole.UPSTREAM_WIFI -> 2
                    NicRole.OTHER_LAN -> 3
                }
            }.thenBy { it.name }
        )
        return NetworkSnapshot(sorted.toImmutableList())
    }

    fun classifyInterface(name: String, ipv4: String): NicRole {
        val lower = name.lowercase()
        return when {
            lower.startsWith("ap") ||
                lower.startsWith("swlan") ||
                lower.startsWith("softap") ||
                lower == "wlan1" ||
                lower == "wlan2" ||
                lower.contains("p2p") -> NicRole.HOTSPOT_AP

            lower.startsWith("rndis") ||
                lower.startsWith("ncm") ||
                lower.startsWith("usb") -> NicRole.USB_TETHER

            lower == "wlan0" || lower.startsWith("eth") -> NicRole.UPSTREAM_WIFI

            else -> {
                if (ipv4.startsWith("192.168.43.") || ipv4.startsWith("192.168.137.")) {
                    NicRole.HOTSPOT_AP
                } else {
                    NicRole.OTHER_LAN
                }
            }
        }
    }

    fun isPrivateOrLinkLocalIpv4(ip: String): Boolean {
        val parts = ip.split('.')
        if (parts.size != 4) return false
        val o0 = parts[0].toIntOrNull() ?: return false
        val o1 = parts[1].toIntOrNull() ?: return false
        val o2 = parts[2].toIntOrNull() ?: return false
        val o3 = parts[3].toIntOrNull() ?: return false
        if (o0 !in 0..255 || o1 !in 0..255 || o2 !in 0..255 || o3 !in 0..255) return false
        return when {
            o0 == 10 -> true
            o0 == 172 && o1 in 16..31 -> true
            o0 == 192 && o1 == 168 -> true
            o0 == 169 && o1 == 254 -> true
            else -> false
        }
    }
}
