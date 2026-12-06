package com.tunnelbridge

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SessionTest {
    private val s = Session("base1", "chave123", listOf("192.168.43.1", "10.0.0.5"), 10808, 10809, "Pixel", family = false)

    @Test fun idaEVolta() {
        val p = Session.parse(s.toJson())
        assertNotNull(p)
        assertEquals(s, p)
    }

    @Test fun modoFamiliaIdaEVolta() {
        val p = Session.parse(s.copy(family = true).toJson())
        assertTrue(p!!.family)
    }

    @Test fun semFamiliaNaoGravaMarca() {
        assertFalse(JSONObject(s.toJson()).has("f"))
        assertFalse(Session.parse(s.toJson())!!.family)
    }

    @Test fun qrAntigoOuLixoEhRecusado() {
        assertNull(Session.parse(JSONObject(s.toJson()).put("v", 2).toString()))
        assertNull(Session.parse(JSONObject(s.toJson()).put("app", "Outro").toString()))
        assertNull(Session.parse("isso não é json"))
        assertNull(Session.parse(null))
        assertNull(Session.parse(""))
    }
}
