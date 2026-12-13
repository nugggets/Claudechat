package com.nugggets.claudechat

import android.app.Activity
import android.content.Intent
import android.graphics.Typeface
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TableLayout
import android.widget.TableRow
import android.widget.TextView
import java.io.File
import java.util.Calendar
import java.util.Locale

/**
 * Модульный рендерер сообщений:
 * - Нативная подсветка синтаксиса кода (Syntax.kt) и анимированное подтверждение копирования
 * - Плавно раскрывающийся спойлер «Размышления» с поворотом векторного шеврона
 * - Заголовок ассистента с аватаром-искрой и именем модели, современные асимметричные пузыри
 * - Анимация появления только новых сообщений без мерцания при перерисовке
 */
class MessageRenderer(
    private val activity: Activity,
    private val callbacks: Callbacks
) {
    interface Callbacks {
        fun onOpenSettings()
        fun onOpenWizard()
        fun onRetry()
        fun onPickModel()
        fun onShowDiag()
        fun onEditMsg(idx: Int)
        fun onDeleteMsg(idx: Int)
        fun onRegenerate()
        fun onSaveZip(zipName: String, files: Map<String, String>)
        fun onShowExtractedFiles(files: Map<String, String>, zipName: String)
        fun onStarterPrompt(text: String)
    }

    private val expandedThinking = HashMap<String, Boolean>()
    private val seenMsgIds = HashSet<String>()
    private var lastRenderedChatId = ""

    private var liveBubble: TextView? = null
    private var liveStatusView: TextView? = null
    private var liveThinkCard: LinearLayout? = null
    private var liveThinkChevron: ImageView? = null
    private var liveThinkTitle: TextView? = null
    private var liveThinkBody: TextView? = null
    private var liveMsgId: String = ""
    private var lastMdRenderMs: Long = 0L
    private var lastRenderedTextLen: Int = -1
    private var lastRenderedThinkLen: Int = -1

    fun clearLive() {
        liveBubble = null
        liveStatusView = null
        liveThinkCard = null
        liveThinkChevron = null
        liveThinkTitle = null
        liveThinkBody = null
        liveMsgId = ""
        lastMdRenderMs = 0L
        lastRenderedTextLen = -1
        lastRenderedThinkLen = -1
    }

    fun updateLiveStatus(task: ChatEngine.GenTask?) {
        val sv = liveStatusView ?: return
        if (task == null) return
        val st = task.status.ifEmpty { "ИИ обрабатывает запрос…" }
        sv.text = "$st (${task.elapsedSec()} с)"
    }

    /** Плавное обновление живого ответа: мысли и текст обновляются раздельно. */
    fun updateLiveText(msg: Msg, task: ChatEngine.GenTask?) {
        updateLiveStatus(task)

        val thCard = liveThinkCard
        val thChev = liveThinkChevron
        val thTitle = liveThinkTitle
        val thBody = liveThinkBody
        if (thCard != null && thChev != null && thTitle != null && thBody != null) {
            if (msg.thinking.isEmpty()) {
                thCard.visibility = View.GONE
            } else {
                thCard.visibility = View.VISIBLE
                val open = expandedThinking[msg.id] ?: msg.text.isEmpty()
                thTitle.text = "Размышления · ${fmtNum(msg.thinking.length)} симв."
                val targetRot = if (open) 90f else 0f
                if (thChev.rotation != targetRot) {
                    if (Anim.enabled) thChev.animate().rotation(targetRot).setDuration(180L).start()
                    else thChev.rotation = targetRot
                }
                thBody.visibility = if (open) View.VISIBLE else View.GONE
                if (open && msg.thinking.length != lastRenderedThinkLen) {
                    lastRenderedThinkLen = msg.thinking.length
                    thBody.text = msg.thinking
                }
            }
        }

        val tv = liveBubble ?: return
        val txt = msg.text
        if (txt.isEmpty()) {
            tv.text = if (msg.thinking.isNotEmpty()) "ИИ обдумывает ответ…" else "Ожидание первых токенов от модели…"
            return
        }
        if (txt.length == lastRenderedTextLen) return
        val now = System.currentTimeMillis()
        val mdCooldown = when {
            txt.length < 2500 -> 90L
            txt.length < 7000 -> 220L
            else -> 420L
        }
        if (now - lastMdRenderMs >= mdCooldown || lastRenderedTextLen < 0) {
            lastMdRenderMs = now
            lastRenderedTextLen = txt.length
            tv.text = Md.render(txt)
        } else {
            lastRenderedTextLen = txt.length
            tv.text = txt
        }
    }

    fun renderAll(box: LinearLayout, chat: Chat, isSending: Boolean, note: String) {
        box.removeAllViews()
        clearLive()
        val size = Store.textSize(activity).toFloat()

        // При переключении чата не проигрываем анимацию появления для всей старой истории
        val switchedChat = chat.id != lastRenderedChatId
        if (switchedChat) {
            lastRenderedChatId = chat.id
            seenMsgIds.clear()
            for (m in chat.msgs) seenMsgIds.add(m.id)
        }

        if (chat.msgs.isEmpty() && note.isEmpty()) {
            addGreeting(box, chat)
        }

        for ((i, m) in chat.msgs.withIndex()) {
            val isNew = !switchedChat && seenMsgIds.add(m.id)
            addBubble(box, chat, i, m, i == chat.msgs.size - 1, isSending, size, animateIn = isNew)
        }

        val lastIsUser = !isSending && chat.msgs.isNotEmpty() && chat.msgs.last().role == "user"
        if (note.isNotEmpty() || lastIsUser) {
            addNoticeCard(box, note, lastIsUser)
        }
    }

    private fun fmtNum(n: Int): String = String.format(Locale.getDefault(), "%,d", n)

    private fun timeGreeting(): String {
        val h = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
        return when (h) {
            in 5..11 -> "Доброе утро"
            in 12..17 -> "Добрый день"
            in 18..22 -> "Добрый вечер"
            else -> "Доброй ночи"
        }
    }

    private fun addGreeting(box: LinearLayout, chat: Chat) {
        val hero = LinearLayout(activity)
        hero.orientation = LinearLayout.VERTICAL
        hero.gravity = Gravity.CENTER_HORIZONTAL
        hero.setPadding(activity.dp(8), activity.dp(28), activity.dp(8), activity.dp(12))

        val badge = ImageView(activity)
        badge.setImageDrawable(VectorIcon(IconId.SPARK, Pal.user))
        badge.scaleType = ImageView.ScaleType.FIT_CENTER
        badge.setPadding(activity.dp(14), activity.dp(14), activity.dp(14), activity.dp(14))
        badge.background = roundedStroke(Pal.accentSoft, Pal.border, activity.dp(1), activity.dp(27).toFloat())
        val blp = LinearLayout.LayoutParams(activity.dp(54), activity.dp(54))
        blp.bottomMargin = activity.dp(14)
        hero.addView(badge, blp)
        Anim.fadeSlideIn(badge, dyDp = 10, durationMs = 240L, delayMs = 0L)

        val greet = activity.label(timeGreeting(), 26f, Pal.text, false)
        greet.typeface = Typeface.SERIF
        greet.gravity = Gravity.CENTER
        hero.addView(greet)
        Anim.fadeSlideIn(greet, dyDp = 10, durationMs = 240L, delayMs = 40L)

        val subGreet = activity.label("Чем могу помочь сегодня?", 14.5f, Pal.sub, false)
        subGreet.gravity = Gravity.CENTER
        subGreet.setPadding(0, activity.dp(4), 0, activity.dp(6))
        hero.addView(subGreet)
        Anim.fadeSlideIn(subGreet, dyDp = 8, durationMs = 240L, delayMs = 70L)

        val gp = Store.effectiveProfile(activity, chat)
        val needsKey = gp.auth != AuthMode.NONE && gp.key.isEmpty()

        if (needsKey) {
            val setupCard = LinearLayout(activity)
            setupCard.orientation = LinearLayout.VERTICAL
            setupCard.gravity = Gravity.CENTER_HORIZONTAL
            setupCard.setPadding(activity.dp(16), activity.dp(14), activity.dp(16), activity.dp(14))
            setupCard.background = roundedStroke(Pal.surface, Pal.user, activity.dp(1), activity.dp(16).toFloat())

            val st = activity.label("Укажите API-ключ для начала работы", 14f, Pal.text, true)
            st.gravity = Gravity.CENTER
            setupCard.addView(st)

            val ss = activity.label("Поддерживаются Anthropic, OpenRouter, DeepSeek, Venice AI и локальный сервер Termux.", 12.5f, Pal.sub, false)
            ss.gravity = Gravity.CENTER
            ss.setPadding(0, activity.dp(4), 0, activity.dp(12))
            setupCard.addView(ss)

            val wBtn = activity.label("🪄 Настроить за 30 секунд", 14.5f, Pal.white, true)
            wBtn.gravity = Gravity.CENTER
            wBtn.setPadding(activity.dp(20), activity.dp(11), activity.dp(20), activity.dp(11))
            wBtn.background = withRipple(rounded(Pal.user, activity.dp(12).toFloat()))
            Anim.bindPress(wBtn)
            wBtn.setOnClickListener { callbacks.onOpenWizard() }
            setupCard.addView(wBtn, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

            val b = activity.label("Открыть полные настройки", 13.5f, Pal.text, false)
            b.gravity = Gravity.CENTER
            b.setPadding(activity.dp(16), activity.dp(9), activity.dp(16), activity.dp(9))
            b.background = withRipple(roundedStroke(Pal.bg, Pal.border, activity.dp(1), activity.dp(12).toFloat()))
            Anim.bindPress(b)
            b.setOnClickListener { callbacks.onOpenSettings() }
            val blp2 = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            blp2.topMargin = activity.dp(8)
            setupCard.addView(b, blp2)

            val clp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            clp.topMargin = activity.dp(14)
            hero.addView(setupCard, clp)
            Anim.fadeSlideIn(setupCard, dyDp = 14, durationMs = 260L, delayMs = 100L)
        } else {
            val starters = listOf(
                Triple(IconId.TERMINAL, "Написать код", "Напиши чистую и рабочую реализацию на "),
                Triple(IconId.BUG, "Найти баг", "Помоги найти причину ошибки и исправить:\n"),
                Triple(IconId.SPARK, "План задачи", "Разбей задачу на понятные шаги и предложи архитектуру:\n"),
                Triple(IconId.EDIT, "Улучшить текст", "Отредактируй текст, сделай яснее и живее:\n")
            )

            val grid = LinearLayout(activity)
            grid.orientation = LinearLayout.VERTICAL
            val glp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            glp.topMargin = activity.dp(18)

            for (rowIdx in 0..1) {
                val r = LinearLayout(activity)
                r.orientation = LinearLayout.HORIZONTAL
                for (colIdx in 0..1) {
                    val idx = rowIdx * 2 + colIdx
                    val (ic, title, prompt) = starters[idx]
                    val card = LinearLayout(activity)
                    card.orientation = LinearLayout.VERTICAL
                    card.setPadding(activity.dp(13), activity.dp(12), activity.dp(13), activity.dp(12))
                    card.background = withRipple(
                        roundedStroke(Pal.surface, Pal.border, activity.dp(1), activity.dp(15).toFloat())
                    )
                    Anim.bindPress(card, scaleDown = 0.96f)
                    card.setOnClickListener { callbacks.onStarterPrompt(prompt) }

                    val icView = ImageView(activity)
                    icView.setImageDrawable(VectorIcon(ic, Pal.user, 1.9f))
                    icView.scaleType = ImageView.ScaleType.FIT_CENTER
                    val icLp = LinearLayout.LayoutParams(activity.dp(19), activity.dp(19))
                    icLp.bottomMargin = activity.dp(8)
                    card.addView(icView, icLp)

                    val tvTitle = activity.label(title, 13.5f, Pal.text, true)
                    tvTitle.maxLines = 1
                    tvTitle.ellipsize = TextUtils.TruncateAt.END
                    card.addView(tvTitle)

                    val preview = prompt.replace("\n", " ").trim().take(34) + "…"
                    val tvSub = activity.label(preview, 11.5f, Pal.sub, false)
                    tvSub.maxLines = 2
                    tvSub.ellipsize = TextUtils.TruncateAt.END
                    tvSub.setPadding(0, activity.dp(3), 0, 0)
                    card.addView(tvSub)

                    val clp = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f)
                    if (colIdx == 0) clp.rightMargin = activity.dp(8)
                    r.addView(card, clp)
                    Anim.fadeSlideIn(card, dyDp = 14, durationMs = 240L, delayMs = 90L + idx * 45L)
                }
                val rlp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                if (rowIdx > 0) rlp.topMargin = activity.dp(8)
                grid.addView(r, rlp)
            }
            hero.addView(grid, glp)

            val tip = activity.label("Ответы продолжают генерироваться даже при сворачивании приложения", 11.5f, Pal.sub, false)
            tip.gravity = Gravity.CENTER
            tip.setPadding(activity.dp(8), activity.dp(16), activity.dp(8), 0)
            hero.addView(tip)
            Anim.fadeSlideIn(tip, dyDp = 8, durationMs = 260L, delayMs = 260L)
        }

        box.addView(hero, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
    }

    private fun addNoticeCard(box: LinearLayout, note: String, lastIsUser: Boolean) {
        val card = LinearLayout(activity)
        card.orientation = LinearLayout.VERTICAL
        card.setPadding(activity.dp(14), activity.dp(12), activity.dp(14), activity.dp(12))
        card.background = roundedStroke(Pal.surface, Pal.border, activity.dp(1), activity.dp(14).toFloat())

        val msgText = note.ifEmpty { "Ответ на последнее сообщение ещё не получен." }
        val n = activity.label(msgText, 13.5f, Pal.err, false)
        n.setTextIsSelectable(true)
        card.addView(n)

        if (lastIsUser) {
            val btnRow = LinearLayout(activity)
            btnRow.orientation = LinearLayout.HORIZONTAL
            btnRow.gravity = Gravity.CENTER_VERTICAL
            btnRow.setPadding(0, activity.dp(10), 0, 0)

            val retryBtn = activity.label("Повторить", 13.5f, Pal.white, true)
            retryBtn.setPadding(activity.dp(14), activity.dp(8), activity.dp(14), activity.dp(8))
            retryBtn.background = withRipple(rounded(Pal.user, activity.dp(11).toFloat()))
            Anim.bindPress(retryBtn)
            retryBtn.setOnClickListener { callbacks.onRetry() }
            btnRow.addView(retryBtn)

            val modelBtn = activity.label("Модель", 13.5f, Pal.text, false)
            modelBtn.setPadding(activity.dp(12), activity.dp(8), activity.dp(12), activity.dp(8))
            modelBtn.background = withRipple(roundedStroke(Pal.bg, Pal.border, activity.dp(1), activity.dp(11).toFloat()))
            Anim.bindPress(modelBtn)
            val mlp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            mlp.leftMargin = activity.dp(8)
            modelBtn.setOnClickListener { callbacks.onPickModel() }
            btnRow.addView(modelBtn, mlp)

            val diagBtn = activity.iconBtn(IconId.BUG, iconDp = 18, tint = Pal.text, padH = 10, padV = 8, bgColor = Pal.bg, radiusDp = 11) {
                callbacks.onShowDiag()
            }
            val dlp = LinearLayout.LayoutParams(activity.dp(38), activity.dp(36))
            dlp.leftMargin = activity.dp(8)
            btnRow.addView(diagBtn, dlp)

            card.addView(btnRow)
        }

        val lp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        lp.topMargin = activity.dp(10)
        box.addView(card, lp)
        Anim.fadeSlideIn(card, dyDp = 10, durationMs = 200L)
    }

    private fun attView(a: Att): View {
        if (a.isImage) {
            val f = File(Store.attDir(activity), a.file)
            if (f.exists()) {
                val iv = ImageView(activity)
                iv.adjustViewBounds = true
                iv.maxHeight = activity.dp(260)
                iv.scaleType = ImageView.ScaleType.FIT_CENTER
                iv.setBackgroundColor(Pal.code)
                ThumbCache.bind(activity, a, iv) { bmp -> ExportHelper.showImage(activity, bmp, a.name) }
                val lp = LinearLayout.LayoutParams(activity.dp(220), ViewGroup.LayoutParams.WRAP_CONTENT)
                lp.bottomMargin = activity.dp(6)
                iv.layoutParams = lp
                return iv
            }
        }
        val icon = when {
            a.isImage -> "🖼 "
            a.isZip -> "📦 "
            else -> "📄 "
        }
        val f = File(Store.attDir(activity), a.file)
        val tokEst = Files.estimateAttTokens(activity, a)
        val tokPart = if (tokEst > 0) " · ~${Files.formatTokens(tokEst)} тк" else ""
        val sizeInfo = if (f.exists()) " (${maxOf(1L, f.length() / 1024)} КБ$tokPart)" else ""
        val t = activity.label(icon + a.name + sizeInfo, 13.5f, Pal.text, true)
        t.maxLines = 2
        t.ellipsize = TextUtils.TruncateAt.END
        t.setPadding(activity.dp(10), activity.dp(6), activity.dp(10), activity.dp(6))
        t.background = withRipple(rounded(0x22808080, activity.dp(10).toFloat()))
        Anim.bindPress(t, scaleDown = 0.96f)
        t.setOnClickListener { ExportHelper.previewAtt(activity, a) }
        val lp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        lp.bottomMargin = activity.dp(6)
        t.layoutParams = lp
        return t
    }

    private fun pillBtn(t: String, filled: Boolean, a: () -> Unit): TextView {
        val b = activity.label(t, 12.5f, if (filled) Pal.white else Pal.text, true)
        b.setPadding(activity.dp(12), activity.dp(7), activity.dp(12), activity.dp(7))
        b.background = withRipple(
            if (filled) rounded(Pal.user, activity.dp(11).toFloat())
            else roundedStroke(Pal.surface, Pal.border, activity.dp(1), activity.dp(11).toFloat())
        )
        Anim.bindPress(b)
        b.setOnClickListener { a() }
        return b
    }

    /** Компактная векторная кнопка действия под сообщением. */
    private fun msgActionBtn(icon: IconId, tint: Int = Pal.sub, onClick: (ImageView) -> Unit): ImageView {
        val iv = ImageView(activity)
        iv.setImageDrawable(VectorIcon(icon, tint, 1.85f))
        iv.scaleType = ImageView.ScaleType.FIT_CENTER
        iv.setPadding(activity.dp(7), activity.dp(7), activity.dp(7), activity.dp(7))
        iv.background = withRipple(rounded(0x00000000, activity.dp(9).toFloat()))
        Anim.bindPress(iv, scaleDown = 0.86f)
        iv.setOnClickListener { onClick(iv) }
        return iv
    }

    /** Временное анимированное подтверждение копирования (иконка превращается в зелёную галочку ✓). */
    private fun flashCopiedIcon(iv: ImageView, originalIcon: IconId = IconId.COPY, originalTint: Int = Pal.sub) {
        iv.setImageDrawable(VectorIcon(IconId.CHECK, Pal.ok, 2.2f))
        Anim.pulse(iv)
        iv.removeCallbacks(null)
        iv.postDelayed({
            iv.setImageDrawable(VectorIcon(originalIcon, originalTint, 1.85f))
        }, 1600L)
    }

    private fun showTuneExplainDialog(badge: String, explain: String) {
        val sv = android.widget.ScrollView(activity)
        val tv = activity.label(explain, 13f, Pal.text, false)
        tv.setLineSpacing(0f, 1.22f)
        tv.setPadding(activity.dp(18), activity.dp(12), activity.dp(18), activity.dp(14))
        tv.setTextIsSelectable(true)
        sv.addView(tv)
        activity.dlg()
            .setTitle("Почему выбраны эти настройки ($badge)")
            .setView(sv)
            .setPositiveButton("Понятно", null)
            .setNeutralButton("❓ Словарь") { _, _ ->
                val gsv = android.widget.ScrollView(activity)
                val gtv = activity.label(AiTuner.glossaryText(), 13f, Pal.text, false)
                gtv.setLineSpacing(0f, 1.24f)
                gtv.setPadding(activity.dp(18), activity.dp(12), activity.dp(18), activity.dp(14))
                gtv.setTextIsSelectable(true)
                gsv.addView(gtv)
                activity.dlg()
                    .setTitle("❓ Словарь настроек ИИ")
                    .setView(gsv)
                    .setPositiveButton("Понятно", null)
                    .show()
            }
            .show()
    }

    /** Маленькая шапка ассистента: мини-аватар искры + имя модели + кликабельный бейдж режима подбора. */
    private fun buildAssistantHeader(m: Msg): LinearLayout {
        val row = LinearLayout(activity)
        row.orientation = LinearLayout.HORIZONTAL
        row.gravity = Gravity.CENTER_VERTICAL
        row.setPadding(activity.dp(2), 0, activity.dp(2), activity.dp(6))

        val avatar = ImageView(activity)
        avatar.setImageDrawable(VectorIcon(IconId.SPARK, Pal.user))
        avatar.scaleType = ImageView.ScaleType.FIT_CENTER
        avatar.setPadding(activity.dp(4), activity.dp(4), activity.dp(4), activity.dp(4))
        avatar.background = rounded(Pal.accentSoft, activity.dp(11).toFloat())
        val avLp = LinearLayout.LayoutParams(activity.dp(22), activity.dp(22))
        avLp.rightMargin = activity.dp(7)
        row.addView(avatar, avLp)

        val shortModel = m.model.substringAfterLast('/').ifBlank { "Ассистент" }
        val mdl = activity.label(shortModel, 12f, Pal.sub, true)
        mdl.maxLines = 1
        mdl.ellipsize = TextUtils.TruncateAt.END
        row.addView(mdl, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))

        if (m.tuneBadge.isNotEmpty()) {
            val isAuto = m.tuneBadge.startsWith("✨")
            val chip = activity.label(m.tuneBadge, 11f, if (isAuto) Pal.user else Pal.sub, true)
            chip.maxLines = 1
            chip.setPadding(activity.dp(8), activity.dp(3), activity.dp(8), activity.dp(3))
            chip.background = withRipple(
                if (isAuto) roundedStroke(Pal.accentSoft, Pal.border, activity.dp(1), activity.dp(10).toFloat())
                else roundedStroke(Pal.surface, Pal.border, activity.dp(1), activity.dp(10).toFloat())
            )
            if (m.tuneExplain.isNotEmpty()) {
                Anim.bindPress(chip, scaleDown = 0.94f)
                chip.setOnClickListener { showTuneExplainDialog(m.tuneBadge, m.tuneExplain) }
            }
            val clp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            clp.leftMargin = activity.dp(6)
            row.addView(chip, clp)
        }
        return row
    }

    /** Сворачиваемая карточка «Размышления» с плавным поворотом шеврона и анимацией раскрытия. */
    private fun buildThinkingSpoiler(msgId: String, thinking: String, size: Float): LinearLayout {
        val card = LinearLayout(activity)
        card.orientation = LinearLayout.VERTICAL
        card.background = roundedStroke(Pal.thinkBg, Pal.border, activity.dp(1), activity.dp(12).toFloat())

        var expanded = expandedThinking[msgId] == true

        val headRow = LinearLayout(activity)
        headRow.orientation = LinearLayout.HORIZONTAL
        headRow.gravity = Gravity.CENTER_VERTICAL
        headRow.setPadding(activity.dp(10), activity.dp(9), activity.dp(12), activity.dp(9))
        headRow.background = withRipple(rounded(0x00000000, activity.dp(12).toFloat()))

        val chev = ImageView(activity)
        chev.setImageDrawable(VectorIcon(IconId.CHEVRON_RIGHT, Pal.sub, 2.1f))
        chev.rotation = if (expanded) 90f else 0f
        val chevLp = LinearLayout.LayoutParams(activity.dp(16), activity.dp(16))
        chevLp.rightMargin = activity.dp(7)
        headRow.addView(chev, chevLp)

        val title = activity.label("Размышления · ${fmtNum(thinking.length)} симв.", 12.5f, Pal.sub, true)
        title.maxLines = 1
        title.ellipsize = TextUtils.TruncateAt.END
        headRow.addView(title, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))

        val bodyWrap = LinearLayout(activity)
        bodyWrap.orientation = LinearLayout.VERTICAL
        bodyWrap.setPadding(activity.dp(12), 0, activity.dp(12), activity.dp(10))
        bodyWrap.visibility = if (expanded) View.VISIBLE else View.GONE

        val divider = View(activity)
        divider.setBackgroundColor(Pal.border)
        divider.alpha = 0.65f
        val dlp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, activity.dp(1))
        dlp.bottomMargin = activity.dp(8)
        bodyWrap.addView(divider, dlp)

        val body = TextView(activity)
        body.textSize = (size - 1.5f).coerceAtLeast(11f)
        body.setTextColor(Pal.sub)
        body.setLineSpacing(0f, 1.18f)
        body.setTextIsSelectable(true)
        body.text = thinking
        bodyWrap.addView(body)

        val copyBtn = activity.label("Копировать мысли", 12f, Pal.sub, true)
        copyBtn.setPadding(activity.dp(8), activity.dp(5), activity.dp(8), activity.dp(5))
        copyBtn.background = withRipple(roundedStroke(Pal.bg, Pal.border, activity.dp(1), activity.dp(8).toFloat()))
        Anim.bindPress(copyBtn)
        copyBtn.setOnClickListener {
            ExportHelper.copy(activity, thinking)
            copyBtn.text = "✓ Скопировано"
            copyBtn.setTextColor(Pal.ok)
            Anim.pulse(copyBtn)
            copyBtn.postDelayed({
                copyBtn.text = "Копировать мысли"
                copyBtn.setTextColor(Pal.sub)
            }, 1600L)
        }
        val cpLp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        cpLp.topMargin = activity.dp(8)
        bodyWrap.addView(copyBtn, cpLp)

        headRow.setOnClickListener {
            Anim.haptic(headRow, false)
            expanded = !expanded
            expandedThinking[msgId] = expanded
            val rot = if (expanded) 90f else 0f
            if (Anim.enabled) {
                chev.animate().rotation(rot).setDuration(190L).start()
            } else {
                chev.rotation = rot
            }
            if (expanded) {
                bodyWrap.visibility = View.VISIBLE
                Anim.fadeSlideIn(bodyWrap, dyDp = 6, durationMs = 190L)
            } else {
                bodyWrap.visibility = View.GONE
            }
        }

        card.addView(headRow, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        card.addView(bodyWrap, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        return card
    }

    /** Карточка блока кода с подсветкой синтаксиса, числом строк и кнопками в шапке. */
    private fun buildCodeCard(block: MdBlock.Code, blockIdx: Int, size: Float): LinearLayout {
        val r = activity.dp(12).toFloat()
        val card = LinearLayout(activity)
        card.orientation = LinearLayout.VERTICAL
        card.background = roundedStroke(Pal.code, Pal.border, activity.dp(1), r)

        val header = LinearLayout(activity)
        header.orientation = LinearLayout.HORIZONTAL
        header.gravity = Gravity.CENTER_VERTICAL
        header.background = roundedTop(Pal.codeHead, r)
        header.setPadding(activity.dp(12), activity.dp(6), activity.dp(6), activity.dp(6))

        val ext = ExportHelper.extFor(block.lang)
        val lineCount = block.code.count { it == '\n' } + 1
        val titleStr = when {
            block.fileName.isNotEmpty() -> block.fileName
            block.lang.isNotEmpty() -> block.lang.lowercase()
            else -> "код"
        }
        val title = activity.label("$titleStr · $lineCount стр.", 11.5f, Pal.sub, true)
        title.maxLines = 1
        title.ellipsize = TextUtils.TruncateAt.MIDDLE
        header.addView(title, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))

        if (ext == "html" || ext == "svg") {
            val openBtn = activity.label("▶ Открыть", 11.5f, Pal.white, true)
            openBtn.setPadding(activity.dp(10), activity.dp(5), activity.dp(10), activity.dp(5))
            openBtn.background = withRipple(rounded(Pal.user, activity.dp(8).toFloat()))
            Anim.bindPress(openBtn)
            openBtn.setOnClickListener {
                ArtHolder.rawCode = block.code
                ArtHolder.html = if (ext == "svg") {
                    "<!doctype html><html><body style=\"margin:0;display:flex;justify-content:center;align-items:center;min-height:100vh;background:#fff\">${block.code}</body></html>"
                } else block.code
                val artName = if (block.fileName.isNotEmpty()) {
                    block.fileName.substringAfterLast('/')
                } else {
                    "artifact-${System.currentTimeMillis() / 1000 % 100000}.$ext"
                }
                ArtHolder.title = artName
                ArtHolder.fileName = artName
                activity.startActivity(Intent(activity, ArtifactActivity::class.java))
                Anim.openTransition(activity)
            }
            val olp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            olp.leftMargin = activity.dp(6)
            header.addView(openBtn, olp)
        }

        val saveBtn = activity.iconBtn(IconId.SAVE, iconDp = 16, tint = Pal.sub, padH = 7, padV = 6, radiusDp = 8) {
            val defaultName = if (block.fileName.isNotEmpty()) {
                block.fileName.substringAfterLast('/')
            } else {
                "claude-${System.currentTimeMillis() / 1000 % 100000}-${blockIdx + 1}.$ext"
            }
            ExportHelper.saveTextToDownloads(activity, defaultName, block.code)
        }
        val slp = LinearLayout.LayoutParams(activity.dp(32), activity.dp(30))
        slp.leftMargin = activity.dp(4)
        header.addView(saveBtn, slp)

        val copyChip = activity.label("Копировать", 11.5f, Pal.text, true)
        copyChip.setPadding(activity.dp(9), activity.dp(5), activity.dp(9), activity.dp(5))
        copyChip.background = withRipple(roundedStroke(Pal.surface, Pal.border, activity.dp(1), activity.dp(8).toFloat()))
        Anim.bindPress(copyChip)
        copyChip.setOnClickListener {
            ExportHelper.copy(activity, block.code)
            copyChip.text = "✓ Скопировано"
            copyChip.setTextColor(Pal.ok)
            Anim.pulse(copyChip)
            copyChip.postDelayed({
                copyChip.text = "Копировать"
                copyChip.setTextColor(Pal.text)
            }, 1600L)
        }
        val clp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        clp.leftMargin = activity.dp(4)
        header.addView(copyChip, clp)

        card.addView(header, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        val sep = View(activity)
        sep.setBackgroundColor(Pal.border)
        sep.alpha = 0.55f
        card.addView(sep, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, activity.dp(1)))

        val hsv = HorizontalScrollView(activity)
        hsv.isHorizontalScrollBarEnabled = true
        val tv = TextView(activity)
        tv.typeface = Typeface.MONOSPACE
        tv.textSize = (size - 2.2f).coerceIn(10f, 22f)
        tv.setTextColor(Pal.text)
        tv.setLineSpacing(0f, 1.22f)
        tv.setHorizontallyScrolling(true)
        tv.setTextIsSelectable(true)
        tv.setPadding(activity.dp(12), activity.dp(10), activity.dp(12), activity.dp(11))
        tv.text = Syntax.highlight(block.code, block.lang)
        hsv.addView(tv, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        card.addView(hsv, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        return card
    }

    /** Нативная горизонтально прокручиваемая карточка Markdown-таблицы. */
    private fun buildTableCard(block: MdBlock.Table, size: Float): LinearLayout {
        val card = LinearLayout(activity)
        card.orientation = LinearLayout.VERTICAL
        card.background = roundedStroke(Pal.bg, Pal.border, activity.dp(1), activity.dp(12).toFloat())

        val hsv = HorizontalScrollView(activity)
        hsv.isHorizontalScrollBarEnabled = true

        val table = TableLayout(activity)
        table.setPadding(activity.dp(1), activity.dp(1), activity.dp(1), activity.dp(1))

        val colCount = maxOf(block.headers.size, block.rows.maxOfOrNull { it.size } ?: 0)
        val cellTextSize = (size - 2f).coerceIn(11f, 20f)
        val maxColPx = activity.dp(240)

        fun makeRow(cells: List<String>, isHeader: Boolean, rowIndex: Int): TableRow {
            val tr = TableRow(activity)
            val bgColor = when {
                isHeader -> Pal.tableHead
                rowIndex % 2 == 1 -> Pal.field
                else -> Pal.bg
            }
            tr.setBackgroundColor(bgColor)
            for (c in 0 until colCount) {
                val cellText = cells.getOrElse(c) { "" }
                val tv = TextView(activity)
                tv.textSize = cellTextSize
                tv.setTextColor(Pal.text)
                if (isHeader) tv.setTypeface(tv.typeface, Typeface.BOLD)
                tv.maxWidth = maxColPx
                tv.setPadding(activity.dp(10), activity.dp(7), activity.dp(10), activity.dp(7))
                tv.setTextIsSelectable(true)
                tv.movementMethod = SelectableLinkMovementMethod
                tv.text = Md.renderInline(cellText)
                tr.addView(tv)
            }
            return tr
        }

        table.addView(makeRow(block.headers, isHeader = true, rowIndex = 0))
        for ((idx, r) in block.rows.withIndex()) {
            val sep = View(activity)
            sep.setBackgroundColor(Pal.border)
            table.addView(sep, TableLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, activity.dp(1)))
            table.addView(makeRow(r, isHeader = false, rowIndex = idx))
        }

        hsv.addView(table, ViewGroup.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        card.addView(hsv, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        return card
    }

    private fun buildRichTextView(markdown: String, size: Float): TextView {
        val tv = TextView(activity)
        tv.textSize = size
        tv.setTextColor(Pal.text)
        tv.setLinkTextColor(Pal.link)
        tv.typeface = Typeface.SERIF
        tv.setLineSpacing(0f, 1.2f)
        tv.setTextIsSelectable(true)
        tv.movementMethod = SelectableLinkMovementMethod
        tv.text = Md.render(markdown)
        return tv
    }

    private fun addBubble(
        box: LinearLayout,
        chat: Chat,
        idx: Int,
        m: Msg,
        isLast: Boolean,
        isSending: Boolean,
        size: Float,
        animateIn: Boolean
    ) {
        val user = m.role == "user"
        val live = isSending && isLast && !user
        val actSize = activity.dp(32)

        if (user) {
            val group = LinearLayout(activity)
            group.orientation = LinearLayout.VERTICAL
            group.gravity = Gravity.END

            val rBig = activity.dp(20).toFloat()
            val rTail = activity.dp(6).toFloat()
            val bubbleBg = roundedAsym(Pal.userBubble, Pal.border, activity.dp(1), rBig, rBig, rTail, rBig)

            val tv = TextView(activity)
            tv.textSize = size
            tv.setTextColor(Pal.userText)
            tv.setLinkTextColor(Pal.link)
            tv.setLineSpacing(0f, 1.15f)
            tv.setTextIsSelectable(true)
            tv.movementMethod = SelectableLinkMovementMethod
            tv.text = if (m.text.contains("http://") || m.text.contains("https://")) Md.renderInline(m.text) else m.text

            val bLp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            bLp.leftMargin = activity.dp(42)

            if (m.atts.isNotEmpty()) {
                val wrap = LinearLayout(activity)
                wrap.orientation = LinearLayout.VERTICAL
                wrap.setPadding(activity.dp(12), activity.dp(9), activity.dp(12), activity.dp(8))
                wrap.background = bubbleBg
                for (a in m.atts) wrap.addView(attView(a))
                if (m.text.isNotEmpty()) {
                    wrap.addView(tv, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
                }
                group.addView(wrap, bLp)
            } else {
                tv.setPadding(activity.dp(14), activity.dp(10), activity.dp(14), activity.dp(10))
                tv.background = bubbleBg
                group.addView(tv, bLp)
            }

            val row = LinearLayout(activity)
            row.orientation = LinearLayout.HORIZONTAL
            row.gravity = Gravity.CENTER_VERTICAL
            row.setPadding(0, activity.dp(2), activity.dp(2), 0)
            row.addView(msgActionBtn(IconId.COPY) { iv ->
                ExportHelper.copy(activity, m.text)
                flashCopiedIcon(iv)
            }, LinearLayout.LayoutParams(actSize, actSize))
            row.addView(msgActionBtn(IconId.EDIT) { callbacks.onEditMsg(idx) }, LinearLayout.LayoutParams(actSize, actSize))
            row.addView(msgActionBtn(IconId.TRASH) { callbacks.onDeleteMsg(idx) }, LinearLayout.LayoutParams(actSize, actSize))
            group.addView(row, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))

            val glp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            glp.topMargin = activity.dp(10)
            box.addView(group, glp)
            if (animateIn) Anim.fadeSlideIn(group, dyDp = 12, durationMs = 210L)
            return
        }

        // ---- Живой потоковый ответ ассистента ----
        if (live) {
            val wrap = LinearLayout(activity)
            wrap.orientation = LinearLayout.VERTICAL
            wrap.setPadding(activity.dp(4), activity.dp(8), activity.dp(4), activity.dp(8))

            wrap.addView(buildAssistantHeader(m))

            val statusRow = LinearLayout(activity)
            statusRow.orientation = LinearLayout.HORIZONTAL
            statusRow.gravity = Gravity.CENTER_VERTICAL
            statusRow.setPadding(activity.dp(10), activity.dp(7), activity.dp(10), activity.dp(7))
            statusRow.background = roundedStroke(Pal.surface, Pal.border, activity.dp(1), activity.dp(11).toFloat())

            val dots = PulseDotsView(activity, Pal.user)
            statusRow.addView(dots, LinearLayout.LayoutParams(activity.dp(30), activity.dp(16)))

            val sv = activity.label("", 12f, Pal.sub, true)
            val slp = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            slp.leftMargin = activity.dp(8)
            statusRow.addView(sv, slp)
            liveStatusView = sv
            updateLiveStatus(ChatEngine.taskOf(chat.id))

            val srlp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            srlp.bottomMargin = activity.dp(8)
            wrap.addView(statusRow, srlp)

            // Живой спойлер размышлений с поворотным шевроном
            val thCard = LinearLayout(activity)
            thCard.orientation = LinearLayout.VERTICAL
            thCard.background = roundedStroke(Pal.thinkBg, Pal.border, activity.dp(1), activity.dp(12).toFloat())

            val thHeadRow = LinearLayout(activity)
            thHeadRow.orientation = LinearLayout.HORIZONTAL
            thHeadRow.gravity = Gravity.CENTER_VERTICAL
            thHeadRow.setPadding(activity.dp(10), activity.dp(8), activity.dp(12), activity.dp(8))

            val thChev = ImageView(activity)
            thChev.setImageDrawable(VectorIcon(IconId.CHEVRON_RIGHT, Pal.sub, 2.1f))
            val thChevLp = LinearLayout.LayoutParams(activity.dp(16), activity.dp(16))
            thChevLp.rightMargin = activity.dp(7)
            thHeadRow.addView(thChev, thChevLp)

            val thTitle = activity.label("", 12.5f, Pal.sub, true)
            thHeadRow.addView(thTitle, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))

            val thBody = TextView(activity)
            thBody.textSize = (size - 1.5f).coerceAtLeast(11f)
            thBody.setTextColor(Pal.sub)
            thBody.setLineSpacing(0f, 1.18f)
            thBody.setPadding(activity.dp(12), 0, activity.dp(12), activity.dp(10))
            thBody.setTextIsSelectable(true)

            thHeadRow.setOnClickListener {
                Anim.haptic(thHeadRow, false)
                val cur = expandedThinking[m.id] ?: m.text.isEmpty()
                expandedThinking[m.id] = !cur
                updateLiveText(m, ChatEngine.taskOf(chat.id))
            }
            thCard.addView(thHeadRow, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            thCard.addView(thBody, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            val thLp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            thLp.bottomMargin = activity.dp(8)
            wrap.addView(thCard, thLp)

            liveThinkCard = thCard
            liveThinkChevron = thChev
            liveThinkTitle = thTitle
            liveThinkBody = thBody
            liveMsgId = m.id

            val tv = TextView(activity)
            tv.textSize = size
            tv.setTextColor(Pal.text)
            tv.setLinkTextColor(Pal.link)
            tv.typeface = Typeface.SERIF
            tv.setLineSpacing(0f, 1.2f)
            tv.setTextIsSelectable(true)
            liveBubble = tv
            wrap.addView(tv, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

            updateLiveText(m, ChatEngine.taskOf(chat.id))

            val lp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            lp.topMargin = activity.dp(8)
            box.addView(wrap, lp)
            if (animateIn) Anim.fadeSlideIn(wrap, dyDp = 10, durationMs = 200L)
            return
        }

        // ---- Завершённый ответ ассистента ----
        val group = LinearLayout(activity)
        group.orientation = LinearLayout.VERTICAL
        group.setPadding(activity.dp(4), activity.dp(8), activity.dp(4), activity.dp(2))

        group.addView(buildAssistantHeader(m))

        if (m.thinking.isNotEmpty()) {
            val spLp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            spLp.bottomMargin = activity.dp(8)
            group.addView(buildThinkingSpoiler(m.id, m.thinking, size), spLp)
        }

        if (m.text.isNotEmpty()) {
            val blocks = Md.parseBlocks(m.text)
            var codeIdx = 0
            for ((bIdx, blk) in blocks.withIndex()) {
                val blp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                if (bIdx > 0) blp.topMargin = activity.dp(9)
                when (blk) {
                    is MdBlock.Text -> group.addView(buildRichTextView(blk.markdown, size), blp)
                    is MdBlock.Code -> {
                        group.addView(buildCodeCard(blk, codeIdx, size), blp)
                        codeIdx++
                    }
                    is MdBlock.Table -> group.addView(buildTableCard(blk, size), blp)
                }
            }
            addDevActions(group, chat, m.text)
        }

        val row = LinearLayout(activity)
        row.orientation = LinearLayout.HORIZONTAL
        row.gravity = Gravity.CENTER_VERTICAL
        row.setPadding(0, activity.dp(4), 0, 0)
        row.addView(msgActionBtn(IconId.COPY) { iv ->
            ExportHelper.copy(activity, m.text)
            flashCopiedIcon(iv)
        }, LinearLayout.LayoutParams(actSize, actSize))
        row.addView(msgActionBtn(IconId.SHARE) { ExportHelper.shareText(activity, m.text) }, LinearLayout.LayoutParams(actSize, actSize))
        if (isLast) {
            row.addView(msgActionBtn(IconId.REFRESH) { callbacks.onRegenerate() }, LinearLayout.LayoutParams(actSize, actSize))
        }
        row.addView(msgActionBtn(IconId.TRASH) { callbacks.onDeleteMsg(idx) }, LinearLayout.LayoutParams(actSize, actSize))

        if (m.elapsedMs > 0 || m.outTok > 0) {
            val metaParts = mutableListOf<String>()
            if (m.outTok > 0) metaParts.add("${m.outTok} тк")
            if (m.elapsedMs >= 1000L) metaParts.add("${m.elapsedMs / 1000} с")
            if (metaParts.isNotEmpty()) {
                val meta = activity.label(" · " + metaParts.joinToString(" · "), 11f, Pal.sub, false)
                meta.setPadding(activity.dp(4), 0, activity.dp(4), 0)
                row.addView(meta)
            }
        }
        group.addView(row, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        val lp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        lp.topMargin = activity.dp(8)
        lp.rightMargin = activity.dp(4)
        box.addView(group, lp)
        if (animateIn) Anim.fadeSlideIn(group, dyDp = 12, durationMs = 220L)
    }

    private fun addDevActions(box: LinearLayout, chat: Chat, text: String) {
        val extractedFiles = Builder.extractFiles(text)
        val extractedCmds = Builder.extractCommands(text)
        if (extractedFiles.isEmpty() && extractedCmds.isEmpty()) return

        val devScroll = HorizontalScrollView(activity)
        devScroll.isHorizontalScrollBarEnabled = false
        val devRow = LinearLayout(activity)
        devRow.orientation = LinearLayout.HORIZONTAL
        devRow.setPadding(activity.dp(0), activity.dp(8), activity.dp(0), activity.dp(2))

        if (extractedFiles.isNotEmpty()) {
            val zipName = Builder.suggestZipName(text, chat)
            val baseExists = Builder.findBaseZipFile(Store.attDir(activity), chat) != null
            val zipLabel = if (baseExists) {
                "📦 Скачать $zipName (обновлено: ${extractedFiles.size})"
            } else {
                "📦 Скачать $zipName (${extractedFiles.size} файл.)"
            }
            val zlp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            zlp.rightMargin = activity.dp(8)
            devRow.addView(pillBtn(zipLabel, true) { callbacks.onSaveZip(zipName, extractedFiles) }, zlp)

            val flp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            flp.rightMargin = activity.dp(8)
            devRow.addView(pillBtn("📂 Файлы (${extractedFiles.size})", false) {
                callbacks.onShowExtractedFiles(extractedFiles, zipName)
            }, flp)
        }

        if (extractedCmds.isNotEmpty()) {
            val bestCmd = extractedCmds.last()
            val clp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            clp.rightMargin = activity.dp(8)
            devRow.addView(pillBtn("💻 Скопировать команду Termux", false) {
                ExportHelper.copy(activity, bestCmd)
            }, clp)
        }

        devScroll.addView(devRow)
        box.addView(devScroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
    }
}
