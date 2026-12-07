package com.tunnelnet

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat

object Notif {
    const val CHANNEL = "tunnelnet"
    const val CHANNEL_ALERT = "tunnelnet_alert"
    const val ID_HOST = 101
    const val ID_CLIENT = 102
    const val ID_ALERT = 103
    const val ID_MESH = 104
    const val ID_SHARE = 105

    fun ensureChannel(ctx: Context) {
        val nm = ctx.getSystemService(NotificationManager::class.java)
        if (nm.getNotificationChannel(CHANNEL) == null) {
            nm.createNotificationChannel(NotificationChannel(CHANNEL, "TunnelNet", NotificationManager.IMPORTANCE_LOW))
        }
        if (nm.getNotificationChannel(CHANNEL_ALERT) == null) {
            nm.createNotificationChannel(NotificationChannel(CHANNEL_ALERT, "TunnelNet alerts", NotificationManager.IMPORTANCE_HIGH))
        }
    }

    private fun openIntent(ctx: Context): PendingIntent = PendingIntent.getActivity(
        ctx, 0, Intent(ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
    )

    fun build(ctx: Context, title: String, text: String, stopIntent: Intent): Notification {
        ensureChannel(ctx)
        val stop = PendingIntent.getService(
            ctx, 1, stopIntent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        return NotificationCompat.Builder(ctx, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat)
            .setContentTitle(title)
            .setContentText(text)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(openIntent(ctx))
            .addAction(0, t("notif.stop"), stop)
            .build()
    }

    fun alert(ctx: Context, title: String, text: String) {
        ensureChannel(ctx)
        val n = NotificationCompat.Builder(ctx, CHANNEL_ALERT)
            .setSmallIcon(R.drawable.ic_stat)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setAutoCancel(true)
            .setContentIntent(openIntent(ctx))
            .build()
        try { ctx.getSystemService(NotificationManager::class.java).notify(ID_ALERT, n) } catch (_: Exception) { }
    }

    private val seen = LinkedHashSet<String>()

    /**
     * Notificação de mensagem, chamar atenção ou "tocar aparelho". Uma notificação por remetente
     * (empilham em vez de se substituírem). A mesma mensagem que chega pelo Wi-Fi e pela malha só
     * notifica uma vez. Mensagem comum só notifica com o app em segundo plano; chamar atenção e
     * tocar aparelho notificam sempre. O som/vibração do chamar atenção é do [Alerts] (5 s), então
     * a notificação dele é silenciosa e some sozinha.
     */
    @Synchronized
    fun incoming(ctx: Context?, uid: String, from: String, text: String, kind: String) {
        val c = ctx ?: return
        if (uid.isNotEmpty()) {
            if (!seen.add(uid)) return
            if (seen.size > 200) seen.remove(seen.first())
        }
        val attention = kind == "buzz" || kind == "ring"
        if (!attention && AppState.appVisible) return
        val body = when (kind) {
            "buzz" -> "\uD83D\uDD14 " + t("notif.buzz") + if (text.isNotBlank() && text != "\uD83D\uDD14") " — $text" else ""
            "ring" -> "\uD83D\uDCF3 " + t("notif.ring")
            "photo" -> "\uD83D\uDCF7 " + t("notif.photo")
            else -> text.ifBlank { "\uD83D\uDCF7 " + t("notif.photo") }
        }
        ensureChannel(c)
        val b = NotificationCompat.Builder(c, CHANNEL_ALERT)
            .setSmallIcon(R.drawable.ic_stat)
            .setContentTitle(from.ifBlank { "TunnelNet" })
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setCategory(NotificationCompat.CATEGORY_MESSAGE)
            .setAutoCancel(true)
            .setContentIntent(openIntent(c))
        if (attention) b.setSilent(true).setTimeoutAfter(if (kind == "buzz") Alerts.BUZZ_MS else 8000L)
        val id = 2000 + ((from + if (attention) "#a" else "").hashCode() and 0x7FF)
        try { c.getSystemService(NotificationManager::class.java).notify(id, b.build()) } catch (_: Exception) { }
    }

    fun startFg(service: Service, id: Int, n: Notification) {
        val type = if (Build.VERSION.SDK_INT >= 34) ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE else 0
        ServiceCompat.startForeground(service, id, n, type)
    }

    fun update(ctx: Context, id: Int, n: Notification) {
        try { ctx.getSystemService(NotificationManager::class.java).notify(id, n) } catch (_: Exception) { }
    }
}
