/*
 * Side B – an eight-track portastudio for Android
 * Copyright (C) 2026 Jon Solberg
 * Licensed under the GNU General Public License v3 or later. See the LICENSE file for details.
 *
 * The pitch detection and the reading logic are ported from Plektrum's tuner (github.com/jonsolberg/plektrum).
 */
package se.jonsolberg.sideb.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.os.SystemClock
import android.view.View
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.log10
import kotlin.math.log2
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/** Small in-place radix-2 FFT with cached tables. */
class Fft {
    var n = 0; private set
    lateinit var re: DoubleArray; private set
    lateinit var im: DoubleArray; private set
    private lateinit var rev: IntArray
    private lateinit var cs: DoubleArray
    private lateinit var sn: DoubleArray

    fun size(min: Int): Int {
        var size = 1
        while (size < min) size = size shl 1
        if (size != n) {
            n = size
            re = DoubleArray(size); im = DoubleArray(size)
            rev = IntArray(size)
            val bits = Integer.numberOfTrailingZeros(size)
            for (i in 0 until size) {
                var r = 0
                for (b in 0 until bits) r = r or (((i shr b) and 1) shl (bits - 1 - b))
                rev[i] = r
            }
            cs = DoubleArray(size / 2) { cos(2 * PI * it / size) }
            sn = DoubleArray(size / 2) { -sin(2 * PI * it / size) }
        }
        return size
    }

    fun run() {
        val size = n
        for (i in 0 until size) {
            val j = rev[i]
            if (j > i) { var t = re[i]; re[i] = re[j]; re[j] = t; t = im[i]; im[i] = im[j]; im[j] = t }
        }
        var len = 2
        while (len <= size) {
            val half = len shr 1
            val step = size / len
            var i = 0
            while (i < size) {
                var k = 0
                for (j in 0 until half) {
                    val wr = cs[k]; val wi = sn[k]
                    val a = i + j; val b = a + half
                    val xr = re[b] * wr - im[b] * wi
                    val xi = re[b] * wi + im[b] * wr
                    re[b] = re[a] - xr; im[b] = im[a] - xi
                    re[a] += xr; im[a] += xi
                    k += step
                }
                i += len
            }
            len = len shl 1
        }
    }
}

/**
 * McLeod pitch method (normalised square difference function), as in Plektrum. The autocorrelation is
 * computed with an FFT and the energy term with prefix sums.
 */
class Pitch {
    class Result(val freq: Float, val clarity: Float, val db: Float)

    private val fft = Fft()
    private var nsdf = DoubleArray(0)
    private var ps = DoubleArray(0)

    /** Returns null for silence; freq = 0 when there's sound but no clear pitch. */
    fun detect(x: FloatArray, sr: Int, minFreq: Float = 40f): Result? {
        val n = x.size
        var sum = 0.0
        for (v in x) sum += v * v
        val rms = sqrt(sum / n)
        val db = (20 * log10(rms + 1e-9)).toFloat()
        if (rms < GATE) return null
        val size = fft.size(2 * n)
        val re = fft.re; val im = fft.im
        re.fill(0.0); im.fill(0.0)
        for (i in 0 until n) re[i] = x[i].toDouble()
        fft.run()
        for (i in 0 until size) { re[i] = re[i] * re[i] + im[i] * im[i]; im[i] = 0.0 }
        fft.run() // power spectrum is real and even: a forward FFT gives N × the autocorrelation
        if (ps.size != n + 1) ps = DoubleArray(n + 1)
        for (i in 0 until n) ps[i + 1] = ps[i] + x[i] * x[i]
        val minLag = sr / 1500
        val maxLag = minOf((sr / minFreq).toInt(), n shr 1)
        if (nsdf.size < maxLag + 2) nsdf = DoubleArray(maxLag + 2)
        for (tau in minLag..maxLag + 1) {
            val m = ps[n - tau] + (ps[n] - ps[tau])
            nsdf[tau] = if (m > 0) 2 * (re[tau] / size) / m else 0.0
        }
        // highest peak between each positive-going and negative-going zero crossing
        val peaks = ArrayList<Int>()
        var tau = minLag
        while (tau < maxLag && nsdf[tau] > 0) tau++ // skip the zero-lag lobe
        var best = -1; var bestV = -1.0
        while (tau < maxLag) {
            if (nsdf[tau] > 0) {
                if (nsdf[tau] > bestV) { bestV = nsdf[tau]; best = tau }
            } else if (best >= 0) { peaks.add(best); best = -1; bestV = -1.0 }
            tau++
        }
        if (best >= 0) peaks.add(best)
        if (peaks.isEmpty()) return Result(0f, 0f, db)
        var top = 0.0
        for (p in peaks) if (nsdf[p] > top) top = nsdf[p]
        val k = peaks.first { nsdf[it] >= 0.9 * top }
        if (nsdf[k] < 0.65 || k < 1) return Result(0f, nsdf[k].toFloat(), db)
        val a = nsdf[k - 1]; val b = nsdf[k]; val c = nsdf[k + 1]
        val den = a - 2 * b + c
        val shift = if (den != 0.0) 0.5 * (a - c) / den else 0.0
        return Result((sr / (k + shift)).toFloat(), b.toFloat(), db)
    }

