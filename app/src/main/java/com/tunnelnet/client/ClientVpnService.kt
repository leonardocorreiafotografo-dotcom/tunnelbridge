package com.tunnelnet.client

import android.content.Context
import android.content.Intent
import android.net.VpnService
import android.net.wifi.WifiManager
import android.os.Build
import android.os.ParcelFileDescriptor
import android.os.PowerManager
import com.tunnelnet.AppState
import com.tunnelnet.ClientStats
import com.tunnelnet.I18n
import com.tunnelnet.NetUtils
import com.tunnelnet.Notif
import com.tunnelnet.Session
import com.tunnelnet.t
import hev.htproxy.TProxyService
import java.io.File

/**
 * Cliente: VPN do aparelho inteiro. Todo o tráfego vai via tun2socks (hev-socks5-tunnel)
 * até o SOCKS5 da Base. O DNS é resolvido pela própria Base (mapdns), usando a rede dela.
 * Reconecta sozinho quando Wi‑Fi, hotspot ou internet caem e voltam.
 */
class ClientVpnService : VpnService() {

    companion object {
        const val ACTION_START = "com.tunnelnet.VPN_START"
        const val ACTION_STOP = "com.tunnelnet.VPN_STOP"
        const val EXTRA_SESSION = "session"
        const val EXTRA_FRESH = "fresh"
        const val MTU = 8500

        /** Modo "essencial" (padrão): grupo pequeno e comum de apps que a maioria das
         * pessoas usa todo dia — mensagem, foto/vídeo curto, navegador, e-mail, mapa.
         * Qualquer outro app do aparelho fica de fora até o usuário liberar "todos os apps". */
        val ESSENTIAL_APPS = listOf(
            "com.whatsapp", "com.whatsapp.w4b",           // WhatsApp / Business
            "com.instagram.android",                       // Instagram
            "com.facebook.katana", "com.facebook.orca",     // Facebook / Messenger
            "com.android.chrome", "org.mozilla.firefox",    // navegador
            "com.google.android.gm",                        // e-mail (Gmail)
            "com.google.android.apps.maps",                 // mapas
        )

        fun start(ctx: Context, s: Session, fresh: Boolean) {
            if (!com.tunnelnet.IntegrityGuard.check(ctx)) {
                AppState.log("Cliente bloqueado: " + com.tunnelnet.IntegrityGuard.reason)
                return
            }
            val i = Intent(ctx, ClientVpnService::class.java)
                .setAction(ACTION_START).putExtra(EXTRA_SESSION, s.toJson()).putExtra(EXTRA_FRESH, fresh)
            ctx.startForegroundService(i)
        }

        fun stop(ctx: Context) {
            ctx.startService(Intent(ctx, ClientVpnService::class.java).setAction(ACTION_STOP))
        }
    }

