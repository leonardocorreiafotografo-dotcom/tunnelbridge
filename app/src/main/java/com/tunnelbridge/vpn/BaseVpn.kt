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

    private fun prefs(ctx: Context) = ctx.getSharedPreferences("tb", Context.MODE_PRIVATE)

    fun init(ctx: Context) {
        hasConfig.value = prefs(ctx).contains("vpnConf")
        wanted.value = prefs(ctx).getBoolean("vpnWanted", false)
    }

    fun setWanted(ctx: Context, on: Boolean) {
        prefs(ctx).edit().putBoolean("vpnWanted", on).apply()
        wanted.value = on
    }

    /** Valida e guarda a configuração. Devolve null se ok, ou o texto do erro. */
    fun saveConfig(ctx: Context, raw: String): String? {
        val txt = raw.trim()
        if (txt.length > 20_000) return t("vpn.err.big")
        return try {
            Config.parse(BufferedReader(StringReader(WgConfig.sanitize(txt))))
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
                val cfg = Config.parse(BufferedReader(StringReader(WgConfig.sanitize(raw))))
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
