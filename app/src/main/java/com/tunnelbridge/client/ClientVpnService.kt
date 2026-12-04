package com.tunnelbridge.client

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.VpnService
import android.net.wifi.WifiManager
import android.os.Build
import android.os.ParcelFileDescriptor
import android.os.PowerManager
import com.tunnelbridge.AppState
import com.tunnelbridge.ClientStats
import com.tunnelbridge.NetUtils
import com.tunnelbridge.Notif
import com.tunnelbridge.Session
import hev.htproxy.TProxyService
import org.json.JSONObject
import java.io.File

/**
 * Aparelho B: VPN por aplicativo. Só WhatsApp, WhatsApp Business, Instagram e o
 * próprio app (mini navegador) entram no túnel; o tráfego vai via tun2socks
 * (hev-socks5-tunnel) até o SOCKS5 do Aparelho A.
 */
class ClientVpnService : VpnService() {

    companion object {
        const val ACTION_START = "com.tunnelbridge.VPN_START"
        const val ACTION_STOP = "com.tunnelbridge.VPN_STOP"
        const val EXTRA_SESSION = "session"
        const val MTU = 8500

        val TARGET_APPS = listOf(
            "com.whatsapp" to "WhatsApp",
            "com.whatsapp.w4b" to "WhatsApp Business",
            "com.instagram.android" to "Instagram",
            "com.android.chrome" to "Chrome",
            "com.sec.android.app.sbrowser" to "Samsung Internet",
        )

        fun start(ctx: Context, s: Session) {
            val i = Intent(ctx, ClientVpnService::class.java)
                .setAction(ACTION_START).putExtra(EXTRA_SESSION, s.toJson())
            ctx.startForegroundService(i)
        }

        fun stop(ctx: Context) {
            ctx.startService(Intent(ctx, ClientVpnService::class.java).setAction(ACTION_STOP))
        }
    }

