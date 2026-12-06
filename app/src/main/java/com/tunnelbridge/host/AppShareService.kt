package com.tunnelbridge.host

import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.IBinder
import android.os.PowerManager
import com.tunnelbridge.Notif
import com.tunnelbridge.t
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit

/**
 * Serviço em primeiro plano para "Enviar o app" (AppShare). Sem isto, o servidor HTTP que
 * entrega o APK roda só enquanto a tela do app fica aberta: se ela apaga ou o usuário troca
 * de tela (p.ex. para mostrar o QR à câmera de outro celular), o Android pode suspender a
 * rede em segundo plano e o download do B trava no meio.
 */
class AppShareService : Service() {
    companion object {
        const val ACTION_STOP = "com.tunnelbridge.SHARE_STOP"

        fun start(ctx: Context) {
            ctx.startForegroundService(Intent(ctx, AppShareService::class.java))
        }

        fun stop(ctx: Context) {
            ctx.startService(Intent(ctx, AppShareService::class.java).setAction(ACTION_STOP))
        }
    }

    private var wakeLock: PowerManager.WakeLock? = null
    private var ticker: ScheduledExecutorService? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            shutdown()
            return START_NOT_STICKY
        }
        Notif.startFg(this, Notif.ID_SHARE, notif())
        if (!AppShare.start(this)) {
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return START_NOT_STICKY
        }
        if (wakeLock == null) {
            wakeLock = (getSystemService(POWER_SERVICE) as PowerManager)
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "TunnelBridge:share")
                .apply { setReferenceCounted(false); acquire(16 * 60_000L) }
        }
        if (ticker == null) {
            ticker = Executors.newSingleThreadScheduledExecutor().also {
                it.scheduleWithFixedDelay({
                    try {
                        AppShare.refresh()
                        if (!AppShare.running.value) shutdown()
                        else Notif.update(this, Notif.ID_SHARE, notif())
                    } catch (_: Exception) { }
                }, 2, 2, TimeUnit.SECONDS)
            }
        }
        return START_STICKY
    }

    private fun notif() = Notif.build(
        this, t("share.notif.title"),
        t("share.notif.text", AppShare.downloads.value),
        Intent(this, AppShareService::class.java).setAction(ACTION_STOP),
    )

    private fun shutdown() {
        AppShare.stop()
        try { wakeLock?.release() } catch (_: Exception) { }
        wakeLock = null
        ticker?.shutdownNow()
        ticker = null
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        AppShare.stop()
        try { wakeLock?.release() } catch (_: Exception) { }
        ticker?.shutdownNow()
        super.onDestroy()
    }
}
