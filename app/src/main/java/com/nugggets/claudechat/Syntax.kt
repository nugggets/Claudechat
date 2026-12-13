package com.nugggets.claudechat

import android.graphics.Typeface
import android.text.Spannable
import android.text.SpannableStringBuilder
import android.text.style.ForegroundColorSpan
import android.text.style.StyleSpan

/**
 * Быстрая нативная подсветка синтаксиса (однопроходный токенизатор, без внешних библиотек).
 * Поддерживает Kotlin, Java, Python, JS/TS, C/C++, Go, Rust, Swift, JSON, HTML/XML/SVG, CSS, Bash, SQL, YAML.
 */
object Syntax {
    private const val FLAG = Spannable.SPAN_EXCLUSIVE_EXCLUSIVE
    private const val MAX_HIGHLIGHT_CHARS = 45_000
    private val TRIPLE_DQ = "\"".repeat(3)
    private val TRIPLE_SQ = "'".repeat(3)

    private data class Colors(
        val keyword: Int,
        val string: Int,
        val comment: Int,
        val number: Int,
        val type: Int,
        val func: Int,
        val attr: Int
    )

    private fun colors(): Colors = if (Pal.dark) {
        if (Pal.theme == AppTheme.GRAPHITE) {
            Colors(
                keyword = 0xFFC792EA.toInt(),
                string = 0xFF98C379.toInt(),
                comment = 0xFF6B778D.toInt(),
                number = 0xFFF78C6C.toInt(),
                type = 0xFF82AAFF.toInt(),
                func = 0xFF89DDFF.toInt(),
                attr = 0xFFFFCB6B.toInt()
            )
        } else {
            Colors(
                keyword = 0xFFE89172.toInt(),
                string = 0xFFA3BE8C.toInt(),
                comment = 0xFF7D7A72.toInt(),
                number = 0xFFD0A9F5.toInt(),
                type = 0xFF88C0D0.toInt(),
                func = 0xFFEBCB8B.toInt(),
                attr = 0xFFDF9F70.toInt()
            )
        }
    } else {
        Colors(
            keyword = 0xFFB54524.toInt(),
            string = 0xFF2F7A3E.toInt(),
            comment = 0xFF8A867C.toInt(),
            number = 0xFF7A3E9D.toInt(),
            type = 0xFF1D628A.toInt(),
            func = 0xFF965B0A.toInt(),
            attr = 0xFF8A4B16.toInt()
        )
    }

    private val kwCommon = setOf(
        "if", "else", "for", "while", "do", "switch", "case", "default", "break", "continue",
        "return", "try", "catch", "finally", "throw", "throws", "new", "delete", "this", "super",
        "class", "interface", "enum", "struct", "union", "extends", "implements", "import", "export",
        "package", "from", "as", "is", "in", "of", "public", "private", "protected", "internal",
        "static", "final", "const", "var", "val", "let", "fun", "function", "def", "async", "await",
        "yield", "void", "null", "nil", "none", "true", "false", "override", "abstract", "open",
        "sealed", "data", "object", "companion", "init", "when", "by", "lazy", "lateinit",
        "suspend", "inline", "reified", "typealias", "typeof", "instanceof", "mut", "pub", "fn",
        "impl", "trait", "match", "use", "mod", "crate", "ref", "move", "go", "defer", "chan",
        "select", "range", "func", "type", "map", "lambda", "with", "pass", "raise", "assert",
        "global", "nonlocal", "elif", "and", "or", "not", "print", "self", "cls",
        "True", "False", "None"
    )

    private val kwSql = setOf(
        "select", "from", "where", "insert", "into", "values", "update", "set", "delete",
        "create", "table", "alter", "drop", "index", "view", "join", "inner", "left", "right",
        "outer", "on", "group", "by", "order", "asc", "desc", "having", "limit", "offset",
        "as", "and", "or", "not", "in", "is", "null", "like", "between", "distinct", "count",
        "sum", "avg", "min", "max", "union", "all", "primary", "key", "foreign", "references",
        "default", "unique", "case", "when", "then", "else", "end", "exists", "begin", "commit"
    )

