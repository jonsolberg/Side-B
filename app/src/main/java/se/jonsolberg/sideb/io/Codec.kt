/*
 * Side B – an eight-track portastudio for Android
 * Copyright (C) 2026 Jon Solberg
 * Licensed under the GNU General Public License v3 or later. See the LICENSE file for details.
 */
package se.jonsolberg.sideb.io

import android.content.Context
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import android.net.Uri
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.roundToInt

/** Decodes any audio file Android can read (mp3, m4a, ogg, flac, wav …) to float PCM. */
object AudioDecoder {
    /**
     * Calls [sink] with interleaved float samples (buffer, frames, channels, sampleRate).
     * [progress] gets 0..1 when the duration is known.
     */
    fun decode(ctx: Context, uri: Uri, progress: (Float) -> Unit, sink: (FloatArray, Int, Int, Int) -> Unit) {
        val ex = MediaExtractor()
        try {
            ex.setDataSource(ctx, uri, null)
            var track = -1
            for (i in 0 until ex.trackCount) {
                if (ex.getTrackFormat(i).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true) { track = i; break }
            }
            if (track < 0) throw IOException("No audio in file")
            ex.selectTrack(track)
            val fmt = ex.getTrackFormat(track)
            val mime = fmt.getString(MediaFormat.KEY_MIME)!!
            val durUs = if (fmt.containsKey(MediaFormat.KEY_DURATION)) fmt.getLong(MediaFormat.KEY_DURATION) else 0L
            var sr = fmt.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            var ch = fmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
            var enc = AudioFormat.ENCODING_PCM_16BIT
            val codec = MediaCodec.createDecoderByType(mime)
            codec.configure(fmt, null, null, 0)
            codec.start()
            val info = MediaCodec.BufferInfo()
            var inEos = false
            var outEos = false
            var floats = FloatArray(0)
            var idleLoops = 0
            try {
                while (!outEos) {
                    if (!inEos) {
                        val i = codec.dequeueInputBuffer(10_000)
                        if (i >= 0) {
                            val b = codec.getInputBuffer(i)!!
                            val n = ex.readSampleData(b, 0)
                            if (n < 0) {
                                codec.queueInputBuffer(i, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                                inEos = true
                            } else {
                                codec.queueInputBuffer(i, 0, n, ex.sampleTime, 0)
                                if (durUs > 0) progress((ex.sampleTime.toFloat() / durUs).coerceIn(0f, 1f))
                                ex.advance()
                            }
                        }
                    }
                    val o = codec.dequeueOutputBuffer(info, 10_000)
                    when {
                        o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                            val f = codec.outputFormat
                            sr = f.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                            ch = f.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                            if (f.containsKey(MediaFormat.KEY_PCM_ENCODING)) enc = f.getInteger(MediaFormat.KEY_PCM_ENCODING)
                        }
                        o >= 0 -> {
                            idleLoops = 0
                            val b = codec.getOutputBuffer(o)!!
                            b.position(info.offset)
                            b.limit(info.offset + info.size)
                            b.order(ByteOrder.nativeOrder())
                            val samples = when (enc) {
                                AudioFormat.ENCODING_PCM_FLOAT -> info.size / 4
                                AudioFormat.ENCODING_PCM_8BIT -> info.size
                                else -> info.size / 2
                            }
                            if (floats.size < samples) floats = FloatArray(samples)
                            when (enc) {
                                AudioFormat.ENCODING_PCM_FLOAT -> b.asFloatBuffer().get(floats, 0, samples)
                                AudioFormat.ENCODING_PCM_8BIT -> for (k in 0 until samples) floats[k] = ((b.get().toInt() and 0xff) - 128) / 128f
                                else -> { val sb = b.asShortBuffer(); for (k in 0 until samples) floats[k] = sb.get() / 32768f }
                            }
                            if (ch > 0 && samples >= ch) sink(floats, samples / ch, ch, sr)
                            codec.releaseOutputBuffer(o, false)
                            if ((info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) outEos = true
                        }
                        else -> if (inEos && ++idleLoops > 300) outEos = true // give up after ~3 s of silence
                    }
                }
            } finally {
                try { codec.stop() } catch (_: Exception) { }
                codec.release()
            }
        } finally {
            ex.release()
        }
    }
}

/** AAC-LC in an .m4a container, fed with float PCM. */
class AacWriter(file: File, private val sampleRate: Int, private val channels: Int, bitrate: Int = 256_000) : AutoCloseable {
    private val codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
    private val muxer = MediaMuxer(file.path, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
    private var trackIdx = -1
    private var muxing = false
    private var framesQueued = 0L
    private val info = MediaCodec.BufferInfo()
    private var pcm = ByteArray(0)

    init {
        val fmt = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, sampleRate, channels)
        fmt.setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
        fmt.setInteger(MediaFormat.KEY_BIT_RATE, bitrate)
        fmt.setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 16384)
        codec.configure(fmt, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        codec.start()
    }

    fun write(interleaved: FloatArray, frames: Int) {
        val bytes = frames * channels * 2
        if (pcm.size < bytes) pcm = ByteArray(bytes)
        var p = 0
        for (i in 0 until frames * channels) {
            val s = (interleaved[i].coerceIn(-1f, 1f) * 32767f).roundToInt()
            pcm[p++] = s.toByte(); pcm[p++] = (s shr 8).toByte()
        }
        var off = 0
        val frameBytes = channels * 2
        while (off < bytes) {
            val idx = codec.dequeueInputBuffer(10_000)
            if (idx >= 0) {
                val buf: ByteBuffer = codec.getInputBuffer(idx)!!
                buf.clear()
                var n = minOf(bytes - off, buf.capacity())
                n -= n % frameBytes
                buf.put(pcm, off, n)
                val ptsUs = framesQueued * 1_000_000L / sampleRate
                codec.queueInputBuffer(idx, 0, n, ptsUs, 0)
                framesQueued += n / frameBytes
                off += n
            }
            drain(false)
        }
    }

    private fun drain(eos: Boolean) {
        var waits = 0
        while (true) {
            val o = codec.dequeueOutputBuffer(info, if (eos) 10_000 else 0)
            when {
                o == MediaCodec.INFO_TRY_AGAIN_LATER -> {
                    if (!eos || ++waits > 500) return
                }
                o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                    trackIdx = muxer.addTrack(codec.outputFormat)
                    muxer.start()
                    muxing = true
                }
                o >= 0 -> {
                    val b = codec.getOutputBuffer(o)!!
                    if ((info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0) info.size = 0
                    if (info.size > 0 && muxing) {
                        b.position(info.offset)
                        b.limit(info.offset + info.size)
                        muxer.writeSampleData(trackIdx, b, info)
                    }
                    codec.releaseOutputBuffer(o, false)
                    if ((info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) return
                }
            }
        }
    }

    override fun close() {
        var queued = false
        var tries = 0
        while (!queued && tries++ < 200) {
            val idx = codec.dequeueInputBuffer(10_000)
            if (idx >= 0) {
                codec.queueInputBuffer(idx, 0, 0, framesQueued * 1_000_000L / sampleRate, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                queued = true
            } else drain(false)
        }
        drain(true)
        try { codec.stop() } catch (_: Exception) { }
        codec.release()
        try { if (muxing) muxer.stop() } catch (_: Exception) { }
        muxer.release()
    }
}
