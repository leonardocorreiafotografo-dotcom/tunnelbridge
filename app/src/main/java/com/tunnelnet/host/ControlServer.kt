package com.tunnelnet.host

import android.os.Build
import com.tunnelnet.AppState
import com.tunnelnet.t
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URL
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

/** Último contato de um aparelho com a Base. */
data class Seen(val name: String, val ip: String, val since: Long, val lastSeen: Long)

/**
 * Canal de controle (HTTP/JSON local) da Base.
 *  POST /hello -> pareia ou reconecta (chave do QR + ID do aparelho)
 *  POST /ping  -> sinal de vida + mensagens do chat
 *  POST /send  -> mensagem de chat ou link do mini navegador
 */
class ControlServer(val port: Int, private val socksPort: Int, private val epoch: Long) {
    @Volatile private var running = false
    private var server: ServerSocket? = null
    private val pool = Executors.newCachedThreadPool()
    private val fails = ConcurrentHashMap<String, Pair<Int, Long>>()
    val seen = ConcurrentHashMap<String, Seen>()

    fun start() {
        val ss = ServerSocket()
        ss.reuseAddress = true
        ss.bind(InetSocketAddress(port), 64)
        server = ss
        running = true
        pool.execute {
            while (running) {
                try {
                    val s = ss.accept()
                    pool.execute { handle(s) }
                } catch (_: Exception) { }
            }
        }
    }

    fun stop() {
        running = false
        try { server?.close() } catch (_: Exception) { }
        pool.shutdownNow()
    }

