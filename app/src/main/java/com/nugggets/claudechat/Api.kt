package com.nugggets.claudechat

import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URL
import java.net.UnknownHostException

class ApiError(msg: String, val code: Int = 0, val retryAfterSec: Int = 0) : Exception(msg)

class Cfg(
    val url: String,
    val key: String,
    val model: String,
    val maxTokens: Int,
    val system: String,
    val proto: ApiProto = ApiProto.ANTHROPIC,
    val auth: AuthMode = AuthMode.X_API_KEY,
    val stream: Boolean = true,
    val temp: Double? = null,
    val topP: Double? = null,
    val web: Boolean = false,
    val think: Boolean = false,
    val thinkBudget: Int = 8192,
    val cache: Boolean = false,
    val extraHeaders: String = ""
)

class Res {
    var inTok = 0
    var outTok = 0
    var cacheReadTok = 0
    var cacheWriteTok = 0
    var stop = ""
}

/**
 * Потоковый разборщик встроенных тегов <think>...</think> (Qwen4, DeepSeek-R1, Gemma 4 и др.).
 * Надёжно работает, даже если тег разорван между двумя SSE-чанками.
 */
private class ThinkTagSplitter(
    private val onThinking: (String) -> Unit,
    private val onText: (String) -> Unit
) {
    private val buf = StringBuilder()
    private var inTag = false
    private val openTags = listOf("<think>", "<|think|>", "<thought>")
    private val closeTags = listOf("</think>", "</|think|>", "</thought>")
    private var currentClose = "</think>"

    fun feed(chunk: String) {
        if (chunk.isEmpty()) return
        buf.append(chunk)
        drain(final = false)
    }

    fun finish() {
        drain(final = true)
    }

    private fun drain(final: Boolean) {
        while (buf.isNotEmpty()) {
            val s = buf.toString()
            if (!inTag) {
                var bestIdx = -1
                var bestOpen = ""
                var bestClose = "</think>"
                for (i in openTags.indices) {
                    val idx = s.indexOf(openTags[i])
                    if (idx >= 0 && (bestIdx < 0 || idx < bestIdx)) {
                        bestIdx = idx
                        bestOpen = openTags[i]
                        bestClose = closeTags[i]
                    }
                }
                if (bestIdx >= 0) {
                    if (bestIdx > 0) onText(s.substring(0, bestIdx))
                    buf.delete(0, bestIdx + bestOpen.length)
                    inTag = true
                    currentClose = bestClose
                    continue
                }
                if (final) {
                    onText(s)
                    buf.setLength(0)
                    return
                }
                val hold = partialPrefixLen(s, openTags)
                val emitLen = s.length - hold
                if (emitLen > 0) {
                    onText(s.substring(0, emitLen))
                    buf.delete(0, emitLen)
                }
                return
            } else {
                val closeIdx = s.indexOf(currentClose)
                if (closeIdx >= 0) {
                    if (closeIdx > 0) onThinking(s.substring(0, closeIdx))
                    buf.delete(0, closeIdx + currentClose.length)
                    inTag = false
                    continue
                }
                if (final) {
                    onThinking(s)
                    buf.setLength(0)
                    return
                }
                val hold = partialPrefixLen(s, listOf(currentClose))
                val emitLen = s.length - hold
                if (emitLen > 0) {
                    onThinking(s.substring(0, emitLen))
                    buf.delete(0, emitLen)
                }
                return
            }
        }
    }

    private fun partialPrefixLen(s: String, tags: List<String>): Int {
        var maxHold = 0
        for (tag in tags) {
            val limit = minOf(s.length, tag.length - 1)
            for (len in limit downTo 1) {
                if (s.regionMatches(s.length - len, tag, 0, len)) {
                    if (len > maxHold) maxHold = len
                    break
                }
            }
        }
        return maxHold
    }
}

/** Универсальный HTTP/SSE клиент для Anthropic (/v1/messages) и OpenAI-совместимых API (/v1/chat/completions). */
class Req(private val cfg: Cfg, private val attDir: File? = null) {
    private class NetMetrics(val t0: Long) {
        var connectMs: Long = 0L
        var firstTokenMs: Long = 0L
        var sseEvents: Int = 0
        var lastSseMs: Long = 0L
        var maxGapMs: Long = 0L
        var stallWarned: Boolean = false

        fun markFirstToken() {
            if (firstTokenMs == 0L) firstTokenMs = System.currentTimeMillis()
        }

        fun ttfbMs(): Long = if (firstTokenMs >= t0 && firstTokenMs > 0L) (firstTokenMs - t0) else 0L

        fun onSseChunk() {
            val now = System.currentTimeMillis()
            sseEvents++
            if (lastSseMs > 0L) {
                val gap = now - lastSseMs
                if (gap > maxGapMs) maxGapMs = gap
                if (gap >= 8000L && !stallWarned) {
                    stallWarned = true
                    Diag.warn("SSE", "Длинная пауза в потоке: ${gap / 1000L} с без чанков")
                }
            }
            lastSseMs = now
        }
    }

    private var noStream = false
    private var omitStreamOptions = false
    private val streamOn: Boolean get() = cfg.stream && !noStream

    @Volatile
    var cancelled = false

