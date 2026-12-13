package com.nugggets.claudechat

import android.app.Activity
import android.app.Dialog
import android.graphics.drawable.ColorDrawable
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.view.WindowManager
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Toast
import java.util.UUID

private const val W_MATCH = ViewGroup.LayoutParams.MATCH_PARENT
private const val W_WRAP = ViewGroup.LayoutParams.WRAP_CONTENT

/**
 * Пошаговый мастер настройки ИИ за 30 секунд (3 простых шага без технического жаргона).
 */
object SetupWizard {
    private data class ProviderOption(
        val id: String,
        val title: String,
        val subtitle: String,
        val badge: String,
        val url: String,
        val proto: ApiProto,
        val auth: AuthMode,
        val defaultModel: String,
        val defaultAuxModel: String = "",
        val supportsCache: Boolean = false,
        val extraHeaders: String = "",
        val icon: IconId = IconId.SPARK
    )

    private val PROVIDERS = listOf(
        ProviderOption(
            id = "openrouter",
            title = "OpenRouter",
            subtitle = "Сотни моделей (Claude, Qwen, DeepSeek, Gemma) по одному ключу, есть бесплатные",
            badge = "универсальный",
            url = "https://openrouter.ai/api/v1",
            proto = ApiProto.OPENAI,
            auth = AuthMode.BEARER,
            defaultModel = "cognitivecomputations/dolphin-mistral-24b-venice-edition:free",
            extraHeaders = "X-Title: ClaudeChat",
            icon = IconId.LAYERS
        ),
        ProviderOption(
            id = "anthropic",
            title = "Anthropic (Claude)",
            subtitle = "Официальный Claude с кэшированием промпта и режимом размышлений",
            badge = "код и тексты",
            url = "https://api.anthropic.com",
            proto = ApiProto.ANTHROPIC,
            auth = AuthMode.X_API_KEY,
            defaultModel = "claude-sonnet-5-5",
            defaultAuxModel = "claude-haiku-5-5",
            supportsCache = true,
            icon = IconId.SPARK
        ),
        ProviderOption(
            id = "deepseek",
            title = "DeepSeek API",
            subtitle = "Умная и недорогая модель для кода, анализа и повседневных задач",
            badge = "выгодно",
            url = "https://api.deepseek.com/v1",
            proto = ApiProto.OPENAI,
            auth = AuthMode.BEARER,
            defaultModel = "deepseek-chat",
            icon = IconId.CHART
        ),
        ProviderOption(
            id = "venice",
            title = "Venice AI",
            subtitle = "Приватные модели без цензуры и жёстких ограничений",
            badge = "свободный",
            url = "https://api.venice.ai/api/v1",
            proto = ApiProto.OPENAI,
            auth = AuthMode.BEARER,
            defaultModel = "venice-uncensored",
            icon = IconId.SUN
        ),
        ProviderOption(
            id = "termux",
            title = "Локальный Termux (llama-server)",
            subtitle = "Работает прямо на телефоне бесплатно, без API-ключа и интернета",
            badge = "без ключа",
            url = "http://127.0.0.1:8080/v1",
            proto = ApiProto.OPENAI,
            auth = AuthMode.NONE,
            defaultModel = "local-model",
            icon = IconId.TERMINAL
        ),
        ProviderOption(
            id = "custom",
            title = "Свой прокси / другой сервер",
            subtitle = "Укажете свой адрес (OpenAI или Anthropic совместимый)",
            badge = "свой URL",
            url = "https://",
            proto = ApiProto.OPENAI,
            auth = AuthMode.BEARER,
            defaultModel = "",
            icon = IconId.SETTINGS
        )
    )

    fun show(activity: Activity, onFinished: () -> Unit) {
        val handler = Handler(Looper.getMainLooper())
        val dialog = Dialog(activity, android.R.style.Theme_Material_NoActionBar)
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)

        var step = 1
        var selectedProvider = PROVIDERS.first()
        var enteredUrl = selectedProvider.url
        var enteredKey = ""
        var enteredModel = selectedProvider.defaultModel
        var loadedModels: List<String> = emptyList()
        var selectedModeId = Store.MODE_AUTO
        var selectedProto = selectedProvider.proto

