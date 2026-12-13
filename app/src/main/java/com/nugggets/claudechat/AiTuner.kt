package com.nugggets.claudechat

import android.content.Context

/** Понятные режимы работы ИИ без технических терминов. */
enum class AiPresetMode(
    val id: String,
    val title: String,
    val shortDesc: String,
    val icon: IconId
) {
    BALANCED("balanced", "Баланс", "На каждый день: точно и живо", IconId.SPARK),
    CODING("coding", "Код и логика", "Минимум ошибок и фантазий", IconId.TERMINAL),
    ANALYSIS("analysis", "Глубокий анализ", "Сложные задачи и рассуждения", IconId.CHART),
    CREATIVE("creative", "Тексты и идеи", "Живой стиль и креативность", IconId.EDIT),
    UNCENSORED("uncensored", "Свободный", "Без лишних инструкций и рамок", IconId.SUN),
    FAST("fast", "Быстро и экономно", "Меньше расход токенов", IconId.LAYERS);

    companion object {
        fun fromId(id: String?): AiPresetMode =
            values().firstOrNull { it.id.equals(id, true) } ?: BALANCED
    }
}

/** Автоматически определённые особенности выбранной модели и сервера. */
data class ModelTraits(
    val family: String,
    val isOfficialAnthropic: Boolean,
    val isLocal: Boolean,
    val supportsAnthropicThinking: Boolean,
    val isBuiltInReasoning: Boolean,
    val isUncensoredModel: Boolean,
    val maxSafeTokens: Int
)

/** Одно понятное объяснение, почему выбран конкретный параметр. */
data class TuneReason(
    val param: String,
    val value: String,
    val explanation: String
)

/** Готовый план автоподбора настроек с объяснением каждого шага. */
data class TunePlan(
    val mode: AiPresetMode,
    val traits: ModelTraits,
    val maxTokens: Int,
    val temp: String,
    val topP: String,
    val stream: Boolean,
    val supportsCache: Boolean,
    val supportsWeb: Boolean,
    val think: Boolean,
    val thinkBudget: Int,
    val auxModel: String,
    val autoTitle: Boolean,
    val autoCompress: Boolean,
    val autoMem: Boolean,
    val suggestedSystem: String?, // null = не трогать текущую инструкцию пользователя
    val reasons: List<TuneReason>
) {
    fun formatExplanation(): String {
        val sb = StringBuilder()
        sb.append("Режим: ").append(mode.title).append(" — ").append(mode.shortDesc).append("\n")
        sb.append("Определено: ").append(traits.family).append("\n\n")
        for (r in reasons) {
            sb.append("• ").append(r.param).append(" → ").append(r.value).append("\n")
            sb.append("  ").append(r.explanation).append("\n\n")
        }
        return sb.toString().trimEnd()
    }
}

/**
 * Умный автоподборщик настроек ИИ (Этап 1/3):
 * анализирует адрес API, протокол, имя модели и список доступных моделей,
 * подбирает оптимальные параметры под задачу и объясняет каждое решение простым языком.
 */
enum class AdviceSeverity {
    WARN, TIP
}

/** Рекомендация Советника настроек с понятным объяснением и кодом автоисправления. */
data class SettingsAdvice(
    val fixId: String,
    val severity: AdviceSeverity,
    val title: String,
    val detail: String,
    val fixLabel: String,
    val fixValue: String = ""
)

/** Снимок текущих значений с экрана настроек для анализа Советником. */
data class SettingsSnapshot(
    val url: String,
    val proto: ApiProto,
    val model: String,
    val auxModel: String,
    val availableModels: List<String>,
    val maxTokens: Int,
    val tempStr: String,
    val topPStr: String,
    val stream: Boolean,
    val supportsCache: Boolean,
    val supportsWeb: Boolean,
    val think: Boolean,
    val thinkBudget: Int,
    val autoTitle: Boolean,
    val autoMem: Boolean,
    val autoCompress: Boolean,
    val systemPrompt: String
)

/** Результат автоопределения типа задачи по сообщению и вложениям. */
data class TaskMatch(
    val mode: AiPresetMode,
    val reason: String
)

/** Итоговые параметры для конкретного запроса в ChatEngine + объяснение для пользователя. */
data class ResolvedTune(
    val modeId: String,
    val maxTokens: Int,
    val temp: Double?,
    val topP: Double?,
    val think: Boolean,
    val thinkBudget: Int,
    val dropDefaultSystem: Boolean,
    val badge: String,
    val statusPrefix: String,
    val explanation: String
)

