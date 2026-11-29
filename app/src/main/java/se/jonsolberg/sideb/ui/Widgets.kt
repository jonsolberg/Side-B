/*
 * Side B – a four-track portastudio for Android
 * Copyright (C) 2026 Jon Solberg
 * Licensed under the GNU General Public License v3 or later. See the LICENSE file for details.
 */
package se.jonsolberg.sideb.ui

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.os.SystemClock
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

object Pal {
    const val BG = 0xFF16140F.toInt()
    const val PANEL = 0xFF221F19.toInt()
    const val PANEL2 = 0xFF2D2921.toInt()
    const val LINE = 0xFF3D382E.toInt()
    const val TEXT = 0xFFEFE7D4.toInt()
    const val DIM = 0xFF9A927F.toInt()
    const val ACCENT = 0xFFFF8A3D.toInt()
    const val REC = 0xFFE8412F.toInt()
    const val PLAY = 0xFF8BC34A.toInt()
    const val YELLOW = 0xFFFFC93C.toInt()
    const val BLUE = 0xFF5FA8E8.toInt()
    const val LCD = 0xFF0E1A12.toInt()
    const val LCD_TEXT = 0xFF9BE37A.toInt()
    val TRACK = intArrayOf(0xFFE8573F.toInt(), 0xFFF2A541.toInt(), 0xFF4FB3A5.toInt(), 0xFF8C9AF0.toInt())

    fun withAlpha(c: Int, a: Float) = (c and 0x00FFFFFF) or ((a * 255).roundToInt().coerceIn(0, 255) shl 24)
}

fun Context.dp(v: Float): Float = v * resources.displayMetrics.density
fun Context.dpi(v: Float): Int = (v * resources.displayMetrics.density).roundToInt()
fun View.dp(v: Float): Float = context.dp(v)

/** Rotary control. Drag up/down; double-tap resets. Values are normalized 0..1 internally. */
@SuppressLint("ViewConstructor")
class KnobView(
    ctx: Context,
    var label: String,
    private val toNorm: (Float) -> Float,
    private val fromNorm: (Float) -> Float,
    private val defaultValue: Float,
    private val format: (Float) -> String,
    private val bipolar: Boolean = false,
    var color: Int = Pal.ACCENT,
    private val onChange: (Float) -> Unit
) : View(ctx) {
    var value: Float = defaultValue
        private set
    private var norm = toNorm(defaultValue)
    private var dragging = false
    private var downY = 0f
    private var downNorm = 0f
    private var lastTap = 0L
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER; color = Pal.DIM }
    private val arc = RectF()

    fun setValue(v: Float) {
        value = v
        norm = toNorm(v).coerceIn(0f, 1f)
        invalidate()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        setMeasuredDimension(w, dp(62f).roundToInt())
    }

    override fun onDraw(c: Canvas) {
        val labelH = dp(14f)
        val size = min(width.toFloat() - dp(6f), height - labelH - dp(4f))
        val cx = width / 2f
        val cy = dp(2f) + size / 2
        val r = size / 2 - dp(3f)
        arc.set(cx - r, cy - r, cx + r, cy + r)
        paint.style = Paint.Style.STROKE
        paint.strokeCap = Paint.Cap.ROUND
        paint.strokeWidth = dp(3.5f)
        paint.color = Pal.LINE
        c.drawArc(arc, 135f, 270f, false, paint)
        paint.color = color
        if (bipolar) {
            val a = (norm - 0.5f) * 270f
            c.drawArc(arc, 270f, a, false, paint)
        } else {
            c.drawArc(arc, 135f, norm * 270f, false, paint)
        }
        // Cap
        paint.style = Paint.Style.FILL
        paint.color = Pal.PANEL2
        c.drawCircle(cx, cy, r - dp(4.5f), paint)
        val ang = Math.toRadians((135.0 + norm * 270.0))
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = dp(2f)
        paint.color = Pal.TEXT
        val ir = r - dp(5f)
        c.drawLine(cx + (cos(ang) * ir * 0.35).toFloat(), cy + (sin(ang) * ir * 0.35).toFloat(),
            cx + (cos(ang) * ir).toFloat(), cy + (sin(ang) * ir).toFloat(), paint)
        text.textSize = dp(10f)
        text.color = if (dragging) Pal.TEXT else Pal.DIM
        c.drawText(if (dragging) format(value) else label, cx, height - dp(3f), text)
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                val now = SystemClock.uptimeMillis()
                if (now - lastTap < 300) {
                    setValue(defaultValue); onChange(value)
                    performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                    lastTap = 0
                    return true
                }
                lastTap = now
                dragging = true
                downY = e.y
                downNorm = norm
                invalidate()
            }
            MotionEvent.ACTION_MOVE -> if (dragging) {
                val n = (downNorm + (downY - e.y) / dp(160f)).coerceIn(0f, 1f)
                if (n != norm) {
                    norm = n
                    value = fromNorm(n)
                    onChange(value)
                    invalidate()
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                dragging = false
                parent?.requestDisallowInterceptTouchEvent(false)
                invalidate()
            }
        }
        return true
    }
}

