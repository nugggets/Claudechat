package com.nugggets.claudechat

import android.content.res.Resources
import android.graphics.Typeface
import android.text.Spannable
import android.text.SpannableStringBuilder
import android.text.method.ArrowKeyMovementMethod
import android.text.style.BackgroundColorSpan
import android.text.style.ClickableSpan
import android.text.style.ForegroundColorSpan
import android.text.style.LeadingMarginSpan
import android.text.style.RelativeSizeSpan
import android.text.style.StrikethroughSpan
import android.text.style.StyleSpan
import android.text.style.TypefaceSpan
import android.text.style.URLSpan
import android.view.MotionEvent
import android.view.ViewConfiguration
import android.widget.TextView
import kotlin.math.abs

sealed class MdBlock {
    class Text(val markdown: String) : MdBlock()
    class Code(val lang: String, val code: String, val fileName: String = "") : MdBlock()
    class Table(val headers: List<String>, val rows: List<List<String>>) : MdBlock()
}

/**
 * Позволяет одновременно выделять текст долгим нажатием И открывать ссылки коротким тапом.
 */
object SelectableLinkMovementMethod : ArrowKeyMovementMethod() {
    private var downX = 0f
    private var downY = 0f
    private var downTime = 0L

    override fun onTouchEvent(widget: TextView, buffer: Spannable, event: MotionEvent): Boolean {
        when (event.action) {
            MotionEvent.ACTION_DOWN -> {
                downX = event.x
                downY = event.y
                downTime = event.eventTime
            }
            MotionEvent.ACTION_UP -> {
                val slop = ViewConfiguration.get(widget.context).scaledTouchSlop
                val dt = event.eventTime - downTime
                if (dt < 450 && abs(event.x - downX) <= slop && abs(event.y - downY) <= slop && !widget.hasSelection()) {
                    var x = event.x.toInt() - widget.totalPaddingLeft + widget.scrollX
                    var y = event.y.toInt() - widget.totalPaddingTop + widget.scrollY
                    val layout = widget.layout
                    if (layout != null && y >= 0 && y <= layout.height) {
                        val line = layout.getLineForVertical(y)
                        val off = layout.getOffsetForHorizontal(line, x.toFloat())
                        val links = buffer.getSpans(off, off, ClickableSpan::class.java)
                        if (links.isNotEmpty()) {
                            try {
                                links[0].onClick(widget)
                                return true
                            } catch (_: Exception) {
                            }
                        }
                    }
                }
            }
        }
        return super.onTouchEvent(widget, buffer, event)
    }
}

/** Разбор Markdown на структурные блоки (текст, карточки кода, таблицы) и оформление inline-элементов. */
object Md {
    // Порядок важен: ссылки [текст](url), инлайн-код, ***жирный курсив***, **жирный**, *курсив*, ~~зачёркнутый~~, голые URL
    private val inlineRe = Regex(
        """\[([^\]\n]+)\]\(([^)\s]+)\)|`([^`\n]+)`|\*\*\*(.+?)\*\*\*|\*\*(.+?)\*\*|(?<![\w*])\*([^*\s][^*\n]*?)\*(?![\w*])|~~(.+?)~~|(https?://[^\s<>()\[\]"']+)"""
    )
    private val numRe = Regex("""^(\s*)(\d+)[.)]\s+(.*)$""")
    private val sepCellRe = Regex("""^:?-{2,}:?$""")
    private val quoteRe = Regex("""^>\s?(.*)$""")
    private val headRe = Regex("""^(#{1,6})\s+(.*)$""")
    private val bulletRe = Regex("""^(\s*)[-*+]\s+(.*)$""")
    private val ruleRe = Regex("""^\s*(?:-\s*){3,}$|^\s*(?:\*\s*){3,}$|^\s*(?:_\s*){3,}$""")
    private val fileLikeRe = Regex("""^([a-zA-Z0-9_.-]+/)*[a-zA-Z0-9_.-]+\.[a-zA-Z0-9]{1,10}$""")
    private const val FLAG = Spannable.SPAN_EXCLUSIVE_EXCLUSIVE

    private fun px(dp: Int): Int = (dp * Resources.getSystem().displayMetrics.density + 0.5f).toInt()

    private fun isSafeUrl(url: String): Boolean {
        val u = url.trim().lowercase()
        return u.startsWith("https://") || u.startsWith("http://") || u.startsWith("mailto:")
    }

    private fun splitTableRow(line: String): List<String> {
        var t = line.trim()
        if (t.startsWith("|")) t = t.substring(1)
        if (t.endsWith("|")) t = t.substring(0, t.length - 1)
        return t.split("|").map { it.trim() }
    }

