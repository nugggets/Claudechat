package com.nugggets.claudechat

import android.app.Activity
import android.content.Intent
import android.os.Bundle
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
import android.widget.Toast
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

private const val MATCH = ViewGroup.LayoutParams.MATCH_PARENT
private const val WRAP = ViewGroup.LayoutParams.WRAP_CONTENT
private const val RQ_EXPORT = 21
private const val RQ_BACKUP = 22
private const val RQ_RESTORE = 23

private enum class HistFilter(val label: String) {
    ALL("Все"),
    PINNED("Закреплённые"),
    ACTIVE("В работе"),
    FILES("С файлами")
}

class HistoryActivity : Activity(), ChatEngine.Listener {
    private lateinit var list: LinearLayout
    private lateinit var filterRow: LinearLayout
    private lateinit var clearSearchBtn: ImageView
    private var cachedChats: List<Chat> = emptyList()
    private var filter = HistFilter.ALL
    private var query = ""
    private var exportText = ""
    private var firstRender = true

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Diag.crumb("History", "Открыт экран истории")
        Pal.load(this)
        styleWindow()
        build()
        reloadAndRender(animate = true)
    }

    override fun onResume() {
        super.onResume()
        UiWatchdog.onForeground()
        ChatEngine.addListener(this)
        reloadAndRender(animate = false)
    }

    override fun onPause() {
        UiWatchdog.onBackground()
        ChatEngine.removeListener(this)
        super.onPause()
    }

    @Suppress("DEPRECATION")
    override fun onBackPressed() {
        finishSmooth()
    }

    override fun onEngineStateChanged() {
        reloadAndRender(animate = false)
    }

    override fun onChatUpdated(chatId: String, structural: Boolean) {
        if (structural) reloadAndRender(animate = false)
    }

    private fun build() {
        val root = LinearLayout(this)
        root.orientation = LinearLayout.VERTICAL
        root.setBackgroundColor(Pal.bg)
        root.addView(topBar("История чатов", "←") { finishSmooth() }, LinearLayout.LayoutParams(MATCH, WRAP))

        // Поле поиска с векторной лупой и кнопкой очистки
        val searchBox = LinearLayout(this)
        searchBox.orientation = LinearLayout.HORIZONTAL
        searchBox.gravity = Gravity.CENTER_VERTICAL
        searchBox.background = roundedStroke(Pal.surface, Pal.border, dp(1), dp(20).toFloat())
        searchBox.setPadding(dp(12), dp(2), dp(6), dp(2))

        val searchIcon = ImageView(this)
        searchIcon.setImageDrawable(VectorIcon(IconId.SEARCH, Pal.sub, 1.9f))
        val sIcLp = LinearLayout.LayoutParams(dp(18), dp(18))
        sIcLp.rightMargin = dp(8)
        searchBox.addView(searchIcon, sIcLp)

        val search = EditText(this)
        search.hint = "Поиск по названиям, тексту и файлам…"
        search.setHintTextColor(Pal.sub)
        search.setTextColor(Pal.text)
        search.textSize = 14.5f
        search.setSingleLine(true)
        search.inputType = InputType.TYPE_CLASS_TEXT
        search.background = null
        search.setPadding(0, dp(9), 0, dp(9))
        search.setText(query)
        searchBox.addView(search, LinearLayout.LayoutParams(0, WRAP, 1f))

        clearSearchBtn = iconBtn(IconId.CLOSE, iconDp = 16, tint = Pal.sub, padH = 8, padV = 8, radiusDp = 14) {
            search.setText("")
        }
        clearSearchBtn.visibility = if (query.isNotEmpty()) View.VISIBLE else View.GONE
        searchBox.addView(clearSearchBtn, LinearLayout.LayoutParams(dp(34), dp(34)))

        search.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, st: Int, c: Int, a: Int) {}
            override fun onTextChanged(s: CharSequence?, st: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: Editable?) {
                query = s?.toString() ?: ""
                if (query.isNotEmpty()) Anim.popShow(clearSearchBtn) else Anim.popHide(clearSearchBtn)
                renderList(animate = false)
            }
        })
        val slp = LinearLayout.LayoutParams(MATCH, WRAP)
        slp.setMargins(dp(12), dp(6), dp(12), dp(2))
        root.addView(searchBox, slp)

        // Фильтры
        val fScroll = HorizontalScrollView(this)
        fScroll.isHorizontalScrollBarEnabled = false
        filterRow = LinearLayout(this)
        filterRow.orientation = LinearLayout.HORIZONTAL
        filterRow.setPadding(dp(12), dp(8), dp(12), dp(6))
        fScroll.addView(filterRow)
        root.addView(fScroll, LinearLayout.LayoutParams(MATCH, WRAP))

        val sv = ScrollView(this)
        sv.clipToPadding = false
        list = LinearLayout(this)
        list.orientation = LinearLayout.VERTICAL
        list.setPadding(dp(12), dp(2), dp(12), dp(22))
        sv.addView(list, ViewGroup.LayoutParams(MATCH, WRAP))
        root.addView(sv, LinearLayout.LayoutParams(MATCH, 0, 1f))

        val sep = View(this)
        sep.setBackgroundColor(Pal.border)
        sep.alpha = 0.65f
        root.addView(sep, LinearLayout.LayoutParams(MATCH, dp(1)))

        val foot = LinearLayout(this)
        foot.orientation = LinearLayout.HORIZONTAL
        foot.setBackgroundColor(Pal.bar)
        foot.gravity = Gravity.CENTER
        foot.setPadding(dp(6), dp(4), dp(6), dp(6))

        fun footAction(icon: IconId, text: String, tint: Int = Pal.text, onClick: () -> Unit): LinearLayout {
            val box = LinearLayout(this)
            box.orientation = LinearLayout.VERTICAL
            box.gravity = Gravity.CENTER
            box.setPadding(dp(6), dp(7), dp(6), dp(7))
            box.background = withRipple(rounded(0x00000000, dp(12).toFloat()))
            Anim.bindPress(box, scaleDown = 0.94f)
            box.setOnClickListener { onClick() }

            val iv = ImageView(this)
            iv.setImageDrawable(VectorIcon(icon, tint, 1.85f))
            box.addView(iv, LinearLayout.LayoutParams(dp(18), dp(18)))

            val tv = label(text, 11f, tint, false)
            tv.maxLines = 1
            tv.ellipsize = TextUtils.TruncateAt.END
            tv.setPadding(0, dp(3), 0, 0)
            box.addView(tv)
            return box
        }

        foot.addView(footAction(IconId.SAVE, "Экспорт .md") { exportAll() }, LinearLayout.LayoutParams(0, WRAP, 1f))
        foot.addView(footAction(IconId.COPY, "Бэкап JSON") { backupJson() }, LinearLayout.LayoutParams(0, WRAP, 1f))
        foot.addView(footAction(IconId.REFRESH, "Восстановить") { restoreJson() }, LinearLayout.LayoutParams(0, WRAP, 1f))
        foot.addView(footAction(IconId.TRASH, "Удалить все", Pal.err) { deleteAll() }, LinearLayout.LayoutParams(0, WRAP, 1f))
        root.addView(foot, LinearLayout.LayoutParams(MATCH, WRAP))

        setContentView(root)
    }

    private fun reloadAndRender(animate: Boolean) {
        val stored = Store.list(this).filter { it.msgs.isNotEmpty() }.toMutableList()
        val seenIds = stored.map { it.id }.toHashSet()
        for (t in ChatEngine.allTasks()) {
            if (!seenIds.contains(t.chatId)) {
                stored.add(0, t.chat)
            }
        }
        stored.sortWith(
            compareByDescending<Chat> { ChatEngine.isGenerating(it.id) }
                .thenByDescending { it.pinned }
                .thenByDescending { it.updated }
        )
        cachedChats = stored
        renderFilters()
        renderList(animate = animate && firstRender)
        firstRender = false
    }

    private fun countFor(f: HistFilter): Int = when (f) {
        HistFilter.ALL -> cachedChats.size
        HistFilter.PINNED -> cachedChats.count { it.pinned }
        HistFilter.ACTIVE -> cachedChats.count { ChatEngine.isGenerating(it.id) }
        HistFilter.FILES -> cachedChats.count { ch -> ch.msgs.any { it.atts.isNotEmpty() } }
    }

    private fun renderFilters() {
        filterRow.removeAllViews()
        for (f in HistFilter.values()) {
            val cnt = countFor(f)
            if (f != HistFilter.ALL && cnt == 0 && filter != f) continue
            val active = (filter == f)
            val txt = if (cnt > 0) "${f.label} · $cnt" else f.label
            val chip = label(txt, 12.5f, if (active) Pal.white else Pal.text, active)
            chip.setPadding(dp(13), dp(6), dp(13), dp(6))
            chip.background = withRipple(
                if (active) rounded(Pal.user, dp(16).toFloat())
                else roundedStroke(Pal.surface, Pal.border, dp(1), dp(16).toFloat())
            )
            Anim.bindPress(chip, scaleDown = 0.94f)
            chip.setOnClickListener {
                filter = f
                renderFilters()
                renderList(animate = false)
            }
            val lp = LinearLayout.LayoutParams(WRAP, WRAP)
            lp.rightMargin = dp(8)
            filterRow.addView(chip, lp)
        }
    }

    private fun matchesFilter(c: Chat): Boolean = when (filter) {
        HistFilter.ALL -> true
        HistFilter.PINNED -> c.pinned
        HistFilter.ACTIVE -> ChatEngine.isGenerating(c.id)
        HistFilter.FILES -> c.msgs.any { it.atts.isNotEmpty() }
    }

    private fun matchesQuery(c: Chat, q: String): Boolean {
        if (q.isEmpty()) return true
        if (c.title.contains(q, true)) return true
        for (m in c.msgs) {
            if (m.text.contains(q, true)) return true
            if (m.atts.any { it.name.contains(q, true) }) return true
        }
        return false
    }

    private fun snippetFor(c: Chat, q: String): String {
        if (q.isNotEmpty()) {
            for (m in c.msgs.asReversed()) {
                val idx = m.text.indexOf(q, ignoreCase = true)
                if (idx >= 0) {
                    val start = maxOf(0, idx - 25)
                    val prefix = if (start > 0) "…" else ""
                    return prefix + m.text.substring(start).replace("\n", " ").take(95)
                }
            }
        }
        val last = c.msgs.lastOrNull { it.text.isNotBlank() } ?: return ""
        val who = if (last.role == "user") "Вы: " else ""
        return who + last.text.replace("\n", " ").trim().take(95)
    }

    private fun dayStartMs(daysAgo: Int): Long {
        val cal = Calendar.getInstance()
        cal.set(Calendar.HOUR_OF_DAY, 0)
        cal.set(Calendar.MINUTE, 0)
        cal.set(Calendar.SECOND, 0)
        cal.set(Calendar.MILLISECOND, 0)
        if (daysAgo != 0) cal.add(Calendar.DAY_OF_YEAR, -daysAgo)
        return cal.timeInMillis
    }

    private fun sectionFor(c: Chat, todayStart: Long, yesterdayStart: Long, weekStart: Long): String = when {
        ChatEngine.isGenerating(c.id) -> "В работе сейчас"
        c.pinned -> "Закреплённые"
        c.updated >= todayStart -> "Сегодня"
        c.updated >= yesterdayStart -> "Вчера"
        c.updated >= weekStart -> "На этой неделе"
        else -> "Ранее"
    }

    private fun relativeTime(ts: Long, todayStart: Long, yesterdayStart: Long, yearStart: Long): String {
        if (ts <= 0L) return ""
        val diff = System.currentTimeMillis() - ts
        return when {
            diff in 0L..59_999L -> "только что"
            diff in 60_000L..3_599_999L -> "${diff / 60_000L} мин назад"
            ts >= todayStart -> SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(ts))
            ts >= yesterdayStart -> "Вчера, " + SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(ts))
            ts >= yearStart -> SimpleDateFormat("d MMM", Locale("ru")).format(Date(ts))
            else -> SimpleDateFormat("dd.MM.yy", Locale.getDefault()).format(Date(ts))
        }
    }

    private fun addSectionHeader(title: String, isFirst: Boolean) {
        val tv = label(title.uppercase(Locale("ru")), 11f, Pal.sub, true)
        tv.letterSpacing = 0.08f
        tv.setPadding(dp(4), if (isFirst) dp(4) else dp(14), dp(4), dp(4))
        list.addView(tv)
    }

    private fun renderList(animate: Boolean) {
        list.removeAllViews()
        val q = query.trim()
        val chats = cachedChats.filter { matchesFilter(it) && matchesQuery(it, q) }

        if (Store.unreadable > 0) {
            val w = label("Не удалось прочитать чатов: ${Store.unreadable}. Файлы на месте, но повреждены.", 12.5f, Pal.err, false)
            w.setPadding(dp(12), dp(9), dp(12), dp(9))
            w.background = roundedStroke(Pal.surface, Pal.err, dp(1), dp(12).toFloat())
            val wlp = LinearLayout.LayoutParams(MATCH, WRAP)
            wlp.bottomMargin = dp(8)
            list.addView(w, wlp)
        }

        if (cachedChats.isEmpty()) {
            val emptyBox = LinearLayout(this)
            emptyBox.orientation = LinearLayout.VERTICAL
            emptyBox.gravity = Gravity.CENTER_HORIZONTAL
            emptyBox.setPadding(dp(20), dp(48), dp(20), dp(20))

            val ic = ImageView(this)
            ic.setImageDrawable(VectorIcon(IconId.SPARK, Pal.sub))
            ic.setPadding(dp(12), dp(12), dp(12), dp(12))
            ic.background = roundedStroke(Pal.surface, Pal.border, dp(1), dp(24).toFloat())
            emptyBox.addView(ic, LinearLayout.LayoutParams(dp(48), dp(48)))

            val t1 = label("История пока пуста", 16f, Pal.text, true)
            t1.setPadding(0, dp(12), 0, dp(4))
            emptyBox.addView(t1)

            val t2 = label("Отправьте первое сообщение в чате, и диалог автоматически появится здесь.", 13.5f, Pal.sub, false)
            t2.gravity = Gravity.CENTER
            emptyBox.addView(t2)

            list.addView(emptyBox)
            return
        }
        if (chats.isEmpty()) {
            val t = label("По запросу «$q» ничего не найдено.", 14.5f, Pal.sub, false)
            t.gravity = Gravity.CENTER
            t.setPadding(dp(12), dp(36), dp(12), dp(12))
            list.addView(t)
            return
        }

        val curId = Store.curId(this)
        val todayStart = dayStartMs(0)
        val yesterdayStart = dayStartMs(1)
        val weekStart = dayStartMs(6)
        val yearCal = Calendar.getInstance().apply {
            set(Calendar.MONTH, Calendar.JANUARY)
            set(Calendar.DAY_OF_MONTH, 1)
            set(Calendar.HOUR_OF_DAY, 0)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }
        val yearStart = yearCal.timeInMillis

        var currentSection = ""
        var cardIndex = 0

        for (c in chats) {
            val sec = sectionFor(c, todayStart, yesterdayStart, weekStart)
            if (sec != currentSection) {
                addSectionHeader(sec, isFirst = currentSection.isEmpty())
                currentSection = sec
            }

            val activeTask = ChatEngine.taskOf(c.id)
            val isCurrent = (c.id == curId)

            val row = LinearLayout(this)
            row.orientation = LinearLayout.HORIZONTAL
            row.gravity = Gravity.CENTER_VERTICAL
            row.background = withRipple(
                when {
                    activeTask != null -> roundedStroke(Pal.surface, Pal.user, dp(1), dp(15).toFloat())
                    isCurrent -> roundedStroke(Pal.surface, Pal.user, dp(1), dp(15).toFloat())
                    else -> roundedStroke(Pal.surface, Pal.border, dp(1), dp(15).toFloat())
                }
            )
            Anim.bindPress(row, scaleDown = 0.98f, hapticOnDown = false)

            val left = LinearLayout(this)
            left.orientation = LinearLayout.VERTICAL
            left.setPadding(dp(14), dp(11), dp(6), dp(11))

            // Верхняя строка карточки: заголовок + время
            val headRow = LinearLayout(this)
            headRow.orientation = LinearLayout.HORIZONTAL
            headRow.gravity = Gravity.CENTER_VERTICAL

            if (c.pinned) {
                val pinIv = ImageView(this)
                pinIv.setImageDrawable(VectorIcon(IconId.PIN, Pal.user, 2.0f))
                val pLp = LinearLayout.LayoutParams(dp(14), dp(14))
                pLp.rightMargin = dp(5)
                headRow.addView(pinIv, pLp)
            }

            val prefix = if (c.devMode) "📦 " else ""
            val title = label(prefix + c.title, 15f, Pal.text, true)
            title.maxLines = 1
            title.ellipsize = TextUtils.TruncateAt.END
            headRow.addView(title, LinearLayout.LayoutParams(0, WRAP, 1f))

            val timeStr = relativeTime(c.updated, todayStart, yesterdayStart, yearStart)
            if (timeStr.isNotEmpty()) {
                val tvTime = label(timeStr, 11.5f, if (isCurrent) Pal.user else Pal.sub, isCurrent)
                tvTime.setPadding(dp(8), 0, 0, 0)
                headRow.addView(tvTime)
            }
            left.addView(headRow, LinearLayout.LayoutParams(MATCH, WRAP))

            // Вторая строка: статус генерации или сниппет
            if (activeTask != null) {
                val actRow = LinearLayout(this)
                actRow.orientation = LinearLayout.HORIZONTAL
                actRow.gravity = Gravity.CENTER_VERTICAL
                actRow.setPadding(0, dp(4), 0, 0)

                val dots = PulseDotsView(this, Pal.user)
                val dLp = LinearLayout.LayoutParams(dp(24), dp(13))
                dLp.rightMargin = dp(6)
                actRow.addView(dots, dLp)

                val badge = label("${activeTask.status} (${activeTask.elapsedSec()} с)", 12f, Pal.user, true)
                badge.maxLines = 1
                badge.ellipsize = TextUtils.TruncateAt.END
                actRow.addView(badge, LinearLayout.LayoutParams(0, WRAP, 1f))
                left.addView(actRow, LinearLayout.LayoutParams(MATCH, WRAP))
            } else {
                val snip = snippetFor(c, q)
                if (snip.isNotEmpty()) {
                    val snView = label(snip, 12.5f, Pal.sub, false)
                    snView.maxLines = 1
                    snView.ellipsize = TextUtils.TruncateAt.END
                    snView.setPadding(0, dp(3), 0, 0)
                    left.addView(snView)
                }
            }

            // Нижняя строка метаданных
            val files = c.msgs.sumOf { it.atts.size }
            val metaParts = mutableListOf("${c.msgs.size} сообщ.")
            if (files > 0) metaParts.add("📎 $files")
            val tokTotal = c.totalInTok + c.totalOutTok
            if (tokTotal > 0) metaParts.add("${Files.formatTokens(tokTotal)} тк")
            if (isCurrent) metaParts.add("открыт")
            val meta = label(metaParts.joinToString(" · "), 11.5f, Pal.sub, false)
            meta.setPadding(0, dp(4), 0, 0)
            left.addView(meta)

            row.setOnClickListener {
                Anim.haptic(row, false)
                Store.setCur(this, c.id)
                finishSmooth()
            }
            row.setOnLongClickListener {
                Anim.haptic(row, true)
                showChatActions(c)
                true
            }
            row.addView(left, LinearLayout.LayoutParams(0, WRAP, 1f))

            val menuBtn = iconBtn(IconId.MORE, iconDp = 19, tint = Pal.sub, padH = 10, padV = 12, radiusDp = 12) {
                showChatActions(c)
            }
            row.addView(menuBtn, LinearLayout.LayoutParams(dp(40), dp(44)))

            val lp = LinearLayout.LayoutParams(MATCH, WRAP)
            lp.topMargin = dp(7)
            list.addView(row, lp)

            if (animate && cardIndex < 8) {
                Anim.fadeSlideIn(row, dyDp = 10, durationMs = 200L, delayMs = cardIndex * 28L)
            }
            cardIndex++
        }
    }

    private fun showChatActions(c: Chat) {
        val generating = ChatEngine.isGenerating(c.id)
        val items = mutableListOf(
            SheetItem(
                title = if (c.pinned) "Открепить чат" else "Закрепить сверху",
                icon = IconId.PIN,
                checked = c.pinned
            ) {
                val target = ChatEngine.activeChat(c.id) ?: Store.load(this, c.id) ?: c
                target.pinned = !target.pinned
                Store.save(this, target)
                reloadAndRender(animate = false)
            },
            SheetItem("Переименовать", icon = IconId.EDIT) { renameDialog(c) },
            SheetItem("Сохранить чат (.md)", icon = IconId.SAVE) {
                exportText = Files.chatText(c)
                val i = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
                    addCategory(Intent.CATEGORY_OPENABLE)
                    type = "text/markdown"
                    putExtra(Intent.EXTRA_TITLE, Files.safeName(c.title) + ".md")
                }
                try {
                    startActivityForResult(i, RQ_EXPORT)
                } catch (_: Exception) {
                    Toast.makeText(this, "Не найдено приложение для сохранения файлов", Toast.LENGTH_LONG).show()
                }
            },
            SheetItem("Копировать текст чата", icon = IconId.COPY) { ExportHelper.copy(this, Files.chatText(c)) }
        )
        if (generating) {
            items.add(SheetItem("Остановить генерацию", icon = IconId.STOP, destructive = true) {
                ChatEngine.stop(this, c.id)
                reloadAndRender(animate = false)
            })
        }
        items.add(SheetItem("Удалить чат", icon = IconId.TRASH, destructive = true) { confirmDelete(c) })
        showActionSheet(
            title = c.title,
            subtitle = "${c.msgs.size} сообщ.",
            items = items
        )
    }

    private fun renameDialog(c: Chat) {
        val e = EditText(this)
        e.setText(c.title)
        e.setTextColor(Pal.text)
        e.setHintTextColor(Pal.sub)
        e.setSingleLine(true)
        e.setSelection(e.text.length)
        val fr = FrameLayout(this)
        fr.setPadding(dp(20), dp(8), dp(20), dp(0))
        fr.addView(e)
        dlg()
            .setTitle("Название чата")
            .setView(fr)
            .setPositiveButton("Сохранить") { _, _ ->
                val t = e.text.toString().trim()
                if (t.isNotEmpty()) {
                    val target = ChatEngine.activeChat(c.id) ?: Store.load(this, c.id) ?: c
                    target.title = t
                    Store.save(this, target)
                    reloadAndRender(animate = false)
                }
            }
            .setNegativeButton("Отмена", null)
            .show()
    }

    private fun confirmDelete(c: Chat) {
        val warn = if (ChatEngine.isGenerating(c.id)) {
            "В чате «${c.title}» сейчас идёт генерация. Остановить её и удалить чат?"
        } else {
            "Удалить чат «${c.title}»?"
        }
        dlg()
            .setMessage(warn)
            .setPositiveButton("Удалить") { _, _ ->
                ChatEngine.stop(this, c.id)
                ChatEngine.clearNote(c.id)
                Store.delete(this, c.id)
                if (Store.curId(this) == c.id) Store.setCur(this, "")
                reloadAndRender(animate = false)
            }
            .setNegativeButton("Отмена", null)
            .show()
    }

    private fun exportAll() {
        val all = Store.list(this).filter { it.msgs.isNotEmpty() }
        if (all.isEmpty()) {
            Toast.makeText(this, "Нет чатов для сохранения", Toast.LENGTH_SHORT).show()
            return
        }
        exportText = all.joinToString("\n\n---\n\n") { Files.chatText(it).trimEnd() } + "\n"
        val i = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "text/markdown"
            putExtra(Intent.EXTRA_TITLE, "claudechat-all.md")
        }
        try {
            startActivityForResult(i, RQ_EXPORT)
        } catch (_: Exception) {
            Toast.makeText(this, "Не найдено приложение для сохранения файлов", Toast.LENGTH_LONG).show()
        }
    }

    private fun backupJson() {
        val i = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "application/json"
            putExtra(Intent.EXTRA_TITLE, "claudechat-backup.json")
        }
        try {
            startActivityForResult(i, RQ_BACKUP)
        } catch (_: Exception) {
            Toast.makeText(this, "Не найдено приложение для сохранения файлов", Toast.LENGTH_LONG).show()
        }
    }

    private fun restoreJson() {
        val i = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "*/*"
        }
        try {
            startActivityForResult(i, RQ_RESTORE)
        } catch (_: Exception) {
            Toast.makeText(this, "Не найдено приложение для выбора файлов", Toast.LENGTH_LONG).show()
        }
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == RQ_BACKUP || requestCode == RQ_RESTORE) {
            val u = data?.data
            if (resultCode != RESULT_OK || u == null) return
            try {
                if (requestCode == RQ_BACKUP) {
                    contentResolver.openOutputStream(u)?.use { it.write(Store.exportJson(this).toByteArray(Charsets.UTF_8)) }
                    Toast.makeText(this, "Копия сохранена", Toast.LENGTH_SHORT).show()
                } else {
                    val t = contentResolver.openInputStream(u)?.use { String(it.readBytes(), Charsets.UTF_8) } ?: ""
                    val n = Store.importJson(this, t)
                    Toast.makeText(this, "Восстановлено чатов: $n", Toast.LENGTH_LONG).show()
                    reloadAndRender(animate = false)
                }
            } catch (_: Exception) {
                Toast.makeText(this, "Не удалось обработать файл", Toast.LENGTH_LONG).show()
            }
            return
        }
        if (requestCode == RQ_EXPORT) {
            val u = data?.data
            if (resultCode == RESULT_OK && u != null) {
                try {
                    contentResolver.openOutputStream(u)?.use { it.write(exportText.toByteArray(Charsets.UTF_8)) }
                    Toast.makeText(this, "Сохранено", Toast.LENGTH_SHORT).show()
                } catch (_: Exception) {
                    Toast.makeText(this, "Не удалось сохранить файл", Toast.LENGTH_LONG).show()
                }
            }
            exportText = ""
        }
    }

    private fun deleteAll() {
        val all = Store.list(this)
        if (all.isEmpty()) return
        dlg()
            .setMessage("Удалить все чаты (${all.size}) вместе с вложениями? Активные генерации будут остановлены.")
            .setPositiveButton("Удалить всё") { _, _ ->
                ChatEngine.stopAll(this)
                for (c in all) {
                    ChatEngine.clearNote(c.id)
                    Store.delete(this, c.id)
                }
                Store.setCur(this, "")
                reloadAndRender(animate = false)
            }
            .setNegativeButton("Отмена", null)
            .show()
    }
}
