package com.tunnelnet

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.wifi.WifiManager
import android.os.Build
import java.net.Inet4Address
import java.net.InetAddress
import java.net.NetworkInterface
import java.security.SecureRandom

object NetUtils {

    enum class Kind { HOTSPOT, BLUETOOTH, USB, LAN }

    data class LocalIface(val name: String, val ip: String, val kind: Kind)

    private val SKIP = listOf("rmnet", "ccmni", "tun", "dummy", "ipsec", "v4-", "clat", "ifb", "lo")

    /** Interfaces locais da Base (hotspot Wi‑Fi, Bluetooth, USB), da mais provável à menos. */
    fun localIfaces(): List<LocalIface> {
        val out = mutableListOf<LocalIface>()
        try {
            val ifaces = NetworkInterface.getNetworkInterfaces() ?: return emptyList()
            for (ni in ifaces.toList()) {
                if (!ni.isUp || ni.isLoopback) continue
                val name = ni.name.lowercase()
                if (SKIP.any { name.startsWith(it) }) continue
                for (a in ni.inetAddresses.toList()) {
                    if (a !is Inet4Address || a.isLoopbackAddress || a.isLinkLocalAddress || !a.isSiteLocalAddress) continue
                    val ip = a.hostAddress ?: continue
                    val kind = when {
                        name.startsWith("bt") -> Kind.BLUETOOTH
                        name.startsWith("rndis") || name.startsWith("usb") || name.startsWith("ncm") -> Kind.USB
                        name.startsWith("ap") || name.startsWith("swlan") || name.contains("softap") ||
                            name.startsWith("p2p") || name == "wlan1" || name == "wlan2" -> Kind.HOTSPOT
                        (name.startsWith("wlan") || name.startsWith("eth")) && ip.endsWith(".1") -> Kind.HOTSPOT
                        else -> Kind.LAN
                    }
                    out += LocalIface(name, ip, kind)
                }
            }
        } catch (_: Exception) { }
        return out.sortedBy { it.kind.ordinal }
    }

    fun hostCandidateIps(): List<String> = localIfaces().map { it.ip }.distinct()

    /** Há internet validada (fora de VPN)? */
    @Suppress("DEPRECATION")
    fun hasInternet(ctx: Context): Boolean = try {
        val cm = ctx.getSystemService(ConnectivityManager::class.java)
        cm.allNetworks.any { n ->
            val c = cm.getNetworkCapabilities(n)
            c != null && !c.hasTransport(NetworkCapabilities.TRANSPORT_VPN) &&
                c.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
                c.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
        }
    } catch (_: Exception) { false }

    /** Origem da internet da Base: "wifi", "mobile", "ethernet" ou null. */
    @Suppress("DEPRECATION")
    fun upstream(ctx: Context): String? {
        try {
            val cm = ctx.getSystemService(ConnectivityManager::class.java)
            for (n in cm.allNetworks) {
                val c = cm.getNetworkCapabilities(n) ?: continue
                if (c.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) continue
                if (!c.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)) continue
                if (c.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) return "wifi"
                if (c.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)) return "ethernet"
                if (c.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)) return "mobile"
            }
        } catch (_: Exception) { }
        return null
    }

    /** O aparelho consegue ficar no Wi‑Fi e transmitir hotspot ao mesmo tempo? null = não informado (Android < 12). */
    fun staApConcurrency(ctx: Context): Boolean? =
        if (Build.VERSION.SDK_INT >= 31) {
            try {
                (ctx.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager).isStaApConcurrencySupported
            } catch (_: Exception) { null }
        } else null

    /** Gateways das redes locais do cliente (Wi‑Fi, Bluetooth, cabo) — normalmente o IP da Base. */
    @Suppress("DEPRECATION")
    fun localGateways(ctx: Context): List<String> {
        val out = mutableListOf<String>()
        try {
            val cm = ctx.getSystemService(ConnectivityManager::class.java)
            for (n in cm.allNetworks) {
                val caps = cm.getNetworkCapabilities(n) ?: continue
                if (caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) continue
                if (!caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) &&
                    !caps.hasTransport(NetworkCapabilities.TRANSPORT_BLUETOOTH) &&
                    !caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)
                ) continue
                val lp = cm.getLinkProperties(n) ?: continue
                for (r in lp.routes) {
                    val gw = r.gateway
                    if (r.isDefaultRoute && gw is Inet4Address && !gw.isAnyLocalAddress) gw.hostAddress?.let { out += it }
                }
            }
        } catch (_: Exception) { }
        try {
            val wm = ctx.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
            val g = wm.dhcpInfo?.gateway ?: 0
            if (g != 0) out += "${g and 0xff}.${(g shr 8) and 0xff}.${(g shr 16) and 0xff}.${(g shr 24) and 0xff}"
        } catch (_: Exception) { }
        return out.distinct()
    }

    /** Rotas IPv4 que cobrem toda a internet EXCETO um IP (o da Base). */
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

    /** Só dígitos — fácil de digitar numa tela de Wi‑Fi (e já atende o mínimo de 8 do WPA2). */
    fun randomDigits(len: Int = 8): String {
        val r = SecureRandom()
        return (1..len).map { ('0' + r.nextInt(10)) }.joinToString("")
    }

    private val FAMILY_WORDS = listOf("Familia", "Casa", "Lar", "Ninho", "Tribo", "Cantinho")

    /** Nome de hotspot sugerido, com tema de família + sufixo único — gerado uma única
     * vez por instalação (quem chama guarda o resultado em SharedPreferences). */
    fun suggestHotspotName(): String = FAMILY_WORDS.random() + randomDigits(3)

    fun human(bytes: Long): String = when {
        bytes >= 1L shl 30 -> String.format("%.2f GB", bytes / (1L shl 30).toDouble())
        bytes >= 1L shl 20 -> String.format("%.1f MB", bytes / (1L shl 20).toDouble())
        bytes >= 1L shl 10 -> String.format("%.1f KB", bytes / 1024.0)
        else -> "$bytes B"
    }
}
