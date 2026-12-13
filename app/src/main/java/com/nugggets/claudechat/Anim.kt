package com.nugggets.claudechat

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.animation.DecelerateInterpolator
import android.view.animation.LinearInterpolator
import android.view.animation.OvershootInterpolator
import kotlin.math.PI
import kotlin.math.sin

/**
 * Центральный движок анимаций, пружинистых нажатий, тактильного отклика и переходов экранов.
 */
object Anim {
    @Volatile var enabled: Boolean = true
    @Volatile var hapticsEnabled: Boolean = true

    private val decel = DecelerateInterpolator(1.6f)
    private val overshoot = OvershootInterpolator(1.8f)

    fun load(c: Context) {
        enabled = Store.animations(c)
        hapticsEnabled = Store.haptics(c)
    }

    fun haptic(v: View, strong: Boolean = false) {
        if (!hapticsEnabled) return
        try {
            val code = if (strong) {
                HapticFeedbackConstants.LONG_PRESS
            } else {
                HapticFeedbackConstants.KEYBOARD_TAP
            }
            v.performHapticFeedback(code, HapticFeedbackConstants.FLAG_IGNORE_GLOBAL_SETTING)
        } catch (_: Exception) {
        }
    }

    /** Добавляет пружинистый отклик при нажатии (не мешая OnClickListener и RippleDrawable). */
    @SuppressLint("ClickableViewAccessibility")
    fun bindPress(v: View, scaleDown: Float = 0.91f, hapticOnDown: Boolean = true) {
        v.setOnTouchListener { view, ev ->
            when (ev.action) {
                MotionEvent.ACTION_DOWN -> {
                    if (hapticOnDown) haptic(view, false)
                    if (enabled) {
                        view.animate().cancel()
                        view.animate()
                            .scaleX(scaleDown)
                            .scaleY(scaleDown)
                            .setDuration(90L)
                            .setInterpolator(decel)
                            .start()
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    if (enabled) {
                        view.animate().cancel()
                        view.animate()
                            .scaleX(1f)
                            .scaleY(1f)
                            .setDuration(180L)
                            .setInterpolator(overshoot)
                            .start()
                    } else {
                        view.scaleX = 1f
                        view.scaleY = 1f
                    }
                }
            }
            false
        }
    }

    /** Мягкое появление элемента снизу вверх с прозрачностью. */
    fun fadeSlideIn(v: View, dyDp: Int = 12, durationMs: Long = 220L, delayMs: Long = 0L) {
        if (!enabled) {
            v.alpha = 1f
            v.translationY = 0f
            return
        }
        v.alpha = 0f
        v.translationY = v.context.dp(dyDp).toFloat()
        v.animate().cancel()
        v.animate()
            .alpha(1f)
            .translationY(0f)
            .setStartDelay(delayMs)
            .setDuration(durationMs)
            .setInterpolator(decel)
            .start()
    }

    /** Плавное появление плавающей кнопки/баннера (scale + alpha). */
    fun popShow(v: View) {
        if (v.visibility == View.VISIBLE && v.alpha > 0.95f && v.scaleX > 0.95f) return
        v.animate().cancel()
        v.visibility = View.VISIBLE
        if (!enabled) {
            v.alpha = 1f
            v.scaleX = 1f
            v.scaleY = 1f
            return
        }
        v.alpha = 0f
        v.scaleX = 0.78f
        v.scaleY = 0.78f
        v.animate()
            .alpha(1f)
            .scaleX(1f)
            .scaleY(1f)
            .setDuration(180L)
            .setInterpolator(overshoot)
            .start()
    }

    /** Плавное скрытие плавающей кнопки/баннера. */
    fun popHide(v: View) {
        if (v.visibility != View.VISIBLE) return
        v.animate().cancel()
        if (!enabled) {
            v.visibility = View.GONE
            return
        }
        v.animate()
            .alpha(0f)
            .scaleX(0.78f)
            .scaleY(0.78f)
            .setDuration(140L)
            .setInterpolator(decel)
            .withEndAction {
                v.visibility = View.GONE
                v.alpha = 1f
                v.scaleX = 1f
                v.scaleY = 1f
            }
            .start()
    }

    /** Короткая пульсация акцента (например, при переключении состояния кнопки). */
    fun pulse(v: View) {
        if (!enabled) return
        v.animate().cancel()
        v.scaleX = 0.86f
        v.scaleY = 0.86f
        v.animate()
            .scaleX(1f)
            .scaleY(1f)
            .setDuration(200L)
            .setInterpolator(overshoot)
            .start()
    }

    @Suppress("DEPRECATION")
    fun openTransition(a: Activity) {
        if (!enabled) return
        try {
            a.overridePendingTransition(R.anim.slide_in_right, R.anim.slide_out_left)
        } catch (_: Exception) {
        }
    }

    @Suppress("DEPRECATION")
    fun closeTransition(a: Activity) {
        if (!enabled) return
        try {
            a.overridePendingTransition(R.anim.slide_in_left, R.anim.slide_out_right)
        } catch (_: Exception) {
        }
    }
}

/**
 * Кастомный «дышащий» индикатор из 3 точек для стриминга и фоновой генерации.
 * Автоматически запускает/останавливает анимацию при присоединении к окну (без утечек).
 */
class PulseDotsView(context: Context, private val dotColor: Int = Pal.user) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = dotColor
    }
    private var phase = 0f
    private var animator: ValueAnimator? = null

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = resolveSize(context.dp(30), widthMeasureSpec)
        val h = resolveSize(context.dp(14), heightMeasureSpec)
        setMeasuredDimension(w, h)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (!Anim.enabled) return
        animator?.cancel()
        animator = ValueAnimator.ofFloat(0f, (2.0 * PI).toFloat()).apply {
            duration = 1050L
            repeatCount = ValueAnimator.INFINITE
            interpolator = LinearInterpolator()
            addUpdateListener {
                phase = it.animatedValue as Float
                invalidate()
            }
            start()
        }
    }

    override fun onDetachedFromWindow() {
        animator?.cancel()
        animator = null
        super.onDetachedFromWindow()
    }

    override fun onDraw(canvas: Canvas) {
        val cy = height / 2f
        val baseR = minOf(width / 10f, height * 0.24f)
        val spacing = width / 3.4f
        val startX = width / 2f - spacing
        for (i in 0..2) {
            val wave = if (Anim.enabled) ((sin(phase - i * 0.85f) + 1f) * 0.5f) else 0.7f
            val r = baseR * (0.68f + 0.48f * wave)
            val alpha = (95 + (160 * wave).toInt()).coerceIn(60, 255)
            paint.color = dotColor
            paint.alpha = alpha
            val dy = if (Anim.enabled) -baseR * 0.45f * wave else 0f
            canvas.drawCircle(startX + i * spacing, cy + dy, r, paint)
        }
    }
}
