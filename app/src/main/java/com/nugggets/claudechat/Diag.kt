package com.nugggets.claudechat

import android.Manifest
import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Debug
import android.os.PowerManager
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.OutputStream
import java.io.PrintWriter
import java.io.StringWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

enum class DiagLevel(val tag: String) {
    INFO("INF"),
    WARN("WRN"),
    ERR("ERR"),
    NET("NET"),
    SSE("SSE"),
    BG("BG"),
    UI("UI")
}

enum class DiagHealth {
    OK, WARN, ERR
}

data class DiagEvent(
    val tsMs: Long,
    val level: DiagLevel,
    val source: String,
    val message: String
) {
    fun formatLine(): String {
        val t = SimpleDateFormat("HH:mm:ss.SSS", Locale.US).format(Date(tsMs))
        val src = if (source.isNotEmpty()) "/$source" else ""
        return "[$t] [${level.tag}$src] $message"
    }
}

/** Детальная запись одного HTTP/SSE-запроса для Сетевого инспектора. */
data class NetRecord(
    val id: Int,
    val tsMs: Long,
    val method: String,
    val endpoint: String,
    val proto: String,
    val model: String,
    val stream: Boolean,
    val reqBytes: Int,
    val httpCode: Int,
    val contentType: String,
    val connectMs: Long,
    val ttfbMs: Long,
    val totalMs: Long,
    val inTok: Int = 0,
    val outTok: Int = 0,
    val cacheReadTok: Int = 0,
    val cacheWriteTok: Int = 0,
    val sseEvents: Int = 0,
    val maxGapMs: Long = 0L,
    val retries: Int = 0,
    val stopReason: String = "",
    val cancelled: Boolean = false,
    val error: String = "",
    val reqPreview: String = "",
    val respPreview: String = ""
) {
    fun isOk(): Boolean = httpCode in 200..299 && error.isEmpty() && !cancelled

    fun tokPerSec(): Double {
        if (outTok <= 0 || totalMs <= 0L) return 0.0
        val genMs = if (ttfbMs in 1L until totalMs) (totalMs - ttfbMs) else totalMs
        val sec = maxOf(genMs, 100L) / 1000.0
        return outTok / sec
    }

    fun formatShort(): String {
        val t = SimpleDateFormat("HH:mm:ss", Locale.US).format(Date(tsMs))
        val statusIcon = when {
            cancelled -> "⏹"
            isOk() -> "✅"
            else -> "❌"
        }
        val codeStr = if (httpCode > 0) "HTTP $httpCode" else "NET"
        val ttfbPart = if (ttfbMs > 0) " · TTFB ${ttfbMs}мс" else ""
        val spd = tokPerSec()
        val tokPart = if (inTok > 0 || outTok > 0) {
            val spdStr = if (spd >= 0.5) String.format(Locale.US, " (%.1f т/с)", spd) else ""
            " · ${inTok}/${outTok} тк$spdStr"
        } else ""
        val gapPart = if (maxGapMs >= 4000L) " · ⚠пауза ${maxGapMs / 1000}с" else ""
        val retryPart = if (retries > 0) " · повт.$retries" else ""
        val mdl = if (model.isNotEmpty()) model.substringAfterLast('/') else method
        val errPart = if (error.isNotEmpty()) " — ${error.replace("\n", " ").take(65)}" else ""
        return "#$id [$t] $statusIcon $method $mdl · $codeStr · ${totalMs}мс$ttfbPart$tokPart$gapPart$retryPart$errPart"
    }

    fun formatDetail(): String {
        val t = SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US).format(Date(tsMs))
        val sb = StringBuilder()
        sb.append("Запрос #").append(id).append(" · ").append(t).append("\n")
        sb.append(method).append(" ").append(endpoint).append("\n")
        sb.append("Протокол: ").append(proto).append(" | Модель: ").append(model.ifEmpty { "—" })
            .append(" | Stream: ").append(stream).append("\n")
        sb.append("Статус: ").append(if (httpCode > 0) "HTTP $httpCode" else "без ответа")
            .append(if (cancelled) " (отменён)" else "")
            .append(" | Content-Type: ").append(contentType.ifEmpty { "—" }).append("\n")
        sb.append("Тайминги: Connect=").append(connectMs).append("мс")
        if (ttfbMs > 0) sb.append(" | TTFB=").append(ttfbMs).append("мс")
        sb.append(" | Всего=").append(totalMs).append("мс")
        if (maxGapMs > 0) sb.append(" | Макс. пауза SSE=").append(maxGapMs).append("мс")
        sb.append("\n")
        sb.append("Объём: запрос ").append(ExportHelper.formatBytes(reqBytes.toLong()))
            .append(" | SSE событий: ").append(sseEvents)
            .append(" | Повторы: ").append(retries).append("\n")
        if (inTok > 0 || outTok > 0 || cacheReadTok > 0 || cacheWriteTok > 0) {
            sb.append("Токены: ").append(inTok).append(" вх / ").append(outTok).append(" исх")
            val spd = tokPerSec()
            if (spd >= 0.5) sb.append(String.format(Locale.US, " (%.1f тк/с)", spd))
            if (cacheReadTok > 0 || cacheWriteTok > 0) {
                sb.append(" | Cache R/W: ").append(cacheReadTok).append("/").append(cacheWriteTok)
            }
            sb.append("\n")
        }
        if (stopReason.isNotEmpty()) sb.append("Stop reason: ").append(stopReason).append("\n")
        if (error.isNotEmpty()) sb.append("Ошибка: ").append(error).append("\n")
        if (reqPreview.isNotEmpty()) sb.append("\nЗапрос:\n").append(reqPreview).append("\n")
        if (respPreview.isNotEmpty()) sb.append("\nОтвет/фрагмент:\n").append(respPreview).append("\n")
        return sb.toString().trimEnd()
    }

    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id)
        put("tsMs", tsMs)
        put("method", method)
        put("endpoint", endpoint)
        put("proto", proto)
        put("model", model)
        put("stream", stream)
        put("reqBytes", reqBytes)
        put("httpCode", httpCode)
        put("contentType", contentType)
        put("connectMs", connectMs)
        put("ttfbMs", ttfbMs)
        put("totalMs", totalMs)
        put("inTok", inTok)
        put("outTok", outTok)
        put("cacheReadTok", cacheReadTok)
        put("cacheWriteTok", cacheWriteTok)
        put("sseEvents", sseEvents)
        put("maxGapMs", maxGapMs)
        put("retries", retries)
        put("stopReason", stopReason)
        put("cancelled", cancelled)
        put("error", error)
        put("reqPreview", reqPreview)
        put("respPreview", respPreview)
    }
}

