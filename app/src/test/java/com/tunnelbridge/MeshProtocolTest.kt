package com.tunnelbridge

import com.tunnelbridge.mesh.FrameReader
import com.tunnelbridge.mesh.Mesh
import com.tunnelbridge.mesh.MeshCrypto
import com.tunnelbridge.mesh.MeshMsgs
import com.tunnelbridge.mesh.Packet
import com.tunnelbridge.mesh.PacketStore
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MeshProtocolTest {
    private val c = MeshCrypto("chave-do-qr-123")

    @Test fun chatRoundTrip() {
        val blob = ByteArray(5000) { (it * 7).toByte() }
        val p = c.seal(Mesh.T_CHAT, MeshMsgs.chat("dev1", "Ana", "olá 😀 malha", "text"), blob)
        val back = Packet.decode(p.encode())!!
        val m = c.open(back)!!
        assertEquals(Mesh.T_CHAT, m.type)
        assertEquals("olá 😀 malha", m.json.getString("x"))
        assertEquals("Ana", m.json.getString("n"))
        assertArrayEquals(blob, m.blob)
        assertEquals(Mesh.START_TTL, back.ttl)
        assertEquals(0, back.hops)
    }

    @Test fun wrongKeyCannotRead() {
        val p = c.seal(Mesh.T_CHAT, MeshMsgs.chat("d", "n", "segredo", "text"))
        assertNull(MeshCrypto("outra-chave").open(p))
    }

    @Test fun relayCannotSeeContent() {
        val p = c.seal(Mesh.T_CHAT, MeshMsgs.chat("d", "n", "TEXTO-SECRETO-XYZ", "text"))
        val raw = String(p.encode(), Charsets.ISO_8859_1)
        assertFalse(raw.contains("TEXTO-SECRETO-XYZ"))
        assertFalse(raw.contains("\"n\""))
    }

    @Test fun tamperedPacketIsRejected() {
        val b = c.seal(Mesh.T_CHAT, MeshMsgs.chat("d", "n", "oi", "text")).encode()
        b[b.size - 5] = (b[b.size - 5].toInt() xor 1).toByte()
        assertNull(c.open(Packet.decode(b)!!))
        // mudar id ou hora (autenticados) também invalida
        val b2 = c.seal(Mesh.T_CHAT, MeshMsgs.chat("d", "n", "oi", "text")).encode()
        b2[6] = (b2[6].toInt() xor 1).toByte()
        assertNull(c.open(Packet.decode(b2)!!))
    }

    @Test fun strangerFromAnotherGroupStillCarriesPacket() {
        // Rede X manda uma mensagem. Um aparelho da rede H (chave diferente) recebe pelo Bluetooth:
        // não consegue ler o conteúdo, mas ainda assim guarda e repassa adiante (como o MeshManager faz).
        val cX = MeshCrypto("chave-da-rede-X")
        val cH = MeshCrypto("chave-da-rede-H")
        val original = cX.seal(Mesh.T_CHAT, MeshMsgs.chat("d", "n", "mensagem da rede X", "text"))
        val bytes = original.encode()

        // é o que MeshManager.handle() faz com todo pacote recebido, de qualquer rede:
        val received = Packet.decode(bytes)!!
        assertNull(cH.open(received)) // rede H não lê o conteúdo
        val forwarded = received.nextHop()
        assertNotNull(forwarded) // mas ainda repassa, com um salto a mais
        val storeH = PacketStore()
        storeH.keep(forwarded!!, mine = false)
        assertEquals(1, storeH.size()) // guardado para entregar ao próximo vizinho, mesmo sem a chave
        // quando finalmente chega perto de outro aparelho da rede X (ou da própria Base X), ele lê normalmente
        assertNotNull(cX.open(forwarded))
    }

    @Test fun relayChangesOnlyTtlAndHops() {
        val p = c.seal(Mesh.T_CHAT, MeshMsgs.chat("d", "n", "oi", "text"))
        val n = p.nextHop()!!
        assertEquals(p.ttl - 1, n.ttl)
        assertEquals(1, n.hops)
        assertNotNull(c.open(n))   // ttl/saltos não entram na autenticação: repassar não quebra o pacote
    }

    @Test fun ttlRunsOut() {
        var p: Packet? = c.seal(Mesh.T_CHAT, MeshMsgs.chat("d", "n", "oi", "text"))
        var hops = 0
        while (p != null) { p = p.nextHop(); if (p != null) hops++ }
        assertEquals(Mesh.START_TTL - 1, hops)
    }

    @Test fun badPacketsRejected() {
        assertNull(Packet.decode(ByteArray(10)))
        val b = c.seal(Mesh.T_CHAT, MeshMsgs.chat("d", "n", "oi", "text")).encode()
        assertNull(Packet.decode(b.copyOf(b.size - 1)))
        val z = b.copyOf(); z[0] = 0
        assertNull(Packet.decode(z))
    }

    @Test fun framesSurviveFragmentation() {
        val p1 = c.seal(Mesh.T_CHAT, MeshMsgs.chat("d", "n", "um", "text"), ByteArray(3000) { 1 }).encode()
        val p2 = c.seal(Mesh.T_PRES, MeshMsgs.pres("d", "n", true, "abcd1234", -27.6, -48.5, 8f), ephemeral = true).encode()
        val stream = FrameReader.frame(p1) + FrameReader.frame(p2)
        val r = FrameReader()
        val got = ArrayList<ByteArray>()
        var i = 0
        while (i < stream.size) { val n = minOf(20, stream.size - i); got += r.feed(stream.copyOfRange(i, i + n)); i += n }
        assertEquals(2, got.size)
        assertArrayEquals(p1, got[0])
        assertArrayEquals(p2, got[1])
    }

    @Test fun garbageStreamIsDropped() {
        val r = FrameReader()
        assertTrue(r.feed(byteArrayOf(0xFF.toByte(), 0xFF.toByte(), 1, 2, 3)).isEmpty())
        val p = c.seal(Mesh.T_CHAT, MeshMsgs.chat("d", "n", "ok", "text")).encode()
        assertEquals(1, r.feed(FrameReader.frame(p)).size)   // recuperou
    }

    @Test fun storeDedupesAndExpires() {
        var t = 1_000_000L
        val s = PacketStore(now = { t })
        val p = c.seal(Mesh.T_CHAT, MeshMsgs.chat("d", "n", "oi", "text"), nowMs = t)
        assertTrue(s.markSeen(p.idHex))
        assertFalse(s.markSeen(p.idHex))
        s.keep(p, mine = false)
        assertEquals(1, s.pending(emptySet(), true, 100_000).size)
        assertEquals(0, s.pending(setOf(p.idHex), true, 100_000).size)       // já enviado a esse vizinho
        assertEquals(0, s.pending(emptySet(), false, 100_000).size)          // sem permissão de repassar os dos outros
        t += Mesh.KEEP_MS + 1
        assertEquals(0, s.pending(emptySet(), true, 100_000).size)           // venceu
    }

    @Test fun ephemeralExpiresSoonerAndDurableGoesFirst() {
        var t = 5_000_000L
        val s = PacketStore(now = { t })
        val chat = c.seal(Mesh.T_CHAT, MeshMsgs.chat("d", "n", "a", "text"), nowMs = t)
        val pres = c.seal(Mesh.T_PRES, MeshMsgs.pres("d", "n", false, "t", null, null, null), nowMs = t, ephemeral = true)
        s.keep(pres, true); s.keep(chat, true)
        val l = s.pending(emptySet(), true, 100_000)
        assertEquals(chat.idHex, l[0].packet.idHex)
        t += Mesh.KEEP_EPHEMERAL_MS + 1
        val l2 = s.pending(emptySet(), true, 100_000)
        assertEquals(1, l2.size)
        assertEquals(chat.idHex, l2[0].packet.idHex)
    }

    @Test fun byteBudgetRespected() {
        val t = 9_000_000L
        val s = PacketStore(now = { t })
        repeat(5) { s.keep(c.seal(Mesh.T_CHAT, MeshMsgs.chat("d", "n", "m$it", "text"), ByteArray(1000), nowMs = t), true) }
        val one = s.pending(emptySet(), true, 1_300)
        assertEquals(1, one.size)
    }

    @Test fun storeCapsPacketCount() {
        val t = 1L
        val s = PacketStore(now = { t }, maxPackets = 10)
        repeat(25) { s.keep(c.seal(Mesh.T_CHAT, MeshMsgs.chat("d", "n", "m$it", "text"), nowMs = t), false) }
        assertTrue(s.size() <= 10)
    }

    @Test fun implausibleTimeRejected() {
        val s = PacketStore(now = { 1_700_000_000_000L })
        val old = c.seal(Mesh.T_CHAT, MeshMsgs.chat("d", "n", "x", "text"), nowMs = 1_700_000_000_000L - 10 * 3600_000L)
        assertFalse(s.plausible(old))
        val ok = c.seal(Mesh.T_CHAT, MeshMsgs.chat("d", "n", "x", "text"), nowMs = 1_700_000_000_000L - 60_000L)
        assertTrue(s.plausible(ok))
    }

    @Test fun presenceCarriesLocation() {
        val p = c.seal(Mesh.T_PRES, MeshMsgs.pres("d", "Base", true, "aabbccdd", -27.5912345, -48.5498765, 12.4f), ephemeral = true)
        val m = c.open(p)!!
        assertTrue(m.json.getBoolean("b"))
        assertEquals(-27.5912345, m.json.getDouble("la"), 2e-6)
        assertEquals(12, m.json.getInt("ac"))
        assertEquals("aabbccdd", m.json.getString("g"))
    }
}
