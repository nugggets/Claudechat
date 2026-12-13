package com.nugggets.claudechat

import android.annotation.SuppressLint
import android.app.Dialog
import android.content.Context
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.text.Editable
import android.text.InputType
import android.text.TextUtils
import android.text.TextWatcher
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.view.WindowManager
import android.view.animation.AccelerateInterpolator
import android.view.animation.DecelerateInterpolator
import android.widget.ArrayAdapter
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.ScrollView
import android.widget.TextView

data class SheetItem(
    val title: String,
    val subtitle: String = "",
    val icon: IconId? = null,
    val badge: String = "",
    val checked: Boolean = false,
    val destructive: Boolean = false,
    val enabled: Boolean = true,
    val onClick: () -> Unit
)

data class SheetFooterBtn(
    val label: String,
    val filled: Boolean = false,
    val destructive: Boolean = false,
    val onClick: () -> Unit
)

/**
 * Нативная анимированная нижняя шторка без сторонних библиотек:
 * плавный выезд снизу, затемнение фона, перетаскивание вниз для закрытия, единая палитра.
 */
class SmoothBottomSheet(
    context: Context,
    private val content: View
) : Dialog(context, android.R.style.Theme_Translucent_NoTitleBar) {

    private val decel = DecelerateInterpolator(1.8f)
    private val accel = AccelerateInterpolator(1.4f)
    private lateinit var scrim: View
    private lateinit var sheetWrap: LinearLayout
    private var dismissing = false

    @SuppressLint("ClickableViewAccessibility")
    override fun show() {
        requestWindowFeature(Window.FEATURE_NO_TITLE)
        val root = FrameLayout(context)
        root.layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)

        scrim = View(context)
        scrim.setBackgroundColor(0x8A000000.toInt())
        scrim.alpha = 0f
        scrim.setOnClickListener { dismissSmooth() }
        root.addView(scrim, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))

        sheetWrap = LinearLayout(context)
        sheetWrap.orientation = LinearLayout.VERTICAL
        val r = context.dp(22).toFloat()
        sheetWrap.background = GradientDrawable().apply {
            setColor(Pal.surface)
            setStroke(context.dp(1), Pal.border)
            cornerRadii = floatArrayOf(r, r, r, r, 0f, 0f, 0f, 0f)
        }
        sheetWrap.elevation = context.dp(12).toFloat()
        sheetWrap.isClickable = true

        // Верхняя зона с пилюлей для свайпа вниз
        val handleArea = FrameLayout(context)
        handleArea.setPadding(0, context.dp(10), 0, context.dp(8))
        val pill = View(context)
        pill.background = rounded(Pal.border, context.dp(2).toFloat())
        handleArea.addView(pill, FrameLayout.LayoutParams(context.dp(40), context.dp(4), Gravity.CENTER))

        var startRawY = 0f
        var dragging = false
        handleArea.setOnTouchListener { _, ev ->
            when (ev.action) {
                MotionEvent.ACTION_DOWN -> {
                    startRawY = ev.rawY
                    dragging = true
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    if (dragging) {
                        val dy = (ev.rawY - startRawY).coerceAtLeast(0f)
                        sheetWrap.translationY = dy
                        val frac = (1f - dy / context.dp(260).toFloat()).coerceIn(0.25f, 1f)
                        scrim.alpha = frac
                    }
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    if (dragging) {
                        dragging = false
                        val dy = ev.rawY - startRawY
                        if (dy > context.dp(72)) {
                            dismissSmooth()
                        } else {
                            sheetWrap.animate().translationY(0f).setDuration(180L).setInterpolator(decel).start()
                            scrim.animate().alpha(1f).setDuration(180L).start()
                        }
                    }
                    true
                }
                else -> false
            }
        }

        sheetWrap.addView(handleArea, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        sheetWrap.addView(content, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        val slp = FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
            Gravity.BOTTOM
        )
        root.addView(sheetWrap, slp)

        setContentView(root)
        window?.apply {
            setBackgroundDrawable(ColorDrawable(0x00000000))
            setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
            setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        }
        setCancelable(true)
        super.show()

        if (Anim.enabled) {
            sheetWrap.visibility = View.INVISIBLE
            sheetWrap.post {
                val h = maxOf(sheetWrap.height, context.dp(240)).toFloat()
                sheetWrap.translationY = h
                sheetWrap.visibility = View.VISIBLE
                scrim.animate().alpha(1f).setDuration(210L).start()
                sheetWrap.animate()
                    .translationY(0f)
                    .setDuration(240L)
                    .setInterpolator(decel)
                    .start()
            }
        } else {
            scrim.alpha = 1f
            sheetWrap.translationY = 0f
        }
    }

    fun dismissSmooth(afterDismiss: (() -> Unit)? = null) {
        if (dismissing) return
        dismissing = true
        if (!Anim.enabled || !::sheetWrap.isInitialized) {
            try { super.dismiss() } catch (_: Exception) {}
            afterDismiss?.invoke()
            return
        }
        val h = maxOf(sheetWrap.height, context.dp(240)).toFloat()
        scrim.animate().alpha(0f).setDuration(170L).start()
        sheetWrap.animate()
            .translationY(h)
            .setDuration(185L)
            .setInterpolator(accel)
            .withEndAction {
                try { super.dismiss() } catch (_: Exception) {}
                afterDismiss?.invoke()
            }
            .start()
    }

    @Deprecated("Deprecated in Java")
    @Suppress("DEPRECATION")
    override fun onBackPressed() {
        dismissSmooth()
    }
}