    @Volatile
    private var conn: HttpURLConnection? = null

    fun cancel() {
        cancelled = true
        Diag.log("Запрос отменён пользователем")
        val c = conn
        if (c != null) {
            Thread {
                try {
                    c.disconnect()
                } catch (_: Exception) {
                }
            }.start()
        }
    }

    private fun endpoint(): String {
        val u = cfg.url.trim().trimEnd('/')
        return if (cfg.proto == ApiProto.OPENAI) {
            when {
                u.endsWith("/chat/completions") -> u
                u.endsWith("/completions") -> u
                u.endsWith("/v1") || u.endsWith("/api/v1") -> "$u/chat/completions"
                else -> "$u/v1/chat/completions"
            }
        } else {
            when {
                u.endsWith("/v1/messages") || u.endsWith("/messages") -> u
                u.endsWith("/v1") -> "$u/messages"
                else -> "$u/v1/messages"
            }
        }
    }

    private fun applyHeaders(c: HttpURLConnection, acceptSse: Boolean) {
        c.setRequestProperty("content-type", "application/json")
        if (cfg.proto == ApiProto.ANTHROPIC) {
            c.setRequestProperty("anthropic-version", "2023-06-01")
        }
        when (cfg.auth) {
            AuthMode.BEARER -> if (cfg.key.isNotBlank()) c.setRequestProperty("Authorization", "Bearer " + cfg.key)
            AuthMode.X_API_KEY -> if (cfg.key.isNotBlank()) c.setRequestProperty("x-api-key", cfg.key)
            AuthMode.NONE -> Unit
        }
        c.setRequestProperty("accept", if (acceptSse) "text/event-stream" else "application/json")
        if (cfg.extraHeaders.isNotBlank()) {
            for (line in cfg.extraHeaders.lines()) {
                val idx = line.indexOf(':')
                if (idx <= 0) continue
                val k = line.substring(0, idx).trim()
                val v = line.substring(idx + 1).trim()
                if (k.isNotEmpty() && v.isNotEmpty()) {
                    c.setRequestProperty(k, v)
                }
            }
        }
    }

    private fun textBlock(t: String): JSONObject =
        JSONObject().put("type", "text").put("text", t)

    private fun b64Source(mime: String, f: File): JSONObject =
        JSONObject()
            .put("type", "base64")
            .put("media_type", mime)
            .put("data", Base64.encodeToString(f.readBytes(), Base64.NO_WRAP))

    private fun anthropicContentBlocks(m: Msg): JSONArray {
        val dir = attDir
        val arr = JSONArray()
        if (dir != null) {
            for (a in m.atts) {
                val f = File(dir, a.file)
                if (!f.exists()) {
                    Diag.log("Вложение не найдено: ${a.name} (${a.file})")
                    arr.put(textBlock("[Файл «${a.name}» больше недоступен]"))
                    continue
                }
                when {
                    a.isImage -> arr.put(
                        JSONObject().put("type", "image").put("source", b64Source(a.mime, f))
                    )
                    a.isPdf -> arr.put(
                        JSONObject().put("type", "document").put("source", b64Source("application/pdf", f)).put("title", a.name)
                    )
                    else -> {
                        val txt = f.readText(Charsets.UTF_8)
                        Diag.log("Вложение-текст «${a.name}»: ${txt.length} симв.")
                        arr.put(textBlock("Файл «${a.name}»:\n\n$txt"))
                    }
                }
            }
        }
        if (m.text.isNotEmpty() || arr.length() == 0) {
            arr.put(textBlock(if (m.text.isNotEmpty()) m.text else "…"))
        }
        return arr
    }

    private fun openAiContent(m: Msg): Any {
        val dir = attDir
        val hasMedia = dir != null && m.atts.any { it.isImage }
        if (!hasMedia) {
            val sb = StringBuilder()
            if (dir != null) {
                for (a in m.atts) {
                    val f = File(dir, a.file)
                    if (!f.exists()) {
                        sb.append("[Файл «").append(a.name).append("» больше недоступен]\n\n")
                    } else if (a.isPdf) {
                        sb.append("[PDF «").append(a.name).append("» (${maxOf(1L, f.length() / 1024)} КБ): этот API-протокол не принимает сырой PDF напрямую]\n\n")
                    } else {
                        val txt = f.readText(Charsets.UTF_8)
                        Diag.log("Вложение-текст «${a.name}»: ${txt.length} симв.")
                        sb.append("Файл «").append(a.name).append("»:\n\n").append(txt).append("\n\n")
                    }
                }
            }
            sb.append(if (m.text.isNotEmpty()) m.text else if (sb.isEmpty()) "…" else "")
            return sb.toString().trimEnd()
        }

        val arr = JSONArray()
        if (dir != null) {
            for (a in m.atts) {
                val f = File(dir, a.file)
                if (!f.exists()) {
                    arr.put(textBlock("[Файл «${a.name}» больше недоступен]"))
                    continue
                }
                when {
                    a.isImage -> {
                        val b64 = Base64.encodeToString(f.readBytes(), Base64.NO_WRAP)
                        val urlObj = JSONObject().put("url", "data:${a.mime};base64,$b64")
                        arr.put(JSONObject().put("type", "image_url").put("image_url", urlObj))
                    }
                    a.isPdf -> arr.put(textBlock("[PDF «${a.name}»: OpenAI-протокол не принимает сырой PDF напрямую]"))
                    else -> {
                        val txt = f.readText(Charsets.UTF_8)
                        arr.put(textBlock("Файл «${a.name}»:\n\n$txt"))
                    }
                }
            }
        }
        if (m.text.isNotEmpty() || arr.length() == 0) {
            arr.put(textBlock(if (m.text.isNotEmpty()) m.text else "…"))
        }
        return arr
    }

