/*
 * Side B – an eight-track portastudio for Android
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
 * The mixing desk: eight channel strips (EQ, fader, pan, sends), shared reverb and delay, master.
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
        lastG.forEach { it.fill(Float.NaN) }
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
        mask: Int = 0xFF, tape: Boolean = true, fx: Boolean = true, master: Boolean = true,
        useMuteSolo: Boolean = true, input: InputSource? = null, peaks: FloatArray? = null
    ) = render(p, pos.toDouble(), 1.0, n, outL, outR, mask, tape, fx, master, useMuteSolo, input, peaks)

    // Last gains per track, so gain changes (faders, pans, automation) ramp smoothly over a block.
    private val lastG = Array(TrackState.TRACKS) { FloatArray(6) { Float.NaN } }
    private val fxL = FloatArray(MAX_BLOCK)
    private val fxR = FloatArray(MAX_BLOCK)

    /**
     * Like the other render, but from a fractional tape position at [rate] tape frames per output frame (varispeed).
     * With [cueL]/[cueR], also renders the cue (headphone) mix: each track at its CUE level, same effects.
     * With [automation], fader, pan and mute follow the tracks' automation lanes where they're set to read.
     */
    fun render(
        p: Project, pos: Double, rate: Double, n: Int, outL: FloatArray, outR: FloatArray,
        mask: Int = 0xFF, tape: Boolean = true, fx: Boolean = true, master: Boolean = true,
        useMuteSolo: Boolean = true, input: InputSource? = null, peaks: FloatArray? = null,
        cueL: FloatArray? = null, cueR: FloatArray? = null, automation: Boolean = true, live: Boolean = false
    ) {
        outL.fill(0f, 0, n); outR.fill(0f, 0, n)
        cueL?.fill(0f, 0, n); cueR?.fill(0f, 0, n)
        revIn.fill(0f, 0, n); dlyIn.fill(0f, 0, n)
        val anySolo = useMuteSolo && p.tracks.any { it.solo }
        val frame = kotlin.math.floor(pos).toLong()
        for (t in p.tracks) {
            if ((mask and (1 shl t.index)) == 0) continue
            // Fader, pan and mute: from automation when reading (and not being touched while writing).
            val readVol = automation && t.autoMode != 0 && !t.autoVol.isEmpty && !(t.autoMode == 2 && t.touchVol)
            val readPan = automation && t.autoMode != 0 && !t.autoPan.isEmpty && !(t.autoMode == 2 && t.touchPan)
            val readMute = automation && t.autoMode == 1 && !t.autoMute.isEmpty
            val volDb = if (readVol) t.autoVol.valueAt(frame) else t.volumeDb
            val pan = if (readPan) t.autoPan.valueAt(frame) else t.pan
            val mute = if (readMute) t.autoMute.valueAt(frame) >= 0.5f else t.mute
            if (live) { t.effVolDb = volDb; t.effPan = pan; t.effMute = mute }

            val liveIn = input?.fill(t, tb, n) ?: false
            if (!liveIn) {
                if (!tape) { continue }
                if (rate == 1.0 && pos == kotlin.math.floor(pos)) t.buffer.read(pos.toLong(), tb, 0, n)
                else t.buffer.readInterp(pos, rate, tb, n)
            }
            val strip = strips[t.index]
            strip.process(tb, n, t.eqLow, t.eqMid, t.eqMidFreq, t.eqHigh, t.lowCut)
            comps[t.index].process(tb, n, t.comp)
            val audible = !useMuteSolo || (!mute && (!anySolo || t.solo))
            val g = if (audible) dbToGain(volDb) else 0f
            val angle = (pan.coerceIn(-1f, 1f) + 1f) * (PI / 4).toFloat()
            val target = floatArrayOf(cos(angle) * g, sin(angle) * g, t.reverbSend * g, t.delaySend * g,
                cos(angle) * g * t.cue, sin(angle) * g * t.cue)
            val last = lastG[t.index]
            if (last[0].isNaN()) target.copyInto(last)
            val inv = 1f / n
            var peak = 0f
            for (i in 0 until n) {
                val k = (i + 1) * inv
                val s = tb[i]
                outL[i] += s * (last[0] + (target[0] - last[0]) * k)
                outR[i] += s * (last[1] + (target[1] - last[1]) * k)
                revIn[i] += s * (last[2] + (target[2] - last[2]) * k)
                dlyIn[i] += s * (last[3] + (target[3] - last[3]) * k)
                if (cueL != null && cueR != null) {
                    cueL[i] += s * (last[4] + (target[4] - last[4]) * k)
                    cueR[i] += s * (last[5] + (target[5] - last[5]) * k)
                }
                val a = abs(s)
                if (a > peak) peak = a
            }
            target.copyInto(last)
            if (peaks != null) {
                val v = peak * g
                if (v > peaks[t.index]) peaks[t.index] = v
            }
        }
        if (fx) {
            val f = p.fx
            fxL.fill(0f, 0, n); fxR.fill(0f, 0, n)
            reverb.process(revIn, fxL, fxR, n, f.reverbSize, f.reverbTone, f.reverbReturn)
            val sync = f.delaySync.coerceIn(0, DelaySync.beats.size - 1)
            val timeMs = if (sync == 0) f.delayMs else (60000f / p.bpm * p.beatUnit / 4f * DelaySync.beats[sync])
            delay.process(dlyIn, fxL, fxR, n, timeMs, f.delayFeedback, f.delayTone, f.delayPingPong, f.delayReturn)
            for (i in 0 until n) { outL[i] += fxL[i]; outR[i] += fxR[i] }
            if (cueL != null && cueR != null) for (i in 0 until n) { cueL[i] += fxL[i]; cueR[i] += fxR[i] }
        }
        if (master) {
            val mg = dbToGain(p.masterDb)
            if (mg != 1f) for (i in 0 until n) { outL[i] *= mg; outR[i] *= mg }
            if (p.masterMono) for (i in 0 until n) { val m = (outL[i] + outR[i]) * 0.5f; outL[i] = m; outR[i] = m }
            val bal = p.masterBal
            if (bal != 0f) {
                val gl = if (bal > 0f) 1f - bal else 1f; val gr = if (bal < 0f) 1f + bal else 1f
                for (i in 0 until n) { outL[i] *= gl; outR[i] *= gr }
            }
            if (p.masterLimit) limiter.process(outL, outR, n)
        }
    }
}
