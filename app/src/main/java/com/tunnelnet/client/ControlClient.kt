package com.tunnelnet.client

import android.annotation.SuppressLint
import android.content.Context
import android.content.SharedPreferences
import android.os.Build
import android.provider.Settings
import com.tunnelnet.Alerts
import com.tunnelnet.AppState
import com.tunnelnet.Peer
import com.tunnelnet.ChatMsg
import com.tunnelnet.ClientStats
import com.tunnelnet.Session
import com.tunnelnet.t
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/** Recusa definitiva da Base: "key", "removed", "full". */
class AccessDenied(val code: String) : Exception(code)

/** Cliente do canal de controle (cliente -> Base). */
object ControlClient {

    private var appCtx: Context? = null
    private var prefsRef: SharedPreferences? = null

    /** Sinal Wi-Fi atual em dBm (null se não estiver em Wi-Fi ou sem dado). */
    @Suppress("DEPRECATION")
    private fun wifiRssi(): Int? = try {
        val wm = appCtx?.getSystemService(Context.WIFI_SERVICE) as? android.net.wifi.WifiManager
        val r = wm?.connectionInfo?.rssi
        if (r != null && r in -120..-1) r else null
    } catch (_: Exception) { null }

    /**
     * Apelido escolhido pela pessoa (até 40 caracteres) — aparece no chat e na lista de
     * aparelhos conectados da Base. Se vazio, usa o modelo do aparelho como antes.
     */
    var nickname: String
        get() = prefsRef?.getString("nickname", "") ?: ""
        set(value) {
            prefsRef?.edit()?.putString("nickname", value.trim().take(40))?.apply()
            AppState.deviceName = deviceName
        }

    val deviceName: String get() = nickname.ifBlank { "${Build.MANUFACTURER} ${Build.MODEL}" }

    /** Identificação estável do aparelho (vincula a vaga a este celular). */
    @SuppressLint("HardwareIds")
    fun initDeviceId(ctx: Context) {
        Alerts.init(ctx)
        appCtx = ctx.applicationContext
        val p = ctx.getSharedPreferences("tb", Context.MODE_PRIVATE)
        prefsRef = p
        AppState.deviceName = deviceName
        if (AppState.deviceId.isNotBlank()) return
        var id = p.getString("deviceId", null)
        if (id.isNullOrBlank()) {
            id = Settings.Secure.getString(ctx.contentResolver, Settings.Secure.ANDROID_ID)
                ?.takeIf { it.isNotBlank() && it != "9774d56d682e549c" }
                ?: java.util.UUID.randomUUID().toString().replace("-", "")
            p.edit().putString("deviceId", id).apply()
        }
        AppState.deviceId = id!!
    }

