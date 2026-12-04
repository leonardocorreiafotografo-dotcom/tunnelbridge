package com.tunnelbridge.host

import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import com.tunnelbridge.AppState
import com.tunnelbridge.HostInfo
import com.tunnelbridge.NetUtils
import com.tunnelbridge.Notif
import com.tunnelbridge.Session
import com.tunnelbridge.license.LicenseManager
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit

/** Aparelho A: serviço em primeiro plano com SOCKS5 + canal de controle. */
class HostService : Service() {

    companion object {
        const val ACTION_START = "com.tunnelbridge.HOST_START"
        const val ACTION_STOP = "com.tunnelbridge.HOST_STOP"
        const val SOCKS_PORT = 10808
        const val CTL_PORT = 10809

        fun start(ctx: Context) {
            val i = Intent(ctx, HostService::class.java).setAction(ACTION_START)
            if (Build.VERSION.SDK_INT >= 26) ctx.startForegroundService(i) else ctx.startService(i)
        }

        fun stop(ctx: Context) {
            ctx.startService(Intent(ctx, HostService::class.java).setAction(ACTION_STOP))
        }
    }

    private var socks: Socks5Server? = null
    private var control: ControlServer? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var ticker: ScheduledExecutorService? = null
    private var lastIps: List<String> = emptyList()

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        AccessStore.init(this)
        LicenseManager.init(this)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            shutdown()
            return START_NOT_STICKY
        }
        Notif.startFg(this, Notif.ID_HOST, notif("Iniciando gateway…"))
        if (!LicenseManager.canHost(this)) {
            AppState.log("Gateway não iniciado: sem licença ativa neste aparelho")
            shutdown(); return START_NOT_STICKY
        }
        if (socks == null) startServers()
        return START_STICKY
    }

    private fun notif(text: String) = Notif.build(
        this, "TunnelBridge — Aparelho A (Gateway)", text,
        Intent(this, HostService::class.java).setAction(ACTION_STOP)
    )

    private fun startServers() {
        try {
            val s = bindWithRetry { p -> Socks5Server(p) { u, pw -> AccessStore.allowed(u, pw) }.also { it.start() } }
            val c = bindWithRetry(CTL_PORT) { p -> ControlServer(p, s.port).also { it.start() } }
            socks = s; control = c
        } catch (e: Exception) {
            AppState.log("Gateway: não foi possível abrir as portas: ${e.message}")
            shutdown(); return
        }

        wakeLock = (getSystemService(POWER_SERVICE) as PowerManager)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "TunnelBridge:host").apply {
                setReferenceCounted(false); acquire()
            }

        refreshSession(force = true)
        AppState.hostRunning.value = true
        AppState.log("Gateway ativo: SOCKS5 :${socks!!.port}, controle :${control!!.port}")

        val creator = LicenseManager.isCreator(this)
        var ticks = 0
        ticker = Executors.newSingleThreadScheduledExecutor().also {
            it.scheduleWithFixedDelay({
                try {
                    if (!creator) {
                        if (ticks++ % 900 == 0) LicenseManager.syncTime() // a cada ~30 min
                        if (LicenseManager.state() != LicenseManager.State.ACTIVE) {
                            AppState.log("Licença vencida — gateway desligado. Insira um novo código.")
                            shutdown()
                            return@scheduleWithFixedDelay
                        }
                    }
                    socks?.let { s ->
                        AppState.hostStats.value = s.stats()
                        val cut = s.enforce { code ->
                            val a = AccessStore.find(code)
                            a?.deviceId != null && AccessStore.problem(a, a.deviceId) == null
                        }
                        cut.forEach { AppState.log("Conexões encerradas: código ${AccessStore.pretty(it)} expirou ou foi cancelado") }
                    }
                    refreshSession(force = false)
                } catch (_: Exception) { }
            }, 2, 2, TimeUnit.SECONDS)
        }
    }

    /** Recalcula IPs do hotspot (ex.: hotspot ligado depois) e atualiza o QR. */
    private fun refreshSession(force: Boolean) {
        val ips = NetUtils.hostCandidateIps()
        if (!force && ips == lastIps) return
        lastIps = ips
        val s = Session(ips, socks!!.port, control!!.port, Build.MODEL)
        AppState.hostInfo.value = HostInfo(s, s.toJson())
        if (ips.isEmpty()) {
            AppState.log("Gateway: nenhum IP local encontrado — ative o Hotspot")
            Notif.update(this, Notif.ID_HOST, notif("Ative o Hotspot para gerar o QR Code"))
        } else {
            AppState.log("Gateway: IPs detectados ${ips.joinToString()}")
            Notif.update(this, Notif.ID_HOST, notif("Ativo em ${ips.first()} — aguardando Aparelho B"))
        }
    }

    private fun <T> bindWithRetry(base: Int = SOCKS_PORT, make: (Int) -> T): T {
        var last: Exception? = null
        for (i in 0 until 6) {
            try { return make(base + i * 10) } catch (e: Exception) { last = e }
        }
        throw last ?: IllegalStateException("porta indisponível")
    }

    @Synchronized
    private fun shutdown() {
        ticker?.shutdown(); ticker = null
        control?.stop(); control = null
        socks?.stop(); socks = null
        try { if (wakeLock?.isHeld == true) wakeLock?.release() } catch (_: Exception) { }
        wakeLock = null
        AppState.hostRunning.value = false
        AppState.hostInfo.value = null
        AppState.log("Gateway parado")
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        if (socks != null) shutdown()
        super.onDestroy()
    }
}
