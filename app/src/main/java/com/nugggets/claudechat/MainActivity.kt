package com.nugggets.claudechat

import android.Manifest
import android.app.Activity
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.speech.RecognizerIntent
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.inputmethod.InputMethodManager
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.util.Locale

private const val MATCH = ViewGroup.LayoutParams.MATCH_PARENT
private const val WRAP = ViewGroup.LayoutParams.WRAP_CONTENT

private const val RQ_FILE = 11
private const val RQ_CAM = 12
private const val RQ_VOICE = 13
private const val RQ_SAVE = 14
private const val RQ_SAVE_ZIP = 15
private const val RQ_NOTIF = 16
private const val MAX_PENDING = 10

class MainActivity : Activity(), ChatEngine.Listener, MessageRenderer.Callbacks {
    private val handler = Handler(Looper.getMainLooper())
    private lateinit var renderer: MessageRenderer

    private var chat: Chat = Store.newChat()
    private var note = ""
    private var draft = ""
    private var built = false

    // Снимки состояния, чтобы не перестраивать весь экран и не сбрасывать скролл в onResume()
    private var uiThemeId = AppTheme.WARM_DARK.id
    private var uiTextSize = 16
    private var uiTopPad = 72
    private var renderedChatId = ""
    private var renderedSignature = ""

    private val isSending: Boolean get() = ChatEngine.isGenerating(chat.id)

    private val pending = mutableListOf<Att>()
    private var importing = 0
    private var importingStatus = ""
    private var camUri: Uri? = null
    private var saveText = ""
    private var pendingZipOverrides: Map<String, String> = emptyMap()

    private lateinit var scroll: ScrollView
    private lateinit var box: LinearLayout
    private lateinit var scrollDownBtn: ImageView
    private lateinit var composerCard: LinearLayout
    private lateinit var input: EditText
    private lateinit var sendBtn: ImageView
    private lateinit var modePill: TextView
    private lateinit var devTogglePill: TextView
    private lateinit var draftTokView: TextView
    private lateinit var modelPillText: TextView
    private lateinit var ctxChip: TextView
    private lateinit var bgBannerWrap: LinearLayout
    private lateinit var bgBannerText: TextView
    private lateinit var titleView: TextView
    private lateinit var diagBtn: ImageView
    private lateinit var diagDot: View
    private lateinit var pendScroll: HorizontalScrollView
    private lateinit var pendBox: LinearLayout
    private var lastSendState = -1