object AiTuner {
    private val codeExtSet = setOf(
        "kt", "kts", "java", "py", "js", "ts", "tsx", "jsx", "html", "htm", "css", "scss",
        "json", "xml", "yml", "yaml", "sh", "bash", "c", "cpp", "h", "hpp", "go", "rs",
        "sql", "php", "swift", "rb", "gradle", "properties", "toml", "ini", "cfg", "log"
    )
    private val docExtSet = setOf("pdf", "xlsx", "docx", "pptx", "csv")

    private val codeRe = Regex(
        "(?i)(```|\\b(код|скрипт|баг|ошибк|исправ|почини|функци|класс|метод|переменн|компиляц|сборк|рефактор|алгоритм|регулярк|термукс|termux|gradle|apk|android|kotlin|python|java|javascript|typescript|html|css|bash|sql|json|xml|api|git|github|stacktrace|exception|crash|error|nullpointer|syntax|debug|вылет|краш)\\b)"
    )
    private val roleplayRe = Regex(
        "(?i)(ролев|отыгры|персонаж|без цензур|фанфик|сценк|в роли |представь, что ты|roleplay|uncensored|nsfw)"
    )
    private val creativeRe = Regex(
        "(?i)(придумай|сочини|напиши рассказ|напиши стих|напиши текст|напиши пост|сказк|слоган|перепиши|отредактируй|улучши текст|идеи для|название для|сценарий|письмо|поздравлен|описание для|креатив)"
    )
    private val analysisRe = Regex(
        "(?i)(сравни|проанализируй|разбери подробно|пошагов|архитектур|стратег|бизнес-план|рассчитай|посчитай|формул|докажи|плюсы и минусы|аудит|таблиц|исследуй|обоснуй|выбери лучш|почему так|в чём разница)"
    )
    private val fastRe = Regex(
        "(?i)^(переведи|что такое|кто такой|сколько будет|кратко|в двух словах|синоним|антоним|как будет|как сказать|расшифруй|когда |где )"
    )

    fun modePillLabel(modeId: String): String = when (modeId) {
        Store.MODE_AUTO -> "✨ Авто"
        Store.MODE_MANUAL -> "⚙ Ручной"
        else -> "✨ " + AiPresetMode.fromId(modeId).title.substringBefore(' ')
    }

    /** Определяет оптимальный режим по тексту последнего сообщения, вложениям и типу модели. */
    fun detectTask(
        text: String,
        atts: List<Att>,
        devMode: Boolean,
        traits: ModelTraits
    ): TaskMatch {
        val clean = text.trim()
        val hasCodeAtt = atts.any { a ->
            a.isZip || a.name.substringAfterLast('.', "").lowercase() in codeExtSet
        }
        val hasDocAtt = atts.any { a ->
            a.isPdf || a.name.substringAfterLast('.', "").lowercase() in docExtSet
        }

        if (devMode || hasCodeAtt || codeRe.containsMatchIn(clean)) {
            val why = when {
                devMode -> "Включён режим проекта (ZIP) — нужна максимальная точность кода."
                hasCodeAtt -> "Прикреплён файл с кодом или архив — снижена температура, усилена точность."
                else -> "В запросе обнаружен код, ошибка или техническая задача."
            }
            return TaskMatch(AiPresetMode.CODING, why)
        }

        if (roleplayRe.containsMatchIn(clean)) {
            return TaskMatch(
                AiPresetMode.UNCENSORED,
                "Запрос на свободный стиль или ролевое общение — убраны лишние ограничения и повышена живость."
            )
        }

        if (creativeRe.containsMatchIn(clean)) {
            return TaskMatch(
                AiPresetMode.CREATIVE,
                "Творческая или текстовая задача — повышена выразительность и разнообразие формулировок."
            )
        }

        if (hasDocAtt || analysisRe.containsMatchIn(clean) || clean.length >= 650) {
            val why = when {
                hasDocAtt -> "Прикреплён документ или таблица — включён глубокий разбор и логическая точность."
                clean.length >= 650 -> "Объёмный многосоставной запрос — выбран глубокий анализ и запас токенов."
                else -> "Аналитическая задача (сравнение, план или расчёт) — снижена случайность, усилена логика."
            }
            return TaskMatch(AiPresetMode.ANALYSIS, why)
        }

        if (atts.isEmpty() && (fastRe.containsMatchIn(clean) || (clean.length in 1..75 && !clean.contains('\n')))) {
            return TaskMatch(
                AiPresetMode.FAST,
                "Короткий повседневный запрос — подобран быстрый и экономный режим."
            )
        }

        if (traits.isUncensoredModel) {
            return TaskMatch(
                AiPresetMode.UNCENSORED,
                "Определена модель без цензуры (${traits.family}) — подобран естественный свободный режим."
            )
        }

        return TaskMatch(
            AiPresetMode.BALANCED,
            "Обычный диалог — выбран универсальный баланс точности и естественной речи."
        )
    }

