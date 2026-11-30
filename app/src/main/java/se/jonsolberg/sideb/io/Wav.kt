/*
 * Side B – an eight-track portastudio for Android
 * Copyright (C) 2026 Jon Solberg
 * Licensed under the GNU General Public License v3 or later. See the LICENSE file for details.
 */
package se.jonsolberg.sideb.io

import java.io.BufferedOutputStream
import java.io.EOFException
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.RandomAccessFile
import kotlin.math.roundToInt

/** Streaming WAV writer. bits: 16, 24 (integer PCM) or 32 (float). */
class WavWriter(private val file: File, private val channels: Int, private val bits: Int, private val sampleRate: Int) : AutoCloseable {
    private val out = BufferedOutputStream(FileOutputStream(file), 1 shl 16)
    private var dataBytes = 0L
    private val bytesPerSample = bits / 8
    private val scratch = ByteArray(4096 * 4 * 8)

    init {
        out.write(ByteArray(44)) // header is written in close()
    }

    /** Writes n frames from interleaved float samples. */
    fun write(interleaved: FloatArray, frames: Int) {
        val total = frames * channels
        var idx = 0
        while (idx < total) {
            val chunk = minOf(total - idx, scratch.size / bytesPerSample)
            var p = 0
            for (k in 0 until chunk) {
                val v = interleaved[idx + k]
                when (bits) {
                    16 -> {
                        val s = (v.coerceIn(-1f, 1f) * 32767f).roundToInt()
                        scratch[p++] = s.toByte(); scratch[p++] = (s shr 8).toByte()
                    }
                    24 -> {
                        val s = (v.coerceIn(-1f, 1f) * 8388607f).roundToInt()
                        scratch[p++] = s.toByte(); scratch[p++] = (s shr 8).toByte(); scratch[p++] = (s shr 16).toByte()
                    }
                    else -> {
                        val s = java.lang.Float.floatToRawIntBits(v)
                        scratch[p++] = s.toByte(); scratch[p++] = (s shr 8).toByte()
                        scratch[p++] = (s shr 16).toByte(); scratch[p++] = (s shr 24).toByte()
                    }
                }
            }
            out.write(scratch, 0, p)
            dataBytes += p
            idx += chunk
        }
    }

    /** Writes n frames from separate left/right buffers (channels must be 2), or mono from left. */
    fun write(left: FloatArray, right: FloatArray?, frames: Int, tmp: FloatArray) {
        if (channels == 1) { write(left, frames); return }
        for (i in 0 until frames) { tmp[2 * i] = left[i]; tmp[2 * i + 1] = right?.get(i) ?: left[i] }
        write(tmp, frames)
    }

    override fun close() {
        out.flush()
        out.close()
        RandomAccessFile(file, "rw").use { raf ->
            val h = ByteArray(44)
            fun s(o: Int, str: String) { for (i in str.indices) h[o + i] = str[i].code.toByte() }
            fun i32(o: Int, v: Long) { h[o] = v.toByte(); h[o + 1] = (v shr 8).toByte(); h[o + 2] = (v shr 16).toByte(); h[o + 3] = (v shr 24).toByte() }
            fun i16(o: Int, v: Int) { h[o] = v.toByte(); h[o + 1] = (v shr 8).toByte() }
            s(0, "RIFF"); i32(4, 36 + dataBytes); s(8, "WAVE")
            s(12, "fmt "); i32(16, 16)
            i16(20, if (bits == 32) 3 else 1)
            i16(22, channels); i32(24, sampleRate.toLong())
            i32(28, sampleRate.toLong() * channels * bytesPerSample)
            i16(32, channels * bytesPerSample); i16(34, bits)
            s(36, "data"); i32(40, dataBytes)
            raf.seek(0); raf.write(h)
        }
    }
}

/** Streaming WAV reader for 8/16/24/32-bit integer PCM and 32/64-bit float. */
class WavReader(private val input: InputStream) {
    var sampleRate = 0; private set
    var channels = 0; private set
    private var bits = 0
    private var isFloat = false
    private var remaining = 0L
    private val hdr = ByteArray(8)

