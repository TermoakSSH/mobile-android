package com.termoak.app.files

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withStyle

/**
 * Lightweight zero-dependency syntax highlighter for the in-app SFTP text
 * viewer/editor (JSON, YAML/TOML/INI, shell/Nginx/Dockerfile, Rust/Python/JS/Kotlin/SQL).
 */
object SyntaxHighlight {
    /** Longer texts are shown plain: colouring them on every key stroke would make typing slow. */
    const val MAX_CHARS = 80_000

    /** A line longer than this (minified JSON) stays plain. */
    private const val MAX_LINE = 5_000

    enum class Kind { PLAIN, COMMENT, STRING, KEYWORD, NUMBER, KEY }
    enum class Lang { JSON, YAML_TOML, SHELL_CONF, CODE, PLAIN }

    private val keywords = setOf(
        "fn", "let", "mut", "pub", "struct", "enum", "impl", "trait", "match", "if", "else", "for",
        "while", "loop", "return", "async", "await", "use", "mod", "const", "val", "var", "fun",
        "class", "object", "true", "false", "null", "none", "def", "import", "from", "try", "catch",
        "except", "finally", "function", "export", "default", "new", "switch", "case", "break",
        "select", "where", "insert", "update", "delete", "create", "table", "server", "location",
        "upstream", "proxy_pass", "listen", "root", "fi", "then", "do", "done", "run", "cmd", "copy",
    )

    fun languageOf(filename: String): Lang {
        val lower = filename.lowercase()
        val ext = lower.substringAfterLast('.', "")
        if (lower == "dockerfile" || lower.endsWith(".dockerfile")) return Lang.SHELL_CONF
        return when (ext) {
            "json", "jsonc" -> Lang.JSON
            "yml", "yaml", "toml", "ini", "env", "properties" -> Lang.YAML_TOML
            "sh", "bash", "zsh", "conf", "cfg", "nginx", "caddy", "service", "timer" -> Lang.SHELL_CONF
            "rs", "py", "js", "mjs", "ts", "tsx", "go", "c", "h", "cpp", "kt", "kts", "java", "swift", "sql", "rb", "php" -> Lang.CODE
            else -> Lang.PLAIN
        }
    }

    fun tokenizeLine(line: String, lang: Lang): List<Pair<String, Kind>> {
        if (lang == Lang.PLAIN || line.isEmpty() || line.length > MAX_LINE) return listOf(line to Kind.PLAIN)
        val trimmed = line.trimStart()
        if ((lang == Lang.YAML_TOML || lang == Lang.SHELL_CONF) && trimmed.startsWith("#")) {
            return listOf(line to Kind.COMMENT)
        }
        if (lang == Lang.CODE && (trimmed.startsWith("//") || trimmed.startsWith("#"))) {
            return listOf(line to Kind.COMMENT)
        }
        if (lang == Lang.YAML_TOML) {
            if (trimmed.startsWith("[") && trimmed.endsWith("]")) return listOf(line to Kind.KEYWORD)
            val eq = line.indexOf('=').takeIf { it >= 0 } ?: line.indexOf(':').takeIf { it >= 0 }
            if (eq != null) {
                return listOf(line.substring(0, eq + 1) to Kind.KEY) + scanInline(line.substring(eq + 1), lang)
            }
        }
        return scanInline(line, lang)
    }

    private fun scanInline(s: String, lang: Lang): List<Pair<String, Kind>> {
        val out = mutableListOf<Pair<String, Kind>>()
        var i = 0
        var plainStart = 0
        fun flush(end: Int) {
            if (end > plainStart) out.add(s.substring(plainStart, end) to Kind.PLAIN)
        }
        while (i < s.length) {
            val c = s[i]
            if ((c == '#' && (lang == Lang.YAML_TOML || lang == Lang.SHELL_CONF)) ||
                (c == '/' && i + 1 < s.length && s[i + 1] == '/' && lang == Lang.CODE)
            ) {
                flush(i)
                out.add(s.substring(i) to Kind.COMMENT)
                return out
            }
            if (c == '"' || c == '\'') {
                flush(i)
                val q = c
                val start = i++
                while (i < s.length) {
                    if (s[i] == '\\' && i + 1 < s.length) { i += 2; continue }
                    if (s[i] == q) { i++; break }
                    i++
                }
                var next = i
                while (next < s.length && s[next].isWhitespace()) next++
                val kind = if (lang == Lang.JSON && next < s.length && s[next] == ':') Kind.KEY else Kind.STRING
                out.add(s.substring(start, i) to kind)
                plainStart = i
                continue
            }
            if (c.isDigit() && (i == 0 || !(s[i - 1].isLetterOrDigit() || s[i - 1] == '_'))) {
                val start = i
                while (i < s.length && (s[i].isDigit() || s[i] == '.')) i++
                flush(start)
                out.add(s.substring(start, i) to Kind.NUMBER)
                plainStart = i
                continue
            }
            if (c.isLetter() || c == '_') {
                val start = i
                while (i < s.length && (s[i].isLetterOrDigit() || s[i] == '_')) i++
                val word = s.substring(start, i)
                if (word.lowercase() in keywords) {
                    flush(start)
                    out.add(word to Kind.KEYWORD)
                    plainStart = i
                }
                continue
            }
            i++
        }
        flush(s.length)
        return out
    }

    /** Whether [highlight] colours it (it takes a while: not on the main thread). */
    fun colours(text: String, filename: String): Boolean = text.length <= MAX_CHARS && languageOf(filename) != Lang.PLAIN

    fun highlight(text: String, filename: String, dark: Boolean): AnnotatedString {
        if (!colours(text, filename)) return AnnotatedString(text)
        val lang = languageOf(filename)
        val comment = if (dark) Color(0xFF8B949E) else Color(0xFF6E7781)
        val str = if (dark) Color(0xFF9FD36B) else Color(0xFF116329)
        val kw = if (dark) Color(0xFF7CB7F5) else Color(0xFF0550AE)
        val num = if (dark) Color(0xFFE7C15A) else Color(0xFF953800)
        val key = if (dark) Color(0xFF6FD6CF) else Color(0xFF0A3069)
        return buildAnnotatedString {
            val lines = text.split('\n')
            lines.forEachIndexed { idx, line ->
                tokenizeLine(line, lang).forEach { (tok, kind) ->
                    val color = when (kind) {
                        Kind.PLAIN -> Color.Unspecified
                        Kind.COMMENT -> comment
                        Kind.STRING -> str
                        Kind.KEYWORD -> kw
                        Kind.NUMBER -> num
                        Kind.KEY -> key
                    }
                    if (color == Color.Unspecified) append(tok)
                    else withStyle(SpanStyle(color = color)) { append(tok) }
                }
                if (idx < lines.lastIndex) append('\n')
            }
        }
    }

    /**
     * The colours of [old] on [text], a later version of it: they stay in
     * the start and the end that are the same (moved by what was typed).
     */
    fun carry(old: AnnotatedString, text: String): AnnotatedString {
        if (old.text == text) return old
        val shorter = minOf(old.length, text.length)
        var start = 0
        while (start < shorter && old.text[start] == text[start]) start++
        var end = 0
        while (end < shorter - start && old.text[old.length - 1 - end] == text[text.length - 1 - end]) end++
        val moved = text.length - old.length
        val tail = old.length - end
        val spans = old.spanStyles.mapNotNull { s ->
            when {
                s.end <= start -> s
                s.start >= tail -> s.copy(start = s.start + moved, end = s.end + moved)
                else -> null
            }
        }
        return AnnotatedString(text, spans)
    }
}