    /** Рассчитывает фактические параметры запроса в зависимости от выбранного режима (Авто / Пресет / Ручной). */
    fun resolveForRequest(
        c: Context,
        chat: Chat,
        pr: ApiProfile,
        activeModel: String,
        lastUser: Msg?,
        devMode: Boolean
    ): ResolvedTune {
        val modeId = Store.presetMode(c)
        val traits = detectTraits(pr.url, pr.proto, activeModel)

        if (modeId == Store.MODE_MANUAL) {
            val maxTok = Store.maxTokens(c)
            val temp = Store.temp(c).replace(',', '.').toDoubleOrNull()?.coerceIn(0.0, 2.0)
            val topP = Store.topP(c).replace(',', '.').toDoubleOrNull()?.coerceIn(0.0, 1.0)
            val think = Store.think(c)
            val budget = Store.thinkBudget(c)
            val explain = buildString {
                append("Режим: ⚙ Ручные настройки (взяты напрямую из Настроек)\n")
                append("Модель: ").append(activeModel).append(" (").append(traits.family).append(")\n\n")
                append("• Макс. токенов ответа: ").append(maxTok).append("\n")
                append("• Температура: ").append(temp?.toString() ?: "авто (по умолчанию модели)").append("\n")
                append("• Top-P: ").append(topP?.toString() ?: "авто (по умолчанию модели)").append("\n")
                append("• Размышления (Thinking): ").append(if (think) "вкл (бюджет $budget)" else "выкл").append("\n")
                append("\nЧтобы не настраивать параметры вручную, переключите пилюлю режима на «✨ Авто».")
            }
            return ResolvedTune(
                modeId = Store.MODE_MANUAL,
                maxTokens = maxTok,
                temp = temp,
                topP = topP,
                think = think,
                thinkBudget = budget,
                dropDefaultSystem = false,
                badge = "Ручной",
                statusPrefix = "Ручной режим",
                explanation = explain
            )
        }

        val isAuto = modeId == Store.MODE_AUTO
        val taskMatch = if (isAuto) {
            detectTask(lastUser?.text ?: "", lastUser?.atts ?: emptyList(), devMode, traits)
        } else {
            val fixed = AiPresetMode.fromId(modeId)
            TaskMatch(fixed, "Режим выбран вами вручную на панели чата.")
        }

        val plan = recommend(
            url = pr.url,
            proto = pr.proto,
            model = activeModel,
            availableModels = Store.modelIds(c, pr),
            mode = taskMatch.mode,
            currentSystem = if (chat.sys.isNotBlank()) chat.sys else Store.system(c)
        )

        val tempVal = plan.temp.replace(',', '.').toDoubleOrNull()?.coerceIn(0.0, 2.0)
        val topPVal = plan.topP.replace(',', '.').toDoubleOrNull()?.coerceIn(0.0, 1.0)
        val shortMode = taskMatch.mode.title.substringBefore(' ')
        val badge = if (isAuto) "✨ Авто · $shortMode" else "✨ $shortMode"
        val statusPrefix = if (isAuto) "✨ Авто → ${taskMatch.mode.title}" else "✨ ${taskMatch.mode.title}"

        val explain = buildString {
            append(if (isAuto) "Режим: ✨ Авто под задачу → ${taskMatch.mode.title}\n" else "Режим: ✨ ${taskMatch.mode.title}\n")
            append("Почему выбран: ").append(taskMatch.reason).append("\n")
            append("Модель: ").append(activeModel).append(" (").append(traits.family).append(")\n\n")
            for (r in plan.reasons) {
                append("• ").append(r.param).append(" → ").append(r.value).append("\n")
                append("  ").append(r.explanation).append("\n\n")
            }
        }.trimEnd()

        val dropDefSys = (taskMatch.mode == AiPresetMode.UNCENSORED) && chat.sys.isBlank() &&
            Store.system(c).trim() == Store.DEFAULT_SYSTEM.trim()

        return ResolvedTune(
            modeId = if (isAuto) Store.MODE_AUTO else taskMatch.mode.id,
            maxTokens = plan.maxTokens,
            temp = tempVal,
            topP = topPVal,
            think = plan.think,
            thinkBudget = plan.thinkBudget,
            dropDefaultSystem = dropDefSys,
            badge = badge,
            statusPrefix = statusPrefix,
            explanation = explain
        )
    }

