package com.nugggets.claudechat

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Typeface
import android.os.Build
import android.os.Bundle
import android.os.Debug
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.text.Editable
import android.text.InputType
import android.text.TextUtils
import android.text.TextWatcher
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
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private const val MATCH = ViewGroup.LayoutParams.MATCH_PARENT
private const val WRAP = ViewGroup.LayoutParams.WRAP_CONTENT

/** Передача контекста текущего чата в Центр диагностики без ограничений Intent. */
object DiagHolder {
    @Volatile var chat: Chat? = null
    @Volatile var pending: List<Att> = emptyList()
    @Volatile var note: String = ""

    fun open(a: Activity, chat: Chat?, pending: List<Att> = emptyList(), note: String = "") {
        this.chat = chat
        this.pending = pending.toList()
        this.note = note
        a.startActivity(Intent(a, DiagActivity::class.java))
        Anim.openTransition(a)
    }
}

/**
 * Полноценный «Центр диагностики» (Этап 3/5):
 * 4 вкладки (Сводка / Сеть / Живой лог / Краши), адаптация под 4 темы и topPad.
 */
class DiagActivity : Activity() {
    private val handler = Handler(Looper.getMainLooper())
    private var activeTab = 0
    private var netFilter = 0 // 0=Все, 1=Ошибки, 2=SSE
    private var logLevelFilter: DiagLevel? = null
    private var logQuery = ""
    private var liveAuto = true
    private var lastLogCount = -1

    private lateinit var tabBar: LinearLayout
    private lateinit var contentHost: FrameLayout
    private var logFeedBox: LinearLayout? = null
    private var logCounterLabel: TextView? = null
    private var checkProgressText: String = ""

