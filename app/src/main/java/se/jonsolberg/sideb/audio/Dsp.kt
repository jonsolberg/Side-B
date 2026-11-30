/*
 * Side B – an eight-track portastudio for Android
 * Copyright (C) 2026 Jon Solberg
 *
 * This program is free software: you can redistribute it and/or modify it under the terms of the
 * GNU General Public License as published by the Free Software Foundation, either version 3 of the
 * License, or (at your option) any later version. See the LICENSE file for details.
 */
package se.jonsolberg.sideb.audio

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

fun dbToGain(db: Float): Float = if (db <= -60f) 0f else 10f.pow(db / 20f)

/** RBJ biquad, transposed direct form II. */
class Biquad {
    private var b0 = 1f; private var b1 = 0f; private var b2 = 0f
    private var a1 = 0f; private var a2 = 0f
    private var z1 = 0f; private var z2 = 0f
    var flat = true
        private set

    fun reset() { z1 = 0f; z2 = 0f }

    private fun set(b0: Double, b1: Double, b2: Double, a0: Double, a1: Double, a2: Double) {
        this.b0 = (b0 / a0).toFloat(); this.b1 = (b1 / a0).toFloat(); this.b2 = (b2 / a0).toFloat()
        this.a1 = (a1 / a0).toFloat(); this.a2 = (a2 / a0).toFloat()
    }

    fun lowShelf(sr: Int, freq: Double, gainDb: Float) {
        flat = abs(gainDb) < 0.05f
        val a = 10.0.pow(gainDb / 40.0)
        val w = 2 * PI * freq / sr
        val cw = cos(w); val sw = sin(w)
        val alpha = sw / 2 * sqrt(2.0) // shelf slope 1
        val sa = 2 * sqrt(a) * alpha
        set(
            a * ((a + 1) - (a - 1) * cw + sa), 2 * a * ((a - 1) - (a + 1) * cw), a * ((a + 1) - (a - 1) * cw - sa),
            (a + 1) + (a - 1) * cw + sa, -2 * ((a - 1) + (a + 1) * cw), (a + 1) + (a - 1) * cw - sa
        )
    }

    fun highShelf(sr: Int, freq: Double, gainDb: Float) {
        flat = abs(gainDb) < 0.05f
        val a = 10.0.pow(gainDb / 40.0)
        val w = 2 * PI * freq / sr
        val cw = cos(w); val sw = sin(w)
        val alpha = sw / 2 * sqrt(2.0)
        val sa = 2 * sqrt(a) * alpha
        set(
            a * ((a + 1) + (a - 1) * cw + sa), -2 * a * ((a - 1) + (a + 1) * cw), a * ((a + 1) + (a - 1) * cw - sa),
            (a + 1) - (a - 1) * cw + sa, 2 * ((a - 1) - (a + 1) * cw), (a + 1) - (a - 1) * cw - sa
        )
    }

    fun peak(sr: Int, freq: Double, q: Double, gainDb: Float) {
        flat = abs(gainDb) < 0.05f
        val a = 10.0.pow(gainDb / 40.0)
        val w = 2 * PI * freq / sr
        val alpha = sin(w) / (2 * q)
        val cw = cos(w)
        set(1 + alpha * a, -2 * cw, 1 - alpha * a, 1 + alpha / a, -2 * cw, 1 - alpha / a)
    }

    fun highPass(sr: Int, freq: Double) {
        flat = false
        val w = 2 * PI * freq / sr
        val cw = cos(w)
        val alpha = sin(w) / (2 * 0.7071)
        set((1 + cw) / 2, -(1 + cw), (1 + cw) / 2, 1 + alpha, -2 * cw, 1 - alpha)
    }

    fun process(x: Float): Float {
        val y = b0 * x + z1
        z1 = b1 * x - a1 * y + z2
        z2 = b2 * x - a2 * y
        return y
    }

    fun processBlock(buf: FloatArray, n: Int) {
        if (flat) return
        var lz1 = z1; var lz2 = z2
        for (i in 0 until n) {
            val x = buf[i]
            val y = b0 * x + lz1
            lz1 = b1 * x - a1 * y + lz2
            lz2 = b2 * x - a2 * y
            buf[i] = y
        }
        // Flush denormals
        z1 = if (abs(lz1) < 1e-20f) 0f else lz1
        z2 = if (abs(lz2) < 1e-20f) 0f else lz2
    }
}

/** Per-channel processing: low cut, 3-band EQ (sweepable mid), and parameter caching. */
class StripDsp(private val sr: Int) {
    private val hp = Biquad()
    private val low = Biquad()
    private val mid = Biquad()
    private val high = Biquad()
    private var cLow = Float.NaN; private var cMid = Float.NaN; private var cMidF = Float.NaN
    private var cHigh = Float.NaN; private var cLowCut = false

