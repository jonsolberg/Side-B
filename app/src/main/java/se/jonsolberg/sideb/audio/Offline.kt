/*
 * Side B – an eight-track portastudio for Android
 * Copyright (C) 2026 Jon Solberg
 * Licensed under the GNU General Public License v3 or later. See the LICENSE file for details.
 */
package se.jonsolberg.sideb.audio

import android.content.Context
import android.net.Uri
import se.jonsolberg.sideb.io.AacWriter
import se.jonsolberg.sideb.io.AudioDecoder
import se.jonsolberg.sideb.io.LinearResampler
import se.jonsolberg.sideb.io.WavReader
import se.jonsolberg.sideb.io.WavWriter
import se.jonsolberg.sideb.project.Project
import java.io.File
import java.io.IOException
import kotlin.math.abs
import kotlin.math.min

/** Offline work: mixdown, stems, bounce, import and track clearing. Run these inside AudioEngine.runJob. */
object Offline {
    private const val CHUNK = 4096

    class Range(val start: Long, val end: Long)

    fun songRange(p: Project): Range = Range(0, p.lengthFrames.toLong())
    fun locatorRange(p: Project): Range = Range(minOf(p.locIn, p.locOut), maxOf(p.locIn, p.locOut))

    /**
     * Renders [range] through a fresh mixer. With [tail], keeps rendering after the end until the
     * reverb and delay have died out (max 10 s).
     */
    fun render(
        p: Project, range: Range, mask: Int, fx: Boolean, master: Boolean, useMuteSolo: Boolean, tail: Boolean,
        progress: (Float) -> Unit, sink: (FloatArray, FloatArray, Int) -> Unit
    ) {
        val m = Mixer(AudioEngine.SR)
        val l = FloatArray(CHUNK); val r = FloatArray(CHUNK)
        var pos = range.start
        val total = (range.end - range.start).coerceAtLeast(1)
        while (pos < range.end) {
            val n = min(CHUNK.toLong(), range.end - pos).toInt()
            m.render(p, pos, n, l, r, mask = mask, tape = true, fx = fx, master = master, useMuteSolo = useMuteSolo)
            sink(l, r, n)
            pos += n
            progress(((pos - range.start).toFloat() / total).coerceIn(0f, 1f))
        }
        if (tail && fx) {
            var quiet = 0
            var extra = 0
            val maxTail = AudioEngine.SR * 10
            while (extra < maxTail && quiet < AudioEngine.SR / 2) {
                // Past the end: the tape is silent but the effects ring on.
                m.render(p, Long.MAX_VALUE / 2, CHUNK, l, r, mask = mask, tape = false, fx = true, master = master, useMuteSolo = useMuteSolo)
                var pk = 0f
                for (i in 0 until CHUNK) { pk = maxOf(pk, abs(l[i]), abs(r[i])) }
                if (pk < 0.0002f) quiet += CHUNK else quiet = 0
                sink(l, r, CHUNK)
                extra += CHUNK
            }
        }
    }

    enum class MixFormat(val ext: String, val mime: String) {
        WAV16("wav", "audio/wav"), WAV24("wav", "audio/wav"), M4A("m4a", "audio/mp4")
    }

    /** Mixdown options: normalise to -0.3 dBFS, fade in/out lengths in seconds (0 = none). */
    class MixOptions(val normalize: Boolean = false, val fadeIn: Float = 0f, val fadeOut: Float = 0f)