    private val kwShell = setOf(
        "if", "then", "else", "elif", "fi", "for", "while", "do", "done", "case", "esac", "in",
        "function", "return", "exit", "export", "local", "echo", "printf", "cd", "ls", "cp",
        "mv", "rm", "mkdir", "cat", "grep", "sed", "awk", "find", "chmod", "chown", "curl",
        "wget", "git", "gradle", "unzip", "zip", "tar", "pkg", "apt", "pip", "python", "python3",
        "node", "npm", "sudo", "true", "false", "test"
    )

    private fun spanColor(sb: SpannableStringBuilder, start: Int, end: Int, color: Int, italic: Boolean = false) {
        if (start >= end || start < 0 || end > sb.length) return
        sb.setSpan(ForegroundColorSpan(color), start, end, FLAG)
        if (italic) sb.setSpan(StyleSpan(Typeface.ITALIC), start, end, FLAG)
    }

    fun highlight(code: String, langRaw: String): CharSequence {
        if (code.isEmpty() || code.length > MAX_HIGHLIGHT_CHARS) return code
        val lang = langRaw.trim().lowercase().substringBefore(':').substringBefore(' ')
        val c = colors()
        val sb = SpannableStringBuilder(code)
        return when (lang) {
            "json" -> highlightJson(sb, code, c)
            "html", "htm", "xml", "svg" -> highlightMarkup(sb, code, c)
            "css", "scss" -> highlightCss(sb, code, c)
            "yml", "yaml" -> highlightYaml(sb, code, c)
            "sql" -> highlightGeneric(sb, code, c, kwSql, hashComment = false, dashComment = true, slashComment = true, caseInsensitive = true)
            "sh", "bash", "shell", "zsh", "termux" -> highlightGeneric(sb, code, c, kwShell, hashComment = true, dashComment = false, slashComment = false, shellVars = true)
            "py", "python" -> highlightGeneric(sb, code, c, kwCommon, hashComment = true, dashComment = false, slashComment = false)
            "txt", "text", "plain", "log", "csv" -> code
            else -> highlightGeneric(sb, code, c, kwCommon, hashComment = false, dashComment = false, slashComment = true)
        }
    }

    private fun highlightJson(sb: SpannableStringBuilder, s: String, c: Colors): CharSequence {
        val n = s.length
        var i = 0
        while (i < n) {
            val ch = s[i]
            if (ch == '"') {
                val start = i
                i++
                while (i < n && s[i] != '"') {
                    if (s[i] == '\\' && i + 1 < n) i += 2 else i++
                }
                if (i < n) i++
                var j = i
                while (j < n && (s[j] == ' ' || s[j] == '\t')) j++
                val isKey = j < n && s[j] == ':'
                spanColor(sb, start, i, if (isKey) c.type else c.string)
            } else if (ch == '-' || ch in '0'..'9') {
                val start = i
                i++
                while (i < n && (s[i] in '0'..'9' || s[i] in ".eE+-")) i++
                spanColor(sb, start, i, c.number)
            } else if (ch in 'a'..'z') {
                val start = i
                while (i < n && s[i] in 'a'..'z') i++
                val w = s.substring(start, i)
                if (w == "true" || w == "false" || w == "null") spanColor(sb, start, i, c.keyword)
            } else {
                i++
            }
        }
        return sb
    }

    private fun highlightMarkup(sb: SpannableStringBuilder, s: String, c: Colors): CharSequence {
        val n = s.length
        var i = 0
        while (i < n) {
            if (s.startsWith("<!--", i)) {
                val end = s.indexOf("-->", i + 4).let { if (it < 0) n else it + 3 }
                spanColor(sb, i, end, c.comment, italic = true)
                i = end
                continue
            }
            if (s[i] == '<' && i + 1 < n && (s[i + 1].isLetter() || s[i + 1] == '/' || s[i + 1] == '!')) {
                val tagStart = i
                i++
                if (i < n && (s[i] == '/' || s[i] == '!')) i++
                val nameStart = i
                while (i < n && (s[i].isLetterOrDigit() || s[i] in "-_:")) i++
                if (i > nameStart) spanColor(sb, tagStart, i, c.keyword)

                while (i < n && s[i] != '>') {
                    when {
                        s[i] == '"' || s[i] == '\'' -> {
                            val q = s[i]
                            val st = i
                            i++
                            while (i < n && s[i] != q) i++
                            if (i < n) i++
                            spanColor(sb, st, i, c.string)
                        }
                        s[i].isLetter() || s[i] == ':' || s[i] == '-' -> {
                            val aStart = i
                            while (i < n && (s[i].isLetterOrDigit() || s[i] in "-_:")) i++
                            spanColor(sb, aStart, i, c.attr)
                        }
                        else -> i++
                    }
                }
                if (i < n && s[i] == '>') {
                    spanColor(sb, i, i + 1, c.keyword)
                    i++
                }
                continue
            }
            i++
        }
        return sb
    }

