package com.tunnelnet.license

import android.content.Context
import org.json.JSONObject
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL

/**
 * Avisos leves e opcionais ao servidor: app instalado, teste grátis iniciado/terminado,
 * e um sinal periódico de "em uso agora". Usado só pro painel de administração mostrar
 * estatísticas — nunca afeta o funcionamento do app. Se não tiver rede, falha calada.
 */
object Telemetry {
    private const val PREFS = "tn_telemetry"
    private const val KEY_INSTALLED_SENT = "installedSent"

    private fun send(deviceId: String, event: String) {
        try {
            val c = URL(PurchaseApi.baseUrl + "/telemetry").openConnection() as HttpURLConnection
            try {
                c.requestMethod = "POST"
                c.doOutput = true
                c.connectTimeout = 8_000
                c.readTimeout = 8_000
                c.setRequestProperty("Content-Type", "application/json; charset=utf-8")
                val body = JSONObject().put("deviceId", deviceId).put("event", event)
                OutputStreamWriter(c.outputStream, Charsets.UTF_8).use { it.write(body.toString()) }
                c.inputStream.use { it.readBytes() } // só pra completar a requisição
            } finally { c.disconnect() }
        } catch (_: Exception) {
            // Sem rede, servidor fora do ar, etc. — não afeta o app, só não some pro painel.
        }
    }

    /** Chamar uma vez, cedo na inicialização do app — só manda de verdade na primeira vez. */
    fun pingInstalledOnce(ctx: Context, deviceId: String) {
        val p = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (p.getBoolean(KEY_INSTALLED_SENT, false)) return
        Thread { send(deviceId, "installed"); p.edit().putBoolean(KEY_INSTALLED_SENT, true).apply() }.start()
    }

    fun trialStarted(deviceId: String) = Thread { send(deviceId, "trial_started") }.start()

    fun trialEnded(deviceId: String) = Thread { send(deviceId, "trial_ended") }.start()

    /** Chamar periodicamente enquanto a Base está no ar (já rodando fora da thread principal). */
    fun heartbeat(deviceId: String) = send(deviceId, "heartbeat")
}