    private fun handle(s: Socket) {
        sealedCc = null
        try {
            s.soTimeout = 15_000
            val inp = BufferedInputStream(s.getInputStream())
            val requestLine = readLine(inp) ?: return
            val parts = requestLine.split(" ")
            if (parts.size < 2) return
            val method = parts[0]
            val path = parts[1].substringBefore('?')
            var len = 0
            while (true) {
                val h = readLine(inp) ?: break
                if (h.isEmpty()) break
                val i = h.indexOf(':')
                if (i > 0 && h.substring(0, i).trim().equals("content-length", true)) {
                    len = h.substring(i + 1).trim().toIntOrNull() ?: 0
                }
            }
            if (len > (if (path == "/send") 1_000_000 else 64 * 1024)) { respond(s, 413, JSONObject().put("ok", false)); return }
            val body = ByteArray(len)
            var r = 0
            while (r < len) {
                val n = inp.read(body, r, len - r)
                if (n < 0) break
                r += n
            }
            if (method == "GET") {
                respond(s, 200, JSONObject().put("ok", true).put("app", "TunnelNet"))
                return
            }
            val ip = s.inetAddress.hostAddress ?: "?"
            val now = System.currentTimeMillis()
            val f = fails[ip]
            if (f != null && f.second > now) {
                respond(s, 429, JSONObject().put("ok", false).put("err", "busy")); return
            }
            // Tudo cifrado com a chave do grupo: quem não é do grupo não lê nem forja nada (nem a chave vai em claro).
            val outer = try { JSONObject(String(body, Charsets.UTF_8)) } catch (_: Exception) { JSONObject() }
            val cc = com.tunnelnet.ChannelCrypto(Pairing.key())
            val req = cc.openJson(outer.optString("e"))
            if (req == null) {
                val n = (f?.first ?: 0) + 1
                fails[ip] = n to (if (n >= 5) now + 60_000 else 0L)
                respond(s, 403, JSONObject().put("ok", false).put("err", "key")); return
            }
            sealedCc = cc
            val key = Pairing.key()
            val deviceId = req.optString("deviceId")
            val device = req.optString("device", ip).take(60)
            if (deviceId.isBlank()) {
                respond(s, 400, JSONObject().put("ok", false).put("err", "id")); return
            }

            if (path == "/photo") {
                val bytes = if (Pairing.allowed(deviceId, key)) AppState.photos[req.optString("id")] else null
                if (bytes != null) respondBytes(s, "application/octet-stream", cc.seal(bytes))
                else respond(s, 404, JSONObject().put("ok", false))
                return
            }

            if (path == "/hello") {
                val err = Pairing.pair(key, deviceId, device, req.optBoolean("fresh"))
                if (err != null) {
                    if (err == "key") {
                        val n = (f?.first ?: 0) + 1
                        fails[ip] = n to (if (n >= 5) now + 60_000 else 0L)
                    }
                    AppState.log(t("log.denied", device, err))
                    respond(s, 403, JSONObject().put("ok", false).put("err", err)); return
                }
                fails.remove(ip)
                val prev = seen[deviceId]
                seen[deviceId] = Seen(device, ip, now, now)
                notePeer(req, deviceId, device)
                if (prev == null || now - prev.lastSeen > 30_000) AppState.log(t("log.paired", device, ip))
                respond(s, 200, base().put("host", Build.MODEL).put("socksPort", socksPort)
                    .put("used", Pairing.devices.value.size).put("limit", Pairing.limit()))
                return
            }

            if (!Pairing.allowed(deviceId, key)) {
                val err = when {
                    key != Pairing.key() -> "key"
                    !Pairing.isPaired(deviceId) -> "removed"
                    else -> "full"
                }
                respond(s, 403, JSONObject().put("ok", false).put("err", err)); return
            }
            val prev = seen[deviceId]
            seen[deviceId] = Seen(device, ip, prev?.since ?: now, now)
            notePeer(req, deviceId, device)
            val since = req.optInt("since", 0)
            val rtt = req.optLong("rtt", -1)
            if (rtt >= 0) AppState.pingMs.value = AppState.pingMs.value + (deviceId to rtt)
            if (req.has("rssi")) {
                val r = req.optInt("rssi", 0)
                if (r in -120..-1) AppState.rssi.value = AppState.rssi.value + (deviceId to r)
            } else if (path == "/ping") AppState.rssi.value = AppState.rssi.value - deviceId

            when (path) {
                "/ping" -> respond(s, 200, base().put("messages", msgs(since, deviceId)).put("peers", peers(deviceId))
                    .put("ring", AppState.ringQueue.remove(deviceId) != null))
                "/send" -> {
                    val res = base()
                    val to = req.optString("to")
                    when (req.optString("type")) {
                        "chat" -> {
                            val text = req.optString("text").trim()
                            if (text.isNotEmpty() && to.isEmpty()) {
                                val m = AppState.addChat(device, text, uid = req.optString("uid"), fromId = deviceId)
                                com.tunnelnet.Messenger.onGroup(device, deviceId, text, "text", m.uid, m.time, null, true)
                            }
                        }
                        "buzz" -> if (to.isEmpty()) {
                            val text = req.optString("text").trim().ifEmpty { "🔔" }
                            val m = AppState.addChat(device, text, kind = "buzz", uid = req.optString("uid"), fromId = deviceId)
                            com.tunnelnet.Messenger.onGroup(device, deviceId, text, "buzz", m.uid, m.time, null, true)
                        }
                        "e2e" -> {
                            // Conversa privada: a Base só guarda e repassa o envelope; não consegue ler.
                            val env = req.optString("text")
                            if (env.startsWith("e1:") && to.isNotEmpty()) {
                                val m = AppState.addChat(device, env, null, "e2e", req.optString("uid"), to = to, fromId = deviceId)
                                com.tunnelnet.Messenger.onEnvelope(deviceId, to, env, m.uid, m.time, true)
                            }
                        }
                        "ring" -> {
                            val target = req.optString("target")
                            if (target == "base" || target == AppState.deviceId) { com.tunnelnet.Alerts.ring(); com.tunnelnet.Notif.incoming(AppState.notifCtx, "", device, "", "ring") }
                            else if (Pairing.isPaired(target)) AppState.ringQueue[target] = true
                            else com.tunnelnet.mesh.MeshManager.ringViaMesh(target)
                        }
                        "photo" -> {
                            val b64 = req.optString("photo")
                            if (b64.isNotEmpty()) {
                                try {
                                    val bytes = android.util.Base64.decode(b64, android.util.Base64.DEFAULT)
                                    if (bytes.size in 1..750_000) {
                                        val pid = "p" + System.nanoTime().toString(36)
                                        AppState.photos[pid] = bytes
                                        if (AppState.photos.size > 60) AppState.photos.keys.take(AppState.photos.size - 60).forEach { AppState.photos.remove(it) }
                                        if (to.isEmpty()) {
                                            com.tunnelnet.ChatStore.putPhoto(pid, bytes)
                                            val m = AppState.addChat(device, req.optString("text").trim(), pid, uid = req.optString("uid"), fromId = deviceId)
                                            com.tunnelnet.Messenger.onGroup(device, deviceId, m.text, "text", m.uid, m.time, pid, true)
                                        }
                                    }
                                } catch (_: Exception) { }
                            }
                        }
                        "link" -> process(req, device, res)
                    }
                    res.put("messages", msgs(since, deviceId))
                    respond(s, 200, res)
                }
                else -> respond(s, 404, JSONObject().put("ok", false))
            }
        } catch (_: Exception) {
        } finally {
            try { s.close() } catch (_: Exception) { }
        }
    }

