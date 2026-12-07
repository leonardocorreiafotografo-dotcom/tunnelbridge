package com.tunnelnet.mesh

import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Protocolo da malha (sem nada de Android, para poder ser testado no computador).
 *
 * Pacote = cabeçalho aberto (quem repassa lê só isto) + corpo cifrado (AES-256-GCM).
 *   [0] magic 'T'  [1] versão  [2] flags (bit0 = efêmero)  [3] ttl  [4] saltos
 *   [5..12] id aleatório  [13..16] hora (s)  [17..18] tamanho do corpo
 *   corpo = nonce(12) + texto cifrado + etiqueta GCM(16)
 * O que está dentro (tipo, nome, texto, posição) só os aparelhos do mesmo grupo (mesma chave do QR) leem.
 */
object Mesh {
    const val MAGIC = 0x54
    const val VER = 1
    const val HEADER = 19
    const val MAX_BODY = 16 * 1024
    const val START_TTL = 8

    const val T_PRES = 1   // presença (nome, posição opcional)
    const val T_CHAT = 2   // mensagem / foto pequena / chamar atenção
    const val T_RING = 4   // tocar aparelho
    const val T_PRIV = 5   // conversa privada (envelope cifrado de ponta a ponta, só o destinatário abre)
    const val T_ANON = 12  // "tem um app aqui" anônimo (sem nome), só para o radar da malha
    const val T_SOC_PRES = 10  // presença na malha social (pseudônimo, sem grupo)
    const val T_SOC_CHAT = 11  // mensagem da malha social (grupo aberto, convite ou privado)

    /** Chave pública fixa (igual em todo app instalado) da malha social: não é um segredo de
     * verdade — qualquer um com o app consegue derivar — só evita que alguém de fora, sem o app,
     * leia o conteúdo ouvindo o Bluetooth. Ninguém precisa de QR nem de grupo pra participar. */
    const val SOCIAL_KEY = "TBMESH-SOCIAL-PUBLICA-v1-2026"

    const val F_EPHEMERAL = 1

    /** Quanto tempo um pacote fica na memória para ser repassado. */
    const val KEEP_MS = 20 * 60_000L
    const val KEEP_EPHEMERAL_MS = 2 * 60_000L
    const val MAX_SKEW_S = 6 * 3600L
}

class Packet(
    val flags: Int,
    val ttl: Int,
    val hops: Int,
    val id: ByteArray,
    val ts: Long,
    val body: ByteArray,
) {
    val idHex: String get() = id.joinToString("") { "%02x".format(it) }
    val ephemeral: Boolean get() = flags and Mesh.F_EPHEMERAL != 0

    /** Versão para repassar (um salto a mais); null se o ttl acabou. */
    fun nextHop(): Packet? = if (ttl <= 1) null else Packet(flags, ttl - 1, hops + 1, id, ts, body)

    fun encode(): ByteArray {
        val o = ByteArray(Mesh.HEADER + body.size)
        o[0] = Mesh.MAGIC.toByte(); o[1] = Mesh.VER.toByte(); o[2] = flags.toByte()
        o[3] = ttl.toByte(); o[4] = hops.toByte()
        System.arraycopy(id, 0, o, 5, 8)
        for (i in 0..3) o[13 + i] = (ts shr (24 - 8 * i)).toByte()
        o[17] = (body.size shr 8).toByte(); o[18] = body.size.toByte()
        System.arraycopy(body, 0, o, Mesh.HEADER, body.size)
        return o
    }

    companion object {
        fun decode(b: ByteArray): Packet? {
            if (b.size < Mesh.HEADER + 28) return null
            if ((b[0].toInt() and 0xff) != Mesh.MAGIC || (b[1].toInt() and 0xff) != Mesh.VER) return null
            val len = ((b[17].toInt() and 0xff) shl 8) or (b[18].toInt() and 0xff)
            if (len != b.size - Mesh.HEADER || len > Mesh.MAX_BODY) return null
            val ttl = b[3].toInt() and 0xff
            if (ttl > Mesh.START_TTL) return null
            var ts = 0L
            for (i in 0..3) ts = (ts shl 8) or (b[13 + i].toLong() and 0xff)
            return Packet(
                b[2].toInt() and 0xff, ttl, b[4].toInt() and 0xff,
                b.copyOfRange(5, 13), ts, b.copyOfRange(Mesh.HEADER, b.size),
            )
        }
    }
}

/** Mensagem já aberta. */
class Msg(val type: Int, val json: JSONObject, val blob: ByteArray = ByteArray(0))

