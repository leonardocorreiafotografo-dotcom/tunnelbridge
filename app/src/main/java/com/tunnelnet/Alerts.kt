package com.tunnelnet

import android.content.Context
import android.media.AudioAttributes
import android.media.Ringtone
import android.media.RingtoneManager
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.os.Handler
import android.os.Looper

/** Vibração e toque para "chamar atenção" e "tocar aparelho" (funciona também com a tela bloqueada). */
object Alerts {
    private var app: Context? = null
    private var ringtone: Ringtone? = null
    private val h = Handler(Looper.getMainLooper())

    fun init(ctx: Context) { app = ctx.applicationContext; AppState.notifCtx = app }

    @Suppress("DEPRECATION")
    private fun vibrator(): Vibrator? {
        val c = app ?: return null
        return if (Build.VERSION.SDK_INT >= 31)
            (c.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager)?.defaultVibrator
        else c.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
    }

    @Suppress("DEPRECATION")
    private fun vibrate(pattern: LongArray) {
        try {
            val v = vibrator() ?: return
            if (Build.VERSION.SDK_INT >= 26) v.vibrate(VibrationEffect.createWaveform(pattern, -1))
            else v.vibrate(pattern, -1)
        } catch (_: Exception) { }
    }

    private val recentBuzz = LinkedHashSet<String>()

    /** Como [buzz], mas ignora a mesma mensagem (mesmo id) que chega pelo Wi-Fi e pela malha. */
    @Synchronized
    fun buzzOnce(uid: String) {
        if (uid.isNotEmpty()) {
            if (!recentBuzz.add(uid)) return
            if (recentBuzz.size > 60) recentBuzz.remove(recentBuzz.first())
        }
        buzz()
    }

    /** Chamar atenção: vibração + toque, exatamente 5 segundos e para sozinho. */
    fun buzz() {
        vibrate(longArrayOf(0, 400, 225, 400, 225, 400, 225, 400, 225, 400, 225, 400, 225, 400, 225, 400, 225))
        play(RingtoneManager.TYPE_NOTIFICATION, BUZZ_MS)
    }

    const val BUZZ_MS = 5000L

    /** Tocar aparelho (achar celular): alarme + vibração por ~8 s. */
    fun ring() {
        vibrate(longArrayOf(0, 600, 300, 600, 300, 600, 300, 600, 300, 600))
        play(RingtoneManager.TYPE_ALARM, 8000)
    }

    private fun play(type: Int, ms: Long) {
        val c = app ?: return
        try {
            ringtone?.stop()
            val uri = RingtoneManager.getDefaultUri(type) ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE)
            val r = RingtoneManager.getRingtone(c, uri) ?: return
            if (Build.VERSION.SDK_INT >= 21) {
                r.audioAttributes = AudioAttributes.Builder()
                    .setUsage(if (type == RingtoneManager.TYPE_ALARM) AudioAttributes.USAGE_ALARM else AudioAttributes.USAGE_NOTIFICATION)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build()
            }
            ringtone = r
            r.play()
            h.postDelayed({ try { r.stop() } catch (_: Exception) { } }, ms)
        } catch (_: Exception) { }
    }
}