/** Vertical fader in dB: bottom is -inf, 0 dB at about 83 %, top +6 dB. Double-tap for 0 dB. */
@SuppressLint("ViewConstructor")
class FaderView(ctx: Context, var color: Int, private val onChange: (Float) -> Unit) : View(ctx) {
    var db = 0f
        private set
    private var norm = dbToNorm(0f)
    private var downY = 0f
    private var downNorm = 0f
    private var lastTap = 0L
    private var dragging = false
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val t = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER }
    private val rect = RectF()

    companion object {
        fun dbToNorm(db: Float) = if (db <= -60f) 0f else ((db + 60f) / 66f).pow(2)
        fun normToDb(n: Float) = if (n <= 0.001f) -60f else (-60f + 66f * sqrt(n)).coerceAtMost(6f)
        fun formatDb(db: Float) = if (db <= -60f) "-∞" else (if (db > 0.05f) "+" else "") + String.format("%.1f", db)
    }

    fun setDb(v: Float) { db = v; norm = dbToNorm(v); invalidate() }

    private val top get() = dp(18f)
    private val bottom get() = height - dp(10f)

    override fun onDraw(c: Canvas) {
        val cx = width * 0.5f
        val y0 = top; val y1 = bottom
        // Scale
        t.textSize = dp(8f)
        t.color = Pal.DIM
        p.color = Pal.LINE
        p.strokeWidth = dp(1f)
        for (mark in floatArrayOf(6f, 0f, -6f, -12f, -24f, -40f)) {
            val y = y1 - dbToNorm(mark) * (y1 - y0)
            c.drawLine(cx - dp(10f), y, cx - dp(6f), y, p)
            c.drawLine(cx + dp(6f), y, cx + dp(10f), y, p)
        }
        // Slot
        p.color = 0xFF0C0B08.toInt()
        rect.set(cx - dp(2f), y0, cx + dp(2f), y1)
        c.drawRoundRect(rect, dp(2f), dp(2f), p)
        val y = y1 - norm * (y1 - y0)
        p.color = Pal.withAlpha(color, 0.7f)
        rect.set(cx - dp(2f), y, cx + dp(2f), y1)
        c.drawRoundRect(rect, dp(2f), dp(2f), p)
        // Cap
        p.color = if (dragging) Pal.TEXT else 0xFFCFC7B3.toInt()
        rect.set(cx - dp(13f), y - dp(9f), cx + dp(13f), y + dp(9f))
        c.drawRoundRect(rect, dp(3f), dp(3f), p)
        p.color = 0xFF2A2620.toInt()
        c.drawRect(cx - dp(11f), y - dp(1f), cx + dp(11f), y + dp(1f), p)
        // Value
        t.textSize = dp(10f)
        t.color = if (dragging) Pal.TEXT else Pal.DIM
        c.drawText(formatDb(db), cx, dp(11f), t)
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                val now = SystemClock.uptimeMillis()
                if (now - lastTap < 300) {
                    setDb(0f); onChange(0f); lastTap = 0
                    performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                    return true
                }
                lastTap = now
                downY = e.y; downNorm = norm; dragging = true; invalidate()
            }
            MotionEvent.ACTION_MOVE -> if (dragging) {
                val n = (downNorm + (downY - e.y) / (bottom - top)).coerceIn(0f, 1f)
                if (n != norm) {
                    norm = n
                    val nd = normToDb(n)
                    // Gentle detent at 0 dB
                    db = if (abs(nd) < 0.4f) 0f else nd
                    onChange(db)
                    invalidate()
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                dragging = false
                parent?.requestDisallowInterceptTouchEvent(false)
                invalidate()
            }
        }
        return true
    }
}

