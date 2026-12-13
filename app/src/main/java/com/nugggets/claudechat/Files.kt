package com.nugggets.claudechat

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.media.ExifInterface
import android.net.Uri
import android.provider.OpenableColumns
import android.webkit.MimeTypeMap
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.util.Locale
import java.util.zip.ZipInputStream

data class ContextEstimate(
    val systemTokens: Int,
    val historyTokens: Int,
    val attachmentTokens: Int,
    val pendingTokens: Int,
    val draftTokens: Int
) {
    val totalTokens: Int get() = systemTokens + historyTokens + attachmentTokens + pendingTokens + draftTokens
}

/** Приём файлов, извлечение текста (ZIP, PDF, DOCX, PPTX, XLSX) и оценка контекста в токенах. */
object Files {
    const val MAX_PDF = 25L * 1024 * 1024
    const val MAX_TEXT_CHARS = 240000
    const val MAX_SIDE = 1568

    fun nameOf(c: Context, uri: Uri): String {
        var n = ""
        try {
            val cur = c.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
            if (cur != null) {
                try {
                    if (cur.moveToFirst()) n = cur.getString(0) ?: ""
                } finally {
                    cur.close()
                }
            }
        } catch (_: Exception) {
        }
        if (n.isBlank()) n = uri.lastPathSegment?.substringAfterLast('/') ?: "файл"
        return n
    }