    /** Aparelhos do grupo (menos quem pergunta) com o sinal Wi-Fi até a Base, para o radar. */
    private fun peers(self: String): JSONArray {
        val a = JSONArray()
        val now = System.currentTimeMillis()
        Pairing.devices.value.filter { it.deviceId != self }.forEach { p ->
            val sn = seen[p.deviceId]
            val online = sn != null && now - sn.lastSeen < 15_000
            val o = JSONObject().put("id", p.deviceId).put("name", sn?.name ?: p.name).put("online", online)
            if (online) AppState.rssi.value[p.deviceId]?.let { o.put("rssi", it) }
            a.put(o)
        }
        return a
    }

    private fun base(): JSONObject = JSONObject().put("ok", true).put("epoch", epoch).put("self", selfPresence())

    /** Presença da própria Base, para o membro ver a Base no radar e ter a chave dela (E2E). */
    private fun selfPresence(): JSONObject {
        val o = JSONObject()
            .put("id", AppState.deviceId)
            .put("name", com.tunnelnet.client.ControlClient.deviceName)
            .put("base", true)
            .put("pk", com.tunnelnet.Identity.pub)
        val loc = AppState.myLoc.value
        if (com.tunnelnet.mesh.MeshManager.locMode() == 2 && loc != null && System.currentTimeMillis() - loc.time < 5 * 60_000L) {
            o.put("la", Math.round(loc.latitude * 1e6) / 1e6).put("lo", Math.round(loc.longitude * 1e6) / 1e6).put("ac", loc.accuracy.toInt())
        }
        return o
    }

    /** Registra a presença de um membro vinda pelo Wi-Fi (posição e chave E2E, para o radar/privado). */
    private fun notePeer(req: JSONObject, deviceId: String, device: String) {
        val pk = req.optString("pk").ifBlank { null }
        val lat = if (req.has("la")) req.optDouble("la") else null
        val lon = if (req.has("lo")) req.optDouble("lo") else null
        val acc = if (req.has("ac")) req.optInt("ac") else null
        com.tunnelnet.Group.onPresence(deviceId, device, pk, false, lat, lon, acc, 0, "wifi")
    }