        val root = LinearLayout(activity)
        root.orientation = LinearLayout.VERTICAL
        root.setBackgroundColor(Pal.bg)

        // Шапка мастера с учётом topPad
        val header = LinearLayout(activity)
        header.orientation = LinearLayout.HORIZONTAL
        header.gravity = Gravity.CENTER_VERTICAL
        header.setBackgroundColor(Pal.bar)
        header.setPadding(activity.dp(6), activity.dp(6) + activity.dp(Store.topPad(activity)), activity.dp(10), activity.dp(6))

        val closeBtn = activity.iconBtn(IconId.CLOSE, iconDp = 20, tint = Pal.text, padH = 10, padV = 10) {
            dialog.dismiss()
        }
        header.addView(closeBtn, LinearLayout.LayoutParams(activity.dp(42), activity.dp(42)))

        val headTitle = activity.label("Мастер настройки", 17f, Pal.text, true)
        header.addView(headTitle, LinearLayout.LayoutParams(0, W_WRAP, 1f).apply { leftMargin = activity.dp(4) })

        val stepBadge = activity.label("Шаг 1 из 3", 12f, Pal.user, true)
        stepBadge.setPadding(activity.dp(10), activity.dp(5), activity.dp(10), activity.dp(5))
        stepBadge.background = roundedStroke(Pal.accentSoft, Pal.user, activity.dp(1), activity.dp(12).toFloat())
        header.addView(stepBadge)
        root.addView(header, LinearLayout.LayoutParams(W_MATCH, W_WRAP))

        // Индикатор прогресса из 3 полосок
        val progRow = LinearLayout(activity)
        progRow.orientation = LinearLayout.HORIZONTAL
        progRow.setPadding(activity.dp(14), activity.dp(2), activity.dp(14), activity.dp(10))
        val progBars = (0..2).map { i ->
            val v = View(activity)
            val lp = LinearLayout.LayoutParams(0, activity.dp(4), 1f)
            if (i > 0) lp.leftMargin = activity.dp(6)
            progRow.addView(v, lp)
            v
        }
        root.addView(progRow, LinearLayout.LayoutParams(W_MATCH, W_WRAP))

        val contentScroll = ScrollView(activity)
        contentScroll.clipToPadding = false
        val contentBox = LinearLayout(activity)
        contentBox.orientation = LinearLayout.VERTICAL
        contentBox.setPadding(activity.dp(14), activity.dp(4), activity.dp(14), activity.dp(20))
        contentScroll.addView(contentBox, ViewGroup.LayoutParams(W_MATCH, W_WRAP))
        root.addView(contentScroll, LinearLayout.LayoutParams(W_MATCH, 0, 1f))

        val sep = View(activity)
        sep.setBackgroundColor(Pal.border)
        sep.alpha = 0.6f
        root.addView(sep, LinearLayout.LayoutParams(W_MATCH, activity.dp(1)))

        val foot = LinearLayout(activity)
        foot.orientation = LinearLayout.HORIZONTAL
        foot.setBackgroundColor(Pal.bar)
        foot.setPadding(activity.dp(12), activity.dp(8), activity.dp(12), activity.dp(10))

        val backBtn = activity.label("Назад", 14f, Pal.text, true)
        backBtn.gravity = Gravity.CENTER
        backBtn.setPadding(activity.dp(16), activity.dp(11), activity.dp(16), activity.dp(11))
        backBtn.background = withRipple(roundedStroke(Pal.surface, Pal.border, activity.dp(1), activity.dp(12).toFloat()))
        Anim.bindPress(backBtn)

        val nextBtn = activity.label("Далее", 14.5f, Pal.white, true)
        nextBtn.gravity = Gravity.CENTER
        nextBtn.setPadding(activity.dp(16), activity.dp(11), activity.dp(16), activity.dp(11))
        nextBtn.background = withRipple(rounded(Pal.user, activity.dp(12).toFloat()))
        Anim.bindPress(nextBtn)