/** Cifra e abre pacotes com a chave do grupo (derivada da chave do QR). */
class MeshCrypto(qrKey: String) {
    private val key = SecretKeySpec(
        MessageDigest.getInstance("SHA-256").digest("TBMESH1|$qrKey".toByteArray(Charsets.UTF_8)), "AES",
    )
    private val rnd = SecureRandom()

    fun newId(): ByteArray = ByteArray(8).also { rnd.nextBytes(it) }

    private fun aad(flags: Int, id: ByteArray, ts: Long): ByteArray {
        val a = ByteArray(2 + 1 + 8 + 4)
        a[0] = Mesh.MAGIC.toByte(); a[1] = Mesh.VER.toByte(); a[2] = flags.toByte()
        System.arraycopy(id, 0, a, 3, 8)
        for (i in 0..3) a[11 + i] = (ts shr (24 - 8 * i)).toByte()
        return a
    }

    fun seal(type: Int, json: JSONObject, blob: ByteArray = ByteArray(0), id: ByteArray = newId(),
             nowMs: Long = System.currentTimeMillis(), ephemeral: Boolean = false): Packet {
        val flags = if (ephemeral) Mesh.F_EPHEMERAL else 0
        val ts = nowMs / 1000
        val j = json.toString().toByteArray(Charsets.UTF_8)
        val plain = ByteArrayOutputStream()
        plain.write(type); plain.write(j.size shr 8); plain.write(j.size and 0xff)
        plain.write(j); plain.write(blob)
        val nonce = ByteArray(12).also { rnd.nextBytes(it) }
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(128, nonce))
        c.updateAAD(aad(flags, id, ts))
        val ct = c.doFinal(plain.toByteArray())
        require(12 + ct.size <= Mesh.MAX_BODY) { "pacote grande demais" }
        return Packet(flags, Mesh.START_TTL, 0, id, ts, nonce + ct)
    }

    /** Abre o pacote; null se a chave não for a deste grupo ou se ele foi alterado. */
    fun open(p: Packet): Msg? = try {
        if (p.body.size < 12 + 16 + 3) null else {
            val c = Cipher.getInstance("AES/GCM/NoPadding")
            c.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, p.body.copyOfRange(0, 12)))
            c.updateAAD(aad(p.flags, p.id, p.ts))
            val plain = c.doFinal(p.body, 12, p.body.size - 12)
            val jl = ((plain[1].toInt() and 0xff) shl 8) or (plain[2].toInt() and 0xff)
            if (3 + jl > plain.size) null
            else Msg(plain[0].toInt() and 0xff, JSONObject(String(plain, 3, jl, Charsets.UTF_8)), plain.copyOfRange(3 + jl, plain.size))
        }
    } catch (_: Exception) { null }
}

/** Divide o fluxo de bytes recebido pelo Bluetooth em pacotes: cada um vem com 2 bytes de tamanho na frente. */
class FrameReader(private val maxFrame: Int = Mesh.HEADER + Mesh.MAX_BODY) {
    private var buf = ByteArray(0)

    /** Junta [chunk] e devolve os pacotes completos. Se o fluxo ficar corrompido, descarta tudo. */
    fun feed(chunk: ByteArray): List<ByteArray> {
        buf += chunk
        val out = ArrayList<ByteArray>()
        while (buf.size >= 2) {
            val n = ((buf[0].toInt() and 0xff) shl 8) or (buf[1].toInt() and 0xff)
            if (n == 0 || n > maxFrame) { buf = ByteArray(0); break }
            if (buf.size < 2 + n) break
            out.add(buf.copyOfRange(2, 2 + n))
            buf = buf.copyOfRange(2 + n, buf.size)
        }
        return out
    }

    companion object {
        fun frame(packet: ByteArray): ByteArray {
            val o = ByteArray(2 + packet.size)
            o[0] = (packet.size shr 8).toByte(); o[1] = packet.size.toByte()
            System.arraycopy(packet, 0, o, 2, packet.size)
            return o
        }
    }
}

/**
 * Memória dos pacotes: evita repetir, guarda o que ainda deve ser repassado e esquece o que venceu.
 * Tudo aqui é cifrado para quem repassa.
 */