    private fun buildAnthropicBody(history: List<Msg>): ByteArray {
        val body = JSONObject()
        body.put("model", cfg.model)
        body.put("max_tokens", cfg.maxTokens)

        if (cfg.system.isNotBlank()) {
            if (cfg.cache) {
                val blk = JSONObject()
                    .put("type", "text")
                    .put("text", cfg.system)
                    .put("cache_control", JSONObject().put("type", "ephemeral"))
                body.put("system", JSONArray().put(blk))
            } else {
                body.put("system", cfg.system)
            }
        }

        val thinkOn = cfg.think && cfg.maxTokens > 2048
        if (thinkOn) {
            val budget = cfg.thinkBudget.coerceIn(1024, cfg.maxTokens - 1024)
            body.put("thinking", JSONObject().put("type", "enabled").put("budget_tokens", budget))
        } else {
            if (cfg.temp != null) body.put("temperature", cfg.temp)
            if (cfg.topP != null) body.put("top_p", cfg.topP)
        }

        val merged = mutableListOf<Pair<String, JSONArray>>()
        for (m in history) {
            val blocks = anthropicContentBlocks(m)
            if (merged.isNotEmpty() && merged.last().first == m.role) {
                val prevArr = merged.last().second
                for (i in 0 until blocks.length()) prevArr.put(blocks.get(i))
            } else {
                merged.add(m.role to blocks)
            }
        }
        while (merged.isNotEmpty() && merged.first().first != "user") {
            merged.removeAt(0)
        }

        // Кэшируем предпоследний user-ход, чтобы на длинных диалогах срабатывал prompt caching
        val cacheTurnIdx = if (cfg.cache && merged.size >= 3) {
            var idx = -1
            for (i in merged.size - 2 downTo 0) {
                if (merged[i].first == "user") { idx = i; break }
            }
            idx
        } else -1

        val arr = JSONArray()
        val structSummary = StringBuilder()
        for ((idx, pair) in merged.withIndex()) {
            val (role, blocks) = pair
            val j = JSONObject().put("role", role)
            structSummary.append("role=").append(role).append(", blocks=").append(blocks.length()).append("; ")
            if (idx == cacheTurnIdx && blocks.length() > 0) {
                val lastBlk = blocks.optJSONObject(blocks.length() - 1)
                lastBlk?.put("cache_control", JSONObject().put("type", "ephemeral"))
                j.put("content", blocks)
            } else if (blocks.length() == 1 && blocks.optJSONObject(0)?.optString("type") == "text") {
                j.put("content", blocks.getJSONObject(0).optString("text"))
            } else {
                j.put("content", blocks)
            }
            arr.put(j)
        }
        body.put("messages", arr)
        if (streamOn) body.put("stream", true)
        if (cfg.web) {
            val t = JSONObject()
                .put("type", "web_search_20250305")
                .put("name", "web_search")
                .put("max_uses", 5)
            body.put("tools", JSONArray().put(t))
        }

        val rawBytes = body.toString().toByteArray(Charsets.UTF_8)
        Diag.lastReqBytes = rawBytes.size
        Diag.lastReqPreview = "proto=anthropic, model=${cfg.model}, max=${cfg.maxTokens}, stream=$streamOn, think=$thinkOn, cache=${cfg.cache}, web=${cfg.web}, msgs=[${structSummary.toString().trimEnd()}]"
        return rawBytes
    }

    private fun buildOpenAiBody(history: List<Msg>): ByteArray {
        val body = JSONObject()
        body.put("model", cfg.model)
        body.put("max_tokens", cfg.maxTokens)
        if (cfg.temp != null) body.put("temperature", cfg.temp)
        if (cfg.topP != null) body.put("top_p", cfg.topP)
        if (streamOn) {
            body.put("stream", true)
            if (!omitStreamOptions) {
                body.put("stream_options", JSONObject().put("include_usage", true))
            }
        }

        val arr = JSONArray()
        if (cfg.system.isNotBlank()) {
            arr.put(JSONObject().put("role", "system").put("content", cfg.system))
        }
        val structSummary = StringBuilder()
        for (m in history) {
            val content = openAiContent(m)
            arr.put(JSONObject().put("role", m.role).put("content", content))
            structSummary.append(m.role).append(";")
        }
        body.put("messages", arr)

        val rawBytes = body.toString().toByteArray(Charsets.UTF_8)
        Diag.lastReqBytes = rawBytes.size
        Diag.lastReqPreview = "proto=openai, model=${cfg.model}, max=${cfg.maxTokens}, stream=$streamOn, count=${arr.length()} [${structSummary.toString().take(120)}]"
        return rawBytes
    }