    private val ticker = object : Runnable {
        override fun run() {
            if (ChatEngine.activeCount() > 0) {
                renderer.updateLiveStatus(ChatEngine.taskOf(chat.id))
                updateBgBanner()
                handler.postDelayed(this, 500)
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Diag.init(this)
        try {
            renderer = MessageRenderer(this, this)
            if (savedInstanceState == null) handleIntent(intent)
            Pal.load(this)
            loadCurrent()
            val prevCrash = Diag.consumeLastCrash(this)
            if (prevCrash.isNotEmpty()) {
                Diag.lastError = prevCrash
                Diag.log("Зафиксирован прошлый сбой (доступен в 🐞)")
            }
            buildUi()
        } catch (t: Throwable) {
            Diag.saveCrash(this, "MainActivity.onCreate", t)
            showCrashRecovery(t)
        }
    }

    private fun showCrashRecovery(t: Throwable) {
        val sw = java.io.StringWriter()
        t.printStackTrace(java.io.PrintWriter(sw))
        val trace = sw.toString()
        val root = LinearLayout(this)
        root.orientation = LinearLayout.VERTICAL
        root.setBackgroundColor(0xFF1F1E1C.toInt())
        root.setPadding(dp(16), dp(16) + dp(Store.topPad(this)), dp(16), dp(16))

        root.addView(label("Сбой при запуске Claude Chat", 18f, 0xFFFF8A80.toInt(), true))
        val hint = label("Скопируйте текст ниже и отправьте для исправления, либо откройте новый чат:", 13f, 0xFFA6A298.toInt(), false)
        hint.setPadding(0, dp(6), 0, dp(10))
        root.addView(hint)

        val btnRow = LinearLayout(this)
        btnRow.orientation = LinearLayout.HORIZONTAL
        val copyBtn = label("Скопировать ошибку", 14f, 0xFFFFFFFF.toInt(), true)
        copyBtn.gravity = Gravity.CENTER
        copyBtn.setPadding(dp(12), dp(10), dp(12), dp(10))
        copyBtn.background = rounded(0xFFD97757.toInt(), dp(10).toFloat())
        copyBtn.setOnClickListener { ExportHelper.copy(this, trace) }
        btnRow.addView(copyBtn, LinearLayout.LayoutParams(0, WRAP, 1f).apply { rightMargin = dp(8) })

        val resetBtn = label("Новый чат", 14f, 0xFFF3F1EA.toInt(), true)
        resetBtn.gravity = Gravity.CENTER
        resetBtn.setPadding(dp(12), dp(10), dp(12), dp(10))
        resetBtn.background = rounded(0xFF393733.toInt(), dp(10).toFloat())
        resetBtn.setOnClickListener {
            Store.setCur(this, "")
            recreate()
        }
        btnRow.addView(resetBtn, LinearLayout.LayoutParams(0, WRAP, 1f))
        root.addView(btnRow, LinearLayout.LayoutParams(MATCH, WRAP))

        val sv = ScrollView(this)
        val tv = label(trace, 11f, 0xFFF3F1EA.toInt(), false)
        tv.typeface = android.graphics.Typeface.MONOSPACE
        tv.setTextIsSelectable(true)
        tv.setPadding(0, dp(12), 0, dp(12))
        sv.addView(tv)
        root.addView(sv, LinearLayout.LayoutParams(MATCH, 0, 1f))
        setContentView(root)
    }

    override fun onNewIntent(intent: Intent?) {
        super.onNewIntent(intent)
        handleIntent(intent)
    }

    override fun onResume() {
        super.onResume()
        UiWatchdog.onForeground()
        if (!::renderer.isInitialized) return
        val newTheme = Store.themeId(this)
        val newSize = Store.textSize(this)
        val newPad = Store.topPad(this)
        val needRebuild = !built || newTheme != uiThemeId || newSize != uiTextSize || newPad != uiTopPad

        Pal.load(this)
        val prevId = chat.id
        loadCurrent()

        if (needRebuild) {
            buildUi()
        } else {
            updateTitle()
            updateInfo()
            updateSendBtn()
            updateBgBanner()
            updateDiagBadge()
            renderPending()
            val sig = chatSignature()
            if (prevId != chat.id || renderedChatId != chat.id || renderedSignature != sig) {
                render(autoScroll = (prevId != chat.id) || isNearBottom())
            } else if (isSending && chat.msgs.isNotEmpty()) {
                renderer.updateLiveText(chat.msgs.last(), ChatEngine.taskOf(chat.id))
            }
        }
        ChatEngine.addListener(this)
        syncTicker()
    }

    override fun onPause() {
        UiWatchdog.onBackground()
        ChatEngine.removeListener(this)
        handler.removeCallbacks(ticker)
        super.onPause()
        if (built) {
            draft = input.text.toString()
            if (!isSending) Store.saveAsync(this, chat)
        }
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        super.onDestroy()
    }

    /** Компактная подпись структуры чата, чтобы не перерисовывать экран впустую. */
    private fun chatSignature(): String {
        val last = chat.msgs.lastOrNull()
        val lastLen = if (isSending) -1 else ((last?.text?.length ?: 0) + (last?.thinking?.length ?: 0))
        return "${chat.id}|${chat.msgs.size}|$isSending|${note.hashCode()}|$lastLen"
    }

    // ---------- ChatEngine.Listener ----------

    override fun onChatUpdated(chatId: String, structural: Boolean) {
        if (!built) return
        if (chatId != chat.id) {
            updateBgBanner()
            updateInfo()
            return
        }
        if (!structural) {
            if (chat.msgs.isEmpty()) return
            val atBottom = isNearBottom()
            renderer.updateLiveText(chat.msgs.last(), ChatEngine.taskOf(chat.id))
            if (atBottom) scrollDown()
            updateScrollDownBtn()
        } else {
            val atBottom = isNearBottom()
            chat = ChatEngine.activeChat(chat.id) ?: Store.load(this, chat.id) ?: chat
            note = ChatEngine.peekNote(chat.id)
            updateTitle()
            updateInfo()
            updateSendBtn()
            updateBgBanner()
            render(autoScroll = atBottom)
            syncTicker()
        }
    }

    override fun onStatusChanged(chatId: String) {
        if (!built) return
        if (chatId == chat.id) {
            renderer.updateLiveStatus(ChatEngine.taskOf(chat.id))
        } else {
            updateBgBanner()
        }
    }

    override fun onEngineStateChanged() {
        if (!built) return
        updateSendBtn()
        updateBgBanner()
        updateDiagBadge()
        syncTicker()
    }

    private fun syncTicker() {
        handler.removeCallbacks(ticker)
        if (ChatEngine.activeCount() > 0) {
            handler.postDelayed(ticker, 500)
        }
    }

    private fun loadCurrent() {
        val id = Store.curId(this)
        val live = if (id.isNotEmpty()) ChatEngine.activeChat(id) else null
        if (live != null) {
            chat = live
            note = ChatEngine.peekNote(chat.id)
            return
        }
        val loaded = if (id.isNotEmpty()) Store.load(this, id) else null
        chat = loaded ?: Store.newChat()
        note = ChatEngine.peekNote(chat.id)
        Diag.activeChatHint = "${chat.id} («${chat.title.take(30)}», msgs=${chat.msgs.size})"
    }

    // ---------- входящие данные и переходы из уведомления ----------

    @Suppress("DEPRECATION")
    private fun streamUri(i: Intent): Uri? = i.getParcelableExtra<Uri>(Intent.EXTRA_STREAM)

    @Suppress("DEPRECATION")
    private fun streamUris(i: Intent): List<Uri> =
        i.getParcelableArrayListExtra<Uri>(Intent.EXTRA_STREAM) ?: emptyList()

    private fun handleIntent(i: Intent?) {
        if (i == null) return
        val fromNotifChatId = i.getStringExtra(GenService.EXTRA_CHAT_ID)
        if (!fromNotifChatId.isNullOrEmpty()) {
            Store.setCur(this, fromNotifChatId)
            if (built) {
                loadCurrent()
                updateTitle()
                updateInfo()
                updateSendBtn()
                updateBgBanner()
                render(autoScroll = true)
            }
        }
        val a = i.action
        if (a != Intent.ACTION_SEND && a != Intent.ACTION_SEND_MULTIPLE) return
        val uris = ArrayList<Uri>()
        if (a == Intent.ACTION_SEND) {
            streamUri(i)?.let { uris.add(it) }
        } else {
            uris.addAll(streamUris(i))
        }
        val text = i.getStringExtra(Intent.EXTRA_TEXT)
        if (!text.isNullOrEmpty() && uris.isEmpty()) {
            if (built) appendInput(text) else draft = if (draft.isEmpty()) text else "$draft\n$text"
        }
        if (uris.isNotEmpty()) addUris(uris, null)
    }

    private fun askNotificationPermissionOnce() {
        if (Build.VERSION.SDK_INT < 33) return
        val prefs = getSharedPreferences("cfg", Context.MODE_PRIVATE)
        if (prefs.getBoolean("notif_asked", false)) return
        prefs.edit().putBoolean("notif_asked", true).apply()
        if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            try {
                requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), RQ_NOTIF)
            } catch (_: Exception) {
            }
        }
    }

    // ---------- построение интерфейса ----------

    private fun barIcon(icon: IconId, tint: Int = Pal.text, a: () -> Unit): ImageView =
        iconBtn(icon, iconDp = 21, tint = tint, padH = 10, padV = 10, onClick = a)

    private fun styleComposerBorder(focused: Boolean) {
        if (!built) return
        val strokeColor = if (focused) Pal.user else Pal.border
        composerCard.background = roundedStroke(Pal.surface, strokeColor, dp(1), dp(24).toFloat())
    }

    private fun buildUi() {
        if (built) draft = input.text.toString()
        uiThemeId = Store.themeId(this)
        uiTextSize = Store.textSize(this)
        uiTopPad = Store.topPad(this)
        lastSendState = -1

        val root = LinearLayout(this)
        root.orientation = LinearLayout.VERTICAL
        root.setBackgroundColor(Pal.bg)

        // ---- Шапка чата ----
        val bar = LinearLayout(this)
        bar.orientation = LinearLayout.HORIZONTAL
        bar.gravity = Gravity.CENTER_VERTICAL
        bar.setBackgroundColor(Pal.bar)
        bar.setPadding(dp(6), dp(4) + dp(uiTopPad), dp(6), dp(2))
        val iconLp = { LinearLayout.LayoutParams(dp(42), dp(42)) }
        bar.addView(barIcon(IconId.MENU) { openHistory() }, iconLp())
        titleView = label("", 17f, Pal.text, true)
        titleView.maxLines = 1
        titleView.ellipsize = TextUtils.TruncateAt.END
        titleView.setPadding(dp(4), dp(6), dp(4), dp(6))
        titleView.setOnClickListener { renameChat() }
        bar.addView(titleView, LinearLayout.LayoutParams(0, WRAP, 1f))
        bar.addView(barIcon(IconId.PLUS) { newChat() }, iconLp())
        val diagWrap = FrameLayout(this)
        diagBtn = barIcon(IconId.BUG, Pal.sub) { onShowDiag() }
        diagWrap.addView(diagBtn, FrameLayout.LayoutParams(MATCH, MATCH))
        diagDot = View(this)
        diagDot.visibility = View.GONE
        val dotLp = FrameLayout.LayoutParams(dp(8), dp(8), Gravity.TOP or Gravity.END)
        dotLp.setMargins(0, dp(8), dp(8), 0)
        diagWrap.addView(diagDot, dotLp)
        bar.addView(diagWrap, iconLp())
        bar.addView(barIcon(IconId.MORE) { chatMenu() }, iconLp())
        bar.addView(barIcon(IconId.SETTINGS) { onOpenSettings() }, iconLp())
        root.addView(bar, LinearLayout.LayoutParams(MATCH, WRAP))

        // ---- Строка пилюли модели и счётчика контекста ----
        val subBar = LinearLayout(this)
        subBar.orientation = LinearLayout.HORIZONTAL
        subBar.gravity = Gravity.CENTER_VERTICAL
        subBar.setBackgroundColor(Pal.bar)
        subBar.setPadding(dp(12), dp(2), dp(12), dp(8))

        val modelPill = LinearLayout(this)
        modelPill.orientation = LinearLayout.HORIZONTAL
        modelPill.gravity = Gravity.CENTER_VERTICAL
        modelPill.setPadding(dp(10), dp(5), dp(9), dp(5))
        modelPill.background = withRipple(roundedStroke(Pal.surface, Pal.border, dp(1), dp(16).toFloat()))
        Anim.bindPress(modelPill, scaleDown = 0.96f)
        modelPill.setOnClickListener { onPickModel() }

        val sparkIv = ImageView(this)
        sparkIv.setImageDrawable(VectorIcon(IconId.SPARK, Pal.user))
        val spLp = LinearLayout.LayoutParams(dp(13), dp(13))
        spLp.rightMargin = dp(6)
        modelPill.addView(sparkIv, spLp)

        modelPillText = label("", 12f, Pal.text, true)
        modelPillText.maxLines = 1
        modelPillText.ellipsize = TextUtils.TruncateAt.END
        modelPill.addView(modelPillText, LinearLayout.LayoutParams(0, WRAP, 1f))

        val chevIv = ImageView(this)
        chevIv.setImageDrawable(VectorIcon(IconId.CHEVRON_DOWN, Pal.sub, 2.1f))
        val chLp = LinearLayout.LayoutParams(dp(14), dp(14))
        chLp.leftMargin = dp(4)
        modelPill.addView(chevIv, chLp)

        subBar.addView(modelPill, LinearLayout.LayoutParams(0, WRAP, 1f))

        ctxChip = label("", 11.5f, Pal.sub, false)
        ctxChip.maxLines = 1
        ctxChip.setPadding(dp(10), dp(5), dp(10), dp(5))
        ctxChip.background = withRipple(roundedStroke(Pal.surface, Pal.border, dp(1), dp(16).toFloat()))
        Anim.bindPress(ctxChip, scaleDown = 0.95f)
        ctxChip.setOnClickListener { showContextBreakdown() }
        val ctxLp = LinearLayout.LayoutParams(WRAP, WRAP)
        ctxLp.leftMargin = dp(8)
        subBar.addView(ctxChip, ctxLp)

        root.addView(subBar, LinearLayout.LayoutParams(MATCH, WRAP))

        val topDivider = View(this)
        topDivider.setBackgroundColor(Pal.border)
        topDivider.alpha = 0.55f
        root.addView(topDivider, LinearLayout.LayoutParams(MATCH, dp(1)))

        // ---- Анимированный баннер фоновой генерации ----
        bgBannerWrap = LinearLayout(this)
        bgBannerWrap.orientation = LinearLayout.HORIZONTAL
        bgBannerWrap.gravity = Gravity.CENTER_VERTICAL
        bgBannerWrap.setPadding(dp(12), dp(8), dp(10), dp(8))
        bgBannerWrap.background = withRipple(roundedStroke(Pal.accentSoft, Pal.user, dp(1), dp(14).toFloat()))
        bgBannerWrap.visibility = View.GONE
        Anim.bindPress(bgBannerWrap, scaleDown = 0.97f)
        bgBannerWrap.setOnClickListener {
            val other = ChatEngine.otherActiveTask(chat.id) ?: return@setOnClickListener
            if (!isSending) Store.saveAsync(this, chat)
            Store.setCur(this, other.chatId)
            loadCurrent()
            updateTitle()
            updateInfo()
            updateSendBtn()
            updateBgBanner()
            render(autoScroll = true)
        }

        val bgDots = PulseDotsView(this, Pal.user)
        val bgDotsLp = LinearLayout.LayoutParams(dp(26), dp(14))
        bgDotsLp.rightMargin = dp(8)
        bgBannerWrap.addView(bgDots, bgDotsLp)

        bgBannerText = label("", 12.5f, Pal.text, true)
        bgBannerText.maxLines = 1
        bgBannerText.ellipsize = TextUtils.TruncateAt.END
        bgBannerWrap.addView(bgBannerText, LinearLayout.LayoutParams(0, WRAP, 1f))

        val openPill = label("Открыть ›", 12f, Pal.white, true)
        openPill.setPadding(dp(9), dp(4), dp(9), dp(4))
        openPill.background = rounded(Pal.user, dp(10).toFloat())
        val opLp = LinearLayout.LayoutParams(WRAP, WRAP)
        opLp.leftMargin = dp(8)
        bgBannerWrap.addView(openPill, opLp)

        val blp = LinearLayout.LayoutParams(MATCH, WRAP)
        blp.setMargins(dp(10), dp(8), dp(10), dp(2))
        root.addView(bgBannerWrap, blp)

        // ---- Область чата + плавающая кнопка «↓ Вниз» ----
        val chatFrame = FrameLayout(this)
        scroll = ScrollView(this)
        scroll.clipToPadding = false
        scroll.setOnScrollChangeListener { _, _, _, _, _ -> updateScrollDownBtn() }
        box = LinearLayout(this)
        box.orientation = LinearLayout.VERTICAL
        box.setPadding(dp(10), dp(6), dp(10), dp(18))
        scroll.addView(box, ViewGroup.LayoutParams(MATCH, WRAP))
        chatFrame.addView(scroll, FrameLayout.LayoutParams(MATCH, MATCH))

        scrollDownBtn = ImageView(this)
        scrollDownBtn.setImageDrawable(VectorIcon(IconId.DOWN, Pal.text))
        scrollDownBtn.scaleType = ImageView.ScaleType.FIT_CENTER
        scrollDownBtn.setPadding(dp(10), dp(10), dp(10), dp(10))
        val downBg = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(Pal.surface)
            setStroke(dp(1), Pal.border)
        }
        scrollDownBtn.background = withRipple(downBg)
        scrollDownBtn.elevation = dp(5).toFloat()
        scrollDownBtn.visibility = View.GONE
        Anim.bindPress(scrollDownBtn)
        scrollDownBtn.setOnClickListener {
            scrollDown(smooth = true)
            Anim.popHide(scrollDownBtn)
        }
        val dlp = FrameLayout.LayoutParams(dp(42), dp(42), Gravity.BOTTOM or Gravity.END)
        dlp.setMargins(0, 0, dp(14), dp(12))
        chatFrame.addView(scrollDownBtn, dlp)
        root.addView(chatFrame, LinearLayout.LayoutParams(MATCH, 0, 1f))

        // ---- Плавающий «остров» ввода (Floating Composer Island) ----
        composerCard = LinearLayout(this)
        composerCard.orientation = LinearLayout.VERTICAL
        composerCard.background = roundedStroke(Pal.surface, Pal.border, dp(1), dp(24).toFloat())
        composerCard.elevation = dp(3).toFloat()

        pendScroll = HorizontalScrollView(this)
        pendScroll.isHorizontalScrollBarEnabled = false
        pendScroll.visibility = View.GONE
        pendBox = LinearLayout(this)
        pendBox.orientation = LinearLayout.HORIZONTAL
        pendBox.setPadding(dp(12), dp(10), dp(12), dp(2))
        pendScroll.addView(pendBox)
        composerCard.addView(pendScroll, LinearLayout.LayoutParams(MATCH, WRAP))

        input = EditText(this)
        input.hint = "Сообщение…"
        input.setHintTextColor(Pal.sub)
        input.setTextColor(Pal.text)
        input.textSize = uiTextSize.toFloat()
        input.inputType = InputType.TYPE_CLASS_TEXT or
            InputType.TYPE_TEXT_FLAG_MULTI_LINE or
            InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
        input.minLines = 1
        input.maxLines = 6
        input.background = null
        input.setPadding(dp(16), dp(11), dp(16), dp(6))
        input.setOnFocusChangeListener { _, hasFocus -> styleComposerBorder(hasFocus) }
        input.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, st: Int, c: Int, a: Int) {}
            override fun onTextChanged(s: CharSequence?, st: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: Editable?) {
                updateSendBtn()
                updateDraftCounter()
            }
        })
        composerCard.addView(input, LinearLayout.LayoutParams(MATCH, WRAP))

        val toolsRow = LinearLayout(this)
        toolsRow.orientation = LinearLayout.HORIZONTAL
        toolsRow.gravity = Gravity.CENTER_VERTICAL
        toolsRow.setPadding(dp(8), dp(2), dp(8), dp(7))

        val toolLp = { LinearLayout.LayoutParams(dp(38), dp(38)) }
        toolsRow.addView(iconBtn(IconId.ATTACH, iconDp = 19, tint = Pal.sub, padH = 9, padV = 9) { attachMenu() }, toolLp())
        toolsRow.addView(iconBtn(IconId.MIC, iconDp = 19, tint = Pal.sub, padH = 9, padV = 9) { voice() }, toolLp())

        modePill = label("✨ Авто", 11.5f, Pal.user, true)
        modePill.setPadding(dp(9), dp(5), dp(9), dp(5))
        Anim.bindPress(modePill, scaleDown = 0.94f)
        modePill.setOnClickListener { showAiModeSheet() }
        val modeLp = LinearLayout.LayoutParams(WRAP, WRAP)
        modeLp.leftMargin = dp(2)
        toolsRow.addView(modePill, modeLp)

        devTogglePill = label("📦 Проект", 11.5f, Pal.sub, true)
        devTogglePill.setPadding(dp(9), dp(5), dp(9), dp(5))
        Anim.bindPress(devTogglePill, scaleDown = 0.94f)
        devTogglePill.setOnClickListener {
            chat.devMode = !chat.devMode
            if (chat.msgs.isNotEmpty()) Store.saveAsync(this, chat)
            updateDevPill()
            updateInfo()
            ExportHelper.toast(this, if (chat.devMode) "📦 Режим проекта включён" else "Режим проекта выключен")
        }
        val devLp = LinearLayout.LayoutParams(WRAP, WRAP)
        devLp.leftMargin = dp(4)
        toolsRow.addView(devTogglePill, devLp)

        // Заполнитель пространства между левой и правой группой
        toolsRow.addView(View(this), LinearLayout.LayoutParams(0, dp(1), 1f))

        draftTokView = label("", 11f, Pal.sub, false)
        draftTokView.visibility = View.GONE
        draftTokView.setPadding(dp(6), dp(4), dp(8), dp(4))
        toolsRow.addView(draftTokView, LinearLayout.LayoutParams(WRAP, WRAP))

        sendBtn = ImageView(this)
        sendBtn.scaleType = ImageView.ScaleType.FIT_CENTER
        sendBtn.setPadding(dp(10), dp(10), dp(10), dp(10))
        Anim.bindPress(sendBtn, scaleDown = 0.87f)
        sendBtn.setOnClickListener { if (isSending) stop() else send() }
        toolsRow.addView(sendBtn, LinearLayout.LayoutParams(dp(38), dp(38)))

        composerCard.addView(toolsRow, LinearLayout.LayoutParams(MATCH, WRAP))

        val compLp = LinearLayout.LayoutParams(MATCH, WRAP)
        compLp.setMargins(dp(10), dp(4), dp(10), dp(10))
        root.addView(composerCard, compLp)

        setContentView(root)
        styleWindow()
        built = true
        input.setText(draft)
        updateTitle()
        updateDevPill()
        updateInfo()
        updateSendBtn()
        updateDraftCounter()
        updateBgBanner()
        updateDiagBadge()
        renderPending()
        render(autoScroll = true)
    }

    private fun render(autoScroll: Boolean = true) {
        renderer.renderAll(box, chat, isSending, note)
        renderedChatId = chat.id
        renderedSignature = chatSignature()
        if (autoScroll) {
            scrollDown(smooth = false)
        } else {
            scroll.post { updateScrollDownBtn() }
        }
    }

    private fun updateTitle() {
        titleView.text = if (chat.msgs.isEmpty()) "Claude Chat" else chat.title
    }

    private fun fmt(n: Long): String = String.format(Locale.getDefault(), "%,d", n)

    private fun updateModePill() {
        if (!built) return
        val mid = Store.presetMode(this)
        modePill.text = AiTuner.modePillLabel(mid)
        val smart = mid != Store.MODE_MANUAL
        modePill.setTextColor(if (smart) Pal.user else Pal.sub)
        modePill.background = withRipple(
            if (smart) roundedStroke(Pal.accentSoft, Pal.user, dp(1), dp(12).toFloat())
            else roundedStroke(Pal.bg, Pal.border, dp(1), dp(12).toFloat())
        )
    }

    private fun showGlossaryPopup() {
        val sv = ScrollView(this)
        val tv = label(AiTuner.glossaryText(), 13f, Pal.text, false)
        tv.setLineSpacing(0f, 1.24f)
        tv.setPadding(dp(18), dp(12), dp(18), dp(14))
        tv.setTextIsSelectable(true)
        sv.addView(tv)
        dlg()
            .setTitle("❓ Словарь настроек ИИ")
            .setView(sv)
            .setPositiveButton("Понятно", null)
            .show()
    }

    private fun showAiModeSheet() {
        val cur = Store.presetMode(this)
        val pr = Store.effectiveProfile(this, chat)
        val traits = AiTuner.detectTraits(pr.url, pr.proto, chat.modelOverride.ifBlank { pr.model })

        val items = mutableListOf<SheetItem>()
        items.add(
            SheetItem(
                title = "Авто под задачу",
                subtitle = "Сам подбирает параметры под каждое сообщение (код, анализ, текст)",
                icon = IconId.SPARK,
                badge = "реком.",
                checked = cur == Store.MODE_AUTO
            ) {
                Store.setPresetMode(this, Store.MODE_AUTO)
                updateModePill()
                Diag.crumb("Main", "Выбран режим ИИ: Авто под задачу")
                ExportHelper.toast(this, "✨ Включён автоподбор под каждое сообщение")
            }
        )
        for (m in AiPresetMode.values()) {
            items.add(
                SheetItem(
                    title = m.title,
                    subtitle = m.shortDesc,
                    icon = m.icon,
                    checked = cur == m.id
                ) {
                    Store.setPresetMode(this, m.id)
                    updateModePill()
                    Diag.crumb("Main", "Выбран режим ИИ: ${m.title}")
                    ExportHelper.toast(this, "✨ Режим: ${m.title} (нажмите на бейдж ответа для деталей)")
                }
            )
        }
        items.add(
            SheetItem(
                title = "Ручные настройки",
                subtitle = "Использовать значения напрямую из экрана Настроек",
                icon = IconId.SETTINGS,
                checked = cur == Store.MODE_MANUAL
            ) {
                Store.setPresetMode(this, Store.MODE_MANUAL)
                updateModePill()
                Diag.crumb("Main", "Выбран режим ИИ: Ручной")
                ExportHelper.toast(this, "⚙ Используются ручные настройки")
            }
        )

        showActionSheet(
            title = "Режим настроек ИИ",
            subtitle = "Модель: ${traits.family}. Нажимайте на бейдж у ответа, чтобы узнать, почему выбраны параметры.",
            items = items,
            footerButtons = listOf(
                SheetFooterBtn("🪄 Мастер", filled = true) { onOpenWizard() },
                SheetFooterBtn("❓ Словарь") { showGlossaryPopup() },
                SheetFooterBtn("⚙ Настройки") { onOpenSettings() }
            )
        )
    }

    private fun updateDevPill() {
        if (!built) return
        val hasZip = Builder.findBaseZipFile(Store.attDir(this), chat) != null
        val active = chat.devMode || hasZip
        devTogglePill.setTextColor(if (active) Pal.user else Pal.sub)
        devTogglePill.background = withRipple(
            if (active) roundedStroke(Pal.accentSoft, Pal.user, dp(1), dp(12).toFloat())
            else rounded(0x00000000, dp(12).toFloat())
        )
    }

    private fun updateInfo() {
        if (!built) return
        val pr = Store.effectiveProfile(this, chat)
        val badges = StringBuilder()
        if (pr.supportsWeb) badges.append(" · 🔎")
        if (chat.sys.isNotBlank()) badges.append(" · инстр.")
        modelPillText.text = "${pr.name} · ${pr.model}$badges"

        val est = Files.estimateContextTokens(this, chat, pending)
        val totalUsed = Store.tokIn(this) + Store.tokOut(this)
        ctxChip.text = when {
            chat.msgs.isNotEmpty() || pending.isNotEmpty() -> "~${Files.formatTokens(est.totalTokens)} тк"
            totalUsed > 0 -> "${Files.formatTokens(totalUsed)} всего"
            else -> "0 тк"
        }
        updateModePill()
        updateDevPill()
    }

    private fun updateDraftCounter() {
        if (!built) return
        val txt = input.text?.toString() ?: ""
        val pendTok = pending.sumOf { Files.estimateAttTokens(this, it) }
        val draftTok = Files.estimateTextTokens(txt)
        val sum = pendTok + draftTok
        if (sum >= 120 || pending.isNotEmpty()) {
            draftTokView.text = "+~${Files.formatTokens(sum)}"
            draftTokView.visibility = View.VISIBLE
        } else {
            draftTokView.visibility = View.GONE
        }
    }

    private fun updateSendBtn() {
        if (!built) return
        val sending = isSending
        val hasInput = !input.text.isNullOrBlank() || pending.isNotEmpty()
        val state = when {
            sending -> 2
            hasInput -> 1
            else -> 0
        }
        if (state == lastSendState) return
        val animate = lastSendState != -1
        lastSendState = state

        val oval = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(if (state == 0) Pal.border else Pal.user)
        }
        sendBtn.background = withRipple(oval)
        val icon = if (state == 2) IconId.STOP else IconId.SEND
        val tint = if (state == 0) Pal.sub else Pal.white
        sendBtn.setImageDrawable(VectorIcon(icon, tint, 2.2f))
        if (animate) Anim.pulse(sendBtn)
    }

    private fun updateBgBanner() {
        if (!built) return
        val other = ChatEngine.otherActiveTask(chat.id)
        if (other == null) {
            Anim.popHide(bgBannerWrap)
        } else {
            val totalOthers = ChatEngine.activeCount() - (if (isSending) 1 else 0)
            val extra = if (totalOthers > 1) " (+${totalOthers - 1})" else ""
            bgBannerText.text = "«${other.chat.title.take(22)}»$extra · ${other.status} (${other.elapsedSec()} с)"
            if (bgBannerWrap.visibility != View.VISIBLE) {
                Anim.popShow(bgBannerWrap)
            }
        }
    }

    private fun updateDiagBadge() {
        if (!built) return
        when (Diag.healthState(this)) {
            DiagHealth.ERR -> {
                diagBtn.setImageDrawable(VectorIcon(IconId.BUG, Pal.err))
                diagDot.background = rounded(Pal.err, dp(4).toFloat())
                Anim.popShow(diagDot)
            }
            DiagHealth.WARN -> {
                diagBtn.setImageDrawable(VectorIcon(IconId.BUG, Pal.user))
                diagDot.background = rounded(Pal.user, dp(4).toFloat())
                Anim.popShow(diagDot)
            }
            DiagHealth.OK -> {
                diagBtn.setImageDrawable(VectorIcon(IconId.BUG, Pal.sub))
                Anim.popHide(diagDot)
            }
        }
    }

    private fun isNearBottom(): Boolean {
        val c = scroll.getChildAt(0) ?: return true
        return c.bottom - (scroll.height + scroll.scrollY) < dp(160)
    }

    private fun updateScrollDownBtn() {
        if (!built) return
        val c = scroll.getChildAt(0)
        val canScroll = c != null && c.height > scroll.height + dp(80)
        if (canScroll && !isNearBottom()) Anim.popShow(scrollDownBtn) else Anim.popHide(scrollDownBtn)
    }

    private fun scrollDown(smooth: Boolean = false) {
        scroll.post {
            val c = scroll.getChildAt(0) ?: return@post
            if (smooth) scroll.smoothScrollTo(0, c.height) else scroll.scrollTo(0, c.height)
            scrollDownBtn.visibility = View.GONE
        }
    }

    private fun appendInput(s: String) {
        val cur = input.text.toString()
        val sep = if (cur.isEmpty() || cur.endsWith(" ") || cur.endsWith("\n")) "" else " "
        input.setText(cur + sep + s)
        input.setSelection(input.text.length)
    }

    // ---------- MessageRenderer.Callbacks ----------

    override fun onOpenSettings() {
        Diag.crumb("Main", "Открытие настроек")
        startActivity(Intent(this, SettingsActivity::class.java))
        Anim.openTransition(this)
    }

    override fun onOpenWizard() {
        Diag.crumb("Main", "Запуск мастера настройки")
        SetupWizard.show(this) {
            updateInfo()
            render(autoScroll = false)
        }
    }

    override fun onRetry() = startGeneration()

    override fun onPickModel() {
        val profiles = Store.profiles(this)
        val activePr = Store.effectiveProfile(this, chat)
        val ids = Store.modelIds(this, activePr)
        val switchLabel = if (profiles.size > 1) "🔀 Профиль (${profiles.size})" else null
        showSearchablePicker(
            title = "${activePr.name}: модель",
            items = ids,
            selected = activePr.model,
            extraBtnLabel = switchLabel,
            onExtraBtn = if (profiles.size > 1) {
                {
                    showActionSheet(
                        title = "Профили API",
                        subtitle = "Выберите активное подключение",
                        items = profiles.map { p ->
                            SheetItem(
                                title = p.name,
                                subtitle = "${p.proto.id} · ${p.model.ifEmpty { "модель не задана" }}",
                                icon = IconId.LAYERS,
                                checked = p.id == activePr.id
                            ) {
                                Store.setActiveProfile(this, p.id)
                                chat.profileId = ""
                                updateInfo()
                            }
                        }
                    )
                }
            } else null
        ) { picked ->
            Store.setModel(this, picked, activePr.id)
            updateInfo()
        }
    }

    override fun onShowDiag() {
        DiagHolder.open(this, chat, pending, note)
    }

    override fun onEditMsg(idx: Int) {
        if (isSending) {
            ExportHelper.toast(this, "Дождитесь ответа в этом чате или нажмите ■")
            return
        }
        if (idx !in chat.msgs.indices) return
        val go = {
            val m = chat.msgs[idx]
            val tail = chat.msgs.subList(idx + 1, chat.msgs.size)
            for (x in tail) {
                for (att in x.atts) ThumbCache.evict(att.file)
                Files.dropAll(this, x.atts)
            }
            tail.clear()
            chat.msgs.removeAt(idx)
            if (idx < chat.sumCount) {
                chat.summary = ""
                chat.sumCount = 0
            }
            pending.addAll(m.atts)
            note = ""
            ChatEngine.clearNote(chat.id)
            Store.saveAsync(this, chat)
            input.setText(m.text)
            input.setSelection(input.text.length)
            input.requestFocus()
            updateTitle()
            renderPending()
            render(autoScroll = true)
        }
        if (idx < chat.msgs.size - 1) {
            dlg()
                .setMessage("Все сообщения ниже будут удалены, а это сообщение вернётся в поле ввода. Продолжить?")
                .setPositiveButton("Да") { _, _ -> go() }
                .setNegativeButton("Отмена", null)
                .show()
        } else {
            go()
        }
    }

    override fun onDeleteMsg(idx: Int) {
        if (isSending) {
            ExportHelper.toast(this, "Дождитесь ответа в этом чате или нажмите ■")
            return
        }
        if (idx !in chat.msgs.indices) return
        dlg()
            .setMessage("Удалить это сообщение?")
            .setPositiveButton("Удалить") { _, _ ->
                if (idx in chat.msgs.indices) {
                    val m = chat.msgs.removeAt(idx)
                    if (idx < chat.sumCount) {
                        chat.summary = ""
                        chat.sumCount = 0
                    }
                    for (att in m.atts) ThumbCache.evict(att.file)
                    Files.dropAll(this, m.atts)
                    note = ""
                    ChatEngine.clearNote(chat.id)
                    Store.saveAsync(this, chat)
                    updateTitle()
                    render(autoScroll = false)
                }
            }
            .setNegativeButton("Отмена", null)
            .show()
    }

    override fun onRegenerate() {
        if (isSending) return
        if (chat.msgs.isNotEmpty() && chat.msgs.last().role == "assistant") {
            chat.msgs.removeAt(chat.msgs.size - 1)
        }
        if (chat.msgs.isEmpty()) return
        startGeneration()
    }

    override fun onSaveZip(zipName: String, files: Map<String, String>) {
        ExportHelper.saveZipToDownloads(this, chat, zipName, files) { name, overrides ->
            pendingZipOverrides = overrides
            val i = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                type = "application/zip"
                putExtra(Intent.EXTRA_TITLE, name)
            }
            try {
                startActivityForResult(i, RQ_SAVE_ZIP)
            } catch (_: Exception) {
                ExportHelper.toastLong(this, "Не удалось открыть сохранение ZIP")
            }
        }
    }

    override fun onShowExtractedFiles(files: Map<String, String>, zipName: String) {
        ExportHelper.showExtractedFilesDialog(
            a = this,
            chat = chat,
            files = files,
            zipName = zipName,
            onSaveSingleFile = { fileName, content ->
                saveText = content
                val i = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
                    addCategory(Intent.CATEGORY_OPENABLE)
                    type = "text/plain"
                    putExtra(Intent.EXTRA_TITLE, fileName)
                }
                try {
                    startActivityForResult(i, RQ_SAVE)
                } catch (_: Exception) {
                    ExportHelper.toast(this, "Не удалось открыть сохранение")
                }
            },
            onSaveZip = { zn, fs -> onSaveZip(zn, fs) }
        )
    }

    override fun onStarterPrompt(text: String) {
        if (!built) return
        input.setText(text)
        input.setSelection(input.text.length)
        input.requestFocus()
        Anim.pulse(composerCard)
        try {
            val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
            imm.showSoftInput(input, InputMethodManager.SHOW_IMPLICIT)
        } catch (_: Exception) {
        }
    }

    // ---------- вложения и голос ----------

    private fun renderPending() {
        pendBox.removeAllViews()
        pendScroll.visibility = if (pending.isEmpty() && importing == 0) View.GONE else View.VISIBLE
        var totalPendTok = 0
        for (a in pending) {
            val icon = when {
                a.isImage -> "🖼 "
                a.isZip -> "📦 "
                else -> "📄 "
            }
            val tok = Files.estimateAttTokens(this, a)
            totalPendTok += tok
            val tokStr = if (tok > 0) " (~${Files.formatTokens(tok)} тк)" else ""
            val c = label(icon + a.name.take(24) + tokStr + "   ✕", 13f, Pal.text, false)
            c.setPadding(dp(12), dp(7), dp(12), dp(7))
            c.background = rounded(Pal.field, dp(14).toFloat())
            c.setOnClickListener {
                pending.remove(a)
                ThumbCache.evict(a.file)
                Files.drop(this, a)
                renderPending()
                updateInfo()
                updateSendBtn()
                updateDraftCounter()
            }
            val lp = LinearLayout.LayoutParams(WRAP, WRAP)
            lp.rightMargin = dp(8)
            pendBox.addView(c, lp)
        }
        if (pending.size >= 2 && totalPendTok > 0) {
            val sumColor = if (totalPendTok > 60000) Pal.err else Pal.sub
            val sumChip = label("Итого: ~${Files.formatTokens(totalPendTok)} тк", 12f, sumColor, true)
            sumChip.setPadding(dp(10), dp(7), dp(10), dp(7))
            val lp = LinearLayout.LayoutParams(WRAP, WRAP)
            lp.rightMargin = dp(8)
            pendBox.addView(sumChip, lp)
        }
        if (importing > 0) {
            val st = importingStatus.ifEmpty { "⏳ распаковка и чтение файла…" }
            val c = label(st, 13f, Pal.sub, false)
            c.setPadding(dp(12), dp(7), dp(12), dp(7))
            pendBox.addView(c)
        }
    }

    private fun attachMenu() {
        if (pending.size + importing >= MAX_PENDING) {
            ExportHelper.toast(this, "Можно прикрепить не больше $MAX_PENDING файлов за раз")
            return
        }
        showActionSheet(
            title = "Прикрепить к сообщению",
            subtitle = "До $MAX_PENDING файлов (фото, PDF, код, архивы, таблицы)",
            items = listOf(
                SheetItem("Фото из галереи", "Сжатие до 1568 px, учёт EXIF", IconId.IMAGE) { pickFiles(true) },
                SheetItem("Сделать фото", "Снимок прямо с камеры", IconId.CAMERA) { takePhoto() },
                SheetItem("Выбрать файл", "ZIP-проект, PDF, код, текст, docx, pptx, xlsx", IconId.FILE) { pickFiles(false) }
            )
        )
    }

    private fun pickFiles(images: Boolean) {
        val i = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = if (images) "image/*" else "*/*"
            putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
        }
        try {
            startActivityForResult(i, RQ_FILE)
        } catch (_: Exception) {
            ExportHelper.toast(this, "Не найдено приложение для выбора файлов")
        }
    }

    private fun takePhoto() {
        try {
            val v = ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, "cc_${System.currentTimeMillis()}.jpg")
                put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
                if (Build.VERSION.SDK_INT >= 29) put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/ClaudeChat")
            }
            val u = contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, v)
                ?: throw Exception("insert")
            camUri = u
            val i = Intent(MediaStore.ACTION_IMAGE_CAPTURE)
            i.putExtra(MediaStore.EXTRA_OUTPUT, u)
            startActivityForResult(i, RQ_CAM)
        } catch (_: Exception) {
            camUri = null
            ExportHelper.toastLong(this, "Камера недоступна. Выберите фото из галереи.")
        }
    }

    private fun addUris(uris: List<Uri>, cleanup: Uri?) {
        for (u in uris) {
            if (pending.size + importing >= MAX_PENDING) {
                ExportHelper.toast(this, "Лишние файлы пропущены: максимум $MAX_PENDING")
                break
            }
            val rawName = Files.nameOf(this, u)
            importing++
            importingStatus = "⏳ Чтение «$rawName»…"
            if (built) renderPending()
            Thread {
                var att: Att? = null
                var err: String? = null
                try {
                    att = Files.readAtt(this, u)
                } catch (e: Exception) {
                    err = e.message ?: "Не удалось прочитать файл"
                }
                if (cleanup != null) {
                    try { contentResolver.delete(cleanup, null, null) } catch (_: Exception) {}
                }
                val a2 = att
                val e2 = err
                handler.post {
                    if (isFinishing || isDestroyed) return@post
                    importing--
                    if (importing == 0) importingStatus = ""
                    if (a2 != null) {
                        pending.add(a2)
                        if (a2.isZip && !chat.devMode) {
                            chat.devMode = true
                            ExportHelper.toast(this, "📦 Режим проекта включён для ZIP-архива")
                        }
                    }
                    if (e2 != null) ExportHelper.toastLong(this, e2)
                    if (built) {
                        renderPending()
                        updateInfo()
                        updateSendBtn()
                        updateDraftCounter()
                    }
                }
            }.start()
        }
    }

    private fun voice() {
        val i = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_PROMPT, "Говорите")
        }
        try {
            startActivityForResult(i, RQ_VOICE)
        } catch (_: Exception) {
            ExportHelper.toast(this, "Голосовой ввод недоступен на этом телефоне")
        }
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        when (requestCode) {
            RQ_FILE -> if (resultCode == RESULT_OK && data != null) {
                val list = ArrayList<Uri>()
                val cd = data.clipData
                if (cd != null) {
                    for (k in 0 until cd.itemCount) cd.getItemAt(k).uri?.let { list.add(it) }
                } else {
                    data.data?.let { list.add(it) }
                }
                addUris(list, null)
            }
            RQ_CAM -> {
                val u = camUri
                camUri = null
                if (u != null) {
                    if (resultCode == RESULT_OK) addUris(listOf(u), u)
                    else try { contentResolver.delete(u, null, null) } catch (_: Exception) {}
                }
            }
            RQ_VOICE -> if (resultCode == RESULT_OK && data != null) {
                val r = data.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)
                val t = if (!r.isNullOrEmpty()) r[0] else ""
                if (t.isNotEmpty() && built) appendInput(t)
            }
            RQ_SAVE -> {
                val u = data?.data
                if (resultCode == RESULT_OK && u != null) {
                    try {
                        contentResolver.openOutputStream(u)?.use { it.write(saveText.toByteArray(Charsets.UTF_8)) }
                        ExportHelper.toast(this, "Сохранено")
                    } catch (_: Exception) {
                        ExportHelper.toastLong(this, "Не удалось сохранить файл")
                    }
                }
                saveText = ""
            }
            RQ_SAVE_ZIP -> {
                val u = data?.data
                if (resultCode == RESULT_OK && u != null && pendingZipOverrides.isNotEmpty()) {
                    try {
                        val baseZip = Builder.findBaseZipFile(Store.attDir(this), chat)
                        val count = contentResolver.openOutputStream(u)?.use {
                            Builder.writeMergedZip(baseZip, pendingZipOverrides, it)
                        } ?: 0
                        ExportHelper.toastLong(this, "✅ ZIP сохранён (файлов: $count)")
                    } catch (e: Exception) {
                        ExportHelper.toastLong(this, "Не удалось сохранить ZIP: ${e.message}")
                    }
                }
                pendingZipOverrides = emptyMap()
            }
        }
    }

    // ---------- меню, навигация и отправка ----------

    private fun askText(title: String, initial: String, multi: Boolean, ok: (String) -> Unit) {
        val e = EditText(this)
        e.setText(initial)
        e.setTextColor(Pal.text)
        e.setHintTextColor(Pal.sub)
        if (multi) {
            e.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
            e.minLines = 3
            e.gravity = Gravity.TOP
        } else {
            e.inputType = InputType.TYPE_CLASS_TEXT
            e.setSingleLine(true)
        }
        val fr = FrameLayout(this)
        fr.setPadding(dp(20), dp(8), dp(20), dp(0))
        fr.addView(e)
        dlg()
            .setTitle(title)
            .setView(fr)
            .setPositiveButton("OK") { _, _ -> ok(e.text.toString().trim()) }
            .setNegativeButton("Отмена", null)
            .show()
    }

    private fun renameChat() {
        if (chat.msgs.isEmpty()) return
        askText("Название чата", chat.title, false) { t ->
            if (t.isNotEmpty()) {
                chat.title = t
                Store.saveAsync(this, chat)
                updateTitle()
            }
        }
    }

    private fun showContextBreakdown() {
        val est = Files.estimateContextTokens(this, chat, pending, if (built) input.text.toString() else "")
        val baseZip = Builder.findBaseZipFile(Store.attDir(this), chat)
        val devState = when {
            baseZip != null -> "ВКЛ (прикреплён ZIP)"
            chat.devMode -> "ВКЛ (вручную)"
            else -> "ВЫКЛ"
        }
        val sb = StringBuilder()
        sb.append("Оценка следующего запроса:\n\n")
        sb.append("• Системная инструкция и память: ~").append(fmt(est.systemTokens.toLong())).append(" тк\n")
        sb.append("• История сообщений: ~").append(fmt(est.historyTokens.toLong())).append(" тк\n")
        sb.append("• Вложения в чате: ~").append(fmt(est.attachmentTokens.toLong())).append(" тк\n")
        if (est.pendingTokens > 0) {
            sb.append("• Новые файлы к отправке: ~").append(fmt(est.pendingTokens.toLong())).append(" тк\n")
        }
        if (est.draftTokens > 0) {
            sb.append("• Черновик в поле ввода: ~").append(fmt(est.draftTokens.toLong())).append(" тк\n")
        }
        sb.append("\nИтого вход: ~").append(fmt(est.totalTokens.toLong())).append(" тк\n")
        sb.append("Режим проекта (ZIP-сборщик): ").append(devState).append("\n")
        if (chat.summary.isNotBlank() && chat.sumCount > 0) {
            sb.append("Сжато старых сообщений: ").append(chat.sumCount).append("\n")
        }
        if (chat.totalInTok > 0 || chat.totalOutTok > 0) {
            sb.append("Потрачено в этом чате: ").append(fmt(chat.totalInTok)).append(" вх / ").append(fmt(chat.totalOutTok)).append(" исх\n")
        }
        dlg()
            .setTitle("📊 Размер контекста")
            .setMessage(sb.toString().trimEnd())
            .setPositiveButton("OK", null)
            .show()
    }

    private fun chatMenu() {
        val est = Files.estimateContextTokens(this, chat, pending, if (built) input.text.toString() else "")
        val hasMsgs = chat.msgs.isNotEmpty()
        val sheetTitle = if (hasMsgs) chat.title else "Меню чата"
        val items = mutableListOf(
            SheetItem(
                title = "Режим настроек ИИ",
                subtitle = "Авто под задачу, Код, Анализ, Тексты, Свободный",
                icon = IconId.SPARK,
                badge = AiTuner.modePillLabel(Store.presetMode(this)),
                checked = Store.presetMode(this) != Store.MODE_MANUAL
            ) { showAiModeSheet() },
            SheetItem(
                title = "Режим проекта (ZIP-сборщик)",
                subtitle = "Автосборка файлов и команд Termux из ответов",
                icon = IconId.LAYERS,
                badge = if (chat.devMode) "ВКЛ" else "ВЫКЛ",
                checked = chat.devMode
            ) {
                chat.devMode = !chat.devMode
                if (chat.msgs.isNotEmpty()) Store.saveAsync(this, chat)
                updateInfo()
                ExportHelper.toast(this, if (chat.devMode) "📦 Режим проекта включён" else "Режим проекта выключен")
            },
            SheetItem(
                title = "Размер контекста",
                subtitle = "Подробная разбивка системки, истории и файлов",
                icon = IconId.CHART,
                badge = "~${Files.formatTokens(est.totalTokens)} тк"
            ) { showContextBreakdown() },
            SheetItem(
                title = "Инструкция для этого чата",
                subtitle = if (chat.sys.isNotBlank()) "Задана своя (${chat.sys.length} симв.)" else "Используется глобальная из настроек",
                icon = IconId.SPARK,
                checked = chat.sys.isNotBlank()
            ) {
                askText("Инструкция для этого чата (пусто — как в настройках)", chat.sys, true) { t ->
                    chat.sys = t
                    if (chat.msgs.isNotEmpty()) Store.saveAsync(this, chat)
                    updateInfo()
                }
            },
            SheetItem(
                title = "Диагностика для ИИ",
                subtitle = "Логи, HTTP/SSE, память и хранилище",
                icon = IconId.BUG
            ) { onShowDiag() }
        )
        if (hasMsgs) {
            items.add(SheetItem("Переименовать чат", icon = IconId.EDIT) { renameChat() })
            items.add(SheetItem("Копировать весь чат", icon = IconId.COPY) { ExportHelper.copy(this, Files.chatText(chat)) })
            items.add(SheetItem("Поделиться чатом", icon = IconId.SHARE) { ExportHelper.shareText(this, Files.chatText(chat)) })
            items.add(SheetItem("Сохранить в файл (.md)", icon = IconId.SAVE) {
                saveText = Files.chatText(chat)
                val i = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
                    addCategory(Intent.CATEGORY_OPENABLE)
                    type = "text/markdown"
                    putExtra(Intent.EXTRA_TITLE, Files.safeName(chat.title) + ".md")
                }
                try {
                    startActivityForResult(i, RQ_SAVE)
                } catch (_: Exception) {
                    ExportHelper.toast(this, "Не найдено приложение для сохранения файлов")
                }
            })
            items.add(SheetItem("Удалить чат", icon = IconId.TRASH, destructive = true) { deleteChat() })
        }
        showActionSheet(title = sheetTitle, items = items)
    }

    private fun deleteChat() {
        val msg = if (isSending) {
            "Остановить генерацию и удалить чат «${chat.title}»?"
        } else {
            "Удалить чат «${chat.title}»?"
        }
        dlg()
            .setMessage(msg)
            .setPositiveButton("Удалить") { _, _ ->
                ChatEngine.stop(this, chat.id)
                ChatEngine.clearNote(chat.id)
                Store.delete(this, chat.id)
                chat = Store.newChat()
                Store.setCur(this, chat.id)
                note = ""
                updateTitle()
                updateInfo()
                updateSendBtn()
                updateBgBanner()
                render(autoScroll = true)
            }
            .setNegativeButton("Отмена", null)
            .show()
    }

    private fun openHistory() {
        Diag.crumb("Main", "Открытие истории чатов")
        if (!isSending) Store.saveAsync(this, chat)
        startActivity(Intent(this, HistoryActivity::class.java))
        Anim.openTransition(this)
    }

    private fun newChat() {
        Diag.crumb("Main", "Создан новый чат")
        if (!isSending) Store.saveAsync(this, chat)
        chat = Store.newChat()
        Store.setCur(this, chat.id)
        note = ""
        updateTitle()
        updateInfo()
        updateSendBtn()
        updateBgBanner()
        render(autoScroll = true)
    }

    private fun stop() {
        ChatEngine.stop(this, chat.id)
    }

    private fun send() {
        if (isSending) {
            ExportHelper.toast(this, "В этом чате уже идёт ответ. Можно открыть другой чат или нажать ■")
            return
        }
        val t = input.text.toString().trim()
        if (t.isEmpty() && pending.isEmpty()) return
        if (importing > 0) {
            ExportHelper.toast(this, "Файл ещё обрабатывается, подождите секунду")
            return
        }
        val activePr = Store.effectiveProfile(this, chat)
        if (activePr.auth != AuthMode.NONE && activePr.key.isEmpty()) {
            ExportHelper.toastLong(this, "Сначала укажите API-ключ в настройках")
            onOpenSettings()
            return
        }
        input.setText("")
        val m = Msg("user", t)
        m.atts.addAll(pending)
        pending.clear()
        renderPending()
        chat.msgs.add(m)
        if (chat.msgs.size == 1) {
            val base = t.ifEmpty { m.atts[0].name }
            chat.title = base.replace("\n", " ").take(40)
        }
        startGeneration()
    }

    private fun startGeneration() {
        if (isSending) return
        Diag.crumb("Main", "Старт генерации (chat=${chat.id}, msgs=${chat.msgs.size})")
        askNotificationPermissionOnce()
        note = ""
        Store.setCur(this, chat.id)
        ChatEngine.start(this, chat)
    }
}