class PacketStore(
    private val now: () -> Long = { System.currentTimeMillis() },
    private val maxPackets: Int = 300,
    private val maxBytes: Int = 3_000_000,
) {
    class Entry(val packet: Packet, val bytes: ByteArray, val at: Long, val mine: Boolean)

    private val seen = object : LinkedHashMap<String, Long>(512, 0.75f, false) {
        override fun removeEldestEntry(e: MutableMap.MutableEntry<String, Long>?) = size > 4000
    }
    private val items = LinkedHashMap<String, Entry>()

    /** true se é a primeira vez que vê este pacote. */
    @Synchronized
    fun markSeen(idHex: String): Boolean {
        if (seen.containsKey(idHex)) return false
        seen[idHex] = now()
        return true
    }

    @Synchronized
    fun hasSeen(idHex: String) = seen.containsKey(idHex)

    /** Hora do pacote plausível (relógios de celulares diferem um pouco). */
    fun plausible(p: Packet): Boolean = Math.abs(now() / 1000 - p.ts) <= Mesh.MAX_SKEW_S

    /** Guarda para repassar (já com o salto aplicado). */
    @Synchronized
    fun keep(p: Packet, mine: Boolean) {
        if (items.containsKey(p.idHex)) return
        items[p.idHex] = Entry(p, p.encode(), now(), mine)
        prune()
    }

    @Synchronized
    fun prune() {
        val t = now()
        items.values.removeAll { t - it.at > (if (it.packet.ephemeral) Mesh.KEEP_EPHEMERAL_MS else Mesh.KEEP_MS) }
        var bytes = items.values.sumOf { it.bytes.size }
        val it = items.entries.iterator()
        while (it.hasNext() && (items.size > maxPackets || bytes > maxBytes)) {
            val e = it.next()
            bytes -= e.value.bytes.size
            it.remove()
        }
    }

    /**
     * O que falta mandar a um vizinho: mensagens duráveis (mais antigas primeiro) e depois as efêmeras
     * (mais novas primeiro), até [maxBytes]. Se [allowForeign] for falso, só o que este aparelho criou.
     */
    @Synchronized
    fun pending(sent: Set<String>, allowForeign: Boolean, maxBytes: Int): List<Entry> {
        prune()
        val cand = items.values.filter { it.packet.idHex !in sent && (allowForeign || it.mine) }
        val ordered = cand.filter { !it.packet.ephemeral }.sortedBy { it.at } +
            cand.filter { it.packet.ephemeral }.sortedByDescending { it.at }
        val out = ArrayList<Entry>()
        var total = 0
        for (e in ordered) {
            if (total + e.bytes.size + 2 > maxBytes) break
            out.add(e); total += e.bytes.size + 2
        }
        return out
    }

    @Synchronized
    fun size() = items.size
}

/** Mensagens do aplicativo (montagem dos campos JSON). */
object MeshMsgs {
    fun pres(deviceId: String, name: String, base: Boolean, tag: String, lat: Double?, lon: Double?, acc: Float?,
             pub: String = "", baseInfo: JSONObject? = null): JSONObject =
        JSONObject().put("d", deviceId).put("n", name.take(40)).put("b", base).put("g", tag).apply {
            if (lat != null && lon != null) { put("la", Math.round(lat * 1e6) / 1e6); put("lo", Math.round(lon * 1e6) / 1e6) }
            if (acc != null) put("ac", acc.toInt())
            if (pub.isNotEmpty()) put("pk", pub)
            if (baseInfo != null) put("bi", baseInfo)
        }

    /** Dados da Base para os membros conectarem na internet dela (vai dentro da presença cifrada do grupo). */
    fun baseInfo(ips: List<String>, socks: Int, ctl: Int, used: Int, max: Int): JSONObject =
        JSONObject().put("ip", org.json.JSONArray(ips.take(6))).put("sp", socks).put("cp", ctl).put("u", used).put("m", max)

    fun priv(fromId: String, name: String, to: String, env: String): JSONObject =
        JSONObject().put("d", fromId).put("n", name.take(40)).put("to", to).put("e", env)

    fun anon(anonId: String, tag: String): JSONObject = JSONObject().put("d", anonId).put("g", tag)

    fun chat(deviceId: String, name: String, text: String, kind: String): JSONObject =
        JSONObject().put("d", deviceId).put("n", name.take(40)).put("x", text.take(1000)).apply { if (kind != "text") put("k", kind) }

    fun ring(deviceId: String, name: String, to: String): JSONObject =
        JSONObject().put("d", deviceId).put("n", name.take(40)).put("to", to)

    /** Presença na malha social: só um pseudônimo (gerado à parte do deviceId real) e um apelido. */
    fun socPres(socialId: String, name: String): JSONObject =
        JSONObject().put("d", socialId).put("n", name.take(30))

    /** Mensagem social: `to` vazio = mural aberto pra todo mundo perto; preenchido = privado/convite. */
    fun socChat(socialId: String, name: String, text: String, to: String, kind: String): JSONObject =
        JSONObject().put("d", socialId).put("n", name.take(30)).put("x", text.take(500)).put("to", to).apply {
            if (kind != "text") put("k", kind)
        }
}
