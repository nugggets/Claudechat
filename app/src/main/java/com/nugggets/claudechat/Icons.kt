package com.nugggets.claudechat

import android.content.Context
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.drawable.Drawable
import android.widget.ImageView

enum class IconId {
    MENU,
    BACK,
    PLUS,
    BUG,
    MORE,
    SETTINGS,
    ATTACH,
    MIC,
    SEND,
    STOP,
    DOWN,
    COPY,
    CHECK,
    SAVE,
    PLAY,
    RELOAD,
    TERMINAL,
    PIN,
    SEARCH,
    SPARK,
    CHEVRON_RIGHT,
    CHEVRON_DOWN,
    TRASH,
    SHARE,
    EDIT,
    REFRESH,
    CLOSE,
    CAMERA,
    IMAGE,
    FILE,
    CHART,
    LAYERS,
    SUN
}

/**
 * Чёткие векторные Canvas-иконки в едином стиле (координатная сетка 24×24, скруглённые штрихи).
 */
class VectorIcon(
    private val icon: IconId,
    color: Int,
    private val strokeWidth24: Float = 1.95f
) : Drawable() {

    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        strokeWidth = strokeWidth24
        this.color = color
    }

    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        this.color = color
    }

    private val path = Path()
    private val rect = RectF()

    override fun draw(canvas: Canvas) {
        val b = bounds
        val w = b.width().toFloat()
        val h = b.height().toFloat()
        if (w <= 0f || h <= 0f) return
        val side = minOf(w, h)
        val ox = b.left + (w - side) / 2f
        val oy = b.top + (h - side) / 2f

        canvas.save()
        canvas.translate(ox, oy)
        canvas.scale(side / 24f, side / 24f)
        path.reset()

        when (icon) {
            IconId.MENU -> {
                canvas.drawLine(4f, 6.5f, 20f, 6.5f, stroke)
                canvas.drawLine(4f, 12f, 20f, 12f, stroke)
                canvas.drawLine(4f, 17.5f, 15.5f, 17.5f, stroke)
            }
            IconId.BACK -> {
                canvas.drawLine(19f, 12f, 5.5f, 12f, stroke)
                path.moveTo(11.5f, 6f)
                path.lineTo(5.2f, 12f)
                path.lineTo(11.5f, 18f)
                canvas.drawPath(path, stroke)
            }
            IconId.PLUS -> {
                canvas.drawLine(12f, 5f, 12f, 19f, stroke)
                canvas.drawLine(5f, 12f, 19f, 12f, stroke)
            }
            IconId.CLOSE -> {
                canvas.drawLine(6.5f, 6.5f, 17.5f, 17.5f, stroke)
                canvas.drawLine(17.5f, 6.5f, 6.5f, 17.5f, stroke)
            }
            IconId.MORE -> {
                canvas.drawCircle(12f, 5.5f, 1.55f, fill)
                canvas.drawCircle(12f, 12f, 1.55f, fill)
                canvas.drawCircle(12f, 18.5f, 1.55f, fill)
            }
            IconId.SETTINGS -> {
                canvas.drawCircle(12f, 12f, 3.2f, stroke)
                val rIn = 6.6f
                val rOut = 9.0f
                for (i in 0 until 8) {
                    val ang = i * (Math.PI / 4.0)
                    val cx = Math.cos(ang).toFloat()
                    val sy = Math.sin(ang).toFloat()
                    canvas.drawLine(12f + cx * rIn, 12f + sy * rIn, 12f + cx * rOut, 12f + sy * rOut, stroke)
                }
                canvas.drawCircle(12f, 12f, 6.4f, stroke)
            }
            IconId.BUG -> {
                rect.set(7.5f, 8.5f, 16.5f, 19.5f)
                canvas.drawRoundRect(rect, 4.5f, 4.5f, stroke)
                rect.set(9.2f, 4.8f, 14.8f, 9.2f)
                canvas.drawArc(rect, 180f, 180f, false, stroke)
                canvas.drawLine(12f, 9f, 12f, 19.2f, stroke)
                canvas.drawLine(4.5f, 11f, 7.5f, 11.8f, stroke)
                canvas.drawLine(4f, 15f, 7.5f, 15f, stroke)
                canvas.drawLine(5f, 18.8f, 8f, 17.5f, stroke)
                canvas.drawLine(19.5f, 11f, 16.5f, 11.8f, stroke)
                canvas.drawLine(20f, 15f, 16.5f, 15f, stroke)
                canvas.drawLine(19f, 18.8f, 16f, 17.5f, stroke)
                canvas.drawLine(9.5f, 5.2f, 8f, 3.2f, stroke)
                canvas.drawLine(14.5f, 5.2f, 16f, 3.2f, stroke)
            }
            IconId.ATTACH -> {
                path.moveTo(16.8f, 7.8f)
                path.lineTo(9.4f, 15.2f)
                path.cubicTo(8.1f, 16.5f, 10.1f, 18.5f, 11.4f, 17.2f)
                path.lineTo(18.6f, 10f)
                path.cubicTo(20.9f, 7.7f, 17.4f, 4.2f, 15.1f, 6.5f)
                path.lineTo(6.8f, 14.8f)
                path.cubicTo(3.8f, 17.8f, 8.3f, 22.3f, 11.3f, 19.3f)
                path.lineTo(18.5f, 12.1f)
                canvas.drawPath(path, stroke)
            }
            IconId.MIC -> {
                rect.set(9f, 3.5f, 15f, 13.5f)
                canvas.drawRoundRect(rect, 3f, 3f, stroke)
                rect.set(6f, 7.5f, 18f, 16.8f)
                canvas.drawArc(rect, 0f, 180f, false, stroke)
                canvas.drawLine(12f, 16.8f, 12f, 20.5f, stroke)
                canvas.drawLine(9f, 20.5f, 15f, 20.5f, stroke)
            }
            IconId.SEND -> {
                canvas.drawLine(12f, 19f, 12f, 5.8f, stroke)
                path.moveTo(6.5f, 11f)
                path.lineTo(12f, 5.4f)
                path.lineTo(17.5f, 11f)
                canvas.drawPath(path, stroke)
            }
            IconId.STOP -> {
                rect.set(7.2f, 7.2f, 16.8f, 16.8f)
                canvas.drawRoundRect(rect, 2.2f, 2.2f, fill)
            }
            IconId.DOWN -> {
                canvas.drawLine(12f, 5.5f, 12f, 18.2f, stroke)
                path.moveTo(6.8f, 13.2f)
                path.lineTo(12f, 18.5f)
                path.lineTo(17.2f, 13.2f)
                canvas.drawPath(path, stroke)
            }
            IconId.COPY -> {
                rect.set(9f, 9f, 19.5f, 19.5f)
                canvas.drawRoundRect(rect, 2.2f, 2.2f, stroke)
                path.moveTo(6.5f, 15f)
                path.lineTo(5.8f, 15f)
                path.quadTo(4.5f, 15f, 4.5f, 13.7f)
                path.lineTo(4.5f, 5.8f)
                path.quadTo(4.5f, 4.5f, 5.8f, 4.5f)
                path.lineTo(13.7f, 4.5f)
                path.quadTo(15f, 4.5f, 15f, 5.8f)
                path.lineTo(15f, 6.5f)
                canvas.drawPath(path, stroke)
            }
            IconId.CHECK -> {
                path.moveTo(5f, 12.5f)
                path.lineTo(9.8f, 17.5f)
                path.lineTo(19.2f, 7f)
                canvas.drawPath(path, stroke)
            }
            IconId.SAVE -> {
                canvas.drawLine(12f, 4.5f, 12f, 15f, stroke)
                path.moveTo(7.8f, 11.2f)
                path.lineTo(12f, 15.5f)
                path.lineTo(16.2f, 11.2f)
                canvas.drawPath(path, stroke)
                path.reset()
                path.moveTo(4.8f, 16.5f)
                path.lineTo(4.8f, 18.5f)
                path.quadTo(4.8f, 19.8f, 6.2f, 19.8f)
                path.lineTo(17.8f, 19.8f)
                path.quadTo(19.2f, 19.8f, 19.2f, 18.5f)
                path.lineTo(19.2f, 16.5f)
                canvas.drawPath(path, stroke)
            }
            IconId.PLAY -> {
                path.moveTo(7.5f, 5.5f)
                path.lineTo(18.8f, 12f)
                path.lineTo(7.5f, 18.5f)
                path.close()
                canvas.drawPath(path, fill)
            }
            IconId.RELOAD, IconId.REFRESH -> {
                rect.set(5.2f, 5.2f, 18.8f, 18.8f)
                canvas.drawArc(rect, -55f, 290f, false, stroke)
                path.moveTo(18.8f, 5f)
                path.lineTo(18.8f, 9.6f)
                path.lineTo(14.2f, 9.6f)
                canvas.drawPath(path, stroke)
            }
            IconId.TERMINAL -> {
                path.moveTo(5f, 7.5f)
                path.lineTo(10f, 12f)
                path.lineTo(5f, 16.5f)
                canvas.drawPath(path, stroke)
                canvas.drawLine(12.2f, 16.8f, 19f, 16.8f, stroke)
            }
            IconId.PIN -> {
                path.moveTo(9f, 4.5f)
                path.lineTo(15f, 4.5f)
                path.lineTo(14f, 11f)
                path.lineTo(17.5f, 14f)
                path.lineTo(6.5f, 14f)
                path.lineTo(10f, 11f)
                path.close()
                canvas.drawPath(path, stroke)
                canvas.drawLine(12f, 14f, 12f, 20f, stroke)
            }
            IconId.SEARCH -> {
                canvas.drawCircle(10.8f, 10.8f, 5.8f, stroke)
                canvas.drawLine(15.2f, 15.2f, 19.5f, 19.5f, stroke)
            }
            IconId.SPARK -> {
                path.moveTo(12f, 2.5f)
                path.cubicTo(12.8f, 8.4f, 15.6f, 11.2f, 21.5f, 12f)
                path.cubicTo(15.6f, 12.8f, 12.8f, 15.6f, 12f, 21.5f)
                path.cubicTo(11.2f, 15.6f, 8.4f, 12.8f, 2.5f, 12f)
                path.cubicTo(8.4f, 11.2f, 11.2f, 8.4f, 12f, 2.5f)
                path.close()
                canvas.drawPath(path, fill)
            }
            IconId.CHEVRON_RIGHT -> {
                path.moveTo(9f, 6f)
                path.lineTo(15.5f, 12f)
                path.lineTo(9f, 18f)
                canvas.drawPath(path, stroke)
            }
            IconId.CHEVRON_DOWN -> {
                path.moveTo(6f, 9f)
                path.lineTo(12f, 15.5f)
                path.lineTo(18f, 9f)
                canvas.drawPath(path, stroke)
            }
            IconId.TRASH -> {
                canvas.drawLine(4.5f, 6.8f, 19.5f, 6.8f, stroke)
                path.moveTo(9.2f, 6.8f)
                path.lineTo(9.8f, 4.5f)
                path.lineTo(14.2f, 4.5f)
                path.lineTo(14.8f, 6.8f)
                canvas.drawPath(path, stroke)
                path.reset()
                path.moveTo(6.8f, 6.8f)
                path.lineTo(7.8f, 19.2f)
                path.lineTo(16.2f, 19.2f)
                path.lineTo(17.2f, 6.8f)
                canvas.drawPath(path, stroke)
            }
            IconId.SHARE -> {
                canvas.drawCircle(17.5f, 5.5f, 2.2f, stroke)
                canvas.drawCircle(6.5f, 12f, 2.2f, stroke)
                canvas.drawCircle(17.5f, 18.5f, 2.2f, stroke)
                canvas.drawLine(8.5f, 10.9f, 15.5f, 6.7f, stroke)
                canvas.drawLine(8.5f, 13.1f, 15.5f, 17.3f, stroke)
            }
            IconId.EDIT -> {
                path.moveTo(4.5f, 19.5f)
                path.lineTo(8.5f, 18.6f)
                path.lineTo(18.8f, 8.3f)
                path.lineTo(15.7f, 5.2f)
                path.lineTo(5.4f, 15.5f)
                path.close()
                canvas.drawPath(path, stroke)
            }
            IconId.CAMERA -> {
                rect.set(3.5f, 7.2f, 20.5f, 19.2f)
                canvas.drawRoundRect(rect, 2.6f, 2.6f, stroke)
                path.moveTo(8.2f, 7.2f)
                path.lineTo(9.8f, 4.8f)
                path.lineTo(14.2f, 4.8f)
                path.lineTo(15.8f, 7.2f)
                canvas.drawPath(path, stroke)
                canvas.drawCircle(12f, 13.2f, 3.2f, stroke)
            }
            IconId.IMAGE -> {
                rect.set(3.8f, 4.5f, 20.2f, 19.5f)
                canvas.drawRoundRect(rect, 2.5f, 2.5f, stroke)
                canvas.drawCircle(8.8f, 9.5f, 1.4f, fill)
                path.moveTo(4.5f, 17.5f)
                path.lineTo(9.8f, 12.6f)
                path.lineTo(13.2f, 15.6f)
                path.lineTo(16.2f, 12.4f)
                path.lineTo(19.6f, 16.4f)
                canvas.drawPath(path, stroke)
            }
            IconId.FILE -> {
                path.moveTo(6.5f, 3.8f)
                path.lineTo(14f, 3.8f)
                path.lineTo(18.2f, 8f)
                path.lineTo(18.2f, 20.2f)
                path.lineTo(6.5f, 20.2f)
                path.close()
                canvas.drawPath(path, stroke)
                path.reset()
                path.moveTo(13.8f, 3.8f)
                path.lineTo(13.8f, 8.2f)
                path.lineTo(18.2f, 8.2f)
                canvas.drawPath(path, stroke)
            }
            IconId.CHART -> {
                canvas.drawLine(4.5f, 19.2f, 19.5f, 19.2f, stroke)
                rect.set(5.5f, 12.2f, 8.5f, 19.2f)
                canvas.drawRoundRect(rect, 1f, 1f, stroke)
                rect.set(10.5f, 6.2f, 13.5f, 19.2f)
                canvas.drawRoundRect(rect, 1f, 1f, stroke)
                rect.set(15.5f, 9.8f, 18.5f, 19.2f)
                canvas.drawRoundRect(rect, 1f, 1f, stroke)
            }
            IconId.LAYERS -> {
                path.moveTo(12f, 4.2f)
                path.lineTo(20f, 8.6f)
                path.lineTo(12f, 13f)
                path.lineTo(4f, 8.6f)
                path.close()
                canvas.drawPath(path, stroke)
                path.reset()
                path.moveTo(4.5f, 12.5f)
                path.lineTo(12f, 16.6f)
                path.lineTo(19.5f, 12.5f)
                canvas.drawPath(path, stroke)
                path.reset()
                path.moveTo(4.5f, 16.2f)
                path.lineTo(12f, 20.2f)
                path.lineTo(19.5f, 16.2f)
                canvas.drawPath(path, stroke)
            }
            IconId.SUN -> {
                canvas.drawCircle(12f, 12f, 4f, stroke)
                for (i in 0 until 8) {
                    val ang = i * (Math.PI / 4.0)
                    val cx = Math.cos(ang).toFloat()
                    val sy = Math.sin(ang).toFloat()
                    canvas.drawLine(12f + cx * 6.8f, 12f + sy * 6.8f, 12f + cx * 9.2f, 12f + sy * 9.2f, stroke)
                }
            }
        }
        canvas.restore()
    }

    override fun setAlpha(alpha: Int) {
        stroke.alpha = alpha
        fill.alpha = alpha
    }

    override fun setColorFilter(colorFilter: ColorFilter?) {
        stroke.colorFilter = colorFilter
        fill.colorFilter = colorFilter
    }

    @Deprecated("Deprecated in Java")
    @Suppress("DEPRECATION")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
}

/** Создаёт аккуратную кнопку с векторной иконкой, ripple-эффектом и пружинистым нажатием. */
fun Context.iconBtn(
    icon: IconId,
    iconDp: Int = 21,
    tint: Int = Pal.text,
    padH: Int = 10,
    padV: Int = 10,
    bgColor: Int = 0,
    radiusDp: Int = 12,
    onClick: () -> Unit
): ImageView {
    val iv = ImageView(this)
    iv.setImageDrawable(VectorIcon(icon, tint))
    iv.scaleType = ImageView.ScaleType.FIT_CENTER
    iv.setPadding(dp(padH), dp(padV), dp(padH), dp(padV))
    val baseBg = if (bgColor != 0) rounded(bgColor, dp(radiusDp).toFloat()) else rounded(0x00000000, dp(radiusDp).toFloat())
    iv.background = withRipple(baseBg)
    iv.minimumWidth = dp(iconDp + padH * 2)
    iv.minimumHeight = dp(iconDp + padV * 2)
    Anim.bindPress(iv)
    iv.setOnClickListener { onClick() }
    return iv
}