    /** Só as mensagens que `viewerId` pode ver: de grupo, ou um privado do qual ele participa. */
    private fun msgs(since: Int, viewerId: String): JSONArray {
        val a = JSONArray()
        AppState.visibleTo(AppState.chatSince(since), viewerId).forEach {
            val o = JSONObject().put("id", it.id).put("from", it.from).put("text", it.text).put("time", it.time)
            if (it.photoId != null) o.put("photo", it.photoId)
            if (it.kind != "text") o.put("kind", it.kind)
            if (it.uid.isNotEmpty()) o.put("uid", it.uid)
            if (it.to.isNotEmpty()) o.put("to", it.to)
            if (it.fromId.isNotEmpty()) o.put("fromId", it.fromId)
            a.put(o)
        }
        return a
    }

    /** Link enviado pelo mini navegador: a Base abre pela internet dela e devolve status e título. */
    private fun process(req: JSONObject, device: String, out: JSONObject) {
        val url = req.optString("url")
        val title = req.optString("title")
        if (!(url.startsWith("http://") || url.startsWith("https://"))) { out.put("status", 0); return }
        AppState.addChat(device, "🔗 " + title.ifBlank { url } + "\n" + url)
        try {
            val c = URL(url).openConnection() as HttpURLConnection
            c.connectTimeout = 7000
            c.readTimeout = 7000
            c.instanceFollowRedirects = true
            c.setRequestProperty("User-Agent", "Mozilla/5.0 (Android) TunnelNet")
            val code = c.responseCode
            val stream = if (code >= 400) c.errorStream else c.inputStream
            val html = readUpTo(stream, 192 * 1024)
            c.disconnect()
            val pageTitle = Regex("<title[^>]*>(.*?)</title>", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
                .find(html)?.groupValues?.get(1)?.trim()?.replace(Regex("\\s+"), " ")?.take(200) ?: ""
            out.put("status", code).put("title", pageTitle)
        } catch (e: Exception) {
            out.put("status", -1).put("err", e.message ?: "erro")
        }
    }

    private fun readUpTo(s: InputStream?, max: Int): String {
        if (s == null) return ""
        val bos = ByteArrayOutputStream()
        val buf = ByteArray(8192)
        s.use {
            while (bos.size() < max) {
                val n = it.read(buf)
                if (n < 0) break
                bos.write(buf, 0, n)
            }
        }
        return String(bos.toByteArray(), Charsets.UTF_8)
    }

    private fun readLine(inp: InputStream): String? {
        val sb = StringBuilder()
        while (true) {
            val c = inp.read()
            if (c < 0) return if (sb.isEmpty()) null else sb.toString()
            if (c == '\n'.code) return sb.toString().trimEnd('\r')
            if (sb.length > 8192) return null
            sb.append(c.toChar())
        }
    }

    private fun respondBytes(s: Socket, ctype: String, body: ByteArray) {
        val head = "HTTP/1.1 200 OK\r\nContent-Type: $ctype\r\nContent-Length: ${body.size}\r\nConnection: close\r\n\r\n"
        val o = s.getOutputStream()
        o.write(head.toByteArray(Charsets.ISO_8859_1)); o.write(body); o.flush()
    }

    /** Cifra a resposta com a chave do grupo quando o pedido veio cifrado (vale por conexão/thread). */
    private val sealedTl = ThreadLocal<com.tunnelnet.ChannelCrypto?>()
    private var sealedCc: com.tunnelnet.ChannelCrypto?
        get() = sealedTl.get()
        set(v) = sealedTl.set(v)

    private fun respond(s: Socket, code: Int, json0: JSONObject) {
        val cc = sealedCc
        val json = if (cc != null && code == 200) JSONObject().put("e", cc.sealJson(json0)) else json0
        val body = json.toString().toByteArray(Charsets.UTF_8)
        val head = "HTTP/1.1 $code OK\r\nContent-Type: application/json; charset=utf-8\r\n" +
            "Content-Length: ${body.size}\r\nConnection: close\r\n\r\n"
        val o = s.getOutputStream()
        o.write(head.toByteArray(Charsets.ISO_8859_1))
        o.write(body)
        o.flush()
    }
}
