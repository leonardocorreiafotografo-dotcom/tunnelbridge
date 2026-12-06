package com.tunnelbridge.host

import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import com.tunnelbridge.AppState
import com.tunnelbridge.DeviceView
import com.tunnelbridge.HostInfo
import com.tunnelbridge.I18n
import com.tunnelbridge.NetUtils
import com.tunnelbridge.Notif
import com.tunnelbridge.Session
import com.tunnelbridge.license.LicenseManager
import com.tunnelbridge.t
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit

/** Base (Aparelho A): serviço em primeiro plano com SOCKS5 + canal de controle. */
class HostService : Service() {

    companion object {
        const val ACTION_START = "com.tunnelbridge.HOST_START"
        const val ACTION_STOP = "com.tunnelbridge.HOST_STOP"
        const val SOCKS_PORT = 10808
        const val CTL_PORT = 10809

        fun start(ctx: Context) {
            ctx.startForegroundService(Intent(ctx, HostService::class.java).setAction(ACTION_START))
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
    private var lastKey = ""
    private var lastFam = false
    private var lastNotif = ""
    private var ticks = 0
    private var trialMode = false
    private var trialBase = 0L
    private var alerted = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        I18n.init(this)
        Pairing.init(this)
        LicenseManager.init(this)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            shutdown(null)
            return START_NOT_STICKY
        }
        Notif.startFg(this, Notif.ID_HOST, notif(t("notif.host.starting")))
        if (socks == null) {
            val mode = LicenseManager.prepareHostStart(this)
            if (mode == LicenseManager.Mode.NONE) {
                shutdown(t("log.host.noLicense"))
                return START_NOT_STICKY
            }
            trialMode = mode == LicenseManager.Mode.TRIAL
            startServers()
        }
        return START_STICKY
    }

    private fun notif(text: String) = Notif.build(
        this, t("notif.host.title"), text,
        Intent(this, HostService::class.java).setAction(ACTION_STOP)
    )

    private fun startServers() {
        val epoch = System.currentTimeMillis()
        try {
            val s = bindWithRetry(SOCKS_PORT) { p -> Socks5Server(p) { u, pw -> Pairing.allowed(u, pw) }.also { it.start() } }
            socks = s
            control = bindWithRetry(CTL_PORT) { p -> ControlServer(p, s.port, epoch).also { it.start() } }
        } catch (e: Exception) {
            AppState.log(t("log.host.bindFail", e.message ?: ""))
            shutdown(null)
            return
        }

        wakeLock = (getSystemService(POWER_SERVICE) as PowerManager)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "TunnelBridge:host").apply {
                setReferenceCounted(false); acquire()
            }

        trialBase = LicenseManager.trialBytes.value
        alerted = false
        ticks = 0
        AppState.dataAlert.value = false
        AppState.hostNotice.value = null
        AppState.chat.value = emptyList()
        lastIps = emptyList(); lastKey = ""; lastNotif = ""
        if (com.tunnelbridge.vpn.BaseVpn.wanted.value) com.tunnelbridge.vpn.BaseVpn.start(this)
        refreshSession(true)
        AppState.hostRunning.value = true
        AppState.log(t("log.host.ports", socks!!.port, control!!.port))