    private fun buildBody(history: List<Msg>): ByteArray =
        if (cfg.proto == ApiProto.OPENAI) buildOpenAiBody(history) else buildAnthropicBody(history)

    /** Запрос с умным автоповтором (Retry-After, fallback без стриминга, fallback без stream_options). */
    fun run(
        history: List<Msg>,
        onStatus: (String) -> Unit = {},
        onThinking: (String) -> Unit = {},
        onDelta: (String) -> Unit
    ): Res {
        onStatus("Подготовка запроса…")
        Diag.log("Сборка запроса: proto=${cfg.proto.id}, msgs=${history.size}, model=${cfg.model}")
        var bytes = buildBody(history)
        var kb = bytes.size / 1024
        var attempt = 0
        while (true) {
            try {
                return once(bytes, kb, attempt, onStatus, onThinking, onDelta)
            } catch (e: ApiError) {
                val c = e.code
                val m = e.message ?: ""
                if (c == 400 && cfg.proto == ApiProto.OPENAI && !omitStreamOptions && m.contains("stream_options", true)) {
                    omitStreamOptions = true
                    bytes = buildBody(history)
                    kb = bytes.size / 1024
                    Diag.log("Сервер не поддерживает stream_options, повторяем без него")
                    continue
                }
                val retry = c == 1000 || c == 429 || c == 500 || c == 502 || c == 503 || c == 504 || c == 529
                if (!retry || attempt >= 2 || cancelled) throw e
                attempt++
                if (c == 1000 && cfg.stream && !noStream) {
                    noStream = true
                    bytes = buildBody(history)
                    kb = bytes.size / 1024
                    Diag.log("Пустой потоковый ответ: повторяем без стриминга")
                }
                val waitMs = if (e.retryAfterSec > 0) {
                    (e.retryAfterSec.coerceIn(1, 20) * 1000)
                } else {
                    2500 * attempt
                }
                Diag.log("Код ответа $c, автоповтор $attempt/2 через ${waitMs} мс")
                onStatus(
                    if (c == 1000) "Пустой ответ, повтор $attempt/2…"
                    else "Сервер занят (код $c), повтор $attempt/2 через ${waitMs / 1000} с…"
                )
                var waited = 0
                while (waited < waitMs && !cancelled) {
                    Thread.sleep(100)
                    waited += 100
                }
                if (cancelled) throw e
            }
        }
    }

    private fun once(
        bytes: ByteArray,
        kb: Int,
        retries: Int,
        onStatus: (String) -> Unit,
        onThinking: (String) -> Unit,
        onDelta: (String) -> Unit
    ): Res {
        val res = Res()
        val t0 = System.currentTimeMillis()
        val metrics = NetMetrics(t0)
        val urlStr = endpoint()
        val reqPrev = Diag.lastReqPreview
        var httpCode = 0
        var ct = ""
        var errMsg = ""
        Diag.lastEndpoint = urlStr
        Diag.lastHttpCode = 0
        Diag.lastContentType = ""
        Diag.lastRespPreview = ""
        Diag.lastSseEventsCount = 0
        Diag.lastCacheReadTok = 0
        Diag.lastCacheWriteTok = 0
        Diag.log("POST $urlStr (${bytes.size} Б, proto=${cfg.proto.id}, stream=$streamOn)")

        val c = try {
            URL(urlStr).openConnection() as HttpURLConnection
        } catch (e: Exception) {
            Diag.logErr("openConnection", e)
            val bad = "Неверный адрес API: ${cfg.url}"
            Diag.recordNet(
                tsMs = t0, method = "POST", endpoint = urlStr, proto = cfg.proto.id,
                model = cfg.model, stream = streamOn, reqBytes = bytes.size, httpCode = 0,
                contentType = "", connectMs = 0L, ttfbMs = 0L, totalMs = System.currentTimeMillis() - t0,
                retries = retries, error = bad, reqPreview = reqPrev
            )
            throw ApiError(bad)
        }
        conn = c
        val wrappedThink: (String) -> Unit = { th ->
            if (th.isNotEmpty()) metrics.markFirstToken()
            onThinking(th)
        }
        val wrappedDelta: (String) -> Unit = { d ->
            if (d.isNotEmpty()) metrics.markFirstToken()
            onDelta(d)
        }
        try {
            onStatus("Подключение ($kb КБ)…")
            c.requestMethod = "POST"
            c.connectTimeout = 30000
            c.readTimeout = if (streamOn) 240000 else 360000
            c.doOutput = true
            c.setFixedLengthStreamingMode(bytes.size)
            applyHeaders(c, streamOn)
            c.outputStream.use { it.write(bytes) }

            onStatus("Ожидание ответа от ${cfg.model}…")
            httpCode = c.responseCode
            metrics.connectMs = System.currentTimeMillis() - t0
            ct = (c.contentType ?: "").lowercase()
            Diag.lastHttpCode = httpCode
            Diag.lastContentType = ct
            Diag.log("Ответ: HTTP $httpCode, Content-Type=$ct (${metrics.connectMs} мс)")

            if (httpCode !in 200..299) {
                val raw = readAll(c.errorStream)
                Diag.lastRespPreview = raw.take(1500)
                val msg = friendly(httpCode, raw)
                val retryAfter = c.getHeaderField("Retry-After")?.trim()?.toIntOrNull() ?: 0
                Diag.lastError = "HTTP $httpCode: $msg"
                errMsg = msg
                Diag.log("Ошибка HTTP $httpCode: ${raw.replace("\n", " ").take(300)}")
                throw ApiError(msg, httpCode, retryAfter)
            }
            if (streamOn && (ct.contains("event-stream") || ct.isEmpty())) {
                readSse(c, res, metrics, onStatus, wrappedThink, wrappedDelta)
            } else {
                onStatus("Чтение полного ответа…")
                val full = readAll(c.inputStream)
                Diag.lastRespPreview = full.take(1500)
                parseFull(full, res, onStatus, wrappedThink, wrappedDelta)
            }
            Diag.lastDurationMs = System.currentTimeMillis() - t0
            Diag.lastCacheReadTok = res.cacheReadTok
            Diag.lastCacheWriteTok = res.cacheWriteTok
        } catch (e: ApiError) {
            Diag.lastDurationMs = System.currentTimeMillis() - t0
            if (errMsg.isEmpty()) errMsg = e.message ?: "ApiError"
            throw e
        } catch (e: Exception) {
            Diag.lastDurationMs = System.currentTimeMillis() - t0
            Diag.logErr("once", e)
            if (!cancelled) {
                errMsg = netMsg(e)
                throw ApiError(errMsg)
            }
        } finally {
            val totalMs = System.currentTimeMillis() - t0
            Diag.recordNet(
                tsMs = t0,
                method = "POST",
                endpoint = urlStr,
                proto = cfg.proto.id,
                model = cfg.model,
                stream = streamOn,
                reqBytes = bytes.size,
                httpCode = httpCode,
                contentType = ct,
                connectMs = metrics.connectMs,
                ttfbMs = metrics.ttfbMs(),
                totalMs = totalMs,
                inTok = res.inTok,
                outTok = res.outTok,
                cacheReadTok = res.cacheReadTok,
                cacheWriteTok = res.cacheWriteTok,
                sseEvents = metrics.sseEvents,
                maxGapMs = metrics.maxGapMs,
                retries = retries,
                stopReason = res.stop,
                cancelled = cancelled,
                error = errMsg,
                reqPreview = reqPrev,
                respPreview = Diag.lastRespPreview.take(900)
            )
            try {
                c.disconnect()
            } catch (_: Exception) {
            }
            conn = null
        }
        return res
    }

