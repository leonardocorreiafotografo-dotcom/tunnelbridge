package com.tunnelbridge.host

import android.os.Build
import com.tunnelbridge.AppState
import com.tunnelbridge.SeenClient
import kotlinx.coroutines.flow.update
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
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

/**
 * Canal de troca de informações (HTTP/JSON local) do Aparelho A.
 *
 * POST /hello  -> ativa/valida o código de acesso do aparelho
 * POST /ping   -> heartbeat do B (estatísticas) e entrega de mensagens A->B
 * POST /send   -> B envia link/texto; A processa (busca título/status do link) e responde
 */
class ControlServer(val port: Int, private val socksPort: Int) {
    /** Bloqueio simples contra tentativa de adivinhar códigos: ip -> (falhas, bloqueado até). */
    private val fails = java.util.concurrent.ConcurrentHashMap<String, Pair<Int, Long>>()
    @Volatile private var running = false
    private var server: ServerSocket? = null
    private val pool = Executors.newCachedThreadPool()
    private val seq = AtomicInteger(0)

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
            val req = try { JSONObject(String(body, Charsets.UTF_8)) } catch (_: Exception) { JSONObject() }

            if (method == "GET" && path == "/") {
                respond(s, 200, JSONObject().put("ok", true).put("app", "TunnelBridge")); return
            }
            val ip = s.inetAddress.hostAddress ?: "?"
            val now = System.currentTimeMillis()
            val f = fails[ip]
            if (f != null && f.second > now) {
                respond(s, 429, JSONObject().put("ok", false).put("erro", "Muitas tentativas erradas — aguarde 1 minuto")); return
            }
            val code = AccessStore.normalize(req.optString("code"))
            val deviceId = req.optString("deviceId")
            val device = req.optString("device", ip)
            if (deviceId.isBlank()) {
                respond(s, 400, JSONObject().put("ok", false).put("erro", "Aparelho sem identificação")); return
            }
            if (path == "/hello") {
                val (acc, err) = AccessStore.activate(code, deviceId, device)
                if (acc == null) {
                    val n = (f?.first ?: 0) + 1
                    fails[ip] = n to (if (n >= 5) now + 60_000 else 0L)
                    AppState.log("Acesso recusado ($device, ${AccessStore.pretty(code)}): $err")
                    respond(s, 403, JSONObject().put("ok", false).put("erro", err)); return
                }
                fails.remove(ip)
                seen(acc.code, "${acc.label} · $device", ip, "conectou")
                AppState.log("Acesso liberado: ${acc.label} ($device) até ${AccessStore.dayTime(acc.end)}")
                respond(s, 200, JSONObject().put("ok", true).put("host", Build.MODEL).put("socksPort", socksPort)
                    .put("label", acc.label).put("start", acc.start).put("end", acc.end))
                return
            }
            val acc = AccessStore.find(code)
            val err = AccessStore.problem(acc, deviceId) ?: if (acc!!.deviceId == null) "Código não ativado" else null
            if (err != null) {
                respond(s, 403, JSONObject().put("ok", false).put("erro", err)); return
            }
            val res = when (path) {
                "/ping" -> {
                    val st = req.optJSONObject("stats")
                    val info = if (st != null) "↑${st.optLong("txBytes") / 1024}KB ↓${st.optLong("rxBytes") / 1024}KB" else ""
                    seen(acc!!.code, "${acc.label} · $device", ip, info)
                    val msgs = JSONArray()
                    while (true) { val m = AppState.outbox.poll() ?: break; msgs.put(m) }
                    JSONObject().put("ok", true).put("time", System.currentTimeMillis()).put("messages", msgs)
                }
                "/send" -> process(req, acc!!.code, "${acc.label} · $device", ip)
                else -> { respond(s, 404, JSONObject().put("ok", false)); return }
            }
            respond(s, 200, res)
        } catch (_: Exception) {
        } finally {
            try { s.close() } catch (_: Exception) { }
        }
    }

    private fun seen(key: String, device: String, ip: String, info: String) {
        AppState.hostClients.update { it + (key to SeenClient(device, ip, System.currentTimeMillis(), info)) }
    }

    /** Processa no Aparelho A o que o B enviou e devolve o resultado. */
    private fun process(req: JSONObject, key: String, device: String, ip: String): JSONObject {
        seen(key, device, ip, "enviou item")
        val id = seq.incrementAndGet()
        val type = req.optString("type", "texto")
        val url = req.optString("url")
        val title = req.optString("title")
        val text = req.optString("text")
        val out = JSONObject().put("ok", true).put("id", id).put("recebidoEm", AppState.now())
        if (url.startsWith("http://") || url.startsWith("https://")) {
            AppState.hostInboxAdd("#$id link de $device: ${title.ifBlank { url }}\n$url")
            try {
                val c = URL(url).openConnection() as HttpURLConnection
                c.connectTimeout = 7000; c.readTimeout = 7000
                c.instanceFollowRedirects = true
                c.setRequestProperty("User-Agent", "Mozilla/5.0 (Android) TunnelBridge")
                val code = c.responseCode
                val stream = if (code >= 400) c.errorStream else c.inputStream
                val html = readUpTo(stream, 192 * 1024)
                c.disconnect()
                val t = Regex("<title[^>]*>(.*?)</title>", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
                    .find(html)?.groupValues?.get(1)?.trim()?.replace(Regex("\\s+"), " ")?.take(200) ?: ""
                out.put("status", code).put("tituloNoA", t).put("bytes", html.length)
                AppState.log("Controle: #$id processado no A — HTTP $code ${t.take(40)}")
            } catch (e: Exception) {
                out.put("status", -1).put("erro", e.message ?: "falha ao acessar")
                AppState.log("Controle: #$id falhou no A: ${e.message}")
            }
        } else {
            AppState.hostInboxAdd("#$id $type de $device: ${text.ifBlank { url }}")
            AppState.log("Controle: #$id recebido ($type)")
        }
        return out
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