    fun detectTraits(url: String, proto: ApiProto, model: String): ModelTraits {
        val u = url.trim().lowercase()
        val m = model.trim().lowercase()
        val isLocal = u.contains("127.0.0.1") || u.contains("localhost") || u.contains("10.0.2.2")
        val isOfficialAnthropic = proto == ApiProto.ANTHROPIC && u.contains("api.anthropic.com")

        val isClaude = m.contains("claude") || proto == ApiProto.ANTHROPIC
        val isDeepSeek = m.contains("deepseek")
        val isQwen = m.contains("qwen") || m.contains("qwq")
        val isGemma = m.contains("gemma")
        val isOpenAiGpt = m.contains("gpt-") || m.startsWith("o1") || m.startsWith("o3") || m.startsWith("o4")
        val isUncensored = m.contains("abliterat") || m.contains("heretic") || m.contains("dolphin") ||
            m.contains("uncensored") || m.contains("venice") || m.contains("lumimaid") || m.contains("magnum")

        val isBuiltInReasoning = m.contains("r1") || m.contains("reasoner") || m.contains("qwq") ||
            m.contains("thinking") || m.startsWith("o1") || m.startsWith("o3") || m.startsWith("o4") ||
            m.contains("/o1") || m.contains("/o3")

        val supportsAnthropicThinking = proto == ApiProto.ANTHROPIC &&
            !m.contains("claude-3-haiku") && !m.contains("claude-3-opus") && !m.contains("claude-2")

        val family = when {
            isLocal -> "Локальная модель (Termux / llama-server)"
            isOfficialAnthropic -> "Anthropic Claude (официальный API)"
            isClaude -> "Claude (через прокси / совместимый API)"
            isDeepSeek && isBuiltInReasoning -> "DeepSeek с встроенными размышлениями"
            isDeepSeek -> "DeepSeek"
            isQwen -> if (isUncensored) "Qwen (версия без цензуры)" else "Qwen"
            isGemma -> if (isUncensored) "Gemma (версия без цензуры)" else "Gemma"
            isOpenAiGpt -> if (isBuiltInReasoning) "OpenAI Reasoning (o-серия)" else "OpenAI GPT"
            isUncensored -> "Модель без ограничений"
            else -> if (proto == ApiProto.OPENAI) "OpenAI-совместимая модель" else "Anthropic-совместимая модель"
        }

        val maxSafeTokens = when {
            isLocal -> 4096
            isOfficialAnthropic || isClaude -> 16384
            isDeepSeek -> 8192
            else -> 12288
        }

        return ModelTraits(
            family = family,
            isOfficialAnthropic = isOfficialAnthropic,
            isLocal = isLocal,
            supportsAnthropicThinking = supportsAnthropicThinking,
            isBuiltInReasoning = isBuiltInReasoning,
            isUncensoredModel = isUncensored,
            maxSafeTokens = maxSafeTokens
        )
    }

    /** Подбирает быструю и дешёвую вспомогательную модель из списка сервера для фоновых задач. */
    fun pickAuxModel(proto: ApiProto, mainModel: String, availableModels: List<String>): String {
        val mainLow = mainModel.trim().lowercase()
        if (availableModels.size <= 1) {
            // Если список ещё не загружен, но это Claude Opus/Sonnet — подскажем Haiku
            if (proto == ApiProto.ANTHROPIC && (mainLow.contains("opus") || mainLow.contains("sonnet"))) {
                val haiku = Store.DEFAULT_MODELS.firstOrNull { it.second.contains("haiku") }?.second
                if (haiku != null && haiku != mainModel) return haiku
            }
            return ""
        }
        val cheapKeywords = listOf("haiku", "mini", "flash-lite", "flash", "nano", "small", "lite", "3b", "4b", "7b", "8b", "9b", ":free")
        val candidates = availableModels.filter { !it.equals(mainModel, true) }
        for (kw in cheapKeywords) {
            val hit = candidates.firstOrNull { it.lowercase().contains(kw) }
            if (hit != null) return hit
        }
        return ""
    }

