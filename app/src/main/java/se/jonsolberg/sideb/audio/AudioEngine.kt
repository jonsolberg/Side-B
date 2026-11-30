/*
 * Side B – an eight-track portastudio for Android
 * Copyright (C) 2026 Jon Solberg
 * Licensed under the GNU General Public License v3 or later. See the LICENSE file for details.
 */
package se.jonsolberg.sideb.audio

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioTimestamp
import android.media.AudioTrack
import android.media.MediaRecorder
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.os.SystemClock
import se.jonsolberg.sideb.R
import se.jonsolberg.sideb.project.Project
import se.jonsolberg.sideb.project.TrackState
import java.io.File
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.Executors
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.roundToLong
import kotlin.math.sin

fun Edit.dispose() = journals.values.forEach { it.dispose() }

/**
 * The real-time engine: one high-priority thread that reads the input, mixes the eight tracks
 * and writes the output in small blocks, like a tape machine that never stops turning while needed.
 */
class AudioEngine(private val ctx: Context) : InputSource {
    companion object {
        const val SR = 48000
        const val BLOCK = 192
        const val MAX_IN = 8
        const val INPUT_AUTO = "auto"
        const val INPUT_MIC = "mic"
        const val INPUT_USB = "usb"
        private val USB_TYPES = intArrayOf(
            AudioDeviceInfo.TYPE_USB_DEVICE, AudioDeviceInfo.TYPE_USB_HEADSET, AudioDeviceInfo.TYPE_USB_ACCESSORY
        )
        fun isUsb(d: AudioDeviceInfo) = d.type in USB_TYPES
    }

    interface Listener {
        fun onTransport()
        fun onDevices()
        fun onMessage(text: String)
        fun onTakeFinished()
        fun onCalibration(ms: Float?)
    }

    var listener: Listener? = null

    // ---- State shared with the UI (read freely, change through commands) ----
    @Volatile var project: Project? = null; private set
    @Volatile var playing = false; private set
    @Volatile var recording = false; private set
    @Volatile var position = 0L; private set
    @Volatile var busy = false; private set
    @Volatile var recStart = 0L; private set
    @Volatile var inputChannels = 0; private set
    @Volatile var inputName = ""; private set
    @Volatile var inputIsUsb = false; private set
    @Volatile var inputFailed = false; private set
    @Volatile var outputOk = true; private set
    private val undoStack = ArrayDeque<Edit>()
    private val redoStack = ArrayDeque<Edit>()
    val undoEdit: Edit? get() = synchronized(undoStack) { undoStack.lastOrNull() }
    val redoEdit: Edit? get() = synchronized(undoStack) { redoStack.lastOrNull() }
    val undoDepth: Int get() = synchronized(undoStack) { undoStack.size }

    /** Exact tape position; [position] is its whole-frame part (varispeed moves in fractions). */
    private var posD = 0.0
    /** Where the last play/record started, for autoreturn. */
    @Volatile var playStart = 0L; private set
    @Volatile var autoReturn = false

    // Settings (set from the UI)
    @Volatile var inputPref = INPUT_AUTO
    @Volatile var latencyAuto = true
    @Volatile var manualLatencyMs = 0f

    /** MIDI clock (24 per beat) and start/stop to connected devices. */
    @Volatile var midiOut: se.jonsolberg.sideb.io.MidiHub? = null
    @Volatile var sendClock = false
    private var clockPending = false
    private var clockTick = Long.MIN_VALUE
    private var blockNanos = 0L
    private val clockByte = byteArrayOf(0xF8.toByte())

    /** Input channel fed to the tuner (TrackState.INPUT_SUM for 1+2), or -1 when the tuner is closed. */
    @Volatile var tunerInput = -1
    val tunerRing = FloatArray(16384)
    @Volatile var tunerWrite = 0

    val trackPeak = FloatArray(TrackState.TRACKS)
    val inputPeak = FloatArray(MAX_IN)
    val masterPeak = FloatArray(2)
    @Volatile var clipped = false

    @Volatile private var autoLatency = -1.0
    @Volatile private var outBufferFrames = BLOCK * 4

    val latencyFrames: Int
        get() = if (latencyAuto) {
            if (autoLatency >= 0) autoLatency.roundToInt() else outBufferFrames + BLOCK * 2 + SR / 100
        } else (manualLatencyMs * SR / 1000f).roundToInt()

    val latencyMs: Float get() = latencyFrames * 1000f / SR
    val hasLatencyEstimate: Boolean get() = autoLatency >= 0

    // ---- Engine internals (engine thread only) ----
    private val main = Handler(Looper.getMainLooper())
    private val am = ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val cmds = ConcurrentLinkedQueue<Runnable>()
    private val jobs = Executors.newSingleThreadExecutor()
    private var thread: Thread? = null
    @Volatile private var running = false

