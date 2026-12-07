package com.tunnelnet

import com.tunnelnet.mesh.FrameReader
import com.tunnelnet.mesh.Mesh
import com.tunnelnet.mesh.MeshCrypto
import com.tunnelnet.mesh.MeshMsgs
import com.tunnelnet.mesh.Packet
import com.tunnelnet.mesh.PacketStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Simula dois aparelhos (A e B) do MESMO grupo trocando presença e mensagem pela malha, como o
 * Bluetooth faz: A cifra e "transmite" os bytes, B decodifica e abre. Garante que um membro comum
 * vê o outro — inclusive quando um deles é a Base.
 */
class MeshExchangeTest {

    private val groupKey = "chave-do-grupo-de-teste-123456"

    /** "transmite" o pacote de A para B: serializa como no ar e B decodifica. */
    private fun wire(p: Packet): Packet {
        val framed = FrameReader.frame(p.encode())
        val frames = FrameReader().feed(framed)
        assertEquals(1, frames.size)
        return Packet.decode(frames[0])!!
    }

    @Test fun memberSeesCreatorPresence() {
        val a = MeshCrypto(groupKey) // criador
        val b = MeshCrypto(groupKey) // membro que entrou pelo QR
        val pres = a.seal(Mesh.T_PRES, MeshMsgs.pres("idA", "Criador", base = true, tag = "t1", lat = -27.59, lon = -48.54, acc = 12f, pub = "PKA"))
        val got = b.open(wire(pres))
        assertNotNull("membro tem de abrir a presença do criador", got)
        assertEquals(Mesh.T_PRES, got!!.type)
        assertEquals("idA", got.json.optString("d"))
        assertEquals("Criador", got.json.optString("n"))
        assertTrue(got.json.optBoolean("b"))
        assertEquals(-27.59, got.json.optDouble("la"), 1e-6)
        assertEquals("PKA", got.json.optString("pk"))
    }

    @Test fun bothDirectionsWork() {
        val a = MeshCrypto(groupKey)
        val b = MeshCrypto(groupKey)
        val aToB = b.open(wire(a.seal(Mesh.T_CHAT, MeshMsgs.chat("idA", "A", "oi do A", "text"))))
        val bToA = a.open(wire(b.seal(Mesh.T_CHAT, MeshMsgs.chat("idB", "B", "oi do B", "text"))))
        assertEquals("oi do A", aToB!!.json.optString("x"))
        assertEquals("oi do B", bToA!!.json.optString("x"))
    }

    @Test fun differentGroupCannotRead() {
        val a = MeshCrypto(groupKey)
        val other = MeshCrypto("outro-grupo-qualquer")
        assertNull("quem é de outro grupo não abre", other.open(wire(a.seal(Mesh.T_CHAT, MeshMsgs.chat("idA", "A", "segredo", "text")))))
    }

    @Test fun relayKeepsItReadable() {
        // A manda; um aparelho no meio (C, de outro grupo) repassa sem ler; B (do grupo) lê o repassado.
        val a = MeshCrypto(groupKey)
        val b = MeshCrypto(groupKey)
        val p = a.seal(Mesh.T_CHAT, MeshMsgs.chat("idA", "A", "via salto", "text"))
        val relayed = wire(p).nextHop()!!   // C repassa (1 salto)
        assertEquals(1, relayed.hops)
        val got = b.open(wire(relayed))
        assertEquals("via salto", got!!.json.optString("x"))
    }

    @Test fun storeDedupAndRelay() {
        var clock = 1_000_000L
        val store = PacketStore(now = { clock })
        val a = MeshCrypto(groupKey)
        val p = a.seal(Mesh.T_CHAT, MeshMsgs.chat("idA", "A", "x", "text"), nowMs = clock)
        assertTrue(store.plausible(p))
        assertTrue("primeira vez", store.markSeen(p.idHex))
        assertFalse("não repete", store.markSeen(p.idHex))
        store.keep(p.nextHop()!!, mine = false)
        assertEquals(1, store.pending(emptySet(), allowForeign = true, maxBytes = 48 * 1024).size)
        assertEquals("sem repasse de terceiros, nada sai", 0, store.pending(emptySet(), allowForeign = false, maxBytes = 48 * 1024).size)
    }

    @Test fun privateEnvelopeRelaysOpaque() {
        // Conversa privada: a Base (ou qualquer um) repassa o envelope sem conseguir ler o conteúdo.
        val a = MeshCrypto(groupKey)
        val b = MeshCrypto(groupKey)
        val env = "e1:conteudo-cifrado-ponta-a-ponta"
        val got = b.open(wire(a.seal(Mesh.T_PRIV, MeshMsgs.priv("idA", "A", "idB", env))))
        assertEquals(Mesh.T_PRIV, got!!.type)
        assertEquals("idB", got.json.optString("to"))
        assertEquals(env, got.json.optString("e"))
    }
}
