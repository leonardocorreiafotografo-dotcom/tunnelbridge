package com.tunnelnet

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SecureTest {

    // ---------------- convite do grupo (QR)

    @Test fun groupQrRoundTrip() {
        val txt = GroupQr.build("abcdefghijkl", "k".repeat(32), "Família Silva")
        val g = GroupQr.parse(txt)!!
        assertEquals("abcdefghijkl", g.id)
        assertEquals("k".repeat(32), g.key)
        assertEquals("Família Silva", g.name)
        assertNull(g.legacyBase)
    }

    @Test fun groupQrRejectsJunk() {
        assertNull(GroupQr.parse(null))
        assertNull(GroupQr.parse("WIFI:T:WPA;S:x;P:y;;"))
        assertNull(GroupQr.parse("{\"app\":\"Outro\",\"v\":4,\"t\":\"g\",\"g\":\"abcdefgh\",\"k\":\"" + "k".repeat(32) + "\"}"))
        assertNull(GroupQr.parse("{\"app\":\"TunnelNet\",\"v\":4,\"t\":\"g\",\"g\":\"abc\",\"k\":\"curta\"}"))
    }

    @Test fun oldBaseQrBecomesGroup() {
        val s = Session("base123456", "chave-da-base-com-24-chars", listOf("192.168.43.1"), 10808, 10809, "Moto G", false)
        val g = GroupQr.parse(s.toJson())!!
        assertEquals("chave-da-base-com-24-chars", g.key)
        assertEquals("Moto G", g.name)
        assertNotNull(g.legacyBase)
    }

    // ---------------- canal Wi-Fi cifrado

    @Test fun channelRoundTripAndWrongKey() {
        val a = ChannelCrypto("chave-do-grupo-1")
        val b = ChannelCrypto("chave-do-grupo-2")
        val o = JSONObject().put("deviceId", "abc").put("text", "olá 😀")
        val sealed = a.sealJson(o)
        assertFalse(sealed.contains("olá"))
        assertFalse(sealed.contains("abc"))
        assertEquals("olá 😀", a.openJson(sealed)!!.getString("text"))
        assertNull(b.openJson(sealed))
    }

    @Test fun channelDetectsTampering() {
        val a = ChannelCrypto("k")
        val bytes = a.seal("teste".toByteArray())
        bytes[bytes.size - 1] = (bytes[bytes.size - 1].toInt() xor 1).toByte()
        assertNull(a.open(bytes))
        assertNull(a.open(ByteArray(5)))
    }

    @Test fun socksPasswordNeverLeaksKey() {
        val p1 = ChannelCrypto.socksPassword("chave-secreta", "dev1")
        val p2 = ChannelCrypto.socksPassword("chave-secreta", "dev2")
        val p3 = ChannelCrypto.socksPassword("outra-chave", "dev1")
        assertNotEquals(p1, p2)
        assertNotEquals(p1, p3)
        assertFalse(p1.contains("chave"))
        assertEquals(p1, ChannelCrypto.socksPassword("chave-secreta", "dev1"))
        assertEquals(40, p1.length)
    }

    // ---------------- conversa privada de ponta a ponta

    @Test fun e2eOnlyTheTwoCanRead() {
        val ana = E2E.newKeyPair()
        val bia = E2E.newKeyPair()
        val eve = E2E.newKeyPair()
        val kAna = E2E.pairKey(ana.private, E2E.pubFromString(E2E.pubToString(bia.public))!!, "ana", "bia")
        val kBia = E2E.pairKey(bia.private, ana.public, "bia", "ana")
        val env = E2E.seal(kAna, "ana", "bia", JSONObject().put("x", "segredo").put("k", "text"))
        assertTrue(env.startsWith("e1:"))
        assertFalse(env.contains("segredo"))
        assertEquals("segredo", E2E.open(kBia, "ana", "bia", env)!!.getString("x"))
        // terceiro do grupo, com a chave dele, não abre
        val kEve = E2E.pairKey(eve.private, ana.public, "eve", "ana")
        assertNull(E2E.open(kEve, "ana", "bia", env))
        // trocar remetente/destinatário (reenviar como se fosse de outro) também não abre
        assertNull(E2E.open(kBia, "bia", "ana", env))
    }

    @Test fun e2eKeysSurviveStorage() {
        val kp = E2E.newKeyPair()
        val priv = E2E.privFromBytes(E2E.privToBytes(kp.private))!!
        val other = E2E.newKeyPair()
        val k1 = E2E.pairKey(kp.private, other.public, "a", "b")
        val k2 = E2E.pairKey(priv, other.public, "a", "b")
        assertTrue(k1.encoded.contentEquals(k2.encoded))
        assertNull(E2E.pubFromString("lixo"))
    }

    // ---------------- histórico

    private fun msg(uid: String, time: Long) = ChatMsg(0, "a", "x", time, uid = uid)

    @Test fun groupKeeps24h() {
        val now = 100L * 3600_000L
        val l = listOf(msg("1", now - 25 * 3600_000L), msg("2", now - 23 * 3600_000L), msg("3", now))
        val kept = ChatRetention.pruneGroup(l, now)
        assertEquals(listOf("2", "3"), kept.map { it.uid })
    }

    @Test fun privateKeepsEverythingUpToCap() {
        val l = (1..10).map { msg("$it", it.toLong()) }
        assertEquals(10, ChatRetention.prunePrivate(l).size)
    }

    @Test fun mergeDedupesAndSorts() {
        var l = listOf(msg("a", 10), msg("b", 30))
        l = ChatRetention.merge(l, msg("c", 20))
        assertEquals(listOf("a", "c", "b"), l.map { it.uid })
        val same = ChatRetention.merge(l, msg("c", 99))
        assertTrue(same === l)
    }

    // ---------------- radar

    @Test fun distancesMakeSense() {
        // Florianópolis centro -> São José (uns 7 km)
        val d = Geo.haversine(-27.5954, -48.5480, -27.6136, -48.6366)
        assertTrue(d in 8000.0..10000.0)
        assertEquals(0.0, Geo.haversine(1.0, 1.0, 1.0, 1.0), 0.001)
        val north = Geo.bearing(0.0, 0.0, 1.0, 0.0)
        val east = Geo.bearing(0.0, 0.0, 0.0, 1.0)
        assertEquals(0.0, north, 0.5)
        assertEquals(90.0, east, 0.5)
        assertTrue(Geo.bleMeters(-50) < Geo.bleMeters(-80))
        assertEquals(25f, Geo.hopsMeters(0), 0.01f)
        assertEquals(75f, Geo.hopsMeters(2), 0.01f)
    }

    // ---------------- atualização

    @Test fun versionCheck() {
        assertEquals(30 to "7.0.0", VersionCheck.parse("{\"code\":30,\"name\":\"7.0.0\"}"))
        assertNull(VersionCheck.parse("nada"))
        assertNull(VersionCheck.parse("{\"code\":0}"))
        assertTrue(VersionCheck.isNewer(30, 29))
        assertFalse(VersionCheck.isNewer(30, 30))
    }
}
