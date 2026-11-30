/*
 * Side B – an eight-track portastudio for Android
 * Copyright (C) 2026 Jon Solberg
 * Licensed under the GNU General Public License v3 or later. See the LICENSE file for details.
 */
package se.jonsolberg.sideb.audio

import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.nio.channels.FileChannel
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Mono 32-bit float audio stored in a memory-mapped file, so long takes don't live on the Java heap.
 * Invariant: every sample at or beyond [length] is zero.
 */
class TrackBuffer(val file: File, initialLength: Int = 0, val withPeaks: Boolean = true) {
    companion object {
        const val CHUNK = AudioEngine.SR * 30            // grow 30 s at a time
        const val MAX_FRAMES = AudioEngine.SR * 60 * 30  // 30 minutes per track
        const val PEAK_BLOCK = 256
    }

    @Volatile var length: Int = 0
        private set
    @Volatile private var buf: FloatBuffer
    private var capacity = 0
    private val raf: RandomAccessFile

    /** Max abs value per PEAK_BLOCK frames, for waveform drawing. */
    @Volatile var peaks = FloatArray(0)
        private set

    init {
        file.parentFile?.mkdirs()
        raf = RandomAccessFile(file, "rw")
        val fileFrames = (raf.length() / 4).toInt()
        buf = map(max(max(fileFrames, initialLength), CHUNK))
        length = min(initialLength, fileFrames)
        if (withPeaks) rebuildPeaks()
    }

    private fun map(frames: Int): FloatBuffer {
        val cap = min(frames, MAX_FRAMES + CHUNK)
        val b = raf.channel.map(FileChannel.MapMode.READ_WRITE, 0, cap.toLong() * 4)
            .order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer()
        capacity = cap
        return b
    }

    private fun ensureCapacity(frames: Int) {
        if (frames > capacity) buf = map(frames + CHUNK)
        if (withPeaks) {
            val need = frames / PEAK_BLOCK + 1
            if (need > peaks.size) peaks = peaks.copyOf(max(need, peaks.size * 2 + 1024))
        }
    }

    /** Warm the page cache, so first playback doesn't stall the audio thread. */
    fun preload() {
        try {
            val b = raf.channel.map(FileChannel.MapMode.READ_ONLY, 0, min(raf.length(), length.toLong() * 4))
            b.load()
        } catch (_: Exception) {
        }
    }

    fun get(i: Int): Float = if (i in 0 until length) buf.get(i) else 0f

    /** Reads n samples starting at [start] (may be negative) into dst; out-of-range samples are zero. */
    fun read(start: Long, dst: FloatArray, off: Int, n: Int) {
        val b = buf
        val len = length
        for (k in 0 until n) {
            val i = start + k
            dst[off + k] = if (i >= 0 && i < len) b.get(i.toInt()) else 0f
        }
    }

    /** Reads n samples starting at fractional position [start], stepping [rate] frames per sample (varispeed). */
    fun readInterp(start: Double, rate: Double, dst: FloatArray, n: Int) {
        val b = buf
        val len = length
        var pos = start
        for (k in 0 until n) {
            val i0 = kotlin.math.floor(pos).toLong()
            val fr = (pos - i0).toFloat()
            val a = if (i0 >= 0 && i0 < len) b.get(i0.toInt()) else 0f
            val c = if (i0 + 1 >= 0 && i0 + 1 < len) b.get((i0 + 1).toInt()) else 0f
            dst[k] = a + (c - a) * fr
            pos += rate
        }
    }

    fun canWrite(i: Int) = i in 0 until MAX_FRAMES

    fun write(i: Int, v: Float) {
        if (!canWrite(i)) return
        if (i >= capacity) ensureCapacity(i + 1)
        buf.put(i, v)
        if (withPeaks) {
            val p = i / PEAK_BLOCK
            if (p >= peaks.size) ensureCapacity(i + 1)
            val a = abs(v)
            val pk = peaks
            if (a > pk[p]) pk[p] = a
        }
        if (i >= length) length = i + 1
    }

    /** Raw write for journals: no peaks, grows length. */
    fun append(v: Float) = write(length, v)

