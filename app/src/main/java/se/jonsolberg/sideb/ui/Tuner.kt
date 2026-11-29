/*
 * Side B – a four-track portastudio for Android
 * Copyright (C) 2026 Jon Solberg
 * Licensed under the GNU General Public License v3 or later. See the LICENSE file for details.
 */
package se.jonsolberg.sideb.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import android.view.View
import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.roundToInt

/** YIN pitch detection (de Cheveigné & Kawahara), tuned for instruments from about 40 Hz to 1.3 kHz. */
object Pitch {
    private const val W = 2048
    private val d = FloatArray(1300)

    /** Returns the fundamental in Hz, or null when there's no clear pitch. [x] needs W + sr/40 samples. */
    fun detect(x: FloatArray, sr: Int): Float? {
        val tauMin = sr / 1300
        val tauMax = minOf(sr / 40, d.size - 1, x.size - W - 1)
        var rms = 0f
        for (i in 0 until W) rms += x[i] * x[i]
        if (rms / W < 1e-6f) return null // too quiet
        d[0] = 1f
        var running = 0f
        var tau = 1
        var found = -1
        while (tau <= tauMax) {
            var sum = 0f
            for (i in 0 until W) { val dd = x[i] - x[i + tau]; sum += dd * dd }
            running += sum
            d[tau] = if (running > 0f) sum * tau / running else 1f
            if (tau > tauMin + 1 && found < 0 && d[tau - 1] < 0.12f && d[tau - 1] <= d[tau] && d[tau - 1] <= d[tau - 2]) {
                found = tau - 1
                break
            }
            tau++
        }
        if (found < 0) return null
        // Parabolic interpolation around the minimum
        val t = found
        val a = d[t - 1]; val b = d[t]; val c = d[t + 1]
        val den = a + c - 2 * b
        val shift = if (abs(den) > 1e-9f) (a - c) / (2 * den) else 0f
        val period = t + shift
        return sr / period
    }

    private val names = arrayOf("C", "C♯", "D", "D♯", "E", "F", "F♯", "G", "G♯", "A", "A♯", "B")

    /** Note name, octave and cents off for a frequency, with A4 = [a4]. */
    fun note(hz: Float, a4: Float = 440f): Triple<String, Int, Float> {
        val midi = 69 + 12 * ln(hz / a4) / ln(2f)
        val n = midi.roundToInt()
        val cents = (midi - n) * 100
        return Triple(names[Math.floorMod(n, 12)], n / 12 - 1, cents)
    }
}

/** Big note name with a cents meter. */
class TunerView(ctx: Context) : View(ctx) {
    var hz: Float? = null
        set(v) { field = v; invalidate() }
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val t = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        setMeasuredDimension(MeasureSpec.getSize(widthMeasureSpec), dp(200f).roundToInt())
    }

    override fun onDraw(c: Canvas) {
        val w = width.toFloat()
        val f = hz
        val (name, oct, cents) = if (f != null) Pitch.note(f) else Triple("–", 0, 0f)
        val inTune = f != null && abs(cents) < 3f
        t.typeface = Typeface.DEFAULT_BOLD
        t.textSize = dp(64f)
        t.color = when { f == null -> Pal.DIM; inTune -> Pal.PLAY; else -> Pal.TEXT }
        c.drawText(name, w / 2, dp(80f), t)
        if (f != null) {
            t.textSize = dp(16f); t.typeface = Typeface.DEFAULT; t.color = Pal.DIM
            c.drawText(String.format("%d · %.1f Hz · %+.0f cent", oct, f, cents), w / 2, dp(108f), t)
        }
        // meter
        val y = dp(150f)
        val left = dp(16f); val right = w - dp(16f)
        p.color = Pal.LINE; p.strokeWidth = dp(2f)
        c.drawLine(left, y, right, y, p)
        for (k in -50..50 step 10) {
            val x = left + (k + 50) / 100f * (right - left)
            val h = if (k == 0) dp(14f) else dp(7f)
            p.color = if (k == 0) Pal.PLAY else Pal.LINE
            c.drawLine(x, y - h, x, y + h, p)
        }
        if (f != null) {
            val x = left + (cents.coerceIn(-50f, 50f) + 50) / 100f * (right - left)
            p.color = if (inTune) Pal.PLAY else Pal.ACCENT
            p.strokeWidth = dp(4f)
            c.drawLine(x, y - dp(22f), x, y + dp(22f), p)
        }
        t.textSize = dp(11f); t.color = Pal.DIM
        c.drawText("♭", left + dp(6f), y + dp(34f), t)
        c.drawText("♯", right - dp(6f), y + dp(34f), t)
    }
}
