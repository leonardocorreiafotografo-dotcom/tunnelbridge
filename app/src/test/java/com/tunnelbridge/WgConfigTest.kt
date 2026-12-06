package com.tunnelbridge

import com.tunnelbridge.vpn.WgConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WgConfigTest {
    private val base = """
        [Interface]
        PrivateKey = AAAA
        Address = 10.2.0.2/32
        DNS = 10.2.0.1

        [Peer]
        PublicKey = BBBB
        AllowedIPs = 0.0.0.0/0, ::/0
        Endpoint = 203.0.113.9:51820
    """.trimIndent()

    private fun allowed(text: String) = text.lines().first { it.trim().startsWith("AllowedIPs", ignoreCase = true) }
        .substringAfter("=").split(",").map { it.trim() }.filter { it.isNotEmpty() }

    private fun ipToLong(ip: String) = ip.split('.').fold(0L) { a, b -> a * 256 + b.toLong() }
    private fun inCidr(cidr: String, ip: String): Boolean {
        if (cidr.contains(':')) return false
        val (a, p) = cidr.split('/')
        val pre = p.toInt()
        val mask = if (pre == 0) 0L else (0xFFFFFFFFL shl (32 - pre)) and 0xFFFFFFFFL
        return (ipToLong(a) and mask) == (ipToLong(ip) and mask)
    }
    private fun v4(text: String) = allowed(text).filter { !it.contains(':') && !it.endsWith("/32") }

    @Test fun redeLocalFicaForaDoTunel() {
        val r = v4(WgConfig.sanitize(base))
        for (ip in listOf("10.0.0.1", "10.255.255.255", "172.16.0.1", "172.31.255.255", "192.168.43.1", "192.168.0.5",
            "169.254.1.1", "127.0.0.1", "100.64.0.1", "100.127.255.255", "224.0.0.1", "255.255.255.255")) {
            assertFalse("$ip deveria ficar fora do túnel", r.any { inCidr(it, ip) })
        }
    }

    @Test fun internetPublicaVaiPeloTunelExatamenteUmaVez() {
        val r = v4(WgConfig.sanitize(base))
        for (ip in listOf("8.8.8.8", "1.1.1.1", "200.1.2.3", "172.15.255.255", "172.32.0.1", "192.167.255.255",
            "192.169.0.1", "11.0.0.1", "9.255.255.255", "100.63.255.255", "100.128.0.1", "169.253.0.1", "223.255.255.255")) {
            assertEquals("$ip", 1, r.count { inCidr(it, ip) })
        }
    }

    @Test fun tamanhoTotalBate() {
        val r = v4(WgConfig.sanitize(base))
        val total = r.sumOf { 1L shl (32 - it.substringAfter('/').toInt()) }
        val excluded = (1L shl 24) + (1L shl 20) + (1L shl 16) + (1L shl 16) + (1L shl 24) + (1L shl 22) + (1L shl 29)
        assertEquals((1L shl 32) - excluded, total)
    }

    @Test fun faixasNaoSeSobrepoem() {
        val r = v4(WgConfig.sanitize(base)).map {
            val s = ipToLong(it.substringBefore('/')); s to (s + (1L shl (32 - it.substringAfter('/').toInt())) - 1)
        }.sortedBy { it.first }
        for (i in 1 until r.size) assertTrue(r[i].first > r[i - 1].second)
    }

    @Test fun dnsPrivadoDoServidorEntraNoTunel() {
        assertTrue(allowed(WgConfig.sanitize(base)).contains("10.2.0.1/32"))
    }

    @Test fun dnsPublicoNaoGanhaRotaExtra() {
        val txt = base.replace("DNS = 10.2.0.1", "DNS = 1.1.1.1, 192.168.1.1")
        val a = allowed(WgConfig.sanitize(txt))
        assertFalse(a.contains("1.1.1.1/32"))
        assertTrue(a.contains("192.168.1.1/32"))
    }

    @Test fun ipv6VaiSoPeloEnderecoGlobal() {
        val a = allowed(WgConfig.sanitize(base))
        assertTrue(a.contains("2000::/3"))
        assertFalse(a.contains("::/0"))
    }

    @Test fun configuracaoEspecificaNaoMuda() {
        val txt = base.replace("0.0.0.0/0, ::/0", "10.0.0.0/24, 203.0.113.0/24")
        assertEquals(listOf("10.0.0.0/24", "203.0.113.0/24"), allowed(WgConfig.sanitize(txt)))
    }

    @Test fun outrasLinhasNaoMudam() {
        val out = WgConfig.sanitize(base)
        for (l in listOf("PrivateKey = AAAA", "Address = 10.2.0.2/32", "PublicKey = BBBB", "Endpoint = 203.0.113.9:51820")) {
            assertTrue(l, out.lines().contains(l))
        }
    }

    @Test fun variosPeersSaoTratados() {
        val out = WgConfig.sanitize(base + "\n\n[Peer]\nPublicKey = CCCC\nAllowedIPs = 0.0.0.0/0\n")
        assertEquals(2, out.lines().count { it.trim().startsWith("AllowedIPs", ignoreCase = true) })
        assertFalse(out.contains("0.0.0.0/0,") || out.lines().any { it.trim() == "AllowedIPs = 0.0.0.0/0" })
    }

    @Test fun maiusculasEEspacosNoAllowedIps() {
        val out = WgConfig.sanitize(base.replace("AllowedIPs = 0.0.0.0/0, ::/0", "allowedips=0.0.0.0/0"))
        assertTrue(v4(out).size > 10)
    }
}