        foot.addView(backBtn, LinearLayout.LayoutParams(W_WRAP, W_WRAP).apply { rightMargin = activity.dp(8) })
        foot.addView(nextBtn, LinearLayout.LayoutParams(0, W_WRAP, 1f))
        root.addView(foot, LinearLayout.LayoutParams(W_MATCH, W_WRAP))

        var step2UrlEdit: EditText? = null
        var step2KeyEdit: EditText? = null
        var step2ModelEdit: EditText? = null

        fun syncStep2Inputs() {
            step2UrlEdit?.let { enteredUrl = it.text.toString().trim() }
            step2KeyEdit?.let { enteredKey = it.text.toString().trim() }
            step2ModelEdit?.let { enteredModel = it.text.toString().trim() }
        }

        fun updateProgress() {
            stepBadge.text = "Шаг $step из 3"
            for (i in 0..2) {
                progBars[i].background = rounded(if (i < step) Pal.user else Pal.border, activity.dp(2).toFloat())
            }
            backBtn.visibility = if (step == 1) View.GONE else View.VISIBLE
            nextBtn.text = when (step) {
                1 -> "Далее →"
                2 -> "К выбору стиля →"
                else -> "✨ Готово — начать общение"
            }
        }

        fun renderStep() {
            updateProgress()
            contentBox.removeAllViews()
            step2UrlEdit = null
            step2KeyEdit = null
            step2ModelEdit = null
            contentScroll.scrollTo(0, 0)

            when (step) {
                1 -> {
                    contentBox.addView(activity.label("Куда подключаем ИИ?", 20f, Pal.text, true))
                    val sub = activity.label("Выберите сервис, от которого у вас есть ключ, или локальный сервер в Termux. Всё остальное настроится само.", 13f, Pal.sub, false)
                    sub.setLineSpacing(0f, 1.18f)
                    sub.setPadding(0, activity.dp(4), 0, activity.dp(12))
                    contentBox.addView(sub)

                    for (p in PROVIDERS) {
                        val sel = p.id == selectedProvider.id
                        val card = LinearLayout(activity)
                        card.orientation = LinearLayout.HORIZONTAL
                        card.gravity = Gravity.CENTER_VERTICAL
                        card.setPadding(activity.dp(12), activity.dp(11), activity.dp(12), activity.dp(11))
                        card.background = withRipple(
                            if (sel) roundedStroke(Pal.accentSoft, Pal.user, activity.dp(2), activity.dp(15).toFloat())
                            else roundedStroke(Pal.surface, Pal.border, activity.dp(1), activity.dp(15).toFloat())
                        )
                        Anim.bindPress(card, scaleDown = 0.97f)
                        card.setOnClickListener {
                            selectedProvider = p
                            enteredUrl = p.url
                            enteredModel = p.defaultModel
                            selectedProto = p.proto
                            loadedModels = emptyList()
                            renderStep()
                        }

                        val ic = ImageView(activity)
                        ic.setImageDrawable(VectorIcon(p.icon, if (sel) Pal.user else Pal.sub, 1.9f))
                        ic.setPadding(activity.dp(8), activity.dp(8), activity.dp(8), activity.dp(8))
                        ic.background = rounded(if (sel) Pal.bg else Pal.code, activity.dp(11).toFloat())
                        card.addView(ic, LinearLayout.LayoutParams(activity.dp(38), activity.dp(38)).apply { rightMargin = activity.dp(11) })

                        val col = LinearLayout(activity)
                        col.orientation = LinearLayout.VERTICAL
                        val topRow = LinearLayout(activity)
                        topRow.orientation = LinearLayout.HORIZONTAL
                        topRow.gravity = Gravity.CENTER_VERTICAL
                        val t = activity.label(p.title, 14.5f, Pal.text, true)
                        t.maxLines = 1
                        t.ellipsize = TextUtils.TruncateAt.END
                        topRow.addView(t, LinearLayout.LayoutParams(0, W_WRAP, 1f))
                        val b = activity.label(p.badge, 10.5f, if (sel) Pal.user else Pal.sub, true)
                        b.setPadding(activity.dp(7), activity.dp(2), activity.dp(7), activity.dp(2))
                        b.background = rounded(Pal.bg, activity.dp(8).toFloat())
                        topRow.addView(b)
                        col.addView(topRow, LinearLayout.LayoutParams(W_MATCH, W_WRAP))

                        val d = activity.label(p.subtitle, 12f, Pal.sub, false)
                        d.setPadding(0, activity.dp(3), 0, 0)
                        col.addView(d)
                        card.addView(col, LinearLayout.LayoutParams(0, W_WRAP, 1f))

                        contentBox.addView(card, LinearLayout.LayoutParams(W_MATCH, W_WRAP).apply { bottomMargin = activity.dp(8) })
                    }
                }

                2 -> {
                    contentBox.addView(activity.label("Подключение: ${selectedProvider.title}", 19f, Pal.text, true))
                    val sub = activity.label(
                        if (selectedProvider.auth == AuthMode.NONE)
                            "Ключ не требуется. Убедитесь, что локальный сервер запущен в Termux, и нажмите проверку."
                        else
                            "Вставьте API-ключ — он сохранится в зашифрованном Android Keystore. Можно сразу проверить и подтянуть модели.",
                        13f, Pal.sub, false
                    )
                    sub.setLineSpacing(0f, 1.18f)
                    sub.setPadding(0, activity.dp(4), 0, activity.dp(14))
                    contentBox.addView(sub)

                    fun wizField(hint: String, value: String, password: Boolean = false): EditText {
                        val e = EditText(activity)
                        e.hint = hint
                        e.setText(value)
                        e.setTextColor(Pal.text)
                        e.setHintTextColor(Pal.sub)
                        e.textSize = 14.5f
                        e.background = roundedStroke(Pal.surface, Pal.border, activity.dp(1), activity.dp(12).toFloat())
                        e.setPadding(activity.dp(12), activity.dp(10), activity.dp(12), activity.dp(10))
                        e.inputType = if (password) {
                            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
                        } else {
                            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
                        }
                        return e
                    }

                    if (selectedProvider.id == "custom" || selectedProvider.id == "termux") {
                        contentBox.addView(activity.label("Адрес сервера (URL)", 12.5f, Pal.sub, true))
                        val uEdit = wizField("https://... или http://127.0.0.1:8080/v1", enteredUrl)
                        step2UrlEdit = uEdit
                        contentBox.addView(uEdit, LinearLayout.LayoutParams(W_MATCH, W_WRAP).apply { topMargin = activity.dp(4); bottomMargin = activity.dp(12) })
                    }

                    if (selectedProvider.id == "custom") {
                        contentBox.addView(activity.label("Формат API", 12.5f, Pal.sub, true))
                        val pRow = LinearLayout(activity)
                        pRow.orientation = LinearLayout.HORIZONTAL
                        for (pr in listOf(ApiProto.OPENAI to "OpenAI (большинство)", ApiProto.ANTHROPIC to "Anthropic")) {
                            val sel = selectedProto == pr.first
                            val chip = activity.label(pr.second, 12.5f, if (sel) Pal.white else Pal.text, sel)
                            chip.gravity = Gravity.CENTER
                            chip.setPadding(activity.dp(10), activity.dp(9), activity.dp(10), activity.dp(9))
                            chip.background = withRipple(
                                if (sel) rounded(Pal.user, activity.dp(11).toFloat())
                                else roundedStroke(Pal.surface, Pal.border, activity.dp(1), activity.dp(11).toFloat())
                            )
                            Anim.bindPress(chip)
                            chip.setOnClickListener {
                                syncStep2Inputs()
                                selectedProto = pr.first
                                renderStep()
                            }
                            val lp = LinearLayout.LayoutParams(0, W_WRAP, 1f)
                            if (pr.first == ApiProto.ANTHROPIC) lp.leftMargin = activity.dp(8)
                            pRow.addView(chip, lp)
                        }
                        contentBox.addView(pRow, LinearLayout.LayoutParams(W_MATCH, W_WRAP).apply { topMargin = activity.dp(5); bottomMargin = activity.dp(12) })
                    }

                    if (selectedProvider.auth != AuthMode.NONE) {
                        contentBox.addView(activity.label("API-ключ", 12.5f, Pal.sub, true))
                        val kEdit = wizField("Вставьте ключ (sk-...)", enteredKey, password = true)
                        step2KeyEdit = kEdit
                        contentBox.addView(kEdit, LinearLayout.LayoutParams(W_MATCH, W_WRAP).apply { topMargin = activity.dp(4); bottomMargin = activity.dp(12) })
                    }

                    contentBox.addView(activity.label("Модель (можно оставить предложенную)", 12.5f, Pal.sub, true))
                    val mEdit = wizField("Например: claude-sonnet-5-5", enteredModel)
                    step2ModelEdit = mEdit
                    contentBox.addView(mEdit, LinearLayout.LayoutParams(W_MATCH, W_WRAP).apply { topMargin = activity.dp(4); bottomMargin = activity.dp(10) })

                    val statusTv = activity.label("", 12.5f, Pal.sub, false)
                    statusTv.visibility = View.GONE

                    val checkRow = LinearLayout(activity)
                    checkRow.orientation = LinearLayout.HORIZONTAL

                    val loadBtn = activity.label("🔄 Проверить и загрузить модели", 13f, Pal.text, true)
                    loadBtn.gravity = Gravity.CENTER
                    loadBtn.setPadding(activity.dp(12), activity.dp(10), activity.dp(12), activity.dp(10))
                    loadBtn.background = withRipple(roundedStroke(Pal.surface, Pal.user, activity.dp(1), activity.dp(12).toFloat()))
                    Anim.bindPress(loadBtn)
                    loadBtn.setOnClickListener {
                        syncStep2Inputs()
                        val url = enteredUrl.ifBlank { selectedProvider.url }
                        val key = enteredKey
                        if (selectedProvider.auth != AuthMode.NONE && key.isBlank()) {
                            statusTv.visibility = View.VISIBLE
                            statusTv.setTextColor(Pal.err)
                            statusTv.text = "Сначала вставьте API-ключ."
                            return@setOnClickListener
                        }
                        statusTv.visibility = View.VISIBLE
                        statusTv.setTextColor(Pal.sub)
                        statusTv.text = "Подключаюсь к серверу…"
                        val cfg = Cfg(
                            url = url,
                            key = key,
                            model = enteredModel.ifBlank { selectedProvider.defaultModel },
                            maxTokens = 32,
                            system = "",
                            proto = selectedProto,
                            auth = selectedProvider.auth,
                            stream = false,
                            extraHeaders = selectedProvider.extraHeaders
                        )
                        Thread {
                            try {
                                val ids = fetchModels(cfg)
                                handler.post {
                                    if (!dialog.isShowing) return@post
                                    loadedModels = ids
                                    if (enteredModel.isBlank() || !ids.contains(enteredModel)) {
                                        enteredModel = ids.first()
                                        step2ModelEdit?.setText(enteredModel)
                                    }
                                    statusTv.setTextColor(Pal.ok)
                                    statusTv.text = "✅ Подключение работает! Загружено моделей: ${ids.size}."
                                    activity.showSearchSheet(
                                        title = "Выберите модель (${ids.size})",
                                        items = ids,
                                        selected = enteredModel
                                    ) { picked ->
                                        enteredModel = picked
                                        step2ModelEdit?.setText(picked)
                                    }
                                }
                            } catch (e: Exception) {
                                handler.post {
                                    if (!dialog.isShowing) return@post
                                    statusTv.setTextColor(Pal.err)
                                    statusTv.text = "❌ ${e.message ?: "Не удалось подключиться"}"
                                }
                            }
                        }.start()
                    }
                    checkRow.addView(loadBtn, LinearLayout.LayoutParams(0, W_WRAP, 1f))
                    contentBox.addView(checkRow, LinearLayout.LayoutParams(W_MATCH, W_WRAP))
                    contentBox.addView(statusTv, LinearLayout.LayoutParams(W_MATCH, W_WRAP).apply { topMargin = activity.dp(8) })
                }

                else -> {
                    contentBox.addView(activity.label("Как вы будете использовать ИИ?", 19f, Pal.text, true))
                    val sub = activity.label("Рекомендуем «Авто под задачу» — приложение само поймёт, пишете ли вы код, просите анализ или просто общаетесь.", 13f, Pal.sub, false)
                    sub.setLineSpacing(0f, 1.18f)
                    sub.setPadding(0, activity.dp(4), 0, activity.dp(12))
                    contentBox.addView(sub)

                    fun addModeOption(id: String, title: String, desc: String, icon: IconId, badge: String = "") {
                        val sel = selectedModeId == id
                        val card = LinearLayout(activity)
                        card.orientation = LinearLayout.HORIZONTAL
                        card.gravity = Gravity.CENTER_VERTICAL
                        card.setPadding(activity.dp(12), activity.dp(10), activity.dp(12), activity.dp(10))
                        card.background = withRipple(
                            if (sel) roundedStroke(Pal.accentSoft, Pal.user, activity.dp(2), activity.dp(14).toFloat())
                            else roundedStroke(Pal.surface, Pal.border, activity.dp(1), activity.dp(14).toFloat())
                        )
                        Anim.bindPress(card, scaleDown = 0.97f)
                        card.setOnClickListener {
                            selectedModeId = id
                            renderStep()
                        }

                        val ic = ImageView(activity)
                        ic.setImageDrawable(VectorIcon(icon, if (sel) Pal.user else Pal.sub, 1.9f))
                        card.addView(ic, LinearLayout.LayoutParams(activity.dp(20), activity.dp(20)).apply { rightMargin = activity.dp(10) })

                        val col = LinearLayout(activity)
                        col.orientation = LinearLayout.VERTICAL
                        val h = LinearLayout(activity)
                        h.orientation = LinearLayout.HORIZONTAL
                        h.gravity = Gravity.CENTER_VERTICAL
                        h.addView(activity.label(title, 14f, Pal.text, true), LinearLayout.LayoutParams(0, W_WRAP, 1f))
                        if (badge.isNotEmpty()) {
                            val b = activity.label(badge, 10.5f, Pal.user, true)
                            b.setPadding(activity.dp(7), activity.dp(2), activity.dp(7), activity.dp(2))
                            b.background = rounded(Pal.bg, activity.dp(8).toFloat())
                            h.addView(b)
                        }
                        col.addView(h, LinearLayout.LayoutParams(W_MATCH, W_WRAP))
                        col.addView(activity.label(desc, 12f, Pal.sub, false))
                        card.addView(col, LinearLayout.LayoutParams(0, W_WRAP, 1f))

                        contentBox.addView(card, LinearLayout.LayoutParams(W_MATCH, W_WRAP).apply { bottomMargin = activity.dp(7) })
                    }

                    addModeOption(
                        Store.MODE_AUTO,
                        "✨ Авто под задачу",
                        "Сам подбирает точность, температуру и размышления под каждое сообщение и объясняет выбор",
                        IconId.SPARK,
                        "рекомендуется"
                    )
                    for (m in AiPresetMode.values()) {
                        addModeOption(m.id, m.title, m.shortDesc, m.icon)
                    }

                    // Короткое превью того, что настроит мастер
                    val previewMode = if (selectedModeId == Store.MODE_AUTO) AiPresetMode.BALANCED else AiPresetMode.fromId(selectedModeId)
                    val plan = AiTuner.recommend(
                        url = enteredUrl.ifBlank { selectedProvider.url },
                        proto = selectedProto,
                        model = enteredModel.ifBlank { selectedProvider.defaultModel },
                        availableModels = loadedModels,
                        mode = previewMode,
                        currentSystem = Store.system(activity)
                    )
                    val summaryCard = LinearLayout(activity)
                    summaryCard.orientation = LinearLayout.VERTICAL
                    summaryCard.setPadding(activity.dp(12), activity.dp(10), activity.dp(12), activity.dp(10))
                    summaryCard.background = roundedStroke(Pal.code, Pal.border, activity.dp(1), activity.dp(13).toFloat())
                    summaryCard.addView(activity.label("Что настроит мастер автоматически:", 12.5f, Pal.text, true))
                    val bullets = plan.reasons.take(4).joinToString("\n") { "• ${it.param}: ${it.value}" }
                    val bTv = activity.label(bullets, 12f, Pal.sub, false)
                    bTv.setLineSpacing(0f, 1.2f)
                    bTv.setPadding(0, activity.dp(5), 0, 0)
                    summaryCard.addView(bTv)
                    contentBox.addView(summaryCard, LinearLayout.LayoutParams(W_MATCH, W_WRAP).apply { topMargin = activity.dp(6) })
                }
            }
        }

