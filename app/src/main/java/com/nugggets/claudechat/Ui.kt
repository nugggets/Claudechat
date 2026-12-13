package com.nugggets.claudechat

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.os.Build
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.WindowInsetsController
import android.widget.LinearLayout
import android.widget.TextView

/** 4 проработанные темы интерфейса: тёплая тёмная, AMOLED, светлый пергамент, графит. */
enum class AppTheme(
    val id: String,
    val title: String,
    val isDark: Boolean,
    val bg: Int,
    val surface: Int,
    val userBubble: Int,
    val accent: Int,
    val accentSoft: Int,
    val text: Int,
    val sub: Int,
    val code: Int,
    val codeHead: Int,
    val thinkBg: Int,
    val tableHead: Int,
    val border: Int,
    val link: Int,
    val err: Int,
    val ok: Int
) {
    WARM_DARK(
        id = "warm_dark",
        title = "Тёплая тёмная",
        isDark = true,
        bg = 0xFF1F1E1C.toInt(),
        surface = 0xFF2B2A27.toInt(),
        userBubble = 0xFF393733.toInt(),
        accent = 0xFFD97757.toInt(),
        accentSoft = 0x2BD97757,
        text = 0xFFF3F1EA.toInt(),
        sub = 0xFFA6A298.toInt(),
        code = 0xFF161513.toInt(),
        codeHead = 0xFF262522.toInt(),
        thinkBg = 0xFF262521.toInt(),
        tableHead = 0xFF2F2E2A.toInt(),
        border = 0xFF3D3B36.toInt(),
        link = 0xFFE89172.toInt(),
        err = 0xFFFF8A80.toInt(),
        ok = 0xFF81C784.toInt()
    ),
    AMOLED(
        id = "amoled",
        title = "AMOLED Чёрная",
        isDark = true,
        bg = 0xFF000000.toInt(),
        surface = 0xFF131312.toInt(),
        userBubble = 0xFF201F1D.toInt(),
        accent = 0xFFE07D5C.toInt(),
        accentSoft = 0x2EE07D5C,
        text = 0xFFF5F3EC.toInt(),
        sub = 0xFF9C988E.toInt(),
        code = 0xFF0B0B0A.toInt(),
        codeHead = 0xFF1A1918.toInt(),
        thinkBg = 0xFF141412.toInt(),
        tableHead = 0xFF1D1C1A.toInt(),
        border = 0xFF2A2926.toInt(),
        link = 0xFFF0997B.toInt(),
        err = 0xFFFF8A80.toInt(),
        ok = 0xFF81C784.toInt()
    ),
    WARM_LIGHT(
        id = "warm_light",
        title = "Тёплая светлая",
        isDark = false,
        bg = 0xFFFAF8F3.toInt(),
        surface = 0xFFFFFFFF.toInt(),
        userBubble = 0xFFEEEBE2.toInt(),
        accent = 0xFFC96544.toInt(),
        accentSoft = 0x22C96544,
        text = 0xFF171614.toInt(),
        sub = 0xFF6F6C65.toInt(),
        code = 0xFFF2EFE6.toInt(),
        codeHead = 0xFFE7E3D7.toInt(),
        thinkBg = 0xFFF4F1E8.toInt(),
        tableHead = 0xFFEAE6DA.toInt(),
        border = 0xFFDFDACB.toInt(),
        link = 0xFFB85230.toInt(),
        err = 0xFFB3261E.toInt(),
        ok = 0xFF2E7D32.toInt()
    ),
    GRAPHITE(
        id = "graphite",
        title = "Графит Индиго",
        isDark = true,
        bg = 0xFF11141B.toInt(),
        surface = 0xFF1A1F2B.toInt(),
        userBubble = 0xFF252D3E.toInt(),
        accent = 0xFF6C8CFF.toInt(),
        accentSoft = 0x2B6C8CFF,
        text = 0xFFEDF1FA.toInt(),
        sub = 0xFF94A1B8.toInt(),
        code = 0xFF0C0E14.toInt(),
        codeHead = 0xFF1A202E.toInt(),
        thinkBg = 0xFF171C27.toInt(),
        tableHead = 0xFF202738.toInt(),
        border = 0xFF2B3447.toInt(),
        link = 0xFF8EA8FF.toInt(),
        err = 0xFFFF8A80.toInt(),
        ok = 0xFF6DD58C.toInt()
    );

    companion object {
        fun fromId(id: String?): AppTheme =
            values().firstOrNull { it.id.equals(id, true) } ?: WARM_DARK
    }
}

object Pal {
    var theme: AppTheme = AppTheme.WARM_DARK
    val dark: Boolean get() = theme.isDark

    val bg: Int get() = theme.bg
    val bar: Int get() = theme.bg
    val bot: Int get() = theme.bg
    val surface: Int get() = theme.surface
    val user: Int get() = theme.accent
    val accentSoft: Int get() = theme.accentSoft
    val userBubble: Int get() = theme.userBubble
    val userText: Int get() = theme.text
    val text: Int get() = theme.text
    val sub: Int get() = theme.sub
    val code: Int get() = theme.code
    val codeHead: Int get() = theme.codeHead
    val thinkBg: Int get() = theme.thinkBg
    val tableHead: Int get() = theme.tableHead
    val border: Int get() = theme.border
    val link: Int get() = theme.link
    val ripple: Int get() = if (dark) 0x2EFFFFFF else 0x1F000000
    val field: Int get() = theme.surface
    val err: Int get() = theme.err
    val ok: Int get() = theme.ok
    val white: Int = 0xFFFFFFFF.toInt()