    private fun highlightCss(sb: SpannableStringBuilder, s: String, c: Colors): CharSequence {
        val n = s.length
        var i = 0
        var inBlock = false
        while (i < n) {
            if (s.startsWith("/*", i)) {
                val end = s.indexOf("*/", i + 2).let { if (it < 0) n else it + 2 }
                spanColor(sb, i, end, c.comment, italic = true)
                i = end
                continue
            }
            val ch = s[i]
            when {
                ch == '{' -> { inBlock = true; i++ }
                ch == '}' -> { inBlock = false; i++ }
                ch == '"' || ch == '\'' -> {
                    val st = i; i++
                    while (i < n && s[i] != ch) { if (s[i] == '\\' && i + 1 < n) i += 2 else i++ }
                    if (i < n) i++
                    spanColor(sb, st, i, c.string)
                }
                ch == '#' && inBlock -> {
                    val st = i; i++
                    while (i < n && s[i].isLetterOrDigit()) i++
                    spanColor(sb, st, i, c.number)
                }
                ch == '@' -> {
                    val st = i; i++
                    while (i < n && (s[i].isLetterOrDigit() || s[i] == '-')) i++
                    spanColor(sb, st, i, c.keyword)
                }
                ch in '0'..'9' && inBlock -> {
                    val st = i; i++
                    while (i < n && (s[i].isLetterOrDigit() || s[i] in ".%")) i++
                    spanColor(sb, st, i, c.number)
                }
                ch.isLetter() || ch == '-' || ch == '.' -> {
                    val st = i; i++
                    while (i < n && (s[i].isLetterOrDigit() || s[i] in "-_")) i++
                    var j = i
                    while (j < n && (s[j] == ' ' || s[j] == '\t')) j++
                    if (inBlock && j < n && s[j] == ':') {
                        spanColor(sb, st, i, c.type)
                    } else if (!inBlock) {
                        spanColor(sb, st, i, c.attr)
                    }
                }
                else -> i++
            }
        }
        return sb
    }

    private fun highlightYaml(sb: SpannableStringBuilder, s: String, c: Colors): CharSequence {
        var idx = 0
        for (line in s.split('\n')) {
            val lineEnd = idx + line.length
            val trimmed = line.trimStart()
            if (trimmed.startsWith("#")) {
                spanColor(sb, idx, lineEnd, c.comment, italic = true)
            } else {
                val colon = line.indexOf(':')
                if (colon > 0) {
                    val keyPart = line.substring(0, colon)
                    if (!keyPart.contains('"') && !keyPart.contains('\'')) {
                        val dashOff = keyPart.indexOf("- ").let { if (it >= 0 && keyPart.substring(0, it).isBlank()) it + 2 else 0 }
                        spanColor(sb, idx + dashOff, idx + colon, c.type)
                    }
                    val valPart = line.substring(colon + 1).trim()
                    val vOff = line.indexOf(valPart, colon + 1)
                    if (valPart.isNotEmpty() && vOff >= 0) {
                        when {
                            valPart.startsWith('"') || valPart.startsWith('\'') ->
                                spanColor(sb, idx + vOff, idx + vOff + valPart.length, c.string)
                            valPart.equals("true", true) || valPart.equals("false", true) || valPart.equals("null", true) ->
                                spanColor(sb, idx + vOff, idx + vOff + valPart.length, c.keyword)
                            valPart.first().isDigit() || valPart.first() == '-' ->
                                spanColor(sb, idx + vOff, idx + vOff + valPart.length, c.number)
                        }
                    }
                }
            }
            idx = lineEnd + 1
        }
        return sb
    }