    @Volatile private var running = false
    @Volatile private var fresh = false
    private var tun: ParcelFileDescriptor? = null
    private var worker: Thread? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null
    private var tunnelIp: String? = null
    private var nativeOk = true

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            shutdown(t("client.disconnected.user"))
            return START_NOT_STICKY
        }
        com.tunnelnet.AppInit.ensure(this)
        val prefs = getSharedPreferences("tb", MODE_PRIVATE)
        val session = Session.parse(intent?.getStringExtra(EXTRA_SESSION))
            ?: AppState.clientSession.value
            ?: Session.parse(prefs.getString("session", null))
        Notif.startFg(this, Notif.ID_CLIENT, notif(t("client.searching")))
        if (session == null) {
            shutdown(t("client.noSession")); return START_NOT_STICKY
        }
        val i = intent
        if (i != null && i.hasExtra(EXTRA_FRESH)) {
            fresh = i.getBooleanExtra(EXTRA_FRESH, false)
            prefs.edit().putBoolean("fresh", fresh).apply()
        } else {
            fresh = prefs.getBoolean("fresh", false)
        }
        AppState.clientSession.value = session
        if (!running) {
            running = true
            acquireLocks()
            AppState.clientRunning.value = true
            prefs.edit().putBoolean("clientWanted", true).apply()
            worker = Thread({ loop(session) }, "tb-client").also { it.start() }
        }
        return START_STICKY
    }

    private fun notif(text: String) = Notif.build(
        this, t("notif.client.title"), text,
        Intent(this, ClientVpnService::class.java).setAction(ACTION_STOP)
    )

    private fun status(s: String, connected: Boolean) {
        AppState.clientStatus.value = s
        AppState.clientConnected.value = connected
        Notif.update(this, Notif.ID_CLIENT, notif(s))
    }

    private fun loop(s: Session) {
        var failures = 0
        var waitMs = 2000L
        val prefs = getSharedPreferences("tb", MODE_PRIVATE)
        while (running) {
            try {
                if (tunnelIp == null) {
                    status(t("client.searching"), false)
                    val gateways = NetUtils.localGateways(this)
                    val tried = (s.ips + gateways).filter { it.isNotBlank() }.distinct()
                    val ip = ControlClient.findHost(s, gateways, fresh)
                    if (ip == null) {
                        status(if (tried.isEmpty()) t("client.notFound.none") else t("client.notFound.ips", tried.joinToString()), false)
                        sleep(waitMs); waitMs = (waitMs * 2).coerceAtMost(15_000); continue
                    }
                    waitMs = 2000
                    if (fresh) { fresh = false; prefs.edit().putBoolean("fresh", false).apply() }
                    AppState.clientHostIp.value = ip
                    if (!startTunnel(s, ip)) { running = false; break }
                    tunnelIp = ip
                    failures = 0
                    AppState.clientSince.value = System.currentTimeMillis()
                    status(t("client.connected", s.hostName, ip), true)
                }

                val st = stats()
                AppState.clientStats.value = st
                ControlClient.ping(tunnelIp!!, s, st)
                if (failures > 0) {
                    AppState.log(t("client.restored"))
                    status(t("client.connected", s.hostName, tunnelIp!!), true)
                }
                failures = 0
                sleep(4000)
            } catch (e: AccessDenied) {
                val msg = ControlClient.denyText(e.code)
                AppState.log(msg)
                status(msg, false)
                running = false
                break
            } catch (e: IllegalStateException) {
                AppState.log(e.message ?: "")
                status(e.message ?: "", false)
                sleep(5000)
            } catch (e: Exception) {
                failures++
                status(t("client.noResponse", failures), false)
                if (failures >= 3) {
                    // Base mudou de rede/IP ou foi desligada: procura de novo, sem perder o pareamento
                    stopTunnel()
                    tunnelIp = null
                    failures = 0
                }
                sleep(3000)
            }
        }
        if (AppState.clientRunning.value) shutdown(AppState.clientStatus.value)
    }

    private fun startTunnel(s: Session, hostIp: String): Boolean {
        val b = Builder()
            .setSession("TunnelNet")
            .setMtu(MTU)
            .addAddress("198.18.0.1", 32)
            .addAddress("fc00::1", 128)
            .addDnsServer("198.18.0.2")
            .addRoute("::", 0)
        // Toda a internet, exceto o IP da Base (evita loop do próprio túnel)
        for ((net, prefix) in NetUtils.routesExcluding(hostIp)) b.addRoute(net, prefix)
        if (Build.VERSION.SDK_INT >= 29) b.setMetered(false)
        // Padrão (modo "essencial"): só um grupo pequeno de apps comuns passa pela Base —
        // deixa o consumo parecido com o de um celular normal. "Todos os apps" é escolha
        // explícita do usuário, com aviso de risco antes de ligar.
        if (getSharedPreferences("tb", MODE_PRIVATE).getString("trafficMode", "essential") != "all") {
            var n = 0
            for (pkg in ESSENTIAL_APPS) {
                try { b.addAllowedApplication(pkg); n++ } catch (_: Exception) { }
            }
            try { b.addAllowedApplication(packageName) } catch (_: Exception) { }
            AppState.log(t("log.traffic.essential", n))
        } else {
            AppState.log(t("log.traffic.all"))
        }

        val fd = try { b.establish() } catch (e: Exception) {
            AppState.log(t("log.vpnFail", e.message ?: "")); null
        }
        if (fd == null) {
            status(t("client.vpnDenied"), false)
            return false
        }
        tun = fd

        val cfg = File(cacheDir, "hev.yml")
        cfg.writeText(
            """
            tunnel:
              mtu: $MTU
              ipv4: 198.18.0.1
              ipv6: 'fc00::1'
            socks5:
              port: ${s.socksPort}
              address: '$hostIp'
              udp: 'udp'
              username: '${AppState.deviceId}'
              password: '${com.tunnelnet.ChannelCrypto.socksPassword(s.key, AppState.deviceId)}'
            mapdns:
              address: 198.18.0.2
              port: 53
              network: 100.64.0.0
              netmask: 255.192.0.0
              cache-size: 10000
            misc:
              task-stack-size: 81920
              connect-timeout: 10000
              tcp-read-write-timeout: 300000
              udp-read-write-timeout: 60000
              log-file: stderr
              log-level: warn
            """.trimIndent() + "\n"
        )
        return try {
            TProxyService.TProxyStartService(cfg.absolutePath, fd.fd)
            AppState.log(t("log.tunnel", hostIp, s.socksPort))
            true
        } catch (e: Throwable) {
            nativeOk = false
            AppState.log(t("client.engineFail") + " " + (e.message ?: ""))
            status(t("client.engineFail"), false)
            false
        }
    }

    private fun stopTunnel() {
        if (nativeOk) try { TProxyService.TProxyStopService() } catch (_: Throwable) { }
        try { tun?.close() } catch (_: Exception) { }
        tun = null
    }

    private fun stats(): ClientStats = try {
        val a = TProxyService.TProxyGetStats()
        if (a != null && a.size >= 4) ClientStats(a[0], a[1], a[2], a[3]) else ClientStats()
    } catch (_: Throwable) { ClientStats() }

    private fun acquireLocks() {
        wakeLock = (getSystemService(POWER_SERVICE) as PowerManager)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "TunnelNet:client").apply {
                setReferenceCounted(false); acquire()
            }
        try {
            val wm = applicationContext.getSystemService(WIFI_SERVICE) as WifiManager
            @Suppress("DEPRECATION")
            val mode = if (Build.VERSION.SDK_INT >= 29) WifiManager.WIFI_MODE_FULL_LOW_LATENCY
            else WifiManager.WIFI_MODE_FULL_HIGH_PERF
            wifiLock = wm.createWifiLock(mode, "TunnelNet:wifi").apply {
                setReferenceCounted(false); acquire()
            }
        } catch (_: Exception) { }
    }

    private fun sleep(ms: Long) {
        try { Thread.sleep(ms) } catch (_: InterruptedException) { }
    }

    @Synchronized
    private fun shutdown(reason: String) {
        running = false
        worker?.interrupt()
        stopTunnel()
        tunnelIp = null
        try { if (wakeLock?.isHeld == true) wakeLock?.release() } catch (_: Exception) { }
        try { if (wifiLock?.isHeld == true) wifiLock?.release() } catch (_: Exception) { }
        AppState.clientRunning.value = false
        getSharedPreferences("tb", MODE_PRIVATE).edit().putBoolean("clientWanted", false).apply()
        AppState.clientConnected.value = false
        AppState.clientStatus.value = reason
        AppState.clientHostIp.value = null
        AppState.clientSince.value = null
        AppState.log(reason)
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onRevoke() {
        shutdown(t("client.revoked"))
    }

    override fun onDestroy() {
        if (running) shutdown(t("client.ended"))
        super.onDestroy()
    }
}