    companion object {
        /** RMS level below which the input counts as silence. */
        const val GATE = 0.006

        private val NAMES = arrayOf("C", "C♯", "D", "D♯", "E", "F", "F♯", "G", "G♯", "A", "A♯", "B")
        fun noteName(midi: Int) = NAMES[Math.floorMod(midi, 12)]
        fun nearestMidi(hz: Float, a4: Float) = (69 + 12 * log2(hz / a4)).roundToInt()
        fun freqOf(midi: Int, a4: Float) = a4 * 2f.pow((midi - 69) / 12f)
        fun cents(hz: Float, midi: Int, a4: Float) = 1200 * log2(hz / freqOf(midi, a4))
    }
}

/**
 * Turns raw detections into a steady reading, like Plektrum: a median over the last readings,
 * a new note only once four readings agree, and the last reading held for a while as a note fades.
 */
class TunerReading {
    var a4 = 440f
    private val freqs = ArrayList<Float>()
    private var pending = ArrayList<Float>()
    var hasSig = false; private set
    var freq = 0f; private set
    private var lastAt = 0L

    fun reset() { freqs.clear(); pending.clear(); hasSig = false }

    /** Feed one detection. Returns true when the reading changed. */
    fun feed(r: Pitch.Result?): Boolean {
        val now = SystemClock.uptimeMillis()
        if (r == null || r.freq <= 0f || r.clarity < 0.8f) {
            // the note is fading: hold the last reading, then show "no signal"
            if (hasSig && now - lastAt > HOLD_MS) { hasSig = false; freqs.clear(); pending.clear(); return true }
            return false
        }
        val f = r.freq
        if (freqs.isNotEmpty()) {
            val med = median(freqs)
            val c2 = 1200 * log2(f / med)
            if (abs(c2) > 60) {
                // a different note: only switch once a few readings agree (a new string, not a glitch)
                pending = ArrayList(pending.filter { abs(1200 * log2(f / it)) < 40 })
                pending.add(f)
                if (pending.size < 4) return false
                freqs.clear(); freqs.addAll(pending); pending.clear()
            } else pending.clear()
        }
        freqs.add(f)
        if (freqs.size > 11) freqs.removeAt(0)
        freq = median(freqs)
        lastAt = now
        hasSig = true
        return true
    }

    private fun median(a: List<Float>): Float = a.sorted()[a.size / 2]

    companion object { const val HOLD_MS = 2500L }
}