    /** Pedido à Base. Vai e volta cifrado com a chave do grupo ([com.tunnelnet.ChannelCrypto]). */
    fun post(ip: String, s: Session, path: String, body: JSONObject = JSONObject(), timeoutMs: Int = 4000): JSONObject {
        appCtx?.let { if (!com.tunnelnet.IntegrityGuard.trustworthy(it)) throw IllegalStateException(t("err.busy")) }
        body.put("deviceId", AppState.deviceId).put("device", deviceName)
            .put("since", AppState.clientLastChat)
            .put("pk", com.tunnelnet.Identity.pub)
        val loc = AppState.myLoc.value
        if (com.tunnelnet.mesh.MeshManager.locMode() == 2 && loc != null && System.currentTimeMillis() - loc.time < 5 * 60_000L) {
            body.put("la", Math.round(loc.latitude * 1e6) / 1e6).put("lo", Math.round(loc.longitude * 1e6) / 1e6).put("ac", loc.accuracy.toInt())
        }
        val cc = com.tunnelnet.ChannelCrypto(s.key)
        val wire = JSONObject().put("e", cc.sealJson(body))
        val c = URL("http://$ip:${s.ctlPort}$path").openConnection() as HttpURLConnection
        try {
            c.connectTimeout = timeoutMs
            c.readTimeout = timeoutMs + 6000
            c.requestMethod = "POST"
            c.doOutput = true
            c.useCaches = false
            c.setRequestProperty("Content-Type", "application/json; charset=utf-8")
            c.outputStream.use { it.write(wire.toString().toByteArray(Charsets.UTF_8)) }
            val code = c.responseCode
            val txt = (if (code >= 400) c.errorStream else c.inputStream)?.use { String(it.readBytes(), Charsets.UTF_8) } ?: "{}"
            val outer = try { JSONObject(txt) } catch (_: Exception) { JSONObject() }
            if (code == 403) throw AccessDenied(outer.optString("err", "denied"))
            if (code != 200) throw IllegalStateException(t("err.busy"))
            val j = cc.openJson(outer.optString("e")) ?: throw IllegalStateException(t("err.busy"))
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
            ChatMsg(o.getInt("id"), o.optString("from"), o.optString("text"), o.optLong("time"),
                o.optString("photo").ifBlank { null }, o.optString("kind", "text"), o.optString("uid"),
                o.optString("to"), o.optString("fromId"))
        }
        AppState.mergeClientChat(epoch, list)
        j.optJSONArray("peers")?.let { pa ->
            AppState.clientPeers.value = (0 until pa.length()).map {
                val o = pa.getJSONObject(it)
                Peer(o.getString("id"), o.optString("name"), if (o.has("rssi")) o.optInt("rssi") else null, o.optBoolean("online"))
            }
            AppState.clientPeers.value.filter { it.online }.forEach { p -> com.tunnelnet.Group.touch(p.id, p.name) }
        }
        j.optJSONObject("self")?.let { sp ->
            val id = sp.optString("id")
            if (id.isNotBlank()) com.tunnelnet.Group.onPresence(
                id, sp.optString("name"), sp.optString("pk").ifBlank { null }, sp.optBoolean("base", true),
                if (sp.has("la")) sp.optDouble("la") else null, if (sp.has("lo")) sp.optDouble("lo") else null,
                if (sp.has("ac")) sp.optInt("ac") else null, 0, "wifi",
            )
        }
        if (j.optBoolean("ring")) { Alerts.ring(); com.tunnelnet.Notif.incoming(AppState.notifCtx, "", "TunnelNet", "", "ring") }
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

    @Volatile var lastRtt: Long = -1
    fun ping(ip: String, s: Session, st: ClientStats) {
        val t0 = System.currentTimeMillis()
        val body = JSONObject().put("rtt", lastRtt)
        wifiRssi()?.let { body.put("rssi", it) }
        post(ip, s, "/ping", body.put("stats", JSONObject().put("txBytes", st.txBytes).put("rxBytes", st.rxBytes)))
        lastRtt = System.currentTimeMillis() - t0
        AppState.clientRtt.value = lastRtt
    }

    /** Envia foto (JPEG já reduzido) ao grupo (ou, se `to` vier preenchido, só a esse aparelho) via Base. */
    fun sendPhoto(b64: String, caption: String, uid: String = "", to: String = "") {
        val (ip, s) = target()
        post(ip, s, "/send", JSONObject().put("type", "photo").put("photo", b64).put("text", caption).put("uid", uid).put("to", to), timeoutMs = 20000)
    }

    /** Baixa uma foto do grupo na Base (chamar fora da thread principal). */
    fun fetchPhoto(photoId: String): ByteArray? = try {
        val (ip, s) = target()
        val cc = com.tunnelnet.ChannelCrypto(s.key)
        val body = JSONObject().put("id", photoId).put("deviceId", AppState.deviceId).put("device", deviceName)
        val c = URL("http://$ip:${s.ctlPort}/photo").openConnection() as HttpURLConnection
        try {
            c.connectTimeout = 4000; c.readTimeout = 15000
            c.requestMethod = "POST"; c.doOutput = true; c.useCaches = false
            c.setRequestProperty("Content-Type", "application/json; charset=utf-8")
            c.outputStream.use { it.write(JSONObject().put("e", cc.sealJson(body)).toString().toByteArray(Charsets.UTF_8)) }
            if (c.responseCode == 200) c.inputStream.use { cc.open(it.readBytes()) } else null
        } finally { c.disconnect() }
    } catch (_: Exception) { null }

    /** Envelope de conversa privada (já cifrado de ponta a ponta) para a Base repassar. */
    fun sendEnvelope(env: String, uid: String, to: String) {
        val (ip, s) = target()
        post(ip, s, "/send", JSONObject().put("type", "e2e").put("text", env).put("uid", uid).put("to", to), timeoutMs = 5000)
    }

    fun sendBuzz(text: String, uid: String = "", to: String = "") {
        val (ip, s) = target()
        post(ip, s, "/send", JSONObject().put("type", "buzz").put("text", text).put("uid", uid).put("to", to))
    }

    /** Faz outro aparelho (ou a Base, target = "base") tocar e vibrar. */
    fun sendRing(target: String) {
        val (ip, s) = target()
        post(ip, s, "/send", JSONObject().put("type", "ring").put("target", target))
    }

    private fun target(): Pair<String, Session> {
        val s = AppState.clientSession.value ?: throw IllegalStateException(t("client.noSession"))
        val ip = AppState.clientHostIp.value ?: throw IllegalStateException(t("client.notFound"))
        return ip to s
    }

    /** Envia mensagem ao chat em grupo, ou privada (preenchendo `to` com o deviceId do destinatário
     * ou "base"), pela Base (chamar fora da thread principal). */
    fun sendChat(text: String, uid: String = "", to: String = "") {
        val (ip, s) = target()
        post(ip, s, "/send", JSONObject().put("type", "chat").put("text", text).put("uid", uid).put("to", to), timeoutMs = 5000)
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