    fun exportMix(p: Project, file: File, format: MixFormat, range: Range, progress: (Float) -> Unit, opts: MixOptions = MixOptions()) {
        if (range.end <= range.start) throw IOException("Nothing to export")
        // Pass 1: render to a temporary float file and measure the peak.
        val tmpF = File(file.parentFile, file.name + ".raw")
        var frames = 0L
        var peak = 0f
        java.io.DataOutputStream(java.io.BufferedOutputStream(java.io.FileOutputStream(tmpF), 1 shl 16)).use { out ->
            render(p, range, 0xFF, fx = true, master = true, useMuteSolo = true, tail = true, progress = { progress(it * 0.7f) }) { l, r, n ->
                for (i in 0 until n) {
                    out.writeFloat(l[i]); out.writeFloat(r[i])
                    peak = maxOf(peak, abs(l[i]), abs(r[i]))
                }
                frames += n
            }
        }
        val gain = if (opts.normalize && peak > 1e-6f) dbToGain(-0.3f) / peak else 1f
        val fin = (opts.fadeIn * AudioEngine.SR).toLong()
        val fout = (opts.fadeOut * AudioEngine.SR).toLong()
        // Pass 2: apply gain and fades and encode.
        val buf = FloatArray(CHUNK * 2)
        try {
            java.io.DataInputStream(java.io.BufferedInputStream(java.io.FileInputStream(tmpF), 1 shl 16)).use { input ->
                val sink: (FloatArray, Int) -> Unit
                val closer: AutoCloseable
                when (format) {
                    MixFormat.M4A -> { val w = AacWriter(file, AudioEngine.SR, 2); sink = { b, n -> w.write(b, n) }; closer = w }
                    else -> { val w = WavWriter(file, 2, if (format == MixFormat.WAV16) 16 else 24, AudioEngine.SR); sink = { b, n -> w.write(b, n) }; closer = w }
                }
                closer.use {
                    var done = 0L
                    while (done < frames) {
                        val n = min(CHUNK.toLong(), frames - done).toInt()
                        for (i in 0 until n) {
                            val f = done + i
                            var g = gain
                            if (fin > 0 && f < fin) g *= f.toFloat() / fin
                            if (fout > 0 && f >= frames - fout) g *= (frames - f).toFloat() / fout
                            buf[2 * i] = input.readFloat() * g
                            buf[2 * i + 1] = input.readFloat() * g
                        }
                        sink(buf, n)
                        done += n
                        progress(0.7f + 0.3f * done / frames)
                    }
                }
            }
        } finally {
            tmpF.delete()
        }
    }

    /**
     * Writes one WAV per track that has audio. Dry stems are the recorded audio as is (mono);
     * processed stems go through the channel strip and effects (stereo).
     */
    fun exportStems(p: Project, dir: File, baseName: String, processed: Boolean, range: Range, progress: (Float) -> Unit): List<File> {
        dir.mkdirs()
        val files = ArrayList<File>()
        val tracks = p.tracks.filter { !it.buffer.isEmpty() }
        if (tracks.isEmpty() || range.end <= range.start) throw IOException("Nothing to export")
        tracks.forEachIndexed { k, t ->
            val safe = t.name.replace(Regex("[^A-Za-z0-9åäöÅÄÖ _-]"), "").trim().ifEmpty { "Track" }
            val f = File(dir, "$baseName - ${t.index + 1} $safe.wav")
            val sub: (Float) -> Unit = { v -> progress((k + v) / tracks.size) }
            if (processed) {
                val tmp = FloatArray(CHUNK * 2)
                WavWriter(f, 2, 24, AudioEngine.SR).use { w ->
                    render(p, range, 1 shl t.index, fx = true, master = false, useMuteSolo = false, tail = true, progress = sub) { l, r, n ->
                        w.write(l, r, n, tmp)
                    }
                }
            } else {
                val buf = FloatArray(CHUNK)
                WavWriter(f, 1, 24, AudioEngine.SR).use { w ->
                    var pos = range.start
                    while (pos < range.end) {
                        val n = min(CHUNK.toLong(), range.end - pos).toInt()
                        t.buffer.read(pos, buf, 0, n)
                        w.write(buf, n)
                        pos += n
                        sub(((pos - range.start).toFloat() / (range.end - range.start)))
                    }
                }
            }
            files.add(f)
        }
        return files
    }