    /** Формирует оптимальный набор настроек и понятные объяснения под конкретный режим и модель. */
    fun recommend(
        url: String,
        proto: ApiProto,
        model: String,
        availableModels: List<String>,
        mode: AiPresetMode,
        currentSystem: String
    ): TunePlan {
        val tr = detectTraits(url, proto, model)
        val reasons = ArrayList<TuneReason>()

        val stream = true
        reasons.add(
            TuneReason(
                "Потоковый вывод (SSE)",
                "Включён",
                "Ответ появляется сразу по словам, не нужно ждать полной генерации — особенно заметно на длинных ответах."
            )
        )

        val wantThinking = (mode == AiPresetMode.ANALYSIS || mode == AiPresetMode.CODING) &&
            tr.supportsAnthropicThinking && !tr.isLocal

        val thinkBudget = when {
            !wantThinking -> 8192
            mode == AiPresetMode.ANALYSIS -> 12000
            else -> 6000
        }

        val maxTokens = when (mode) {
            AiPresetMode.FAST -> minOf(4096, tr.maxSafeTokens)
            AiPresetMode.ANALYSIS -> if (wantThinking) maxOf(16384, tr.maxSafeTokens) else tr.maxSafeTokens
            AiPresetMode.CODING -> maxOf(if (tr.isLocal) 4096 else 12288, tr.maxSafeTokens)
            AiPresetMode.BALANCED, AiPresetMode.CREATIVE, AiPresetMode.UNCENSORED ->
                if (tr.isLocal) 4096 else minOf(12288, tr.maxSafeTokens)
        }

        reasons.add(
            TuneReason(
                "Максимум токенов ответа",
                maxTokens.toString(),
                when {
                    tr.isLocal -> "Для локального сервера в Termux 4096 — безопасный потолок: хватает на развёрнутый ответ и не перегружает оперативную память."
                    mode == AiPresetMode.FAST -> "Ограничение 4096 делает ответы более собранными и бережёт лимит токенов."
                    wantThinking -> "При включённых размышлениях запас нужен и на мысли, и на сам ответ, чтобы текст не обрезался на полуслове."
                    else -> "Оптимальный запас под длинный код, таблицы и подробные разборы без обрывов."
                }
            )
        )

        val temp: String
        val topP: String
        if (wantThinking) {
            temp = ""
            topP = ""
            reasons.add(
                TuneReason(
                    "Температура и Top-P",
                    "Авто (по умолчанию)",
                    "При включённом режиме размышлений Anthropic API сам управляет температурой — вручную задавать её нельзя."
                )
            )
        } else if (tr.isBuiltInReasoning) {
            temp = if (mode == AiPresetMode.CODING) "0.3" else "0.6"
            topP = "0.95"
            reasons.add(
                TuneReason(
                    "Температура / Top-P",
                    "$temp / $topP",
                    "У моделей с встроенными рассуждениями (R1/QwQ) умеренная температура 0.3–0.6 предотвращает зацикливание мыслей."
                )
            )
        } else {
            when (mode) {
                AiPresetMode.BALANCED -> {
                    temp = "0.7"
                    topP = "0.9"
                }
                AiPresetMode.CODING -> {
                    temp = "0.2"
                    topP = "0.9"
                }
                AiPresetMode.ANALYSIS -> {
                    temp = "0.35"
                    topP = "0.9"
                }
                AiPresetMode.CREATIVE -> {
                    temp = "0.95"
                    topP = "0.95"
                }
                AiPresetMode.UNCENSORED -> {
                    temp = "0.85"
                    topP = "0.92"
                }
                AiPresetMode.FAST -> {
                    temp = "0.5"
                    topP = "0.9"
                }
            }
            val tempWhy = when (mode) {
                AiPresetMode.CODING -> "Низкая температура (0.2) убирает случайные фантазии — модель даёт точный, воспроизводимый код и факты."
                AiPresetMode.ANALYSIS -> "Температура 0.35 держит логику строгой и последовательной, без лишней «воды»."
                AiPresetMode.CREATIVE -> "Высокая температура (0.95) делает слог живым и разнообразным, помогает в идеях и текстах."
                AiPresetMode.UNCENSORED -> "0.85 / 0.92 — золотая середина для свободного и ролевого общения: живо, но без потери связности."
                AiPresetMode.FAST -> "Умеренная температура 0.5 даёт чёткие ответы по делу без лишних ответвлений."
                AiPresetMode.BALANCED -> "0.7 / 0.9 — классический универсальный баланс между точностью и естественной речью."
            }
            reasons.add(TuneReason("Температура / Top-P", "$temp / $topP", tempWhy))
        }

        // Размышления (Thinking)
        if (wantThinking) {
            reasons.add(
                TuneReason(
                    "Размышления (Thinking)",
                    "Вкл (бюджет $thinkBudget)",
                    "Модель сначала продумает решение про себя (увидишь в спойлере «Размышления»), а потом выдаст намного более точный итоговый ответ."
                )
            )
        } else if (tr.isBuiltInReasoning) {
            reasons.add(
                TuneReason(
                    "Размышления (Thinking)",
                    "Авто (встроено в модель)",
                    "Эта модель сама думает внутри тегов <think> — приложение автоматически свернёт их в спойлер без лишних флагов API."
                )
            )
        } else if (proto == ApiProto.ANTHROPIC) {
            val whyOff = when (mode) {
                AiPresetMode.CREATIVE, AiPresetMode.UNCENSORED -> "Для живого стиля и свободного общения размышления выключены, чтобы текст не становился сухим."
                AiPresetMode.FAST -> "Выключены для максимальной скорости и экономии токенов."
                else -> "Выключены в базовом режиме для быстрых ответов; для сложной логики переключись на «Анализ» или «Код»."
            }
            reasons.add(TuneReason("Размышления (Thinking)", "Выкл", whyOff))
        }

        // Кэширование промпта
        val supportsCache = tr.isOfficialAnthropic
        if (supportsCache) {
            reasons.add(
                TuneReason(
                    "Кэширование промпта",
                    "Включено",
                    "На официальном API Anthropic кэш сохраняет инструкцию и историю чата, снижая расход входных токенов на 75–90%."
                )
            )
        }

        // Веб-поиск (выключен по умолчанию ради экономии, включается вручную)
        val supportsWeb = false

        // Вспомогательная модель
        val auxModel = if (tr.isLocal) "" else pickAuxModel(proto, model, availableModels)
        if (auxModel.isNotEmpty()) {
            reasons.add(
                TuneReason(
                    "Вспомогательная модель",
                    auxModel.substringAfterLast('/'),
                    "Автоназвания, автопамять и сжатие истории пойдут через эту лёгкую модель вместо дорогой основной — экономит бюджет."
                )
            )
        }

        // Фоновые функции экономии
        val autoTitle = mode != AiPresetMode.FAST && !tr.isLocal
        val autoCompress = true
        val autoMem = mode != AiPresetMode.FAST && mode != AiPresetMode.UNCENSORED && !tr.isLocal
        reasons.add(
            TuneReason(
                "Фоновые помощники",
                buildString {
                    append(if (autoTitle) "Названия: вкл" else "Названия: выкл")
                    append(" · Сжатие: вкл · ")
                    append(if (autoMem) "Память: вкл" else "Память: выкл")
                },
                when {
                    tr.isLocal -> "На локальном сервере автоназвания и автопамять отключены, чтобы не делать лишние тяжёлые запросы после каждого ответа."
                    mode == AiPresetMode.FAST -> "Отключены лишние фоновые запросы (автоназвание и автопамять) — тратятся токены только на твои сообщения."
                    mode == AiPresetMode.UNCENSORED -> "Автопамять выключена, чтобы в свободном режиме заметки не смешивались с основным профилем."
                    else -> "Автосжатие экономит контекст в длинных чатах, а названия и память делают диалоги удобнее."
                }
            )
        )

        // Системная инструкция
        val suggestedSystem: String? = when {
            mode == AiPresetMode.UNCENSORED -> ""
            currentSystem.isBlank() -> Store.DEFAULT_SYSTEM
            else -> null
        }
        if (mode == AiPresetMode.UNCENSORED) {
            reasons.add(
                TuneReason(
                    "Системная инструкция",
                    "Очищена (пусто)",
                    "Для моделей без цензуры и свободного общения пустая инструкция даёт максимум естественности без навязанных правил."
                )
            )
        } else if (suggestedSystem != null) {
            reasons.add(
                TuneReason(
                    "Системная инструкция",
                    "Компактная базовая (~550 симв.)",
                    "Поле было пустым — подставлена короткая инструкция для ясных и структурированных ответов без лишней воды."
                )
            )
        }

        return TunePlan(
            mode = mode,
            traits = tr,
            maxTokens = maxTokens,
            temp = temp,
            topP = topP,
            stream = stream,
            supportsCache = supportsCache,
            supportsWeb = supportsWeb,
            think = wantThinking,
            thinkBudget = thinkBudget,
            auxModel = auxModel,
            autoTitle = autoTitle,
            autoCompress = autoCompress,
            autoMem = autoMem,
            suggestedSystem = suggestedSystem,
            reasons = reasons
        )
    }