    private fun isSeparatorRow(cells: List<String>): Boolean =
        cells.isNotEmpty() && cells.all { it.isEmpty() || sepCellRe.matches(it) } && cells.any { sepCellRe.matches(it) }

    private fun looksLikeTableStart(lines: List<String>, idx: Int): Boolean {
        if (idx + 1 >= lines.size) return false
        val l1 = lines[idx].trim()
        val l2 = lines[idx + 1].trim()
        if (!l1.contains('|') || !l2.contains('|')) return false
        if (!l1.startsWith("|") && l1.count { it == '|' } < 1) return false
        val c1 = splitTableRow(l1)
        val c2 = splitTableRow(l2)
        return c1.size >= 2 && isSeparatorRow(c2)
    }

    private fun parseCodeInfo(infoRaw: String): Pair<String, String> {
        val info = infoRaw.trim()
        if (info.isEmpty()) return "" to ""
        var lang = ""
        var fileName = ""
        val parts = info.split(':', ' ', '\t').filter { it.isNotBlank() }
        for (p in parts) {
            val clean = p.trim('`', '"', '\'')
            if (fileLikeRe.matches(clean)) {
                fileName = clean
            } else if (lang.isEmpty()) {
                lang = clean
            }
        }
        if (lang.isEmpty() && fileName.isNotEmpty()) {
            lang = fileName.substringAfterLast('.', "")
        }
        return lang to fileName
    }

    /** Разбивает Markdown-ответ на последовательность блоков: текст, карточки кода, таблицы. */
    fun parseBlocks(src: String): List<MdBlock> {
        val blocks = mutableListOf<MdBlock>()
        val lines = src.replace("\r\n", "\n").split("\n")
        val textBuf = StringBuilder()

        fun flushText() {
            val t = textBuf.toString().trim('\n')
            if (t.isNotBlank()) blocks.add(MdBlock.Text(t))
            textBuf.setLength(0)
        }

        var i = 0
        while (i < lines.size) {
            val raw = lines[i]
            val trimmed = raw.trimStart()

            // Блок кода ```...```
            if (trimmed.startsWith("```")) {
                flushText()
                val info = trimmed.removePrefix("```").trim()
                val (lang, fileName) = parseCodeInfo(info)
                val codeBuf = StringBuilder()
                i++
                while (i < lines.size) {
                    if (lines[i].trimStart().startsWith("```")) {
                        i++
                        break
                    }
                    if (codeBuf.isNotEmpty()) codeBuf.append("\n")
                    codeBuf.append(lines[i])
                    i++
                }
                val codeStr = codeBuf.toString().trimEnd('\n')
                if (codeStr.isNotEmpty()) {
                    blocks.add(MdBlock.Code(lang, codeStr, fileName))
                }
                continue
            }

            // Markdown-таблица
            if (looksLikeTableStart(lines, i)) {
                flushText()
                val headers = splitTableRow(lines[i])
                i += 2 // пропускаем шапку и строку разделителя |---|---|
                val rows = mutableListOf<List<String>>()
                while (i < lines.size) {
                    val rowLine = lines[i].trim()
                    if (rowLine.isEmpty() || !rowLine.contains('|')) break
                    val cells = splitTableRow(rowLine)
                    if (!isSeparatorRow(cells)) rows.add(cells)
                    i++
                }
                blocks.add(MdBlock.Table(headers, rows))
                continue
            }

            if (textBuf.isNotEmpty()) textBuf.append("\n")
            textBuf.append(raw)
            i++
        }
        flushText()
        return blocks
    }

    /** Оформляет только inline-разметку в одной строке (для ячеек таблиц и заголовков). */
    fun renderInline(line: String): CharSequence {
        val sb = SpannableStringBuilder()
        appendInline(sb, line)
        return sb
    }