    /** Classic ping-pong: mixes [sourceMask] (with EQ, faders, pans and optionally effects) onto [target]. */
    fun bounce(
        engine: AudioEngine, p: Project, sourceMask: Int, target: Int, range: Range, withFx: Boolean,
        clearSources: Boolean, progress: (Float) -> Unit
    ): Edit {
        if (range.end <= range.start) throw IOException("Nothing to bounce")
        val e = Edit("bounce")
        val j = engine.newJournal(p, target)
        e.journals[target] = j
        val tb = p.tracks[target].buffer
        val gain = 0.70710678f // undo the centre pan law, so a centred track bounces at unity
        var pos = range.start.coerceAtLeast(0)
        render(p, Range(pos, range.end), sourceMask, fx = withFx, master = false, useMuteSolo = false, tail = false, progress = progress) { l, r, n ->
            for (i in 0 until n) {
                val d = pos + i
                if (d >= TrackBuffer.MAX_FRAMES) break
                val di = d.toInt()
                j.saveOne(tb, di)
                tb.write(di, (l[i] + r[i]) * gain)
            }
            pos += n
        }
        tb.rebuildPeaks(range.start.toInt(), range.end.toInt())
        if (clearSources) {
            for (t in p.tracks) {
                if ((sourceMask and (1 shl t.index)) == 0 || t.index == target) continue
                val cj = engine.newJournal(p, t.index)
                cj.saveRange(t.buffer, 0, t.buffer.length)
                t.buffer.clear()
                e.journals[t.index] = cj
            }
        }
        return e
    }

    fun clearTrack(engine: AudioEngine, p: Project, track: Int): Edit {
        val e = Edit("clear")
        val b = p.tracks[track].buffer
        val j = engine.newJournal(p, track)
        j.saveRange(b, 0, b.length)
        b.clear()
        e.journals[track] = j
        return e
    }

    /** Imports an audio file onto a track at [at], replacing what is there. Stereo is summed to mono. */
    fun importAudio(ctx: Context, engine: AudioEngine, p: Project, uri: Uri, track: Int, at: Long, progress: (Float) -> Unit): Edit {
        val e = Edit("import")
        val b = p.tracks[track].buffer
        val j = engine.newJournal(p, track)
        e.journals[track] = j
        var w = at.coerceAtLeast(0).toInt()
        val start = w
        var resampler: LinearResampler? = null
        var resRate = 0
        val write: (Float) -> Unit = { v ->
            if (b.canWrite(w)) { j.saveOne(b, w); b.write(w, v); w++ }
        }
        val feed: (FloatArray, Int, Int, Int) -> Unit = { buf, frames, ch, sr ->
            if (resampler == null || resRate != sr) {
                resampler = if (sr == AudioEngine.SR) null else LinearResampler(sr, AudioEngine.SR, write)
                resRate = sr
            }
            val rs = resampler
            for (f in 0 until frames) {
                var s = 0f
                for (c in 0 until ch) s += buf[f * ch + c]
                s /= ch
                if (rs != null) rs.push(s) else write(s)
            }
        }
        val name = (uri.lastPathSegment ?: "").lowercase()
        val type = ctx.contentResolver.getType(uri) ?: ""
        var handled = false
        if (name.endsWith(".wav") || type.contains("wav")) {
            ctx.contentResolver.openInputStream(uri)!!.buffered(1 shl 16).use { input ->
                val rd = try { WavReader(input) } catch (_: IOException) { null }
                if (rd != null) {
                    val buf = FloatArray(CHUNK * rd.channels)
                    while (true) {
                        val n = rd.read(buf, CHUNK)
                        if (n <= 0) break
                        feed(buf, n, rd.channels, rd.sampleRate)
                    }
                    handled = true
                }
            }
        }
        if (!handled) AudioDecoder.decode(ctx, uri, progress, feed)
        b.rebuildPeaks(start, w)
        return e
    }

    // ---------------- editing (all undoable) ----------------

