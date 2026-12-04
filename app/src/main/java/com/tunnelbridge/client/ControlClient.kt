package com.tunnelbridge.client

import android.annotation.SuppressLint
import android.content.Context
import android.os.Build
import android.provider.Settings
import com.tunnelbridge.AppState
import com.tunnelbridge.Session
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/** Recusa definitiva do Aparelho A (código inválido, expirado, cancelado, usado em outro aparelho). */
class AccessDenied(msg: String) : Exception(msg)

/** Cliente do canal de controle (B -> A). */
object ControlClient {

    /** Identificação estável do aparelho (vincula o código a este celular). */
    @SuppressLint("HardwareIds")
    fun initDeviceId(ctx: Context) {
        if (AppState.deviceId.isNotBlank()) return
        val p = ctx.getSharedPreferences("tb", Context.MODE_PRIVATE)
        var id = p.getString("deviceId", null)
        if (id.isNullOrBlank()) {
            id = Settings.Secure.getString(ctx.contentResolver, Settings.Secure.ANDROID_ID)
                ?.takeIf { it.isNotBlank() && it != "9774d56d682e549c" }
                ?: java.util.UUID.randomUUID().toString().replace("-", "")
            p.edit().putString("deviceId", id).apply()
        }
        AppState.deviceId = id!!
    }

    val deviceName: String get() = "${Build.MANUFACTURER} ${Build.MODEL}"

    fun post(ip: String, s: Session, path: String, body: JSONObject = JSONObject(), timeoutMs: Int = 4000): JSONObject {
        body.put("code", AppState.clientCode.value).put("deviceId", AppState.deviceId).put("device", deviceName)
        val c = URL("http://$ip:${s.ctlPort}$path").openConnection() as HttpURLConnection
        try {
            c.connectTimeout = timeoutMs
            c.readTimeout = timeoutMs + 6000
            c.requestMethod = "POST"
            c.doOutput = true
            c.useCaches = false
            c.setRequestProperty("Content-Type", "application/json; charset=utf-8")
            c.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
            val code = c.responseCode
            val txt = (if (code >= 400) c.errorStream else c.inputStream)?.use { String(it.readBytes(), Charsets.UTF_8) } ?: "{}"
            val j = try { JSONObject(txt) } catch (_: Exception) { JSONObject() }
            if (code == 403) throw AccessDenied(j.optString("erro", "Acesso recusado"))
            if (code == 429 || code == 400) throw IllegalStateException(j.optString("erro", "HTTP $code"))
            if (code != 200) throw IllegalStateException("HTTP $code")
            return j
        } finally {
            c.disconnect()
        }
    }

    /** Testa cada IP candidato e devolve o primeiro que responde ao /hello. */
    fun findHost(s: Session, extra: List<String>): String? {
        val list = (s.ips + extra).filter { it.isNotBlank() }.distinct()
        for (ip in list) {
            try {
                val r = post(ip, s, "/hello", timeoutMs = 2500)
                if (r.optBoolean("ok")) {
                    val end = r.optLong("end")
                    if (end > 0) AppState.clientAccess.value =
                        "${r.optString("label")} · válido até " +
                            java.text.SimpleDateFormat("dd/MM/yyyy HH:mm", java.util.Locale("pt", "BR")).format(java.util.Date(end))
                    return ip
                }
            } catch (e: AccessDenied) {
                throw e
            } catch (e: IllegalStateException) {
                AppState.log("Controle: $ip → ${e.message}")
            } catch (_: Exception) {
                AppState.log("Controle: $ip não respondeu")
            }
        }
        return null
    }

    /** Envia link/texto ao A (chamar fora da thread principal). */
    fun send(type: String, url: String, title: String, text: String): JSONObject {
        val s = AppState.clientSession.value ?: throw IllegalStateException("Sem sessão — leia o QR Code")
        val ip = AppState.clientHostIp.value ?: throw IllegalStateException("Aparelho A não encontrado")
        val body = JSONObject().put("type", type).put("url", url).put("title", title).put("text", text)
        return post(ip, s, "/send", body, timeoutMs = 5000)
    }
}
