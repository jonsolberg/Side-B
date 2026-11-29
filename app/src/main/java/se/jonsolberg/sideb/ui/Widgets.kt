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
import android.view.ViewConfiguration
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/** The colour scheme. Call [apply] before building views; dark and light share the same structure. */
object Pal {
    var dark = true; private set
    var BG = 0; var PANEL = 0; var PANEL2 = 0; var LINE = 0; var TEXT = 0; var DIM = 0
    var ACCENT = 0; var REC = 0; var PLAY = 0; var YELLOW = 0; var BLUE = 0
    var LCD = 0; var LCD_TEXT = 0
    /** Meter/fader slots, text on lit buttons, fader caps, alternate lanes, ruler, transport bar, master strip. */
    var SLOT = 0; var INK = 0; var CAP = 0; var LANE_ALT = 0; var RULER = 0; var TRANSPORT = 0; var MASTER = 0
    var REC_DIM = 0; var CLIP_OFF = 0
    var TRACK = IntArray(4)

    private fun c(v: Long) = v.toInt()

    init { apply(true) }

    fun apply(isDark: Boolean) {
        dark = isDark
        if (isDark) {
            BG = c(0xFF0E1116); PANEL = c(0xFF171B23); PANEL2 = c(0xFF232934); LINE = c(0xFF343C4A)
            TEXT = c(0xFFE8ECF3); DIM = c(0xFF8A93A3)
            ACCENT = c(0xFFFF4F8B); REC = c(0xFFFF3B3B); PLAY = c(0xFF3DDC84); YELLOW = c(0xFFFFD23F); BLUE = c(0xFF4FC3F7)
            LCD = c(0xFF08161B); LCD_TEXT = c(0xFF5CF2D6)
            SLOT = c(0xFF07090C); INK = c(0xFF0B0D11); CAP = c(0xFFD9DEE7); LANE_ALT = c(0xFF131720)
            RULER = c(0xFF0A0D12); TRANSPORT = c(0xFF0A0C10); MASTER = c(0xFF1D2230)
            REC_DIM = c(0xFFB04050); CLIP_OFF = c(0xFF2A303B)
            TRACK = intArrayOf(c(0xFFFF6B6B), c(0xFFFFB84D), c(0xFF2EC4B6), c(0xFF9B8CFF))
        } else {
            BG = c(0xFFEEF1F6); PANEL = c(0xFFFFFFFF); PANEL2 = c(0xFFE4E9F1); LINE = c(0xFFC9D1DD)
            TEXT = c(0xFF161A22); DIM = c(0xFF5E6775)
            ACCENT = c(0xFFE0306F); REC = c(0xFFE02828); PLAY = c(0xFF1FA35C); YELLOW = c(0xFFE8B100); BLUE = c(0xFF1E88C7)
            LCD = c(0xFF13202A); LCD_TEXT = c(0xFF5CF2D6)
            SLOT = c(0xFFD3D9E3); INK = c(0xFF11141A); CAP = c(0xFF3A4252); LANE_ALT = c(0xFFF5F7FA)
            RULER = c(0xFFE4E9F1); TRANSPORT = c(0xFFE4E9F1); MASTER = c(0xFFF4F6FA)
            REC_DIM = c(0xFFD06070); CLIP_OFF = c(0xFFD3D9E3)
            TRACK = intArrayOf(c(0xFFE5484D), c(0xFFE08A00), c(0xFF12A594), c(0xFF6E5BEF))
        }
    }

    fun isDark(c: Int): Boolean {
        val r = (c shr 16) and 0xFF; val g = (c shr 8) and 0xFF; val b = c and 0xFF
        return 0.299 * r + 0.587 * g + 0.114 * b < 140
    }

    fun withAlpha(c: Int, a: Float) = (c and 0x00FFFFFF) or ((a * 255).roundToInt().coerceIn(0, 255) shl 24)
}

fun Context.dp(v: Float): Float = v * resources.displayMetrics.density
fun Context.dpi(v: Float): Int = (v * resources.displayMetrics.density).roundToInt()
fun View.dp(v: Float): Float = context.dp(v)

/**
 * Lets a control share vertical swipes with the scrolling page: a quick vertical swipe scrolls the
 * page, while a sideways drag, a touch-and-hold, or (for faders) touching the cap grabs the control.
 */
class DragGate(private val view: View, private val onGrab: (x: Float, y: Float) -> Unit) {
    var state = 0 // 0 idle, 1 undecided, 2 grabbed
        private set
    private val slop = ViewConfiguration.get(view.context).scaledTouchSlop
    private var sx = 0f; private var sy = 0f; private var lx = 0f; private var ly = 0f
    private val hold = Runnable { if (state == 1) grab(lx, ly, true) }

    fun down(x: Float, y: Float, immediate: Boolean) {
        sx = x; sy = y; lx = x; ly = y
        if (immediate) grab(x, y, false) else { state = 1; view.postDelayed(hold, 170) }
    }

    /** Returns true when the control should follow this move. */
    fun move(x: Float, y: Float, horizontalGrabs: Boolean): Boolean {
        lx = x; ly = y
        if (state == 1) {
            val dx = x - sx; val dy = y - sy
            if (horizontalGrabs && abs(dx) > slop && abs(dx) > abs(dy)) { view.removeCallbacks(hold); grab(x, y, false) }
        }
        return state == 2
    }