    fun reset() { hp.reset(); low.reset(); mid.reset(); high.reset() }

    fun process(buf: FloatArray, n: Int, lowDb: Float, midDb: Float, midFreq: Float, highDb: Float, lowCut: Boolean) {
        if (lowDb != cLow) { low.lowShelf(sr, 100.0, lowDb); cLow = lowDb }
        if (midDb != cMid || midFreq != cMidF) { mid.peak(sr, midFreq.toDouble(), 0.9, midDb); cMid = midDb; cMidF = midFreq }
        if (highDb != cHigh) { high.highShelf(sr, 8000.0, highDb); cHigh = highDb }
        if (lowCut != cLowCut) { hp.highPass(sr, 80.0); hp.reset(); cLowCut = lowCut }
        if (lowCut) hp.processBlock(buf, n)
        low.processBlock(buf, n)
        mid.processBlock(buf, n)
        high.processBlock(buf, n)
    }
}

/** Classic Freeverb (Jezar at Dreampoint, public domain), scaled to the sample rate. */
class Reverb(sr: Int) {
    private class Comb(size: Int) {
        val buf = FloatArray(size); var idx = 0; var store = 0f
        fun process(x: Float, feedback: Float, damp1: Float, damp2: Float): Float {
            val out = buf[idx]
            store = out * damp2 + store * damp1
            if (abs(store) < 1e-20f) store = 0f
            buf[idx] = x + store * feedback
            if (++idx >= buf.size) idx = 0
            return out
        }
        fun clear() { buf.fill(0f); store = 0f }
    }

    private class AllPass(size: Int) {
        val buf = FloatArray(size); var idx = 0
        fun process(x: Float): Float {
            val b = buf[idx]
            val out = -x + b
            buf[idx] = x + b * 0.5f
            if (++idx >= buf.size) idx = 0
            return out
        }
        fun clear() = buf.fill(0f)
    }

    private val scale = sr / 44100.0
    private val combTunings = intArrayOf(1116, 1188, 1277, 1356, 1422, 1491, 1557, 1617)
    private val apTunings = intArrayOf(556, 441, 341, 225)
    private val spread = 23
    private val combL = combTunings.map { Comb((it * scale).roundToInt()) }
    private val combR = combTunings.map { Comb(((it + spread) * scale).roundToInt()) }
    private val apL = apTunings.map { AllPass((it * scale).roundToInt()) }
    private val apR = apTunings.map { AllPass(((it + spread) * scale).roundToInt()) }
    private val preDelay = FloatArray((0.02 * sr).roundToInt())
    private var preIdx = 0

    fun clear() {
        combL.forEach { it.clear() }; combR.forEach { it.clear() }
        apL.forEach { it.clear() }; apR.forEach { it.clear() }
        preDelay.fill(0f)
    }

    /**
     * Adds the wet signal of [input] (mono) to outL/outR.
     * size and tone are 0..1; level is a linear gain.
     */
    fun process(input: FloatArray, outL: FloatArray, outR: FloatArray, n: Int, size: Float, tone: Float, level: Float) {
        if (level <= 0f) return
        val feedback = size * 0.28f + 0.7f
        val damp = (1f - tone) * 0.4f
        val damp1 = damp; val damp2 = 1f - damp
        val wet = level * 3f
        for (i in 0 until n) {
            val delayed = preDelay[preIdx]
            preDelay[preIdx] = input[i]
            if (++preIdx >= preDelay.size) preIdx = 0
            val x = delayed * 0.015f
            var l = 0f; var r = 0f
            for (c in 0 until 8) {
                l += combL[c].process(x, feedback, damp1, damp2)
                r += combR[c].process(x, feedback, damp1, damp2)
            }
            for (a in 0 until 4) {
                l = apL[a].process(l)
                r = apR[a].process(r)
            }
            outL[i] += l * wet
            outR[i] += r * wet
        }
    }
}

/** Stereo tape-style delay with smoothed time changes, filtered feedback and optional ping-pong. */
class Delay(private val sr: Int) {
    private val size = sr * 2 + 1
    private val bufL = FloatArray(size)
    private val bufR = FloatArray(size)
    private var w = 0
    private var curDelay = -1f
    private var lpL = 0f; private var lpR = 0f

    fun clear() { bufL.fill(0f); bufR.fill(0f); lpL = 0f; lpR = 0f }

