package com.tunnelnet

import com.tunnelnet.mesh.ProfanityFilter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatRulesTest {

    @Test fun antiFloodFivePerBurstThenWaitOrReply() {
        val target = "teste-" + System.nanoTime()
        repeat(5) { assertTrue("envio ${it + 1}", ChatThrottle.tryUse(target)) }
        assertFalse(ChatThrottle.tryUse(target))
        assertTrue(ChatThrottle.waitSeconds(target) in 1..61)
        // a outra pessoa respondeu: libera de novo
        ChatThrottle.noteIncoming(target, System.currentTimeMillis() + 1)
        assertTrue(ChatThrottle.tryUse(target))
    }

    @Test fun antiFloodIsPerConversation() {
        val a = "a-" + System.nanoTime()
        val b = "b-" + System.nanoTime()
        repeat(5) { ChatThrottle.tryUse(a) }
        assertFalse(ChatThrottle.tryUse(a))
        assertTrue(ChatThrottle.tryUse(b))
    }

    @Test fun shortMessages() {
        assertEquals(140, ChatThrottle.CHAR_LIMIT)
    }

    @Test fun profanityIsMasked() {
        assertEquals("que ***** é essa", ProfanityFilter.censor("que porra é essa"))
        assertEquals("PORRADA", ProfanityFilter.censor("PORRADA")) // palavra maior que contém outra não é cortada
        assertEquals("bom dia", ProfanityFilter.censor("bom dia"))
        assertEquals("*******!", ProfanityFilter.censor("Caralho!"))
    }
}