    @Volatile private var running = false
    private var tun: ParcelFileDescriptor? = null
    private var worker: Thread? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null
    private var tunnelIp: String? = null
    private var nativeOk = true

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            shutdown("Desconectado pelo usuário")
            return START_NOT_STICKY
        }
        val session = Session.parse(intent?.getStringExtra(EXTRA_SESSION))
            ?: AppState.clientSession.value
            ?: Session.parse(getSharedPreferences("tb", MODE_PRIVATE).getString("session", null))
        Notif.startFg(this, Notif.ID_CLIENT, notif("Conectando ao Aparelho A…"))
        if (session == null) {
            shutdown("Sem sessão — leia o QR Code"); return START_NOT_STICKY
        }
        AppState.clientSession.value = session
        ControlClient.initDeviceId(this)
        if (AppState.clientCode.value.isBlank()) {
            AppState.clientCode.value = getSharedPreferences("tb", MODE_PRIVATE).getString("code", "") ?: ""
        }
        if (AppState.clientCode.value.isBlank()) {
            shutdown("Digite o código de acesso"); return START_NOT_STICKY
        }
        if (!running) {
            running = true
            acquireLocks()
            AppState.clientRunning.value = true
            worker = Thread({ loop(session) }, "tb-client").also { it.start() }
        }
        return START_STICKY
    }

    private fun notif(text: String) = Notif.build(
        this, "TunnelBridge — Aparelho B (Cliente)", text,
        Intent(this, ClientVpnService::class.java).setAction(ACTION_STOP)
    )

    private fun status(s: String, connected: Boolean) {
        AppState.clientStatus.value = s
        AppState.clientConnected.value = connected
        Notif.update(this, Notif.ID_CLIENT, notif(s))
    }

    /** Laço principal: localizar A, subir túnel, heartbeat e reconexão automática. */
    private fun loop(s: Session) {
        var failures = 0
        var waitMs = 2000L
        while (running) {
            try {
                if (tunnelIp == null) {
                    status("Procurando o Aparelho A…", false)
                    val gw = NetUtils.wifiGateway(this)
                    val ip = ControlClient.findHost(s, listOfNotNull(gw))
                    if (ip == null) {
                        status("Aparelho A não encontrado — verifique o Wi‑Fi do Hotspot", false)
                        sleep(waitMs); waitMs = (waitMs * 2).coerceAtMost(15_000); continue
                    }
                    waitMs = 2000
                    AppState.clientHostIp.value = ip
                    if (!startTunnel(s, ip)) { running = false; break }
                    tunnelIp = ip
                    failures = 0
                    status("Conectado a ${s.hostName} ($ip)", true)
                }

                // heartbeat
                val st = stats()
                AppState.clientStats.value = st
                val body = JSONObject().put(
                    "stats", JSONObject().put("txBytes", st.txBytes).put("rxBytes", st.rxBytes)
                )
                val r = ControlClient.post(tunnelIp!!, s, "/ping", body)
                val msgs = r.optJSONArray("messages")
                if (msgs != null) for (i in 0 until msgs.length()) {
                    AppState.clientInboxAdd("Do A: ${msgs.optString(i)}")
                    AppState.log("Mensagem recebida do A")
                }
                if (failures > 0) {
                    AppState.log("Canal de controle restabelecido")
                    status("Conectado a ${s.hostName} ($tunnelIp)", true)
                }
                failures = 0
                sleep(5000)
            } catch (e: AccessDenied) {
                AppState.log("Acesso recusado: ${e.message}")
                status(e.message ?: "Acesso recusado", false)
                running = false
                break
            } catch (e: IllegalStateException) {
                AppState.log("Erro: ${e.message}")
                status(e.message ?: "Erro", false)
                sleep(5000)
            } catch (e: Exception) {
                failures++
                status("Sem resposta do A — reconectando ($failures)…", false)
                AppState.log("Heartbeat falhou ($failures): ${e.javaClass.simpleName}")
                if (failures >= 4) {
                    // O A pode ter mudado de IP (hotspot reiniciado): procura de novo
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
            .setSession("TunnelBridge")
            .setMtu(MTU)
            .addAddress("198.18.0.1", 32)
            .addAddress("fc00::1", 128)
            .addDnsServer("1.1.1.1")
            .addDnsServer("8.8.8.8")
            .addRoute("::", 0)
        // Toda a internet, exceto o IP do Aparelho A (evita loop do próprio túnel)
        for ((net, prefix) in NetUtils.routesExcluding(hostIp)) b.addRoute(net, prefix)

        val included = mutableListOf<String>()
        for ((pkg, label) in TARGET_APPS) {
            try {
                packageManager.getPackageInfo(pkg, 0)
                b.addAllowedApplication(pkg); included += label
            } catch (_: PackageManager.NameNotFoundException) {
                AppState.log("$label não instalado — ignorado")
            }
        }
        b.addAllowedApplication(packageName); included += "Mini Navegador"
        AppState.clientApps.value = included
        if (Build.VERSION.SDK_INT >= 29) b.setMetered(false)

        val fd = try { b.establish() } catch (e: Exception) {
            AppState.log("Falha ao criar VPN: ${e.message}"); null
        }
        if (fd == null) {
            status("Permissão de VPN negada ou revogada", false)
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
              username: '${AppState.clientCode.value}'
              password: '${AppState.deviceId}'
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
            val ok = TProxyService.TProxyStartService(cfg.absolutePath, fd.fd)
            AppState.log("Túnel ativo via $hostIp:${s.socksPort} (${included.joinToString()})" + if (!ok) " [aviso: start=false]" else "")
            true
        } catch (e: Throwable) {
            nativeOk = false
            AppState.log("Engine tun2socks indisponível: ${e.message}")
            status("Erro: engine tun2socks não carregou", false)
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
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "TunnelBridge:client").apply {
                setReferenceCounted(false); acquire()
            }
        try {
            val wm = applicationContext.getSystemService(WIFI_SERVICE) as WifiManager
            @Suppress("DEPRECATION")
            val mode = if (Build.VERSION.SDK_INT >= 29) WifiManager.WIFI_MODE_FULL_LOW_LATENCY
            else WifiManager.WIFI_MODE_FULL_HIGH_PERF
            wifiLock = wm.createWifiLock(mode, "TunnelBridge:wifi").apply {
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
        AppState.clientConnected.value = false
        AppState.clientStatus.value = reason
        AppState.clientHostIp.value = null
        AppState.log("Cliente: $reason")
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onRevoke() {
        shutdown("VPN revogada pelo sistema/usuário")
    }

    override fun onDestroy() {
        if (running) shutdown("Serviço encerrado")
        super.onDestroy()
    }
}