    /** Silences [start, end) on a track. */
    fun eraseRange(engine: AudioEngine, p: Project, track: Int, start: Long, end: Long): Edit {
        val e = Edit("erase")
        val b = p.tracks[track].buffer
        val j = engine.newJournal(p, track)
        val s = start.coerceAtLeast(0).toInt()
        val en = minOf(end, b.length.toLong()).toInt()
        for (i in s until en) { j.saveOne(b, i); b.write(i, 0f) }
        b.rebuildPeaks(s, en)
        e.journals[track] = j
        return e
    }

    /** Copies [start, end) of a track to [file] (raw float32 LE). Returns the number of frames. */
    fun copyRange(p: Project, track: Int, start: Long, end: Long, file: File): Int {
        val b = p.tracks[track].buffer
        val n = (end - start).coerceIn(0, TrackBuffer.MAX_FRAMES.toLong()).toInt()
        val chunk = FloatArray(CHUNK)
        val bb = java.nio.ByteBuffer.allocate(CHUNK * 4).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        file.outputStream().buffered(1 shl 16).use { out ->
            var done = 0
            while (done < n) {
                val k = min(CHUNK, n - done)
                b.read(start + done, chunk, 0, k)
                bb.clear(); for (i in 0 until k) bb.putFloat(chunk[i])
                out.write(bb.array(), 0, k * 4)
                done += k
            }
        }
        return n
    }

    /** Writes [frames] frames from [file] onto a track at [at], replacing what's there. */
    fun pasteAt(engine: AudioEngine, p: Project, track: Int, at: Long, file: File, frames: Int): Edit {
        val e = Edit("paste")
        val j = engine.newJournal(p, track)
        e.journals[track] = j
        pasteInto(p.tracks[track].buffer, j, at, file, frames)
        return e
    }

    /**
     * Moves [start, end) of track [src] to [at] on track [dst] (which may be the same track): the old place
     * goes silent and the sound replaces what was at the new place. One undo step.
     */
    fun moveRange(engine: AudioEngine, p: Project, src: Int, start: Long, end: Long, dst: Int, at: Long, tmp: File): Edit {
        val n = copyRange(p, src, start, end, tmp)
        val e = Edit("move")
        val js = engine.newJournal(p, src)
        e.journals[src] = js
        val jd = if (dst == src) js else engine.newJournal(p, dst).also { e.journals[dst] = it }
        val b = p.tracks[src].buffer
        val s = start.coerceAtLeast(0).toInt()
        val en = minOf(end, b.length.toLong()).toInt()
        for (i in s until en) { js.saveOne(b, i); b.write(i, 0f) }
        b.rebuildPeaks(s, en)
        pasteInto(p.tracks[dst].buffer, jd, at, tmp, n)
        tmp.delete()
        return e
    }

    private fun pasteInto(b: TrackBuffer, j: Journal, at: Long, file: File, frames: Int) {
        val bb = java.nio.ByteBuffer.allocate(CHUNK * 4).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        var w = at.coerceAtLeast(0).toInt()
        val start = w
        file.inputStream().buffered(1 shl 16).use { input ->
            var done = 0
            while (done < frames) {
                val k = min(CHUNK, frames - done)
                var got = 0
                while (got < k * 4) { val r = input.read(bb.array(), got, k * 4 - got); if (r < 0) break; got += r }
                bb.position(0); bb.limit(got)
                for (i in 0 until got / 4) { if (b.canWrite(w)) { j.saveOne(b, w); b.write(w, bb.getFloat()) }; w++ }
                bb.clear()
                done += k
                if (got < k * 4) break
            }
        }
        b.rebuildPeaks(start, w)
    }

    private fun readRange(p: Project, track: Int, start: Long, end: Long): FloatArray {
        val n = (end - start).coerceIn(0, 10L * 60 * AudioEngine.SR).toInt()
        val a = FloatArray(n)
        p.tracks[track].buffer.read(start, a, 0, n)
        return a
    }