    fun load(c: Context) {
        theme = AppTheme.fromId(Store.themeId(c))
        Anim.load(c)
    }
}

fun Context.dp(v: Int): Int = (v * resources.displayMetrics.density + 0.5f).toInt()

fun rounded(color: Int, radius: Float): GradientDrawable {
    val g = GradientDrawable()
    g.setColor(color)
    g.cornerRadius = radius
    return g
}

fun roundedStroke(fillColor: Int, strokeColor: Int, strokePx: Int, radius: Float): GradientDrawable {
    val g = GradientDrawable()
    g.setColor(fillColor)
    g.setStroke(strokePx, strokeColor)
    g.cornerRadius = radius
    return g
}

fun roundedTop(color: Int, radius: Float): GradientDrawable {
    val g = GradientDrawable()
    g.setColor(color)
    g.cornerRadii = floatArrayOf(radius, radius, radius, radius, 0f, 0f, 0f, 0f)
    return g
}

fun roundedAsym(
    fillColor: Int,
    strokeColor: Int,
    strokePx: Int,
    tl: Float,
    tr: Float,
    br: Float,
    bl: Float
): GradientDrawable {
    val g = GradientDrawable()
    g.setColor(fillColor)
    if (strokePx > 0) g.setStroke(strokePx, strokeColor)
    g.cornerRadii = floatArrayOf(tl, tl, tr, tr, br, br, bl, bl)
    return g
}

/** Добавляет нативный ripple-эффект нажатия поверх любого фона с отдельной маской. */
fun withRipple(content: Drawable? = null, rippleColor: Int = Pal.ripple): Drawable {
    val mask = content?.constantState?.newDrawable()?.mutate() ?: ColorDrawable(0xFFFFFFFF.toInt())
    return RippleDrawable(ColorStateList.valueOf(rippleColor), content, mask)
}

/** Закрывает Activity с плавной анимацией возврата. */
fun Activity.finishSmooth() {
    finish()
    Anim.closeTransition(this)
}

/** Диалог с темой, строго соответствующей текущей тёмной/светлой палитре приложения. */
fun Context.dlg(): AlertDialog.Builder {
    val t = if (Pal.dark) {
        android.R.style.Theme_Material_Dialog_Alert
    } else {
        android.R.style.Theme_Material_Light_Dialog_Alert
    }
    return AlertDialog.Builder(this, t)
}

/** Открывает нижнюю шторку выбора с мгновенным поиском (удобно для OpenRouter и больших списков). */
fun Context.showSearchablePicker(
    title: String,
    items: List<String>,
    selected: String = "",
    extraBtnLabel: String? = null,
    onExtraBtn: (() -> Unit)? = null,
    onPick: (String) -> Unit
) = showSearchSheet(title, items, selected, extraBtnLabel, onExtraBtn, onPick)

@Suppress("DEPRECATION")
fun Activity.styleWindow() {
    try {
        window.setBackgroundDrawable(ColorDrawable(Pal.bg))
        window.statusBarColor = Pal.bg
        window.navigationBarColor = Pal.bg
        if (Build.VERSION.SDK_INT >= 30) {
            val ctrl = window.insetsController
            if (ctrl != null) {
                val mask = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or
                    WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
                ctrl.setSystemBarsAppearance(if (Pal.dark) 0 else mask, mask)
            }
        } else {
            val light = View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR or View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
            val f = window.decorView.systemUiVisibility
            window.decorView.systemUiVisibility = if (Pal.dark) (f and light.inv()) else (f or light)
        }
    } catch (e: Exception) {
        Diag.logErr("styleWindow", e)
    }
}

fun Context.label(text: String, sizeSp: Float, color: Int, bold: Boolean): TextView {
    val t = TextView(this)
    t.text = text
    t.textSize = sizeSp
    t.setTextColor(color)
    if (bold) t.setTypeface(t.typeface, Typeface.BOLD)
    return t
}

/** Верхняя панель с векторной кнопкой назад, настраиваемым topPad и чистой типографикой. */
fun Activity.topBar(titleText: String, left: String = "←", onLeft: () -> Unit): LinearLayout {
    val bar = LinearLayout(this)
    bar.orientation = LinearLayout.HORIZONTAL
    bar.gravity = Gravity.CENTER_VERTICAL
    bar.setBackgroundColor(Pal.bar)
    bar.setPadding(dp(6), dp(4) + dp(Store.topPad(this)), dp(6), dp(4))
    val leftIcon = if (left == "☰") IconId.MENU else IconId.BACK
    val b = iconBtn(leftIcon, iconDp = 22, tint = Pal.text, padH = 11, padV = 10) { onLeft() }
    bar.addView(b, LinearLayout.LayoutParams(dp(44), dp(44)))
    val t = label(titleText, 18f, Pal.text, true)
    t.maxLines = 1
    t.ellipsize = TextUtils.TruncateAt.END
    val tlp = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
    tlp.leftMargin = dp(4)
    bar.addView(t, tlp)
    return bar
}
