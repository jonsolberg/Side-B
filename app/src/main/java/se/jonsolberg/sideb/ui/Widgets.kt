/*
 * Side B – an eight-track portastudio for Android
 * Copyright (C) 2026 Jon Solberg
 * Licensed under the GNU General Public License v3 or later. See the LICENSE file for details.
 */
package se.jonsolberg.sideb.ui

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.RadialGradient
import android.graphics.Shader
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
    var TRACK = IntArray(8)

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
            TRACK = intArrayOf(c(0xFFFF6B6B), c(0xFFFFB84D), c(0xFF2EC4B6), c(0xFF9B8CFF), c(0xFFF472D0), c(0xFFA3E635), c(0xFF38BDF8), c(0xFFFF9E7A))
        } else {
            BG = c(0xFFEEF1F6); PANEL = c(0xFFFFFFFF); PANEL2 = c(0xFFE4E9F1); LINE = c(0xFFC9D1DD)
            TEXT = c(0xFF161A22); DIM = c(0xFF5E6775)
            ACCENT = c(0xFFE0306F); REC = c(0xFFE02828); PLAY = c(0xFF1FA35C); YELLOW = c(0xFFE8B100); BLUE = c(0xFF1E88C7)
            LCD = c(0xFF13202A); LCD_TEXT = c(0xFF5CF2D6)
            SLOT = c(0xFFD3D9E3); INK = c(0xFF11141A); CAP = c(0xFF3A4252); LANE_ALT = c(0xFFF5F7FA)
            RULER = c(0xFFE4E9F1); TRANSPORT = c(0xFFE4E9F1); MASTER = c(0xFFF4F6FA)
            REC_DIM = c(0xFFD06070); CLIP_OFF = c(0xFFD3D9E3)
            TRACK = intArrayOf(c(0xFFE5484D), c(0xFFE08A00), c(0xFF12A594), c(0xFF6E5BEF), c(0xFFD6409F), c(0xFF5D9E0F), c(0xFF0B87C6), c(0xFFE2683C))
        }
    }

    fun isDark(c: Int): Boolean {
        val r = (c shr 16) and 0xFF; val g = (c shr 8) and 0xFF; val b = c and 0xFF
        return 0.299 * r + 0.587 * g + 0.114 * b < 140
    }

    /** Scales a colour towards black (f < 1) or white (f > 1). */
    fun shade(c: Int, f: Float): Int {
        fun ch(v: Int) = (if (f <= 1f) v * f else v + (255 - v) * (f - 1f)).roundToInt().coerceIn(0, 255)
        return (c and 0xFF000000.toInt()) or (ch((c shr 16) and 0xFF) shl 16) or (ch((c shr 8) and 0xFF) shl 8) or ch(c and 0xFF)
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
    /** Height of the control in dp (the knob grows with it). */
    var heightDp = 62f
    /** Optional printed scale: labels at the start, the middle and the end of the travel. */
    var scaleLabels: Array<String>? = null
    private var shaderKey = 0f
    private var skirtShader: Shader? = null
    private var capShader: Shader? = null

    fun setValue(v: Float) {
        value = v
        norm = toNorm(v).coerceIn(0f, 1f)
        invalidate()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        setMeasuredDimension(w, dp(heightDp).roundToInt())
    }

    override fun onDraw(c: Canvas) {
        val big = heightDp > 70f
        val labelH = dp(if (big) 15f else 12f)
        val topPad = dp(if (scaleLabels != null) 10f else 2f)
        val size = min(width.toFloat() - dp(4f), height - labelH - topPad - dp(1f))
        val cx = width / 2f
        val cy = topPad + size / 2
        val r = size / 2 - dp(1f)
        // Printed scale: small dots around the travel
        paint.style = Paint.Style.FILL
        paint.color = Pal.withAlpha(Pal.DIM, 0.7f)
        val dots = if (big) 13 else 11
        for (i in 0 until dots) {
            val a = Math.toRadians(135.0 + 270.0 * i / (dots - 1))
            val mid = i == (dots - 1) / 2 && bipolar
            c.drawCircle(cx + (cos(a) * r).toFloat(), cy + (sin(a) * r).toFloat(), dp(if (mid) 1.5f else 0.9f), paint)
        }
        // Value arc
        val ar = r - dp(3f)
        arc.set(cx - ar, cy - ar, cx + ar, cy + ar)
        paint.style = Paint.Style.STROKE
        paint.strokeCap = Paint.Cap.ROUND
        paint.strokeWidth = dp(if (big) 3f else 2.5f)
        paint.color = Pal.withAlpha(Pal.LINE, 0.8f)
        c.drawArc(arc, 135f, 270f, false, paint)
        paint.color = color
        if (bipolar) c.drawArc(arc, 270f, (norm - 0.5f) * 270f, false, paint)
        else c.drawArc(arc, 135f, norm * 270f, false, paint)
        // The knob: a shadow, a skirt and a domed cap, lit from above
        val kr = ar - dp(if (big) 6f else 3.5f)
        if (kr <= 0f) return
        if (shaderKey != kr + cx * 1000 + cy) {
            shaderKey = kr + cx * 1000 + cy
            skirtShader = LinearGradient(0f, cy - kr, 0f, cy + kr, KNOB_HI, KNOB_LO, Shader.TileMode.CLAMP)
            capShader = RadialGradient(cx - kr * 0.25f, cy - kr * 0.35f, kr * 1.1f, CAP_HI, CAP_LO, Shader.TileMode.CLAMP)
        }
        paint.style = Paint.Style.FILL
        paint.color = Pal.withAlpha(0xFF000000.toInt(), if (Pal.dark) 0.45f else 0.22f)
        c.drawCircle(cx, cy + dp(1.5f), kr + dp(0.5f), paint)
        paint.color = 0xFF000000.toInt()
        paint.shader = skirtShader
        c.drawCircle(cx, cy, kr, paint)
        paint.shader = null
        if (big) {
            // knurled edge on the big wheel
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = dp(1f)
            paint.color = Pal.withAlpha(0xFF000000.toInt(), 0.35f)
            val rot = norm * 270.0
            for (i in 0 until 48) {
                val a = Math.toRadians(rot + i * 7.5)
                val ca = cos(a).toFloat(); val sa = sin(a).toFloat()
                c.drawLine(cx + ca * kr * 0.84f, cy + sa * kr * 0.84f, cx + ca * (kr - dp(0.5f)), cy + sa * (kr - dp(0.5f)), paint)
            }
            paint.style = Paint.Style.FILL
        }
        val capR = kr * (if (big) 0.74f else 0.78f)
        paint.color = 0xFF000000.toInt()
        paint.shader = capShader
        c.drawCircle(cx, cy, capR, paint)
        paint.shader = null
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = dp(0.8f)
        paint.color = Pal.withAlpha(0xFF000000.toInt(), 0.4f)
        c.drawCircle(cx, cy, capR, paint)
        // Pointer: a white line from the cap out over the skirt
        val ang = Math.toRadians(135.0 + norm * 270.0)
        paint.strokeWidth = dp(if (big) 2.5f else 1.8f)
        paint.color = if (dragging) color else 0xFFF4F6FA.toInt()
        c.drawLine(cx + (cos(ang) * kr * 0.3).toFloat(), cy + (sin(ang) * kr * 0.3).toFloat(),
            cx + (cos(ang) * (kr - dp(1.5f))).toFloat(), cy + (sin(ang) * (kr - dp(1.5f))).toFloat(), paint)
        // Scale labels
        scaleLabels?.let { sl ->
            text.textSize = dp(8.5f)
            text.color = Pal.DIM
            text.typeface = Typeface.DEFAULT
            if (sl.size >= 3) c.drawText(sl[1], cx, topPad - dp(2.5f), text)
            text.textAlign = Paint.Align.RIGHT
            c.drawText(sl[0], cx - r * 0.72f, cy + r * 0.72f + dp(10f), text)
            text.textAlign = Paint.Align.LEFT
            c.drawText(sl[sl.size - 1], cx + r * 0.72f, cy + r * 0.72f + dp(10f), text)
            text.textAlign = Paint.Align.CENTER
        }
        text.textSize = dp(if (big) 10.5f else 9f)
        text.typeface = if (big) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
        text.color = if (dragging) Pal.TEXT else Pal.DIM
        val s = if (dragging) format(value) else label
        val tw = text.measureText(s)
        if (tw > width - dp(2f)) text.textSize = text.textSize * (width - dp(2f)) / tw
        c.drawText(s, cx, height - dp(3f), text)
    }

    companion object {
        // Charcoal knobs with a light pointer read well on both the dark and the light desk.
        private val KNOB_HI = 0xFF525B6B.toInt()
        private val KNOB_LO = 0xFF181C23.toInt()
        private val CAP_HI = 0xFF656F82.toInt()
        private val CAP_LO = 0xFF262B34.toInt()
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

    private var capShader: Shader? = null
    private var capKey = 0

    override fun onDraw(c: Canvas) {
        val cx = width * 0.5f
        val y0 = top; val y1 = bottom
        // Printed scale: ticks on both sides, figures on the left when there's room
        val labels = width > dp(50f)
        t.textSize = dp(7.5f)
        t.textAlign = Paint.Align.RIGHT
        p.strokeWidth = dp(1f)
        for (mark in floatArrayOf(6f, 0f, -6f, -12f, -24f, -40f, -60f)) {
            val y = y1 - dbToNorm(mark) * (y1 - y0)
            val zero = mark == 0f
            p.color = if (zero) Pal.DIM else Pal.LINE
            val len = dp(if (zero) 6f else 4f)
            c.drawLine(cx - dp(7f) - len, y, cx - dp(7f), y, p)
            c.drawLine(cx + dp(7f), y, cx + dp(7f) + len, y, p)
            if (labels) {
                t.color = if (zero) Pal.TEXT else Pal.DIM
                t.typeface = if (zero) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
                val s = when { mark <= -60f -> "∞"; mark > 0f -> "+6"; else -> "${(-mark).roundToInt()}" }
                c.drawText(s, cx - dp(15f), y + dp(2.6f), t)
            }
        }
        t.textAlign = Paint.Align.CENTER
        t.typeface = Typeface.DEFAULT
        // Slot: a dark recess with a lit lower lip
        p.color = Pal.SLOT
        rect.set(cx - dp(2.5f), y0 - dp(2f), cx + dp(2.5f), y1 + dp(2f))
        c.drawRoundRect(rect, dp(2.5f), dp(2.5f), p)
        p.style = Paint.Style.STROKE
        p.strokeWidth = dp(0.8f)
        p.color = Pal.withAlpha(if (Pal.dark) 0xFFFFFFFF.toInt() else 0xFF000000.toInt(), 0.08f)
        c.drawRoundRect(rect, dp(2.5f), dp(2.5f), p)
        p.style = Paint.Style.FILL
        val y = y1 - norm * (y1 - y0)
        // Cap: shadow, then a ridged body with the track colour across the middle
        val hw = dp(14f); val hh = dp(10f)
        p.color = Pal.withAlpha(0xFF000000.toInt(), if (Pal.dark) 0.5f else 0.25f)
        rect.set(cx - hw, y - hh + dp(2f), cx + hw, y + hh + dp(2.5f))
        c.drawRoundRect(rect, dp(3f), dp(3f), p)
        val key = (hh * 1000).toInt() + Pal.CAP
        if (capShader == null || capKey != key) {
            capKey = key
            val base = Pal.CAP
            capShader = LinearGradient(0f, -hh, 0f, hh,
                intArrayOf(Pal.shade(base, 1.18f), Pal.shade(base, 0.92f), Pal.shade(base, 0.62f), Pal.shade(base, 0.9f), Pal.shade(base, 0.72f)),
                floatArrayOf(0f, 0.42f, 0.5f, 0.58f, 1f), Shader.TileMode.CLAMP)
        }
        c.save()
        c.translate(0f, y)
        p.color = 0xFF000000.toInt()
        p.shader = capShader
        rect.set(cx - hw, -hh, cx + hw, hh)
        c.drawRoundRect(rect, dp(3f), dp(3f), p)
        p.shader = null
        // fine grip ridges
        p.color = Pal.withAlpha(0xFF000000.toInt(), 0.18f)
        for (k in intArrayOf(-2, -1, 1, 2)) {
            val ry = k * dp(3.6f)
            c.drawRect(cx - hw + dp(2f), ry - dp(0.5f), cx + hw - dp(2f), ry + dp(0.5f), p)
        }
        p.color = if (dragging) Pal.shade(color, 1.25f) else color
        c.drawRect(cx - hw + dp(1.5f), -dp(1.2f), cx + hw - dp(1.5f), dp(1.2f), p)
        if (dragging) {
            p.style = Paint.Style.STROKE
            p.strokeWidth = dp(1.5f)
            p.color = Pal.ACCENT
            c.drawRoundRect(rect, dp(3f), dp(3f), p)
            p.style = Paint.Style.FILL
        }
        c.restore()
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

/**
 * Draws a mixer-style push button: a square-ish cap sitting in a cut-out in the panel, with a
 * visible side so it looks raised, a face lit from above, and a backlit face with a soft glow when
 * it's on. Pressing it sinks the cap into the panel.
 */
class KeyPainter(private val view: View) {
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val box = RectF()
    private var shader: Shader? = null
    private var key = 0L

    /** How far the face moves down when pressed, so the label can follow it. */
    fun sink(pressed: Boolean) = if (pressed) 1.5f * view.context.resources.displayMetrics.density else 0f

    fun draw(c: Canvas, r: RectF, radius: Float, base: Int, pressed: Boolean, lit: Boolean = false) {
        val d = view.context.resources.displayMetrics.density
        val travel = 2f * d
        p.shader = null
        p.style = Paint.Style.FILL
        // the cut-out in the panel
        p.color = Pal.withAlpha(0xFF000000.toInt(), if (Pal.dark) 0.55f else 0.2f)
        box.set(r.left - 1f * d, r.top - 1f * d, r.right + 1f * d, r.bottom + 1f * d)
        c.drawRoundRect(box, radius + d, radius + d, p)
        // the side of the cap, seen below the face
        val sink = sink(pressed)
        val faceBottom = r.bottom - travel + sink
        if (!pressed) {
            p.color = Pal.shade(base, 0.55f)
            box.set(r.left, r.top + travel, r.right, r.bottom)
            c.drawRoundRect(box, radius, radius, p)
        }
        // the face
        box.set(r.left, r.top + sink, r.right, faceBottom)
        val hi: Int; val lo: Int
        // lit caps are shaded exactly like unlit ones, just in their colour
        if (lit && pressed) { hi = Pal.shade(base, 0.86f); lo = Pal.shade(base, 0.92f) }
        else if (lit) { hi = Pal.shade(base, 1.12f); lo = Pal.shade(base, 0.9f) }
        else if (pressed) { hi = Pal.shade(base, 0.86f); lo = Pal.shade(base, 0.92f) }
        else { hi = Pal.shade(base, if (Pal.dark) 1.28f else 1.06f); lo = Pal.shade(base, if (Pal.dark) 0.98f else 0.95f) }
        val k = (box.top.toLong() shl 48) xor (box.bottom.toLong() shl 32) xor (hi.toLong() shl 16) xor lo.toLong()
        if (shader == null || k != key) {
            key = k
            shader = LinearGradient(0f, box.top, 0f, box.bottom, hi, lo, Shader.TileMode.CLAMP)
        }
        p.color = 0xFF000000.toInt() // opaque: a shader is drawn with the paint's alpha
        p.shader = shader
        c.drawRoundRect(box, radius, radius, p)
        p.shader = null
        // bevel: a light top edge and a fine dark outline
        p.style = Paint.Style.STROKE
        p.strokeWidth = 1f * d
        p.color = Pal.withAlpha(0xFF000000.toInt(), if (Pal.dark) 0.55f else 0.18f)
        c.drawRoundRect(box, radius, radius, p)
        p.color = Pal.withAlpha(0xFFFFFFFF.toInt(), if (lit) 0.3f else if (Pal.dark) 0.14f else 0.8f)
        p.strokeWidth = 1.2f * d
        val inset = 0.9f * d
        c.drawLine(box.left + radius, box.top + inset, box.right - radius, box.top + inset, p)
        p.style = Paint.Style.FILL
    }
}

/** Toggle/push button drawn as a shaded key to match the desk. */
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
    private val keys = KeyPainter(this)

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
        val inset = dp(3f)
        r.set(inset, inset, width - inset, height - inset)
        val lit = checked && (!blink || (SystemClock.uptimeMillis() / 350) % 2 == 0L)
        keys.draw(c, r, dp(3.5f), if (lit) onColor else Pal.PANEL2, isPressed, lit)
        c.translate(0f, keys.sink(isPressed) - dp(1f)) // keep the label centred on the face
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
    private val keys = KeyPainter(this)

    init { isClickable = true; isFocusable = true; isHapticFeedbackEnabled = true }

    override fun setPressed(pressed: Boolean) { super.setPressed(pressed); invalidate() }

    override fun onDraw(c: Canvas) {
        val inset = dp(3f)
        r.set(inset, inset, width - inset, height - inset)
        val on = lit && (!blink || (SystemClock.uptimeMillis() / 300) % 2 == 0L)
        p.style = Paint.Style.FILL
        // the same keys as the desk buttons: lit means the whole cap lights up in its colour
        val litColor = when (kind) { Kind.REC -> Pal.REC; Kind.PLAY -> Pal.PLAY; else -> Pal.ACCENT }
        keys.draw(c, r, dp(3.5f), if (on) litColor else Pal.PANEL2, isPressed, on)
        c.translate(0f, keys.sink(isPressed) - dp(1f))
        p.color = when {
            on -> if (Pal.isDark(litColor)) 0xFFFFFFFF.toInt() else Pal.INK
            kind == Kind.REC -> Pal.REC_DIM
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

/**
 * The tab at the edge of the channel strips that flips the desk between strips 1–4 and 5–8: a tall
 * key with an arrow and the bank it leads to, so it's plain there are more strips.
 */
class BankTab(ctx: Context) : View(ctx) {
    /** 0 when strips 1–4 show (the tab leads to 5–8), 1 when 5–8 show. */
    var bank = 0
        set(v) { field = v; invalidate() }
    private val keys = KeyPainter(this)
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val t = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER; typeface = Typeface.DEFAULT_BOLD }
    private val r = RectF()
    private val path = Path()

    init { isClickable = true; isFocusable = true }

    override fun setPressed(pressed: Boolean) { super.setPressed(pressed); invalidate() }

    override fun onDraw(c: Canvas) {
        val inset = dp(2f)
        r.set(inset, inset, width - inset, height - inset)
        keys.draw(c, r, dp(4f), Pal.PANEL2, isPressed)
        c.translate(0f, keys.sink(isPressed) - dp(1f))
        val cx = width / 2f
        val cy = height / 2f
        // arrow pointing to the other bank
        p.color = Pal.TEXT
        p.style = Paint.Style.FILL
        val s = dp(5f)
        path.reset()
        if (bank == 0) { path.moveTo(cx - s * 0.6f, cy - s); path.lineTo(cx + s * 0.6f, cy); path.lineTo(cx - s * 0.6f, cy + s) }
        else { path.moveTo(cx + s * 0.6f, cy - s); path.lineTo(cx - s * 0.6f, cy); path.lineTo(cx + s * 0.6f, cy + s) }
        path.close()
        c.drawPath(path, p)
        // the other bank's numbers, written along the tab, above and below the arrow
        t.textSize = dp(10f)
        t.color = Pal.DIM
        val label = if (bank == 0) "5–8" else "1–4"
        for (y in floatArrayOf(cy - dp(60f), cy + dp(60f))) {
            c.save()
            c.rotate(90f, cx, y)
            c.drawText(label, cx, y + dp(3.5f), t)
            c.restore()
        }
    }
}
