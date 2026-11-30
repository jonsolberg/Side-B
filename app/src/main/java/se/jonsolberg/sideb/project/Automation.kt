/*
 * Side B – an eight-track portastudio for Android
 * Copyright (C) 2026 Jon Solberg
 * Licensed under the GNU General Public License v3 or later. See the LICENSE file for details.
 */
package se.jonsolberg.sideb.project

import org.json.JSONArray

/**
 * One automation lane: values over tape time, linearly interpolated between points
 * (or stepped, for on/off things like mute). Written by the engine, read by the engine and the UI.
 */
class AutoLane(private val stepped: Boolean = false) {
    private var frames = LongArray(0)
    private var values = FloatArray(0)
    @Volatile var size = 0; private set

    val isEmpty get() = size == 0

    @Synchronized fun clear() { size = 0 }

    @Synchronized fun valueAt(f: Long): Float {
        val n = size
        if (n == 0) return 0f
        if (f <= frames[0]) return values[0]
        if (f >= frames[n - 1]) return values[n - 1]
        var lo = 0; var hi = n - 1
        while (hi - lo > 1) { val m = (lo + hi) ushr 1; if (frames[m] <= f) lo = m else hi = m }
        if (stepped) return values[lo]
        val t = (f - frames[lo]).toFloat() / (frames[hi] - frames[lo]).coerceAtLeast(1)
        return values[lo] + (values[hi] - values[lo]) * t
    }

    /** Replaces everything in [from, to] with a point at [to] (and one at [from] when starting a pass). */
    @Synchronized fun punch(from: Long, to: Long, v: Float, startPoint: Boolean) {
        var w = 0
        val n = size
        // keep points outside [from, to]
        val nf = LongArray(n + 2); val nv = FloatArray(n + 2)
        var inserted = false
        for (i in 0 until n) {
            val f = frames[i]
            if (f in from..to) continue
            if (!inserted && f > to) {
                if (startPoint && from < to) { nf[w] = from; nv[w] = v; w++ }
                nf[w] = to; nv[w] = v; w++
                inserted = true
            }
            nf[w] = f; nv[w] = values[i]; w++
        }
        if (!inserted) {
            if (startPoint && from < to) { nf[w] = from; nv[w] = v; w++ }
            nf[w] = to; nv[w] = v; w++
        }
        frames = nf; values = nv; size = w
    }

    @Synchronized fun points(): List<Pair<Long, Float>> = (0 until size).map { frames[it] to values[it] }

    fun toJson(): JSONArray = JSONArray().apply { points().forEach { (f, v) -> put(JSONArray().put(f).put(v.toDouble())) } }

    @Synchronized fun fromJson(a: JSONArray?) {
        if (a == null) { size = 0; return }
        val n = a.length()
        frames = LongArray(n); values = FloatArray(n)
        var w = 0
        for (i in 0 until n) {
            val p = a.optJSONArray(i) ?: continue
            frames[w] = p.optLong(0); values[w] = p.optDouble(1, 0.0).toFloat(); w++
        }
        size = w
    }
}
