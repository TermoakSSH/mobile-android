package com.termoak.app.data

import com.termoak.ffi.AiChoice
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** The AI of a conversation: it shows what it uses and sends only what was changed. */
class AiPickTest {
    @Test
    fun followsTheConversation() {
        val p = AiPick()
        assertNull(p.choice)
        p.follow("gemini::gemini-2.5-flash", "high")
        assertEquals("gemini", p.provider)
        assertEquals("gemini-2.5-flash", p.model)
        assertEquals("high", p.effort)
        // Nothing was changed: the message keeps the conversation's AI.
        assertNull(p.choice)
        p.follow("auto", null)
        assertNull(p.provider)
        assertNull(p.effort)
    }

    @Test
    fun sendsOnlyWhatChanged() {
        val p = AiPick()
        p.follow("claude", "low")
        p.choose("claude", null, "max")
        assertEquals(AiChoice(null, "max"), p.choice)
        p.choose("codex", "gpt", "max")
        assertEquals(AiChoice("codex::gpt", "max"), p.choice)
        // Back to the defaults is a change too.
        p.choose(null, null, null)
        assertEquals(AiChoice("", ""), p.choice)
        // While choosing, what the server says does not undo it.
        p.follow("claude", "low")
        assertNull(p.provider)
        p.sent()
        assertNull(p.choice)
        p.follow("claude", "low")
        assertEquals("claude", p.provider)
        assertEquals("low", p.effort)
    }
}