/**
 * Ядро диагностики (Этап 1/5):
 * - Структурированный журнал (до 500 событий в памяти) + асинхронная запись на диск с ротацией
 * - Постоянный архив крашей (последние 10 сбоев с контекстом памяти, чата и хлебных крошек)
 * - Считывание системных причин завершения процесса (ApplicationExitInfo на Android 11+: OOM/ANR/CRASH)
 * - Автоматическая маскировка API-ключей и Bearer-токенов во всех логах и отчётах
 */
object Diag {
    private const val MAX_EVENTS = 500
    private const val MAX_NET_RECORDS = 25
    private const val MAX_LOG_BYTES = 512L * 1024L
    private const val MAX_CRASHES = 10

    private val events = ArrayList<DiagEvent>()
    private val netRecords = ArrayList<NetRecord>()
    private var nextNetId = 1
    private val ioExec = Executors.newSingleThreadExecutor()

    @Volatile private var appCtx: Context? = null
    @Volatile private var initialized = false
    @Volatile private var handlerInstalled = false
    @Volatile var sessionStartMs: Long = System.currentTimeMillis()
    @Volatile var sessionErrorsCount: Int = 0
    @Volatile private var reviewedErrorsCount: Int = 0
    @Volatile private var reviewedFreezeCount: Int = 0
    @Volatile private var reviewedCrashName: String = ""
    @Volatile var activeChatHint: String = ""

    @Volatile var lastEndpoint = ""
    @Volatile var lastHttpCode = 0
    @Volatile var lastContentType = ""
    @Volatile var lastReqBytes = 0
    @Volatile var lastReqPreview = ""
    @Volatile var lastRespPreview = ""
    @Volatile var lastError = ""
    @Volatile var lastDurationMs = 0L
    @Volatile var lastSseEventsCount = 0
    @Volatile var lastCacheReadTok = 0
    @Volatile var lastCacheWriteTok = 0

    private val secretBearerRe = Regex("""(?i)(Authorization\s*[:=]\s*Bearer\s+)([^\s,;'"\\]+)""")
    private val secretHeaderRe = Regex("""(?i)(x-api-key\s*[:=]\s*)([^\s,;'"\\]+)""")
    private val secretSkRe = Regex("""\b(sk-[A-Za-z0-9_-]{4})[A-Za-z0-9_-]{8,}([A-Za-z0-9_-]{3})\b""")

