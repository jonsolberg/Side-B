/*
 * Side B – an eight-track portastudio for Android
 * Copyright (C) 2026 Jon Solberg
 * Licensed under the GNU General Public License v3 or later. See the LICENSE file for details.
 */
package se.jonsolberg.sideb

import se.jonsolberg.sideb.audio.AudioEngine
import se.jonsolberg.sideb.audio.TrackBuffer
import se.jonsolberg.sideb.project.Project
import se.jonsolberg.sideb.project.ProjectStore
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.random.Random

/**
 * A synthesized multitrack sketch, used only by debug builds to make the README screenshots
 * (adb: am start -n se.jonsolberg.sideb/.MainActivity --ez demo true --es shot main).
 */
object DemoSong {
    private const val SR = AudioEngine.SR
    private const val BPM = 96f
    private const val BARS = 16

    fun create(store: ProjectStore): Project {
        val p = store.create("Rainy Tuesday")
        p.bpm = BPM
        val beat = SR * 60.0 / BPM
        val bar = beat * 4
        val total = (bar * BARS).roundToInt()
        val rnd = Random(7)

        // 1 – drums
        val drums = FloatArray(total)
        for (b in 0 until BARS * 4) {
            val start = (b * beat).roundToInt()
            if (b % 2 == 0) for (i in 0 until (0.35 * SR).toInt()) {
                if (start + i >= total) break
                val t = i.toDouble() / SR
                val f = 45 + 80 * exp(-t * 30)
                drums[start + i] += (sin(2 * PI * f * t) * exp(-t * 9) * 0.9).toFloat()
            } else for (i in 0 until (0.25 * SR).toInt()) {
                if (start + i >= total) break
                val t = i.toDouble() / SR
                drums[start + i] += ((rnd.nextFloat() * 2 - 1) * exp(-t * 18) * 0.55 + sin(2 * PI * 185 * t) * exp(-t * 25) * 0.4).toFloat()
            }
            for (h in 0 until 2) {
                val hs = (start + h * beat / 2).roundToInt()
                var prev = 0f
                for (i in 0 until (0.06 * SR).toInt()) {
                    if (hs + i >= total) break
                    val n = rnd.nextFloat() * 2 - 1
                    drums[hs + i] += ((n - prev) * exp(-i / (0.012 * SR)) * 0.18).toFloat()
                    prev = n
                }
            }
        }

        // Am – F – C – G, two bars each
        val roots = doubleArrayOf(55.0, 43.65, 65.41, 49.0)
        val chords = arrayOf(
            doubleArrayOf(110.0, 164.8, 220.0, 261.6, 329.6),
            doubleArrayOf(87.3, 130.8, 174.6, 220.0, 261.6),
            doubleArrayOf(130.8, 164.8, 196.0, 261.6, 329.6),
            doubleArrayOf(98.0, 123.5, 146.8, 196.0, 246.9, 392.0)
        )

        // 2 – bass, eighth notes from bar 3
        val bass = FloatArray(total)
        for (b in 2 until BARS) {
            val root = roots[(b / 2) % 4]
            for (e in 0 until 8) {
                val start = (b * bar + e * beat / 2).roundToInt()
                val f = if (e == 6) root * 1.5 else root
                for (i in 0 until (beat / 2 * 0.9).roundToInt()) {
                    if (start + i >= total) break
                    val t = i.toDouble() / SR
                    val s = sin(2 * PI * f * t) + 0.5 * sin(4 * PI * f * t) + 0.25 * sin(6 * PI * f * t)
                    bass[start + i] += (s * exp(-t * 4) * 0.35).toFloat()
                }
            }
        }

        // 3 – strummed guitar (Karplus–Strong)
        val gtr = FloatArray(total)
        for (b in 0 until BARS) {
            val chord = chords[(b / 2) % 4]
            for (hit in doubleArrayOf(0.0, 2.5)) {
                val start = (b * bar + hit * beat).roundToInt()
                chord.forEachIndexed { k, f ->
                    val s0 = start + (k * 0.012 * SR).toInt()
                    val n = (SR / f).roundToInt()
                    val ring = FloatArray(n) { rnd.nextFloat() * 2 - 1 }
                    var idx = 0
                    val len = (if (hit == 0.0) 2.5 else 1.5) * beat
                    for (i in 0 until len.roundToInt()) {
                        if (s0 + i >= total) break
                        val next = (idx + 1) % n
                        val v = (ring[idx] + ring[next]) * 0.4985f
                        ring[idx] = v
                        idx = next
                        gtr[s0 + i] += v * 0.16f
                    }
                }
            }
        }

        // 4 – a melody idea in bars 5–12
        val mel = FloatArray(total)
        val notes = listOf(
            440.0 to 1.0, 523.3 to 1.0, 659.3 to 2.0, 587.3 to 1.0, 523.3 to 1.0, 440.0 to 2.0,
            349.2 to 1.0, 440.0 to 1.0, 523.3 to 2.0, 493.9 to 1.5, 440.0 to 0.5, 392.0 to 2.0,
            523.3 to 1.0, 659.3 to 1.0, 784.0 to 2.0, 659.3 to 1.0, 587.3 to 1.0, 523.3 to 2.0,
            493.9 to 1.0, 440.0 to 1.0, 392.0 to 2.0
        )
        var pos = 4 * bar
        for ((f, beats) in notes) {
            val start = pos.roundToInt()
            val len = (beats * beat * 0.95).roundToInt()
            for (i in 0 until len) {
                if (start + i >= total) break
                val t = i.toDouble() / SR
                val vib = 1 + 0.006 * sin(2 * PI * 5.5 * t) * (1 - exp(-t * 3))
                val env = (1 - exp(-t * 40)) * exp(-t * 0.8) * (if (i > len - 600) (len - i) / 600.0 else 1.0)
                val s = sin(2 * PI * f * vib * t) + 0.3 * sin(4 * PI * f * vib * t)
                mel[start + i] += (s * env * 0.32).toFloat()
            }
            pos += beats * beat
        }

        // 5 – soft pad on the chords from the chorus, 6 – shaker, 7 – a harmony line
        val pad = FloatArray(total)
        for (b in 8 until BARS) {
            val chord = chords[(b / 2) % 4]
            val start = (b * bar).roundToInt()
            for (i in 0 until bar.roundToInt()) {
                if (start + i >= total) break
                val t = i.toDouble() / SR
                val env = minOf(1.0, t * 4) * minOf(1.0, (bar / SR - t) * 6)
                var v = 0.0
                for (f in chord.take(4)) v += sin(2 * PI * f * 2 * t) + 0.2 * sin(2 * PI * f * 4.01 * t)
                pad[start + i] += (v * env * 0.05).toFloat()
            }
        }
        val shaker = FloatArray(total)
        for (s in 0 until BARS * 8) {
            if (s < 4 * 8) continue
            val start = (s * beat / 2).roundToInt()
            for (i in 0 until (0.08 * SR).toInt()) {
                if (start + i >= total) break
                val t = i.toDouble() / SR
                shaker[start + i] += ((rnd.nextFloat() * 2 - 1) * sin(PI * minOf(1.0, t / 0.08)) * (if (s % 2 == 1) 0.22 else 0.13)).toFloat()
            }
        }
        val harm = FloatArray(total)
        for (i in 0 until total) {
            val j = i - (8 * bar).roundToInt()
            if (j < 0) continue
            harm[i] = mel.getOrElse((4 * bar).roundToInt() + j) { 0f } * 0.6f
        }
        val data = arrayOf(drums, bass, gtr, mel, pad, shaker, harm)
        val names = arrayOf("Drums", "Bass", "Guitar", "Melody", "Pad", "Shaker", "Harmony")
        for (t in data.indices) {
            val tb: TrackBuffer = p.tracks[t].buffer
            val d = data[t]
            var last = 0
            for (i in d.indices) if (d[i] != 0f) last = i
            for (i in 0..last) tb.write(i, d[i])
            p.tracks[t].name = names[t]
        }
        p.tracks[0].apply { volumeDb = -1.5f; eqLow = 3f; reverbSend = 0.08f }
        p.tracks[1].apply { volumeDb = -4f; pan = 0f; eqHigh = -4f; lowCut = false }
        p.tracks[2].apply { volumeDb = -3f; pan = -0.4f; eqHigh = 2.5f; reverbSend = 0.3f; delaySend = 0.12f; lowCut = true }
        p.tracks[3].apply { volumeDb = -2f; pan = 0.3f; eqMid = 3f; eqMidFreq = 1600f; reverbSend = 0.45f; delaySend = 0.35f; lowCut = true; input = 0 }
        p.locIn = (4 * bar).toLong()
        p.locOut = (8 * bar).toLong()
        p.loop = true
        p.markers.add(se.jonsolberg.sideb.project.Marker("Verse", 0))
        p.markers.add(se.jonsolberg.sideb.project.Marker("Chorus", (8 * bar).toLong()))
        p.markers.add(se.jonsolberg.sideb.project.Marker("Outro", (14 * bar).toLong()))
        p.tracks[2].comp = 0.35f
        p.tracks[4].apply { volumeDb = -6f; pan = -0.2f; reverbSend = 0.5f; lowCut = true }
        p.tracks[5].apply { volumeDb = -9f; pan = 0.55f; eqHigh = 3f; lowCut = true }
        p.tracks[6].apply { volumeDb = -7f; pan = -0.5f; reverbSend = 0.4f; delaySend = 0.2f; lowCut = true }
        // a fade-up and a dip on the melody, set to read
        p.tracks[3].autoVol.punch(0, (4 * bar).toLong(), -30f, false)
        p.tracks[3].autoVol.punch((6 * bar).toLong(), (6 * bar).toLong(), -2f, false)
        p.tracks[3].autoVol.punch((10 * bar).toLong(), (10 * bar).toLong(), -8f, false)
        p.tracks[3].autoVol.punch((12 * bar).toLong(), (12 * bar).toLong(), -2f, false)
        p.tracks[3].autoMode = 1
        p.save()
        return p
    }
}