    /** Словарь всех настроек ИИ простым человеческим языком. */
    fun glossaryText(): String = """
1. Температура (0 – 2)
Отвечает за «креативность» и случайность ответов.
• 0.1 – 0.3: строго, точно, идеально для кода, математики и фактов.
• 0.6 – 0.7: золотая середина для обычного общения.
• 0.9 – 1.1: живой слог, креатив, ролевые и идеи. Выше 1.2 модели начинают путаться.

2. Top-P (0 – 1)
Ограничивает выбор слов только самыми вероятными вариантами.
• 0.9 – 0.95 — оптимально почти для всех задач. Лучше не опускать ниже 0.5, иначе речь станет шаблонной.

3. Максимум токенов в ответе
Сколько максимум текста модель может написать за один ответ (1000 токенов ≈ 400–600 русских слов).
• 4096 — хватает для обычных ответов и локальных моделей.
• 12288 – 16384 — нужно для больших файлов кода и режима размышлений.

4. Размышления (Thinking) и бюджет
Модель сначала обдумывает сложную задачу про себя (прячется в спойлер «Размышления»), и только потом пишет итог. Сильно повышает качество в коде и логике, но тратит дополнительные токены.

5. Вспомогательная модель
Дешёвая/быстрая модель (например Haiku, Mini или Flash), на которую уходят фоновые задачи: придумывание названия чата, обновление памяти и сжатие длинного разговора. Экономит деньги на дорогой основной модели.

6. Кэширование промпта (Anthropic)
Сохраняет системную инструкцию и историю чата на стороне сервера на несколько минут — повторные сообщения в длинном чате обходятся на 75–90% дешевле.

7. Автосжатие контекста
Когда чат становится очень длинным, старые сообщения сворачиваются в краткую выжимку. Модель помнит суть разговора, но не переплачивает за гигантский контекст.

8. Системная инструкция
Скрытое правило в начале каждого чата, задающее стиль ответов. Для моделей без цензуры её лучше оставлять пустой.
""".trim()

