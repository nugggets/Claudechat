package com.nugggets.claudechat

import android.app.Activity
import android.app.AlertDialog
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.CheckBox
import android.widget.EditText
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast

private const val MATCH = ViewGroup.LayoutParams.MATCH_PARENT
private const val WRAP = ViewGroup.LayoutParams.WRAP_CONTENT

class SettingsActivity : Activity() {
    private val handler = Handler(Looper.getMainLooper())
    private lateinit var col: LinearLayout
    private lateinit var activeProfile: ApiProfile

    private lateinit var eName: EditText
    private lateinit var eUrl: EditText
    private lateinit var eKey: EditText
    private lateinit var eModel: EditText
    private lateinit var eAuxModel: EditText
    private lateinit var eHeaders: EditText
    private lateinit var eMax: EditText
    private lateinit var eTemp: EditText
    private lateinit var eTopP: EditText
    private lateinit var eThinkBudget: EditText
    private lateinit var eSys: EditText
    private lateinit var eProfile: EditText
    private lateinit var eMem: EditText

    private lateinit var rbAnthropic: RadioButton
    private lateinit var rbOpenAi: RadioButton
    private lateinit var rbAuthX: RadioButton
    private lateinit var rbAuthB: RadioButton
    private lateinit var rbAuthNone: RadioButton

    private lateinit var cbStream: CheckBox
    private lateinit var cbCache: CheckBox
    private lateinit var cbWeb: CheckBox
    private lateinit var cbThink: CheckBox
    private lateinit var cbAutoMem: CheckBox
    private lateinit var cbAutoTitle: CheckBox
    private lateinit var cbAutoCompress: CheckBox
    private lateinit var cbDark: CheckBox

