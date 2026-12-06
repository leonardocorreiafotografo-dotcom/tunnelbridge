package com.tunnelbridge.vpn

import android.content.Context
import android.net.VpnService
import com.tunnelbridge.AppState
import com.tunnelbridge.NetUtils
import com.tunnelbridge.t
import com.wireguard.android.backend.GoBackend
import com.wireguard.android.backend.Tunnel
import com.wireguard.config.Config
import kotlinx.coroutines.flow.MutableStateFlow
import java.io.BufferedReader
import java.io.StringReader

/**
 * VPN da Base (WireGuard): leva para um servidor de VPN todo o tráfego que sai da Base,
 * inclusive o dos aparelhos conectados. A rede local (hotspot, Bluetooth, USB) fica FORA do túnel,
 * para o canal Base<->aparelhos continuar funcionando.
 */
object BaseVpn {
    enum class State { OFF, STARTING, ON, ERROR }

    val state = MutableStateFlow(State.OFF)
    val detail = MutableStateFlow("")
    val hasConfig = MutableStateFlow(false)
    /** O dono quer usar a VPN junto com a Base. Se estiver ligado e a VPN cair, a Base bloqueia o tráfego (sem vazar pela rede do local). */
    val wanted = MutableStateFlow(false)

    @Volatile private var backend: GoBackend? = null

    private val tunnel = object : Tunnel {
        override fun getName() = "tbbase"
        override fun onStateChange(newState: Tunnel.State) {
            if (newState == Tunnel.State.DOWN && state.value == State.ON) state.value = State.OFF
        }
    }

    /** 0.0.0.0/0 menos 10/8, 172.16/12, 192.168/16, 169.254/16, 127/8, 100.64/10 e 224/3. */
    private val PUBLIC_V4 = ("0.0.0.0/5, 8.0.0.0/7, 11.0.0.0/8, 12.0.0.0/6, 16.0.0.0/4, 32.0.0.0/3, 64.0.0.0/3, " +
        "96.0.0.0/6, 100.0.0.0/10, 100.128.0.0/9, 101.0.0.0/8, 102.0.0.0/7, 104.0.0.0/5, 112.0.0.0/5, 120.0.0.0/6, " +
        "124.0.0.0/7, 126.0.0.0/8, 128.0.0.0/3, 160.0.0.0/5, 168.0.0.0/8, 169.0.0.0/9, 169.128.0.0/10, 169.192.0.0/11, " +
        "169.224.0.0/12, 169.240.0.0/13, 169.248.0.0/14, 169.252.0.0/15, 169.255.0.0/16, 170.0.0.0/7, 172.0.0.0/12, " +
        "172.32.0.0/11, 172.64.0.0/10, 172.128.0.0/9, 173.0.0.0/8, 174.0.0.0/7, 176.0.0.0/4, 192.0.0.0/9, " +
        "192.128.0.0/11, 192.160.0.0/13, 192.169.0.0/16, 192.170.0.0/15, 192.172.0.0/14, 192.176.0.0/12, " +
        "192.192.0.0/10, 193.0.0.0/8, 194.0.0.0/7, 196.0.0.0/6, 200.0.0.0/5, 208.0.0.0/4").split(", ")

    private fun prefs(ctx: Context) = ctx.getSharedPreferences("tb", Context.MODE_PRIVATE)

    fun init(ctx: Context) {
        hasConfig.value = prefs(ctx).contains("vpnConf")
        wanted.value = prefs(ctx).getBoolean("vpnWanted", false)
    }

    fun setWanted(ctx: Context, on: Boolean) {
        prefs(ctx).edit().putBoolean("vpnWanted", on).apply()
        wanted.value = on
    }

    private fun isPrivateV4(ip: String): Boolean {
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

    /** Valida e guarda a configuração. Devolve null se ok, ou o texto do erro. */
    fun saveConfig(ctx: Context, raw: String): String? {
        val txt = raw.trim()
        if (txt.length > 20_000) return t("vpn.err.big")
        return try {
            Config.parse(BufferedReader(StringReader(sanitize(txt))))
            prefs(ctx).edit().putString("vpnConf", txt).apply()
            hasConfig.value = true
            null
        } catch (e: Exception) {
            t("vpn.err.invalid") + (e.message?.let { ": $it" } ?: "")
        }
    }

    fun clear(ctx: Context) {
        stop(ctx)
        prefs(ctx).edit().remove("vpnConf").putBoolean("vpnWanted", false).apply()
        hasConfig.value = false
        wanted.value = false
    }

    @Synchronized
    fun start(ctx: Context) {
        if (state.value == State.ON || state.value == State.STARTING) return
        val raw = prefs(ctx).getString("vpnConf", null) ?: return
        if (VpnService.prepare(ctx) != null) {
            state.value = State.ERROR
            detail.value = t("vpn.needPerm")
            AppState.log(t("vpn.needPerm"))
            return
        }
        state.value = State.STARTING
        detail.value = ""
        val app = ctx.applicationContext
        Thread {
            try {
                val b = backend ?: GoBackend(app).also { backend = it }
                val cfg = Config.parse(BufferedReader(StringReader(sanitize(raw))))
                b.setState(tunnel, Tunnel.State.UP, cfg)
                state.value = State.ON
                AppState.log(t("vpn.log.on"))
            } catch (e: Exception) {
                state.value = State.ERROR
                detail.value = e.message ?: "erro"
                AppState.log(t("vpn.log.fail", e.message ?: ""))
            }
        }.start()
    }

    fun stop(ctx: Context) {
        if (state.value == State.OFF) return
        Thread {
            try { backend?.setState(tunnel, Tunnel.State.DOWN, null) } catch (_: Exception) { }
            state.value = State.OFF
            detail.value = ""
            AppState.log(t("vpn.log.off"))
        }.start()
    }

    /** Atualiza o texto de status (último handshake e bytes). */
    fun refresh() {
        if (state.value != State.ON) return
        try {
            val st = backend?.getStatistics(tunnel) ?: return
            var hs = 0L
            for (k in st.peers()) hs = maxOf(hs, st.peer(k)?.latestHandshakeEpochMillis() ?: 0L)
            val age = if (hs == 0L) t("vpn.nohs") else t("vpn.hs", ((System.currentTimeMillis() - hs) / 1000).coerceAtLeast(0))
            detail.value = t("vpn.stats", age, NetUtils.human(st.totalTx()), NetUtils.human(st.totalRx()))
        } catch (_: Exception) { }
    }
}