    private var out: AudioTrack? = null
    private var outPlaying = false
    private var framesWritten = 0L
    private var outStartedAt = 0L
    private var lastUnderruns = 0
    private var nextOutTry = 0L

    private var rec: AudioRecord? = null
    private var inCh = 0
    private var framesRead = 0L
    private var nextInputTry = 0L
    @Volatile private var reopenInput = false

    private val inBuf = FloatArray(BLOCK * MAX_IN)
    private var inOffset = 0
    private val outBuf = FloatArray(BLOCK * 4)
    /** Output channels in use: 2, or 4 when the cue mix goes to outputs 3–4. */
    private var outCh = 2
    private val cueL = FloatArray(BLOCK)
    private val cueR = FloatArray(BLOCK)
    /** 0: you hear the main mix, 1: you hear the cue mix, 2: main on outputs 1–2 and cue on 3–4 (USB). */
    @Volatile var outMode = 0
        set(v) { if (field != v) { field = v; tryQuad = true; reopenOutput = true } }
    /** True when outputs 3–4 were asked for but no such device is connected. */
    @Volatile var cueSplitFailed = false; private set
    @Volatile private var reopenOutput = false
    // Automation writing state per track
    private val wasTouchVol = BooleanArray(TrackState.TRACKS)
    private val wasTouchPan = BooleanArray(TrackState.TRACKS)
    private val lastAutoPos = LongArray(TrackState.TRACKS)
    private val lastMute = BooleanArray(TrackState.TRACKS)
    private val segL = FloatArray(BLOCK)
    private val segR = FloatArray(BLOCK)
    private val mixer = Mixer(SR)
    private val click = Click(SR)
    private var take: Edit? = null
    private var takeLatency = 0
    /** Still writing the fade-out of a manual punch-out, up to this tape frame. */
    private var fadeOutEdge = Long.MIN_VALUE
    private var writing = false
    private val carryP = DoubleArray(TrackState.TRACKS) { Double.NaN }
    private val carryX = FloatArray(TrackState.TRACKS)
    private val inGain = FloatArray(TrackState.TRACKS) { 1f }
    private var wrapped = false
    private var journalCounter = 0
    private var idleFrames = Int.MAX_VALUE / 2
    private var blockCount = 0L
    private val outTs = AudioTimestamp()
    private val inTs = AudioTimestamp()
    private var calib: Calibration? = null

