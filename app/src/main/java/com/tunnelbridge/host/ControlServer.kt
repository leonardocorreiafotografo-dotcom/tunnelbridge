package com.tunnelbridge.host

import android.os.Build
import com.tunnelbridge.AppState
import com.tunnelbridge.t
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
            if (len > 256 * 1024) { respond(s, 413, JSONObject().put("ok", false)); return }
            val body = ByteArray(len)
            var r = 0
            while (r < len) {
                val n = inp.read(body, r, len - r)
                if (n < 0) break
                r += n
            }
            if (method == "GET") {
                respond(s, 200, JSONObject().put("ok", true).put("app", "TunnelBridge")); return
            }
            val req = try { JSONObject(String(body, Charsets.UTF_8)) } catch (_: Exception) { JSONObject() }

            val ip = s.inetAddress.hostAddress ?: "?"
            val now = System.currentTimeMillis()
            val f = fails[ip]
            if (f != null && f.second > now) {
                respond(s, 429, JSONObject().put("ok", false).put("err", "busy")); return
            }
            val key = req.optString("key")
            val deviceId = req.optString("deviceId")
            val device = req.optString("device", ip).take(60)
            if (deviceId.isBlank()) {
                respond(s, 400, JSONObject().put("ok", false).put("err", "id")); return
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
            val since = req.optInt("since", 0)

            when (path) {
                "/ping" -> respond(s, 200, base().put("messages", msgs(since)))
                "/send" -> {
                    val res = base()
                    when (req.optString("type")) {
                        "chat" -> {
                            val text = req.optString("text").trim()
                            if (text.isNotEmpty()) AppState.addChat(device, text)
                        }
                        "link" -> process(req, device, res)
                    }
                    res.put("messages", msgs(since))
                    respond(s, 200, res)
                }
                else -> respond(s, 404, JSONObject().put("ok", false))
            }
        } catch (_: Exception) {
        } finally {
            try { s.close() } catch (_: Exception) { }
        }
    }

    private fun base(): JSONObject = JSONObject().put("ok", true).put("epoch", epoch)

    private fun msgs(since: Int): JSONArray {
        val a = JSONArray()
        AppState.chatSince(since).forEach {
            a.put(JSONObject().put("id", it.id).put("from", it.from).put("text", it.text).put("time", it.time))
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
            c.setRequestProperty("User-Agent", "Mozilla/5.0 (Android) TunnelBridge")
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

    private fun respond(s: Socket, code: Int, json: JSONObject) {
        val body = json.toString().toByteArray(Charsets.UTF_8)
        val head = "HTTP/1.1 $code OK\r\nContent-Type: application/json; charset=utf-8\r\n" +
            "Content-Length: ${body.size}\r\nConnection: close\r\n\r\n"
        val o = s.getOutputStream()
        o.write(head.toByteArray(Charsets.ISO_8859_1))
        o.write(body)
        o.flush()
    }
}