        backBtn.setOnClickListener {
            if (step == 2) syncStep2Inputs()
            if (step > 1) {
                step--
                renderStep()
            }
        }

        nextBtn.setOnClickListener {
            when (step) {
                1 -> {
                    step = 2
                    renderStep()
                }
                2 -> {
                    syncStep2Inputs()
                    if (selectedProvider.id == "custom" && enteredUrl.length < 10) {
                        Toast.makeText(activity, "Укажите полный адрес сервера (https://...)", Toast.LENGTH_SHORT).show()
                        return@setOnClickListener
                    }
                    step = 3
                    renderStep()
                }
                else -> {
                    val finalUrl = enteredUrl.ifBlank { selectedProvider.url }
                    val finalModel = enteredModel.ifBlank { selectedProvider.defaultModel.ifBlank { Store.DEFAULT_MODEL } }
                    val baseMode = if (selectedModeId == Store.MODE_AUTO) AiPresetMode.BALANCED else AiPresetMode.fromId(selectedModeId)
                    val plan = AiTuner.recommend(
                        url = finalUrl,
                        proto = selectedProto,
                        model = finalModel,
                        availableModels = loadedModels,
                        mode = baseMode,
                        currentSystem = Store.system(activity)
                    )

                    val existing = Store.profiles(activity).firstOrNull {
                        it.url.equals(finalUrl, true) && it.proto == selectedProto
                    }
                    val profile = ApiProfile(
                        id = existing?.id ?: UUID.randomUUID().toString().take(8),
                        name = selectedProvider.title,
                        url = finalUrl,
                        key = enteredKey.ifBlank { existing?.key ?: "" },
                        proto = selectedProto,
                        auth = selectedProvider.auth,
                        model = finalModel,
                        auxModel = plan.auxModel.ifBlank { selectedProvider.defaultAuxModel },
                        models = if (loadedModels.isNotEmpty()) loadedModels else (existing?.models ?: emptyList()),
                        supportsCache = plan.supportsCache,
                        supportsWeb = plan.supportsWeb,
                        extraHeaders = selectedProvider.extraHeaders
                    )
                    Store.upsertProfile(activity, profile, makeActive = true)
                    Store.setPresetMode(activity, selectedModeId)
                    Store.setMaxTokens(activity, plan.maxTokens)
                    Store.setTemp(activity, plan.temp)
                    Store.setTopP(activity, plan.topP)
                    Store.setStream(activity, plan.stream)
                    Store.setThink(activity, plan.think)
                    Store.setThinkBudget(activity, plan.thinkBudget)
                    Store.setAutoTitle(activity, plan.autoTitle)
                    Store.setAutoCompress(activity, plan.autoCompress)
                    Store.setMem(activity, Store.mem(activity), plan.autoMem)
                    if (plan.suggestedSystem != null) {
                        Store.setSystem(activity, plan.suggestedSystem)
                    }

                    Diag.crumb("Wizard", "Завершён мастер: ${profile.name}, mode=$selectedModeId, model=$finalModel")
                    Toast.makeText(activity, "✅ Готово! Всё настроено оптимально", Toast.LENGTH_SHORT).show()
                    dialog.dismiss()
                    onFinished()
                }
            }
        }

        renderStep()
        dialog.setContentView(root)
        dialog.window?.apply {
            setBackgroundDrawable(ColorDrawable(Pal.bg))
            setLayout(W_MATCH, W_MATCH)
            setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        }
        dialog.show()
    }
}