    /** Returns true if the touch was a tap (released before it was grabbed or moved). */
    fun up(): Boolean {
        view.removeCallbacks(hold)
        val tap = state == 1 && abs(lx - sx) < slop && abs(ly - sy) < slop
        state = 0
        view.parent?.requestDisallowInterceptTouchEvent(false)
        return tap
    }

    private fun grab(x: Float, y: Float, byHold: Boolean) {
        state = 2
        view.parent?.requestDisallowInterceptTouchEvent(true)
        if (byHold) view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
        onGrab(x, y)
    }
}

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
        setMeasuredDimension(w, dp(56f).roundToInt())
    }

    override fun onDraw(c: Canvas) {
        val labelH = dp(13f)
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
        text.textSize = dp(9f)
        text.color = if (dragging) Pal.TEXT else Pal.DIM
        val s = if (dragging) format(value) else label
        val tw = text.measureText(s)
        if (tw > width - dp(2f)) text.textSize = text.textSize * (width - dp(2f)) / tw
        c.drawText(s, cx, height - dp(3f), text)
    }

    private var downX = 0f
    /** Told when a finger grabs (true) and lets go (false). */
    var onTouchState: ((Boolean) -> Unit)? = null
    val isDragging get() = dragging
    /** If set, a single tap (not a double-tap) calls this, e.g. to open a dialog. */
    var onTap: (() -> Unit)? = null
    private val singleTap = Runnable { onTap?.invoke() }
    private val gate = DragGate(this) { x, y ->
        dragging = true; downX = x; downY = y; downNorm = norm; invalidate(); onTouchState?.invoke(true)
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> gate.down(e.x, e.y, false)
            MotionEvent.ACTION_MOVE -> if (gate.move(e.x, e.y, true)) {
                // Up or right turns it up.
                val n = (downNorm + ((downY - e.y) + (e.x - downX)) / dp(160f)).coerceIn(0f, 1f)
                if (n != norm) {
                    norm = n
                    value = fromNorm(n)
                    onChange(value)
                    invalidate()
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                val tap = gate.up() && e.actionMasked == MotionEvent.ACTION_UP
                if (dragging) onTouchState?.invoke(false)
                dragging = false
                if (tap) {
                    val now = SystemClock.uptimeMillis()
                    if (now - lastTap < 350) {
                        removeCallbacks(singleTap)
                        setValue(defaultValue); onChange(value)
                        performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                        lastTap = 0
                    } else {
                        lastTap = now
                        if (onTap != null) postDelayed(singleTap, 350)
                    }
                }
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
        p.color = Pal.SLOT
        rect.set(cx - dp(2f), y0, cx + dp(2f), y1)
        c.drawRoundRect(rect, dp(2f), dp(2f), p)
        val y = y1 - norm * (y1 - y0)
        p.color = Pal.withAlpha(color, 0.7f)
        rect.set(cx - dp(2f), y, cx + dp(2f), y1)
        c.drawRoundRect(rect, dp(2f), dp(2f), p)
        // Cap
        p.color = if (dragging) Pal.ACCENT else Pal.CAP
        rect.set(cx - dp(13f), y - dp(9f), cx + dp(13f), y + dp(9f))
        c.drawRoundRect(rect, dp(3f), dp(3f), p)
        p.color = Pal.SLOT
        c.drawRect(cx - dp(11f), y - dp(1f), cx + dp(11f), y + dp(1f), p)
        // Value
        t.textSize = dp(10f)
        t.color = if (dragging) Pal.TEXT else Pal.DIM
        c.drawText(formatDb(db), cx, dp(11f), t)
    }

    var onTouchState: ((Boolean) -> Unit)? = null
    val isDragging get() = dragging
    private val gate = DragGate(this) { _, y ->
        dragging = true; downY = y; downNorm = norm; invalidate(); onTouchState?.invoke(true)
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                // Touching the cap grabs it straight away; elsewhere on the fader, touch and hold.
                val capY = bottom - norm * (bottom - top)
                gate.down(e.x, e.y, abs(e.y - capY) < dp(18f))
            }
            MotionEvent.ACTION_MOVE -> if (gate.move(e.x, e.y, false)) {
                val n = (downNorm + (downY - e.y) / (bottom - top)).coerceIn(0f, 1f)
                if (n != norm) {
                    norm = n
                    val nd = normToDb(n)
                    db = if (abs(nd) < 0.4f) 0f else nd // gentle detent at 0 dB
                    onChange(db)
                    invalidate()
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                val tap = gate.up() && e.actionMasked == MotionEvent.ACTION_UP
                if (dragging) onTouchState?.invoke(false)
                dragging = false
                if (tap) {
                    val now = SystemClock.uptimeMillis()
                    if (now - lastTap < 350) {
                        setDb(0f); onChange(0f); lastTap = 0
                        performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                    } else lastTap = now
                }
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
            p.color = Pal.SLOT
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
            p.color = if (clip) Pal.REC else Pal.CLIP_OFF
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
        val maxW = width - dp(8f)
        val tw = t.measureText(text)
        if (tw > maxW && maxW > 0) t.textSize = t.textSize * maxW / tw
        t.color = when {
            lit -> if (Pal.isDark(onColor)) 0xFFFFFFFF.toInt() else Pal.INK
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
            Kind.REC -> if (on) Pal.REC else Pal.REC_DIM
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
