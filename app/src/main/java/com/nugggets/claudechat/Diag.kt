package com.nugggets.claudechat

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.PowerManager
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Сбор диагностики: кольцевой журнал событий, HTTP/SSE-метрики, кэш промптов,
 * фоновые задачи, состояние памяти, хранилища и разрешений Android.
 */
object Diag {
    private const val MAX_EVENTS = 180
    private val events = ArrayList<String>()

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

    private fun ts(): String = SimpleDateFormat("HH:mm:ss.SSS", Locale.US).format(Date())

    @Synchronized
    fun log(msg: String) {
        val line = "[${ts()}] $msg"
        events.add(line)
        if (events.size > MAX_EVENTS) events.removeAt(0)
    }

    @Synchronized
    fun logErr(where: String, t: Throwable) {
        val sw = StringWriter()
        t.printStackTrace(PrintWriter(sw))
        val trace = sw.toString().trim().take(1200)
        lastError = "$where: ${t.javaClass.simpleName}: ${t.message}\n$trace"
        log("ERROR in $where: ${t.javaClass.simpleName}: ${t.message}")
    }

    @Volatile private var handlerInstalled = false

    fun installCrashHandler(c: Context) {
        if (handlerInstalled) return
        handlerInstalled = true
        val app = c.applicationContext
        val prev = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, ex ->
            try {
                saveCrash(app, "Uncaught[${thread.name}]", ex)
            } catch (_: Throwable) {
            }
            prev?.uncaughtException(thread, ex)
        }
    }

    fun saveCrash(c: Context, where: String, t: Throwable) {
        try {
            val sw = StringWriter()
            t.printStackTrace(PrintWriter(sw))
            val text = "[${ts()}] $where\n${sw.toString().take(4000)}"
            File(c.applicationContext.filesDir, "last_crash.txt").writeText(text, Charsets.UTF_8)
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

    @Synchronized
    fun clear() {
        events.clear()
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
        log("Журнал диагностики очищен")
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
        val fmt = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US)
        val pr = Store.effectiveProfile(c, chat)
        sb.append("=== CLAUDE CHAT DIAGNOSTIC REPORT ===\n")
        sb.append("Время: ").append(fmt.format(Date())).append("\n")
        val ver = try { c.packageManager.getPackageInfo(c.packageName, 0).versionName } catch (_: Exception) { "?" }
        sb.append("Версия приложения: $ver\n")
        sb.append("Устройство: ").append(Build.MANUFACTURER).append(" ").append(Build.MODEL)
            .append(" (Android ").append(Build.VERSION.RELEASE).append(", SDK ").append(Build.VERSION.SDK_INT).append(")\n\n")

        sb.append("--- СИСТЕМА, ПАМЯТЬ И ХРАНИЛИЩЕ ---\n")
        val rt = Runtime.getRuntime()
        val usedMb = (rt.totalMemory() - rt.freeMemory()) / (1024 * 1024)
        val maxMb = rt.maxMemory() / (1024 * 1024)
        sb.append("JVM Heap: ").append(usedMb).append(" / ").append(maxMb).append(" МБ")
            .append(" | ThumbCache: ").append(ThumbCache.stats()).append("\n")
        val notifOk = if (Build.VERSION.SDK_INT >= 33) {
            c.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
        } else true
        val battOk = isBatteryUnrestricted(c)
        sb.append("Уведомления: ").append(if (notifOk) "разрешены" else "запрещены")
            .append(" | Батарея без ограничений: ").append(if (battOk) "да" else "нет (Android может усыпить фон)").append("\n")
        val pendingFiles = pending.flatMap { listOf(it.file, it.file + ".orig.zip") }.toSet()
        val st = Store.storageStats(c, pendingFiles)
        sb.append("Чаты: ").append(st.chatCount).append(" (").append(ExportHelper.formatBytes(st.chatBytes)).append(")")
            .append(" | Вложения: ").append(st.attCount).append(" (").append(ExportHelper.formatBytes(st.attBytes)).append(")")
        if (st.orphanCount > 0) {
            sb.append(" | Лишних: ").append(st.orphanCount).append(" (").append(ExportHelper.formatBytes(st.orphanBytes)).append(")")
        }
        sb.append("\n\n--- ФОНОВЫЙ ДВИЖОК (ChatEngine) ---\n")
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
        if (lastRespPreview.isNotEmpty()) sb.append("Ответ/ошибка:\n").append(lastRespPreview).append("\n")
        sb.append("\n--- ЖУРНАЛ СОБЫТИЙ (${events.size}) ---\n")
        if (events.isEmpty()) sb.append("<пусто>\n") else for (e in events) sb.append(e).append("\n")
        sb.append("=== END OF REPORT ===\n")
        return sb.toString()
    }
}