    private fun readAll(s: InputStream?): String {
        if (s == null) return ""
        return s.bufferedReader(Charsets.UTF_8).use { it.readText() }
    }

    private fun readSse(
        c: HttpURLConnection,
        res: Res,
        metrics: NetMetrics,
        onStatus: (String) -> Unit,
        onThinking: (String) -> Unit,
        onDelta: (String) -> Unit
    ) {
        val r = BufferedReader(InputStreamReader(c.inputStream, Charsets.UTF_8))
        var emitted = 0
        val nonSseLines = StringBuilder()
        val rawSample = StringBuilder()

        val splitter = ThinkTagSplitter(
            onThinking = { th ->
                if (th.isNotEmpty()) {
                    onStatus("🧠 Модель размышляет…")
                    emitted += th.length
                    onThinking(th)
                }
            },
            onText = { tx ->
                if (tx.isNotEmpty()) {
                    onStatus("✍ Генерация ответа…")
                    emitted += tx.length
                    onDelta(tx)
                }
            }
        )

        try {
            while (true) {
                if (cancelled) break
                val line = r.readLine() ?: break
                if (rawSample.length < 1500) rawSample.append(line).append("\n")
                val trimmed = line.trim()
                if (trimmed.isEmpty() || trimmed.startsWith(":")) continue
                if (!trimmed.startsWith("data:")) {
                    val isSseMeta = trimmed.startsWith("event:") || trimmed.startsWith("id:") || trimmed.startsWith("retry:")
                    if (!isSseMeta && emitted == 0 && nonSseLines.length < 32000) {
                        nonSseLines.append(line).append("\n")
                    }
                    continue
                }
                val data = trimmed.substring(5).trim()
                if (data.isEmpty() || data == "[DONE]") continue
                Diag.lastSseEventsCount++
                metrics.onSseChunk()
                val o = try {
                    JSONObject(data)
                } catch (_: Exception) {
                    Diag.log("Не удалось разобрать JSON в SSE: ${data.take(150)}")
                    continue
                }

                // Перехват ошибок OpenAI/OpenRouter внутри SSE-события (без поля type="error")
                if (o.has("error") && !o.isNull("error") && o.optString("type") != "content_block_delta") {
                    val errObj = o.optJSONObject("error")
                    val errMsg = errObj?.optString("message")?.ifBlank { null }
                        ?: o.optString("error", data).take(300)
                    val errCode = errObj?.optInt("code", 0) ?: 0
                    Diag.lastError = "SSE error ($errCode): $errMsg"
                    Diag.log("SSE ошибка ($errCode): $errMsg")
                    throw ApiError(errMsg, errCode)
                }

                // ---- OpenAI-формат (choices[0].delta / usage) ----
                val choices = o.optJSONArray("choices")
                if (choices != null) {
                    if (choices.length() > 0) {
                        val ch = choices.optJSONObject(0)
                        val delta = ch?.optJSONObject("delta") ?: ch?.optJSONObject("message")
                        if (delta != null) {
                            val reasoning = optNonNull(delta, "reasoning_content")
                                .ifEmpty { optNonNull(delta, "reasoning") }
                                .ifEmpty { optNonNull(delta, "thinking") }
                            if (reasoning.isNotEmpty()) {
                                onStatus("🧠 Модель размышляет…")
                                emitted += reasoning.length
                                onThinking(reasoning)
                            }
                            val content = optNonNull(delta, "content")
                            if (content.isNotEmpty()) {
                                splitter.feed(content)
                            }
                        }
                        val finish = optNonNull(ch, "finish_reason")
                        if (finish.isNotEmpty()) res.stop = finish
                    }
                    val u = o.optJSONObject("usage")
                    if (u != null) parseUsage(u, res)
                    continue
                }

                // ---- Anthropic-формат ----
                val type = o.optString("type")
                when (type) {
                    "message_start" -> {
                        onStatus("Анализ контекста…")
                        o.optJSONObject("message")?.optJSONObject("usage")?.let { parseUsage(it, res) }
                    }
                    "content_block_start" -> {
                        val b = o.optJSONObject("content_block")
                        when (b?.optString("type") ?: "") {
                            "thinking" -> onStatus("🧠 Модель размышляет…")
                            "server_tool_use", "tool_use" -> {
                                val toolName = b?.optString("name", "инструмент") ?: "инструмент"
                                onStatus("🔎 Инструмент: $toolName…")
                            }
                            "web_search_tool_result" -> onStatus("🌐 Результаты веб-поиска…")
                            "text" -> onStatus("✍ Генерация ответа…")
                        }
                    }
                    "content_block_delta" -> {
                        val d = o.optJSONObject("delta")
                        when (d?.optString("type") ?: "") {
                            "thinking_delta" -> {
                                val t = d?.optString("thinking") ?: ""
                                if (t.isNotEmpty()) {
                                    onStatus("🧠 Модель размышляет…")
                                    emitted += t.length
                                    onThinking(t)
                                }
                            }
                            "text_delta" -> {
                                val t = d?.optString("text") ?: ""
                                if (t.isNotEmpty()) {
                                    onStatus("✍ Генерация ответа…")
                                    emitted += t.length
                                    onDelta(t)
                                }
                            }
                            "input_json_delta" -> onStatus("⚙ Параметры инструмента…")
                        }
                    }
                    "message_delta" -> {
                        val d = o.optJSONObject("delta")
                        if (d != null) {
                            val s = optNonNull(d, "stop_reason")
                            if (s.isNotEmpty()) res.stop = s
                        }
                        o.optJSONObject("usage")?.let { parseUsage(it, res) }
                    }
                    "error" -> {
                        val m = o.optJSONObject("error")?.optString("message") ?: data
                        Diag.lastError = "SSE error: $m"
                        Diag.log("SSE ошибка: $m")
                        throw ApiError(m)
                    }
                }
            }
            splitter.finish()
            Diag.lastRespPreview = rawSample.toString()
            if (emitted == 0 && nonSseLines.isNotEmpty()) {
                Diag.log("SSE поток без data:, пробуем разобрать как JSON (${nonSseLines.length} симв.)")
                parseFull(nonSseLines.toString(), res, onStatus, onThinking, onDelta)
            } else if (emitted == 0 && !cancelled) {
                Diag.log("Пустой SSE поток (событий: ${Diag.lastSseEventsCount})")
                val why = if (res.stop.isNotEmpty()) " (причина: ${res.stop})" else ""
                throw ApiError("Модель вернула пустой ответ$why. Попробуйте повторить или сменить модель.", 1000)
            }
        } finally {
            try {
                r.close()
            } catch (_: Exception) {
            }
        }
    }

