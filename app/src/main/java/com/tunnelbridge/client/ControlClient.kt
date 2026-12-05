package com.tunnelbridge.client

import android.annotation.SuppressLint
import android.content.Context
import android.os.Build
import android.provider.Settings
import com.tunnelbridge.AppState
import com.tunnelbridge.ChatMsg
import com.tunnelbridge.ClientStats
import com.tunnelbridge.Session
import com.tunnelbridge.t
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/** Recusa definitiva da Base: "key", "removed", "full". */
class AccessDenied(val code: String) : Exception(code)

/** Cliente do canal de controle (cliente -> Base). */
object ControlClient {

    val deviceName: String get() = "${Build.MANUFACTURER} ${Build.MODEL}"

    /** Identificação estável do aparelho (vincula a vaga a este celular). */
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

    fun post(ip: String, s: Session, path: String, body: JSONObject = JSONObject(), timeoutMs: Int = 4000): JSONObject {
        body.put("key", s.key).put("deviceId", AppState.deviceId).put("device", deviceName)
            .put("since", AppState.clientLastChat)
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
            if (code == 403) throw AccessDenied(j.optString("err", "denied"))
            if (code != 200) throw IllegalStateException(t("err.busy"))
            merge(j)
            return j
        } finally {
            c.disconnect()
        }
    }

    private fun merge(j: JSONObject) {
        val epoch = j.optLong("epoch", 0L)
        val a = j.optJSONArray("messages")
        val list = if (a == null) emptyList() else (0 until a.length()).map {
            val o = a.getJSONObject(it)
            ChatMsg(o.getInt("id"), o.optString("from"), o.optString("text"), o.optLong("time"))
        }
        AppState.mergeClientChat(epoch, list)
    }

    /** Procura a Base nos IPs do QR e nos gateways das redes locais. */
    fun findHost(s: Session, extra: List<String>, fresh: Boolean): String? {
        val list = (s.ips + extra).filter { it.isNotBlank() }.distinct()
        for (ip in list) {
            try {
                post(ip, s, "/hello", JSONObject().put("fresh", fresh), timeoutMs = 2500)
                return ip
            } catch (e: AccessDenied) {
                throw e
            } catch (_: Exception) {
                AppState.log(t("log.hello.fail", ip))
            }
        }
        return null
    }

    fun ping(ip: String, s: Session, st: ClientStats) {
        post(ip, s, "/ping", JSONObject().put("stats", JSONObject().put("txBytes", st.txBytes).put("rxBytes", st.rxBytes)))
    }

    private fun target(): Pair<String, Session> {
        val s = AppState.clientSession.value ?: throw IllegalStateException(t("client.noSession"))
        val ip = AppState.clientHostIp.value ?: throw IllegalStateException(t("client.notFound"))
        return ip to s
    }

    /** Envia mensagem ao chat em grupo (chamar fora da thread principal). */
    fun sendChat(text: String) {
        val (ip, s) = target()
        post(ip, s, "/send", JSONObject().put("type", "chat").put("text", text), timeoutMs = 5000)
    }

    /** Envia link do mini navegador; a Base abre e devolve status/título. */
    fun sendLink(url: String, title: String): JSONObject {
        val (ip, s) = target()
        return post(ip, s, "/send", JSONObject().put("type", "link").put("url", url).put("title", title), timeoutMs = 5000)
    }

    fun denyText(code: String): String = when (code) {
        "full" -> t("deny.full")
        "removed" -> t("deny.removed")
        "key" -> t("deny.key")
        else -> t("deny.other")
    }
}