    /** Читает файл и сохраняет в папку вложений. Бросает Exception с понятным текстом. */
    fun readAtt(c: Context, uri: Uri): Att {
        val name = nameOf(c, uri)
        val ext = name.substringAfterLast('.', "").lowercase()
        var mime = c.contentResolver.getType(uri) ?: ""
        if (mime.isBlank() || mime == "application/octet-stream") {
            mime = MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) ?: mime
        }
        val id = System.nanoTime().toString()
        Diag.log("Чтение вложения: name=$name, ext=$ext, mime=$mime")
        val dir = Store.attDir(c)
        return when {
            mime.startsWith("image/") -> importImage(c, uri, name, id, dir)
            mime == "application/pdf" || ext == "pdf" -> importPdf(c, uri, name, id, dir)
            ext == "docx" || mime == "application/vnd.openxmlformats-officedocument.wordprocessingml.document" ->
                importOffice(c, uri, name, id, dir, true)
            ext == "pptx" || mime == "application/vnd.openxmlformats-officedocument.presentationml.presentation" ->
                importOffice(c, uri, name, id, dir, false)
            ext == "xlsx" || mime == "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet" ->
                importXlsx(c, uri, name, id, dir)
            ext in setOf("zip", "jar", "apk", "aab") || mime == "application/zip" || mime == "application/x-zip-compressed" ->
                importZip(c, uri, name, id, dir)
            else -> importText(c, uri, name, id, dir)
        }
    }

    private fun open(c: Context, uri: Uri, name: String): InputStream {
        return c.contentResolver.openInputStream(uri) ?: throw Exception("Не удалось открыть файл: $name")
    }

    // ---------- оценка токенов (быстрая, без чтения файлов на UI-потоке) ----------

    /** Оценка числа токенов текста: UTF-8 байты / 4 дают точную оценку для кириллицы, латиницы и кода. */
    fun estimateTextTokens(text: String): Int {
        if (text.isEmpty()) return 0
        val bytes = text.toByteArray(Charsets.UTF_8).size
        return maxOf(1, (bytes + 3) / 4)
    }

    /** Оценка токенов вложения (O(1) по размеру файла на диске). */
    fun estimateAttTokens(c: Context, a: Att): Int {
        val size = if (a.sizeBytes > 0L) a.sizeBytes else {
            val f = File(Store.attDir(c), a.file)
            if (f.exists()) f.length() else 0L
        }
        return when {
            a.isImage -> 1300
            a.isPdf -> maxOf(800, (size / 250L).toInt().coerceAtMost(60000))
            size > 0L -> maxOf(10, ((size + 3L) / 4L).toInt())
            else -> 0
        }
    }

    /** Оценивает размер следующего запроса в токенах (с учётом сжатия истории, системки, памяти и вложений). */
    fun estimateContextTokens(
        c: Context,
        chat: Chat,
        pending: List<Att> = emptyList(),
        draftText: String = ""
    ): ContextEstimate {
        val userSys = if (chat.sys.isNotBlank()) chat.sys else Store.system(c)
        val prof = Store.profile(c).trim()
        val mem = Store.mem(c).trim()
        val hasBaseZip = Builder.findBaseZipFile(Store.attDir(c), chat) != null
        val devOn = chat.devMode || hasBaseZip || pending.any { it.isZip }
        val sysChars = userSys.length + prof.length + mem.length +
            (if (chat.summary.isNotBlank()) chat.summary.length + 120 else 0) +
            (if (devOn) Builder.DEV_SYSTEM_ADDON.length else 0) + 60
        val sysTok = if (sysChars <= 60) 0 else maxOf(1, (sysChars * 14) / 36)

        val full = chat.msgs.filter { it.text.isNotEmpty() || it.atts.isNotEmpty() }
        val startIdx = if (chat.summary.isNotBlank() && chat.sumCount in 1 until full.size) chat.sumCount else 0
        var histTok = 0
        var attTok = 0

        if (startIdx > 0) {
            for (i in 0 until startIdx) {
                for (a in full[i].atts) attTok += estimateAttTokens(c, a)
            }
        }
        for (i in startIdx until full.size) {
            val m = full[i]
            histTok += estimateTextTokens(m.text) + 6
            for (a in m.atts) attTok += estimateAttTokens(c, a)
        }

        var pendTok = 0
        for (a in pending) pendTok += estimateAttTokens(c, a)

        val draftTok = estimateTextTokens(draftText)
        return ContextEstimate(sysTok, histTok, attTok, pendTok, draftTok)
    }

    fun formatTokens(n: Int): String = formatTokens(n.toLong())

    fun formatTokens(n: Long): String = when {
        n >= 1_000_000L -> String.format(Locale.US, "%.1fM", n / 1_000_000.0)
        n >= 100_000L -> String.format(Locale.US, "%dK", n / 1000L)
        n >= 1000L -> String.format(Locale.US, "%.1fK", n / 1000.0)
        else -> n.toString()
    }

    // ---------- изображения ----------

    private fun exifMatrix(c: Context, uri: Uri): Matrix? {
        var o = ExifInterface.ORIENTATION_NORMAL
        try {
            c.contentResolver.openInputStream(uri)?.use { s ->
                o = ExifInterface(s).getAttributeInt(
                    ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL
                )
            }
        } catch (_: Exception) {
        }
        val m = Matrix()
        when (o) {
            ExifInterface.ORIENTATION_ROTATE_90 -> m.postRotate(90f)
            ExifInterface.ORIENTATION_ROTATE_180 -> m.postRotate(180f)
            ExifInterface.ORIENTATION_ROTATE_270 -> m.postRotate(270f)
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> m.postScale(-1f, 1f)
            ExifInterface.ORIENTATION_FLIP_VERTICAL -> m.postScale(1f, -1f)
            ExifInterface.ORIENTATION_TRANSPOSE -> {
                m.postRotate(90f)
                m.postScale(-1f, 1f)
            }
            ExifInterface.ORIENTATION_TRANSVERSE -> {
                m.postRotate(270f)
                m.postScale(-1f, 1f)
            }
            else -> return null
        }
        return m
    }

    private fun importImage(c: Context, uri: Uri, name: String, id: String, dir: File): Att {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        open(c, uri, name).use { BitmapFactory.decodeStream(it, null, bounds) }
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) {
            throw Exception("Не удалось прочитать изображение: $name")
        }
        var sample = 1
        while (bounds.outWidth / sample > MAX_SIDE * 2 || bounds.outHeight / sample > MAX_SIDE * 2) sample *= 2
        val opts = BitmapFactory.Options().apply { inSampleSize = sample }
        var bmp: Bitmap = open(c, uri, name).use { BitmapFactory.decodeStream(it, null, opts) }
            ?: throw Exception("Не удалось прочитать изображение: $name")

        val mx = exifMatrix(c, uri)
        if (mx != null) {
            val r = Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, mx, true)
            if (r !== bmp) bmp.recycle()
            bmp = r
        }
        val big = maxOf(bmp.width, bmp.height)
        if (big > MAX_SIDE) {
            val k = MAX_SIDE.toFloat() / big
            val r = Bitmap.createScaledBitmap(
                bmp, maxOf(1, (bmp.width * k).toInt()), maxOf(1, (bmp.height * k).toInt()), true
            )
            if (r !== bmp) bmp.recycle()
            bmp = r
        }
        val out = Bitmap.createBitmap(bmp.width, bmp.height, Bitmap.Config.ARGB_8888)
        val cv = Canvas(out)
        cv.drawColor(Color.WHITE)
        cv.drawBitmap(bmp, 0f, 0f, null)
        bmp.recycle()

        val f = File(dir, "$id.jpg")
        try {
            f.outputStream().use { out.compress(Bitmap.CompressFormat.JPEG, 85, it) }
        } finally {
            out.recycle()
        }
        return Att(name, "image/jpeg", f.name, f.length())
    }

    // ---------- PDF ----------

    private fun importPdf(c: Context, uri: Uri, name: String, id: String, dir: File): Att {
        val f = File(dir, "$id.pdf")
        try {
            var total = 0L
            open(c, uri, name).use { ins ->
                f.outputStream().use { o ->
                    val buf = ByteArray(16384)
                    while (true) {
                        val n = ins.read(buf)
                        if (n < 0) break
                        total += n
                        if (total > MAX_PDF) throw Exception("PDF больше 25 МБ: $name")
                        o.write(buf, 0, n)
                    }
                }
            }
            if (total == 0L) throw Exception("Файл пустой: $name")
        } catch (e: Exception) {
            f.delete()
            throw e
        }
        return Att(name, "application/pdf", f.name, f.length())
    }

    // ---------- текст ----------

    private fun readUpTo(s: InputStream, max: Int): ByteArray {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(16384)
        var total = 0
        while (total < max) {
            val n = s.read(buf, 0, minOf(buf.size, max - total))
            if (n < 0) break
            out.write(buf, 0, n)
            total += n
        }
        return out.toByteArray()
    }

    private fun saveText(dir: File, id: String, name: String, text: String): Att {
        var t = text
        if (t.length > MAX_TEXT_CHARS) {
            t = t.substring(0, MAX_TEXT_CHARS) + "\n\n[…файл обрезан: показаны первые $MAX_TEXT_CHARS символов]"
        }
        if (t.isBlank()) throw Exception("В файле нет текста: $name")
        val f = File(dir, "$id.txt")
        f.writeText(t, Charsets.UTF_8)
        return Att(name, "text/plain", f.name, f.length())
    }

    private fun importText(c: Context, uri: Uri, name: String, id: String, dir: File): Att {
        val bytes = open(c, uri, name).use { readUpTo(it, 4 * 1024 * 1024) }
        val head = minOf(bytes.size, 8000)
        for (i in 0 until head) {
            if (bytes[i].toInt() == 0) {
                return try {
                    importZip(c, uri, name, id, dir)
                } catch (_: Exception) {
                    saveText(dir, id, name, "Бинарный файл: $name (${bytes.size} байт)")
                }
            }
        }
        return saveText(dir, id, name, String(bytes, Charsets.UTF_8))
    }

    // ---------- zip ----------

    private fun importZip(c: Context, uri: Uri, name: String, id: String, dir: File): Att {
        val origZip = File(dir, "$id.txt.orig.zip")
        try {
            open(c, uri, name).use { ins ->
                origZip.outputStream().use { outs -> ins.copyTo(outs) }
            }
        } catch (_: Exception) {
            origZip.delete()
        }

        val skipDirs = listOf(".git/", "build/", ".gradle/", "node_modules/", "__pycache__/", ".idea/", ".DS_Store")
        val binExts = setOf(
            "png", "jpg", "jpeg", "gif", "webp", "bmp", "ico", "mp3", "mp4", "wav", "ogg",
            "apk", "aab", "dex", "so", "jar", "keystore", "jks", "class", "pdf", "woff", "woff2", "ttf", "otf"
        )
        val entriesIndex = mutableListOf<String>()
        val textEntries = java.util.TreeMap<String, String>()
        var skipped = 0
        var totalEntries = 0
        var bodyChars = 0

        open(c, uri, name).use { raw ->
            val z = ZipInputStream(raw)
            while (true) {
                val e = try { z.nextEntry } catch (_: Exception) { break } ?: break
                if (e.isDirectory) continue
                val en = e.name.replace('\\', '/').trimStart('/')
                if (en.isEmpty() || en.split('/').any { it == ".." }) {
                    skipped++
                    continue
                }
                if (skipDirs.any { en.contains(it) }) {
                    skipped++
                    continue
                }
                totalEntries++
                val ext = en.substringAfterLast('.', "").lowercase()
                if (ext in binExts) {
                    entriesIndex.add("$en  [бинарный файл сохранён в проекте]")
                    continue
                }
                val bytes = readUpTo(z, 1024 * 1024)
                var binary = false
                for (k in 0 until minOf(bytes.size, 8000)) {
                    if (bytes[k].toInt() == 0) {
                        binary = true
                        break
                    }
                }
                if (binary) {
                    entriesIndex.add("$en  [бинарный файл сохранён в проекте]")
                    continue
                }
                val txt = String(bytes, Charsets.UTF_8)
                if (bodyChars + txt.length > MAX_TEXT_CHARS) {
                    entriesIndex.add("$en  (не включён: лимит размера)")
                    continue
                }
                bodyChars += txt.length
                entriesIndex.add(en)
                textEntries[en] = txt
            }
        }
        if (totalEntries == 0 && skipped == 0) {
            origZip.delete()
            throw Exception("Архив пуст или повреждён: $name")
        }
        entriesIndex.sort()

        val sb = StringBuilder()
        sb.append("Архив проекта: ").append(name).append("\n")
        sb.append("(Все бинарные файлы проекта, включая .jks и изображения, сохранены локально. ")
        sb.append("Чтобы обновить проект и отдать новый ZIP, выводи только изменённые/новые файлы в формате ===== путь/к/файлу =====)\n\n")
        sb.append("Список файлов (").append(totalEntries).append("):\n")
        for (line in entriesIndex) sb.append(line).append("\n")
        if (skipped > 0) sb.append("Пропущено служебных файлов (.git, build и т.п.): ").append(skipped).append("\n")
        if (textEntries.isNotEmpty()) {
            sb.append("\n")
            for ((path, txt) in textEntries) {
                sb.append("===== ").append(path).append(" =====\n").append(txt).append("\n\n")
            }
        } else {
            sb.append("\n(В архиве нет текстовых файлов, показана только структура архива)\n")
        }
        return saveText(dir, id, name, sb.toString())
    }

    // ---------- docx / pptx / xlsx ----------

    private fun decodeXmlEntities(s: String): String {
        var x = s.replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"")
            .replace("&apos;", "'").replace("&amp;", "&")
        x = Regex("&#(\\d+);").replace(x) { m ->
            val code = m.groupValues[1].toIntOrNull()
            if (code != null && code in 1..0xFFFF) code.toChar().toString() else ""
        }
        x = Regex("&#x([0-9a-fA-F]+);").replace(x) { m ->
            val code = m.groupValues[1].toIntOrNull(16)
            if (code != null && code in 1..0xFFFF) code.toChar().toString() else ""
        }
        return x
    }

    private fun xmlText(xml: String, paraEnd: String, tabTag: String, brTag: String): String {
        var x = xml
        if (paraEnd.isNotEmpty()) x = x.replace(paraEnd, "\n")
        if (tabTag.isNotEmpty()) x = x.replace(tabTag, "\t")
        if (brTag.isNotEmpty()) x = x.replace(brTag, "\n")
        x = x.replace(Regex("<[^>]+>"), "")
        x = decodeXmlEntities(x)
        return x.replace(Regex("\n{3,}"), "\n\n").trim()
    }

    private fun importOffice(c: Context, uri: Uri, name: String, id: String, dir: File, docx: Boolean): Att {
        val parts = java.util.TreeMap<Int, String>()
        val slideRe = Regex("ppt/slides/slide(\\d+)\\.xml")
        open(c, uri, name).use { raw ->
            val z = ZipInputStream(raw)
            while (true) {
                val e = z.nextEntry ?: break
                val en = e.name
                if (docx && en == "word/document.xml") {
                    parts[0] = String(readUpTo(z, 20 * 1024 * 1024), Charsets.UTF_8)
                } else if (!docx) {
                    val m = slideRe.matchEntire(en)
                    if (m != null) {
                        parts[m.groupValues[1].toInt()] = String(readUpTo(z, 5 * 1024 * 1024), Charsets.UTF_8)
                    }
                }
            }
        }
        if (parts.isEmpty()) throw Exception("Не удалось прочитать файл: $name")
        val sb = StringBuilder()
        for ((k, v) in parts) {
            if (docx) {
                sb.append(xmlText(v, "</w:p>", "<w:tab/>", "<w:br/>"))
            } else {
                sb.append("## Слайд ").append(k).append("\n")
                sb.append(xmlText(v, "</a:p>", "<a:tab/>", "<a:br/>")).append("\n\n")
            }
        }
        return saveText(dir, id, name, sb.toString())
    }

    /** Преобразует буквенный индекс колонки Excel (A->0, B->1, Z->25, AA->26) в номер. */
    private fun excelColIndex(cellRef: String): Int {
        var col = 0
        var seen = false
        for (ch in cellRef) {
            if (ch in 'A'..'Z') {
                col = col * 26 + (ch - 'A' + 1)
                seen = true
            } else if (ch in 'a'..'z') {
                col = col * 26 + (ch - 'a' + 1)
                seen = true
            } else {
                break
            }
        }
        return if (seen) col - 1 else -1
    }

    private fun importXlsx(c: Context, uri: Uri, name: String, id: String, dir: File): Att {
        val strings = mutableListOf<String>()
        val sheetsByNum = java.util.TreeMap<Int, Pair<String, String>>()
        val sheetNames = mutableListOf<String>()
        val sheetFileRe = Regex("xl/worksheets/sheet(\\d+)\\.xml")

        open(c, uri, name).use { raw ->
            val z = ZipInputStream(raw)
            while (true) {
                val e = try { z.nextEntry } catch (_: Exception) { break } ?: break
                val en = e.name
                when {
                    en == "xl/sharedStrings.xml" -> {
                        val xml = String(readUpTo(z, 12 * 1024 * 1024), Charsets.UTF_8)
                        for (m in Regex("<si[^>]*>(.*?)</si>", RegexOption.DOT_MATCHES_ALL).findAll(xml)) {
                            strings.add(xmlText(m.groupValues[1], "", "", ""))
                        }
                    }
                    en == "xl/workbook.xml" -> {
                        val xml = String(readUpTo(z, 2 * 1024 * 1024), Charsets.UTF_8)
                        for (m in Regex("<sheet\\b[^>]*\\bname=\"([^\"]+)\"").findAll(xml)) {
                            sheetNames.add(decodeXmlEntities(m.groupValues[1]))
                        }
                    }
                    sheetFileRe.matches(en) -> {
                        val num = sheetFileRe.matchEntire(en)!!.groupValues[1].toIntOrNull() ?: 9999
                        val xml = String(readUpTo(z, 12 * 1024 * 1024), Charsets.UTF_8)
                        sheetsByNum[num] = en.substringAfterLast('/') to xml
                    }
                }
            }
        }

        if (sheetsByNum.isEmpty()) throw Exception("В таблице Excel не найдено листов: $name")

        val rowRe = Regex("<row[^>]*>(.*?)</row>", RegexOption.DOT_MATCHES_ALL)
        val cellRe = Regex("<c([^>]*?)(?:/>|>(.*?)</c>)", RegexOption.DOT_MATCHES_ALL)
        val refAttrRe = Regex("\\br=\"([A-Za-z]+\\d+)\"")
        val typeAttrRe = Regex("\\bt=\"([^\"]+)\"")
        val valRe = Regex("<v[^>]*>(.*?)</v>", RegexOption.DOT_MATCHES_ALL)

        val sb = StringBuilder("Таблица Excel: $name\n\n")
        var sheetIdx = 0
        for ((_, pair) in sheetsByNum) {
            val (fallbackName, xml) = pair
            val displaySheet = sheetNames.getOrElse(sheetIdx) { fallbackName }
            sheetIdx++
            sb.append("=== ").append(displaySheet).append(" ===\n")

            for (rowMatch in rowRe.findAll(xml)) {
                if (sb.length > MAX_TEXT_CHARS) break
                val rowVals = mutableListOf<String>()
                for (cMatch in cellRe.findAll(rowMatch.groupValues[1])) {
                    val attrs = cMatch.groupValues[1]
                    val inner = cMatch.groupValues[2]
                    val ref = refAttrRe.find(attrs)?.groupValues?.get(1) ?: ""
                    val targetCol = if (ref.isNotEmpty()) excelColIndex(ref) else rowVals.size
                    if (targetCol in 0..256) {
                        while (rowVals.size < targetCol) rowVals.add("")
                    }
                    val cellType = typeAttrRe.find(attrs)?.groupValues?.get(1) ?: ""
                    val vRaw = valRe.find(inner)?.groupValues?.get(1) ?: ""
                    val cellVal = when (cellType) {
                        "s" -> {
                            val idx = vRaw.trim().toIntOrNull()
                            if (idx != null && idx in strings.indices) strings[idx] else vRaw
                        }
                        "inlineStr" -> xmlText(inner, "", "", "")
                        "b" -> if (vRaw.trim() == "1") "TRUE" else "FALSE"
                        else -> if (vRaw.isNotEmpty()) decodeXmlEntities(vRaw) else xmlText(inner, "", "", "")
                    }.replace('\t', ' ').replace('\n', ' ').trim()

                    if (targetCol in 0..256 && targetCol < rowVals.size) {
                        rowVals[targetCol] = cellVal
                    } else {
                        rowVals.add(cellVal)
                    }
                }
                while (rowVals.isNotEmpty() && rowVals.last().isEmpty()) rowVals.removeAt(rowVals.size - 1)
                if (rowVals.any { it.isNotEmpty() }) {
                    sb.append(rowVals.joinToString("\t")).append("\n")
                }
            }
            sb.append("\n")
        }
        return saveText(dir, id, name, sb.toString())
    }

    // ---------- обслуживание ----------

    fun drop(c: Context, a: Att) {
        try {
            File(Store.attDir(c), a.file).delete()
            File(Store.attDir(c), a.file + ".orig.zip").delete()
        } catch (_: Exception) {
        }
    }

    fun dropAll(c: Context, list: List<Att>) {
        for (a in list) drop(c, a)
    }

    fun safeName(title: String): String {
        val s = title.replace(Regex("[^\\p{L}\\p{N} _-]"), "").trim().take(40)
        return if (s.isEmpty()) "chat" else s
    }

    fun chatText(chat: Chat): String {
        val sb = StringBuilder()
        sb.append("# ").append(chat.title).append("\n\n")
        for (m in chat.msgs) {
            if (m.text.isEmpty() && m.atts.isEmpty()) continue
            sb.append(if (m.role == "user") "## Вы\n\n" else "## Ассистент\n\n")
            if (m.atts.isNotEmpty()) {
                sb.append("Вложения: ").append(m.atts.joinToString(", ") { it.name }).append("\n\n")
            }
            if (m.text.isNotEmpty()) sb.append(m.text).append("\n\n")
        }
        return sb.toString().trimEnd() + "\n"
    }
}