    /** Sets the length; samples beyond the new length are zeroed to keep the invariant. */
    fun setLength(newLength: Int) {
        val nl = newLength.coerceIn(0, MAX_FRAMES)
        if (nl < length) {
            val b = buf
            for (i in nl until length) b.put(i, 0f)
            length = nl
            if (withPeaks) rebuildPeaks(nl, Int.MAX_VALUE)
        } else if (nl > length) {
            ensureCapacity(nl)
            length = nl
        }
    }

    fun clear() = setLength(0)

    /** Recomputes peaks for frames [from, to). */
    fun rebuildPeaks(from: Int = 0, to: Int = Int.MAX_VALUE) {
        if (!withPeaks) return
        val need = length / PEAK_BLOCK + 1
        if (need > peaks.size) peaks = peaks.copyOf(need + 1024)
        val pk = peaks
        val b = buf
        val p0 = max(0, from / PEAK_BLOCK)
        val p1 = min(pk.size, if (to == Int.MAX_VALUE) pk.size else to / PEAK_BLOCK + 1)
        for (p in p0 until p1) {
            var m = 0f
            val s = p * PEAK_BLOCK
            val e = min(length, s + PEAK_BLOCK)
            for (i in s until e) { val a = abs(b.get(i)); if (a > m) m = a }
            pk[p] = m
        }
    }

    fun isEmpty(): Boolean {
        if (length == 0) return true
        val pk = peaks
        val n = min(pk.size, length / PEAK_BLOCK + 1)
        for (i in 0 until n) if (pk[i] > 0.0001f) return false
        return true
    }

    /** Copies the used part of this track to another file (raw float32 LE). */
    fun copyTo(dst: File) {
        dst.parentFile?.mkdirs()
        RandomAccessFile(dst, "rw").use { out ->
            out.setLength(0)
            val bytes = length.toLong() * 4
            raf.channel.transferTo(0, bytes, out.channel)
        }
    }

    fun flush() {
        try { raf.channel.force(false) } catch (_: Exception) { }
    }

    fun close() {
        try { raf.close() } catch (_: Exception) { }
    }
}

/**
 * Undo journal for one track: remembers the old samples before they are overwritten,
 * as runs of contiguous frames.
 */
class Journal(val file: File) {
    private class Seg(val dst: Int, val src: Int, var len: Int)

    private val data = run { file.delete(); TrackBuffer(file, 0, withPeaks = false) }
    private val segs = ArrayList<Seg>()
    var lengthBefore = -1
        private set
    private var minPos = Int.MAX_VALUE
    private var maxPos = 0

    fun begin(track: TrackBuffer) { if (lengthBefore < 0) lengthBefore = track.length }

    val isEmpty get() = segs.isEmpty() && lengthBefore < 0

    /** Save the current value at frame i of [track] before it is overwritten. */
    fun saveOne(track: TrackBuffer, i: Int) {
        begin(track)
        val last = segs.lastOrNull()
        if (last != null && last.dst + last.len == i) {
            last.len++
        } else {
            segs.add(Seg(i, data.length, 1))
        }
        data.append(track.get(i))
        if (i < minPos) minPos = i
        if (i + 1 > maxPos) maxPos = i + 1
    }

    fun saveRange(track: TrackBuffer, start: Int, n: Int) {
        for (k in 0 until n) saveOne(track, start + k)
    }

    /** Restores the track and journals the current content into [redo], so the operation can be redone. */
    fun applyTo(track: TrackBuffer, redo: Journal) {
        redo.begin(track)
        for (s in segs.asReversed()) {
            for (k in 0 until s.len) {
                val i = s.dst + k
                redo.saveOne(track, i)
                track.write(i, data.get(s.src + k))
            }
        }
        if (lengthBefore >= 0) {
            // Restoring may have extended the length; cut back to what it was.
            val cur = track.length
            if (lengthBefore < cur) {
                // Journal the tail we zero, so redo brings it back.
                for (i in lengthBefore until cur) redo.saveOne(track, i)
            }
            track.setLength(lengthBefore)
        }
        if (minPos < maxPos) track.rebuildPeaks(minPos, maxPos)
    }

    fun dispose() {
        data.close()
        file.delete()
    }
}

/** One undoable edit: a journal per affected track. */
class Edit(val label: String, val journals: MutableMap<Int, Journal> = HashMap())