    private fun parseFull(
        raw: String,
        res: Res,
        onStatus: (String) -> Unit,
        onThinking: (String) -> Unit,
        onDelta: (String) -> Unit
    ) {
        val trimmed = raw.trim()
        if (trimmed.startsWith("event:") || trimmed.startsWith("data:")) {
            val sbText = StringBuilder()
            val sbThink = StringBuilder()
            for (line in trimmed.split("\n")) {
                val l = line.trim()
                if (!l.startsWith("data:")) continue
                val data = l.substring(5).trim()
                if (data.isEmpty() || data == "[DONE]") continue
                val o = try { JSONObject(data) } catch (_: Exception) { continue }
                val d = o.optJSONObject("delta")
                if (d != null) {
                    if (d.optString("type") == "text_delta") sbText.append(d.optString("text"))
                    if (d.optString("type") == "thinking_delta") sbThink.append(d.optString("thinking"))
                }
                val ch = o.optJSONArray("choices")?.optJSONObject(0)
                val cd = ch?.optJSONObject("delta") ?: ch?.optJSONObject("message")
                if (cd != null) {
                    sbThink.append(optNonNull(cd, "reasoning_content").ifEmpty { optNonNull(cd, "reasoning") })
                    sbText.append(optNonNull(cd, "content"))
                }
                o.optJSONObject("usage")?.let { parseUsage(it, res) }
            }
            if (sbThink.isNotEmpty() || sbText.isNotEmpty()) {
                onStatus("Готово")
                if (sbThink.isNotEmpty()) onThinking(sbThink.toString())
                if (sbText.isNotEmpty()) {
                    val sp = ThinkTagSplitter(onThinking, onDelta)
                    sp.feed(sbText.toString())
                    sp.finish()
                }
                return
            }
        }

        val o = try {
            JSONObject(trimmed)
        } catch (_: Exception) {
            Diag.log("Ошибка парсинга JSON ответа: ${trimmed.take(200)}")
            throw ApiError("Сервер вернул ответ не в формате JSON:\n" + trimmed.take(300))
        }
        if (o.optString("type") == "error" || (o.has("error") && !o.isNull("error"))) {
            val errObj = o.optJSONObject("error")
            val errMsg = errObj?.optString("message") ?: o.optString("error", trimmed.take(300))
            Diag.lastError = "JSON error: $errMsg"
            throw ApiError(errMsg)
        }

        val sbThink = StringBuilder()
        val sbText = StringBuilder()
        val content = o.optJSONArray("content")
        if (content != null) {
            for (i in 0 until content.length()) {
                val b = content.optJSONObject(i) ?: continue
                when (b.optString("type")) {
                    "thinking" -> {
                        val th = b.optString("thinking", "")
                        if (th.isNotEmpty()) {
                            if (sbThink.isNotEmpty()) sbThink.append("\n\n")
                            sbThink.append(th)
                        }
                    }
                    "text" -> {
                        if (sbText.isNotEmpty()) sbText.append("\n\n")
                        sbText.append(b.optString("text"))
                    }
                }
            }
        } else if (o.optString("content").isNotEmpty()) {
            sbText.append(o.optString("content"))
        } else {
            val choices = o.optJSONArray("choices")
            if (choices != null && choices.length() > 0) {
                val ch0 = choices.optJSONObject(0)
                val msg = ch0?.optJSONObject("message")
                if (msg != null) {
                    val reasoning = optNonNull(msg, "reasoning_content")
                        .ifEmpty { optNonNull(msg, "reasoning") }
                        .ifEmpty { optNonNull(msg, "thinking") }
                    if (reasoning.isNotEmpty()) sbThink.append(reasoning)
                    sbText.append(optNonNull(msg, "content"))
                }
                val finish = optNonNull(ch0, "finish_reason")
                if (finish.isNotEmpty()) res.stop = finish
            }
        }

        if (sbThink.isNotEmpty() || sbText.isNotEmpty()) {
            onStatus("Готово")
            if (sbThink.isNotEmpty()) onThinking(sbThink.toString())
            if (sbText.isNotEmpty()) {
                val sp = ThinkTagSplitter(onThinking, onDelta)
                sp.feed(sbText.toString())
                sp.finish()
            }
        } else {
            Diag.log("parseFull: пустой текст в JSON: ${trimmed.take(250)}")
        }
        o.optJSONObject("usage")?.let { parseUsage(it, res) }
        val s = optNonNull(o, "stop_reason")
        if (s.isNotEmpty()) res.stop = s
    }