/** Peak meter, one or two bars, with peak hold. Feed it linear peaks with [update]. */
class MeterView(ctx: Context, private val bars: Int = 1) : View(ctx) {
    private val level = FloatArray(bars)
    private val hold = FloatArray(bars)
    private val holdAt = LongArray(bars)
    private val p = Paint()
    var clip = false

    fun update(i: Int, peak: Float) {
        val now = SystemClock.uptimeMillis()
        val dbv = toPos(peak)
        level[i] = max(dbv, level[i] - 0.035f)
        if (dbv >= hold[i] || now - holdAt[i] > 1500) { hold[i] = dbv; holdAt[i] = now }
        if (peak >= 1f) clip = true
    }

    fun reset() { level.fill(0f); hold.fill(0f); clip = false; invalidate() }

    private fun toPos(peak: Float): Float {
        if (peak <= 0.000001f) return 0f
        val db = 20f * log10(peak)
        return ((db + 54f) / 54f).coerceIn(0f, 1f)
    }

    override fun onDraw(c: Canvas) {
        val gap = dp(1.5f)
        val bw = (width - gap * (bars - 1)) / bars
        val h = height.toFloat()
        val clipH = dp(4f)
        val mh = h - clipH - dp(1f)
        for (b in 0 until bars) {
            val x = b * (bw + gap)
            p.color = 0xFF0C0B08.toInt()
            c.drawRect(x, clipH + dp(1f), x + bw, h, p)
            val top = h - level[b] * mh
            // Draw in colour zones: green to -12 dB, yellow to -3 dB, red above.
            val yYellow = h - ((-12f + 54f) / 54f) * mh
            val yRed = h - ((-3f + 54f) / 54f) * mh
            p.color = Pal.PLAY
            c.drawRect(x, max(top, yYellow), x + bw, h, p)
            if (top < yYellow) { p.color = Pal.YELLOW; c.drawRect(x, max(top, yRed), x + bw, yYellow, p) }
            if (top < yRed) { p.color = Pal.REC; c.drawRect(x, top, x + bw, yRed, p) }
            if (hold[b] > 0.01f) {
                val hy = h - hold[b] * mh
                p.color = Pal.TEXT
                c.drawRect(x, hy - dp(1f), x + bw, hy, p)
            }
            p.color = if (clip) Pal.REC else 0xFF33302A.toInt()
            c.drawRect(x, 0f, x + bw, clipH, p)
        }
    }
}

/** Flat toggle/push button drawn to match the desk. */
@SuppressLint("ViewConstructor")
class PillButton(ctx: Context, var text: String, var onColor: Int = Pal.ACCENT, private val sizeSp: Float = 11f) : View(ctx) {
    var checked = false
        set(v) { if (field != v) { field = v; invalidate() } }
    var blink = false
    var dimmed = false
        set(v) { if (field != v) { field = v; invalidate() } }
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val t = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER; typeface = Typeface.DEFAULT_BOLD }
    private val r = RectF()

    init {
        isClickable = true
        isFocusable = true
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        t.textSize = dp(sizeSp)
        val w = resolveSize((t.measureText(text) + dp(20f)).roundToInt(), widthMeasureSpec)
        val h = resolveSize(dp(32f).roundToInt(), heightMeasureSpec)
        setMeasuredDimension(w, h)
    }

    override fun setPressed(pressed: Boolean) { super.setPressed(pressed); invalidate() }

    override fun onDraw(c: Canvas) {
        val inset = dp(2f)
        r.set(inset, inset, width - inset, height - inset)
        val lit = checked && (!blink || (SystemClock.uptimeMillis() / 350) % 2 == 0L)
        p.style = Paint.Style.FILL
        p.color = when {
            lit -> onColor
            isPressed -> Pal.LINE
            else -> Pal.PANEL2
        }
        c.drawRoundRect(r, dp(6f), dp(6f), p)
        t.textSize = dp(sizeSp)
        t.color = when {
            lit -> 0xFF14120E.toInt()
            dimmed -> Pal.withAlpha(Pal.DIM, 0.5f)
            else -> Pal.TEXT
        }
        val y = height / 2f - (t.descent() + t.ascent()) / 2
        c.drawText(text, width / 2f, y, t)
    }
}