    private fun ts(): String = SimpleDateFormat("HH:mm:ss.SSS", Locale.US).format(Date())
    private fun fullTs(): String = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date())

    /** Маскирует API-ключи и токены авторизации, чтобы отчёты можно было безопасно отправлять ИИ. */
    fun sanitize(raw: String): String {
        if (raw.isEmpty()) return raw
        var s = secretBearerRe.replace(raw) { m -> m.groupValues[1] + "***" }
        s = secretHeaderRe.replace(s) { m -> m.groupValues[1] + "***" }
        s = secretSkRe.replace(s) { m -> m.groupValues[1] + "…" + m.groupValues[2] }
        return s
    }

    private fun diagDir(c: Context): File {
        val d = File(c.applicationContext.filesDir, "diag")
        if (!d.exists()) d.mkdirs()
        return d
    }

    private fun crashDir(c: Context): File {
        val d = File(diagDir(c), "crashes")
        if (!d.exists()) d.mkdirs()
        return d
    }

    private fun sessionLogFile(c: Context): File = File(diagDir(c), "session.log")
    private fun prevLogFile(c: Context): File = File(diagDir(c), "session.prev.log")

    private fun appendDiskAsync(line: String) {
        val ctx = appCtx ?: return
        ioExec.execute {
            try {
                val f = sessionLogFile(ctx)
                if (f.exists() && f.length() > MAX_LOG_BYTES) {
                    val prev = prevLogFile(ctx)
                    if (prev.exists()) prev.delete()
                    f.renameTo(prev)
                }
                FileOutputStream(f, true).use { fos ->
                    fos.write((line + "\n").toByteArray(Charsets.UTF_8))
                }
            } catch (_: Throwable) {
            }
        }
    }

    /** Инициализация при старте приложения: включает запись на диск, обработчик сбоев и логирует старт сессии. */
    @Synchronized
    fun init(c: Context) {
        val app = c.applicationContext
        appCtx = app
        installCrashHandler(app)
        if (initialized) return
        initialized = true
        sessionStartMs = System.currentTimeMillis()
        val ver = try { app.packageManager.getPackageInfo(app.packageName, 0).versionName } catch (_: Exception) { "?" }
        val hdr = "=== SESSION ${fullTs()} | v$ver | ${Build.MANUFACTURER} ${Build.MODEL} (Android ${Build.VERSION.RELEASE}, SDK ${Build.VERSION.SDK_INT}) ==="
        appendDiskAsync(hdr)
        record(DiagLevel.INFO, "APP", "Запуск сессии v$ver")
        val exits = readSystemExitReasons(app, 1)
        if (exits.isNotEmpty()) {
            record(DiagLevel.WARN, "SYS", "Прошлый выход системы: ${exits.first()}")
        }
    }

    @Synchronized
    fun record(level: DiagLevel, source: String, msg: String) {
        val clean = sanitize(msg)
        val ev = DiagEvent(System.currentTimeMillis(), level, source, clean)
        events.add(ev)
        if (events.size > MAX_EVENTS) events.removeAt(0)
        if (level == DiagLevel.ERR) sessionErrorsCount++
        appendDiskAsync(ev.formatLine())
    }

    /** Совместимая обёртка для существующих вызовов Diag.log(...) с автоопределением категории. */
    fun log(msg: String) {
        val lvl = when {
            msg.startsWith("ERROR", true) || msg.contains("ошибк", true) -> DiagLevel.ERR
            msg.startsWith("POST ") || msg.startsWith("GET ") || msg.startsWith("Ответ: HTTP") || msg.startsWith("Завершено за") -> DiagLevel.NET
            msg.contains("SSE", true) -> DiagLevel.SSE
            msg.contains("GenService", true) || msg.contains("фонов", true) -> DiagLevel.BG
            else -> DiagLevel.INFO
        }
        record(lvl, "", msg)
    }

    fun warn(source: String, msg: String) = record(DiagLevel.WARN, source, msg)
    fun net(msg: String) = record(DiagLevel.NET, "HTTP", msg)
    fun bg(msg: String) = record(DiagLevel.BG, "BG", msg)
    fun crumb(source: String, action: String) = record(DiagLevel.UI, source, action)

    @Synchronized
    fun logErr(where: String, t: Throwable) {
        val sw = StringWriter()
        t.printStackTrace(PrintWriter(sw))
        val trace = sanitize(sw.toString().trim().take(1500))
        val msg = sanitize("${t.javaClass.simpleName}: ${t.message}")
        lastError = "$where: $msg\n$trace"
        record(DiagLevel.ERR, where, msg)
    }

    fun installCrashHandler(c: Context) {
        if (handlerInstalled) return
        handlerInstalled = true
        val app = c.applicationContext
        appCtx = app
        val prev = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, ex ->
            try {
                saveCrash(app, "Uncaught[${thread.name}]", ex)
            } catch (_: Throwable) {
            }
            prev?.uncaughtException(thread, ex)
        }
    }

    /** Сохраняет сбой в постоянный архив crashes/ (до 10 файлов) и в last_crash.txt для быстрого показа. */
    fun saveCrash(c: Context, where: String, t: Throwable) {
        try {
            val app = c.applicationContext
            val sw = StringWriter()
            t.printStackTrace(PrintWriter(sw))
            val ver = try { app.packageManager.getPackageInfo(app.packageName, 0).versionName } catch (_: Exception) { "?" }
            val rt = Runtime.getRuntime()
            val jvmUsed = (rt.totalMemory() - rt.freeMemory()) / (1024 * 1024)
            val jvmMax = rt.maxMemory() / (1024 * 1024)
            val natUsed = Debug.getNativeHeapAllocatedSize() / (1024 * 1024)

            val recentTail = synchronized(this) {
                events.takeLast(25).joinToString("\n") { it.formatLine() }
            }

            val report = buildString {
                append("=== CRASH REPORT ===\n")
                append("Время: ").append(fullTs()).append("\n")
                append("Версия: v").append(ver).append(" | Android ").append(Build.VERSION.RELEASE)
                    .append(" (SDK ").append(Build.VERSION.SDK_INT).append(") | ")
                    .append(Build.MANUFACTURER).append(" ").append(Build.MODEL).append("\n")
                append("Место: ").append(where).append("\n")
                append("Память: JVM ").append(jvmUsed).append("/").append(jvmMax)
                    .append(" МБ | Native ").append(natUsed).append(" МБ\n")
                if (activeChatHint.isNotEmpty()) append("Активный чат: ").append(activeChatHint).append("\n")
                append("\n--- STACKTRACE ---\n")
                append(sanitize(sw.toString().take(6000))).append("\n")
                if (recentTail.isNotEmpty()) {
                    append("\n--- ПОСЛЕДНИЕ СОБЫТИЯ (25) ---\n")
                    append(recentTail).append("\n")
                }
            }

            // 1. Файл для быстрого оповещения при следующем запуске
            File(app.filesDir, "last_crash.txt").writeText(report, Charsets.UTF_8)

            // 2. Постоянный архив крашей с ротацией
            val dir = crashDir(app)
            val stamp = SimpleDateFormat("yyyyMMdd-HHmmss-SSS", Locale.US).format(Date())
            File(dir, "crash-$stamp.txt").writeText(report, Charsets.UTF_8)
            val files = dir.listFiles { f -> f.isFile && f.name.endsWith(".txt") }
                ?.sortedByDescending { it.lastModified() }
                ?: emptyList()
            if (files.size > MAX_CRASHES) {
                for (old in files.drop(MAX_CRASHES)) old.delete()
            }
        } catch (_: Throwable) {
        }
    }

    fun consumeLastCrash(c: Context): String {
        return try {
            val f = File(c.applicationContext.filesDir, "last_crash.txt")
            if (!f.exists()) ""
            else f.readText(Charsets.UTF_8).also { f.delete() }
        } catch (_: Throwable) {
            ""
        }
    }

    fun listCrashFiles(c: Context): List<File> {
        return try {
            crashDir(c).listFiles { f -> f.isFile && f.name.endsWith(".txt") }
                ?.sortedByDescending { it.lastModified() }
                ?: emptyList()
        } catch (_: Throwable) {
            emptyList()
        }
    }

    fun readSessionLog(c: Context, maxChars: Int = 30_000): String {
        return try {
            val f = sessionLogFile(c)
            if (!f.exists()) return ""
            val txt = f.readText(Charsets.UTF_8)
            if (txt.length <= maxChars) txt else "…(показан хвост ${maxChars} симв.)\n" + txt.takeLast(maxChars)
        } catch (_: Throwable) {
            ""
        }
    }

    @Synchronized
    fun eventsSnapshot(): List<DiagEvent> = events.toList()

    @Synchronized
    fun recordNet(
        tsMs: Long,
        method: String,
        endpoint: String,
        proto: String,
        model: String,
        stream: Boolean,
        reqBytes: Int,
        httpCode: Int,
        contentType: String,
        connectMs: Long,
        ttfbMs: Long,
        totalMs: Long,
        inTok: Int = 0,
        outTok: Int = 0,
        cacheReadTok: Int = 0,
        cacheWriteTok: Int = 0,
        sseEvents: Int = 0,
        maxGapMs: Long = 0L,
        retries: Int = 0,
        stopReason: String = "",
        cancelled: Boolean = false,
        error: String = "",
        reqPreview: String = "",
        respPreview: String = ""
    ): NetRecord {
        val rec = NetRecord(
            id = nextNetId++,
            tsMs = tsMs,
            method = method,
            endpoint = sanitize(endpoint),
            proto = proto,
            model = model,
            stream = stream,
            reqBytes = reqBytes,
            httpCode = httpCode,
            contentType = contentType,
            connectMs = connectMs,
            ttfbMs = ttfbMs,
            totalMs = totalMs,
            inTok = inTok,
            outTok = outTok,
            cacheReadTok = cacheReadTok,
            cacheWriteTok = cacheWriteTok,
            sseEvents = sseEvents,
            maxGapMs = maxGapMs,
            retries = retries,
            stopReason = stopReason,
            cancelled = cancelled,
            error = sanitize(error),
            reqPreview = sanitize(reqPreview),
            respPreview = sanitize(respPreview)
        )
        netRecords.add(rec)
        if (netRecords.size > MAX_NET_RECORDS) netRecords.removeAt(0)
        val lvl = when {
            rec.cancelled -> DiagLevel.WARN
            rec.isOk() -> DiagLevel.NET
            else -> DiagLevel.ERR
        }
        record(lvl, "NET", rec.formatShort())
        return rec
    }

    @Synchronized
    fun netSnapshot(): List<NetRecord> = netRecords.asReversed().toList()

    @Synchronized
    fun netStatsSummary(): String {
        if (netRecords.isEmpty()) return "Запросов в этой сессии ещё не было"
        val total = netRecords.size
        val okCnt = netRecords.count { it.isOk() }
        val errCnt = netRecords.count { !it.isOk() && !it.cancelled }
        val ttfbList = netRecords.filter { it.ttfbMs > 0L }.map { it.ttfbMs }
        val avgTtfb = if (ttfbList.isNotEmpty()) ttfbList.average().toLong() else 0L
        val spdList = netRecords.map { it.tokPerSec() }.filter { it >= 0.5 }
        val avgSpd = if (spdList.isNotEmpty()) spdList.average() else 0.0
        val cacheReadSum = netRecords.sumOf { it.cacheReadTok.toLong() }
        val maxStall = netRecords.maxOfOrNull { it.maxGapMs } ?: 0L

        val sb = StringBuilder()
        sb.append("Запросов: ").append(total).append(" (✅ ").append(okCnt)
        if (errCnt > 0) sb.append(", ❌ ").append(errCnt)
        sb.append(")")
        if (avgTtfb > 0L) sb.append(" | ср. TTFB: ").append(avgTtfb).append(" мс")
        if (avgSpd >= 0.5) sb.append(String.format(Locale.US, " | ср. скорость: %.1f тк/с", avgSpd))
        if (cacheReadSum > 0L) sb.append(" | CacheRead: ").append(Files.formatTokens(cacheReadSum))
        if (maxStall >= 4000L) sb.append(" | ⚠ макс. пауза SSE: ").append(maxStall / 1000L).append(" с")
        return sb.toString()
    }

    @Synchronized
    fun netHistoryJson(): String {
        val arr = JSONArray()
        for (r in netRecords) arr.put(r.toJson())
        return JSONObject()
            .put("exportedAt", System.currentTimeMillis())
            .put("count", netRecords.size)
            .put("summary", netStatsSummary())
            .put("requests", arr)
            .toString(2)
    }

    /** Считывает системные причины завершения процесса на Android 11+ (ловит OOM, ANR, native crash). */
    fun readSystemExitReasons(c: Context, limit: Int = 5): List<String> {
        if (Build.VERSION.SDK_INT < 30) return emptyList()
        return try {
            val am = c.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
            val list = am.getHistoricalProcessExitReasons(c.packageName, 0, limit)
            val fmt = SimpleDateFormat("dd.MM HH:mm:ss", Locale.US)
            list.map { info ->
                val reason = when (info.reason) {
                    ApplicationExitInfo.REASON_CRASH -> "CRASH (Java/Kotlin)"
                    ApplicationExitInfo.REASON_CRASH_NATIVE -> "CRASH_NATIVE"
                    ApplicationExitInfo.REASON_ANR -> "ANR (зависание UI)"
                    ApplicationExitInfo.REASON_LOW_MEMORY -> "LOW_MEMORY (OOM)"
                    ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE -> "EXCESSIVE_RESOURCES"
                    ApplicationExitInfo.REASON_USER_REQUESTED -> "USER_SWIPE (закрыт вручную)"
                    ApplicationExitInfo.REASON_USER_STOPPED -> "USER_STOPPED"
                    ApplicationExitInfo.REASON_EXIT_SELF -> "EXIT_SELF"
                    ApplicationExitInfo.REASON_SIGNALED -> "SIGNALED"
                    ApplicationExitInfo.REASON_INITIALIZATION_FAILURE -> "INIT_FAILURE"
                    ApplicationExitInfo.REASON_PERMISSION_CHANGE -> "PERMISSION_CHANGE"
                    else -> "CODE_${info.reason}"
                }
                val pssMb = info.pss / 1024L
                val desc = info.description?.replace("\n", " ")?.take(90) ?: ""
                val extra = if (desc.isNotEmpty()) " — $desc" else ""
                "${fmt.format(Date(info.timestamp))} · $reason · PSS ${pssMb}МБ$extra"
            }
        } catch (_: Throwable) {
            emptyList()
        }
    }

    @Synchronized
    fun clear(c: Context? = appCtx) {
        events.clear()
        netRecords.clear()
        UiWatchdog.clear()
        SelfCheck.clear()
        sessionErrorsCount = 0
        reviewedErrorsCount = 0
        reviewedFreezeCount = 0
        lastEndpoint = ""
        lastHttpCode = 0
        lastContentType = ""
        lastReqBytes = 0
        lastReqPreview = ""
        lastRespPreview = ""
        lastError = ""
        lastDurationMs = 0L
        lastSseEventsCount = 0
        lastCacheReadTok = 0
        lastCacheWriteTok = 0
        if (c != null) {
            ioExec.execute {
                try {
                    sessionLogFile(c).delete()
                    prevLogFile(c).delete()
                } catch (_: Throwable) {
                }
            }
        }
        record(DiagLevel.INFO, "DIAG", "Журнал диагностики очищен")
    }

    @Synchronized
    fun clearCrashes(c: Context) {
        try {
            for (f in listCrashFiles(c)) f.delete()
            File(c.applicationContext.filesDir, "last_crash.txt").delete()
            reviewedCrashName = ""
            record(DiagLevel.INFO, "DIAG", "Архив крашей очищен")
        } catch (_: Throwable) {
        }
    }

    private fun maskKey(k: String): String {
        if (k.isEmpty()) return "<ПУСТО>"
        if (k.length <= 10) return "*** (длина ${k.length})"
        return k.take(7) + "…" + k.takeLast(4) + " (длина ${k.length})"
    }

    fun isBatteryUnrestricted(c: Context): Boolean {
        return try {
            val pm = c.getSystemService(Context.POWER_SERVICE) as PowerManager
            pm.isIgnoringBatteryOptimizations(c.packageName)
        } catch (_: Exception) {
            false
        }
    }

    @Synchronized
    fun buildReport(c: Context, chat: Chat?, pending: List<Att> = emptyList(), note: String = ""): String {
        val sb = StringBuilder()
        val pr = Store.effectiveProfile(c, chat)
        val upSec = ((System.currentTimeMillis() - sessionStartMs) / 1000L).coerceAtLeast(0L)
        sb.append("=== CLAUDE CHAT DIAGNOSTIC REPORT ===\n")
        sb.append("Время: ").append(fullTs()).append(" | Аптайм сессии: ").append(upSec).append(" с | Ошибок в сессии: ").append(sessionErrorsCount).append("\n")
        val ver = try { c.packageManager.getPackageInfo(c.packageName, 0).versionName } catch (_: Exception) { "?" }
        sb.append("Версия приложения: $ver\n")
        sb.append("Устройство: ").append(Build.MANUFACTURER).append(" ").append(Build.MODEL)
            .append(" (Android ").append(Build.VERSION.RELEASE).append(", SDK ").append(Build.VERSION.SDK_INT).append(")\n\n")

        sb.append("--- СИСТЕМА, ПАМЯТЬ И ХРАНИЛИЩЕ ---\n")
        val rt = Runtime.getRuntime()
        val usedMb = (rt.totalMemory() - rt.freeMemory()) / (1024 * 1024)
        val maxMb = rt.maxMemory() / (1024 * 1024)
        val nativeMb = Debug.getNativeHeapAllocatedSize() / (1024 * 1024)
        sb.append("Память: JVM ").append(usedMb).append("/").append(maxMb).append(" МБ | Native ").append(nativeMb)
            .append(" МБ | ThumbCache: ").append(ThumbCache.stats()).append("\n")
        sb.append("UI Watchdog (фризы): ").append(UiWatchdog.summary()).append("\n")
        val notifOk = if (Build.VERSION.SDK_INT >= 33) {
            c.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
        } else true
        val battOk = isBatteryUnrestricted(c)
        sb.append("Уведомления: ").append(if (notifOk) "разрешены" else "запрещены")
            .append(" | Батарея без ограничений: ").append(if (battOk) "да" else "нет (Android может усыпить фон)").append("\n")
        val pendingFiles = pending.flatMap { listOf(it.file, it.file + ".orig.zip") }.toSet()
        val st = Store.storageStats(c, pendingFiles)
        val logBytes = (if (sessionLogFile(c).exists()) sessionLogFile(c).length() else 0L) +
            (if (prevLogFile(c).exists()) prevLogFile(c).length() else 0L)
        sb.append("Чаты: ").append(st.chatCount).append(" (").append(ExportHelper.formatBytes(st.chatBytes)).append(")")
            .append(" | Вложения: ").append(st.attCount).append(" (").append(ExportHelper.formatBytes(st.attBytes)).append(")")
            .append(" | Логи: ").append(ExportHelper.formatBytes(logBytes))
        if (st.orphanCount > 0) {
            sb.append(" | Лишних: ").append(st.orphanCount).append(" (").append(ExportHelper.formatBytes(st.orphanBytes)).append(")")
        }
        sb.append("\n")

        val checks = SelfCheck.lastResults()
        if (checks.isNotEmpty()) {
            sb.append("\n--- АВТО-САМОПРОВЕРКА ---\n")
            sb.append(SelfCheck.formatSummary()).append("\n")
            for (ck in checks) sb.append("  ").append(ck.formatLine()).append("\n")
        }

        val freezes = UiWatchdog.snapshot()
        if (freezes.isNotEmpty()) {
            sb.append("\n--- ФРИЗЫ UI WATCHDOG (").append(freezes.size).append(") ---\n")
            for (fr in freezes.take(5)) sb.append("  ").append(fr.formatShort()).append("\n")
        }

        val exits = readSystemExitReasons(c, 4)
        if (exits.isNotEmpty()) {
            sb.append("\n--- СИСТЕМНЫЕ ЗАВЕРШЕНИЯ (Android ExitInfo) ---\n")
            for (ex in exits) sb.append("  • ").append(ex).append("\n")
        }

        val crashes = listCrashFiles(c)
        if (crashes.isNotEmpty()) {
            sb.append("\n--- АРХИВ КРАШЕЙ (всего: ").append(crashes.size).append(") ---\n")
            val latest = crashes.first()
            val preview = try { latest.readText(Charsets.UTF_8).take(1400) } catch (_: Exception) { "" }
            sb.append("Последний (").append(latest.name).append("):\n").append(preview).append("\n")
        }

        sb.append("\n--- ФОНОВЫЙ ДВИЖОК (ChatEngine) ---\n")
        val activeTasks = ChatEngine.allTasks()
        sb.append("Активных генераций: ").append(activeTasks.size).append("\n")
        for (t in activeTasks) {
            sb.append("  • chat=").append(t.chatId).append(" («").append(t.chat.title.take(30))
                .append("»), model=").append(t.model)
                .append(", elapsed=").append(t.elapsedSec()).append("с")
                .append(", status=").append(t.status)
                .append(", text=").append(t.textLength()).append(", think=").append(t.thinkLength()).append("\n")
        }

        sb.append("\n--- ПРОФИЛЬ И НАСТРОЙКИ API ---\n")
        sb.append("Активный профиль: ").append(pr.name).append(" (id=").append(pr.id).append(", всего профилей: ").append(Store.profiles(c).size).append(")\n")
        sb.append("Протокол: ").append(pr.proto.title).append(" | Авторизация: ").append(pr.auth.title).append("\n")
        sb.append("Base URL: ").append(pr.url).append("\n")
        sb.append("API Key: ").append(maskKey(pr.key)).append("\n")
        sb.append("Модель: ").append(pr.model).append(" | Вспомогательная: ").append(pr.auxModel.ifEmpty { "<основная>" }).append("\n")
        val serverModels = Store.modelIds(c, pr)
        sb.append("Модели (").append(serverModels.size).append("): ")
            .append(serverModels.take(15).joinToString(", "))
            .append(if (serverModels.size > 15) " …" else "").append("\n")
        sb.append("Max tokens: ").append(Store.maxTokens(c))
            .append(" | Stream: ").append(Store.stream(c))
            .append(" | Think: ").append(Store.think(c)).append(" (budget=").append(Store.thinkBudget(c)).append(")\n")
        sb.append("Web search: ").append(pr.supportsWeb).append(" | Prompt cache: ").append(pr.supportsCache).append("\n")
        sb.append("Temp: ").append(Store.temp(c).ifEmpty { "<def>" })
            .append(" | Top-P: ").append(Store.topP(c).ifEmpty { "<def>" }).append("\n")
        sb.append("System prompt: ").append(if (Store.system(c).isBlank()) "<нет>" else "${Store.system(c).length} симв.").append("\n")
        sb.append("Токены основные: ").append(Store.tokIn(c)).append(" вх / ").append(Store.tokOut(c)).append(" исх\n")
        sb.append("Токены служебные: ").append(Store.auxTokIn(c)).append(" вх / ").append(Store.auxTokOut(c)).append(" исх\n\n")

        sb.append("--- ТЕКУЩИЙ ЧАТ ---\n")
        if (chat == null) {
            sb.append("Чат не открыт\n")
        } else {
            sb.append("ID: ").append(chat.id).append(", название: «").append(chat.title).append("»\n")
            sb.append("Сообщений: ").append(chat.msgs.size)
                .append(", summary=").append(chat.sumCount).append(" (").append(chat.summary.length).append(" симв.)")
                .append(", devMode=").append(chat.devMode).append(", pinned=").append(chat.pinned).append("\n")
            val dir = Store.attDir(c)
            for ((idx, m) in chat.msgs.withIndex()) {
                val attsDesc = if (m.atts.isEmpty()) "" else {
                    " | вложения: " + m.atts.joinToString { a ->
                        val f = File(dir, a.file)
                        "${a.name} (${a.mime}, exists=${f.exists()}, size=${if (f.exists()) f.length() else 0} B)"
                    }
                }
                val thDesc = if (m.thinking.isEmpty()) "" else ", think=${m.thinking.length}"
                sb.append("  #").append(idx + 1).append(" [").append(m.role).append("]: текст=")
                    .append(m.text.length).append(thDesc).append(" (")
                    .append(m.text.replace("\n", " ").take(60))
                    .append(if (m.text.length > 60) "…" else "").append(")")
                    .append(attsDesc).append("\n")
            }
        }
        if (pending.isNotEmpty()) {
            val dir = Store.attDir(c)
            sb.append("Ожидающие вложения (").append(pending.size).append("): ")
                .append(pending.joinToString { a ->
                    val f = File(dir, a.file)
                    "${a.name} (${if (f.exists()) f.length() else 0} B)"
                }).append("\n")
        }
        if (note.isNotEmpty()) sb.append("Уведомление на экране: ").append(note).append("\n")
        if (netRecords.isNotEmpty()) {
            sb.append("\n--- СЕТЕВОЙ И SSE-ИНСПЕКТОР (").append(netRecords.size).append(") ---\n")
            sb.append(netStatsSummary()).append("\n")
            for (nr in netRecords.takeLast(10).asReversed()) {
                sb.append("  ").append(nr.formatShort()).append("\n")
            }
        }
        sb.append("\n--- ПОСЛЕДНИЙ HTTP-ЗАПРОС ---\n")
        sb.append("Endpoint: ").append(lastEndpoint.ifEmpty { "<не выполнялся>" }).append("\n")
        sb.append("HTTP: ").append(lastHttpCode).append(" | Content-Type: ").append(lastContentType.ifEmpty { "<нет>" }).append("\n")
        sb.append("Размер: ").append(lastReqBytes).append(" Б | Время: ").append(lastDurationMs).append(" мс | SSE: ").append(lastSseEventsCount)
        if (lastCacheReadTok > 0 || lastCacheWriteTok > 0) {
            sb.append(" | Cache R/W: ").append(lastCacheReadTok).append("/").append(lastCacheWriteTok)
        }
        sb.append("\n")
        if (lastError.isNotEmpty()) sb.append("Ошибка: ").append(lastError).append("\n")
        if (lastReqPreview.isNotEmpty()) sb.append("Запрос: ").append(lastReqPreview).append("\n")
        if (lastRespPreview.isNotEmpty()) sb.append("Ответ/ошибка:\n").append(sanitize(lastRespPreview)).append("\n")
        sb.append("\n--- ЖУРНАЛ СОБЫТИЙ (${events.size}) ---\n")
        if (events.isEmpty()) sb.append("<пусто>\n") else for (e in events) sb.append(e.formatLine()).append("\n")
        sb.append("=== END OF REPORT ===\n")
        return sanitize(sb.toString())
    }

    /** Помечает текущие ошибки, краши и фризы как просмотренные, чтобы убрать индикатор с кнопки 🐞. */
    @Synchronized
    fun markReviewed(c: Context) {
        reviewedErrorsCount = sessionErrorsCount
        reviewedFreezeCount = UiWatchdog.count()
        reviewedCrashName = listCrashFiles(c).firstOrNull()?.name ?: ""
    }

    /** Возвращает статус индикатора проблем для иконки 🐞 в шапке чата. */
    @Synchronized
    fun healthState(c: Context): DiagHealth {
        val latestCrash = listCrashFiles(c).firstOrNull()?.name ?: ""
        val hasNewCrash = latestCrash.isNotEmpty() && latestCrash != reviewedCrashName
        val hasNewErr = sessionErrorsCount > reviewedErrorsCount
        if (hasNewCrash || hasNewErr) return DiagHealth.ERR
        val hasNewFreeze = UiWatchdog.count() > reviewedFreezeCount
        if (hasNewFreeze) return DiagHealth.WARN
        return DiagHealth.OK
    }

    /**
     * Компактный «Умный отчёт для ИИ» (~3-6 КБ): только ключевые метрики, ошибки,
     * сбои сети/SSE, краш, фризы и последние релевантные события — без воды и утечек ключей.
     */
    @Synchronized
    fun buildAiSummary(c: Context, chat: Chat?, pending: List<Att> = emptyList(), note: String = ""): String {
        val sb = StringBuilder()
        val pr = Store.effectiveProfile(c, chat)
        val ver = try { c.packageManager.getPackageInfo(c.packageName, 0).versionName } catch (_: Exception) { "?" }
        val upSec = ((System.currentTimeMillis() - sessionStartMs) / 1000L).coerceAtLeast(0L)
        val rt = Runtime.getRuntime()
        val usedMb = (rt.totalMemory() - rt.freeMemory()) / (1024 * 1024)
        val maxMb = rt.maxMemory() / (1024 * 1024)
        val nativeMb = Debug.getNativeHeapAllocatedSize() / (1024 * 1024)
        val notifOk = if (Build.VERSION.SDK_INT >= 33) {
            c.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
        } else true
        val battOk = isBatteryUnrestricted(c)

        sb.append("=== CLAUDE CHAT AI-DIAG SUMMARY ===\n")
        sb.append("App: v").append(ver).append(" | Android ").append(Build.VERSION.RELEASE)
            .append(" (SDK ").append(Build.VERSION.SDK_INT).append(") | ")
            .append(Build.MANUFACTURER).append(" ").append(Build.MODEL).append("\n")
        sb.append("Session: ").append(upSec).append("s | Errors: ").append(sessionErrorsCount)
            .append(" | Heap: ").append(usedMb).append("/").append(maxMb).append("MB, Native: ").append(nativeMb).append("MB")
            .append(" | Freezes: ").append(UiWatchdog.summary()).append("\n")
        sb.append("BG Rights: notif=").append(notifOk).append(", batteryUnrestricted=").append(battOk)
            .append(" | ActiveTasks: ").append(ChatEngine.activeCount()).append("\n")
        sb.append("API: ").append(pr.name).append(" [").append(pr.proto.id).append("/").append(pr.auth.id).append("]")
            .append(" | URL=").append(pr.url).append(" | Model=").append(pr.model)
            .append(" | Key=").append(maskKey(pr.key))
            .append(" | Stream=").append(Store.stream(c)).append(", Think=").append(Store.think(c)).append("\n")

        if (chat != null) {
            sb.append("Chat: id=").append(chat.id).append(", msgs=").append(chat.msgs.size)
                .append(", sum=").append(chat.sumCount).append(", dev=").append(chat.devMode)
                .append(", pending=").append(pending.size).append("\n")
        }
        if (note.isNotEmpty()) sb.append("UI Notice: ").append(note.take(200)).append("\n")

        // Авто-самопроверка
        val checks = SelfCheck.lastResults()
        if (checks.isNotEmpty()) {
            sb.append("\n[SelfCheck] ").append(SelfCheck.formatSummary()).append("\n")
            for (ck in checks) {
                if (ck.status != CheckStatus.PASS) {
                    sb.append("  ").append(ck.formatLine()).append("\n")
                }
            }
        }

        // Последний краш (компактно)
        val crashes = listCrashFiles(c)
        if (crashes.isNotEmpty()) {
            val latest = crashes.first()
            val lines = try { latest.readLines(Charsets.UTF_8) } catch (_: Exception) { emptyList() }
            val place = lines.firstOrNull { it.startsWith("Место:") } ?: latest.name
            val stackHead = lines.dropWhile { !it.startsWith("--- STACKTRACE ---") }.drop(1).take(10)
            sb.append("\n[Latest Crash: ").append(latest.name).append(" (total ").append(crashes.size).append(")]\n")
            sb.append("  ").append(place).append("\n")
            for (sl in stackHead) sb.append("  ").append(sl).append("\n")
        }

        // Фризы UI
        val freezes = UiWatchdog.snapshot()
        if (freezes.isNotEmpty()) {
            sb.append("\n[UI Freezes: ").append(freezes.size).append("]\n")
            for (fr in freezes.take(3)) sb.append("  ").append(fr.formatShort()).append("\n")
        }

        // Системные выходы (только ненормальные + последний)
        val exits = readSystemExitReasons(c, 3)
        if (exits.isNotEmpty()) {
            sb.append("\n[Android ExitInfo]\n")
            for (ex in exits) sb.append("  • ").append(ex).append("\n")
        }

        // Сеть
        if (netRecords.isNotEmpty()) {
            sb.append("\n[Network] ").append(netStatsSummary()).append("\n")
            for (nr in netRecords.takeLast(6).asReversed()) {
                sb.append("  ").append(nr.formatShort()).append("\n")
            }
        }

        if (lastError.isNotEmpty()) {
            sb.append("\n[Last Error]\n").append(lastError.take(900)).append("\n")
        }
        if (lastHttpCode !in 200..299 && lastRespPreview.isNotEmpty()) {
            sb.append("\n[Last Error Body]\n").append(lastRespPreview.take(600)).append("\n")
        }

        // Последние ключевые события (приоритет ERR/WRN + хвост лога)
        val errs = events.filter { it.level == DiagLevel.ERR || it.level == DiagLevel.WARN }.takeLast(12)
        val tail = events.takeLast(20)
        val combined = LinkedHashSet<DiagEvent>()
        combined.addAll(errs)
        combined.addAll(tail)
        val sortedEv = combined.sortedBy { it.tsMs }
        if (sortedEv.isNotEmpty()) {
            sb.append("\n[Key Events: ").append(sortedEv.size).append(" / ").append(events.size).append("]\n")
            for (ev in sortedEv) sb.append(ev.formatLine()).append("\n")
        }

        sb.append("=== END AI-DIAG SUMMARY ===\n")
        return sanitize(sb.toString())
    }

    /**
     * Записывает полный санитизированный диагностический ZIP-архив:
     * ai_summary.txt, full_report.txt, net_history.json, self_check.txt, freezes.txt, session.log и crashes/.
     */
    @Synchronized
    fun writeBundleZip(
        c: Context,
        chat: Chat?,
        pending: List<Att>,
        note: String,
        out: OutputStream
    ): Int {
        var count = 0
        fun addText(zos: ZipOutputStream, name: String, content: String) {
            if (content.isEmpty()) return
            zos.putNextEntry(ZipEntry(name))
            zos.write(sanitize(content).toByteArray(Charsets.UTF_8))
            zos.closeEntry()
            count++
        }

        ZipOutputStream(out).use { zos ->
            addText(zos, "ai_summary.txt", buildAiSummary(c, chat, pending, note))
            addText(zos, "full_report.txt", buildReport(c, chat, pending, note))
            addText(zos, "net_history.json", netHistoryJson())

            val checks = SelfCheck.lastResults()
            if (checks.isNotEmpty()) {
                addText(zos, "self_check.txt", SelfCheck.formatFull())
            }

            val freezes = UiWatchdog.snapshot()
            if (freezes.isNotEmpty()) {
                val fTxt = freezes.joinToString("\n\n====================\n\n") { it.formatDetail() }
                addText(zos, "freezes.txt", fTxt)
            }

            val curLog = sessionLogFile(c)
            if (curLog.exists() && curLog.length() > 0L) {
                try { addText(zos, "session.log", curLog.readText(Charsets.UTF_8)) } catch (_: Exception) {}
            }
            val prevLog = prevLogFile(c)
            if (prevLog.exists() && prevLog.length() > 0L) {
                try { addText(zos, "session.prev.log", prevLog.readText(Charsets.UTF_8)) } catch (_: Exception) {}
            }

            for (cf in listCrashFiles(c)) {
                try {
                    val txt = cf.readText(Charsets.UTF_8)
                    if (txt.isNotEmpty()) addText(zos, "crashes/${cf.name}", txt)
                } catch (_: Exception) {
                }
            }
        }
        return count
    }
}