    /** Writes [data] at [start], silencing whatever of the old [start, oldEnd) it doesn't cover. One undo step. */
    private fun replaceRange(engine: AudioEngine, p: Project, track: Int, start: Long, oldEnd: Long, data: FloatArray, label: String): Edit {
        val e = Edit(label)
        val b = p.tracks[track].buffer
        val j = engine.newJournal(p, track)
        e.journals[track] = j
        val s = start.coerceAtLeast(0).toInt()
        val end = maxOf(s + data.size, minOf(oldEnd, b.length.toLong()).toInt())
        for (i in s until end) {
            val v = if (i - s < data.size) data[i - s] else 0f
            if (i < b.length || v != 0f) { if (b.canWrite(i)) { j.saveOne(b, i); b.write(i, v) } }
        }
        b.rebuildPeaks(s, end)
        return e
    }

    /** Stretches [start, end) of a track to [newLen] frames, keeping the pitch or (tape style) not. */
    fun stretchRange(engine: AudioEngine, p: Project, track: Int, start: Long, end: Long, newLen: Int, keepPitch: Boolean): Edit {
        val x = readRange(p, track, start, end)
        return replaceRange(engine, p, track, start, end, TimeStretch.stretch(x, newLen, keepPitch), "stretch")
    }

    /** Moves the hits in [start, end) of a track towards a grid of [grid] frames. Returns the edit and the counts. */
    fun quantizeRange(engine: AudioEngine, p: Project, track: Int, start: Long, end: Long, grid: Double, strength: Float): Pair<Edit, TimeStretch.QuantizeResult> {
        val x = readRange(p, track, start, end)
        val q = TimeStretch.quantize(x, start, grid, strength, AudioEngine.SR)
        return replaceRange(engine, p, track, start, end, q.audio, "quantize") to q
    }

    /** How many hits there are in [start, end) of a track. */
    fun countHits(p: Project, track: Int, start: Long, end: Long): Int = TimeStretch.onsets(readRange(p, track, start, end), AudioEngine.SR).size

    /** Fades [start, end) of a track in (from silence) or out (to silence). */
    fun fadeRange(engine: AudioEngine, p: Project, track: Int, start: Long, end: Long, fadeIn: Boolean): Edit {
        val e = Edit("fade")
        val b = p.tracks[track].buffer
        val j = engine.newJournal(p, track)
        val s = start.coerceAtLeast(0).toInt()
        val en = minOf(end, b.length.toLong()).toInt()
        val len = (end - start).coerceAtLeast(1).toFloat()
        for (i in s until en) {
            val x = (i - start) / len
            val g = if (fadeIn) x * x else (1 - x) * (1 - x) // gentle curve
            j.saveOne(b, i); b.write(i, b.get(i) * g)
        }
        b.rebuildPeaks(s, en)
        e.journals[track] = j
        return e
    }

    /** Copies a whole track onto another (replacing it). */
    fun copyTrack(engine: AudioEngine, p: Project, src: Int, dst: Int): Edit {
        val e = Edit("copy track")
        val a = p.tracks[src].buffer
        val b = p.tracks[dst].buffer
        val j = engine.newJournal(p, dst)
        j.begin(b)
        val n = maxOf(a.length, b.length)
        for (i in 0 until n) { j.saveOne(b, i); b.write(i, a.get(i)) }
        b.setLength(a.length)
        b.rebuildPeaks()
        e.journals[dst] = j
        return e
    }

    /** Swaps the audio of two tracks. */
    fun swapTracks(engine: AudioEngine, p: Project, x: Int, y: Int): Edit {
        val e = Edit("swap")
        val a = p.tracks[x].buffer
        val b = p.tracks[y].buffer
        val ja = engine.newJournal(p, x); val jb = engine.newJournal(p, y)
        ja.begin(a); jb.begin(b)
        val la = a.length; val lb = b.length
        val n = maxOf(la, lb)
        for (i in 0 until n) {
            val va = a.get(i); val vb = b.get(i)
            ja.saveOne(a, i); jb.saveOne(b, i)
            a.write(i, vb); b.write(i, va)
        }
        a.setLength(lb); b.setLength(la)
        a.rebuildPeaks(); b.rebuildPeaks()
        e.journals[x] = ja; e.journals[y] = jb
        return e
    }
}