/** Arc gauge from −50 to +50 cent with a damped needle, the note, the frequency and a hint. */
class TunerView(ctx: Context) : View(ctx) {
    var reading: TunerReading? = null
    var level = -90f
    var hintTuneUp = "Tune up"
    var hintTuneDown = "Tune down"
    var hintInTune = "In tune"
    var hintListen = "Play a string"
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val t = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER }
    private val oval = RectF()
    private var smooth = 0f
    private var disp = 0f
    private var lastFrame = 0L
    private var hadSig = false

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        setMeasuredDimension(w, (dp(20f) + minOf(w * 0.42f, dp(150f)) + dp(100f)).roundToInt())
    }

    override fun onDraw(c: Canvas) {
        val now = SystemClock.uptimeMillis()
        val dt = if (lastFrame == 0L) 0f else ((now - lastFrame) / 1000f).coerceAtMost(0.05f)
        lastFrame = now
        val r = reading
        val live = r != null && r.hasSig
        var midi = 0; var cents = 0f
        if (live && r != null) {
            midi = Pitch.nearestMidi(r.freq, r.a4)
            cents = Pitch.cents(r.freq, midi, r.a4)
            if (!hadSig) smooth = cents // first reading: no swing in from the old position
            // smoothed pitch (time constant ≈ 0.2 s) and damped needle (≈ 0.09 s), as in Plektrum
            smooth += (cents - smooth) * (1 - exp(-dt / 0.2f))
            disp += (smooth.coerceIn(-55f, 55f) - disp) * (1 - exp(-dt / 0.09f))
        }
        hadSig = live
        val shown = if (abs(smooth - cents) < 30) smooth else cents
        val a = abs(shown)
        val inTune = live && a < 3f
        val close = live && a < 10f
        val stateColor = when { !live -> Pal.DIM; inTune -> Pal.PLAY; close -> Pal.YELLOW; else -> Pal.ACCENT }

        val w = width.toFloat()
        val cx = w / 2
        val rad = minOf(w * 0.42f, dp(150f))
        val cy = dp(20f) + rad
        oval.set(cx - rad, cy - rad, cx + rad, cy + rad)
        // scale: −50 … +50 cent over ±65°
        val sweep = 130f
        p.style = Paint.Style.STROKE
        p.strokeCap = Paint.Cap.ROUND
        p.strokeWidth = dp(6f)
        p.color = Pal.LINE
        c.drawArc(oval, 270f - sweep / 2, sweep, false, p)
        // in-tune zone (±3 cent)
        p.color = Pal.withAlpha(Pal.PLAY, if (inTune) 0.9f else 0.45f)
        c.drawArc(oval, 270f - 3f / 50f * sweep / 2, 3f / 50f * sweep, false, p)
        // ticks every 10 cent
        p.strokeWidth = dp(1.5f)
        for (k in -50..50 step 10) {
            val ang = Math.toRadians((270.0 + k / 50.0 * sweep / 2))
            val r0 = rad - dp(if (k == 0) 22f else 14f); val r1 = rad - dp(8f)
            p.color = if (k == 0) Pal.TEXT else Pal.DIM
            c.drawLine(cx + (cos(ang) * r0).toFloat(), cy + (sin(ang) * r0).toFloat(), cx + (cos(ang) * r1).toFloat(), cy + (sin(ang) * r1).toFloat(), p)
        }
        // needle
        // needle: a segment along the scale, so the note can sit in the middle of the gauge
        val na = Math.toRadians(270.0 + (if (live) disp else 0f) / 50.0 * sweep / 2)
        p.color = if (live) stateColor else Pal.withAlpha(Pal.DIM, 0.5f)
        p.strokeWidth = dp(4f)
        val n0 = rad * 0.6f; val n1 = rad + dp(6f)
        c.drawLine(cx + (cos(na) * n0).toFloat(), cy + (sin(na) * n0).toFloat(), cx + (cos(na) * n1).toFloat(), cy + (sin(na) * n1).toFloat(), p)
        p.style = Paint.Style.FILL

        // note, octave and cents
        t.typeface = Typeface.DEFAULT_BOLD
        t.textSize = dp(56f)
        t.color = if (live) (if (inTune) Pal.PLAY else Pal.TEXT) else Pal.withAlpha(Pal.DIM, 0.5f)
        val noteY = cy - rad * 0.1f
        c.drawText(if (live) Pitch.noteName(midi) else "–", cx, noteY, t)
        if (live && r != null) {
            t.typeface = Typeface.DEFAULT
            t.textSize = dp(13f); t.color = Pal.DIM
            c.drawText("${midi / 12 - 1}", cx + dp(36f), noteY - dp(30f), t)
            t.textSize = dp(18f); t.color = stateColor; t.typeface = Typeface.DEFAULT_BOLD
            val sign = if (shown > 0.05f) "+" else if (shown < -0.05f) "−" else "±"
            c.drawText(String.format("%s%.1f cent", sign, abs(shown)), cx, cy + dp(34f), t)
            t.typeface = Typeface.DEFAULT; t.textSize = dp(13f); t.color = Pal.DIM
            c.drawText(String.format("%.2f Hz → %.2f Hz", r.freq, Pitch.freqOf(midi, r.a4)), cx, cy + dp(54f), t)
        }
        t.textSize = dp(15f); t.typeface = Typeface.DEFAULT_BOLD; t.color = stateColor
        val hint = when { !live -> hintListen; inTune -> "✓ $hintInTune"; shown < 0 -> "↑ $hintTuneUp"; else -> "↓ $hintTuneDown" }
        c.drawText(hint, cx, cy + dp(78f), t)
        // flat / sharp marks
        t.textSize = dp(20f); t.typeface = Typeface.DEFAULT
        t.color = if (live && !inTune && shown < 0) Pal.ACCENT else Pal.DIM
        c.drawText("♭", cx - rad * 0.95f, cy - rad * 0.25f, t)
        t.color = if (live && !inTune && shown > 0) Pal.ACCENT else Pal.DIM
        c.drawText("♯", cx + rad * 0.95f, cy - rad * 0.25f, t)
        // input level
        val lw = w * 0.6f
        val lx = cx - lw / 2; val ly = height - dp(6f)
        p.color = Pal.LINE
        c.drawRoundRect(lx, ly - dp(3f), lx + lw, ly, dp(2f), dp(2f), p)
        p.color = Pal.withAlpha(Pal.PLAY, 0.8f)
        c.drawRoundRect(lx, ly - dp(3f), lx + lw * ((level + 60f) / 50f).coerceIn(0f, 1f), ly, dp(2f), dp(2f), p)
        postInvalidateOnAnimation()
    }
}