        ticker = Executors.newSingleThreadScheduledExecutor().also {
            it.scheduleWithFixedDelay({
                try { tick() } catch (_: Exception) { }
            }, 2, 2, TimeUnit.SECONDS)
        }
    }

    private fun tick() {
        val s = socks ?: return
        val c = control ?: return
        ticks++

        val st = s.stats()
        AppState.hostStats.value = st
        AppState.blockOutbound = com.tunnelbridge.vpn.BaseVpn.wanted.value &&
            com.tunnelbridge.vpn.BaseVpn.state.value != com.tunnelbridge.vpn.BaseVpn.State.ON

        // derruba quem foi desconectado pela Base, ficou fora do limite ou com QR antigo
        val cut = s.enforce { u -> Pairing.allowed(u, Pairing.key()) }
        cut.forEach { u ->
            val name = Pairing.devices.value.firstOrNull { it.deviceId == u }?.name ?: c.seen[u]?.name ?: u.take(6)
            AppState.log(t("log.host.cut", name))
        }

        // painel de aparelhos
        val us = s.userStats()
        val map = LinkedHashMap<String, DeviceView>()
        for (p in Pairing.devices.value) {
            val sn = c.seen[p.deviceId]
            val u = us[p.deviceId]
            map[p.deviceId] = DeviceView(
                p.deviceId, sn?.name ?: p.name, sn?.ip ?: u?.ip ?: "",
                sn?.since ?: 0L, sn?.lastSeen ?: 0L, u?.up?.get() ?: 0L, u?.down?.get() ?: 0L
            )
        }
        c.seen.keys.filter { map[it] == null }.forEach { c.seen.remove(it) }
        AppState.devices.value = map

        // licença / teste
        if (!LicenseManager.isCreator(this) && ticks % 900 == 1) LicenseManager.syncTime()
        if (trialMode) {
            val used = trialBase + st.bytesUp + st.bytesDown
            LicenseManager.setTrialBytes(used)
            if (used >= LicenseManager.TRIAL_BYTES) {
                LicenseManager.endTrial()
                shutdown(t("log.host.trialData"))
                return
            }
        }
        if (LicenseManager.mode(this) == LicenseManager.Mode.NONE) {
            if (trialMode) LicenseManager.endTrial()
            shutdown(if (trialMode) t("log.host.trialEnded") else t("log.host.expired"))
            return
        }

        // alerta de consumo
        val total = st.bytesUp + st.bytesDown
        val limitMb = getSharedPreferences("tb", MODE_PRIVATE).getInt("alertMb", 1024)
        if (!alerted && total >= limitMb * 1024L * 1024L) {
            alerted = true
            AppState.dataAlert.value = true
            val size = NetUtils.human(total)
            AppState.log(t("log.alert", size))
            Notif.alert(this, t("notif.alert.title"), t("notif.alert.text", size))
        }

        refreshSession(false)
    }

    /** Recalcula os IPs (hotspot/Bluetooth/USB ligados ou desligados) e atualiza o QR. */
    private fun refreshSession(force: Boolean) {
        val s = socks ?: return
        val c = control ?: return
        val ips = NetUtils.hostCandidateIps()
        val key = Pairing.key()
        val fam = getSharedPreferences("tb", MODE_PRIVATE).getBoolean("family", false)
        if (force || ips != lastIps || key != lastKey || fam != lastFam) {
            lastIps = ips
            lastKey = key
            lastFam = fam
            val ses = Session(Pairing.baseId(), key, ips, s.port, c.port, Build.MODEL, fam)
            AppState.hostInfo.value = HostInfo(ses, ses.toJson())
            if (ips.isEmpty()) AppState.log(t("log.host.noIp")) else AppState.log(t("log.host.ips", ips.joinToString()))
        }
        val text = if (ips.isEmpty()) t("notif.host.noIp")
        else t("notif.host.active", ips.first(), Pairing.devices.value.size, Pairing.limit())
        if (text != lastNotif) {
            lastNotif = text
            Notif.update(this, Notif.ID_HOST, notif(text))
        }
    }

    private fun <T> bindWithRetry(base: Int, make: (Int) -> T): T {
        var last: Exception? = null
        for (i in 0 until 6) {
            try { return make(base + i * 10) } catch (e: Exception) { last = e }
        }
        throw last ?: IllegalStateException("port")
    }

    @Synchronized
    private fun shutdown(reason: String?) {
        ticker?.shutdown(); ticker = null
        control?.stop(); control = null
        socks?.stop(); socks = null
        try { if (wakeLock?.isHeld == true) wakeLock?.release() } catch (_: Exception) { }
        wakeLock = null
        AppState.hostRunning.value = false
        AppState.blockOutbound = false
        com.tunnelbridge.vpn.BaseVpn.stop(this)
        AppState.hostInfo.value = null
        AppState.devices.value = emptyMap()
        if (reason != null) {
            AppState.hostNotice.value = reason
            AppState.log(reason)
        }
        AppState.log(t("log.host.stopped"))
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        if (socks != null) shutdown(null)
        super.onDestroy()
    }
}