    private fun parseUsage(u: JSONObject, res: Res) {
        val inp = u.optInt("input_tokens", u.optInt("prompt_tokens", -1))
        val out = u.optInt("output_tokens", u.optInt("completion_tokens", -1))
        if (inp >= 0) res.inTok = inp
        if (out >= 0) res.outTok = out
        val cr = u.optInt("cache_read_input_tokens", -1)
        val cw = u.optInt("cache_creation_input_tokens", -1)
        if (cr >= 0) res.cacheReadTok = cr
        if (cw >= 0) res.cacheWriteTok = cw
    }

    private fun optNonNull(o: JSONObject?, key: String): String {
        if (o == null || !o.has(key) || o.isNull(key)) return ""
        val v = o.optString(key, "")
        return if (v == "null") "" else v
    }

    private fun netMsg(e: Exception): String {
        val m = e.message ?: e.javaClass.simpleName
        return when {
            m.contains("Cleartext", true) -> "Внешний адрес с http:// заблокирован Android (для локального сервера используйте http://127.0.0.1:... или https://)"
            e is UnknownHostException -> "Не удалось найти сервер. Проверьте интернет и адрес API"
            e is SocketTimeoutException -> "Тайм-аут: сервер слишком долго отвечает"
            e is IOException && m.contains("ECONNREFUSED", true) -> "Соединение отклонено (сервер не запущен или неверный порт)"
            else -> "Ошибка сети: $m"
        }
    }

    companion object {
        fun friendly(code: Int, raw: String): String {
            var msg = ""
            try {
                val o = JSONObject(raw)
                val e = o.optJSONObject("error")
                msg = e?.optString("message") ?: o.optString("message", "")
            } catch (_: Exception) {
            }
            if (msg.isBlank()) {
                msg = if (raw.contains("<html", true)) {
                    "сервер вернул HTML-страницу, проверьте адрес API и протокол"
                } else {
                    raw.take(300)
                }
            }
            val hint = when (code) {
                400 -> "некорректный запрос (проверьте протокол, модель или размер контекста)"
                401 -> "неверный или отозванный ключ"
                403 -> "доступ запрещён: ключ заблокирован или нет прав на модель"
                404 -> "не найдено: проверьте адрес API, протокол (Anthropic/OpenAI) и имя модели"
                413 -> "слишком большой запрос (вложения превышают лимит сервера)"
                429 -> "лимит запросов или токенов исчерпан"
                503, 529 -> "сервер перегружен, повторите позже"
                else -> ""
            }
            val sb = StringBuilder("Ошибка $code")
            if (hint.isNotEmpty()) sb.append(": ").append(hint)
            if (msg.isNotBlank()) sb.append("\n").append(msg)
            return sb.toString()
        }
    }
}