/** Показывает удобную нижнюю шторку действий с векторными иконками, бейджами и подзаголовками. */
fun Context.showActionSheet(
    title: String,
    subtitle: String = "",
    items: List<SheetItem>,
    footerButtons: List<SheetFooterBtn> = emptyList()
) {
    val body = LinearLayout(this)
    body.orientation = LinearLayout.VERTICAL
    body.setPadding(dp(14), dp(2), dp(14), dp(14))

    var sheetRef: SmoothBottomSheet? = null

    if (title.isNotEmpty() || subtitle.isNotEmpty()) {
        val headCol = LinearLayout(this)
        headCol.orientation = LinearLayout.VERTICAL
        headCol.setPadding(dp(6), dp(2), dp(6), dp(10))
        if (title.isNotEmpty()) {
            val tvT = label(title, 16.5f, Pal.text, true)
            tvT.maxLines = 1
            tvT.ellipsize = TextUtils.TruncateAt.END
            headCol.addView(tvT)
        }
        if (subtitle.isNotEmpty()) {
            val tvS = label(subtitle, 12.5f, Pal.sub, false)
            tvS.maxLines = 2
            tvS.ellipsize = TextUtils.TruncateAt.END
            tvS.setPadding(0, dp(2), 0, 0)
            headCol.addView(tvS)
        }
        body.addView(headCol)
    }

    val listCol = LinearLayout(this)
    listCol.orientation = LinearLayout.VERTICAL

    for ((idx, item) in items.withIndex()) {
        val row = LinearLayout(this)
        row.orientation = LinearLayout.HORIZONTAL
        row.gravity = Gravity.CENTER_VERTICAL
        row.setPadding(dp(10), dp(10), dp(10), dp(10))
        row.background = withRipple(
            if (item.checked) roundedStroke(Pal.accentSoft, Pal.user, dp(1), dp(14).toFloat())
            else rounded(0x00000000, dp(14).toFloat())
        )
        row.alpha = if (item.enabled) 1f else 0.45f

        val iconTint = when {
            item.destructive -> Pal.err
            item.checked -> Pal.user
            else -> Pal.text
        }
        val iconBg = when {
            item.destructive -> 0x22FF6B6B
            item.checked -> Pal.accentSoft
            else -> Pal.bg
        }

        if (item.icon != null) {
            val iv = ImageView(this)
            iv.setImageDrawable(VectorIcon(item.icon, iconTint, 1.9f))
            iv.scaleType = ImageView.ScaleType.FIT_CENTER
            iv.setPadding(dp(8), dp(8), dp(8), dp(8))
            iv.background = rounded(iconBg, dp(11).toFloat())
            val ilp = LinearLayout.LayoutParams(dp(36), dp(36))
            ilp.rightMargin = dp(12)
            row.addView(iv, ilp)
        }

        val txtCol = LinearLayout(this)
        txtCol.orientation = LinearLayout.VERTICAL
        val titleColor = when {
            item.destructive -> Pal.err
            item.checked -> Pal.user
            else -> Pal.text
        }
        val tvTitle = label(item.title, 14.5f, titleColor, item.checked || item.destructive)
        tvTitle.maxLines = 1
        tvTitle.ellipsize = TextUtils.TruncateAt.END
        txtCol.addView(tvTitle)
        if (item.subtitle.isNotEmpty()) {
            val tvSub = label(item.subtitle, 12f, Pal.sub, false)
            tvSub.maxLines = 1
            tvSub.ellipsize = TextUtils.TruncateAt.END
            tvSub.setPadding(0, dp(2), 0, 0)
            txtCol.addView(tvSub)
        }
        row.addView(txtCol, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))

        if (item.badge.isNotEmpty()) {
            val b = label(item.badge, 11.5f, if (item.checked) Pal.user else Pal.sub, true)
            b.setPadding(dp(8), dp(4), dp(8), dp(4))
            b.background = roundedStroke(Pal.bg, if (item.checked) Pal.user else Pal.border, dp(1), dp(9).toFloat())
            val blp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            blp.leftMargin = dp(8)
            row.addView(b, blp)
        } else if (item.checked) {
            val ck = ImageView(this)
            ck.setImageDrawable(VectorIcon(IconId.CHECK, Pal.user, 2.3f))
            val clp = LinearLayout.LayoutParams(dp(18), dp(18))
            clp.leftMargin = dp(8)
            row.addView(ck, clp)
        }

        if (item.enabled) {
            Anim.bindPress(row, scaleDown = 0.97f)
            row.setOnClickListener {
                sheetRef?.dismissSmooth { item.onClick() }
            }
        }
        val rlp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        if (idx > 0) rlp.topMargin = dp(3)
        listCol.addView(row, rlp)
    }

    val maxListH = (resources.displayMetrics.heightPixels * 0.62f).toInt()
    val sv = ScrollView(this)
    sv.addView(listCol, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
    val svLp = if (items.size > 7) {
        LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, maxListH)
    } else {
        LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
    }
    body.addView(sv, svLp)

    if (footerButtons.isNotEmpty()) {
        val sep = View(this)
        sep.setBackgroundColor(Pal.border)
        sep.alpha = 0.55f
        val slp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(1))
        slp.topMargin = dp(10)
        slp.bottomMargin = dp(10)
        body.addView(sep, slp)

        val fRow = LinearLayout(this)
        fRow.orientation = LinearLayout.HORIZONTAL
        for ((i, fb) in footerButtons.withIndex()) {
            val txtCol = when {
                fb.filled -> Pal.white
                fb.destructive -> Pal.err
                else -> Pal.text
            }
            val btn = label(fb.label, 13.5f, txtCol, true)
            btn.gravity = Gravity.CENTER
            btn.setPadding(dp(10), dp(10), dp(10), dp(10))
            btn.background = withRipple(
                if (fb.filled) rounded(Pal.user, dp(12).toFloat())
                else roundedStroke(Pal.bg, if (fb.destructive) Pal.err else Pal.border, dp(1), dp(12).toFloat())
            )
            Anim.bindPress(btn, scaleDown = 0.95f)
            btn.setOnClickListener {
                sheetRef?.dismissSmooth { fb.onClick() }
            }
            val blp = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            if (i > 0) blp.leftMargin = dp(8)
            fRow.addView(btn, blp)
        }
        body.addView(fRow, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
    }

    val sheet = SmoothBottomSheet(this, body)
    sheetRef = sheet
    sheet.show()
}