    init {
        readFully(hdr, 4)
        val riff = String(hdr, 0, 4, Charsets.US_ASCII)
        if (riff != "RIFF" && riff != "RF64") throw IOException("Not a WAV file")
        skip(4)
        readFully(hdr, 4)
        if (String(hdr, 0, 4, Charsets.US_ASCII) != "WAVE") throw IOException("Not a WAV file")
        var gotFmt = false
        while (true) {
            readFully(hdr, 8)
            val id = String(hdr, 0, 4, Charsets.US_ASCII)
            var size = le32(hdr, 4).toLong() and 0xffffffffL
            if (id == "fmt ") {
                val f = ByteArray(size.toInt())
                readFully(f, f.size)
                var fmt = le16(f, 0)
                channels = le16(f, 2)
                sampleRate = le32(f, 4)
                bits = le16(f, 14)
                if (fmt == 0xFFFE && f.size >= 26) fmt = le16(f, 24) // WAVE_FORMAT_EXTENSIBLE sub-format
                isFloat = fmt == 3
                if (fmt != 1 && fmt != 3) throw IOException("Unsupported WAV encoding ($fmt)")
                gotFmt = true
                if (size % 2 == 1L) skip(1)
            } else if (id == "data") {
                if (!gotFmt) throw IOException("Broken WAV file")
                if (size == 0xffffffffL || size == 0L) size = Long.MAX_VALUE // streaming / RF64
                remaining = size
                break
            } else {
                skip(size + (size and 1))
            }
        }
        if (channels <= 0 || sampleRate <= 0 || bits !in intArrayOf(8, 16, 24, 32, 64)) throw IOException("Unsupported WAV format")
    }

    private val bytesPerSample get() = bits / 8
    private var buf = ByteArray(0)

    /** Reads up to maxFrames frames, interleaved, into dst. Returns frames read, or 0 at the end. */
    fun read(dst: FloatArray, maxFrames: Int): Int {
        val frameBytes = bytesPerSample * channels
        var want = minOf(maxFrames.toLong() * frameBytes, remaining).toInt()
        want -= want % frameBytes
        if (want <= 0) return 0
        if (buf.size < want) buf = ByteArray(want)
        var got = 0
        while (got < want) {
            val r = input.read(buf, got, want - got)
            if (r < 0) break
            got += r
        }
        got -= got % frameBytes
        remaining -= got
        val samples = got / bytesPerSample
        var p = 0
        for (i in 0 until samples) {
            dst[i] = when {
                isFloat && bits == 32 -> java.lang.Float.intBitsToFloat(le32(buf, p))
                isFloat && bits == 64 -> java.lang.Double.longBitsToDouble(le64(buf, p)).toFloat()
                bits == 8 -> ((buf[p].toInt() and 0xff) - 128) / 128f
                bits == 16 -> le16s(buf, p) / 32768f
                bits == 24 -> ((buf[p].toInt() and 0xff) or ((buf[p + 1].toInt() and 0xff) shl 8) or (buf[p + 2].toInt() shl 16)) / 8388608f
                else -> le32(buf, p) / 2147483648f
            }
            p += bytesPerSample
        }
        return samples / channels
    }

    private fun readFully(b: ByteArray, n: Int) {
        var got = 0
        while (got < n) {
            val r = input.read(b, got, n - got)
            if (r < 0) throw EOFException()
            got += r
        }
    }

    private fun skip(n: Long) {
        var left = n
        val tmp = ByteArray(4096)
        while (left > 0) {
            val r = input.read(tmp, 0, minOf(left, tmp.size.toLong()).toInt())
            if (r < 0) throw EOFException()
            left -= r
        }
    }

    companion object {
        fun le16(b: ByteArray, o: Int) = (b[o].toInt() and 0xff) or ((b[o + 1].toInt() and 0xff) shl 8)
        fun le16s(b: ByteArray, o: Int) = (b[o].toInt() and 0xff) or (b[o + 1].toInt() shl 8)
        fun le32(b: ByteArray, o: Int) = (b[o].toInt() and 0xff) or ((b[o + 1].toInt() and 0xff) shl 8) or
            ((b[o + 2].toInt() and 0xff) shl 16) or (b[o + 3].toInt() shl 24)
        fun le64(b: ByteArray, o: Int) = (le32(b, o).toLong() and 0xffffffffL) or (le32(b, o + 4).toLong() shl 32)
    }
}

/** Streaming linear-interpolation resampler for mono audio. */
class LinearResampler(srcRate: Int, dstRate: Int, private val out: (Float) -> Unit) {
    private val step = srcRate.toDouble() / dstRate
    private var next = 0.0
    private var k = 0L
    private var prev = 0f

    fun push(x: Float) {
        if (k == 0L) {
            while (next <= 0.0) { out(x); next += step }
        } else {
            while (next <= k) {
                val frac = (next - (k - 1)).toFloat()
                out(prev + (x - prev) * frac)
                next += step
            }
        }
        prev = x
        k++
    }
}