/** Загружает список моделей с сервера (Anthropic, OpenRouter, DeepSeek, Venice, llama-server, Ollama). */
fun fetchModels(cfg: Cfg): List<String> {
    var u = cfg.url.trim().trimEnd('/')
    for (suffix in listOf("/chat/completions", "/completions", "/messages")) {
        if (u.endsWith(suffix)) u = u.removeSuffix(suffix)
    }
    val endpoint = when {
        u.endsWith("/v1") || u.endsWith("/api/v1") ->
            if (cfg.proto == ApiProto.ANTHROPIC) "$u/models?limit=1000" else "$u/models"
        else ->
            if (cfg.proto == ApiProto.ANTHROPIC) "$u/v1/models?limit=1000" else "$u/v1/models"
    }
    val t0 = System.currentTimeMillis()
    var httpCode = 0
    var connectMs = 0L
    var ct = ""
    var errMsg = ""
    var respNote = ""
    Diag.log("GET $endpoint (proto=${cfg.proto.id})")
    val c = try {
        URL(endpoint).openConnection() as HttpURLConnection
    } catch (e: Exception) {
        Diag.logErr("fetchModels", e)
        val bad = "Неверный адрес API: ${cfg.url}"
        Diag.recordNet(
            tsMs = t0, method = "GET", endpoint = endpoint, proto = cfg.proto.id,
            model = "models", stream = false, reqBytes = 0, httpCode = 0,
            contentType = "", connectMs = 0L, ttfbMs = 0L, totalMs = System.currentTimeMillis() - t0,
            error = bad
        )
        throw ApiError(bad)
    }
    try {
        c.requestMethod = "GET"
        c.connectTimeout = 20000
        c.readTimeout = 30000
        if (cfg.proto == ApiProto.ANTHROPIC) {
            c.setRequestProperty("anthropic-version", "2023-06-01")
        }
        when (cfg.auth) {
            AuthMode.BEARER -> if (cfg.key.isNotBlank()) c.setRequestProperty("Authorization", "Bearer " + cfg.key)
            AuthMode.X_API_KEY -> if (cfg.key.isNotBlank()) c.setRequestProperty("x-api-key", cfg.key)
            AuthMode.NONE -> Unit
        }
        if (cfg.extraHeaders.isNotBlank()) {
            for (line in cfg.extraHeaders.lines()) {
                val idx = line.indexOf(':')
                if (idx > 0) {
                    val k = line.substring(0, idx).trim()
                    val v = line.substring(idx + 1).trim()
                    if (k.isNotEmpty() && v.isNotEmpty()) c.setRequestProperty(k, v)
                }
            }
        }
        httpCode = c.responseCode
        connectMs = System.currentTimeMillis() - t0
        ct = (c.contentType ?: "").lowercase()
        if (httpCode !in 200..299) {
            val raw = c.errorStream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() } ?: ""
            respNote = raw.take(600)
            Diag.log("fetchModels HTTP $httpCode: ${raw.take(200)}")
            val msg = Req.friendly(httpCode, raw)
            errMsg = msg
            throw ApiError(msg, httpCode)
        }
        val raw = c.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
        val root = JSONObject(raw)
        val arr = root.optJSONArray("data") ?: root.optJSONArray("models")
            ?: throw ApiError("Сервер не вернул список моделей")
        val out = LinkedHashSet<String>()
        for (i in 0 until arr.length()) {
            val item = arr.optJSONObject(i)
            val id = item?.optString("id", "")?.ifEmpty { item.optString("name", "") } ?: ""
            if (id.isNotEmpty()) out.add(id)
        }
        if (out.isEmpty()) throw ApiError("Список моделей пуст")
        respNote = "Загружено моделей: ${out.size} (${out.take(5).joinToString(", ")})"
        return out.toList()
    } catch (e: ApiError) {
        if (errMsg.isEmpty()) errMsg = e.message ?: "ApiError"
        throw e
    } catch (e: Exception) {
        Diag.logErr("fetchModels", e)
        errMsg = "Ошибка: " + (e.message ?: e.javaClass.simpleName)
        throw ApiError(errMsg)
    } finally {
        Diag.recordNet(
            tsMs = t0,
            method = "GET",
            endpoint = endpoint,
            proto = cfg.proto.id,
            model = "models",
            stream = false,
            reqBytes = 0,
            httpCode = httpCode,
            contentType = ct,
            connectMs = connectMs,
            ttfbMs = connectMs,
            totalMs = System.currentTimeMillis() - t0,
            error = errMsg,
            respPreview = respNote
        )
        try {
            c.disconnect()
        } catch (_: Exception) {
        }
    }
}