    private val livePoller = object : Runnable {
        override fun run() {
            if (!isFinishing && !isDestroyed && liveAuto) {
                if (activeTab == 2) {
                    val curSize = Diag.eventsSnapshot().size
                    if (curSize != lastLogCount) {
                        fillLogFeed()
                        renderTabs()
                    }
                } else if (activeTab == 0 && ChatEngine.activeCount() > 0) {
                    renderActiveTab()
                }
                handler.postDelayed(this, 1500L)
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Diag.crumb("Diag", "Открыт Центр диагностики")
        Pal.load(this)
        styleWindow()
        buildUi()
    }

    override fun onResume() {
        super.onResume()
        UiWatchdog.onForeground()
        Diag.markReviewed(this)
        renderTabs()
        renderActiveTab()
        startPoller()
    }

    override fun onPause() {
        UiWatchdog.onBackground()
        handler.removeCallbacks(livePoller)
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

    private fun startPoller() {
        handler.removeCallbacks(livePoller)
        if (liveAuto) handler.postDelayed(livePoller, 1500L)
    }

    private fun fullReport(): String =
        Diag.buildReport(this, DiagHolder.chat, DiagHolder.pending, DiagHolder.note)

    private fun aiSummary(): String =
        Diag.buildAiSummary(this, DiagHolder.chat, DiagHolder.pending, DiagHolder.note)

    private fun exportZipBundleAsync() {
        ExportHelper.toast(this, "📦 Сборка ZIP-бандла…")
        val chat = DiagHolder.chat
        val pend = DiagHolder.pending
        val nt = DiagHolder.note
        Thread {
            val res = ExportHelper.saveDiagBundle(this, chat, pend, nt)
            handler.post {
                if (isFinishing || isDestroyed) return@post
                if (res != null) {
                    ExportHelper.toastLong(this, "✅ Загрузки/${res.first} (файлов: ${res.second})")
                } else {
                    ExportHelper.toastLong(this, "❌ Не удалось сохранить ZIP-бандл")
                }
            }
        }.start()
    }

    private fun showExportSheet() {
        val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
        showActionSheet(
            title = "Экспорт диагностики",
            subtitle = "Все API-ключи и токены автоматически замаскированы",
            items = listOf(
                SheetItem("Умный отчёт для ИИ", "Компактная выжимка проблем и логов (~4 КБ)", IconId.SPARK, badge = "реком.") {
                    ExportHelper.copy(this, aiSummary())
                },
                SheetItem("Скопировать полный отчёт", "Все метрики, сеть, краши и полный журнал", IconId.COPY) {
                    ExportHelper.copy(this, fullReport())
                },
                SheetItem("Сохранить ZIP-бандл в Загрузки", "ai_summary, full_report, net.json, session.log, crashes/", IconId.LAYERS) {
                    exportZipBundleAsync()
                },
                SheetItem("Сохранить полный отчёт (.txt)", "В папку Загрузки", IconId.SAVE) {
                    ExportHelper.saveTextToDownloads(this, "claudechat-diag-$stamp.txt", fullReport())
                },
                SheetItem("Экспорт истории сети (.json)", "Последние запросы HTTP/SSE с таймингами", IconId.CHART) {
                    ExportHelper.saveTextToDownloads(this, "claudechat-net-$stamp.json", Diag.netHistoryJson())
                },
                SheetItem("Поделиться отчётом", "Отправить через любое приложение", IconId.SHARE) {
                    ExportHelper.shareText(this, aiSummary())
                }
            )
        )
    }

    private fun buildUi() {
        val root = LinearLayout(this)
        root.orientation = LinearLayout.VERTICAL
        root.setBackgroundColor(Pal.bg)

        // ---- Шапка ----
        val bar = topBar("Центр диагностики", "←") { finishSmooth() }
        val ilp = { LinearLayout.LayoutParams(dp(40), dp(40)) }
        bar.addView(iconBtn(IconId.REFRESH, iconDp = 19, tint = Pal.text, padH = 9, padV = 9) {
            renderTabs()
            renderActiveTab()
            ExportHelper.toast(this, "Обновлено")
        }, ilp())
        bar.addView(iconBtn(IconId.TRASH, iconDp = 19, tint = Pal.sub, padH = 9, padV = 9) {
            confirmClearMenu()
        }, ilp())
        root.addView(bar, LinearLayout.LayoutParams(MATCH, WRAP))

        // ---- Панель вкладок ----
        tabBar = LinearLayout(this)
        tabBar.orientation = LinearLayout.HORIZONTAL
        tabBar.setBackgroundColor(Pal.bar)
        tabBar.setPadding(dp(10), dp(2), dp(10), dp(8))
        root.addView(tabBar, LinearLayout.LayoutParams(MATCH, WRAP))

        val topSep = View(this)
        topSep.setBackgroundColor(Pal.border)
        topSep.alpha = 0.55f
        root.addView(topSep, LinearLayout.LayoutParams(MATCH, dp(1)))

        // ---- Контент вкладки ----
        contentHost = FrameLayout(this)
        root.addView(contentHost, LinearLayout.LayoutParams(MATCH, 0, 1f))

        // ---- Нижняя панель экспорта ----
        val botSep = View(this)
        botSep.setBackgroundColor(Pal.border)
        botSep.alpha = 0.65f
        root.addView(botSep, LinearLayout.LayoutParams(MATCH, dp(1)))

        val footer = LinearLayout(this)
        footer.orientation = LinearLayout.HORIZONTAL
        footer.gravity = Gravity.CENTER_VERTICAL
        footer.setBackgroundColor(Pal.bar)
        footer.setPadding(dp(10), dp(8), dp(10), dp(10))

        val copyBtn = label("⚡ Умный отчёт для ИИ", 13.5f, Pal.white, true)
        copyBtn.gravity = Gravity.CENTER
        copyBtn.setPadding(dp(12), dp(10), dp(12), dp(10))
        copyBtn.background = withRipple(rounded(Pal.user, dp(12).toFloat()))
        Anim.bindPress(copyBtn)
        copyBtn.setOnClickListener {
            ExportHelper.copy(this, aiSummary())
            copyBtn.text = "✓ Скопировано для ИИ"
            Anim.pulse(copyBtn)
            copyBtn.postDelayed({
                if (!isFinishing && !isDestroyed) copyBtn.text = "⚡ Умный отчёт для ИИ"
            }, 1700L)
        }
        footer.addView(copyBtn, LinearLayout.LayoutParams(0, WRAP, 1f))

        val zipBtn = label("📦 ZIP", 13f, Pal.text, true)
        zipBtn.gravity = Gravity.CENTER
        zipBtn.setPadding(dp(13), dp(10), dp(13), dp(10))
        zipBtn.background = withRipple(roundedStroke(Pal.surface, Pal.border, dp(1), dp(12).toFloat()))
        Anim.bindPress(zipBtn)
        zipBtn.setOnClickListener { exportZipBundleAsync() }
        val zlp = LinearLayout.LayoutParams(WRAP, WRAP)
        zlp.leftMargin = dp(8)
        footer.addView(zipBtn, zlp)

        val moreBtn = iconBtn(IconId.MORE, iconDp = 19, tint = Pal.text, padH = 10, padV = 10, bgColor = Pal.surface, radiusDp = 12) {
            showExportSheet()
        }
        val mLp = LinearLayout.LayoutParams(dp(42), dp(42))
        mLp.leftMargin = dp(8)
        footer.addView(moreBtn, mLp)

        root.addView(footer, LinearLayout.LayoutParams(MATCH, WRAP))
        setContentView(root)
    }

    private fun confirmClearMenu() {
        showActionSheet(
            title = "Очистка диагностики",
            items = listOf(
                SheetItem("Очистить журнал и сеть", "Сбросит события, историю HTTP и session.log", IconId.TRASH) {
                    Diag.clear(this)
                    renderTabs()
                    renderActiveTab()
                    ExportHelper.toast(this, "Журнал очищен")
                },
                SheetItem("Очистить архив крашей", "Удалит сохранённые отчёты о сбоях", IconId.BUG, destructive = true) {
                    Diag.clearCrashes(this)
                    renderTabs()
                    renderActiveTab()
                    ExportHelper.toast(this, "Архив крашей очищен")
                }
            )
        )
    }

    private fun renderTabs() {
        tabBar.removeAllViews()
        val netCnt = Diag.netSnapshot().size
        val logCnt = Diag.eventsSnapshot().size
        val crashCnt = Diag.listCrashFiles(this).size

        val tabs = listOf(
            Triple(0, "Сводка", false),
            Triple(1, if (netCnt > 0) "Сеть ($netCnt)" else "Сеть", false),
            Triple(2, if (logCnt > 0) "Лог ($logCnt)" else "Лог", false),
            Triple(3, if (crashCnt > 0) "Краши ($crashCnt)" else "Краши", crashCnt > 0)
        )

        for ((idx, title, alert) in tabs) {
            val sel = idx == activeTab
            val textColor = when {
                sel -> Pal.white
                alert -> Pal.err
                else -> Pal.text
            }
            val tv = label(title, 12f, textColor, sel || alert)
            tv.gravity = Gravity.CENTER
            tv.maxLines = 1
            tv.ellipsize = TextUtils.TruncateAt.END
            tv.setPadding(dp(6), dp(8), dp(6), dp(8))
            tv.background = withRipple(
                when {
                    sel -> rounded(Pal.user, dp(12).toFloat())
                    alert -> roundedStroke(0x22FF6B6B, Pal.err, dp(1), dp(12).toFloat())
                    else -> roundedStroke(Pal.surface, Pal.border, dp(1), dp(12).toFloat())
                }
            )
            Anim.bindPress(tv, scaleDown = 0.95f)
            tv.setOnClickListener {
                if (activeTab != idx) {
                    activeTab = idx
                    renderTabs()
                    renderActiveTab()
                }
            }
            val lp = LinearLayout.LayoutParams(0, WRAP, 1f)
            if (idx > 0) lp.leftMargin = dp(6)
            tabBar.addView(tv, lp)
        }
    }

    private fun renderActiveTab() {
        contentHost.removeAllViews()
        logFeedBox = null
        logCounterLabel = null
        val view = when (activeTab) {
            0 -> buildOverviewTab()
            1 -> buildNetworkTab()
            2 -> buildLogTab()
            else -> buildCrashesTab()
        }
        contentHost.addView(view, FrameLayout.LayoutParams(MATCH, MATCH))
    }

    // ==================== ХЕЛПЕРЫ КАРТОЧЕК ====================

    private fun makeCard(title: String, icon: IconId, badge: String = "", badgeColor: Int = Pal.sub): LinearLayout {
        val card = LinearLayout(this)
        card.orientation = LinearLayout.VERTICAL
        card.setPadding(dp(14), dp(12), dp(14), dp(13))
        card.background = roundedStroke(Pal.surface, Pal.border, dp(1), dp(15).toFloat())

        val head = LinearLayout(this)
        head.orientation = LinearLayout.HORIZONTAL
        head.gravity = Gravity.CENTER_VERTICAL
        val iv = ImageView(this)
        iv.setImageDrawable(VectorIcon(icon, Pal.user, 1.9f))
        val ilp = LinearLayout.LayoutParams(dp(16), dp(16))
        ilp.rightMargin = dp(7)
        head.addView(iv, ilp)

        val tv = label(title, 13.5f, Pal.text, true)
        head.addView(tv, LinearLayout.LayoutParams(0, WRAP, 1f))

        if (badge.isNotEmpty()) {
            val b = label(badge, 11.5f, badgeColor, true)
            b.setPadding(dp(8), dp(3), dp(8), dp(3))
            b.background = roundedStroke(Pal.bg, badgeColor, dp(1), dp(9).toFloat())
            head.addView(b)
        }
        val hlp = LinearLayout.LayoutParams(MATCH, WRAP)
        hlp.bottomMargin = dp(8)
        card.addView(head, hlp)
        return card
    }

    private fun addKv(parent: LinearLayout, key: String, value: String, valueColor: Int = Pal.text) {
        val row = LinearLayout(this)
        row.orientation = LinearLayout.HORIZONTAL
        row.gravity = Gravity.CENTER_VERTICAL
        row.setPadding(0, dp(3), 0, dp(3))
        val k = label(key, 12.5f, Pal.sub, false)
        row.addView(k, LinearLayout.LayoutParams(0, WRAP, 1f))
        val v = label(value, 12.5f, valueColor, true)
        v.gravity = Gravity.END
        v.maxLines = 2
        v.ellipsize = TextUtils.TruncateAt.MIDDLE
        row.addView(v, LinearLayout.LayoutParams(WRAP, WRAP))
        parent.addView(row, LinearLayout.LayoutParams(MATCH, WRAP))
    }

    private fun miniActionBtn(text: String, accent: Boolean = false, onClick: () -> Unit): TextView {
        val b = label(text, 12.5f, if (accent) Pal.white else Pal.text, true)
        b.gravity = Gravity.CENTER
        b.setPadding(dp(12), dp(8), dp(12), dp(8))
        b.background = withRipple(
            if (accent) rounded(Pal.user, dp(10).toFloat())
            else roundedStroke(Pal.bg, Pal.border, dp(1), dp(10).toFloat())
        )
        Anim.bindPress(b)
        b.setOnClickListener { onClick() }
        return b
    }

    private fun showTextModal(title: String, text: String, saveName: String? = null) {
        val wrap = LinearLayout(this)
        wrap.orientation = LinearLayout.VERTICAL

        val sv = ScrollView(this)
        val tv = label(text, 11f, Pal.text, false)
        tv.typeface = Typeface.MONOSPACE
        tv.setTextIsSelectable(true)
        tv.setPadding(dp(16), dp(12), dp(16), dp(12))
        sv.addView(tv)
        wrap.addView(sv, LinearLayout.LayoutParams(MATCH, 0, 1f))

        val b = dlg()
            .setTitle(title)
            .setView(wrap)
            .setPositiveButton("Скопировать") { _, _ -> ExportHelper.copy(this, text) }
            .setNegativeButton("Закрыть", null)
        if (saveName != null) {
            b.setNeutralButton("💾 В Загрузки") { _, _ ->
                ExportHelper.saveTextToDownloads(this, saveName, text)
            }
        }
        b.show()
    }

    // ==================== ВКЛАДКА 1: СВОДКА ====================

    private fun buildOverviewTab(): View {
        val sv = ScrollView(this)
        val col = LinearLayout(this)
        col.orientation = LinearLayout.VERTICAL
        col.setPadding(dp(12), dp(10), dp(12), dp(22))
        sv.addView(col, ViewGroup.LayoutParams(MATCH, WRAP))

        val cardLp = { top: Int ->
            LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dp(top) }
        }

        // 0. Интерактивная авто-самопроверка (6 тестов в 1 тап)
        val checks = SelfCheck.lastResults()
        val hasFail = checks.any { it.status == CheckStatus.FAIL }
        val hasWarn = checks.any { it.status == CheckStatus.WARN }
        val checkBadge = when {
            SelfCheck.running -> "идёт тест…"
            checks.isEmpty() -> "6 тестов"
            hasFail -> "есть ошибки"
            hasWarn -> "предупреждения"
            else -> "всё ОК"
        }
        val checkBadgeCol = when {
            SelfCheck.running -> Pal.user
            checks.isEmpty() -> Pal.sub
            hasFail -> Pal.err
            hasWarn -> Pal.user
            else -> Pal.ok
        }
        val cCheck = makeCard("Авто-самопроверка", IconId.CHECK, checkBadge, checkBadgeCol)

        if (SelfCheck.running) {
            val runRow = LinearLayout(this)
            runRow.orientation = LinearLayout.HORIZONTAL
            runRow.gravity = Gravity.CENTER_VERTICAL
            runRow.setPadding(dp(10), dp(8), dp(10), dp(8))
            runRow.background = roundedStroke(Pal.bg, Pal.user, dp(1), dp(11).toFloat())
            val dots = PulseDotsView(this, Pal.user)
            runRow.addView(dots, LinearLayout.LayoutParams(dp(26), dp(14)).apply { rightMargin = dp(8) })
            val stTv = label(checkProgressText.ifEmpty { "Запуск проверок…" }, 12.5f, Pal.text, true)
            stTv.maxLines = 1
            stTv.ellipsize = TextUtils.TruncateAt.END
            runRow.addView(stTv, LinearLayout.LayoutParams(0, WRAP, 1f))
            cCheck.addView(runRow, LinearLayout.LayoutParams(MATCH, WRAP))
        } else {
            val btnRow = LinearLayout(this)
            btnRow.orientation = LinearLayout.HORIZONTAL
            val runBtn = miniActionBtn(
                if (checks.isEmpty()) "⚡ Запустить самопроверку" else "⚡ Повторить самопроверку",
                accent = true
            ) {
                checkProgressText = "Подготовка…"
                SelfCheck.runAsync(
                    c = this,
                    chat = DiagHolder.chat,
                    onProgress = { step, total, title, _ ->
                        if (!isFinishing && !isDestroyed) {
                            checkProgressText = "Шаг $step/$total: $title"
                            if (activeTab == 0) renderActiveTab()
                        }
                    },
                    onFinished = {
                        if (!isFinishing && !isDestroyed) {
                            checkProgressText = ""
                            renderTabs()
                            if (activeTab == 0) renderActiveTab()
                        }
                    }
                )
                renderActiveTab()
            }
            btnRow.addView(runBtn, LinearLayout.LayoutParams(0, WRAP, 1f))
            if (checks.isNotEmpty()) {
                val cpBtn = miniActionBtn("Итог") {
                    ExportHelper.copy(this, SelfCheck.formatFull())
                }
                btnRow.addView(cpBtn, LinearLayout.LayoutParams(WRAP, WRAP).apply { leftMargin = dp(8) })
            }
            cCheck.addView(btnRow, LinearLayout.LayoutParams(MATCH, WRAP))
        }

        if (checks.isNotEmpty()) {
            val sumTv = label(SelfCheck.formatSummary(), 12f, Pal.sub, true)
            sumTv.setPadding(0, dp(8), 0, dp(4))
            cCheck.addView(sumTv)
            for (ck in checks) {
                val rColor = when (ck.status) {
                    CheckStatus.PASS -> Pal.ok
                    CheckStatus.WARN -> Pal.user
                    CheckStatus.FAIL -> Pal.err
                    CheckStatus.SKIP -> Pal.sub
                }
                val itemBox = LinearLayout(this)
                itemBox.orientation = LinearLayout.VERTICAL
                itemBox.setPadding(dp(9), dp(6), dp(9), dp(6))
                itemBox.background = rounded(Pal.bg, dp(9).toFloat())

                val hRow = LinearLayout(this)
                hRow.orientation = LinearLayout.HORIZONTAL
                hRow.gravity = Gravity.CENTER_VERTICAL
                val tView = label("${ck.status.icon} ${ck.title}", 12.5f, rColor, true)
                tView.maxLines = 1
                tView.ellipsize = TextUtils.TruncateAt.END
                hRow.addView(tView, LinearLayout.LayoutParams(0, WRAP, 1f))
                if (ck.durationMs > 0L) {
                    hRow.addView(label("${ck.durationMs} мс", 11f, Pal.sub, false))
                }
                itemBox.addView(hRow, LinearLayout.LayoutParams(MATCH, WRAP))

                val dView = label(ck.detail, 11.5f, Pal.text, false)
                dView.setPadding(0, dp(2), 0, 0)
                itemBox.addView(dView)

                cCheck.addView(itemBox, LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dp(5) })
            }
        }
        col.addView(cCheck, cardLp(0))

        // 1. Система и память
        val rt = Runtime.getRuntime()
        val usedMb = (rt.totalMemory() - rt.freeMemory()) / (1024 * 1024)
        val maxMb = maxOf(1L, rt.maxMemory() / (1024 * 1024))
        val pct = ((usedMb * 100L) / maxMb).toInt().coerceIn(0, 100)
        val nativeMb = Debug.getNativeHeapAllocatedSize() / (1024 * 1024)
        val ver = try { packageManager.getPackageInfo(packageName, 0).versionName } catch (_: Exception) { "?" }
        val upSec = ((System.currentTimeMillis() - Diag.sessionStartMs) / 1000L).coerceAtLeast(0L)

        val memColor = when {
            pct >= 80 -> Pal.err
            pct >= 60 -> Pal.user
            else -> Pal.ok
        }
        val cSys = makeCard("Система и память", IconId.CHART, "v$ver", Pal.user)
        addKv(cSys, "Устройство", "${Build.MANUFACTURER} ${Build.MODEL}")
        addKv(cSys, "Android", "${Build.VERSION.RELEASE} (SDK ${Build.VERSION.SDK_INT})")
        addKv(cSys, "Аптайм сессии", "${upSec} с · ошибок: ${Diag.sessionErrorsCount}", if (Diag.sessionErrorsCount > 0) Pal.err else Pal.ok)
        addKv(cSys, "JVM Heap", "$usedMb / $maxMb МБ ($pct%)", memColor)

        // Визуальная полоса загрузки памяти
        val barTrack = FrameLayout(this)
        barTrack.background = rounded(Pal.bg, dp(4).toFloat())
        val fill = View(this)
        fill.background = rounded(memColor, dp(4).toFloat())
        barTrack.addView(fill, FrameLayout.LayoutParams(0, MATCH))
        barTrack.post {
            val w = barTrack.width
            if (w > 0) {
                val flp = fill.layoutParams
                flp.width = maxOf(dp(6), (w * pct) / 100)
                fill.layoutParams = flp
            }
        }
        val btlp = LinearLayout.LayoutParams(MATCH, dp(7))
        btlp.topMargin = dp(4)
        btlp.bottomMargin = dp(6)
        cSys.addView(barTrack, btlp)

        addKv(cSys, "Native Heap", "$nativeMb МБ")
        addKv(cSys, "ThumbCache", ThumbCache.stats())
        val fCnt = UiWatchdog.count()
        addKv(cSys, "Фризы UI (Watchdog)", UiWatchdog.summary(), if (fCnt > 0) Pal.user else Pal.ok)
        col.addView(cSys, cardLp(10))

        // 2. Фон и разрешения
        val notifOk = if (Build.VERSION.SDK_INT >= 33) {
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
        } else true
        val battOk = Diag.isBatteryUnrestricted(this)
        val tasks = ChatEngine.allTasks()
        val cBg = makeCard(
            "Фоновая работа (ChatEngine)",
            IconId.LAYERS,
            if (tasks.isNotEmpty()) "активно: ${tasks.size}" else "ожидание",
            if (tasks.isNotEmpty()) Pal.user else Pal.sub
        )
        addKv(cBg, "Уведомления шторки", if (notifOk) "разрешены ✅" else "запрещены ⚠", if (notifOk) Pal.ok else Pal.err)
        addKv(cBg, "Батарея (фон)", if (battOk) "без ограничений ✅" else "ограничена ⚠", if (battOk) Pal.ok else Pal.err)
        for (t in tasks) {
            val row = LinearLayout(this)
            row.orientation = LinearLayout.HORIZONTAL
            row.gravity = Gravity.CENTER_VERTICAL
            row.setPadding(dp(8), dp(6), dp(8), dp(6))
            row.background = roundedStroke(Pal.bg, Pal.user, dp(1), dp(10).toFloat())
            val dots = PulseDotsView(this, Pal.user)
            val dlp = LinearLayout.LayoutParams(dp(24), dp(14))
            dlp.rightMargin = dp(6)
            row.addView(dots, dlp)
            val txt = label("«${t.chat.title.take(24)}» · ${t.status} (${t.elapsedSec()}с)", 12f, Pal.text, true)
            txt.maxLines = 1
            txt.ellipsize = TextUtils.TruncateAt.END
            row.addView(txt, LinearLayout.LayoutParams(0, WRAP, 1f))
            val rlp = LinearLayout.LayoutParams(MATCH, WRAP)
            rlp.topMargin = dp(6)
            cBg.addView(row, rlp)
        }
        if (!battOk) {
            val bBtn = miniActionBtn("🔋 Открыть настройки батареи") {
                try {
                    startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
                } catch (_: Exception) {
                    ExportHelper.toastLong(this, "Откройте Настройки → Приложения → Claude Chat → Батарея")
                }
            }
            val blp = LinearLayout.LayoutParams(MATCH, WRAP)
            blp.topMargin = dp(8)
            cBg.addView(bBtn, blp)
        }
        col.addView(cBg, cardLp(10))

        // 3. Активный API и сеть
        val pr = Store.effectiveProfile(this, DiagHolder.chat)
        val cApi = makeCard("API и сеть", IconId.SPARK, pr.proto.id.uppercase(Locale.US), Pal.user)
        addKv(cApi, "Профиль", "${pr.name} (всего: ${Store.profiles(this).size})")
        addKv(cApi, "Модель", pr.model)
        addKv(cApi, "Адрес", pr.url.removePrefix("https://").removePrefix("http://").take(34))
        addKv(cApi, "Авторизация", pr.auth.id)
        addKv(cApi, "Сеть (сессия)", Diag.netStatsSummary())
        if (Diag.lastHttpCode > 0) {
            addKv(
                cApi,
                "Последний HTTP",
                "HTTP ${Diag.lastHttpCode} · ${Diag.lastDurationMs} мс · SSE ${Diag.lastSseEventsCount}",
                if (Diag.lastHttpCode in 200..299) Pal.ok else Pal.err
            )
        }
        col.addView(cApi, cardLp(10))

        // 4. Хранилище и быстрая очистка
        val pendingFiles = DiagHolder.pending.flatMap { listOf(it.file, it.file + ".orig.zip") }.toSet()
        val st = Store.storageStats(this, pendingFiles)
        val cStore = makeCard("Хранилище", IconId.FILE, ExportHelper.formatBytes(st.chatBytes + st.attBytes), Pal.sub)
        addKv(cStore, "Чаты", "${st.chatCount} шт. (${ExportHelper.formatBytes(st.chatBytes)})")
        addKv(cStore, "Вложения", "${st.attCount} шт. (${ExportHelper.formatBytes(st.attBytes)})")
        if (st.orphanCount > 0) {
            addKv(cStore, "Лишние (осиротевшие)", "${st.orphanCount} шт. (${ExportHelper.formatBytes(st.orphanBytes)})", Pal.err)
        }
        val actRow = LinearLayout(this)
        actRow.orientation = LinearLayout.HORIZONTAL
        val cleanBtn = miniActionBtn("🧹 Очистить лишнее и кэш") {
            val (cnt, freed) = Store.cleanOrphanAttachments(this, pendingFiles)
            ThumbCache.clear()
            renderActiveTab()
            ExportHelper.toastLong(
                this,
                if (cnt > 0) "Удалено: $cnt (${ExportHelper.formatBytes(freed)}), кэш очищен"
                else "Лишних файлов нет, кэш очищен"
            )
        }
        val rawBtn = miniActionBtn("📄 Весь отчёт") {
            val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
            showTextModal("Полный отчёт диагностики", fullReport(), "claudechat-diag-$stamp.txt")
        }
        actRow.addView(cleanBtn, LinearLayout.LayoutParams(0, WRAP, 1f).apply { rightMargin = dp(8) })
        actRow.addView(rawBtn, LinearLayout.LayoutParams(WRAP, WRAP))
        val alp = LinearLayout.LayoutParams(MATCH, WRAP)
        alp.topMargin = dp(8)
        cStore.addView(actRow, alp)
        col.addView(cStore, cardLp(10))

        return sv
    }

    // ==================== ВКЛАДКА 2: СЕТЕВОЙ ИНСПЕКТОР ====================

    private fun buildNetworkTab(): View {
        val sv = ScrollView(this)
        val col = LinearLayout(this)
        col.orientation = LinearLayout.VERTICAL
        col.setPadding(dp(12), dp(10), dp(12), dp(22))
        sv.addView(col, ViewGroup.LayoutParams(MATCH, WRAP))

        // Агрегатная сводка
        val sumCard = makeCard("Сетевой и SSE-инспектор", IconId.CHART)
        val sumTv = label(Diag.netStatsSummary(), 13f, Pal.text, false)
        sumCard.addView(sumTv)

        val btnRow = LinearLayout(this)
        btnRow.orientation = LinearLayout.HORIZONTAL
        val filters = listOf(0 to "Все", 1 to "Ошибки", 2 to "SSE")
        for ((idx, lbl) in filters) {
            val sel = netFilter == idx
            val chip = label(lbl, 12f, if (sel) Pal.white else Pal.text, sel)
            chip.setPadding(dp(11), dp(6), dp(11), dp(6))
            chip.background = withRipple(
                if (sel) rounded(Pal.user, dp(14).toFloat())
                else roundedStroke(Pal.bg, Pal.border, dp(1), dp(14).toFloat())
            )
            Anim.bindPress(chip, scaleDown = 0.94f)
            chip.setOnClickListener {
                netFilter = idx
                renderActiveTab()
            }
            val clp = LinearLayout.LayoutParams(WRAP, WRAP)
            clp.rightMargin = dp(7)
            btnRow.addView(chip, clp)
        }
        btnRow.addView(View(this), LinearLayout.LayoutParams(0, dp(1), 1f))
        val jsonBtn = miniActionBtn("JSON") {
            val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
            showTextModal("История сети (JSON)", Diag.netHistoryJson(), "claudechat-net-$stamp.json")
        }
        btnRow.addView(jsonBtn)
        val brLp = LinearLayout.LayoutParams(MATCH, WRAP)
        brLp.topMargin = dp(10)
        sumCard.addView(btnRow, brLp)
        col.addView(sumCard, LinearLayout.LayoutParams(MATCH, WRAP))

        val all = Diag.netSnapshot()
        val list = when (netFilter) {
            1 -> all.filter { !it.isOk() && !it.cancelled }
            2 -> all.filter { it.stream }
            else -> all
        }

        if (list.isEmpty()) {
            val empty = label(
                if (all.isEmpty()) "HTTP-запросов в этой сессии ещё не было. Отправьте сообщение или проверьте подключение в настройках."
                else "Нет запросов, подходящих под выбранный фильтр.",
                13.5f, Pal.sub, false
            )
            empty.gravity = Gravity.CENTER
            empty.setPadding(dp(12), dp(36), dp(12), dp(12))
            col.addView(empty)
            return sv
        }

        val fmt = SimpleDateFormat("HH:mm:ss", Locale.US)
        for (rec in list) {
            val card = LinearLayout(this)
            card.orientation = LinearLayout.VERTICAL
            card.setPadding(dp(12), dp(10), dp(12), dp(10))
            val borderCol = when {
                rec.cancelled -> Pal.border
                rec.isOk() -> Pal.border
                else -> Pal.err
            }
            card.background = withRipple(roundedStroke(Pal.surface, borderCol, dp(1), dp(14).toFloat()))
            Anim.bindPress(card, scaleDown = 0.98f)
            card.setOnClickListener {
                showTextModal("Запрос #${rec.id} (${rec.method})", rec.formatDetail())
            }

            // Строка 1: метод + модель + бейдж статуса
            val r1 = LinearLayout(this)
            r1.orientation = LinearLayout.HORIZONTAL
            r1.gravity = Gravity.CENTER_VERTICAL

            val statusText = when {
                rec.cancelled -> "ОТМЕНЁН"
                rec.httpCode > 0 -> "HTTP ${rec.httpCode}"
                else -> "ОШИБКА"
            }
            val statusColor = when {
                rec.cancelled -> Pal.sub
                rec.isOk() -> Pal.ok
                else -> Pal.err
            }
            val badge = label(statusText, 11f, statusColor, true)
            badge.setPadding(dp(7), dp(3), dp(7), dp(3))
            badge.background = roundedStroke(Pal.bg, statusColor, dp(1), dp(8).toFloat())
            val blp = LinearLayout.LayoutParams(WRAP, WRAP)
            blp.rightMargin = dp(8)
            r1.addView(badge, blp)

            val mdl = rec.model.substringAfterLast('/').ifEmpty { rec.method }
            val title = label("#${rec.id} ${rec.method} · $mdl", 13.5f, Pal.text, true)
            title.maxLines = 1
            title.ellipsize = TextUtils.TruncateAt.END
            r1.addView(title, LinearLayout.LayoutParams(0, WRAP, 1f))

            val timeTv = label(fmt.format(Date(rec.tsMs)), 11.5f, Pal.sub, false)
            r1.addView(timeTv)
            card.addView(r1, LinearLayout.LayoutParams(MATCH, WRAP))

            // Строка 2: тайминги и скорость
            val parts = mutableListOf("${rec.totalMs} мс")
            if (rec.ttfbMs > 0) parts.add("TTFB ${rec.ttfbMs} мс")
            if (rec.inTok > 0 || rec.outTok > 0) parts.add("${rec.inTok}/${rec.outTok} тк")
            val spd = rec.tokPerSec()
            if (spd >= 0.5) parts.add(String.format(Locale.US, "%.1f т/с", spd))
            if (rec.cacheReadTok > 0) parts.add("cache ${Files.formatTokens(rec.cacheReadTok)}")
            if (rec.retries > 0) parts.add("повт. ${rec.retries}")
            val r2 = label(parts.joinToString(" · "), 12f, Pal.sub, false)
            r2.setPadding(0, dp(5), 0, 0)
            card.addView(r2)

            if (rec.maxGapMs >= 4000L) {
                val stall = label("⚠ Пауза в SSE-потоке: ${rec.maxGapMs / 1000L} с (событий: ${rec.sseEvents})", 11.5f, Pal.user, true)
                stall.setPadding(0, dp(4), 0, 0)
                card.addView(stall)
            }
            if (rec.error.isNotEmpty()) {
                val errTv = label(rec.error.replace("\n", " ").take(140), 12f, Pal.err, false)
                errTv.setPadding(0, dp(4), 0, 0)
                card.addView(errTv)
            }

            val clp = LinearLayout.LayoutParams(MATCH, WRAP)
            clp.topMargin = dp(8)
            col.addView(card, clp)
        }
        return sv
    }

    // ==================== ВКЛАДКА 3: ЖИВОЙ ЛОГ ====================

    private fun buildLogTab(): View {
        val wrap = LinearLayout(this)
        wrap.orientation = LinearLayout.VERTICAL

        // Поиск + живой тумблер
        val topControls = LinearLayout(this)
        topControls.orientation = LinearLayout.HORIZONTAL
        topControls.gravity = Gravity.CENTER_VERTICAL
        topControls.setPadding(dp(12), dp(8), dp(12), dp(4))

        val sBox = LinearLayout(this)
        sBox.orientation = LinearLayout.HORIZONTAL
        sBox.gravity = Gravity.CENTER_VERTICAL
        sBox.background = roundedStroke(Pal.surface, Pal.border, dp(1), dp(14).toFloat())
        sBox.setPadding(dp(10), dp(1), dp(6), dp(1))

        val sIc = ImageView(this)
        sIc.setImageDrawable(VectorIcon(IconId.SEARCH, Pal.sub, 1.9f))
        sBox.addView(sIc, LinearLayout.LayoutParams(dp(16), dp(16)).apply { rightMargin = dp(6) })

        val search = EditText(this)
        search.hint = "Фильтр лога…"
        search.setHintTextColor(Pal.sub)
        search.setTextColor(Pal.text)
        search.textSize = 13.5f
        search.setSingleLine(true)
        search.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        search.background = null
        search.setPadding(0, dp(7), 0, dp(7))
        search.setText(logQuery)
        search.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, st: Int, c: Int, a: Int) {}
            override fun onTextChanged(s: CharSequence?, st: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: Editable?) {
                logQuery = s?.toString() ?: ""
                fillLogFeed()
            }
        })
        sBox.addView(search, LinearLayout.LayoutParams(0, WRAP, 1f))
        topControls.addView(sBox, LinearLayout.LayoutParams(0, WRAP, 1f))

        val liveBtn = label(if (liveAuto) "⚡ Живой" else "Пауза", 12f, if (liveAuto) Pal.white else Pal.sub, true)
        liveBtn.setPadding(dp(10), dp(8), dp(10), dp(8))
        liveBtn.background = withRipple(
            if (liveAuto) rounded(Pal.user, dp(12).toFloat())
            else roundedStroke(Pal.surface, Pal.border, dp(1), dp(12).toFloat())
        )
        Anim.bindPress(liveBtn, scaleDown = 0.94f)
        liveBtn.setOnClickListener {
            liveAuto = !liveAuto
            liveBtn.text = if (liveAuto) "⚡ Живой" else "Пауза"
            liveBtn.setTextColor(if (liveAuto) Pal.white else Pal.sub)
            liveBtn.background = withRipple(
                if (liveAuto) rounded(Pal.user, dp(12).toFloat())
                else roundedStroke(Pal.surface, Pal.border, dp(1), dp(12).toFloat())
            )
            startPoller()
        }
        val llp = LinearLayout.LayoutParams(WRAP, WRAP)
        llp.leftMargin = dp(8)
        topControls.addView(liveBtn, llp)
        wrap.addView(topControls, LinearLayout.LayoutParams(MATCH, WRAP))

        // Фильтры уровней
        val chipScroll = HorizontalScrollView(this)
        chipScroll.isHorizontalScrollBarEnabled = false
        val chipRow = LinearLayout(this)
        chipRow.orientation = LinearLayout.HORIZONTAL
        chipRow.setPadding(dp(12), dp(4), dp(12), dp(6))

        val levels: List<Pair<DiagLevel?, String>> = listOf(
            null to "Все",
            DiagLevel.ERR to "ERR",
            DiagLevel.WARN to "WRN",
            DiagLevel.NET to "NET",
            DiagLevel.SSE to "SSE",
            DiagLevel.BG to "BG",
            DiagLevel.UI to "UI",
            DiagLevel.INFO to "INF"
        )
        for ((lvl, name) in levels) {
            val sel = logLevelFilter == lvl
            val c = label(name, 11.5f, if (sel) Pal.white else Pal.text, sel)
            c.setPadding(dp(11), dp(5), dp(11), dp(5))
            c.background = withRipple(
                if (sel) rounded(Pal.user, dp(13).toFloat())
                else roundedStroke(Pal.surface, Pal.border, dp(1), dp(13).toFloat())
            )
            Anim.bindPress(c, scaleDown = 0.94f)
            c.setOnClickListener {
                logLevelFilter = lvl
                renderActiveTab()
            }
            chipRow.addView(c, LinearLayout.LayoutParams(WRAP, WRAP).apply { rightMargin = dp(6) })
        }
        chipScroll.addView(chipRow)
        wrap.addView(chipScroll, LinearLayout.LayoutParams(MATCH, WRAP))

        // Инфо-строка + кнопка session.log с диска
        val metaRow = LinearLayout(this)
        metaRow.orientation = LinearLayout.HORIZONTAL
        metaRow.gravity = Gravity.CENTER_VERTICAL
        metaRow.setPadding(dp(14), dp(2), dp(12), dp(6))

        val cntTv = label("", 11.5f, Pal.sub, false)
        logCounterLabel = cntTv
        metaRow.addView(cntTv, LinearLayout.LayoutParams(0, WRAP, 1f))

        val diskBtn = label("📂 session.log (диск)", 11.5f, Pal.link, true)
        diskBtn.setPadding(dp(8), dp(4), dp(8), dp(4))
        diskBtn.setOnClickListener {
            val txt = Diag.readSessionLog(this, 40_000).ifEmpty { "Файл session.log пока пуст." }
            showTextModal("session.log (с диска)", txt, "claudechat-session.log")
        }
        metaRow.addView(diskBtn)
        wrap.addView(metaRow, LinearLayout.LayoutParams(MATCH, WRAP))

        val sv = ScrollView(this)
        val feed = LinearLayout(this)
        feed.orientation = LinearLayout.VERTICAL
        feed.setPadding(dp(10), dp(2), dp(10), dp(18))
        logFeedBox = feed
        sv.addView(feed, ViewGroup.LayoutParams(MATCH, WRAP))
        wrap.addView(sv, LinearLayout.LayoutParams(MATCH, 0, 1f))

        fillLogFeed()
        return wrap
    }

    private fun levelColor(lvl: DiagLevel): Int = when (lvl) {
        DiagLevel.ERR -> Pal.err
        DiagLevel.WARN -> Pal.user
        DiagLevel.NET -> Pal.ok
        DiagLevel.SSE -> Pal.link
        DiagLevel.BG -> Pal.text
        DiagLevel.UI -> Pal.sub
        DiagLevel.INFO -> Pal.sub
    }

    private fun fillLogFeed() {
        val box = logFeedBox ?: return
        box.removeAllViews()
        val all = Diag.eventsSnapshot()
        lastLogCount = all.size
        val q = logQuery.trim()
        val filtered = all.asReversed().filter { ev ->
            (logLevelFilter == null || ev.level == logLevelFilter) &&
                (q.isEmpty() || ev.message.contains(q, true) || ev.source.contains(q, true) || ev.level.tag.contains(q, true))
        }
        logCounterLabel?.text = "Показано: ${filtered.size} из ${all.size} (новые сверху)"

        if (filtered.isEmpty()) {
            val empty = label("Событий нет.", 13.5f, Pal.sub, false)
            empty.gravity = Gravity.CENTER
            empty.setPadding(dp(12), dp(28), dp(12), dp(12))
            box.addView(empty)
            return
        }

        val shown = filtered.take(180)
        for (ev in shown) {
            val tv = TextView(this)
            tv.typeface = Typeface.MONOSPACE
            tv.textSize = 11f
            tv.setTextColor(levelColor(ev.level))
            tv.setTextIsSelectable(true)
            tv.setPadding(dp(8), dp(5), dp(8), dp(5))
            tv.background = rounded(Pal.code, dp(8).toFloat())
            tv.text = ev.formatLine()
            val lp = LinearLayout.LayoutParams(MATCH, WRAP)
            lp.topMargin = dp(4)
            box.addView(tv, lp)
        }
    }

    // ==================== ВКЛАДКА 4: АРХИВ КРАШЕЙ И ВЫХОДЫ ANDROID ====================

    private fun buildCrashesTab(): View {
        val sv = ScrollView(this)
        val col = LinearLayout(this)
        col.orientation = LinearLayout.VERTICAL
        col.setPadding(dp(12), dp(10), dp(12), dp(22))
        sv.addView(col, ViewGroup.LayoutParams(MATCH, WRAP))

        // 1. Системные причины выхода Android 11+
        val exits = Diag.readSystemExitReasons(this, 8)
        val cExit = makeCard("Завершения системы (Android ExitInfo)", IconId.LAYERS, "${exits.size}", Pal.sub)
        if (exits.isEmpty()) {
            cExit.addView(label("Нет записей (или Android < 11).", 12.5f, Pal.sub, false))
        } else {
            for (ex in exits) {
                val bad = ex.contains("CRASH") || ex.contains("ANR") || ex.contains("LOW_MEMORY")
                val tv = label("• $ex", 11.5f, if (bad) Pal.err else Pal.sub, bad)
                tv.typeface = Typeface.MONOSPACE
                tv.setPadding(0, dp(3), 0, dp(3))
                cExit.addView(tv)
            }
        }
        col.addView(cExit, LinearLayout.LayoutParams(MATCH, WRAP))

        // 1.5. Фризы главного потока (UI Watchdog)
        val freezes = UiWatchdog.snapshot()
        val cFreeze = makeCard(
            "Фризы главного потока (Watchdog)",
            IconId.CHART,
            if (freezes.isEmpty()) "0" else "${freezes.size} · макс. ${UiWatchdog.maxFreezeMs()}мс",
            if (freezes.isEmpty()) Pal.ok else Pal.user
        )
        if (freezes.isEmpty()) {
            cFreeze.addView(label("Подвисаний UI дольше 1.2 с не зафиксировано.", 12.5f, Pal.sub, false))
        } else {
            val fFmt = SimpleDateFormat("HH:mm:ss", Locale.US)
            for (fr in freezes) {
                val fRow = LinearLayout(this)
                fRow.orientation = LinearLayout.VERTICAL
                fRow.setPadding(dp(10), dp(7), dp(10), dp(7))
                fRow.background = withRipple(roundedStroke(Pal.bg, Pal.user, dp(1), dp(10).toFloat()))
                Anim.bindPress(fRow, scaleDown = 0.98f)
                fRow.setOnClickListener {
                    showTextModal("Фриз UI #${fr.id} (${fr.durationMs} мс)", fr.formatDetail())
                }
                val fHead = label("⚠ ${fr.durationMs} мс · ${fFmt.format(Date(fr.tsMs))} · ${fr.topFrame}", 12f, Pal.user, true)
                fHead.maxLines = 1
                fHead.ellipsize = TextUtils.TruncateAt.END
                fRow.addView(fHead)
                val fSub = label("Нажмите, чтобы посмотреть стектрейс главного потока", 11f, Pal.sub, false)
                fSub.setPadding(0, dp(2), 0, 0)
                fRow.addView(fSub)
                cFreeze.addView(fRow, LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dp(6) })
            }
        }
        col.addView(cFreeze, LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dp(10) })

        // 2. Сохранённые краши приложения
        val crashes = Diag.listCrashFiles(this)
        val hdrRow = LinearLayout(this)
        hdrRow.orientation = LinearLayout.HORIZONTAL
        hdrRow.gravity = Gravity.CENTER_VERTICAL
        hdrRow.setPadding(dp(4), dp(14), dp(4), dp(6))
        val hTitle = label("АРХИВ КРАШЕЙ (${crashes.size})", 11.5f, Pal.sub, true)
        hTitle.letterSpacing = 0.08f
        hdrRow.addView(hTitle, LinearLayout.LayoutParams(0, WRAP, 1f))
        if (crashes.isNotEmpty()) {
            val clearBtn = label("Очистить", 12f, Pal.err, true)
            clearBtn.setPadding(dp(8), dp(4), dp(8), dp(4))
            clearBtn.setOnClickListener {
                dlg()
                    .setMessage("Удалить все сохранённые отчёты о крашах (${crashes.size})?")
                    .setPositiveButton("Удалить") { _, _ ->
                        Diag.clearCrashes(this)
                        renderTabs()
                        renderActiveTab()
                    }
                    .setNegativeButton("Отмена", null)
                    .show()
            }
            hdrRow.addView(clearBtn)
        }
        col.addView(hdrRow, LinearLayout.LayoutParams(MATCH, WRAP))

        if (crashes.isEmpty()) {
            val okCard = LinearLayout(this)
            okCard.orientation = LinearLayout.VERTICAL
            okCard.gravity = Gravity.CENTER_HORIZONTAL
            okCard.setPadding(dp(16), dp(22), dp(16), dp(22))
            okCard.background = roundedStroke(Pal.surface, Pal.border, dp(1), dp(15).toFloat())
            val ic = ImageView(this)
            ic.setImageDrawable(VectorIcon(IconId.CHECK, Pal.ok, 2.3f))
            okCard.addView(ic, LinearLayout.LayoutParams(dp(28), dp(28)))
            val t = label("Крашей не зафиксировано", 14.5f, Pal.text, true)
            t.setPadding(0, dp(8), 0, dp(3))
            okCard.addView(t)
            okCard.addView(label("Если приложение когда-либо упадёт, полный стектрейс и контекст появятся здесь.", 12.5f, Pal.sub, false).apply {
                gravity = Gravity.CENTER
            })
            col.addView(okCard, LinearLayout.LayoutParams(MATCH, WRAP))
            return sv
        }

        val fmt = SimpleDateFormat("dd.MM.yyyy HH:mm:ss", Locale.getDefault())
        for (f in crashes) {
            col.addView(buildCrashCard(f, fmt), LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dp(8) })
        }
        return sv
    }

    private fun buildCrashCard(f: File, fmt: SimpleDateFormat): LinearLayout {
        val raw = try { f.readText(Charsets.UTF_8) } catch (_: Exception) { "" }
        val placeLine = raw.lineSequence().firstOrNull { it.startsWith("Место:") }?.removePrefix("Место:")?.trim() ?: f.name
        val exLine = raw.lineSequence().dropWhile { !it.startsWith("--- STACKTRACE ---") }.drop(1).firstOrNull()?.trim() ?: ""

        val card = LinearLayout(this)
        card.orientation = LinearLayout.VERTICAL
        card.setPadding(dp(13), dp(11), dp(13), dp(11))
        card.background = withRipple(roundedStroke(Pal.surface, Pal.err, dp(1), dp(14).toFloat()))
        Anim.bindPress(card, scaleDown = 0.98f)
        card.setOnClickListener {
            showTextModal(f.name, raw.ifEmpty { "Пустой файл" }, f.name)
        }

        val head = LinearLayout(this)
        head.orientation = LinearLayout.HORIZONTAL
        head.gravity = Gravity.CENTER_VERTICAL
        val title = label(placeLine, 13.5f, Pal.err, true)
        title.maxLines = 1
        title.ellipsize = TextUtils.TruncateAt.END
        head.addView(title, LinearLayout.LayoutParams(0, WRAP, 1f))
        val time = label(fmt.format(Date(f.lastModified())), 11.5f, Pal.sub, false)
        head.addView(time)
        card.addView(head, LinearLayout.LayoutParams(MATCH, WRAP))

        if (exLine.isNotEmpty()) {
            val exTv = label(exLine.take(140), 12f, Pal.text, false)
            exTv.typeface = Typeface.MONOSPACE
            exTv.setPadding(0, dp(5), 0, 0)
            card.addView(exTv)
        }

        val meta = label("${f.name} · ${ExportHelper.formatBytes(f.length())} · нажмите, чтобы открыть", 11.5f, Pal.sub, false)
        meta.setPadding(0, dp(5), 0, 0)
        card.addView(meta)
        return card
    }
}