    private lateinit var seek: SeekBar
    private lateinit var lblSize: TextView
    private lateinit var result: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Pal.load(this)
        styleWindow()
        activeProfile = Store.activeProfile(this)
        build()
    }

    private fun add(v: View, top: Int) {
        val lp = LinearLayout.LayoutParams(MATCH, WRAP)
        lp.topMargin = dp(top)
        col.addView(v, lp)
    }

    private fun head(t: String) {
        add(label(t, 17f, Pal.text, true), 24)
    }

    private fun small(t: String) {
        add(label(t, 13f, Pal.sub, false), 12)
    }

    private fun field(hint: String, value: String): EditText {
        val e = EditText(this)
        e.hint = hint
        e.setText(value)
        e.setTextColor(Pal.text)
        e.setHintTextColor(Pal.sub)
        e.textSize = 15f
        e.background = rounded(Pal.field, dp(10).toFloat())
        e.setPadding(dp(12), dp(10), dp(12), dp(10))
        e.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        return e
    }

    private fun check(t: String, on: Boolean): CheckBox {
        val c = CheckBox(this)
        c.text = t
        c.setTextColor(Pal.text)
        c.isChecked = on
        return c
    }

    private fun button(t: String, filled: Boolean, a: () -> Unit): TextView {
        val b = label(t, 15f, if (filled) Pal.white else Pal.text, true)
        b.gravity = Gravity.CENTER
        b.setPadding(dp(16), dp(12), dp(16), dp(12))
        b.background = rounded(if (filled) Pal.user else Pal.field, dp(12).toFloat())
        b.setOnClickListener { a() }
        return b
    }

    private fun applyPreset(pr: ProfilePreset) {
        eName.setText(pr.name)
        eUrl.setText(pr.url)
        eModel.setText(pr.defaultModel)
        eAuxModel.setText(pr.defaultAuxModel)
        eHeaders.setText(pr.extraHeaders)
        if (pr.proto == ApiProto.OPENAI) rbOpenAi.isChecked = true else rbAnthropic.isChecked = true
        when (pr.auth) {
            AuthMode.X_API_KEY -> rbAuthX.isChecked = true
            AuthMode.BEARER -> rbAuthB.isChecked = true
            AuthMode.NONE -> rbAuthNone.isChecked = true
        }
        cbCache.isChecked = pr.supportsCache
        if (pr.proto != ApiProto.ANTHROPIC) cbWeb.isChecked = false
        Toast.makeText(this, "Шаблон «${pr.name}» подставлен. Вставьте ключ (если нужен) и нажмите «Сохранить»", Toast.LENGTH_LONG).show()
    }

    private fun switchProfileDialog() {
        val list = Store.profiles(this)
        val labels = list.map { p ->
            val mark = if (p.id == activeProfile.id) "✓ " else ""
            "$mark${p.name} (${p.proto.id}: ${p.model})"
        }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle("Сохранённые профили API")
            .setItems(labels) { _, which ->
                val chosen = list[which]
                Store.setActiveProfile(this, chosen.id)
                activeProfile = chosen
                build()
            }
            .setPositiveButton("+ Новый профиль") { _, _ ->
                val fresh = ApiProfile(name = "Новый API", proto = ApiProto.OPENAI, auth = AuthMode.BEARER, url = "https://", model = "")
                Store.upsertProfile(this, fresh, makeActive = true)
                activeProfile = fresh
                build()
            }
            .setNeutralButton("Удалить текущий") { _, _ ->
                if (Store.deleteProfile(this, activeProfile.id)) {
                    activeProfile = Store.activeProfile(this)
                    build()
                    Toast.makeText(this, "Профиль удалён", Toast.LENGTH_SHORT).show()
                } else {
                    Toast.makeText(this, "Нельзя удалить единственный профиль", Toast.LENGTH_SHORT).show()
                }
            }
            .setNegativeButton("Закрыть", null)
            .show()
    }

    private fun build() {
        val root = LinearLayout(this)
        root.orientation = LinearLayout.VERTICAL
        root.setBackgroundColor(Pal.bg)
        root.addView(topBar("Настройки", "←") { finish() }, LinearLayout.LayoutParams(MATCH, WRAP))

        val sv = ScrollView(this)
        col = LinearLayout(this)
        col.orientation = LinearLayout.VERTICAL
        col.setPadding(dp(16), dp(4), dp(16), dp(32))
        sv.addView(col, ViewGroup.LayoutParams(MATCH, WRAP))
        root.addView(sv, LinearLayout.LayoutParams(MATCH, 0, 1f))

        // --- Профиль подключения ---
        head("Подключение и профили API")
        val pCount = Store.profiles(this).size
        add(button("🔀 Профиль: ${activeProfile.name} (всего: $pCount)", false) { switchProfileDialog() }, 8)

        small("Быстрые шаблоны (подставить адрес и протокол)")
        val presetRow = LinearLayout(this)
        presetRow.orientation = LinearLayout.HORIZONTAL
        for (pr in Store.PRESETS) {
            val c = label(pr.name, 13f, Pal.text, false)
            c.setPadding(dp(12), dp(8), dp(12), dp(8))
            c.background = rounded(Pal.field, dp(14).toFloat())
            c.setOnClickListener { applyPreset(pr) }
            val lp = LinearLayout.LayoutParams(WRAP, WRAP)
            lp.rightMargin = dp(8)
            presetRow.addView(c, lp)
        }
        val presetScroll = HorizontalScrollView(this)
        presetScroll.isHorizontalScrollBarEnabled = false
        presetScroll.addView(presetRow)
        add(presetScroll, 6)

        small("Название профиля")
        eName = field("Например: OpenRouter / Anthropic / Termux", activeProfile.name)
        add(eName, 4)

        small("Протокол API")
        val rgProto = RadioGroup(this)
        rbAnthropic = RadioButton(this).apply {
            id = View.generateViewId()
            text = ApiProto.ANTHROPIC.title
            setTextColor(Pal.text)
        }
        rbOpenAi = RadioButton(this).apply {
            id = View.generateViewId()
            text = ApiProto.OPENAI.title
            setTextColor(Pal.text)
        }
        rgProto.addView(rbAnthropic)
        rgProto.addView(rbOpenAi)
        if (activeProfile.proto == ApiProto.OPENAI) rbOpenAi.isChecked = true else rbAnthropic.isChecked = true
        add(rgProto, 4)

        small("Адрес API (для Termux разрешён http://127.0.0.1:8080/v1)")
        eUrl = field(Store.DEFAULT_URL, activeProfile.url)
        eUrl.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI or
            InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        add(eUrl, 4)

        small("API-ключ (хранится в зашифрованном Android Keystore)")
        eKey = field("sk-... (пусто для локального сервера)", activeProfile.key)
        eKey.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD or
            InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        add(eKey, 4)
        val show = check("Показать ключ", false)
        show.setOnCheckedChangeListener { _, on ->
            val vis = if (on) InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD else InputType.TYPE_TEXT_VARIATION_PASSWORD
            eKey.inputType = InputType.TYPE_CLASS_TEXT or vis or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            eKey.setSelection(eKey.text.length)
        }
        add(show, 0)

        small("Способ авторизации")
        val rgAuth = RadioGroup(this)
        rbAuthX = RadioButton(this).apply {
            id = View.generateViewId()
            text = AuthMode.X_API_KEY.title
            setTextColor(Pal.text)
        }
        rbAuthB = RadioButton(this).apply {
            id = View.generateViewId()
            text = AuthMode.BEARER.title
            setTextColor(Pal.text)
        }
        rbAuthNone = RadioButton(this).apply {
            id = View.generateViewId()
            text = AuthMode.NONE.title
            setTextColor(Pal.text)
        }
        rgAuth.addView(rbAuthX)
        rgAuth.addView(rbAuthB)
        rgAuth.addView(rbAuthNone)
        when (activeProfile.auth) {
            AuthMode.X_API_KEY -> rbAuthX.isChecked = true
            AuthMode.BEARER -> rbAuthB.isChecked = true
            AuthMode.NONE -> rbAuthNone.isChecked = true
        }
        add(rgAuth, 4)

        small("Доп. заголовки (необязательно, по одному на строку: Header: Value)")
        eHeaders = field("Например: X-Title: ClaudeChat", activeProfile.extraHeaders)
        eHeaders.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        eHeaders.minLines = 1
        add(eHeaders, 4)

        // --- Модель ---
        head("Модель и генерация")
        small("Основная модель")
        eModel = field(Store.DEFAULT_MODEL, activeProfile.model)
        add(eModel, 4)
        val chips = LinearLayout(this)
        chips.orientation = LinearLayout.HORIZONTAL
        for ((name, id) in Store.DEFAULT_MODELS) {
            val c = label(name, 13f, Pal.text, false)
            c.setPadding(dp(12), dp(8), dp(12), dp(8))
            c.background = rounded(Pal.field, dp(14).toFloat())
            c.setOnClickListener { eModel.setText(id) }
            val lp = LinearLayout.LayoutParams(WRAP, WRAP)
            lp.rightMargin = dp(8)
            chips.addView(c, lp)
        }
        val hs = HorizontalScrollView(this)
        hs.isHorizontalScrollBarEnabled = false
        hs.addView(chips)
        add(hs, 6)

        small("Вспомогательная модель для автоназваний, памяти и сжатия (пусто — как основная)")
        eAuxModel = field("Например: claude-haiku-5-5 или дешёвая модель", activeProfile.auxModel)
        add(eAuxModel, 4)

        small("Максимум токенов в ответе")
        eMax = field("16384", Store.maxTokens(this).toString())
        eMax.inputType = InputType.TYPE_CLASS_NUMBER
        add(eMax, 4)

        small("Температура 0–2 (пусто — по умолчанию модели)")
        eTemp = field("не задана", Store.temp(this))
        eTemp.inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
        add(eTemp, 4)

        small("Top-P 0–1 (пусто — по умолчанию модели)")
        eTopP = field("не задан", Store.topP(this))
        eTopP.inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
        add(eTopP, 4)

        cbStream = check("Потоковый вывод ответа (SSE)", Store.stream(this))
        add(cbStream, 8)
        cbCache = check("Кэширование промпта и истории (Anthropic: -75..90% цены)", activeProfile.supportsCache)
        add(cbCache, 4)
        cbWeb = check("Веб-поиск Claude (только официальный Anthropic API)", activeProfile.supportsWeb)
        add(cbWeb, 4)
        cbThink = check("Расширенное размышление (Anthropic thinking)", Store.think(this))
        add(cbThink, 4)

        small("Бюджет токенов размышления (при включённом thinking)")
        eThinkBudget = field("8192", Store.thinkBudget(this).toString())
        eThinkBudget.inputType = InputType.TYPE_CLASS_NUMBER
        add(eThinkBudget, 4)

        // --- Инструкция и память ---
        head("Инструкция и память")
        small("Системная инструкция (можно оставить пустой для моделей без цензуры)")
        eSys = field("Пусто — без системной инструкции", Store.system(this))
        eSys.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
        eSys.minLines = 3
        eSys.gravity = Gravity.TOP
        add(eSys, 4)

        small("О себе (отправляется с каждым запросом)")
        eProfile = field("Имя, задачи, предпочтения", Store.profile(this))
        eProfile.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
        eProfile.minLines = 2
        eProfile.gravity = Gravity.TOP
        add(eProfile, 4)

        cbAutoTitle = check("Автоназвание чата после первого ответа", Store.autoTitle(this))
        add(cbAutoTitle, 6)
        cbAutoCompress = check("Автосжатие длинного разговора (экономит контекст)", Store.autoCompress(this))
        add(cbAutoCompress, 4)
        cbAutoMem = check("Автопамять: обновлять заметки о вас после ответов", Store.autoMem(this))
        add(cbAutoMem, 4)

        small("Заметки автопамяти (можно править и очищать)")
        eMem = field("Пока ничего не запомнено", Store.mem(this))
        eMem.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
        eMem.minLines = 3
        eMem.gravity = Gravity.TOP
        add(eMem, 4)

        // --- Вид ---
        head("Вид")
        lblSize = label("Размер текста: ${Store.textSize(this)}", 14f, Pal.sub, false)
        add(lblSize, 8)
        seek = SeekBar(this)
        seek.max = 22
        seek.progress = Store.textSize(this) - 10
        seek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(s: SeekBar?, p: Int, fromUser: Boolean) {
                lblSize.text = "Размер текста: ${p + 10}"
            }
            override fun onStartTrackingTouch(s: SeekBar?) {}
            override fun onStopTrackingTouch(s: SeekBar?) {}
        })
        add(seek, 4)

        cbDark = check("Тёмная тема", Store.dark(this))
        add(cbDark, 8)

        val lblPad = label("Отступ сверху (если не работает верх экрана): ${Store.topPad(this)} dp", 14f, Pal.sub, false)
        add(lblPad, 8)
        val padSeek = SeekBar(this)
        padSeek.max = 240
        padSeek.progress = Store.topPad(this)
        padSeek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(s: SeekBar?, p: Int, fromUser: Boolean) {
                lblPad.text = "Отступ сверху (если не работает верх экрана): $p dp"
            }
            override fun onStartTrackingTouch(s: SeekBar?) {}
            override fun onStopTrackingTouch(s: SeekBar?) {
                Store.setTopPad(this@SettingsActivity, s?.progress ?: 0)
            }
        })
        add(padSeek, 4)

        // --- Действия ---
        add(button("Загрузить список моделей с сервера", false) { loadModels() }, 24)
        add(button("Проверить подключение", false) { test() }, 10)
        result = label("", 14f, Pal.sub, false)
        result.setTextIsSelectable(true)
        add(result, 8)
        add(button("Сохранить", true) { save() }, 14)
        add(button("🐞 Диагностика (скопировать для ИИ)", false) {
            val report = Diag.buildReport(this, null)
            val cm = getSystemService(android.content.Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
            cm.setPrimaryClip(android.content.ClipData.newPlainText("ClaudeDiag", report))
            result.setTextColor(Pal.text)
            result.text = "Отчёт диагностики скопирован в буфер обмена!\n\n" + report.take(600) + "…"
            Toast.makeText(this, "Отчёт диагностики скопирован", Toast.LENGTH_SHORT).show()
        }, 10)
        add(button("Сбросить счётчик токенов", false) {
            Store.resetTokens(this)
            Toast.makeText(this, "Счётчик сброшен", Toast.LENGTH_SHORT).show()
        }, 10)

        setContentView(root)
    }

    private fun selectedProto(): ApiProto =
        if (rbOpenAi.isChecked) ApiProto.OPENAI else ApiProto.ANTHROPIC

    private fun selectedAuth(): AuthMode = when {
        rbAuthNone.isChecked -> AuthMode.NONE
        rbAuthB.isChecked -> AuthMode.BEARER
        else -> AuthMode.X_API_KEY
    }

    private fun readCfg(stream: Boolean, max: Int): Cfg {
        val url = eUrl.text.toString().trim().ifEmpty { Store.DEFAULT_URL }
        val model = eModel.text.toString().trim().ifEmpty { Store.DEFAULT_MODEL }
        return Cfg(
            url = url,
            key = eKey.text.toString().trim(),
            model = model,
            maxTokens = max,
            system = "",
            proto = selectedProto(),
            auth = selectedAuth(),
            stream = stream,
            extraHeaders = eHeaders.text.toString().trim()
        )
    }

    private fun loadModels() {
        val cfg = readCfg(false, 16)
        if (cfg.auth != AuthMode.NONE && cfg.key.isEmpty()) {
            result.setTextColor(Pal.err)
            result.text = "Сначала введите ключ (или выберите «Без ключа» для локального сервера)."
            return
        }
        result.setTextColor(Pal.sub)
        result.text = "Загружаю список моделей…"
        Thread {
            var ids: List<String> = emptyList()
            var bad = ""
            try {
                ids = fetchModels(cfg)
            } catch (e: ApiError) {
                bad = e.message ?: "Неизвестная ошибка"
            } catch (e: Exception) {
                bad = "Ошибка: " + e.message
            }
            handler.post {
                if (bad.isEmpty()) {
                    activeProfile.models = ids
                    Store.setModelIds(this, ids, activeProfile.id)
                    result.setTextColor(Pal.text)
                    result.text = "Моделей на сервере: ${ids.size}. Выберите нужную."
                    AlertDialog.Builder(this)
                        .setTitle("Модели (${ids.size})")
                        .setItems(ids.toTypedArray()) { _, w -> eModel.setText(ids[w]) }
                        .show()
                } else {
                    result.setTextColor(Pal.err)
                    result.text = bad
                }
            }
        }.start()
    }

    private fun test() {
        val cfg = readCfg(false, 32)
        if (cfg.auth != AuthMode.NONE && cfg.key.isEmpty()) {
            result.setTextColor(Pal.err)
            result.text = "Сначала введите ключ (или выберите «Без ключа»)."
            return
        }
        result.setTextColor(Pal.sub)
        result.text = "Проверяю (${cfg.proto.id})…"
        Thread {
            var ok = ""
            var bad = ""
            try {
                val acc = StringBuilder()
                val r = Req(cfg).run(listOf(Msg("user", "Ответь одним словом: ок"))) { acc.append(it) }
                ok = "Подключение работает! Ответ: ${acc.toString().trim().take(80)}" +
                    "\nТокены: ${r.inTok} вх / ${r.outTok} исх"
            } catch (e: ApiError) {
                bad = e.message ?: "Неизвестная ошибка"
            } catch (e: Exception) {
                bad = "Ошибка: " + e.message
            }
            handler.post {
                if (bad.isEmpty()) {
                    result.setTextColor(Pal.text)
                    result.text = ok
                } else {
                    result.setTextColor(Pal.err)
                    result.text = bad
                }
            }
        }.start()
    }

    private fun save() {
        val proto = selectedProto()
        val auth = selectedAuth()
        val url = eUrl.text.toString().trim().ifEmpty { Store.DEFAULT_URL }
        val model = eModel.text.toString().trim().ifEmpty { Store.DEFAULT_MODEL }
        val updated = activeProfile.copy(
            name = eName.text.toString().trim().ifEmpty { if (proto == ApiProto.OPENAI) "OpenAI API" else "Anthropic" },
            url = url,
            key = eKey.text.toString().trim(),
            proto = proto,
            auth = auth,
            model = model,
            auxModel = eAuxModel.text.toString().trim(),
            supportsCache = cbCache.isChecked,
            supportsWeb = cbWeb.isChecked && proto == ApiProto.ANTHROPIC,
            extraHeaders = eHeaders.text.toString().trim()
        )
        Store.upsertProfile(this, updated, makeActive = true)

        val max = (eMax.text.toString().trim().toIntOrNull() ?: 16384).coerceIn(256, 200000)
        val budget = (eThinkBudget.text.toString().trim().toIntOrNull() ?: 8192).coerceIn(1024, 64000)
        Store.setMaxTokens(this, max)
        Store.setSystem(this, eSys.text.toString().trim())
        Store.setStream(this, cbStream.isChecked)
        Store.setTemp(this, eTemp.text.toString())
        Store.setTopP(this, eTopP.text.toString())
        Store.setThink(this, cbThink.isChecked)
        Store.setThinkBudget(this, budget)
        Store.setProfile(this, eProfile.text.toString().trim())
        Store.setMem(this, eMem.text.toString().trim(), cbAutoMem.isChecked)
        Store.setAutoTitle(this, cbAutoTitle.isChecked)
        Store.setAutoCompress(this, cbAutoCompress.isChecked)
        Store.setTextSize(this, seek.progress + 10)
        Store.setDark(this, cbDark.isChecked)

        Toast.makeText(this, "Сохранено", Toast.LENGTH_SHORT).show()
        finish()
    }
}