/** Transport keys with drawn symbols. */
@SuppressLint("ViewConstructor")
class TransportKey(ctx: Context, private val kind: Kind) : View(ctx) {
    enum class Kind { HOME, REW, FFWD, STOP, PLAY, REC }

    var lit = false
        set(v) { if (field != v) { field = v; invalidate() } }
    var blink = false
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val r = RectF()
    private val path = Path()

    init { isClickable = true; isFocusable = true; isHapticFeedbackEnabled = true }

    override fun setPressed(pressed: Boolean) { super.setPressed(pressed); invalidate() }

    override fun onDraw(c: Canvas) {
        val inset = dp(3f)
        r.set(inset, inset, width - inset, height - inset)
        val on = lit && (!blink || (SystemClock.uptimeMillis() / 300) % 2 == 0L)
        p.style = Paint.Style.FILL
        p.color = if (isPressed) Pal.LINE else Pal.PANEL2
        c.drawRoundRect(r, dp(8f), dp(8f), p)
        val litColor = when (kind) { Kind.REC -> Pal.REC; Kind.PLAY -> Pal.PLAY; else -> Pal.ACCENT }
        if (on) {
            p.color = litColor
            c.drawRect(r.left + dp(10f), r.bottom - dp(5f), r.right - dp(10f), r.bottom - dp(3f), p)
        }
        p.color = when (kind) {
            Kind.REC -> if (on) Pal.REC else 0xFFB8483A.toInt()
            Kind.PLAY -> if (on) Pal.PLAY else Pal.TEXT
            else -> Pal.TEXT
        }
        val cx = width / 2f
        val cy = height / 2f - dp(1f)
        val s = min(width, height) * 0.2f
        path.reset()
        when (kind) {
            Kind.PLAY -> { path.moveTo(cx - s * 0.8f, cy - s); path.lineTo(cx + s, cy); path.lineTo(cx - s * 0.8f, cy + s); path.close(); c.drawPath(path, p) }
            Kind.STOP -> c.drawRect(cx - s * 0.85f, cy - s * 0.85f, cx + s * 0.85f, cy + s * 0.85f, p)
            Kind.REC -> c.drawCircle(cx, cy, s, p)
            Kind.REW -> {
                path.moveTo(cx, cy - s * 0.8f); path.lineTo(cx - s * 1.1f, cy); path.lineTo(cx, cy + s * 0.8f); path.close()
                path.moveTo(cx + s * 1.1f, cy - s * 0.8f); path.lineTo(cx, cy); path.lineTo(cx + s * 1.1f, cy + s * 0.8f); path.close()
                c.drawPath(path, p)
            }
            Kind.FFWD -> {
                path.moveTo(cx, cy - s * 0.8f); path.lineTo(cx + s * 1.1f, cy); path.lineTo(cx, cy + s * 0.8f); path.close()
                path.moveTo(cx - s * 1.1f, cy - s * 0.8f); path.lineTo(cx, cy); path.lineTo(cx - s * 1.1f, cy + s * 0.8f); path.close()
                c.drawPath(path, p)
            }
            Kind.HOME -> {
                c.drawRect(cx - s * 1.0f, cy - s * 0.8f, cx - s * 0.7f, cy + s * 0.8f, p)
                path.moveTo(cx + s * 0.9f, cy - s * 0.8f); path.lineTo(cx - s * 0.6f, cy); path.lineTo(cx + s * 0.9f, cy + s * 0.8f); path.close()
                c.drawPath(path, p)
            }
        }
    }
}
