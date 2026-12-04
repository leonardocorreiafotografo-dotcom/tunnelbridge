package com.tunnelbridge.host

import com.tunnelbridge.AppState
import com.tunnelbridge.HostStats
import java.io.BufferedInputStream
import java.io.Closeable
import java.io.DataInputStream
import java.io.EOFException
import java.io.InputStream
import java.io.OutputStream
import java.net.ConnectException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/**
 * Servidor SOCKS5 (RFC 1928) com autenticação usuário/senha (RFC 1929),
 * suportando CONNECT (TCP) e UDP ASSOCIATE (DNS, chamadas, QUIC...).
 * Roda no Aparelho A e sai para a internet pela rede ativa dele.
 */
class Socks5Server(
    val port: Int,
    /** Valida usuário (código de acesso) e senha (id do aparelho). */
    private val auth: (String, String) -> Boolean,
) {
    /** Sockets abertos por código de acesso, para derrubar quando expirar/for cancelado. */
    private val byUser = ConcurrentHashMap<String, MutableSet<Closeable>>()
    @Volatile private var running = false
    private var server: ServerSocket? = null
    private val pool = Executors.newCachedThreadPool()
    private val open: MutableSet<Closeable> = ConcurrentHashMap.newKeySet()

    private val activeTcp = AtomicInteger(0)
    private val activeUdp = AtomicInteger(0)
    private val total = AtomicLong(0)
    private val up = AtomicLong(0)
    private val down = AtomicLong(0)

    fun start() {
        val ss = ServerSocket()
        ss.reuseAddress = true
        ss.bind(InetSocketAddress(port), 256)
        server = ss
        running = true
        pool.execute {
            while (running) {
                try {
                    val c = ss.accept()
                    pool.execute { handle(c) }
                } catch (e: Exception) {
                    if (running) AppState.log("SOCKS: erro no accept: ${e.message}")
                }
            }
        }
    }

    fun stop() {
        running = false
        try { server?.close() } catch (_: Exception) { }
        for (c in open.toList()) try { c.close() } catch (_: Exception) { }
        open.clear()
        pool.shutdownNow()
    }

    private fun userSet(u: String): MutableSet<Closeable> = byUser.getOrPut(u) { ConcurrentHashMap.newKeySet() }

    /** Fecha as conexões de códigos que deixaram de ser válidos. Retorna quantos foram derrubados. */
    fun enforce(stillValid: (String) -> Boolean): List<String> {
        val cut = mutableListOf<String>()
        for ((u, set) in byUser) {
            set.removeAll { it is Socket && it.isClosed || it is DatagramSocket && it.isClosed }
            if (set.isEmpty()) { byUser.remove(u); continue }
            if (!stillValid(u)) {
                for (c in set.toList()) close(c)
                byUser.remove(u)
                cut += u
            }
        }
        return cut
    }

    fun activeUsers(): Set<String> = byUser.keys.toSet()

    fun stats() = HostStats(activeTcp.get(), activeUdp.get(), total.get(), up.get(), down.get())

    private fun track(c: Closeable) = open.add(c)
    private fun close(vararg cs: Closeable?) {
        for (c in cs) if (c != null) {
            open.remove(c)
            try { c.close() } catch (_: Exception) { }
        }
    }

    private fun handle(client: Socket) {
        track(client)
        try {
            client.tcpNoDelay = true
            client.keepAlive = true
            client.soTimeout = 20_000
            val inp = DataInputStream(BufferedInputStream(client.getInputStream(), 16 * 1024))
            val out = client.getOutputStream()

            // --- saudação
            if (inp.readUnsignedByte() != 5) { close(client); return }
            val n = inp.readUnsignedByte()
            val methods = ByteArray(n).also { inp.readFully(it) }
            if (!methods.contains(2.toByte())) {
                out.write(byteArrayOf(5, 0xFF.toByte())); out.flush(); close(client); return
            }
            out.write(byteArrayOf(5, 2)); out.flush()

            // --- autenticação usuário/senha
            inp.readUnsignedByte()
            val u = String(ByteArray(inp.readUnsignedByte()).also { inp.readFully(it) })
            val p = String(ByteArray(inp.readUnsignedByte()).also { inp.readFully(it) })
            if (!auth(u, p)) {
                out.write(byteArrayOf(1, 1)); out.flush()
                AppState.log("SOCKS: credencial inválida de ${client.inetAddress.hostAddress}")
                close(client); return
            }
            out.write(byteArrayOf(1, 0)); out.flush()
            userSet(u).add(client)

            // --- requisição
            if (inp.readUnsignedByte() != 5) { close(client); return }
            val cmd = inp.readUnsignedByte()
            inp.readUnsignedByte()
            val dst = readAddress(inp)
            val dstPort = inp.readUnsignedShort()

            when (cmd) {
                1 -> doConnect(client, inp, out, dst, dstPort, u)
                3 -> doUdp(client, inp, out, u)
                else -> { reply(out, 7); close(client) }
            }
        } catch (_: EOFException) {
            close(client)
        } catch (e: Exception) {
            close(client)
        }
    }

    /** Endereço: IPv4, domínio ou IPv6. Retorna o host em texto. */
    private fun readAddress(inp: DataInputStream): String = when (inp.readUnsignedByte()) {
        1 -> InetAddress.getByAddress(ByteArray(4).also { inp.readFully(it) }).hostAddress!!
        3 -> String(ByteArray(inp.readUnsignedByte()).also { inp.readFully(it) })
        4 -> InetAddress.getByAddress(ByteArray(16).also { inp.readFully(it) }).hostAddress!!
        else -> throw IllegalStateException("ATYP inválido")
    }

    private fun reply(out: OutputStream, rep: Int, addr: InetAddress? = null, port: Int = 0) {
        val a = addr ?: InetAddress.getByAddress(byteArrayOf(0, 0, 0, 0))
        val ab = a.address
        val atyp: Byte = if (ab.size == 16) 4 else 1
        val msg = byteArrayOf(5, rep.toByte(), 0, atyp) + ab + byteArrayOf((port shr 8).toByte(), port.toByte())
        out.write(msg); out.flush()
    }

    // ---------------- TCP ----------------
    private fun doConnect(client: Socket, inp: InputStream, out: OutputStream, host: String, port: Int, user: String) {
        val remote = Socket()
        track(remote)
        userSet(user).add(remote)
        try {
            remote.tcpNoDelay = true
            remote.keepAlive = true
            remote.connect(InetSocketAddress(InetAddress.getByName(host), port), 12_000)
        } catch (e: Exception) {
            val code = when (e) {
                is UnknownHostException -> 4
                is ConnectException -> 5
                is SocketTimeoutException -> 4
                else -> 1
            }
            try { reply(out, code) } catch (_: Exception) { }
            close(remote, client)
            return
        }
        reply(out, 0, remote.localAddress, remote.localPort)
        client.soTimeout = 0
        total.incrementAndGet()
        activeTcp.incrementAndGet()

        val done = AtomicInteger(0)
        val finish = {
            if (done.incrementAndGet() == 2) {
                close(remote, client)
                activeTcp.decrementAndGet()
            }
        }
        pool.execute {
            pump(inp, remote.getOutputStream(), up)
            try { remote.shutdownOutput() } catch (_: Exception) { }
            finish()
        }
        pump(remote.getInputStream(), out, down)
        try { client.shutdownOutput() } catch (_: Exception) { }
        finish()
    }

    private fun pump(src: InputStream, dst: OutputStream, counter: AtomicLong) {
        val buf = ByteArray(32 * 1024)
        try {
            while (true) {
                val r = src.read(buf)
                if (r < 0) break
                dst.write(buf, 0, r)
                dst.flush()
                counter.addAndGet(r.toLong())
            }
        } catch (_: Exception) { }
    }

    // ---------------- UDP ASSOCIATE ----------------
    private fun doUdp(client: Socket, inp: InputStream, out: OutputStream, user: String) {
        // Socket voltado ao Aparelho B (na interface do hotspot) e socket voltado à internet.
        val local = DatagramSocket(InetSocketAddress(client.localAddress, 0))
        val remote = DatagramSocket()
        track(local); track(remote)
        userSet(user).add(local); userSet(user).add(remote)
        reply(out, 0, client.localAddress, local.localPort)
        client.soTimeout = 0
        activeUdp.incrementAndGet()
        total.incrementAndGet()

        val clientIp = client.inetAddress
        val clientAddr = java.util.concurrent.atomic.AtomicReference<InetSocketAddress?>(null)

        // B -> internet
        pool.execute {
            val buf = ByteArray(65535)
            val pkt = DatagramPacket(buf, buf.size)
            try {
                while (true) {
                    pkt.setData(buf, 0, buf.size)
                    local.receive(pkt)
                    if (pkt.address != clientIp) continue
                    clientAddr.set(InetSocketAddress(pkt.address, pkt.port))
                    val d = pkt.data; val len = pkt.length
                    if (len < 10 || d[2].toInt() != 0) continue // fragmentação não suportada
                    var off = 4
                    val target: InetAddress = when (d[3].toInt()) {
                        1 -> InetAddress.getByAddress(d.copyOfRange(off, off + 4)).also { off += 4 }
                        4 -> InetAddress.getByAddress(d.copyOfRange(off, off + 16)).also { off += 16 }
                        3 -> {
                            val l = d[off].toInt() and 0xff
                            val h = String(d, off + 1, l)
                            off += 1 + l
                            try { InetAddress.getByName(h) } catch (_: Exception) { continue }
                        }
                        else -> continue
                    }
                    val p = ((d[off].toInt() and 0xff) shl 8) or (d[off + 1].toInt() and 0xff)
                    off += 2
                    if (off > len) continue
                    try {
                        remote.send(DatagramPacket(d, off, len - off, target, p))
                        up.addAndGet((len - off).toLong())
                    } catch (_: Exception) { }
                }
            } catch (_: Exception) { }
        }

        // internet -> B
        pool.execute {
            val buf = ByteArray(65535)
            val pkt = DatagramPacket(buf, buf.size)
            try {
                while (true) {
                    pkt.setData(buf, 0, buf.size)
                    remote.receive(pkt)
                    val dest = clientAddr.get() ?: continue
                    val a = pkt.address
                    val ab = a.address
                    val atyp: Byte = if (a is Inet6Address) 4 else 1
                    val hdr = byteArrayOf(0, 0, 0, atyp) + ab +
                        byteArrayOf((pkt.port shr 8).toByte(), pkt.port.toByte())
                    val data = hdr + pkt.data.copyOfRange(0, pkt.length)
                    try {
                        local.send(DatagramPacket(data, data.size, dest))
                        down.addAndGet(pkt.length.toLong())
                    } catch (_: Exception) { }
                }
            } catch (_: Exception) { }
        }

        // A sessão UDP vive enquanto a conexão TCP de controle estiver aberta.
        try { while (inp.read() >= 0) { } } catch (_: Exception) { }
        close(local, remote, client)
        activeUdp.decrementAndGet()
    }

    @Suppress("unused")
    private fun isV4(a: InetAddress) = a is Inet4Address
}
