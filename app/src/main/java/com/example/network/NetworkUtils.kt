package com.example.network

import java.net.Inet4Address
import java.net.NetworkInterface

data class NetworkInterfaceInfo(
    val ifaceName: String,
    val ip: String,
    val type: String // "wifi" | "ethernet" | "lan"
)

fun getNetworkIps(): List<NetworkInterfaceInfo> {
    val result = mutableListOf<NetworkInterfaceInfo>()
    try {
        val interfaces = NetworkInterface.getNetworkInterfaces() ?: return emptyList()
        for (iface in interfaces) {
            if (!iface.isUp || iface.isLoopback) continue
            val lowerName = iface.name.lowercase()
            if (lowerName.contains("rmnet") || lowerName.contains("ccmni")) continue

            for (address in iface.inetAddresses) {
                if (address !is Inet4Address) continue
                if (address.isLoopbackAddress || address.isLinkLocalAddress) continue
                val ip = address.hostAddress ?: continue
                if (ip.startsWith("127.") || ip.contains(":")) continue
                result.add(
                    NetworkInterfaceInfo(
                        ifaceName = iface.name,
                        ip = ip.substringBefore('%'),
                        type = classifyInterface(lowerName)
                    )
                )
            }
        }
    } catch (_: Exception) {
        // Ignore network enumeration errors
    }
    return result
}

private fun classifyInterface(lowerName: String): String = when {
    lowerName.contains("wlan") || lowerName.contains("wl") || lowerName.contains("wifi") -> "wifi"
    lowerName.contains("eth") || lowerName.contains("en") -> "ethernet"
    else -> "lan"
}