    private fun highlightGeneric(
        sb: SpannableStringBuilder,
        s: String,
        c: Colors,
        keywords: Set<String>,
        hashComment: Boolean,
        dashComment: Boolean,
        slashComment: Boolean,
        caseInsensitive: Boolean = false,
        shellVars: Boolean = false
    ): CharSequence {
        val n = s.length
        var i = 0
        while (i < n) {
            val ch = s[i]
            if (slashComment && s.startsWith("//", i)) {
                val end = s.indexOf('\n', i + 2).let { if (it < 0) n else it }
                spanColor(sb, i, end, c.comment, italic = true)
                i = end
                continue
            }
            if (slashComment && s.startsWith("/*", i)) {
                val end = s.indexOf("*/", i + 2).let { if (it < 0) n else it + 2 }
                spanColor(sb, i, end, c.comment, italic = true)
                i = end
                continue
            }
            if (hashComment && ch == '#') {
                val end = s.indexOf('\n', i + 1).let { if (it < 0) n else it }
                spanColor(sb, i, end, c.comment, italic = true)
                i = end
                continue
            }
            if (dashComment && s.startsWith("--", i)) {
                val end = s.indexOf('\n', i + 2).let { if (it < 0) n else it }
                spanColor(sb, i, end, c.comment, italic = true)
                i = end
                continue
            }
            if (s.startsWith(TRIPLE_DQ, i) || s.startsWith(TRIPLE_SQ, i)) {
                val delim = s.substring(i, i + 3)
                val end = s.indexOf(delim, i + 3).let { if (it < 0) n else it + 3 }
                spanColor(sb, i, end, c.string)
                i = end
                continue
            }
            if (ch == '"' || ch == '\'' || ch == '`') {
                val st = i
                i++
                while (i < n && s[i] != ch && (ch == '`' || s[i] != '\n')) {
                    if (s[i] == '\\' && i + 1 < n) i += 2 else i++
                }
                if (i < n && s[i] == ch) i++
                spanColor(sb, st, i, c.string)
                continue
            }
            if (ch == '@' && i + 1 < n && s[i + 1].isLetter()) {
                val st = i; i++
                while (i < n && (s[i].isLetterOrDigit() || s[i] == '_')) i++
                spanColor(sb, st, i, c.attr)
                continue
            }
            if (shellVars && ch == '$' && i + 1 < n) {
                val st = i; i++
                if (s[i] == '{') {
                    val end = s.indexOf('}', i + 1).let { if (it < 0) n else it + 1 }
                    spanColor(sb, st, end, c.attr)
                    i = end
                } else {
                    while (i < n && (s[i].isLetterOrDigit() || s[i] == '_')) i++
                    spanColor(sb, st, i, c.attr)
                }
                continue
            }
            if (ch in '0'..'9' && (i == 0 || (!s[i - 1].isLetterOrDigit() && s[i - 1] != '_'))) {
                val st = i
                i++
                if (ch == '0' && i < n && (s[i] == 'x' || s[i] == 'X')) {
                    i++
                    while (i < n && (s[i] in '0'..'9' || s[i] in 'a'..'f' || s[i] in 'A'..'F' || s[i] == '_')) i++
                } else {
                    while (i < n && (s[i] in '0'..'9' || s[i] in "._fFlLuU")) i++
                }
                spanColor(sb, st, i, c.number)
                continue
            }
            if (ch.isLetter() || ch == '_') {
                val st = i
                i++
                while (i < n && (s[i].isLetterOrDigit() || s[i] == '_')) i++
                val word = s.substring(st, i)
                val lookup = if (caseInsensitive) word.lowercase() else word
                when {
                    lookup in keywords -> spanColor(sb, st, i, c.keyword)
                    word[0] in 'A'..'Z' && word.any { it in 'a'..'z' } -> spanColor(sb, st, i, c.type)
                    i < n && s[i] == '(' -> spanColor(sb, st, i, c.func)
                }
                continue
            }
            i++
        }
        return sb
    }
}