    /** Быстрый единый Spannable-рендер (используется для текстовых блоков и живого стриминга). */
    fun render(src: String): CharSequence {
        val sb = SpannableStringBuilder()
        var inCode = false
        val lines = src.replace("\r\n", "\n").split("\n")
        for (raw in lines) {
            if (raw.trimStart().startsWith("```")) {
                inCode = !inCode
                continue
            }
            if (inCode) {
                val s = sb.length
                sb.append(if (raw.isEmpty()) " " else raw)
                sb.setSpan(TypefaceSpan("monospace"), s, sb.length, FLAG)
                sb.setSpan(BackgroundColorSpan(Pal.code), s, sb.length, FLAG)
                sb.setSpan(RelativeSizeSpan(0.9f), s, sb.length, FLAG)
                sb.append("\n")
                continue
            }
            if (ruleRe.matches(raw)) {
                val s = sb.length
                sb.append("────────────")
                sb.setSpan(ForegroundColorSpan(Pal.sub), s, sb.length, FLAG)
                sb.append("\n")
                continue
            }
            val h = headRe.find(raw)
            if (h != null) {
                val s = sb.length
                appendInline(sb, h.groupValues[2])
                sb.setSpan(StyleSpan(Typeface.BOLD), s, sb.length, FLAG)
                val k = h.groupValues[1].length
                val scale = when (k) {
                    1 -> 1.3f
                    2 -> 1.18f
                    else -> 1.07f
                }
                sb.setSpan(RelativeSizeSpan(scale), s, sb.length, FLAG)
                sb.append("\n")
                continue
            }
            val b = bulletRe.find(raw)
            if (b != null) {
                val s = sb.length
                val lvl = b.groupValues[1].replace("\t", "  ").length / 2
                sb.append("• ")
                appendInline(sb, b.groupValues[2])
                sb.append("\n")
                val first = px(4 + lvl * 16)
                sb.setSpan(LeadingMarginSpan.Standard(first, first + px(16)), s, sb.length, FLAG)
                continue
            }
            val nm = numRe.find(raw)
            if (nm != null) {
                val s = sb.length
                val lvl = nm.groupValues[1].replace("\t", "  ").length / 2
                sb.append(nm.groupValues[2]).append(". ")
                appendInline(sb, nm.groupValues[3])
                sb.append("\n")
                val first = px(4 + lvl * 16)
                sb.setSpan(LeadingMarginSpan.Standard(first, first + px(22)), s, sb.length, FLAG)
                continue
            }
            val q = quoteRe.find(raw)
            if (q != null) {
                val s = sb.length
                sb.append("▎ ")
                appendInline(sb, q.groupValues[1])
                sb.setSpan(StyleSpan(Typeface.ITALIC), s, sb.length, FLAG)
                sb.setSpan(ForegroundColorSpan(Pal.sub), s, sb.length, FLAG)
                sb.append("\n")
                continue
            }
            appendInline(sb, raw)
            sb.append("\n")
        }
        var n = sb.length
        while (n > 0 && sb[n - 1] == '\n') n--
        if (n < sb.length) sb.delete(n, sb.length)
        return sb
    }

    private fun appendInline(sb: SpannableStringBuilder, line: String) {
        var last = 0
        for (m in inlineRe.findAll(line)) {
            sb.append(line.substring(last, m.range.first))
            val linkText = m.groups[1]
            val linkUrl = m.groups[2]
            val code = m.groups[3]
            val boldItal = m.groups[4]
            val bold = m.groups[5]
            val ital = m.groups[6]
            val strike = m.groups[7]
            val bareUrl = m.groups[8]

            val s = sb.length
            when {
                linkText != null && linkUrl != null -> {
                    sb.append(linkText.value)
                    if (isSafeUrl(linkUrl.value)) {
                        sb.setSpan(URLSpan(linkUrl.value.trim()), s, sb.length, FLAG)
                        sb.setSpan(ForegroundColorSpan(Pal.link), s, sb.length, FLAG)
                    }
                }
                code != null -> {
                    sb.append(code.value)
                    sb.setSpan(TypefaceSpan("monospace"), s, sb.length, FLAG)
                    sb.setSpan(BackgroundColorSpan(Pal.code), s, sb.length, FLAG)
                    sb.setSpan(RelativeSizeSpan(0.92f), s, sb.length, FLAG)
                }
                boldItal != null -> {
                    sb.append(boldItal.value)
                    sb.setSpan(StyleSpan(Typeface.BOLD_ITALIC), s, sb.length, FLAG)
                }
                bold != null -> {
                    sb.append(bold.value)
                    sb.setSpan(StyleSpan(Typeface.BOLD), s, sb.length, FLAG)
                }
                ital != null -> {
                    sb.append(ital.value)
                    sb.setSpan(StyleSpan(Typeface.ITALIC), s, sb.length, FLAG)
                }
                strike != null -> {
                    sb.append(strike.value)
                    sb.setSpan(StrikethroughSpan(), s, sb.length, FLAG)
                }
                bareUrl != null -> {
                    var u = bareUrl.value
                    var tail = ""
                    while (u.isNotEmpty() && u.last() in charArrayOf('.', ',', ';', ':', '!', '?')) {
                        tail = u.last() + tail
                        u = u.dropLast(1)
                    }
                    sb.append(u)
                    if (isSafeUrl(u)) {
                        sb.setSpan(URLSpan(u), s, sb.length, FLAG)
                        sb.setSpan(ForegroundColorSpan(Pal.link), s, sb.length, FLAG)
                    }
                    if (tail.isNotEmpty()) sb.append(tail)
                }
            }
            last = m.range.last + 1
        }
        sb.append(line.substring(last))
    }
}
