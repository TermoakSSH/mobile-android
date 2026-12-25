package com.termoak.app.files

import com.termoak.app.files.SyntaxHighlight.Kind
import com.termoak.app.files.SyntaxHighlight.Lang
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The colours of the text viewer and editor. */
class SyntaxHighlightTest {
    @Test
    fun tokens() {
        val json = SyntaxHighlight.tokenizeLine(""""port"  : 8080, "ok": true""", Lang.JSON)
        assertTrue(("\"port\"" to Kind.KEY) in json && ("8080" to Kind.NUMBER) in json && ("true" to Kind.KEYWORD) in json)
        assertEquals(Lang.SHELL_CONF, SyntaxHighlight.languageOf("nginx.conf"))
        assertEquals(listOf("  # note" to Kind.COMMENT), SyntaxHighlight.tokenizeLine("  # note", Lang.YAML_TOML))
        // Whatever the line, nothing of it is lost.
        listOf("a = \"b", "x // y", "'it\\'s' 12.5ms fn_1", "\"", "").forEach { line ->
            Lang.entries.forEach { lang -> assertEquals(line, SyntaxHighlight.tokenizeLine(line, lang).joinToString("") { it.first }) }
        }
    }

    @Test
    fun limits() {
        val line = "{" + "\"a\":1,".repeat(2_000) + "}"
        assertEquals(listOf(line to Kind.PLAIN), SyntaxHighlight.tokenizeLine(line, Lang.JSON))
        assertTrue(SyntaxHighlight.colours("a", "a.json"))
        assertFalse(SyntaxHighlight.colours("a".repeat(SyntaxHighlight.MAX_CHARS + 1), "a.json"))
        assertFalse(SyntaxHighlight.colours("a", "a.txt"))
        assertTrue(SyntaxHighlight.highlight("let a = 1", "a.txt", true).spanStyles.isEmpty())
    }

    @Test
    fun coloursStayWhileTyping() {
        val old = SyntaxHighlight.highlight("let a = 1\nlet b = 2", "a.rs", true)
        fun coloured(s: androidx.compose.ui.text.AnnotatedString) = s.spanStyles.map { s.text.substring(it.start, it.end) }
        assertEquals(listOf("let", "1", "let", "2"), coloured(old))
        val typed = SyntaxHighlight.carry(old, "let a = 15;\nlet b = 2")
        assertEquals("let a = 15;\nlet b = 2", typed.text)
        assertEquals(listOf("let", "1", "let", "2"), coloured(typed))
        assertEquals(listOf("let", "let", "2"), coloured(SyntaxHighlight.carry(old, "let a = \nlet b = 2")))
        assertTrue(coloured(SyntaxHighlight.carry(old, "")).isEmpty())
        // Pasting over it all, or repeated text, never leaves a colour out of the text.
        listOf("l", "let", "let a = 1\nlet a = 1\nlet b = 2", "2").forEach { t ->
            val c = SyntaxHighlight.carry(old, t)
            assertTrue(t, c.spanStyles.all { it.start in 0..it.end && it.end <= t.length })
        }
    }
}