    private fun read(buf: FloatArray, d: Float): Float {
        var pos = w - d
        while (pos < 0) pos += size
        val i0 = pos.toInt()
        val frac = pos - i0
        val i1 = if (i0 + 1 >= size) 0 else i0 + 1
        return buf[i0] + (buf[i1] - buf[i0]) * frac
    }

    /**
     * Adds the wet delay of [input] (mono) to outL/outR. timeMs is the delay time,
     * feedback 0..0.95, tone 0..1 (dark..bright), level linear gain.
     */
    fun process(
        input: FloatArray, outL: FloatArray, outR: FloatArray, n: Int,
        timeMs: Float, feedback: Float, tone: Float, pingPong: Boolean, level: Float
    ) {
        val target = (timeMs.coerceIn(10f, 1990f) / 1000f * sr)
        if (curDelay < 0f) curDelay = target
        val cutoff = 800.0 * 2.0.pow(tone * 4.0) // 800 Hz .. 12.8 kHz
        val coef = (1.0 - exp(-2.0 * PI * cutoff / sr)).toFloat()
        val fb = feedback.coerceIn(0f, 0.95f)
        for (i in 0 until n) {
            curDelay += (target - curDelay) * 0.0005f
            val dl = read(bufL, curDelay)
            val dr = read(bufR, curDelay)
            lpL += (dl - lpL) * coef
            lpR += (dr - lpR) * coef
            if (abs(lpL) < 1e-20f) lpL = 0f
            if (abs(lpR) < 1e-20f) lpR = 0f
            val x = input[i]
            if (pingPong) {
                bufL[w] = x + lpR * fb
                bufR[w] = lpL * fb
            } else {
                bufL[w] = x + lpL * fb
                bufR[w] = x + lpR * fb
            }
            if (++w >= size) w = 0
            if (level > 0f) {
                outL[i] += dl * level
                outR[i] += dr * level
            }
        }
    }
}

/** Short synthesized metronome clicks. */
class Click(sr: Int) {
    val accent: FloatArray
    val normal: FloatArray

    init {
        val len = (0.035 * sr).roundToInt()
        accent = FloatArray(len) { i -> (sin(2 * PI * 1760.0 * i / sr) * exp(-i / (0.006 * sr))).toFloat() }
        normal = FloatArray(len) { i -> (sin(2 * PI * 1175.0 * i / sr) * exp(-i / (0.005 * sr)) * 0.75).toFloat() }
    }
}

/** Delay sync divisions, in beats. Index 0 means free time in ms. */
object DelaySync {
    val beats = floatArrayOf(0f, 1f, 0.75f, 0.5f, 1f / 3f, 0.25f, 2f)
    val labels = arrayOf("ms", "1/4", "1/8.", "1/8", "1/8T", "1/16", "1/2")
}

/**
 * One-knob channel compressor: amount 0..1 lowers the threshold and raises the ratio together,
 * with automatic make-up gain. Feed-forward, peak-ish envelope.
 */
class Compressor(private val sr: Int) {
    private var env = 0f
    private val att = exp(-1.0 / (0.008 * sr)).toFloat()
    private val rel = exp(-1.0 / (0.15 * sr)).toFloat()

    fun reset() { env = 0f }

    fun process(buf: FloatArray, n: Int, amount: Float) {
        if (amount <= 0.01f) { env = 0f; return }
        val thrDb = -6f - 26f * amount
        val ratio = 1.5f + 6f * amount
        val makeup = dbToGain(-thrDb * (1f - 1f / ratio) * 0.5f)
        var e = env
        for (i in 0 until n) {
            val x = buf[i]
            val a = abs(x)
            e = if (a > e) att * e + (1 - att) * a else rel * e + (1 - rel) * a
            var g = 1f
            if (e > 1e-6f) {
                val lvl = 20f * kotlin.math.log10(e)
                if (lvl > thrDb) g = dbToGain((thrDb + (lvl - thrDb) / ratio) - lvl)
            }
            buf[i] = x * g * makeup
        }
        env = if (e < 1e-9f) 0f else e
    }
}

/** Stereo-linked brick-wall limiter for the master, ceiling -0.3 dBFS. */
class Limiter(sr: Int) {
    private var gain = 1f
    private val rel = (1.0 - exp(-1.0 / (0.12 * sr))).toFloat()
    private val ceiling = dbToGain(-0.3f)

    fun reset() { gain = 1f }

    fun process(l: FloatArray, r: FloatArray, n: Int) {
        var g = gain
        for (i in 0 until n) {
            val pk = maxOf(abs(l[i]), abs(r[i]))
            val need = if (pk * g > ceiling) ceiling / pk else 1f
            g = if (need < g) need else g + (1f - g) * rel
            l[i] *= g; r[i] *= g
        }
        gain = g
    }
}
