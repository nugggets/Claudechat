package com.nugggets.claudechat

import android.content.Context
import android.os.Handler
import android.os.Looper
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArraySet

/**
 * Центральный движок генерации, полностью отвязанный от экранов Activity.
 * Позволяет выходить из чата, открывать историю, создавать новые чаты, сворачивать приложение
 * и даже вести генерацию в нескольких чатах параллельно без обрыва ответа.
 */
object ChatEngine {
    interface Listener {
        fun onChatUpdated(chatId: String, structural: Boolean) {}
        fun onStatusChanged(chatId: String) {}
        fun onEngineStateChanged() {}
    }

    data class ActiveSummary(
        val count: Int,
        val firstChatId: String,
        val title: String,
        val subtitle: String
    )

    class GenTask(
        val chatId: String,
        val chat: Chat,
        val msg: Msg,
        val req: Req,
        val model: String,
        val startTimeMs: Long = System.currentTimeMillis()
    ) {
        @Volatile var status: String = "Подготовка запроса…"
        @Volatile var uiPending: Boolean = false
        @Volatile var lastSaveMs: Long = startTimeMs
        private val accLock = Any()
        private val accText = StringBuilder()
        private val accThink = StringBuilder()

        fun appendText(chunk: String) {
            synchronized(accLock) { accText.append(chunk) }
        }

        fun appendThink(chunk: String) {
            synchronized(accLock) { accThink.append(chunk) }
        }

        fun snapshot(): Pair<String, String> = synchronized(accLock) {
            accText.toString() to accThink.toString()
        }

        fun textLength(): Int = synchronized(accLock) { accText.length }
        fun thinkLength(): Int = synchronized(accLock) { accThink.length }

        fun elapsedSec(): Long = ((System.currentTimeMillis() - startTimeMs) / 1000L).coerceAtLeast(0L)
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private val tasks = ConcurrentHashMap<String, GenTask>()
    private val notes = ConcurrentHashMap<String, String>()
    private val listeners = CopyOnWriteArraySet<Listener>()

    fun addListener(l: Listener) {
        listeners.add(l)
    }

    fun removeListener(l: Listener) {
        listeners.remove(l)
    }

    fun isGenerating(chatId: String): Boolean = tasks.containsKey(chatId)
    fun activeCount(): Int = tasks.size
    fun taskOf(chatId: String): GenTask? = tasks[chatId]
    fun activeChat(chatId: String): Chat? = tasks[chatId]?.chat
    fun allTasks(): List<GenTask> = tasks.values.sortedBy { it.startTimeMs }

    fun otherActiveTask(excludeChatId: String): GenTask? =
        tasks.values.firstOrNull { it.chatId != excludeChatId }

    fun peekNote(chatId: String): String = notes[chatId] ?: ""
    fun setNote(chatId: String, text: String) {
        if (text.isEmpty()) notes.remove(chatId) else notes[chatId] = text
    }
    fun clearNote(chatId: String) {
        notes.remove(chatId)
    }

    fun activeSummary(): ActiveSummary {
        val list = allTasks()
        if (list.isEmpty()) {
            return ActiveSummary(0, "", "Claude Chat", "Завершение…")
        }
        val first = list.first()
        val sec = first.elapsedSec()
        return if (list.size == 1) {
            val chatTitle = first.chat.title.ifBlank { "Чат" }.take(34)
            ActiveSummary(
                count = 1,
                firstChatId = first.chatId,
                title = "$chatTitle · $sec с",
                subtitle = first.status
            )
        } else {
            ActiveSummary(
                count = list.size,
                firstChatId = first.chatId,
                title = "Генерация в ${list.size} чатах · $sec с",
                subtitle = "${first.chat.title.take(24)}: ${first.status}"
            )
        }
    }

    private fun notifyChatUpdated(chatId: String, structural: Boolean) {
        val notify = {
            for (l in listeners) l.onChatUpdated(chatId, structural)
        }
        if (Looper.myLooper() == Looper.getMainLooper()) notify() else mainHandler.post(notify)
    }

    private fun notifyStatus(chatId: String) {
        val notify = {
            for (l in listeners) l.onStatusChanged(chatId)
        }
        if (Looper.myLooper() == Looper.getMainLooper()) notify() else mainHandler.post(notify)
    }

    private fun notifyEngineState() {
        val notify = {
            for (l in listeners) l.onEngineStateChanged()
        }
        if (Looper.myLooper() == Looper.getMainLooper()) notify() else mainHandler.post(notify)
    }

    fun stop(context: Context, chatId: String) {
        val t = tasks[chatId] ?: return
        Diag.bg("Остановка генерации chat=$chatId (elapsed=${t.elapsedSec()}с)")
        t.status = "Остановка…"
        t.req.cancel()
        notifyStatus(chatId)
        GenService.sync(context.applicationContext, force = true)
    }

    fun stopAll(context: Context) {
        for (t in tasks.values) {
            t.status = "Остановка…"
            t.req.cancel()
        }
        notifyEngineState()
        GenService.sync(context.applicationContext, force = true)
    }

    /**
     * Запускает фоновую генерацию ответа для указанного чата.
     * Должен вызываться на главном потоке.
     */
    fun start(context: Context, chat: Chat): Boolean {
        if (tasks.containsKey(chat.id)) return false
        val app = context.applicationContext
        clearNote(chat.id)

        val now = System.currentTimeMillis()
        chat.updated = now
        val pr = Store.effectiveProfile(app, chat)

        val full = chat.msgs
            .filter { it.text.isNotEmpty() || it.atts.isNotEmpty() }
            .map { Msg(it.role, it.text, it.atts.toMutableList()) }

        var history: List<Msg> = full
        var sumBlock = ""
        if (chat.summary.isNotBlank() && chat.sumCount in 1 until full.size) {
            val keptAtts = full.subList(0, chat.sumCount).flatMap { it.atts }
            val rest = full.drop(chat.sumCount)
            history = if (keptAtts.isNotEmpty()) {
                listOf(Msg("user", "(Вложения из начала разговора)", keptAtts.toMutableList())) + rest
            } else rest
            sumBlock = "\n\nКраткое содержание начала этого разговора (старые сообщения убраны ради экономии контекста):\n" + chat.summary
        }

        val devMode = chat.devMode || Builder.findBaseZipFile(Store.attDir(app), chat) != null
        val activeModel = chat.modelOverride.ifBlank { pr.model }
        val lastUser = full.lastOrNull { it.role == "user" }
        val tuned = AiTuner.resolveForRequest(app, chat, pr, activeModel, lastUser, devMode)

        val rawUserSys = if (chat.sys.isNotBlank()) chat.sys else Store.system(app)
        val userSys = if (tuned.dropDefaultSystem) "" else rawUserSys
        val today = SimpleDateFormat("EEEE, d MMMM yyyy", Locale("ru")).format(Date())
        val dateLine = "Текущая дата: $today."
        val prof = Store.profile(app).trim()
        val memText = Store.mem(app).trim()
        val profBlock = (if (prof.isEmpty()) "" else "\n\nЧто нужно знать о собеседнике (учитывай это, не пересказывай без необходимости):\n" + prof) +
            (if (memText.isEmpty()) "" else "\n\nПамять о собеседнике (заметки из прошлых разговоров; используй к месту, не упоминай без необходимости):\n" + memText)
        val devBlock = if (devMode) "\n\n" + Builder.DEV_SYSTEM_ADDON.trim() else ""
        val fullSys = if (userSys.isBlank()) {
            (profBlock + sumBlock + devBlock).trim()
        } else {
            dateLine + "\n\n" + userSys + profBlock + sumBlock + devBlock
        }

        val cfg = Cfg(
            url = pr.url,
            key = pr.key,
            model = activeModel,
            maxTokens = tuned.maxTokens,
            system = fullSys,
            proto = pr.proto,
            auth = pr.auth,
            stream = Store.stream(app),
            temp = tuned.temp,
            topP = tuned.topP,
            web = pr.supportsWeb,
            think = tuned.think,
            thinkBudget = tuned.thinkBudget,
            cache = pr.supportsCache && pr.proto == ApiProto.ANTHROPIC,
            extraHeaders = pr.extraHeaders
        )

        val msg = Msg(
            role = "assistant",
            text = "",
            model = activeModel,
            tuneBadge = tuned.badge,
            tuneExplain = tuned.explanation
        )
        chat.msgs.add(msg)
        val req = Req(cfg, Store.attDir(app))
        val task = GenTask(chat.id, chat, msg, req, activeModel, now)
        task.status = "${tuned.statusPrefix} · Подготовка…"
        tasks[chat.id] = task
        Diag.bg("Старт задачи chat=${chat.id}, model=$activeModel, tune=${tuned.badge}, temp=${tuned.temp}, max=${tuned.maxTokens}, think=${tuned.think}")

        Store.saveAsync(app, chat)
        GenService.sync(app, force = true)
        notifyEngineState()
        notifyChatUpdated(chat.id, structural = true)

        Thread({
            runWorker(app, task, pr, cfg, history)
        }, "ChatGen-${chat.id.takeLast(6)}").start()

        return true
    }

    private fun runWorker(
        app: Context,
        task: GenTask,
        pr: ApiProfile,
        cfg: Cfg,
        history: List<Msg>
    ) {
        var res: Res? = null
        var err: String? = null

        fun scheduleUi() {
            if (!task.uiPending) {
                task.uiPending = true
                mainHandler.postDelayed({
                    task.uiPending = false
                    if (tasks[task.chatId] === task) {
                        val (snapT, snapTh) = task.snapshot()
                        task.msg.text = snapT
                        task.msg.thinking = snapTh
                        val tNow = System.currentTimeMillis()
                        if (tNow - task.lastSaveMs >= 5000L && (snapT.isNotEmpty() || snapTh.isNotEmpty())) {
                            task.lastSaveMs = tNow
                            Store.saveAsync(app, task.chat)
                        }
                        notifyChatUpdated(task.chatId, structural = false)
                    }
                }, 80)
            }
            GenService.sync(app, force = false)
        }

        try {
            res = task.req.run(
                history = history,
                onStatus = { st ->
                    task.status = st
                    notifyStatus(task.chatId)
                    GenService.sync(app, force = false)
                },
                onThinking = { th ->
                    task.appendThink(th)
                    scheduleUi()
                },
                onDelta = { d ->
                    task.appendText(d)
                    scheduleUi()
                }
            )
        } catch (e: ApiError) {
            err = e.message
        } catch (e: Exception) {
            err = "Ошибка: " + (e.message ?: e.javaClass.simpleName)
        }

        val (finalText, finalThink) = task.snapshot()
        val e2 = err
        val r2 = res
        val stopped = task.req.cancelled
        val elapsed = System.currentTimeMillis() - task.startTimeMs

        mainHandler.post {
            task.msg.text = finalText
            task.msg.thinking = finalThink
            task.msg.elapsedMs = elapsed
            if (r2 != null) {
                task.msg.inTok = r2.inTok
                task.msg.outTok = r2.outTok
                task.msg.stopReason = r2.stop
                task.chat.totalInTok += r2.inTok
                task.chat.totalOutTok += r2.outTok
            }

            var notice = ""
            if (e2 != null) {
                notice = e2
            } else if (finalText.isEmpty() && finalThink.isEmpty()) {
                notice = if (stopped) {
                    "Остановлено пользователем."
                } else {
                    "Сервер вернул пустой ответ. Проверьте выбранную модель («${cfg.model}») и протокол в настройках."
                }
            } else if (r2 != null && (r2.stop == "max_tokens" || r2.stop == "length")) {
                notice = "Ответ обрезан: достигнут лимит токенов ответа. Увеличьте «Макс. токенов ответа» в настройках."
            }

            if (finalText.isEmpty() && finalThink.isEmpty()) {
                task.chat.msgs.remove(task.msg)
            }

            setNote(task.chatId, notice)
            if (r2 != null) Store.addTokens(app, r2.inTok, r2.outTok, aux = false)
            task.chat.updated = System.currentTimeMillis()
            Store.save(app, task.chat)

            tasks.remove(task.chatId)
            Diag.bg("Завершение задачи chat=${task.chatId}: elapsed=${elapsed}мс, text=${finalText.length}, think=${finalThink.length}, err=${e2?.take(80) ?: "нет"}, left=${tasks.size}")
            GenService.sync(app, force = true)
            notifyEngineState()
            notifyChatUpdated(task.chatId, structural = true)

            if (e2 == null && finalText.isNotEmpty()) {
                val auxCfg = Cfg(
                    url = pr.url,
                    key = pr.key,
                    model = pr.effectiveAuxModel(),
                    maxTokens = 48,
                    system = "",
                    proto = pr.proto,
                    auth = pr.auth,
                    stream = false,
                    extraHeaders = pr.extraHeaders
                )
                if (Store.autoTitle(app) && task.chat.msgs.size == 2) {
                    genTitle(app, auxCfg, task.chat.msgs[0].text, finalText, task.chatId)
                }
                if (Store.autoMem(app) && task.chat.msgs.size >= 2) {
                    val lastUser = task.chat.msgs[task.chat.msgs.size - 2]
                    if (lastUser.role == "user" && lastUser.text.length >= 15) {
                        updateMemory(app, auxCfg, lastUser.text, finalText)
                    }
                }
                if (Store.autoCompress(app)) {
                    compressIfNeeded(app, auxCfg, task.chat)
                }
            }
        }
    }

    private fun genTitle(app: Context, baseCfg: Cfg, user: String, answer: String, chatId: String) {
        Thread {
            try {
                val sys = "Придумай короткое название чата (2-5 слов) по первому сообщению и ответу. " +
                    "Язык названия совпадает с языком сообщения. Выведи только название: без кавычек, без точки, без пояснений."
                val c2 = Cfg(baseCfg.url, baseCfg.key, baseCfg.model, 48, sys, baseCfg.proto, baseCfg.auth, false, extraHeaders = baseCfg.extraHeaders)
                val sb = StringBuilder()
                val res = Req(c2).run(listOf(Msg("user", "Сообщение: " + user.take(400) + "\n\nОтвет: " + answer.take(400)))) { sb.append(it) }
                Store.addTokens(app, res.inTok, res.outTok, aux = true)
                val t = sb.toString().trim().trim('"', '«', '»', '.').replace("\n", " ").take(50)
                if (t.isNotEmpty()) {
                    mainHandler.post {
                        val target = activeChat(chatId) ?: Store.load(app, chatId)
                        if (target != null) {
                            target.title = t
                            Store.saveAsync(app, target)
                            notifyChatUpdated(chatId, structural = true)
                        }
                    }
                }
            } catch (_: Exception) {
            }
        }.start()
    }

    private fun updateMemory(app: Context, baseCfg: Cfg, user: String, answer: String) {
        Thread {
            try {
                val old = Store.mem(app).trim()
                val sys = "Ты ведёшь краткую память о собеседнике для ассистента. Тебе дают текущие заметки и последний обмен репликами. " +
                    "Если в сообщении человека есть устойчивые факты о нём (имя, профессия, проекты, предпочтения в ответах, важные обстоятельства), " +
                    "выведи ОБНОВЛЁННЫЕ заметки целиком: короткие строки, по одной мысли на строку, не больше 40 строк, без повторов; " +
                    "противоречащие старые записи замени новыми. Не запоминай разовые просьбы, содержимое файлов, секреты, пароли, ключи. " +
                    "Если ничего нового запоминать не нужно, выведи ровно одно слово NONE. Выводи только заметки или NONE, без пояснений."
                val c2 = Cfg(baseCfg.url, baseCfg.key, baseCfg.model, 1200, sys, baseCfg.proto, baseCfg.auth, false, extraHeaders = baseCfg.extraHeaders)
                val msg = "Текущие заметки:\n" + (if (old.isEmpty()) "(пусто)" else old) +
                    "\n\nСообщение человека:\n" + user.take(1500) + "\n\nОтвет ассистента (для контекста):\n" + answer.take(600)
                val sb = StringBuilder()
                val res = Req(c2).run(listOf(Msg("user", msg))) { sb.append(it) }
                Store.addTokens(app, res.inTok, res.outTok, aux = true)
                val t = sb.toString().trim()
                if (t.isNotEmpty() && !t.equals("NONE", true) && !t.startsWith("NONE")) {
                    val clean = t.lines().map { it.trim() }.filter { it.isNotEmpty() }.take(40).joinToString("\n").take(3000)
                    Store.updateMemText(app, clean)
                }
            } catch (_: Exception) {
            }
        }.start()
    }

    private fun compressIfNeeded(app: Context, baseCfg: Cfg, chat: Chat) {
        val chatId = chat.id
        val full = chat.msgs
            .filter { it.text.isNotEmpty() || it.atts.isNotEmpty() }
            .map { Msg(it.role, it.text, it.atts.toMutableList()) }
        val start = if (chat.sumCount in 0..full.size) chat.sumCount else 0
        val unsummarized = full.drop(start)
        val chars = unsummarized.sumOf { it.text.length }
        if (chars < 30000 || unsummarized.size < 10) return
        var keepFrom = full.size - 6
        while (keepFrom < full.size && full[keepFrom].role != "user") keepFrom++
        if (keepFrom <= start + 2 || keepFrom >= full.size) return
        val toSum = full.subList(start, keepFrom)
        val oldSummary = chat.summary
        Thread {
            try {
                val sys = "Ты сжимаешь начало разговора в краткое содержание для самого себя, чтобы продолжить беседу без потери смысла. " +
                    "Сохрани: о чём договорились, принятые решения, важные факты о человеке и задаче, имена файлов, функций и версий, " +
                    "текущее состояние работы и нерешённые вопросы. Пиши плотно, по пунктам, не больше 900 слов, на языке разговора. " +
                    "Выводи только содержание, без вступлений."
                val c2 = Cfg(baseCfg.url, baseCfg.key, baseCfg.model, 2500, sys, baseCfg.proto, baseCfg.auth, false, extraHeaders = baseCfg.extraHeaders)
                val sb0 = StringBuilder()
                if (oldSummary.isNotBlank()) sb0.append("Прежнее краткое содержание:\n").append(oldSummary).append("\n\n")
                sb0.append("Новая часть разговора:\n")
                var budget = 24000
                for (m in toSum) {
                    if (budget <= 0) break
                    val line = (if (m.role == "user") "Человек: " else "Ассистент: ") + m.text.take(3000) + "\n\n"
                    sb0.append(line)
                    budget -= line.length
                }
                val out = StringBuilder()
                val res = Req(c2).run(listOf(Msg("user", sb0.toString()))) { out.append(it) }
                Store.addTokens(app, res.inTok, res.outTok, aux = true)
                val s = out.toString().trim()
                if (s.length > 80) {
                    mainHandler.post {
                        if (!isGenerating(chatId)) {
                            val target = Store.load(app, chatId)
                            if (target != null) {
                                target.summary = s.take(8000)
                                target.sumCount = keepFrom
                                Store.saveAsync(app, target)
                            }
                        }
                    }
                }
            } catch (_: Exception) {
            }
        }.start()
    }
}
