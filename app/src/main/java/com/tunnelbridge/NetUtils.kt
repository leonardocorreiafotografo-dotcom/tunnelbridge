package com.tunnelbridge

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.wifi.WifiManager
import java.net.Inet4Address
import java.net.InetAddress
import java.net.NetworkInterface
import java.security.SecureRandom

object NetUtils {

    /**
     * IPs locais prováveis do Hotspot no Aparelho A, do mais provável ao menos.
     * O B testa todos e usa o primeiro que responder.
     */
    fun hostCandidateIps(): List<String> {
        val scored = mutableListOf<Pair<Int, String>>()
        try {
            val ifaces = NetworkInterface.getNetworkInterfaces() ?: return emptyList()
            for (ni in ifaces.toList()) {
                if (!ni.isUp || ni.isLoopback) continue
                val name = ni.name.lowercase()
                if (name.startsWith("rmnet") || name.startsWith("ccmni") || name.startsWith("tun") ||
                    name.startsWith("dummy") || name.startsWith("ipsec") || name.startsWith("v4-")
                ) continue
                for (a in ni.inetAddresses.toList()) {
                    if (a !is Inet4Address || a.isLoopbackAddress || a.isLinkLocalAddress) continue
                    if (!a.isSiteLocalAddress) continue
                    val ip = a.hostAddress ?: continue
                    val score = when {
                        name.startsWith("ap") || name.startsWith("swlan") || name.contains("softap") ||
                            name == "wlan1" || name == "wlan2" -> 0
                        name.startsWith("rndis") || name.startsWith("usb") -> 1
                        (name.startsWith("wlan") || name.startsWith("eth")) && ip.endsWith(".1") -> 1
                        name.startsWith("wlan") || name.startsWith("eth") -> 3
                        else -> 2
                    }
                    scored += score to ip
                }
            }
        } catch (_: Exception) { }
        return scored.sortedBy { it.first }.map { it.second }.distinct()
    }

    /** Gateway da rede Wi-Fi atual (no B, normalmente é o IP do Hotspot do A). */
    @Suppress("DEPRECATION")
    fun wifiGateway(ctx: Context): String? {
        try {
            val cm = ctx.getSystemService(ConnectivityManager::class.java)
            for (n in cm.allNetworks) {
                val caps = cm.getNetworkCapabilities(n) ?: continue
                if (!caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) continue
                val lp = cm.getLinkProperties(n) ?: continue
                for (r in lp.routes) {
                    val gw = r.gateway
                    if (r.isDefaultRoute && gw is Inet4Address && !gw.isAnyLocalAddress) return gw.hostAddress
                }
            }
        } catch (_: Exception) { }
        try {
            val wm = ctx.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
            val g = wm.dhcpInfo?.gateway ?: 0
            if (g != 0) {
                return "${g and 0xff}.${(g shr 8) and 0xff}.${(g shr 16) and 0xff}.${(g shr 24) and 0xff}"
            }
        } catch (_: Exception) { }
        return null
    }

    /** Rotas IPv4 que cobrem toda a internet EXCETO um IP (o do Aparelho A). */
    fun routesExcluding(ip: String): List<Pair<String, Int>> {
        val b = InetAddress.getByName(ip).address
        val v = ((b[0].toInt() and 0xff) shl 24) or ((b[1].toInt() and 0xff) shl 16) or
            ((b[2].toInt() and 0xff) shl 8) or (b[3].toInt() and 0xff)
        return (1..32).map { p ->
            val bit = 1 shl (32 - p)
            val mask = -1 shl (32 - p)
            val net = (v xor bit) and mask
            intToIp(net) to p
        }
    }

    private fun intToIp(v: Int) =
        "${(v ushr 24) and 0xff}.${(v ushr 16) and 0xff}.${(v ushr 8) and 0xff}.${v and 0xff}"

    fun randomToken(len: Int = 20): String {
        val chars = "ABCDEFGHJKLMNPQRSTUVWXYZabcdefghijkmnopqrstuvwxyz23456789"
        val r = SecureRandom()
        return (1..len).map { chars[r.nextInt(chars.length)] }.joinToString("")
    }

    fun human(bytes: Long): String = when {
        bytes >= 1L shl 30 -> String.format("%.2f GB", bytes / (1L shl 30).toDouble())
        bytes >= 1L shl 20 -> String.format("%.1f MB", bytes / (1L shl 20).toDouble())
        bytes >= 1L shl 10 -> String.format("%.1f KB", bytes / 1024.0)
        else -> "$bytes B"
    }
}
