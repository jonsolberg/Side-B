/*
 * Side B – a four-track portastudio for Android
 * Copyright (C) 2026 Jon Solberg
 * Licensed under the GNU General Public License v3 or later. See the LICENSE file for details.
 */
package se.jonsolberg.sideb.audio

import se.jonsolberg.sideb.project.Project
import se.jonsolberg.sideb.project.TrackState
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

/** Supplies live input for a track instead of the tape, when the track is monitoring its input. */
fun interface InputSource {
    /** Fill buf with n frames of input for track t, or return false to play the tape. */
    fun fill(t: TrackState, buf: FloatArray, n: Int): Boolean
}

/**
 * The mixing desk: four channel strips (EQ, fader, pan, sends), shared reverb and delay, master.
 * The same code renders live playback and offline exports, so exports sound like playback.
 */
class Mixer(private val sr: Int) {
    companion object { const val MAX_BLOCK = 4096 }

    private val strips = Array(TrackState.TRACKS) { StripDsp(sr) }
    private val comps = Array(TrackState.TRACKS) { Compressor(sr) }
    private val limiter = Limiter(sr)
    private val reverb = Reverb(sr)
    private val delay = Delay(sr)
    private val tb = FloatArray(MAX_BLOCK)
    private val revIn = FloatArray(MAX_BLOCK)
    private val dlyIn = FloatArray(MAX_BLOCK)

    fun reset() {
        strips.forEach { it.reset() }
        comps.forEach { it.reset() }
        limiter.reset()
        reverb.clear()
        delay.clear()
    }

    /**
     * Renders n frames (n <= MAX_BLOCK) starting at timeline position [pos] into outL/outR.
     * @param mask bit mask of the tracks to include
     * @param tape read recorded audio (false when the transport is stopped)
     * @param useMuteSolo apply mute/solo (live and mix export) or ignore it (stems, bounce)
     * @param peaks per-track post-fader peak meters to update, or null
     */
    fun render(
        p: Project, pos: Long, n: Int, outL: FloatArray, outR: FloatArray,
        mask: Int = 0xF, tape: Boolean = true, fx: Boolean = true, master: Boolean = true,
        useMuteSolo: Boolean = true, input: InputSource? = null, peaks: FloatArray? = null
    ) = render(p, pos.toDouble(), 1.0, n, outL, outR, mask, tape, fx, master, useMuteSolo, input, peaks)

    /** Like the other render, but from a fractional tape position at [rate] tape frames per output frame (varispeed). */
    fun render(
        p: Project, pos: Double, rate: Double, n: Int, outL: FloatArray, outR: FloatArray,
        mask: Int = 0xF, tape: Boolean = true, fx: Boolean = true, master: Boolean = true,
        useMuteSolo: Boolean = true, input: InputSource? = null, peaks: FloatArray? = null
    ) {
        outL.fill(0f, 0, n); outR.fill(0f, 0, n)
        revIn.fill(0f, 0, n); dlyIn.fill(0f, 0, n)
        val anySolo = useMuteSolo && p.tracks.any { it.solo }
        for (t in p.tracks) {
            if ((mask and (1 shl t.index)) == 0) continue
            val live = input?.fill(t, tb, n) ?: false
            if (!live) {
                if (!tape) { continue }
                if (rate == 1.0 && pos == kotlin.math.floor(pos)) t.buffer.read(pos.toLong(), tb, 0, n)
                else t.buffer.readInterp(pos, rate, tb, n)
            }
            val strip = strips[t.index]
            strip.process(tb, n, t.eqLow, t.eqMid, t.eqMidFreq, t.eqHigh, t.lowCut)
            comps[t.index].process(tb, n, t.comp)
            val audible = !useMuteSolo || (!t.mute && (!anySolo || t.solo))
            val g = if (audible) dbToGain(t.volumeDb) else 0f
            val angle = (t.pan.coerceIn(-1f, 1f) + 1f) * (PI / 4).toFloat()
            val gl = cos(angle) * g
            val gr = sin(angle) * g
            val rs = t.reverbSend * g
            val ds = t.delaySend * g
            var peak = 0f
            for (i in 0 until n) {
                val s = tb[i]
                outL[i] += s * gl
                outR[i] += s * gr
                revIn[i] += s * rs
                dlyIn[i] += s * ds
                val a = abs(s)
                if (a > peak) peak = a
            }
            if (peaks != null) {
                val v = peak * g
                if (v > peaks[t.index]) peaks[t.index] = v
            }
        }
        if (fx) {
            val f = p.fx
            reverb.process(revIn, outL, outR, n, f.reverbSize, f.reverbTone, f.reverbReturn)
            val sync = f.delaySync.coerceIn(0, DelaySync.beats.size - 1)
            val timeMs = if (sync == 0) f.delayMs else (60000f / p.bpm * DelaySync.beats[sync])
            delay.process(dlyIn, outL, outR, n, timeMs, f.delayFeedback, f.delayTone, f.delayPingPong, f.delayReturn)
        }
        if (master) {
            val mg = dbToGain(p.masterDb)
            if (mg != 1f) for (i in 0 until n) { outL[i] *= mg; outR[i] *= mg }
            if (p.masterLimit) limiter.process(outL, outR, n)
        }
    }
}
