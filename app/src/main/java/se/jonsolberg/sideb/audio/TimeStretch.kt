/*
 * Side B – an eight-track portastudio for Android
 * Copyright (C) 2026 Jon Solberg
 * Licensed under the GNU General Public License v3 or later. See the LICENSE file for details.
 */
package se.jonsolberg.sideb.audio

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Offline time handling for sound on the tape: stretching a piece to a new length (keeping its pitch, or
 * like tape where pitch follows speed), finding the hits in it, and warping it so the hits land on a grid.
 */
object TimeStretch {
    private const val N = 2048          // WSOLA frame (≈ 43 ms at 48 kHz)
    private const val HS = N / 2        // synthesis hop
    private const val DELTA = 512       // how far a frame may slide to line up with the last one
    private val window = FloatArray(N) { (0.5 - 0.5 * cos(2 * PI * it / N)).toFloat() }

    /** Stretches [x] to exactly [outLen] samples. With [keepPitch] false it's a plain resample (tape style). */
    fun stretch(x: FloatArray, outLen: Int, keepPitch: Boolean = true): FloatArray {
        if (outLen <= 0) return FloatArray(0)
        if (x.isEmpty()) return FloatArray(outLen)
        if (!keepPitch || x.size < N * 2 || outLen < N * 2) return resample(x, outLen)
        if (x.size == outLen) return x.copyOf()
        val ha = HS * x.size.toDouble() / outLen   // analysis hop
        val out = FloatArray(outLen + N)
        val norm = FloatArray(outLen + N)
        var prev = 0                                // analysis position used for the previous frame
        var k = 0
        while (true) {
            val sPos = k * HS
            if (sPos >= outLen) break
            val nominal = (k * ha).roundToInt()
            val pos = if (k == 0) 0 else bestOffset(x, prev + HS, nominal)
            for (i in 0 until N) {
                val src = pos + i
                val v = if (src in x.indices) x[src] else 0f
                out[sPos + i] += v * window[i]
                norm[sPos + i] += window[i]
            }
            prev = pos
            k++
        }
        val y = FloatArray(outLen)
        for (i in 0 until outLen) y[i] = if (norm[i] > 1e-3f) out[i] / norm[i] else out[i]
        return y
    }

    /** The frame start near [nominal] that best continues the sound that followed the last frame. */
    private fun bestOffset(x: FloatArray, natural: Int, nominal: Int): Int {
        val lo = max(0, nominal - DELTA)
        val hi = min(x.size - N, nominal + DELTA)
        if (hi <= lo) return nominal.coerceIn(0, max(0, x.size - N))
        // coarse search on every 4th sample, then refine around the best
        var best = lo; var bestC = Double.NEGATIVE_INFINITY
        var d = lo
        while (d <= hi) {
            val c = corr(x, natural, d, 4)
            if (c > bestC) { bestC = c; best = d }
            d += 4
        }
        val c0 = best
        bestC = Double.NEGATIVE_INFINITY
        for (e in max(lo, c0 - 3)..min(hi, c0 + 3)) {
            val c = corr(x, natural, e, 1)
            if (c > bestC) { bestC = c; best = e }
        }
        return best
    }

    private fun corr(x: FloatArray, a: Int, b: Int, step: Int): Double {
        var s = 0.0
        var i = 0
        val n = N / 2 // the first half overlaps with the previous frame
        while (i < n) {
            val ia = a + i; val ib = b + i
            if (ia >= x.size || ib >= x.size) break
            s += x[ia] * x[ib]
            i += step
        }
        return s
    }

    /** Linear-interpolation resample to [outLen] samples (pitch follows speed, like tape). */
    fun resample(x: FloatArray, outLen: Int): FloatArray {
        val y = FloatArray(outLen)
        if (x.isEmpty()) return y
        val r = if (outLen > 1) (x.size - 1).toDouble() / (outLen - 1) else 0.0
        for (i in 0 until outLen) {
            val p = i * r
            val i0 = floor(p).toInt().coerceIn(0, x.size - 1)
            val i1 = min(i0 + 1, x.size - 1)
            val f = (p - i0).toFloat()
            y[i] = x[i0] * (1 - f) + x[i1] * f
        }
        return y
    }