/** Нижняя шторка выбора модели/элемента с мгновенным поиском и опциональной кнопкой действия в шапке. */
fun Context.showSearchSheet(
    title: String,
    items: List<String>,
    selected: String = "",
    extraBtnLabel: String? = null,
    onExtraBtn: (() -> Unit)? = null,
    onPick: (String) -> Unit
) {
    val body = LinearLayout(this)
    body.orientation = LinearLayout.VERTICAL
    body.setPadding(dp(14), dp(2), dp(14), dp(14))

    var sheetRef: SmoothBottomSheet? = null

    val headRow = LinearLayout(this)
    headRow.orientation = LinearLayout.HORIZONTAL
    headRow.gravity = Gravity.CENTER_VERTICAL
    headRow.setPadding(dp(4), dp(0), dp(2), dp(10))

    val tvTitle = label(title, 16.5f, Pal.text, true)
    tvTitle.maxLines = 1
    tvTitle.ellipsize = TextUtils.TruncateAt.END
    headRow.addView(tvTitle, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))

    if (extraBtnLabel != null && onExtraBtn != null) {
        val exBtn = label(extraBtnLabel, 12.5f, Pal.user, true)
        exBtn.setPadding(dp(10), dp(6), dp(10), dp(6))
        exBtn.background = withRipple(roundedStroke(Pal.accentSoft, Pal.user, dp(1), dp(11).toFloat()))
        Anim.bindPress(exBtn, scaleDown = 0.94f)
        exBtn.setOnClickListener {
            sheetRef?.dismissSmooth { onExtraBtn() }
        }
        val elp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        elp.leftMargin = dp(8)
        headRow.addView(exBtn, elp)
    }
    body.addView(headRow, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

    val filtered = ArrayList<String>(items)
    val ctx = this
    val adapter = object : ArrayAdapter<String>(ctx, android.R.layout.simple_list_item_1, filtered) {
        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
            val tv = (convertView as? TextView) ?: TextView(ctx).apply {
                textSize = 14f
                setPadding(ctx.dp(12), ctx.dp(12), ctx.dp(12), ctx.dp(12))
                maxLines = 2
                ellipsize = TextUtils.TruncateAt.MIDDLE
            }
            val id = getItem(position) ?: ""
            val isSel = selected.isNotEmpty() && id == selected
            tv.text = if (isSel) "✓  $id" else id
            tv.setTextColor(if (isSel) Pal.user else Pal.text)
            tv.setTypeface(null, if (isSel) Typeface.BOLD else Typeface.NORMAL)
            return tv
        }
    }

    if (items.size >= 6) {
        val sBox = LinearLayout(this)
        sBox.orientation = LinearLayout.HORIZONTAL
        sBox.gravity = Gravity.CENTER_VERTICAL
        sBox.background = roundedStroke(Pal.bg, Pal.border, dp(1), dp(14).toFloat())
        sBox.setPadding(dp(10), dp(2), dp(6), dp(2))

        val sIc = ImageView(this)
        sIc.setImageDrawable(VectorIcon(IconId.SEARCH, Pal.sub, 1.9f))
        val sIcLp = LinearLayout.LayoutParams(dp(17), dp(17))
        sIcLp.rightMargin = dp(8)
        sBox.addView(sIc, sIcLp)

        val search = EditText(this)
        search.hint = "Поиск модели (${items.size})…"
        search.setHintTextColor(Pal.sub)
        search.setTextColor(Pal.text)
        search.textSize = 14f
        search.setSingleLine(true)
        search.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        search.background = null
        search.setPadding(0, dp(8), 0, dp(8))
        sBox.addView(search, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))

        val clearBtn = iconBtn(IconId.CLOSE, iconDp = 15, tint = Pal.sub, padH = 7, padV = 7, radiusDp = 12) {
            search.setText("")
        }
        clearBtn.visibility = View.GONE
        sBox.addView(clearBtn, LinearLayout.LayoutParams(dp(30), dp(30)))

        search.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, st: Int, c: Int, a: Int) {}
            override fun onTextChanged(s: CharSequence?, st: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: Editable?) {
                val q = (s?.toString() ?: "").trim()
                clearBtn.visibility = if (q.isNotEmpty()) View.VISIBLE else View.GONE
                filtered.clear()
                if (q.isEmpty()) {
                    filtered.addAll(items)
                } else {
                    val terms = q.split(' ').filter { it.isNotBlank() }
                    for (it in items) {
                        if (terms.all { t -> it.contains(t, ignoreCase = true) }) filtered.add(it)
                    }
                }
                adapter.notifyDataSetChanged()
            }
        })

        val slp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        slp.bottomMargin = dp(8)
        body.addView(sBox, slp)
    }

    val lv = ListView(this)
    lv.adapter = adapter
    lv.divider = ColorDrawable(Pal.border)
    lv.dividerHeight = dp(1)
    val maxListH = (resources.displayMetrics.heightPixels * 0.50f).toInt()
    val listLp = LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT,
        if (items.size > 8) maxListH else ViewGroup.LayoutParams.WRAP_CONTENT
    )
    body.addView(lv, listLp)

    lv.setOnItemClickListener { _, view, pos, _ ->
        Anim.haptic(view, false)
        val picked = filtered.getOrNull(pos) ?: return@setOnItemClickListener
        sheetRef?.dismissSmooth { onPick(picked) }
    }

    val sheet = SmoothBottomSheet(this, body)
    sheetRef = sheet
    sheet.show()
}
