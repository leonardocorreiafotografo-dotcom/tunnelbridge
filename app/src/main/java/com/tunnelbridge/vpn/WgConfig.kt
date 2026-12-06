package com.tunnelbridge.vpn

/** Ajustes puros (sem Android) da configuração WireGuard; testados em JVM a cada build. */
object WgConfig {
    /** 0.0.0.0/0 menos 10/8, 172.16/12, 192.168/16, 169.254/16, 127/8, 100.64/10 e 224/3. */
    val PUBLIC_V4 = ("0.0.0.0/5, 8.0.0.0/7, 11.0.0.0/8, 12.0.0.0/6, 16.0.0.0/4, 32.0.0.0/3, 64.0.0.0/3, " +
        "96.0.0.0/6, 100.0.0.0/10, 100.128.0.0/9, 101.0.0.0/8, 102.0.0.0/7, 104.0.0.0/5, 112.0.0.0/5, 120.0.0.0/6, " +
        "124.0.0.0/7, 126.0.0.0/8, 128.0.0.0/3, 160.0.0.0/5, 168.0.0.0/8, 169.0.0.0/9, 169.128.0.0/10, 169.192.0.0/11, " +
        "169.224.0.0/12, 169.240.0.0/13, 169.248.0.0/14, 169.252.0.0/15, 169.255.0.0/16, 170.0.0.0/7, 172.0.0.0/12, " +
        "172.32.0.0/11, 172.64.0.0/10, 172.128.0.0/9, 173.0.0.0/8, 174.0.0.0/7, 176.0.0.0/4, 192.0.0.0/9, " +
        "192.128.0.0/11, 192.160.0.0/13, 192.169.0.0/16, 192.170.0.0/15, 192.172.0.0/14, 192.176.0.0/12, " +
        "192.192.0.0/10, 193.0.0.0/8, 194.0.0.0/7, 196.0.0.0/6, 200.0.0.0/5, 208.0.0.0/4").split(", ")

    fun isPrivateV4(ip: String): Boolean {
        val p = ip.split('.').mapNotNull { it.toIntOrNull() }
        if (p.size != 4) return false
        return p[0] == 10 || (p[0] == 192 && p[1] == 168) || (p[0] == 172 && p[1] in 16..31)
    }

    /** Troca "AllowedIPs = 0.0.0.0/0" por todas as faixas públicas (mantém a rede local fora do túnel). */
    fun sanitize(raw: String): String {
        val dns = Regex("(?im)^\\s*DNS\\s*=\\s*(.*)$").findAll(raw)
            .flatMap { it.groupValues[1].split(',').asSequence() }
            .map { it.trim() }.filter { isPrivateV4(it) }.toList()
        val allowed = Regex("^(\\s*AllowedIPs\\s*=\\s*)(.*)$", RegexOption.IGNORE_CASE)
        return raw.lines().joinToString("\n") { line ->
            val m = allowed.find(line) ?: return@joinToString line
            val out = mutableListOf<String>()
            for (item in m.groupValues[2].split(',').map { it.trim() }.filter { it.isNotEmpty() }) {
                when (item) {
                    "0.0.0.0/0" -> { out += PUBLIC_V4; dns.forEach { out += "$it/32" } }
                    "::/0" -> out += "2000::/3"
                    else -> out += item
                }
            }
            m.groupValues[1] + out.joinToString(", ")
        }
    }

}
