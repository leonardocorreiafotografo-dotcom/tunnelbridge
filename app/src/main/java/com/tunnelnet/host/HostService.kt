package com.tunnelnet.host

import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import com.tunnelnet.AppState
import com.tunnelnet.DeviceView
import com.tunnelnet.HostInfo
import com.tunnelnet.I18n
import com.tunnelnet.NetUtils
import com.tunnelnet.Notif
import com.tunnelnet.Session
import com.tunnelnet.license.LicenseManager
import com.tunnelnet.t
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit

/** Base (Aparelho A): serviço em primeiro plano com SOCKS5 + canal de controle. */
class HostService : Service() {

    companion object {
        const val ACTION_START = "com.tunnelnet.HOST_START"
        const val ACTION_STOP = "com.tunnelnet.HOST_STOP"
        const val SOCKS_PORT = 10808
        const val CTL_PORT = 10809

        fun start(ctx: Context) {
            if (!com.tunnelnet.IntegrityGuard.check(ctx)) {
                AppState.log("Base bloqueada: " + com.tunnelnet.IntegrityGuard.reason)
                return
            }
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

    // Limite diário de tráfego: soma TODOS os aparelhos conectados, pra parecer sempre o
    // consumo de um único celular (e não de uma casa inteira puxando internet o dia todo).
    private var curDay = 0
    private var dayBaseBytes = 0L
    private var dayRolloverTotal = 0L

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        com.tunnelnet.AppInit.ensure(this)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            shutdown(null)
            return START_NOT_STICKY
        }
        com.tunnelnet.Alerts.init(this)
        Notif.startFg(this, Notif.ID_HOST, notif(t("notif.host.starting")))
        if (socks == null) {
            if (!com.tunnelnet.Group.has()) {
                shutdown(t("base.noGroup"))
                return START_NOT_STICKY
            }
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
            val s = bindWithRetry(SOCKS_PORT) { p -> Socks5Server(p) { u, pw -> Pairing.socksAllowed(u, pw) }.also { it.start() } }
            socks = s
            control = bindWithRetry(CTL_PORT) { p -> ControlServer(p, s.port, epoch).also { it.start() } }
        } catch (e: Exception) {
            AppState.log(t("log.host.bindFail", e.message ?: ""))
            shutdown(null)
            return
        }

        wakeLock = (getSystemService(POWER_SERVICE) as PowerManager)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "TunnelNet:host").apply {
                setReferenceCounted(false); acquire()
            }

        trialBase = LicenseManager.trialBytes.value
        alerted = false
        ticks = 0
        AppState.dataAlert.value = false
        AppState.dailyCapHit.value = false
        AppState.hostNotice.value = null

        val dayPrefs = getSharedPreferences("tb", MODE_PRIVATE)
        val today = (System.currentTimeMillis() / 86_400_000L).toInt()
        val storedDay = dayPrefs.getInt("dailyDay", today)
        dayBaseBytes = if (storedDay == today) dayPrefs.getLong("dailyUsedBytes", 0L) else 0L
        curDay = today
        dayRolloverTotal = 0L
        dayPrefs.edit().putInt("dailyDay", today).putLong("dailyUsedBytes", dayBaseBytes).apply()
        AppState.dailyUsedBytes.value = dayBaseBytes
        AppState.chat.value = emptyList()
        lastIps = emptyList(); lastKey = ""; lastNotif = ""
        refreshSession(true)
        AppState.hostRunning.value = true
        getSharedPreferences("tb", MODE_PRIVATE).edit().putBoolean("hostWanted", true).apply()
        if (com.tunnelnet.mesh.MeshManager.isActive()) com.tunnelnet.mesh.MeshManager.presenceNow()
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

        // reveza a internet: entre os pareados ativos agora (respondendo nos últimos 15s),
        // os mais recentes ficam com a vaga de internet; quem desconecta libera pro próximo
        val now0 = System.currentTimeMillis()
        Pairing.netAllowedIds = Pairing.devices.value
            .mapNotNull { d -> c.seen[d.deviceId]?.let { d.deviceId to it.lastSeen } }
            .filter { (_, lastSeen) -> now0 - lastSeen < 15_000 }
            .sortedByDescending { (_, lastSeen) -> lastSeen }
            .take(Pairing.netLimit())
            .map { (id, _) -> id }
            .toSet()

        // derruba quem foi desconectado pela Base, ficou fora do limite, com QR antigo
        // ou perdeu a vaga de internet no rodízio
        val cut = s.enforce { u -> Pairing.allowed(u, Pairing.key()) && Pairing.netAllowed(u) }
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
        if (ticks % 150 == 1) com.tunnelnet.license.Telemetry.heartbeat(LicenseManager.deviceId) // ~5 min; "em uso agora" no painel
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

        // limite diário de tráfego (soma de todos os aparelhos, reseta à meia-noite)
        val total = st.bytesUp + st.bytesDown
        val prefs = getSharedPreferences("tb", MODE_PRIVATE)
        val today = (System.currentTimeMillis() / 86_400_000L).toInt()
        if (today != curDay) {
            curDay = today
            dayBaseBytes = 0L
            dayRolloverTotal = total
            alerted = false
        }
        val usedToday = dayBaseBytes + (total - dayRolloverTotal)
        AppState.dailyUsedBytes.value = usedToday
        prefs.edit().putInt("dailyDay", curDay).putLong("dailyUsedBytes", usedToday).apply()

        val capMb = prefs.getInt("dailyCapMb", 2048)
        if (capMb > 0 && usedToday >= capMb * 1024L * 1024L) {
            AppState.dailyCapHit.value = true
            shutdown(t("log.host.dailyCap", NetUtils.human(usedToday)))
            return
        }

        val limitMb = prefs.getInt("alertMb", 1024)
        if (!alerted && usedToday >= limitMb * 1024L * 1024L) {
            alerted = true
            AppState.dataAlert.value = true
            val size = NetUtils.human(usedToday)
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
        getSharedPreferences("tb", MODE_PRIVATE).edit().putBoolean("hostWanted", false).apply()
        if (com.tunnelnet.mesh.MeshManager.isActive()) com.tunnelnet.mesh.MeshManager.presenceNow()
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
