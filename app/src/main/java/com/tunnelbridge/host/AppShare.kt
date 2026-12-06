package com.tunnelbridge.host

import android.content.Context
import com.tunnelbridge.AppState
import com.tunnelbridge.NetUtils
import com.tunnelbridge.t
import kotlinx.coroutines.flow.MutableStateFlow
import java.io.BufferedInputStream
import java.io.File
import java.io.InputStream
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.Executors

/**
 * Compartilha o próprio APK pela rede local (hotspot, Bluetooth ou cabo).
 * O outro celular abre http://IP:porta/ no navegador, baixa e instala.
 * Desliga sozinho depois de 15 minutos.
 */
object AppShare {
    const val FILE_NAME = "TunnelBridge.apk"
    private const val AUTO_STOP_MS = 15 * 60_000L

    val running = MutableStateFlow(false)
    val urls = MutableStateFlow<List<String>>(emptyList())
    val downloads = MutableStateFlow(0)

    @Volatile private var server: ServerSocket? = null
    @Volatile private var apk: File? = null
    @Volatile private var port = 0
    @Volatile private var startedAt = 0L
    private var pool = Executors.newCachedThreadPool()

    @Synchronized
    fun start(ctx: Context): Boolean {
        if (running.value) { refresh(); return true }
        val f = File(ctx.applicationInfo.sourceDir)
        if (!f.exists()) return false
        apk = f
        var ss: ServerSocket? = null
        for (i in 0 until 6) {
            try {
                val s = ServerSocket()
                s.reuseAddress = true
                s.bind(InetSocketAddress(8080 + i * 10), 16)
                ss = s
                break
            } catch (_: Exception) { }
        }
        if (ss == null) return false
        server = ss
        port = ss.localPort
        startedAt = System.currentTimeMillis()
        if (pool.isShutdown) pool = Executors.newCachedThreadPool()
        running.value = true
        downloads.value = 0
        refresh()
        val srv = ss
        pool.execute {
            while (running.value) {
                try {
                    val c = srv.accept()
                    pool.execute { handle(c) }
                } catch (_: Exception) { }
            }
        }
        AppState.log(t("log.share.on", urls.value.firstOrNull() ?: ":$port"))
        return true
    }

    /** Atualiza os endereços (hotspot/Bluetooth/USB ligados ou desligados) e aplica o desligamento automático. */
    fun refresh() {
        if (!running.value) return
        if (System.currentTimeMillis() - startedAt > AUTO_STOP_MS) { stop(); return }
        urls.value = NetUtils.localIfaces().map { "http://${it.ip}:$port/" }.distinct()
    }

    @Synchronized
    fun stop() {
        if (!running.value) return
        running.value = false
        try { server?.close() } catch (_: Exception) { }
        server = null
        urls.value = emptyList()
        pool.shutdownNow()
        AppState.log(t("log.share.off"))
    }

    private fun handle(s: Socket) {
        try {
            s.soTimeout = 15_000
            val inp = BufferedInputStream(s.getInputStream())
            val line = readLine(inp) ?: return
            while (true) { val h = readLine(inp) ?: break; if (h.isEmpty()) break }
            var path = line.split(" ").getOrNull(1)?.substringBefore('?') ?: "/"
            // Alguns celulares têm um proxy HTTP manual configurado na rede Wi-Fi (sobra de outro
            // app de "VPN grátis"), e nesse caso o navegador manda a URL inteira em vez de só o caminho.
            if (path.startsWith("http://") || path.startsWith("https://")) {
                val afterScheme = path.substringAfter("://")
                path = afterScheme.indexOf('/').let { if (it < 0) "/" else afterScheme.substring(it) }
            }
            val out = s.getOutputStream()
            val f = apk
            AppState.log(t("log.share.req", s.inetAddress.hostAddress ?: "?", path))
            when {
                (path == "/$FILE_NAME" || path == "/app.apk") && f != null -> {
                    out.write(("HTTP/1.1 200 OK\r\nContent-Type: application/vnd.android.package-archive\r\n" +
                        "Content-Length: ${f.length()}\r\nContent-Disposition: attachment; filename=\"$FILE_NAME\"\r\n" +
                        "Connection: close\r\n\r\n").toByteArray(Charsets.ISO_8859_1))
                    f.inputStream().use { it.copyTo(out, 64 * 1024) }
                    out.flush()
                    downloads.value = downloads.value + 1
                    AppState.log(t("log.share.download", s.inetAddress.hostAddress ?: "?"))
                }
                path == "/" || path == "/index.html" -> {
                    val body = page().toByteArray(Charsets.UTF_8)
                    out.write(("HTTP/1.1 200 OK\r\nContent-Type: text/html; charset=utf-8\r\n" +
                        "Content-Length: ${body.size}\r\nConnection: close\r\n\r\n").toByteArray(Charsets.ISO_8859_1))
                    out.write(body)
                    out.flush()
                }
                else -> {
                    val bb = ("TunnelBridge: \"" + esc(path) + "\" não encontrado (404). Volte e toque no link mostrado na Base.").toByteArray(Charsets.UTF_8)
                    out.write(("HTTP/1.1 404 Not Found\r\nContent-Type: text/plain; charset=utf-8\r\n" +
                        "Content-Length: ${bb.size}\r\nConnection: close\r\n\r\n").toByteArray(Charsets.ISO_8859_1))
                    out.write(bb)
                    out.flush()
                }
            }
        } catch (_: Exception) {
        } finally {
            try { s.close() } catch (_: Exception) { }
        }
    }

    private fun esc(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")

    private fun page(): String {
        val size = NetUtils.human(apk?.length() ?: 0L)
        val steps = t("share.page.steps").split("\n").joinToString("") { "<li>${esc(it)}</li>" }
        return """<!DOCTYPE html><html><head><meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1"><title>TunnelBridge</title>
<style>body{font-family:sans-serif;margin:0;background:#f4f6fb;color:#222}
header{background:#0B3D91;color:#fff;padding:20px}h1{margin:0;font-size:24px}
main{padding:20px}a.btn{display:block;text-align:center;background:#0B3D91;color:#fff;padding:18px;
border-radius:12px;font-size:20px;text-decoration:none;margin:16px 0}li{margin:8px 0}small{color:#666}</style>
</head><body><header><h1>TunnelBridge</h1><div>${esc(t("share.page.subtitle"))}</div></header><main>
<a class="btn" href="/$FILE_NAME">${esc(t("share.page.button"))} ($size)</a>
<ol>$steps</ol><small>${esc(t("share.page.note"))}</small></main></body></html>"""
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
}