    private val deviceCallback = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>?) {
            reopenInput = true; listener?.onDevices()
        }

        override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>?) {
            reopenInput = true; listener?.onDevices()
        }
    }

    // ======================= Public API (UI thread) =======================

    fun start() {
        if (running) return
        running = true
        am.registerAudioDeviceCallback(deviceCallback, main)
        thread = Thread({ loop() }, "SideB-audio").also { it.start() }
    }

    fun shutdown() {
        if (!running) return
        cmds.add(Runnable { stopInternal() })
        running = false
        thread?.join(2000)
        thread = null
        am.unregisterAudioDeviceCallback(deviceCallback)
    }

    private fun post(r: () -> Unit) {
        if (thread?.isAlive == true) cmds.add(Runnable(r)) else r()
    }

    fun setProject(p: Project, onSwitched: (Project?) -> Unit) = post {
        stopInternal()
        clearHistory()
        val old = project
        project = p
        setPos(0.0)
        mixer.reset()
        main.post { onSwitched(old) }
        notifyTransport()
    }

    /** With LOOP on, playing from OUT or later starts at IN, so only the loop plays. */
    private fun toLoopStart(p: Project) {
        if (p.loop && p.locOut > p.locIn && position >= p.locOut) setPos(p.locIn.toDouble())
    }

    private fun setPos(d: Double) {
        posD = d
        position = floor(d).toLong()
        carryP.fill(Double.NaN)
    }

    private fun startPlaying() {
        playing = true
        wrapped = false
        playStart = position
        clockPending = true
        clockTick = Long.MIN_VALUE
    }

    /** Song position + start/continue, sent when the tape reaches 0 or later (after any count-in). */
    private fun sendMidiStart(p: Project) {
        val m = midiOut ?: return
        val sixteenths = floor(posD.coerceAtLeast(0.0) / (p.quarterFrames / 4)).toInt().coerceIn(0, 16383)
        m.send(byteArrayOf(0xF2.toByte(), (sixteenths and 0x7F).toByte(), ((sixteenths shr 7) and 0x7F).toByte()))
        m.send(byteArrayOf((if (sixteenths == 0) 0xFA else 0xFB).toByte()))
        // first clock at the next 1/24 beat boundary
        clockTick = floor(posD / (p.quarterFrames / 24)).toLong() - (if (posD % (p.quarterFrames / 24) == 0.0) 1 else 0)
    }

    fun play() = post {
        val p = project
        if (!busy && !playing && p != null) {
            toLoopStart(p)
            startPlaying()
            notifyTransport()
        }
    }

    fun stop() = post { stopInternal() }

    fun togglePlay() = post {
        val p = project
        if (playing) stopInternal() else if (!busy && p != null) { toLoopStart(p); startPlaying(); notifyTransport() }
    }

    fun record() = post { cmdRecord() }

    fun locate(frame: Long) = post {
        if (recording || writing) { finishTake(); recording = false }
        setPos(max(0L, frame).toDouble())
        wrapped = false
        if (playing) playStart = position
        notifyTransport()
    }

    fun nudge(frames: Long) = post {
        if (recording) return@post
        setPos(max(0L, position + frames).toDouble())
        notifyTransport()
    }

    fun inputSettingsChanged() { reopenInput = true }

    fun calibrate() = post {
        stopInternal()
        calib = Calibration()
    }

    fun cancelCalibration() = post { calib = null }

    /**
     * Runs [job] on a worker thread while the engine is stopped and leaves the tracks alone.
     * [done] is called on the main thread.
     */
    fun runJob(job: () -> Unit, done: (Throwable?) -> Unit) = post {
        stopInternal()
        busy = true
        jobs.execute {
            var err: Throwable? = null
            try { job() } catch (t: Throwable) { err = t }
            busy = false
            main.post { done(err); listener?.onTransport() }
        }
    }

    fun newJournal(p: Project, track: Int): Journal = Journal(File(p.undoDir, "j${journalCounter++}_$track.f32"))

    /** Called from jobs (or the engine): registers a finished edit on the undo history. */
    fun pushEdit(e: Edit) {
        synchronized(undoStack) {
            undoStack.addLast(e)
            while (undoStack.size > 25) undoStack.removeFirst().dispose()
            redoStack.forEach { it.dispose() }
            redoStack.clear()
        }
    }

    private fun applyEdit(p: Project, e: Edit): Edit {
        val r = Edit(e.label)
        for ((i, j) in e.journals) {
            val nj = newJournal(p, i)
            j.applyTo(p.tracks[i].buffer, nj)
            r.journals[i] = nj
        }
        e.dispose()
        return r
    }

    /** Call inside runJob. */
    fun undoNow() {
        val p = project ?: return
        val e = synchronized(undoStack) { undoStack.removeLastOrNull() } ?: return
        val r = applyEdit(p, e)
        synchronized(undoStack) { redoStack.addLast(r) }
    }

    /** Call inside runJob. */
    fun redoNow() {
        val p = project ?: return
        val e = synchronized(undoStack) { redoStack.removeLastOrNull() } ?: return
        val u = applyEdit(p, e)
        synchronized(undoStack) { undoStack.addLast(u) }
    }

    /** Forget the undo history (e.g. when the audio a journal points at is swapped out). */
    fun clearHistoryNow() = synchronized(undoStack) {
        undoStack.forEach { it.dispose() }; redoStack.forEach { it.dispose() }
        undoStack.clear(); redoStack.clear()
    }

    // ======================= Engine thread =======================

    private fun notifyTransport() { main.post { listener?.onTransport() } }
    private fun message(resId: Int, vararg args: Any) {
        val text = ctx.getString(resId, *args)
        main.post { listener?.onMessage(text) }
    }

    private var micOk = false
    private var micCheckedAt = -10_000L

    private fun hasMic(): Boolean {
        val now = SystemClock.elapsedRealtime()
        if (now - micCheckedAt > 1000) {
            micOk = ctx.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
            micCheckedAt = now
        }
        return micOk
    }

    private fun clearHistory() {
        take?.dispose(); take = null
        writing = false
        clearHistoryNow()
    }

    private fun stopInternal() {
        if (recording || writing) finishTake()
        recording = false
        if (playing) {
            playing = false
            if (sendClock && !clockPending) midiOut?.send(byteArrayOf(0xFC.toByte()))
            clockPending = false
            if (position < 0) setPos(max(0L, recStart).toDouble())
            if (autoReturn) setPos(playStart.coerceAtLeast(0).toDouble())
            idleFrames = 0
        }
        notifyTransport()
    }

    private fun finishTake() {
        writing = false
        fadeOutEdge = Long.MIN_VALUE
        val t = take ?: return
        take = null
        if (t.journals.values.any { !it.isEmpty }) {
            pushEdit(t)
        } else t.dispose()
        main.post { listener?.onTakeFinished() }
    }

    private fun cmdRecord() {
        val p = project ?: return
        if (busy) return
        if (recording) {
            recording = false
            if (playing && writing) {
                // Keep writing a few ms while fading out, then finish the take.
                fadeOutEdge = floor(posD - takeLatency * p.speed).toLong()
            } else finishTake()
            notifyTransport(); return
        }
        if (writing) finishTake()
        micCheckedAt = -10_000L
        if (!hasMic()) { message(R.string.msg_no_mic_permission); return }
        var armed = p.tracks.filter { it.armed }
        if (armed.isEmpty()) {
            val t = p.tracks.firstOrNull { it.buffer.isEmpty() }
            if (t == null) { message(R.string.msg_arm_track); return }
            t.armed = true
            armed = listOf(t)
            message(R.string.msg_auto_armed, t.name)
        }
        val e = Edit("record")
        for (t in armed) e.journals[t.index] = newJournal(p, t.index)
        take = e
        takeLatency = latencyFrames
        wrapped = false
        if (!playing) toLoopStart(p)
        recStart = position
        carryP.fill(Double.NaN)
        if (!playing) {
            startPlaying()
            playStart = recStart
            if (!p.punch && p.countInBars > 0) setPos(position - (p.barFrames * p.countInBars))
        }
        recording = true
        writing = true
        notifyTransport()
    }

    private fun runCommands() {
        while (true) {
            val c = cmds.poll() ?: break
            try { c.run() } catch (_: Exception) { }
        }
    }

    private fun loop() {
        Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO)
        while (running) {
            runCommands()
            if (busy) {
                pauseOutput(); closeInput()
                SystemClock.sleep(10)
                continue
            }
            val p = project
            val now = SystemClock.elapsedRealtime()
            val wantInput = hasMic() && (calib != null || recording || tunerInput >= 0 || (p != null && p.tracks.any { it.armed }))
            if (reopenInput) { reopenInput = false; closeInput(); nextInputTry = 0 }
            if (wantInput && rec == null && now >= nextInputTry) openInput()
            if (!wantInput && rec != null) closeInput()
            if (reopenOutput) { reopenOutput = false; closeOutput(); nextOutTry = 0 }
            if (out == null && now >= nextOutTry) openOutput()

            val active = playing || (wantInput && rec != null) || calib != null || idleFrames < SR * 3
            val o = out
            if (!active || o == null) {
                pauseOutput()
                SystemClock.sleep(10)
                continue
            }
            if (!outPlaying) {
                try { o.play(); outPlaying = true; framesWritten = 0; outStartedAt = now } catch (_: Exception) { closeOutput(); continue }
            }

            readInput()
            val c = calib
            if (c != null) {
                if (rec == null) {
                    outBuf.fill(0f)
                    if (now - c.createdAt > 4000) { calib = null; main.post { listener?.onCalibration(null) } }
                } else if (c.process(inBuf, inCh, outBuf)) {
                    calib = null
                    val ms = c.analyze()
                    main.post { listener?.onCalibration(ms) }
                }
            } else if (p != null) {
                processBlock(p)
            } else outBuf.fill(0f)

            val w = try { o.write(outBuf, 0, BLOCK * outCh, AudioTrack.WRITE_BLOCKING) } catch (_: Exception) { -1 }
            if (w < 0) {
                closeOutput(); nextOutTry = now + 1000
                continue
            }
            framesWritten += BLOCK
            if (playing || wantInput) idleFrames = 0 else idleFrames += BLOCK
            blockCount++
            if (blockCount % 50 == 0L) housekeeping(now)
        }
        runCommands()
        closeInput()
        closeOutput()
    }

    private fun processBlock(p: Project) {
        val rate = if (playing) p.speed.toDouble().coerceIn(0.5, 2.0) else 1.0
        for (t in p.tracks) inGain[t.index] = dbToGain(t.inputGainDb).let { if (t.inputGainDb <= -60f) 0f else it }
        blockNanos = System.nanoTime()
        writeAutomation(p)
        if (playing && clockPending && sendClock && posD >= 0) { clockPending = false; sendMidiStart(p) }
        feedTuner()
        var done = 0
        while (done < BLOCK) {
            var n = BLOCK - done
            val loopOn = playing && p.loop && p.locOut > p.locIn
            // LOOP switched on while playing past OUT: jump back to IN.
            if (loopOn && posD >= p.locOut) { setPos(p.locIn.toDouble()); wrapped = true }
            if (loopOn && posD < p.locOut) {
                val toEnd = ceil((p.locOut - posD) / rate).toInt()
                if (toEnd in 1 until n) n = toEnd
            }
            segment(p, done, n, rate)
            if (playing) {
                posD += n * rate
                position = floor(posD).toLong()
                if (loopOn && posD >= p.locOut) {
                    setPos(p.locIn.toDouble())
                    wrapped = true
                }
                if (position >= TrackBuffer.MAX_FRAMES) stopInternal()
            }
            done += n
        }
        // Master meter + safety clip
        var pl = 0f; var pr = 0f
        for (i in 0 until BLOCK) {
            var l = outBuf[outCh * i]; var r = outBuf[outCh * i + 1]
            val al = abs(l); val ar = abs(r)
            if (al > pl) pl = al
            if (ar > pr) pr = ar
            if (al > 1f) { l = l.coerceIn(-1f, 1f); clipped = true }
            if (ar > 1f) { r = r.coerceIn(-1f, 1f); clipped = true }
            outBuf[outCh * i] = l; outBuf[outCh * i + 1] = r
            if (outCh == 4) {
                outBuf[4 * i + 2] = outBuf[4 * i + 2].coerceIn(-1f, 1f)
                outBuf[4 * i + 3] = outBuf[4 * i + 3].coerceIn(-1f, 1f)
            }
        }
        if (pl > masterPeak[0]) masterPeak[0] = pl
        if (pr > masterPeak[1]) masterPeak[1] = pr
    }

    private fun feedTuner() {
        val ch = tunerInput
        if (ch < 0 || inCh == 0) return
        var w = tunerWrite
        val ring = tunerRing
        for (i in 0 until BLOCK) {
            val base = i * inCh
            ring[w] = when {
                ch == TrackState.INPUT_SUM -> if (inCh >= 2) (inBuf[base] + inBuf[base + 1]) * 0.5f else inBuf[base]
                ch < inCh -> inBuf[base + ch]
                else -> inBuf[base]
            }
            w = (w + 1) and (ring.size - 1)
        }
        tunerWrite = w
    }

    private val fadeFrames = SR / 200 // 5 ms crossfades at punch edges

    private fun segment(p: Project, off: Int, n: Int, rate: Double) {
        inOffset = off
        val cue = outMode != 0
        mixer.render(p, posD, rate, n, segL, segR, tape = playing, input = this, peaks = trackPeak,
            cueL = if (cue) cueL else null, cueR = if (cue) cueR else null, automation = true, live = true)

        // Armed tracks show their input level
        if (rec != null) {
            for (t in p.tracks) if (t.armed) {
                var pk = 0f
                for (i in 0 until n) { val a = abs(inputSample(t, off + i)); if (a > pk) pk = a }
                if (pk > trackPeak[t.index]) trackPeak[t.index] = pk
            }
        }

        // Recording: the input is laid onto the tape at its (latency-corrected, varispeed-scaled) position,
        // interpolated between input samples, with short crossfades at the edges.
        val tk = take
        if (writing && playing && tk != null) {
            val lat = takeLatency * rate
            for ((ti, j) in tk.journals) {
                val t = p.tracks[ti]
                if (!t.armed) continue
                val b = t.buffer
                var pPrev = carryP[ti]
                var xPrev = carryX[ti]
                for (i in 0 until n) {
                    val pt = posD + i * rate - lat
                    val x = inputSample(t, off + i)
                    if (!pPrev.isNaN() && pt > pPrev) {
                        var k = ceil(pPrev).toLong()
                        while (k < pt) {
                            val v = xPrev + (x - xPrev) * ((k - pPrev) / (pt - pPrev)).toFloat()
                            writeTape(p, b, j, k, v)
                            k++
                        }
                    }
                    pPrev = pt; xPrev = x
                }
                carryP[ti] = pPrev; carryX[ti] = xPrev
            }
            if (fadeOutEdge != Long.MIN_VALUE && posD - lat > fadeOutEdge + fadeFrames) finishTake()
        }

        // MIDI clock, time-stamped so it lines up with what comes out of the speaker
        val m = midiOut
        if (playing && sendClock && !clockPending && m != null && posD >= 0) {
            val tickF = p.quarterFrames / 24
            for (i in 0 until n) {
                val tk2 = floor((posD + i * rate) / tickF).toLong()
                if (tk2 != clockTick) {
                    clockTick = tk2
                    m.send(clockByte, 1, blockNanos + ((off + i + outBufferFrames) * 1_000_000_000L) / SR)
                }
            }
        }

        // Metronome (follows the tape, so it speeds up with varispeed like everything else)
        val countIn = recording && position < recStart
        val clickOn = countIn || (playing && (p.clickMode == 2 || (p.clickMode == 1 && recording)))
        val beat = p.beatFrames
        val lvl = p.clickLevel
        for (i in 0 until n) {
            var l = segL[i]; var r = segR[i]
            if (clickOn && lvl > 0f) {
                val f = floor(posD + i * rate).toLong()
                val b = floor(f / beat).toLong()
                val offInBeat = ((f - (b * beat).roundToLong()) / rate).toInt()
                if (offInBeat >= 0 && offInBeat < click.normal.size) {
                    val accent = Math.floorMod(b, p.beatsPerBar.toLong()) == 0L
                    val s = (if (accent) click.accent[offInBeat] else click.normal[offInBeat]) * lvl
                    l += s; r += s
                }
            }
            val o = (off + i) * outCh
            var cl = if (cue) cueL[i] else segL[i]
            var cr = if (cue) cueR[i] else segR[i]
            if (clickOn && lvl > 0f) { cl += l - segL[i]; cr += r - segR[i] }
            when {
                outCh == 4 -> { outBuf[o] = l; outBuf[o + 1] = r; outBuf[o + 2] = cl; outBuf[o + 3] = cr }
                outMode == 1 -> { outBuf[o] = cl; outBuf[o + 1] = cr }
                else -> { outBuf[o] = l; outBuf[o + 1] = r }
            }
        }
    }

    /** Touch-writes automation for tracks in WRITE: fader and pan while touched, mute when toggled. */
    private fun writeAutomation(p: Project) {
        if (!playing || posD < 0) return
        val f = position
        for (t in p.tracks) {
            val i = t.index
            if (t.autoMode != 2) { wasTouchVol[i] = false; wasTouchPan[i] = false; lastMute[i] = t.mute; continue }
            val jumped = f < lastAutoPos[i]
            if (t.touchVol) {
                val start = !wasTouchVol[i] || jumped
                t.autoVol.punch(if (start) f else lastAutoPos[i], f, t.volumeDb, start)
            }
            if (t.touchPan) {
                val start = !wasTouchPan[i] || jumped
                t.autoPan.punch(if (start) f else lastAutoPos[i], f, t.pan, start)
            }
            if (t.mute != lastMute[i]) {
                if (t.autoMute.isEmpty) t.autoMute.punch(0, 0, if (lastMute[i]) 1f else 0f, false)
                t.autoMute.punch(f, f, if (t.mute) 1f else 0f, false)
            }
            wasTouchVol[i] = t.touchVol; wasTouchPan[i] = t.touchPan
            lastMute[i] = t.mute
            lastAutoPos[i] = f
        }
    }

    /** Writes one recorded sample onto the tape, honouring punch/loop ranges and fading at the edges. */
    private fun writeTape(p: Project, b: TrackBuffer, j: Journal, k: Long, v: Float) {
        if (k < recStart || k >= TrackBuffer.MAX_FRAMES) return
        if (wrapped && p.loop && k < p.locIn) return
        var w = 1f
        // fade in from where this pass starts
        val start = if (p.punch || wrapped) max(recStart, p.locIn) else recStart
        if (k < start) return
        if (k - start < fadeFrames) w = (k - start + 1).toFloat() / fadeFrames
        if (p.punch) {
            if (k >= p.locOut + fadeFrames) return
            if (k >= p.locOut) w = minOf(w, (p.locOut + fadeFrames - k).toFloat() / fadeFrames)
        }
        if (fadeOutEdge != Long.MIN_VALUE) {
            if (k >= fadeOutEdge + fadeFrames) return
            if (k >= fadeOutEdge) w = minOf(w, (fadeOutEdge + fadeFrames - k).toFloat() / fadeFrames)
        }
        if (w <= 0f) return
        val di = k.toInt()
        j.saveOne(b, di)
        val old = b.get(di)
        b.write(di, if (w >= 1f) v else old + (v - old) * w)
    }

    private fun inputSample(t: TrackState, frame: Int): Float {
        val ch = inCh
        if (ch == 0) return 0f
        val base = frame * ch
        val x = when {
            t.input == TrackState.INPUT_SUM -> if (ch >= 2) (inBuf[base] + inBuf[base + 1]) * 0.5f else inBuf[base]
            t.input in 0 until ch -> inBuf[base + t.input]
            else -> inBuf[base]
        }
        return x * inGain[t.index]
    }

    override fun fill(t: TrackState, buf: FloatArray, n: Int): Boolean {
        if (!t.armed) return false
        val p = project
        if (recording && playing) {
            // Like tape: a track being recorded doesn't play its old audio (except outside the punch range).
            if (p != null && p.punch && (posD < p.locIn || posD >= p.locOut)) return false
            if (rec == null || !t.monitor) { buf.fill(0f, 0, n); return true }
        } else {
            if (rec == null || !t.monitor || playing) return false
        }
        for (i in 0 until n) buf[i] = inputSample(t, inOffset + i)
        return true
    }

    private fun readInput() {
        val r = rec
        if (r == null) { inBuf.fill(0f); return }
        val want = BLOCK * inCh
        var got = 0
        var err = false
        while (got < want) {
            val k = try { r.read(inBuf, got, want - got, AudioRecord.READ_BLOCKING) } catch (_: Exception) { -1 }
            if (k < 0) { err = true; break }
            if (k == 0) break
            got += k
        }
        if (got < want) inBuf.fill(0f, got, want)
        framesRead += got / max(1, inCh)
        for (c in 0 until inCh) {
            var pk = 0f
            var i = c
            while (i < want) { val a = abs(inBuf[i]); if (a > pk) pk = a; i += inCh }
            if (pk > inputPeak[c]) inputPeak[c] = pk
        }
        if (err) {
            closeInput()
            nextInputTry = SystemClock.elapsedRealtime() + 2000
        }
    }

    private fun housekeeping(now: Long) {
        val o = out ?: return
        // Grow the output buffer when it underruns.
        try {
            val u = o.underrunCount
            if (u > lastUnderruns) {
                val size = min(o.bufferCapacityInFrames, o.bufferSizeInFrames + BLOCK)
                o.setBufferSizeInFrames(size)
                outBufferFrames = o.bufferSizeInFrames
            }
            lastUnderruns = u
        } catch (_: Exception) { }
        // Estimate the round-trip latency from the stream timestamps.
        val r = rec ?: return
        if (now - outStartedAt < 1000 || calib != null) return
        try {
            if (!o.getTimestamp(outTs)) return
            if (r.getTimestamp(inTs, AudioTimestamp.TIMEBASE_MONOTONIC) != AudioRecord.SUCCESS) return
            val t = System.nanoTime()
            val outLat = (framesWritten - outTs.framePosition) - (t - outTs.nanoTime) * SR / 1e9
            val inLat = (t - inTs.nanoTime) * SR / 1e9 - (framesRead - inTs.framePosition)
            val total = outLat + inLat + BLOCK
            if (outLat in 0.0..SR * 0.4 && inLat in (-BLOCK * 2.0)..(SR * 0.4) && total in (SR * 0.002)..(SR * 0.6)) {
                autoLatency = if (autoLatency < 0) total else autoLatency * 0.9 + total * 0.1
            }
        } catch (_: Exception) { }
    }

    private fun openOutput() {
        nextOutTry = SystemClock.elapsedRealtime() + 2000
        try {
            val minBuf = AudioTrack.getMinBufferSize(SR, AudioFormat.CHANNEL_OUT_STEREO, AudioFormat.ENCODING_PCM_FLOAT)
            // Cue on outputs 3–4 needs a USB device with at least four outputs.
            val quad = if (outMode == 2 && tryQuad) am.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
                .firstOrNull { isUsb(it) && (it.channelCounts.maxOrNull() ?: 0) >= 4 } else null
            cueSplitFailed = outMode == 2 && quad == null
            val t = AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                        .build()
                )
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setEncoding(AudioFormat.ENCODING_PCM_FLOAT)
                        .setSampleRate(SR)
                        .apply { if (quad != null) setChannelIndexMask(0xF) else setChannelMask(AudioFormat.CHANNEL_OUT_STEREO) }
                        .build()
                )
                .setTransferMode(AudioTrack.MODE_STREAM)
                .setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY)
                .setBufferSizeInBytes(max(minBuf * (if (quad != null) 2 else 1), BLOCK * 4 * 4 * 8))
                .build()
            if (t.state != AudioTrack.STATE_INITIALIZED) {
                t.release()
                if (quad != null) { cueSplitFailed = true; tryQuad = false; openOutput(); return }
                outputOk = false; return
            }
            if (quad != null) t.setPreferredDevice(quad)
            outCh = if (quad != null) 4 else 2
            try { t.setBufferSizeInFrames(min(t.bufferCapacityInFrames, BLOCK * 4)) } catch (_: Exception) { }
            outBufferFrames = t.bufferSizeInFrames
            lastUnderruns = 0
            out = t
            outPlaying = false
            outputOk = true
        } catch (_: Exception) {
            outputOk = false
        }
    }

    private var tryQuad = true

    private fun pauseOutput() {
        val o = out ?: return
        if (outPlaying) {
            try { o.pause(); o.flush() } catch (_: Exception) { }
            outPlaying = false
        }
    }

    private fun closeOutput() {
        val o = out ?: return
        try { o.stop() } catch (_: Exception) { }
        o.release()
        out = null
        outPlaying = false
    }

    private fun resolveInputDevice(): AudioDeviceInfo? {
        val inputs = am.getDevices(AudioManager.GET_DEVICES_INPUTS)
        val usb = inputs.firstOrNull { isUsb(it) }
        return when (inputPref) {
            INPUT_MIC -> inputs.firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_MIC }
            INPUT_USB -> usb
            else -> usb
        }
    }

    @SuppressLint("MissingPermission")
    private fun tryOpen(source: Int, dev: AudioDeviceInfo?, ch: Int): AudioRecord? {
        return try {
            val fb = AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_FLOAT).setSampleRate(SR)
            when (ch) {
                1 -> fb.setChannelMask(AudioFormat.CHANNEL_IN_MONO)
                2 -> fb.setChannelMask(AudioFormat.CHANNEL_IN_STEREO)
                else -> fb.setChannelIndexMask((1 shl ch) - 1)
            }
            val minBuf = AudioRecord.getMinBufferSize(
                SR, if (ch == 1) AudioFormat.CHANNEL_IN_MONO else AudioFormat.CHANNEL_IN_STEREO, AudioFormat.ENCODING_PCM_FLOAT
            )
            val bytes = max(minBuf * max(1, ch / 2) * 2, BLOCK * ch * 4 * 8)
            val r = AudioRecord.Builder()
                .setAudioSource(source)
                .setAudioFormat(fb.build())
                .setBufferSizeInBytes(bytes)
                .build()
            if (r.state != AudioRecord.STATE_INITIALIZED) { r.release(); return null }
            if (dev != null) r.setPreferredDevice(dev)
            r.startRecording()
            if (r.recordingState != AudioRecord.RECORDSTATE_RECORDING) { r.release(); return null }
            r
        } catch (_: Exception) {
            null
        }
    }

    private fun openInput() {
        nextInputTry = SystemClock.elapsedRealtime() + 2000
        val dev = resolveInputDevice()
        val source = if (Build.VERSION.SDK_INT >= 29) MediaRecorder.AudioSource.VOICE_PERFORMANCE else MediaRecorder.AudioSource.MIC
        val maxCh = dev?.channelCounts?.maxOrNull() ?: 2
        val candidates = ArrayList<Int>()
        if (maxCh > 2) candidates.add(min(maxCh, MAX_IN))
        if (dev == null || maxCh >= 2 || dev.channelCounts.isEmpty()) candidates.add(2)
        candidates.add(1)
        for (ch in candidates) {
            var r = tryOpen(source, dev, ch)
            if (r == null && source != MediaRecorder.AudioSource.MIC) r = tryOpen(MediaRecorder.AudioSource.MIC, dev, ch)
            if (r == null) continue
            rec = r
            inCh = ch
            framesRead = 0
            inputChannels = ch
            inputIsUsb = dev != null && isUsb(dev)
            inputName = dev?.productName?.toString()?.takeIf { it.isNotBlank() }
                ?: ctx.getString(R.string.input_phone_mic)
            if (dev != null && !inputIsUsb) inputName = ctx.getString(R.string.input_phone_mic)
            inputFailed = false
            main.post { listener?.onDevices() }
            return
        }
        inputFailed = true
        inputChannels = 0
        main.post { listener?.onDevices() }
    }

    private fun closeInput() {
        val r = rec ?: return
        try { r.stop() } catch (_: Exception) { }
        r.release()
        rec = null
        inCh = 0
        inputChannels = 0
        inputPeak.fill(0f)
    }

    /** Measures the round trip by playing clicks and listening for them on the input. */
    private inner class Calibration {
        val createdAt = SystemClock.elapsedRealtime()
        private val pulses = 8
        private val total = (SR * (0.5 + pulses * 0.6 + 0.6)).toInt()
        private val emits = IntArray(pulses) { (SR * 0.5 + it * SR * 0.6).toInt() }
        private val data = FloatArray(total)
        private var k = 0
        private val pulseLen = 96

        fun process(input: FloatArray, ch: Int, outb: FloatArray): Boolean {
            for (i in 0 until BLOCK) {
                var s = 0f
                for (c in 0 until ch) s += abs(input[i * ch + c])
                if (k < total) data[k] = s
                var o = 0f
                for (e in emits) {
                    val d = k - e
                    if (d in 0 until pulseLen) o = (sin(2 * PI * 2000.0 * d / SR) * 0.9 * (1.0 - d.toDouble() / pulseLen)).toFloat()
                }
                for (c in 0 until outCh) outb[outCh * i + c] = o
                k++
            }
            return k >= total
        }

        fun analyze(): Float? {
            val pre = data.copyOfRange(0, emits[0]).sorted()
            val noise = if (pre.isEmpty()) 0f else pre[(pre.size * 0.99).toInt().coerceAtMost(pre.size - 1)]
            val res = ArrayList<Int>()
            for (e in emits) {
                val end = min(total, e + (SR * 0.5).toInt())
                var peak = 0f
                for (i in e until end) if (data[i] > peak) peak = data[i]
                if (peak < max(noise * 4f, 0.005f)) continue
                val thr = max(peak * 0.3f, noise * 2f)
                var onset = -1
                for (i in e until end) if (data[i] >= thr) { onset = i; break }
                if (onset >= 0) res.add(onset - e)
            }
            if (res.size < pulses / 2 + 1) return null
            res.sort()
            val med = res[res.size / 2]
            val close = res.count { abs(it - med) <= SR / 500 }
            if (close < pulses / 2 + 1) return null
            return med * 1000f / SR
        }
    }
}
