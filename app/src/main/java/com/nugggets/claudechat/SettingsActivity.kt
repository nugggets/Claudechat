package com.nugggets.claudechat

import android.app.Activity
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.text.InputType
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import java.util.Locale
import java.util.UUID

private const val MATCH = ViewGroup.LayoutParams.MATCH_PARENT
private const val WRAP = ViewGroup.LayoutParams.WRAP_CONTENT

class SettingsActivity : Activity() {
    private val handler = Handler(Looper.getMainLooper())
    private lateinit var scrollView: ScrollView
    private lateinit var topHeader: LinearLayout
    private lateinit var col: LinearLayout
    private lateinit var activeProfile: ApiProfile
    private var selectedMode: AiPresetMode = AiPresetMode.BALANCED
    private var autoPerTaskOn: Boolean = true
    private lateinit var swAutoPerTask: Switch
    private lateinit var advisorHost: LinearLayout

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

    private lateinit var swStream: Switch
    private lateinit var swCache: Switch
    private lateinit var swWeb: Switch
    private lateinit var swThink: Switch
    private lateinit var swAutoMem: Switch
    private lateinit var swAutoTitle: Switch
    private lateinit var swAutoCompress: Switch
    private lateinit var swAnims: Switch
    private lateinit var swHaptics: Switch