    /**
     * Finds the hits (onsets) in [x]: places where the level jumps up sharply. Returns sample positions,
     * at least [minGap] samples apart.
     */
    fun onsets(x: FloatArray, sr: Int): IntArray {
        val hop = 256
        val win = 512
        val frames = (x.size - win) / hop
        if (frames < 4) return IntArray(0)
        val le = DoubleArray(frames)
        var maxE = 0.0
        for (f in 0 until frames) {
            var e = 0.0
            val o = f * hop
            for (i in 0 until win) { val v = x[o + i]; e += v * v }
            e /= win
            if (e > maxE) maxE = e
            le[f] = ln(e + 1e-12)
        }
        val floor = ln(maxE * 0.002 + 1e-12)       // ignore anything 27 dB below the loudest part
        val minGap = (0.07 * sr / hop).toInt()      // 70 ms
        val out = ArrayList<Int>()
        var last = -minGap
        for (f in 2 until frames - 1) {
            val rise = le[f] - le[f - 2]
            if (le[f] < floor || rise < 1.4) continue             // about +6 dB in 10 ms
            if (le[f + 1] - le[f - 1] > rise) continue             // the steepest point comes next
            if (f - last < minGap) continue
            last = f
            // pin it down to the sample: the first one that reaches a fifth of the local peak
            val r0 = max(0, (f - 2) * hop); val r1 = min(x.size, f * hop + win)
            var peak = 0f
            for (i in r0 until r1) { val v = kotlin.math.abs(x[i]); if (v > peak) peak = v }
            var at = r0
            while (at < r1 && kotlin.math.abs(x[at]) < peak * 0.2f) at++
            out.add(max(0, at - 24))
        }
        return out.toIntArray()
    }

    /**
     * Moves each hit in [x] towards the nearest grid line, stretching the sound between hits so nothing is
     * cut or doubled. [offset] is the tape position of x[0], [grid] the grid spacing in samples and
     * [strength] 0..1 how far to move. The first and last sample stay where they are.
     */
    fun quantize(x: FloatArray, offset: Long, grid: Double, strength: Float, sr: Int, keepPitch: Boolean = true): QuantizeResult {
        val hits = onsets(x, sr)
        if (hits.isEmpty()) return QuantizeResult(x.copyOf(), 0, 0)
        // anchors: where each piece starts now, and where it should start
        val src = ArrayList<Int>(); val dst = ArrayList<Int>()
        src.add(0); dst.add(0)
        var moved = 0
        val minLen = (0.012 * sr).toInt()
        for (h in hits) {
            if (h <= 0) continue
            val tape = offset + h
            val target = Math.round(tape / grid) * grid
            val t = (h + strength * (target - tape)).roundToInt()
            // keep the pieces in order and not too short
            if (t - dst.last() < minLen || h - src.last() < minLen || t >= x.size - minLen) continue
            if (t != h) moved++
            src.add(h); dst.add(t)
        }
        src.add(x.size); dst.add(x.size)
        val y = FloatArray(x.size)
        for (k in 0 until src.size - 1) {
            val a = src[k]; val b = src[k + 1]
            val ta = dst[k]; val tb = dst[k + 1]
            val piece = x.copyOfRange(a, b)
            val st = stretch(piece, tb - ta, keepPitch)
            // short crossfade into the piece so the joins don't click
            val fade = min(64, st.size)
            for (i in st.indices) {
                val g = if (i < fade && k > 0) i.toFloat() / fade else 1f
                val j = ta + i
                if (j in y.indices) y[j] = if (g < 1f) y[j] * (1 - g) + st[i] * g else st[i]
            }
        }
        return QuantizeResult(y, hits.size, moved)
    }

    class QuantizeResult(val audio: FloatArray, val hits: Int, val moved: Int)
}