    const val FIX_THINK_MAX = "think_max"
    const val FIX_THINK_TEMP = "think_temp"
    const val FIX_CACHE_ON = "cache_on"
    const val FIX_AUX_MODEL = "aux_model"
    const val FIX_LOCAL_OPT = "local_opt"
    const val FIX_STREAM_ON = "stream_on"
    const val FIX_HIGH_TEMP = "high_temp"
    const val FIX_WEB_OFF = "web_off"
    const val FIX_UNCENSORED_SYS = "uncensored_sys"

    /**
     * Советник настроек (Этап 3/3):
     * проверяет текущие параметры на ошибки, переплату токенов и конфликты с выбранной моделью.
     */
    fun auditSettings(s: SettingsSnapshot): List<SettingsAdvice> {
        val out = ArrayList<SettingsAdvice>()
        val tr = detectTraits(s.url, s.proto, s.model)

        // 1. Thinking + слишком малый maxTokens
        if (s.think && s.proto == ApiProto.ANTHROPIC && s.maxTokens <= s.thinkBudget + 1024) {
            val recMax = maxOf(s.thinkBudget + 4096, 16384)
            out.add(
                SettingsAdvice(
                    fixId = FIX_THINK_MAX,
                    severity = AdviceSeverity.WARN,
                    title = "Мало токенов для режима размышлений",
                    detail = "Бюджет мыслей (${s.thinkBudget}) почти равен лимиту ответа (${s.maxTokens}) — ответы будут обрезаться. Лучше поднять лимит до $recMax.",
                    fixLabel = "Поставить $recMax",
                    fixValue = recMax.toString()
                )
            )
        }

        // 2. Thinking + ручная температура/Top-P на Anthropic
        if (s.think && s.proto == ApiProto.ANTHROPIC && (s.tempStr.isNotBlank() || s.topPStr.isNotBlank())) {
            out.add(
                SettingsAdvice(
                    fixId = FIX_THINK_TEMP,
                    severity = AdviceSeverity.WARN,
                    title = "Конфликт размышлений и температуры",
                    detail = "Anthropic API не принимает ручную температуру и Top-P при включённых размышлениях — сервер может вернуть ошибку 400.",
                    fixLabel = "Сбросить в авто"
                )
            )
        }

        // 3. Официальный Anthropic без кэширования промпта
        if (tr.isOfficialAnthropic && !s.supportsCache) {
            out.add(
                SettingsAdvice(
                    fixId = FIX_CACHE_ON,
                    severity = AdviceSeverity.TIP,
                    title = "Можно сэкономить 75–90% токенов",
                    detail = "Вы используете официальный Anthropic, но кэширование промпта выключено. Включите его, чтобы не платить повторно за историю чата.",
                    fixLabel = "Включить кэш"
                )
            )
        }

        // 4. Веб-поиск включён на не-Anthropic профиле
        if (s.supportsWeb && !tr.isOfficialAnthropic) {
            out.add(
                SettingsAdvice(
                    fixId = FIX_WEB_OFF,
                    severity = AdviceSeverity.WARN,
                    title = "Веб-поиск не поддерживается этим API",
                    detail = "Встроенный веб-поиск Claude работает только на официальном api.anthropic.com — на других серверах он может мешать.",
                    fixLabel = "Выключить"
                )
            )
        }

        // 5. Нет вспомогательной модели при активных фоновых задачах
        if (!tr.isLocal && s.auxModel.isBlank() && (s.autoTitle || s.autoMem || s.autoCompress)) {
            val suggestedAux = pickAuxModel(s.proto, s.model, s.availableModels)
            if (suggestedAux.isNotEmpty()) {
                out.add(
                    SettingsAdvice(
                        fixId = FIX_AUX_MODEL,
                        severity = AdviceSeverity.TIP,
                        title = "Фоновые задачи тратят основную модель",
                        detail = "Автоназвания, память и сжатие сейчас идут через «${s.model.substringAfterLast('/')}». Можно перевести их на лёгкую «${suggestedAux.substringAfterLast('/')}».",
                        fixLabel = "Назначить лёгкую",
                        fixValue = suggestedAux
                    )
                )
            }
        }

        // 6. Локальный сервер в Termux с тяжёлыми параметрами
        if (tr.isLocal && (s.maxTokens > 6144 || s.autoTitle || s.autoMem)) {
            out.add(
                SettingsAdvice(
                    fixId = FIX_LOCAL_OPT,
                    severity = AdviceSeverity.TIP,
                    title = "Оптимизация для локального Termux",
                    detail = "На локальном сервере лучше ограничить ответ до 4096 токенов и отключить фоновые запросы (автоназвания/память), чтобы телефон не тормозил после каждого ответа.",
                    fixLabel = "Оптимизировать"
                )
            )
        }

        // 7. Выключен потоковый вывод (SSE)
        if (!s.stream) {
            out.add(
                SettingsAdvice(
                    fixId = FIX_STREAM_ON,
                    severity = AdviceSeverity.TIP,
                    title = "Потоковый вывод (SSE) выключен",
                    detail = "Без стриминга приходится ждать пустого экрана до конца генерации. Включите SSE, чтобы текст появлялся сразу.",
                    fixLabel = "Включить SSE"
                )
            )
        }

        // 8. Экстремальная температура
        val tVal = s.tempStr.replace(',', '.').toDoubleOrNull()
        if (tVal != null && tVal > 1.35) {
            out.add(
                SettingsAdvice(
                    fixId = FIX_HIGH_TEMP,
                    severity = AdviceSeverity.WARN,
                    title = "Слишком высокая температура ($tVal)",
                    detail = "Выше 1.3 модели часто теряют связность и начинают писать случайные слова. Безопасный диапазон — 0.2–1.0.",
                    fixLabel = "Поставить 0.7"
                )
            )
        }

        // 9. Модель без цензуры + стандартная инструкция
        if (tr.isUncensoredModel && s.systemPrompt.trim() == Store.DEFAULT_SYSTEM.trim()) {
            out.add(
                SettingsAdvice(
                    fixId = FIX_UNCENSORED_SYS,
                    severity = AdviceSeverity.TIP,
                    title = "Модель без цензуры со стандартной инструкцией",
                    detail = "Для «${s.model.substringAfterLast('/')}» лучше очистить системную инструкцию — ответы станут живее и естественнее.",
                    fixLabel = "Очистить"
                )
            )
        }

        return out
    }
}