    private lateinit var seek: SeekBar
    private lateinit var lblSize: TextView
    private lateinit var tokStatsView: TextView
    private lateinit var result: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Diag.crumb("Settings", "Открыт экран настроек")
        Pal.load(this)
        styleWindow()
        activeProfile = Store.activeProfile(this)
        val savedMode = Store.presetMode(this)
        autoPerTaskOn = savedMode == Store.MODE_AUTO
        selectedMode = AiPresetMode.fromId(savedMode)
        build(restoreScrollY = 0)
    }

    override fun onResume() {
        super.onResume()
        UiWatchdog.onForeground()
        if (::tokStatsView.isInitialized) refreshTokenStats()
    }

    override fun onPause() {
        UiWatchdog.onBackground()
        super.onPause()
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        super.onDestroy()
    }

    @Suppress("DEPRECATION")
    override fun onBackPressed() {
        finishSmooth()
    }

    private fun fmt(n: Long): String = String.format(Locale.getDefault(), "%,d", n)

    private fun tintColors(): ColorStateList = ColorStateList(
        arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()),
        intArrayOf(Pal.user, Pal.sub)
    )

    private fun switchTrackColors(): ColorStateList = ColorStateList(
        arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()),
        intArrayOf(Pal.accentSoft, Pal.border)
    )

    private fun add(parent: LinearLayout, v: View, topDp: Int) {
        val lp = LinearLayout.LayoutParams(MATCH, WRAP)
        lp.topMargin = dp(topDp)
        parent.addView(v, lp)
    }

    private fun sectionCard(title: String, icon: IconId, topMarginDp: Int = 14): LinearLayout {
        val header = LinearLayout(this)
        header.orientation = LinearLayout.HORIZONTAL
        header.gravity = Gravity.CENTER_VERTICAL
        header.setPadding(dp(4), dp(topMarginDp), dp(4), dp(6))

        val iv = ImageView(this)
        iv.setImageDrawable(VectorIcon(icon, Pal.user, 2.0f))
        val ilp = LinearLayout.LayoutParams(dp(16), dp(16))
        ilp.rightMargin = dp(7)
        header.addView(iv, ilp)

        val tv = label(title.uppercase(Locale("ru")), 11.5f, Pal.sub, true)
        tv.letterSpacing = 0.08f
        header.addView(tv)
        col.addView(header, LinearLayout.LayoutParams(MATCH, WRAP))

        val card = LinearLayout(this)
        card.orientation = LinearLayout.VERTICAL
        card.setPadding(dp(14), dp(12), dp(14), dp(14))
        card.background = roundedStroke(Pal.surface, Pal.border, dp(1), dp(16).toFloat())
        col.addView(card, LinearLayout.LayoutParams(MATCH, WRAP))
        return card
    }

    private fun fieldLabel(parent: LinearLayout, t: String, topDp: Int = 10) {
        add(parent, label(t, 12.5f, Pal.sub, false), topDp)
    }

    private fun field(hint: String, value: String): EditText {
        val e = EditText(this)
        e.hint = hint
        e.setText(value)
        e.setTextColor(Pal.text)
        e.setHintTextColor(Pal.sub)
        e.textSize = 14.5f
        e.background = roundedStroke(Pal.bg, Pal.border, dp(1), dp(11).toFloat())
        e.setPadding(dp(12), dp(9), dp(12), dp(9))
        e.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        return e
    }

    private fun styledRadio(text: String): RadioButton = RadioButton(this).apply {
        id = View.generateViewId()
        this.text = text
        textSize = 14f
        setTextColor(Pal.text)
        buttonTintList = tintColors()
        setPadding(dp(6), dp(5), dp(4), dp(5))
    }

    /** Современная строка-переключатель Switch с заголовком, пояснением и тапом по всей строке. */
    private fun addSwitchRow(
        parent: LinearLayout,
        title: String,
        subtitle: String = "",
        checked: Boolean,
        topDp: Int = 8,
        onChange: ((Boolean) -> Unit)? = null
    ): Switch {
        val row = LinearLayout(this)
        row.orientation = LinearLayout.HORIZONTAL
        row.gravity = Gravity.CENTER_VERTICAL
        row.setPadding(dp(2), dp(7), dp(2), dp(7))
        row.background = withRipple(rounded(0x00000000, dp(10).toFloat()))

        val textCol = LinearLayout(this)
        textCol.orientation = LinearLayout.VERTICAL
        textCol.addView(label(title, 14f, Pal.text, false))
        if (subtitle.isNotEmpty()) {
            val sub = label(subtitle, 12f, Pal.sub, false)
            sub.setPadding(0, dp(2), 0, 0)
            textCol.addView(sub)
        }
        val tlp = LinearLayout.LayoutParams(0, WRAP, 1f)
        tlp.rightMargin = dp(10)
        row.addView(textCol, tlp)

        val sw = Switch(this)
        sw.isChecked = checked
        sw.thumbTintList = tintColors()
        sw.trackTintList = switchTrackColors()
        sw.setOnCheckedChangeListener { v, isChecked ->
            Anim.haptic(v, false)
            onChange?.invoke(isChecked)
        }
        row.addView(sw, LinearLayout.LayoutParams(WRAP, WRAP))
        row.setOnClickListener { sw.toggle() }

        add(parent, row, topDp)
        return sw
    }

    private fun addDivider(parent: LinearLayout, topDp: Int = 6) {
        val d = View(this)
        d.setBackgroundColor(Pal.border)
        d.alpha = 0.5f
        val lp = LinearLayout.LayoutParams(MATCH, dp(1))
        lp.topMargin = dp(topDp)
        parent.addView(d, lp)
    }

    private fun button(t: String, filled: Boolean, a: () -> Unit): TextView {
        val b = label(t, 14.5f, if (filled) Pal.white else Pal.text, true)
        b.gravity = Gravity.CENTER
        b.setPadding(dp(14), dp(11), dp(14), dp(11))
        b.background = withRipple(
            if (filled) rounded(Pal.user, dp(12).toFloat())
            else roundedStroke(Pal.bg, Pal.border, dp(1), dp(12).toFloat())
        )
        Anim.bindPress(b)
        b.setOnClickListener { a() }
        return b
    }

    private fun miniBtn(t: String, a: () -> Unit): TextView {
        val b = label(t, 12f, Pal.text, true)
        b.setPadding(dp(10), dp(7), dp(10), dp(7))
        b.background = withRipple(roundedStroke(Pal.bg, Pal.border, dp(1), dp(10).toFloat()))
        Anim.bindPress(b)
        b.setOnClickListener { a() }
        return b
    }

    private fun styleSeekBar(sb: SeekBar) {
        sb.progressTintList = ColorStateList.valueOf(Pal.user)
        sb.thumbTintList = ColorStateList.valueOf(Pal.user)
        sb.progressBackgroundTintList = ColorStateList.valueOf(Pal.border)
    }

    /** Визуальная мини-карточка темы с живым превью палитры (фон, пузырь, код, акцент). */
    private fun buildThemePreviewCard(th: AppTheme, selected: Boolean): LinearLayout {
        val card = LinearLayout(this)
        card.orientation = LinearLayout.VERTICAL
        card.setPadding(dp(10), dp(10), dp(10), dp(9))
        card.background = withRipple(
            roundedStroke(
                th.bg,
                if (selected) th.accent else Pal.border,
                if (selected) dp(2) else dp(1),
                dp(14).toFloat()
            )
        )
        Anim.bindPress(card, scaleDown = 0.94f)
        card.setOnClickListener {
            val savedY = if (::scrollView.isInitialized) scrollView.scrollY else 0
            Store.setThemeId(this, th.id)
            Pal.load(this)
            styleWindow()
            build(restoreScrollY = savedY)
        }

        // Имитация мини-чата внутри превью
        val userMock = View(this)
        userMock.background = rounded(th.userBubble, dp(6).toFloat())
        val ulp = LinearLayout.LayoutParams(dp(56), dp(10))
        ulp.gravity = Gravity.END
        ulp.bottomMargin = dp(6)
        card.addView(userMock, ulp)

        val aiRow = LinearLayout(this)
        aiRow.orientation = LinearLayout.HORIZONTAL
        aiRow.gravity = Gravity.CENTER_VERTICAL
        val dot = View(this)
        dot.background = rounded(th.accent, dp(4).toFloat())
        val dlp = LinearLayout.LayoutParams(dp(8), dp(8))
        dlp.rightMargin = dp(5)
        aiRow.addView(dot, dlp)
        val line1 = View(this)
        line1.background = rounded(th.text, dp(3).toFloat())
        line1.alpha = 0.72f
        aiRow.addView(line1, LinearLayout.LayoutParams(dp(52), dp(5)))
        val alLp = LinearLayout.LayoutParams(MATCH, WRAP)
        alLp.bottomMargin = dp(6)
        card.addView(aiRow, alLp)

        val codeMock = View(this)
        codeMock.background = roundedStroke(th.code, th.border, dp(1), dp(5).toFloat())
        val clp = LinearLayout.LayoutParams(MATCH, dp(12))
        clp.bottomMargin = dp(8)
        card.addView(codeMock, clp)

        val nameRow = LinearLayout(this)
        nameRow.orientation = LinearLayout.HORIZONTAL
        nameRow.gravity = Gravity.CENTER_VERTICAL
        val title = label(th.title, 11.5f, th.text, selected)
        title.maxLines = 1
        title.ellipsize = TextUtils.TruncateAt.END
        nameRow.addView(title, LinearLayout.LayoutParams(0, WRAP, 1f))
        if (selected) {
            val check = ImageView(this)
            check.setImageDrawable(VectorIcon(IconId.CHECK, th.accent, 2.4f))
            nameRow.addView(check, LinearLayout.LayoutParams(dp(14), dp(14)))
        }
        card.addView(nameRow, LinearLayout.LayoutParams(MATCH, WRAP))
        return card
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
        swCache.isChecked = pr.supportsCache
        if (pr.proto != ApiProto.ANTHROPIC) swWeb.isChecked = false
        Toast.makeText(this, "Шаблон «${pr.name}» подставлен. Вставьте ключ (если нужен) и нажмите «Сохранить»", Toast.LENGTH_LONG).show()
    }

    private fun createProfileFromPresetDialog() {
        showActionSheet(
            title = "Новый профиль из шаблона",
            subtitle = "Адрес, протокол и авторизация подставятся автоматически",
            items = Store.PRESETS.map { pr ->
                SheetItem(
                    title = pr.name,
                    subtitle = "${pr.proto.id} · ${pr.url}",
                    icon = IconId.SPARK,
                    badge = pr.proto.id
                ) {
                    val fresh = ApiProfile(
                        id = UUID.randomUUID().toString().take(8),
                        name = pr.name,
                        url = pr.url,
                        key = "",
                        proto = pr.proto,
                        auth = pr.auth,
                        model = pr.defaultModel,
                        auxModel = pr.defaultAuxModel,
                        supportsCache = pr.supportsCache,
                        supportsWeb = false,
                        extraHeaders = pr.extraHeaders
                    )
                    Store.upsertProfile(this, fresh, makeActive = true)
                    activeProfile = fresh
                    build(restoreScrollY = 0)
                    Toast.makeText(this, "Создан профиль «${fresh.name}»", Toast.LENGTH_SHORT).show()
                }
            }
        )
    }

    private fun switchProfileDialog() {
        val list = Store.profiles(this)
        val footers = mutableListOf(
            SheetFooterBtn("+ Новый", filled = true) { createProfileFromPresetDialog() },
            SheetFooterBtn("Копия") {
                val dup = activeProfile.copy(
                    id = UUID.randomUUID().toString().take(8),
                    name = activeProfile.name + " (копия)"
                )
                Store.upsertProfile(this, dup, makeActive = true)
                activeProfile = dup
                build(restoreScrollY = 0)
                Toast.makeText(this, "Создана копия профиля", Toast.LENGTH_SHORT).show()
            }
        )
        if (list.size > 1) {
            footers.add(SheetFooterBtn("Удалить", destructive = true) {
                dlg()
                    .setMessage("Удалить профиль «${activeProfile.name}»?")
                    .setPositiveButton("Удалить") { _, _ ->
                        if (Store.deleteProfile(this, activeProfile.id)) {
                            activeProfile = Store.activeProfile(this)
                            build(restoreScrollY = 0)
                            Toast.makeText(this, "Профиль удалён", Toast.LENGTH_SHORT).show()
                        }
                    }
                    .setNegativeButton("Отмена", null)
                    .show()
            })
        }
        showActionSheet(
            title = "Профили API (${list.size})",
            subtitle = "Переключайтесь между провайдерами в одно касание",
            items = list.map { p ->
                val noKey = p.auth != AuthMode.NONE && p.key.isBlank()
                SheetItem(
                    title = p.name,
                    subtitle = "${p.proto.id} · ${p.model.ifEmpty { "модель не задана" }}",
                    icon = IconId.LAYERS,
                    badge = if (noKey) "нет ключа" else "",
                    checked = p.id == activeProfile.id
                ) {
                    Store.setActiveProfile(this, p.id)
                    activeProfile = p
                    build(restoreScrollY = 0)
                }
            },
            footerButtons = footers
        )
    }

    private fun pickModelForField(target: EditText, title: String) {
        val ids = Store.modelIds(this, activeProfile)
        if (ids.isEmpty()) {
            Toast.makeText(this, "Сначала загрузите список моделей с сервера", Toast.LENGTH_SHORT).show()
            return
        }
        showSearchablePicker(
            title = title,
            items = ids,
            selected = target.text.toString().trim(),
            extraBtnLabel = "🔄 Обновить с сервера",
            onExtraBtn = { loadModels(target) }
        ) { picked ->
            target.setText(picked)
        }
    }

    private fun refreshTokenStats() {
        val mainIn = Store.tokIn(this)
        val mainOut = Store.tokOut(this)
        val auxIn = Store.auxTokIn(this)
        val auxOut = Store.auxTokOut(this)
        val st = Store.storageStats(this)
        val orphanStr = if (st.orphanCount > 0) " (лишних: ${st.orphanCount})" else ""
        val battStr = if (Diag.isBatteryUnrestricted(this)) "без ограничений ✅" else "ограничен ⚠"
        tokStatsView.text = "Токены осн.: ${fmt(mainIn)} вх / ${fmt(mainOut)} исх\n" +
            "Служебные: ${fmt(auxIn)} вх / ${fmt(auxOut)} исх\n" +
            "Хранилище: ${st.chatCount} чат. (${ExportHelper.formatBytes(st.chatBytes)}) · " +
            "${st.attCount} влож. (${ExportHelper.formatBytes(st.attBytes)})$orphanStr\n" +
            "Фоновый режим батареи: $battStr"
    }

    private fun showAutoTunePreview(mode: AiPresetMode) {
        val url = eUrl.text.toString().trim().ifEmpty { Store.DEFAULT_URL }
        val model = eModel.text.toString().trim().ifEmpty { Store.DEFAULT_MODEL }
        val proto = selectedProto()
        val avail = Store.modelIds(this, activeProfile)
        val plan = AiTuner.recommend(
            url = url,
            proto = proto,
            model = model,
            availableModels = avail,
            mode = mode,
            currentSystem = eSys.text.toString()
        )

        val body = LinearLayout(this)
        body.orientation = LinearLayout.VERTICAL
        body.setPadding(dp(16), dp(8), dp(16), dp(8))

        val headCard = LinearLayout(this)
        headCard.orientation = LinearLayout.VERTICAL
        headCard.setPadding(dp(12), dp(10), dp(12), dp(10))
        headCard.background = roundedStroke(Pal.accentSoft, Pal.user, dp(1), dp(12).toFloat())
        headCard.addView(label("Режим: ${plan.mode.title}", 14.5f, Pal.text, true))
        val detTv = label("Определено: ${plan.traits.family}", 12.5f, Pal.sub, false)
        detTv.setPadding(0, dp(3), 0, 0)
        headCard.addView(detTv)
        body.addView(headCard, LinearLayout.LayoutParams(MATCH, WRAP))

        val listBox = LinearLayout(this)
        listBox.orientation = LinearLayout.VERTICAL
        for (r in plan.reasons) {
            val item = LinearLayout(this)
            item.orientation = LinearLayout.VERTICAL
            item.setPadding(dp(11), dp(8), dp(11), dp(8))
            item.background = roundedStroke(Pal.surface, Pal.border, dp(1), dp(11).toFloat())

            val row = LinearLayout(this)
            row.orientation = LinearLayout.HORIZONTAL
            row.gravity = Gravity.CENTER_VERTICAL
            row.addView(label(r.param, 13f, Pal.text, true), LinearLayout.LayoutParams(0, WRAP, 1f))
            val valBadge = label(r.value, 11.5f, Pal.user, true)
            valBadge.setPadding(dp(7), dp(3), dp(7), dp(3))
            valBadge.background = rounded(Pal.bg, dp(8).toFloat())
            row.addView(valBadge)
            item.addView(row, LinearLayout.LayoutParams(MATCH, WRAP))

            val exp = label(r.explanation, 12f, Pal.sub, false)
            exp.setLineSpacing(0f, 1.15f)
            exp.setPadding(0, dp(4), 0, 0)
            item.addView(exp)

            val ilp = LinearLayout.LayoutParams(MATCH, WRAP)
            ilp.topMargin = dp(7)
            listBox.addView(item, ilp)
        }

        val sv = ScrollView(this)
        sv.addView(listBox, ViewGroup.LayoutParams(MATCH, WRAP))
        val maxH = (resources.displayMetrics.heightPixels * 0.52f).toInt()
        body.addView(sv, LinearLayout.LayoutParams(MATCH, maxH).apply { topMargin = dp(6) })

        dlg()
            .setTitle("✨ Рекомендованные настройки")
            .setView(body)
            .setPositiveButton("Применить всё") { _, _ -> applyTunePlan(plan) }
            .setNegativeButton("Отмена", null)
            .show()
    }

    private fun applyTunePlan(plan: TunePlan) {
        selectedMode = plan.mode
        if (!autoPerTaskOn) {
            Store.setPresetMode(this, plan.mode.id)
        }

        eMax.setText(plan.maxTokens.toString())
        eTemp.setText(plan.temp)
        eTopP.setText(plan.topP)
        swStream.isChecked = plan.stream
        swCache.isChecked = plan.supportsCache
        swWeb.isChecked = plan.supportsWeb
        swThink.isChecked = plan.think
        eThinkBudget.setText(plan.thinkBudget.toString())
        if (plan.auxModel.isNotEmpty()) eAuxModel.setText(plan.auxModel)
        swAutoTitle.isChecked = plan.autoTitle
        swAutoCompress.isChecked = plan.autoCompress
        swAutoMem.isChecked = plan.autoMem
        if (plan.suggestedSystem != null) {
            eSys.setText(plan.suggestedSystem)
        }

        refreshAdvisorCard()
        Diag.crumb("Settings", "Применён автоподбор: ${plan.mode.title} (${plan.traits.family})")
        Toast.makeText(
            this,
            "✨ Настройки «${plan.mode.title}» применены. Нажмите «Сохранить изменения» внизу.",
            Toast.LENGTH_LONG
        ).show()
    }

    private fun showGlossaryDialog() {
        val sv = ScrollView(this)
        val tv = label(AiTuner.glossaryText(), 13f, Pal.text, false)
        tv.setLineSpacing(0f, 1.25f)
        tv.setPadding(dp(18), dp(12), dp(18), dp(14))
        tv.setTextIsSelectable(true)
        sv.addView(tv)
        dlg()
            .setTitle("❓ Словарь настроек ИИ")
            .setView(sv)
            .setPositiveButton("Понятно", null)
            .show()
    }

    private fun currentSnapshot(): SettingsSnapshot {
        val proto = if (::rbOpenAi.isInitialized) selectedProto() else activeProfile.proto
        val url = if (::eUrl.isInitialized) eUrl.text.toString().trim().ifEmpty { activeProfile.url } else activeProfile.url
        val model = if (::eModel.isInitialized) eModel.text.toString().trim().ifEmpty { activeProfile.model } else activeProfile.model
        val aux = if (::eAuxModel.isInitialized) eAuxModel.text.toString().trim() else activeProfile.auxModel
        val maxTok = if (::eMax.isInitialized) (eMax.text.toString().trim().toIntOrNull() ?: Store.maxTokens(this)) else Store.maxTokens(this)
        val tempStr = if (::eTemp.isInitialized) eTemp.text.toString().trim() else Store.temp(this)
        val topPStr = if (::eTopP.isInitialized) eTopP.text.toString().trim() else Store.topP(this)
        val stream = if (::swStream.isInitialized) swStream.isChecked else Store.stream(this)
        val cache = if (::swCache.isInitialized) swCache.isChecked else activeProfile.supportsCache
        val web = if (::swWeb.isInitialized) swWeb.isChecked else activeProfile.supportsWeb
        val think = if (::swThink.isInitialized) swThink.isChecked else Store.think(this)
        val budget = if (::eThinkBudget.isInitialized) (eThinkBudget.text.toString().trim().toIntOrNull() ?: Store.thinkBudget(this)) else Store.thinkBudget(this)
        val autoT = if (::swAutoTitle.isInitialized) swAutoTitle.isChecked else Store.autoTitle(this)
        val autoM = if (::swAutoMem.isInitialized) swAutoMem.isChecked else Store.autoMem(this)
        val autoC = if (::swAutoCompress.isInitialized) swAutoCompress.isChecked else Store.autoCompress(this)
        val sys = if (::eSys.isInitialized) eSys.text.toString() else Store.system(this)
        return SettingsSnapshot(
            url = url,
            proto = proto,
            model = model,
            auxModel = aux,
            availableModels = Store.modelIds(this, activeProfile),
            maxTokens = maxTok,
            tempStr = tempStr,
            topPStr = topPStr,
            stream = stream,
            supportsCache = cache,
            supportsWeb = web,
            think = think,
            thinkBudget = budget,
            autoTitle = autoT,
            autoMem = autoM,
            autoCompress = autoC,
            systemPrompt = sys
        )
    }

    private fun applyAdviceFix(a: SettingsAdvice) {
        when (a.fixId) {
            AiTuner.FIX_THINK_MAX -> eMax.setText(a.fixValue.ifEmpty { "16384" })
            AiTuner.FIX_THINK_TEMP -> {
                eTemp.setText("")
                eTopP.setText("")
            }
            AiTuner.FIX_CACHE_ON -> swCache.isChecked = true
            AiTuner.FIX_WEB_OFF -> swWeb.isChecked = false
            AiTuner.FIX_AUX_MODEL -> if (a.fixValue.isNotEmpty()) eAuxModel.setText(a.fixValue)
            AiTuner.FIX_LOCAL_OPT -> {
                eMax.setText("4096")
                swAutoTitle.isChecked = false
                swAutoMem.isChecked = false
            }
            AiTuner.FIX_STREAM_ON -> swStream.isChecked = true
            AiTuner.FIX_HIGH_TEMP -> eTemp.setText("0.7")
            AiTuner.FIX_UNCENSORED_SYS -> eSys.setText("")
        }
        Diag.crumb("Advisor", "Исправлено: ${a.fixId}")
    }

    private fun refreshAdvisorCard() {
        if (!::advisorHost.isInitialized) return
        advisorHost.removeAllViews()
        val list = AiTuner.auditSettings(currentSnapshot())

        val card = LinearLayout(this)
        card.orientation = LinearLayout.VERTICAL
        card.setPadding(dp(14), dp(12), dp(14), dp(12))

        if (list.isEmpty()) {
            card.background = roundedStroke(Pal.surface, Pal.ok, dp(1), dp(15).toFloat())
            val row = LinearLayout(this)
            row.orientation = LinearLayout.HORIZONTAL
            row.gravity = Gravity.CENTER_VERTICAL
            val ic = ImageView(this)
            ic.setImageDrawable(VectorIcon(IconId.CHECK, Pal.ok, 2.2f))
            row.addView(ic, LinearLayout.LayoutParams(dp(18), dp(18)).apply { rightMargin = dp(8) })
            row.addView(label("Советник: настройки оптимальны — конфликтов нет", 13f, Pal.ok, true), LinearLayout.LayoutParams(0, WRAP, 1f))
            card.addView(row, LinearLayout.LayoutParams(MATCH, WRAP))
        } else {
            val hasWarn = list.any { it.severity == AdviceSeverity.WARN }
            card.background = roundedStroke(Pal.surface, if (hasWarn) Pal.err else Pal.user, dp(1), dp(15).toFloat())

            val head = LinearLayout(this)
            head.orientation = LinearLayout.HORIZONTAL
            head.gravity = Gravity.CENTER_VERTICAL
            val hTv = label("💡 Советник настроек (${list.size})", 14f, Pal.text, true)
            head.addView(hTv, LinearLayout.LayoutParams(0, WRAP, 1f))
            if (list.size > 1) {
                val fixAll = label("✨ Исправить всё", 12f, Pal.white, true)
                fixAll.setPadding(dp(10), dp(5), dp(10), dp(5))
                fixAll.background = withRipple(rounded(Pal.user, dp(10).toFloat()))
                Anim.bindPress(fixAll)
                fixAll.setOnClickListener {
                    for (it in list) applyAdviceFix(it)
                    refreshAdvisorCard()
                    Toast.makeText(this, "✅ Все рекомендации применены. Нажмите «Сохранить изменения»", Toast.LENGTH_LONG).show()
                }
                head.addView(fixAll)
            }
            card.addView(head, LinearLayout.LayoutParams(MATCH, WRAP))

            for (adv in list) {
                val item = LinearLayout(this)
                item.orientation = LinearLayout.VERTICAL
                item.setPadding(dp(10), dp(8), dp(10), dp(8))
                item.background = rounded(Pal.bg, dp(11).toFloat())

                val r1 = LinearLayout(this)
                r1.orientation = LinearLayout.HORIZONTAL
                r1.gravity = Gravity.CENTER_VERTICAL
                val tColor = if (adv.severity == AdviceSeverity.WARN) Pal.err else Pal.user
                r1.addView(label(adv.title, 12.5f, tColor, true), LinearLayout.LayoutParams(0, WRAP, 1f))
                val fixBtn = label(adv.fixLabel, 11.5f, Pal.white, true)
                fixBtn.setPadding(dp(9), dp(4), dp(9), dp(4))
                fixBtn.background = withRipple(rounded(Pal.user, dp(8).toFloat()))
                Anim.bindPress(fixBtn)
                fixBtn.setOnClickListener {
                    applyAdviceFix(adv)
                    refreshAdvisorCard()
                    Toast.makeText(this, "✅ Применено: ${adv.title}", Toast.LENGTH_SHORT).show()
                }
                r1.addView(fixBtn, LinearLayout.LayoutParams(WRAP, WRAP).apply { leftMargin = dp(8) })
                item.addView(r1, LinearLayout.LayoutParams(MATCH, WRAP))

                val dTv = label(adv.detail, 11.5f, Pal.sub, false)
                dTv.setLineSpacing(0f, 1.15f)
                dTv.setPadding(0, dp(4), 0, 0)
                item.addView(dTv)

                card.addView(item, LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dp(7) })
            }
        }
        advisorHost.addView(card, LinearLayout.LayoutParams(MATCH, WRAP))
    }

    private fun build(restoreScrollY: Int) {
        val root = LinearLayout(this)
        root.orientation = LinearLayout.VERTICAL
        root.setBackgroundColor(Pal.bg)
        topHeader = topBar("Настройки", "←") { finishSmooth() }
        root.addView(topHeader, LinearLayout.LayoutParams(MATCH, WRAP))

        val topSep = View(this)
        topSep.setBackgroundColor(Pal.border)
        topSep.alpha = 0.55f
        root.addView(topSep, LinearLayout.LayoutParams(MATCH, dp(1)))

        scrollView = ScrollView(this)
        scrollView.clipToPadding = false
        col = LinearLayout(this)
        col.orientation = LinearLayout.VERTICAL
        col.setPadding(dp(12), dp(2), dp(12), dp(24))
        scrollView.addView(col, ViewGroup.LayoutParams(MATCH, WRAP))
        root.addView(scrollView, LinearLayout.LayoutParams(MATCH, 0, 1f))

        // ==================== БЫСТРЫЙ МАСТЕР И СОВЕТНИК ====================
        val wizCard = LinearLayout(this)
        wizCard.orientation = LinearLayout.HORIZONTAL
        wizCard.gravity = Gravity.CENTER_VERTICAL
        wizCard.setPadding(dp(13), dp(11), dp(12), dp(11))
        wizCard.background = withRipple(roundedStroke(Pal.accentSoft, Pal.user, dp(1), dp(15).toFloat()))
        Anim.bindPress(wizCard, scaleDown = 0.97f)
        wizCard.setOnClickListener {
            SetupWizard.show(this) {
                activeProfile = Store.activeProfile(this)
                val savedMode = Store.presetMode(this)
                autoPerTaskOn = savedMode == Store.MODE_AUTO
                selectedMode = AiPresetMode.fromId(savedMode)
                build(restoreScrollY = 0)
            }
        }
        val wIc = ImageView(this)
        wIc.setImageDrawable(VectorIcon(IconId.SPARK, Pal.user, 2.0f))
        wizCard.addView(wIc, LinearLayout.LayoutParams(dp(22), dp(22)).apply { rightMargin = dp(10) })
        val wTxt = LinearLayout(this)
        wTxt.orientation = LinearLayout.VERTICAL
        wTxt.addView(label("🪄 Мастер быстрой настройки (3 шага)", 14f, Pal.text, true))
        wTxt.addView(label("Подключит сервис и подберёт всё сам за 30 секунд", 12f, Pal.sub, false))
        wizCard.addView(wTxt, LinearLayout.LayoutParams(0, WRAP, 1f))
        val wGo = label("Старт ›", 12.5f, Pal.white, true)
        wGo.setPadding(dp(10), dp(5), dp(10), dp(5))
        wGo.background = rounded(Pal.user, dp(10).toFloat())
        wizCard.addView(wGo, LinearLayout.LayoutParams(WRAP, WRAP).apply { leftMargin = dp(8) })
        col.addView(wizCard, LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dp(8) })

        advisorHost = LinearLayout(this)
        advisorHost.orientation = LinearLayout.VERTICAL
        col.addView(advisorHost, LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dp(8) })

        // ==================== 1. ПОДКЛЮЧЕНИЕ И ПРОФИЛИ ====================
        val cConn = sectionCard("Подключение и профили API", IconId.SETTINGS, topMarginDp = 10)
        val pCount = Store.profiles(this).size
        val profRow = LinearLayout(this)
        profRow.orientation = LinearLayout.HORIZONTAL
        val swBtn = button("🔀 ${activeProfile.name} ($pCount)", false) { switchProfileDialog() }
        val addPrBtn = button("+ Новый", true) { createProfileFromPresetDialog() }
        profRow.addView(swBtn, LinearLayout.LayoutParams(0, WRAP, 1f))
        val addLp = LinearLayout.LayoutParams(WRAP, WRAP)
        addLp.leftMargin = dp(8)
        profRow.addView(addPrBtn, addLp)
        cConn.addView(profRow, LinearLayout.LayoutParams(MATCH, WRAP))

        fieldLabel(cConn, "Быстрые шаблоны (подставить адрес и протокол)", topDp = 12)
        val presetRow = LinearLayout(this)
        presetRow.orientation = LinearLayout.HORIZONTAL
        for (pr in Store.PRESETS) {
            val c = label(pr.name, 12.5f, Pal.text, false)
            c.setPadding(dp(11), dp(7), dp(11), dp(7))
            c.background = withRipple(roundedStroke(Pal.bg, Pal.border, dp(1), dp(14).toFloat()))
            Anim.bindPress(c, scaleDown = 0.94f)
            c.setOnClickListener { applyPreset(pr) }
            val lp = LinearLayout.LayoutParams(WRAP, WRAP)
            lp.rightMargin = dp(7)
            presetRow.addView(c, lp)
        }
        val presetScroll = HorizontalScrollView(this)
        presetScroll.isHorizontalScrollBarEnabled = false
        presetScroll.addView(presetRow)
        add(cConn, presetScroll, 6)

        fieldLabel(cConn, "Название профиля")
        eName = field("Например: OpenRouter / Anthropic / Termux", activeProfile.name)
        add(cConn, eName, 4)

        fieldLabel(cConn, "Протокол API")
        val rgProto = RadioGroup(this)
        rbAnthropic = styledRadio(ApiProto.ANTHROPIC.title)
        rbOpenAi = styledRadio(ApiProto.OPENAI.title)
        rgProto.addView(rbAnthropic)
        rgProto.addView(rbOpenAi)
        if (activeProfile.proto == ApiProto.OPENAI) rbOpenAi.isChecked = true else rbAnthropic.isChecked = true
        add(cConn, rgProto, 2)

        fieldLabel(cConn, "Адрес API (для Termux разрешён http://127.0.0.1:8080/v1)")
        eUrl = field(Store.DEFAULT_URL, activeProfile.url)
        eUrl.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        add(cConn, eUrl, 4)

        fieldLabel(cConn, "API-ключ (шифруется в Android Keystore)")
        eKey = field("sk-... (пусто для локального сервера)", activeProfile.key)
        eKey.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        add(cConn, eKey, 4)
        addSwitchRow(cConn, "Показать ключ", checked = false, topDp = 4) { on ->
            val vis = if (on) InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD else InputType.TYPE_TEXT_VARIATION_PASSWORD
            eKey.inputType = InputType.TYPE_CLASS_TEXT or vis or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            eKey.setSelection(eKey.text.length)
        }

        fieldLabel(cConn, "Способ авторизации", topDp = 6)
        val rgAuth = RadioGroup(this)
        rbAuthX = styledRadio(AuthMode.X_API_KEY.title)
        rbAuthB = styledRadio(AuthMode.BEARER.title)
        rbAuthNone = styledRadio(AuthMode.NONE.title)
        rgAuth.addView(rbAuthX)
        rgAuth.addView(rbAuthB)
        rgAuth.addView(rbAuthNone)
        when (activeProfile.auth) {
            AuthMode.X_API_KEY -> rbAuthX.isChecked = true
            AuthMode.BEARER -> rbAuthB.isChecked = true
            AuthMode.NONE -> rbAuthNone.isChecked = true
        }
        add(cConn, rgAuth, 2)

        fieldLabel(cConn, "Доп. заголовки (Header: Value, по одному на строку)")
        eHeaders = field("Например: X-Title: ClaudeChat", activeProfile.extraHeaders)
        eHeaders.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        eHeaders.minLines = 1
        add(cConn, eHeaders, 4)

        add(cConn, button("Проверить подключение", false) { test() }, 12)
        result = label("", 13f, Pal.sub, false)
        result.setTextIsSelectable(true)
        result.visibility = View.GONE
        add(cConn, result, 8)

        // ==================== 1.5. УМНЫЙ АВТОПОДБОР НАСТРОЕК ====================
        val cTune = sectionCard("Умный автоподбор настроек", IconId.SPARK)
        val detectedTraits = AiTuner.detectTraits(activeProfile.url, activeProfile.proto, activeProfile.model)
        val tuneIntro = label(
            "Не нужно гадать с параметрами — выберите, для чего вам сейчас ИИ, и приложение само подберёт оптимальные настройки с объяснением каждого пункта.",
            12.5f, Pal.sub, false
        )
        tuneIntro.setLineSpacing(0f, 1.18f)
        cTune.addView(tuneIntro)

        val detBadge = label("Определена модель: ${detectedTraits.family}", 12f, Pal.user, true)
        detBadge.setPadding(dp(10), dp(6), dp(10), dp(6))
        detBadge.background = rounded(Pal.accentSoft, dp(10).toFloat())
        add(cTune, detBadge, 8)
        swAutoPerTask = addSwitchRow(
            cTune,
            "✨ Авто под каждое сообщение",
            "Сам определяет задачу (код, анализ, текст, быстро) прямо в чате",
            autoPerTaskOn,
            topDp = 8
        ) { on ->
            autoPerTaskOn = on
            Store.setPresetMode(this, if (on) Store.MODE_AUTO else selectedMode.id)
        }
        addDivider(cTune, 6)

        val modes = AiPresetMode.values()
        val modeGrid = LinearLayout(this)
        modeGrid.orientation = LinearLayout.VERTICAL
        val modeCards = ArrayList<Pair<AiPresetMode, LinearLayout>>()

        fun refreshModeGrid() {
            for ((m, card) in modeCards) {
                val sel = m == selectedMode
                card.background = withRipple(
                    if (sel) roundedStroke(Pal.accentSoft, Pal.user, dp(1), dp(12).toFloat())
                    else roundedStroke(Pal.bg, Pal.border, dp(1), dp(12).toFloat())
                )
            }
        }

        for (rIdx in 0..2) {
            val row = LinearLayout(this)
            row.orientation = LinearLayout.HORIZONTAL
            for (cIdx in 0..1) {
                val m = modes[rIdx * 2 + cIdx]
                val card = LinearLayout(this)
                card.orientation = LinearLayout.VERTICAL
                card.setPadding(dp(10), dp(9), dp(10), dp(9))
                Anim.bindPress(card, scaleDown = 0.95f)
                card.setOnClickListener {
                    selectedMode = m
                    refreshModeGrid()
                    showAutoTunePreview(m)
                }

                val h = LinearLayout(this)
                h.orientation = LinearLayout.HORIZONTAL
                h.gravity = Gravity.CENTER_VERTICAL
                val ic = ImageView(this)
                ic.setImageDrawable(VectorIcon(m.icon, Pal.user, 1.9f))
                h.addView(ic, LinearLayout.LayoutParams(dp(16), dp(16)).apply { rightMargin = dp(6) })
                val t = label(m.title, 13f, Pal.text, true)
                t.maxLines = 1
                t.ellipsize = TextUtils.TruncateAt.END
                h.addView(t, LinearLayout.LayoutParams(0, WRAP, 1f))
                card.addView(h, LinearLayout.LayoutParams(MATCH, WRAP))

                val d = label(m.shortDesc, 11f, Pal.sub, false)
                d.maxLines = 2
                d.ellipsize = TextUtils.TruncateAt.END
                d.setPadding(0, dp(3), 0, 0)
                card.addView(d)

                modeCards.add(m to card)
                val clp = LinearLayout.LayoutParams(0, MATCH, 1f)
                if (cIdx == 0) clp.rightMargin = dp(8)
                row.addView(card, clp)
            }
            val rlp = LinearLayout.LayoutParams(MATCH, WRAP)
            if (rIdx > 0) rlp.topMargin = dp(8)
            modeGrid.addView(row, rlp)
        }
        refreshModeGrid()
        add(cTune, modeGrid, 10)

        val tuneBtns = LinearLayout(this)
        tuneBtns.orientation = LinearLayout.HORIZONTAL
        val autoBtn = button("✨ Подобрать автоматически", true) { showAutoTunePreview(selectedMode) }
        val glossBtn = button("❓ Что это значит?", false) { showGlossaryDialog() }
        tuneBtns.addView(autoBtn, LinearLayout.LayoutParams(0, WRAP, 1.25f).apply { rightMargin = dp(8) })
        tuneBtns.addView(glossBtn, LinearLayout.LayoutParams(0, WRAP, 0.9f))
        add(cTune, tuneBtns, 10)

        // ==================== 2. МОДЕЛЬ И ГЕНЕРАЦИЯ ====================
        val cModel = sectionCard("Модель и генерация", IconId.SPARK)
        fieldLabel(cModel, "Основная модель", topDp = 0)
        eModel = field(Store.DEFAULT_MODEL, activeProfile.model)
        add(cModel, eModel, 4)

        val modelBtns = LinearLayout(this)
        modelBtns.orientation = LinearLayout.HORIZONTAL
        modelBtns.addView(miniBtn("🔍 Выбрать (${Store.modelIds(this, activeProfile).size})") {
            pickModelForField(eModel, "Основная модель")
        })
        val fLp = LinearLayout.LayoutParams(WRAP, WRAP)
        fLp.leftMargin = dp(8)
        modelBtns.addView(miniBtn("🔄 Загрузить с сервера") { loadModels(eModel) }, fLp)
        add(cModel, modelBtns, 8)

        if (activeProfile.proto == ApiProto.ANTHROPIC) {
            val chips = LinearLayout(this)
            chips.orientation = LinearLayout.HORIZONTAL
            for ((name, id) in Store.DEFAULT_MODELS) {
                val c = label(name, 12.5f, Pal.text, false)
                c.setPadding(dp(11), dp(6), dp(11), dp(6))
                c.background = withRipple(roundedStroke(Pal.bg, Pal.border, dp(1), dp(13).toFloat()))
                Anim.bindPress(c)
                c.setOnClickListener { eModel.setText(id) }
                val lp = LinearLayout.LayoutParams(WRAP, WRAP)
                lp.rightMargin = dp(7)
                chips.addView(c, lp)
            }
            val hs = HorizontalScrollView(this)
            hs.isHorizontalScrollBarEnabled = false
            hs.addView(chips)
            add(cModel, hs, 8)
        }

        fieldLabel(cModel, "Вспомогательная модель (автоназвания, память, сжатие)")
        eAuxModel = field("Пусто — использовать основную", activeProfile.auxModel)
        add(cModel, eAuxModel, 4)
        val auxBtns = LinearLayout(this)
        auxBtns.orientation = LinearLayout.HORIZONTAL
        auxBtns.addView(miniBtn("🔍 Выбрать") { pickModelForField(eAuxModel, "Вспомогательная модель") })
        val clearAuxLp = LinearLayout.LayoutParams(WRAP, WRAP)
        clearAuxLp.leftMargin = dp(8)
        auxBtns.addView(miniBtn("Как основная") { eAuxModel.setText("") }, clearAuxLp)
        add(cModel, auxBtns, 8)

        addDivider(cModel, 10)

        // Лимит токенов, температура и Top-P компактно
        fieldLabel(cModel, "Максимум токенов в ответе", topDp = 10)
        eMax = field("16384", Store.maxTokens(this).toString())
        eMax.inputType = InputType.TYPE_CLASS_NUMBER
        add(cModel, eMax, 4)

        val numRow = LinearLayout(this)
        numRow.orientation = LinearLayout.HORIZONTAL

        val colTemp = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        colTemp.addView(label("Температура (0–2)", 12.5f, Pal.sub, false))
        eTemp = field("авто", Store.temp(this))
        eTemp.inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
        add(colTemp, eTemp, 4)

        val colTopP = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        colTopP.addView(label("Top-P (0–1)", 12.5f, Pal.sub, false))
        eTopP = field("авто", Store.topP(this))
        eTopP.inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
        add(colTopP, eTopP, 4)

        val lpHalf1 = LinearLayout.LayoutParams(0, WRAP, 1f).apply { rightMargin = dp(8) }
        numRow.addView(colTemp, lpHalf1)
        numRow.addView(colTopP, LinearLayout.LayoutParams(0, WRAP, 1f))
        add(cModel, numRow, 10)
        add(cModel, label("Подсказка: 0.2 — точность и код · 0.7 — баланс · 0.9+ — креатив. Если сомневаетесь, нажмите «Подобрать автоматически» выше.", 11.5f, Pal.sub, false), 5)

        addDivider(cModel, 10)

        swStream = addSwitchRow(cModel, "Потоковый вывод (SSE)", "Текст появляется по мере генерации", Store.stream(this), topDp = 6)
        swCache = addSwitchRow(cModel, "Кэширование промпта", "Anthropic: экономит 75–90% входных токенов", activeProfile.supportsCache, topDp = 2)
        swWeb = addSwitchRow(cModel, "Веб-поиск Claude", "Только официальный API Anthropic", activeProfile.supportsWeb, topDp = 2)
        swThink = addSwitchRow(cModel, "Расширенное размышление", "Включает thinking-блок Anthropic", Store.think(this), topDp = 2)

        fieldLabel(cModel, "Бюджет токенов размышления", topDp = 6)
        eThinkBudget = field("8192", Store.thinkBudget(this).toString())
        eThinkBudget.inputType = InputType.TYPE_CLASS_NUMBER
        add(cModel, eThinkBudget, 4)

        // ==================== 3. ИНСТРУКЦИЯ И ПАМЯТЬ ====================
        val cMem = sectionCard("Инструкция и память", IconId.EDIT)
        fieldLabel(cMem, "Системная инструкция (можно очистить для моделей без цензуры)", topDp = 0)
        eSys = field("Пусто — без системной инструкции", Store.system(this))
        eSys.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
        eSys.minLines = 3
        eSys.gravity = Gravity.TOP
        add(cMem, eSys, 4)

        val sysBtns = LinearLayout(this)
        sysBtns.orientation = LinearLayout.HORIZONTAL
        sysBtns.addView(miniBtn("По умолчанию") { eSys.setText(Store.DEFAULT_SYSTEM) })
        val clSysLp = LinearLayout.LayoutParams(WRAP, WRAP)
        clSysLp.leftMargin = dp(8)
        sysBtns.addView(miniBtn("Очистить") { eSys.setText("") }, clSysLp)
        add(cMem, sysBtns, 8)

        fieldLabel(cMem, "О себе (отправляется с каждым запросом)")
        eProfile = field("Имя, проекты, стиль ответов", Store.profile(this))
        eProfile.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
        eProfile.minLines = 2
        eProfile.gravity = Gravity.TOP
        add(cMem, eProfile, 4)

        addDivider(cMem, 10)

        swAutoTitle = addSwitchRow(cMem, "Автоназвание чата", "Придумывает короткий заголовок после 1-го ответа", Store.autoTitle(this), topDp = 6)
        swAutoCompress = addSwitchRow(cMem, "Автосжатие контекста", "Сворачивает длинную историю для экономии токенов", Store.autoCompress(this), topDp = 2)
        swAutoMem = addSwitchRow(cMem, "Автопамять", "Обновляет заметки о вас после ответов", Store.autoMem(this), topDp = 2)

        fieldLabel(cMem, "Заметки автопамяти (можно править и стирать)", topDp = 6)
        eMem = field("Пока ничего не запомнено", Store.mem(this))
        eMem.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
        eMem.minLines = 3
        eMem.gravity = Gravity.TOP
        add(cMem, eMem, 4)

        // ==================== 4. ВНЕШНИЙ ВИД И ПОВЕДЕНИЕ ====================
        val cLook = sectionCard("Внешний вид и поведение", IconId.SPARK)
        fieldLabel(cLook, "Тема оформления (нажмите для мгновенного переключения)", topDp = 0)

        val curTheme = Store.themeId(this)
        val themeGrid = LinearLayout(this)
        themeGrid.orientation = LinearLayout.VERTICAL
        val themes = AppTheme.values()
        for (rowIdx in 0..1) {
            val tr = LinearLayout(this)
            tr.orientation = LinearLayout.HORIZONTAL
            for (colIdx in 0..1) {
                val th = themes[rowIdx * 2 + colIdx]
                val card = buildThemePreviewCard(th, th.id == curTheme)
                val clp = LinearLayout.LayoutParams(0, WRAP, 1f)
                if (colIdx == 0) clp.rightMargin = dp(8)
                tr.addView(card, clp)
            }
            val rlp = LinearLayout.LayoutParams(MATCH, WRAP)
            if (rowIdx > 0) rlp.topMargin = dp(8)
            themeGrid.addView(tr, rlp)
        }
        add(cLook, themeGrid, 8)

        addDivider(cLook, 12)

        // Живое превью размера текста на мини-диалоге
        val initSize = Store.textSize(this)
        lblSize = label("Размер текста: $initSize sp", 13.5f, Pal.text, true)
        add(cLook, lblSize, 10)

        val previewBox = LinearLayout(this)
        previewBox.orientation = LinearLayout.VERTICAL
        previewBox.setPadding(dp(12), dp(10), dp(12), dp(10))
        previewBox.background = roundedStroke(Pal.bg, Pal.border, dp(1), dp(12).toFloat())

        val prevUser = label("Привет! Как будет выглядеть текст?", initSize.toFloat(), Pal.userText, false)
        prevUser.setPadding(dp(11), dp(6), dp(11), dp(6))
        prevUser.background = roundedAsym(Pal.userBubble, Pal.border, dp(1), dp(14).toFloat(), dp(14).toFloat(), dp(4).toFloat(), dp(14).toFloat())
        val puLp = LinearLayout.LayoutParams(WRAP, WRAP)
        puLp.gravity = Gravity.END
        puLp.bottomMargin = dp(7)
        previewBox.addView(prevUser, puLp)

        val prevBot = label("Чётко, легко читается и без лишней нагрузки на глаза.", initSize.toFloat(), Pal.text, false)
        prevBot.typeface = Typeface.SERIF
        prevBot.setLineSpacing(0f, 1.18f)
        previewBox.addView(prevBot)
        add(cLook, previewBox, 8)

        seek = SeekBar(this)
        seek.max = 22
        seek.progress = initSize - 10
        styleSeekBar(seek)
        seek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(s: SeekBar?, p: Int, fromUser: Boolean) {
                val sz = p + 10
                lblSize.text = "Размер текста: $sz sp"
                prevUser.textSize = sz.toFloat()
                prevBot.textSize = sz.toFloat()
            }
            override fun onStartTrackingTouch(s: SeekBar?) {}
            override fun onStopTrackingTouch(s: SeekBar?) {}
        })
        add(cLook, seek, 6)

        addDivider(cLook, 8)

        val lblPad = label("Отступ сверху: ${Store.topPad(this)} dp", 13.5f, Pal.text, true)
        add(cLook, lblPad, 10)
        add(cLook, label("Сдвигает верхнюю панель вниз, если верхний край экрана не реагирует на касания", 12f, Pal.sub, false), 2)
        val padSeek = SeekBar(this)
        padSeek.max = 240
        padSeek.progress = Store.topPad(this)
        styleSeekBar(padSeek)
        padSeek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(s: SeekBar?, p: Int, fromUser: Boolean) {
                lblPad.text = "Отступ сверху: $p dp"
                topHeader.setPadding(dp(6), dp(4) + dp(p), dp(6), dp(4))
            }
            override fun onStartTrackingTouch(s: SeekBar?) {}
            override fun onStopTrackingTouch(s: SeekBar?) {
                Store.setTopPad(this@SettingsActivity, s?.progress ?: 0)
            }
        })
        add(cLook, padSeek, 6)

        addDivider(cLook, 8)

        swAnims = addSwitchRow(cLook, "Плавные анимации", "Переходы экранов, спойлеры и появление сообщений", Store.animations(this), topDp = 4)
        swHaptics = addSwitchRow(cLook, "Тактильный отклик", "Лёгкая вибрация при нажатии кнопок", Store.haptics(this), topDp = 2)

        // ==================== 5. ХРАНИЛИЩЕ И ДИАГНОСТИКА ====================
        val cStat = sectionCard("Хранилище и диагностика", IconId.BUG)
        tokStatsView = label("", 12.5f, Pal.sub, false)
        tokStatsView.setLineSpacing(0f, 1.25f)
        tokStatsView.setPadding(dp(12), dp(10), dp(12), dp(10))
        tokStatsView.background = roundedStroke(Pal.bg, Pal.border, dp(1), dp(11).toFloat())
        refreshTokenStats()
        cStat.addView(tokStatsView, LinearLayout.LayoutParams(MATCH, WRAP))

        if (!Diag.isBatteryUnrestricted(this)) {
            add(cStat, button("🔋 Отключить ограничения батареи (для фона)", false) {
                try {
                    startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
                } catch (_: Exception) {
                    Toast.makeText(this, "Откройте Настройки → Приложения → Claude Chat → Батарея", Toast.LENGTH_LONG).show()
                }
            }, 10)
        }

        add(cStat, button("🧹 Очистить лишние файлы и кэш", false) {
            val (cnt, freed) = Store.cleanOrphanAttachments(this)
            ThumbCache.clear()
            refreshTokenStats()
            val msg = if (cnt > 0) {
                "Удалено лишних файлов: $cnt (освобождено ${ExportHelper.formatBytes(freed)}), кэш очищен"
            } else {
                "Лишних файлов нет, кэш миниатюр очищен"
            }
            Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
        }, 10)

        val actRow = LinearLayout(this)
        actRow.orientation = LinearLayout.HORIZONTAL
        val diagBtn = button("🐞 Центр диагностики", false) {
            DiagHolder.open(this, null, emptyList(), "")
        }
        val resetBtn = button("Сбросить токены", false) {
            Store.resetTokens(this)
            refreshTokenStats()
            Toast.makeText(this, "Счётчик сброшен", Toast.LENGTH_SHORT).show()
        }
        actRow.addView(diagBtn, LinearLayout.LayoutParams(0, WRAP, 1f).apply { rightMargin = dp(8) })
        actRow.addView(resetBtn, LinearLayout.LayoutParams(0, WRAP, 1f))
        add(cStat, actRow, 10)

        // ==================== ЗАКРЕПЛЁННАЯ НИЖНЯЯ ПАНЕЛЬ СОХРАНЕНИЯ ====================
        val botSep = View(this)
        botSep.setBackgroundColor(Pal.border)
        botSep.alpha = 0.65f
        root.addView(botSep, LinearLayout.LayoutParams(MATCH, dp(1)))

        val footer = LinearLayout(this)
        footer.orientation = LinearLayout.HORIZONTAL
        footer.setBackgroundColor(Pal.bar)
        footer.setPadding(dp(12), dp(8), dp(12), dp(10))
        footer.addView(button("Сохранить изменения", true) { save() }, LinearLayout.LayoutParams(MATCH, WRAP))
        root.addView(footer, LinearLayout.LayoutParams(MATCH, WRAP))

        setContentView(root)
        refreshAdvisorCard()
        if (restoreScrollY > 0) {
            scrollView.post { scrollView.scrollTo(0, restoreScrollY) }
        }
    }

    private fun selectedProto(): ApiProto =
        if (rbOpenAi.isChecked) ApiProto.OPENAI else ApiProto.ANTHROPIC

    private fun selectedAuth(): AuthMode = when {
        rbAuthNone.isChecked -> AuthMode.NONE
        rbAuthB.isChecked -> AuthMode.BEARER
        else -> AuthMode.X_API_KEY
    }

    private fun showResult(text: String, color: Int) {
        result.visibility = View.VISIBLE
        result.setTextColor(color)
        result.text = text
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

    private fun loadModels(targetField: EditText = eModel) {
        val cfg = readCfg(false, 16)
        if (cfg.auth != AuthMode.NONE && cfg.key.isEmpty()) {
            showResult("Сначала введите ключ (или выберите «Без ключа» для локального сервера).", Pal.err)
            return
        }
        showResult("Загружаю список моделей…", Pal.sub)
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
                if (isFinishing || isDestroyed) return@post
                if (bad.isEmpty()) {
                    activeProfile.models = ids
                    Store.setModelIds(this, ids, activeProfile.id)
                    showResult("Загружено моделей: ${ids.size}.", Pal.ok)
                    showSearchablePicker(
                        title = "Модели (${ids.size})",
                        items = ids,
                        selected = targetField.text.toString().trim()
                    ) { picked ->
                        targetField.setText(picked)
                    }
                } else {
                    showResult(bad, Pal.err)
                }
            }
        }.start()
    }

    private fun test() {
        val cfg = readCfg(false, 32)
        if (cfg.auth != AuthMode.NONE && cfg.key.isEmpty()) {
            showResult("Сначала введите ключ (или выберите «Без ключа»).", Pal.err)
            return
        }
        showResult("Проверяю подключение (${cfg.proto.id})…", Pal.sub)
        Thread {
            var ok = ""
            var bad = ""
            try {
                val acc = StringBuilder()
                val r = Req(cfg).run(listOf(Msg("user", "Ответь одним словом: ок"))) { acc.append(it) }
                ok = "✅ Подключение работает! Ответ: ${acc.toString().trim().take(80)}" +
                    "\nТокены: ${r.inTok} вх / ${r.outTok} исх"
            } catch (e: ApiError) {
                bad = e.message ?: "Неизвестная ошибка"
            } catch (e: Exception) {
                bad = "Ошибка: " + e.message
            }
            handler.post {
                if (isFinishing || isDestroyed) return@post
                if (bad.isEmpty()) {
                    showResult(ok, Pal.ok)
                } else {
                    showResult(bad, Pal.err)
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
            supportsCache = swCache.isChecked,
            supportsWeb = swWeb.isChecked && proto == ApiProto.ANTHROPIC,
            extraHeaders = eHeaders.text.toString().trim()
        )
        Store.upsertProfile(this, updated, makeActive = true)

        val max = (eMax.text.toString().trim().toIntOrNull() ?: 16384).coerceIn(256, 200000)
        val budget = (eThinkBudget.text.toString().trim().toIntOrNull() ?: 8192).coerceIn(1024, 64000)
        Store.setMaxTokens(this, max)
        Store.setSystem(this, eSys.text.toString().trim())
        Store.setStream(this, swStream.isChecked)
        Store.setTemp(this, eTemp.text.toString())
        Store.setTopP(this, eTopP.text.toString())
        Store.setThink(this, swThink.isChecked)
        Store.setThinkBudget(this, budget)
        Store.setProfile(this, eProfile.text.toString().trim())
        Store.setMem(this, eMem.text.toString().trim(), swAutoMem.isChecked)
        Store.setAutoTitle(this, swAutoTitle.isChecked)
        Store.setAutoCompress(this, swAutoCompress.isChecked)
        Store.setPresetMode(this, if (swAutoPerTask.isChecked) Store.MODE_AUTO else selectedMode.id)
        Store.setTextSize(this, seek.progress + 10)
        Store.setAnimations(this, swAnims.isChecked)
        Store.setHaptics(this, swHaptics.isChecked)
        Anim.load(this)

        Toast.makeText(this, "Сохранено", Toast.LENGTH_SHORT).show()
        finishSmooth()
    }
}
