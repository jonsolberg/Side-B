/*
 * Side B – an eight-track portastudio for Android
 * Copyright (C) 2026 Jon Solberg
 * Licensed under the GNU General Public License v3 or later. See the LICENSE file for details.
 */
package se.jonsolberg.sideb.project

import org.json.JSONArray
import org.json.JSONObject
import se.jonsolberg.sideb.audio.AudioEngine
import se.jonsolberg.sideb.audio.TrackBuffer
import java.io.File

class TrackState(val index: Int) {
    @Volatile var name = "Track ${index + 1}"
    @Volatile var volumeDb = 0f
    @Volatile var pan = 0f
    @Volatile var eqLow = 0f
    @Volatile var eqMid = 0f
    @Volatile var eqMidFreq = 1000f
    @Volatile var eqHigh = 0f
    @Volatile var lowCut = false
    @Volatile var reverbSend = 0f
    @Volatile var delaySend = 0f
    @Volatile var mute = false
    @Volatile var solo = false
    @Volatile var armed = false
    @Volatile var monitor = false
    /** Input channel (0-based), or [INPUT_SUM] for channels 1+2 summed. */
    @Volatile var input = 0
    /** Input trim in dB, applied while recording and monitoring. */
    @Volatile var inputGainDb = 0f
    /** One-knob compressor amount 0..1. */
    @Volatile var comp = 0f
    /** Level in the cue (headphone) mix, as a gain relative to the main mix: 1 = same. */
    @Volatile var cue = 1f
    /** Automation: 0 off, 1 read, 2 write (touch). */
    @Volatile var autoMode = 0
    val autoVol = AutoLane()
    val autoPan = AutoLane()
    val autoMute = AutoLane(stepped = true)
    /** Set by the UI while a finger is on the fader / pan knob (for touch-writing). */
    @Volatile var touchVol = false
    @Volatile var touchPan = false
    /** What the live mixer actually used last block (so the UI can show automation moving). */
    @Volatile var effVolDb = 0f
    @Volatile var effPan = 0f
    @Volatile var effMute = false
    val hasAutomation get() = !autoVol.isEmpty || !autoPan.isEmpty || !autoMute.isEmpty
    lateinit var buffer: TrackBuffer
    /** Virtual takes: the active one is [buffer]; lengths of all takes (the active one's is live). */
    @Volatile var take = 0
    val takeLengths = ArrayList<Int>().apply { add(0) }
    val takeCount: Int get() = takeLengths.size

    fun toJson(length: Int) = JSONObject().apply {
        put("name", name); put("volumeDb", volumeDb.toDouble()); put("pan", pan.toDouble())
        put("eqLow", eqLow.toDouble()); put("eqMid", eqMid.toDouble()); put("eqMidFreq", eqMidFreq.toDouble())
        put("eqHigh", eqHigh.toDouble()); put("lowCut", lowCut)
        put("reverbSend", reverbSend.toDouble()); put("delaySend", delaySend.toDouble())
        put("mute", mute); put("solo", solo); put("monitor", monitor); put("input", input)
        put("inputGainDb", inputGainDb.toDouble()); put("comp", comp.toDouble())
        put("cue", cue.toDouble()); put("autoMode", autoMode)
        put("autoVol", autoVol.toJson()); put("autoPan", autoPan.toJson()); put("autoMute", autoMute.toJson())
        put("length", length)
        put("take", take)
        put("takeLengths", JSONArray().apply { takeLengths.forEachIndexed { k, l -> put(if (k == take) length else l) } })
    }

    fun fromJson(o: JSONObject) {
        name = o.optString("name", name)
        volumeDb = o.optDouble("volumeDb", 0.0).toFloat()
        pan = o.optDouble("pan", 0.0).toFloat()
        eqLow = o.optDouble("eqLow", 0.0).toFloat()
        eqMid = o.optDouble("eqMid", 0.0).toFloat()
        eqMidFreq = o.optDouble("eqMidFreq", 1000.0).toFloat()
        eqHigh = o.optDouble("eqHigh", 0.0).toFloat()
        lowCut = o.optBoolean("lowCut", false)
        reverbSend = o.optDouble("reverbSend", 0.0).toFloat()
        delaySend = o.optDouble("delaySend", 0.0).toFloat()
        mute = o.optBoolean("mute", false)
        solo = o.optBoolean("solo", false)
        monitor = o.optBoolean("monitor", false)
        input = o.optInt("input", 0)
        inputGainDb = o.optDouble("inputGainDb", 0.0).toFloat()
        comp = o.optDouble("comp", 0.0).toFloat()
        cue = o.optDouble("cue", 1.0).toFloat()
        autoMode = o.optInt("autoMode", 0)
        autoVol.fromJson(o.optJSONArray("autoVol")); autoPan.fromJson(o.optJSONArray("autoPan")); autoMute.fromJson(o.optJSONArray("autoMute"))
        takeLengths.clear()
        val tl = o.optJSONArray("takeLengths")
        if (tl != null && tl.length() > 0) for (k in 0 until tl.length()) takeLengths.add(tl.optInt(k, 0))
        else takeLengths.add(o.optInt("length", 0))
        take = o.optInt("take", 0).coerceIn(0, takeLengths.size - 1)
    }

    companion object {
        const val INPUT_SUM = 100
        const val TRACKS = 8
        /** Strips shown side by side on the desk; the rest are a bank switch away. */
        const val BANK = 4
    }
}

class FxState {
    @Volatile var reverbSize = 0.6f
    @Volatile var reverbTone = 0.5f
    @Volatile var reverbReturn = 0.8f
    @Volatile var delayMs = 350f
    @Volatile var delaySync = 3        // index in DelaySync, 0 = free (ms)
    @Volatile var delayFeedback = 0.35f
    @Volatile var delayTone = 0.5f
    @Volatile var delayPingPong = true
    @Volatile var delayReturn = 0.7f

    fun toJson() = JSONObject().apply {
        put("reverbSize", reverbSize.toDouble()); put("reverbTone", reverbTone.toDouble())
        put("reverbReturn", reverbReturn.toDouble()); put("delayMs", delayMs.toDouble())
        put("delaySync", delaySync); put("delayFeedback", delayFeedback.toDouble())
        put("delayTone", delayTone.toDouble()); put("delayPingPong", delayPingPong)
        put("delayReturn", delayReturn.toDouble())
    }

    fun fromJson(o: JSONObject) {
        reverbSize = o.optDouble("reverbSize", 0.6).toFloat()
        reverbTone = o.optDouble("reverbTone", 0.5).toFloat()
        reverbReturn = o.optDouble("reverbReturn", 0.8).toFloat()
        delayMs = o.optDouble("delayMs", 350.0).toFloat()
        delaySync = o.optInt("delaySync", 3)
        delayFeedback = o.optDouble("delayFeedback", 0.35).toFloat()
        delayTone = o.optDouble("delayTone", 0.5).toFloat()
        delayPingPong = o.optBoolean("delayPingPong", true)
        delayReturn = o.optDouble("delayReturn", 0.7).toFloat()
    }
}

class Project private constructor(val dir: File) {
    val id: String get() = dir.name
    @Volatile var name = "Untitled"
    var created = System.currentTimeMillis()
    var modified = System.currentTimeMillis()
    @Volatile var bpm = 120f
    @Volatile var beatsPerBar = 4
    /** The bottom of the time signature: 2, 4, 8 or 16. The BPM counts this note. */
    @Volatile var beatUnit = 4
    @Volatile var masterDb = 0f
    @Volatile var locIn = 0L
    @Volatile var locOut = AudioEngine.SR * 8L
    @Volatile var loop = false
    @Volatile var punch = false
    /** 0 = off, 1 = while recording, 2 = always */
    @Volatile var clickMode = 1
    @Volatile var clickLevel = 0.5f
    @Volatile var countInBars = 1
    /** Varispeed: tape speed, 1 = normal. */
    @Volatile var speed = 1f
    @Volatile var masterLimit = false
    /** Master balance −1 (left) … +1 (right). */
    @Volatile var masterBal = 0f
    /** Master in mono, to check how the mix holds up on a single speaker. */
    @Volatile var masterMono = false
    /** Named locate points, kept sorted by frame. */
    val markers = java.util.concurrent.CopyOnWriteArrayList<Marker>()
    val tracks = Array(TrackState.TRACKS) { TrackState(it) }
    val fx = FxState()

    val lengthFrames: Int get() = tracks.maxOf { it.buffer.length }
    val beatFrames: Double get() = AudioEngine.SR * 60.0 / bpm
    val barFrames: Double get() = beatFrames * beatsPerBar
    /** A quarter note, for MIDI clock and synced delays. */
    val quarterFrames: Double get() = beatFrames * beatUnit / 4.0
    val isEmpty: Boolean get() = tracks.all { it.buffer.isEmpty() }

    fun sortMarkers() {
        val sorted = markers.sortedBy { it.frame }
        markers.clear(); markers.addAll(sorted)
    }

    fun trackFile(i: Int) = File(dir, "track${i + 1}.f32")
    /** Take 0 is the classic track file; more takes sit beside it. */
    fun takeFile(i: Int, k: Int) = if (k == 0) trackFile(i) else File(dir, "track${i + 1}_t${k + 1}.f32")
    val undoDir: File get() = File(dir, "undo")

    fun toJson(): JSONObject = JSONObject().apply {
        put("format", 1)
        put("name", name); put("created", created); put("modified", modified)
        put("sampleRate", AudioEngine.SR)
        put("bpm", bpm.toDouble()); put("beatsPerBar", beatsPerBar); put("beatUnit", beatUnit)
        put("masterDb", masterDb.toDouble())
        put("locIn", locIn); put("locOut", locOut); put("loop", loop); put("punch", punch)
        put("clickMode", clickMode); put("clickLevel", clickLevel.toDouble()); put("countInBars", countInBars)
        put("fx", fx.toJson())
        put("speed", speed.toDouble()); put("masterLimit", masterLimit)
        put("masterBal", masterBal.toDouble()); put("masterMono", masterMono)
        put("markers", JSONArray().apply { markers.forEach { m -> put(JSONObject().put("name", m.name).put("frame", m.frame)) } })
        put("tracks", JSONArray().apply { tracks.forEach { put(it.toJson(it.buffer.length)) } })
    }

    private fun applyJson(o: JSONObject): IntArray {
        name = o.optString("name", name)
        created = o.optLong("created", created)
        modified = o.optLong("modified", modified)
        bpm = o.optDouble("bpm", 120.0).toFloat().coerceIn(30f, 300f)
        beatsPerBar = o.optInt("beatsPerBar", 4).coerceIn(1, 32)
        beatUnit = o.optInt("beatUnit", 4).let { if (it in intArrayOf(1, 2, 4, 8, 16, 32)) it else 4 }
        masterDb = o.optDouble("masterDb", 0.0).toFloat()
        locIn = o.optLong("locIn", 0)
        locOut = o.optLong("locOut", AudioEngine.SR * 8L)
        loop = o.optBoolean("loop", false)
        punch = o.optBoolean("punch", false)
        clickMode = o.optInt("clickMode", 1)
        clickLevel = o.optDouble("clickLevel", 0.5).toFloat()
        countInBars = o.optInt("countInBars", 1)
        o.optJSONObject("fx")?.let { fx.fromJson(it) }
        speed = o.optDouble("speed", 1.0).toFloat().coerceIn(0.5f, 2f)
        masterLimit = o.optBoolean("masterLimit", false)
        masterBal = o.optDouble("masterBal", 0.0).toFloat().coerceIn(-1f, 1f)
        masterMono = o.optBoolean("masterMono", false)
        markers.clear()
        o.optJSONArray("markers")?.let { a ->
            for (i in 0 until a.length()) a.optJSONObject(i)?.let { m -> markers.add(Marker(m.optString("name", "Marker"), m.optLong("frame", 0))) }
        }
        sortMarkers()
        val lengths = IntArray(TrackState.TRACKS)
        o.optJSONArray("tracks")?.let { arr ->
            for (i in 0 until minOf(arr.length(), TrackState.TRACKS)) {
                val t = arr.getJSONObject(i)
                tracks[i].fromJson(t)
                lengths[i] = t.optInt("length", 0)
            }
        }
        return lengths
    }

    /** Switches track [i] to take [k] (engine must be idle). */
    fun switchTake(i: Int, k: Int) {
        val t = tracks[i]
        if (k == t.take || k !in 0 until t.takeCount) return
        t.takeLengths[t.take] = t.buffer.length
        t.buffer.flush(); t.buffer.close()
        t.take = k
        t.buffer = TrackBuffer(takeFile(i, k), t.takeLengths[k])
    }

    /** Adds a take to track [i] – empty, or a copy of the current one – and switches to it. */
    fun newTake(i: Int, copyCurrent: Boolean) {
        val t = tracks[i]
        val k = t.takeCount
        val f = takeFile(i, k)
        f.delete()
        t.takeLengths[t.take] = t.buffer.length
        if (copyCurrent) { t.buffer.flush(); t.buffer.copyTo(f); t.takeLengths.add(t.buffer.length) } else t.takeLengths.add(0)
        switchTake(i, k)
    }

    /** Deletes take [k] of track [i]; the files after it move down one place. The last take can't be deleted. */
    fun deleteTake(i: Int, k: Int) {
        val t = tracks[i]
        if (t.takeCount <= 1 || k !in 0 until t.takeCount) return
        t.takeLengths[t.take] = t.buffer.length
        val active = t.take
        // Step off the take being deleted, and close the active file while files are renamed.
        t.buffer.flush(); t.buffer.close()
        takeFile(i, k).delete()
        for (m in k + 1 until t.takeCount) takeFile(i, m).renameTo(takeFile(i, m - 1))
        t.takeLengths.removeAt(k)
        t.take = when {
            active == k -> (k - 1).coerceAtLeast(0)
            active > k -> active - 1
            else -> active
        }
        t.buffer = TrackBuffer(takeFile(i, t.take), t.takeLengths[t.take])
    }

    fun save() {
        modified = System.currentTimeMillis()
        tracks.forEach { it.buffer.flush() }
        val tmp = File(dir, "project.json.tmp")
        tmp.writeText(toJson().toString(2))
        tmp.renameTo(File(dir, "project.json"))
    }

    fun close() {
        tracks.forEach { it.buffer.close() }
        undoDir.deleteRecursively()
    }

    companion object {
        fun create(dir: File, name: String): Project {
            dir.mkdirs()
            val p = Project(dir)
            p.name = name
            for (i in 0 until TrackState.TRACKS) {
                p.trackFile(i).delete()
                p.tracks[i].buffer = TrackBuffer(p.trackFile(i), 0)
            }
            p.save()
            return p
        }

        fun load(dir: File): Project {
            val p = Project(dir)
            val f = File(dir, "project.json")
            val lengths = if (f.exists()) p.applyJson(JSONObject(f.readText())) else IntArray(TrackState.TRACKS)
            for (i in 0 until TrackState.TRACKS) {
                val t = p.tracks[i]
                t.buffer = TrackBuffer(p.takeFile(i, t.take), lengths[i])
            }
            p.undoDir.deleteRecursively()
            return p
        }

        /** Reads just the summary of a project, without mapping its audio. */
        fun readInfo(dir: File): ProjectInfo? {
            val f = File(dir, "project.json")
            if (!f.exists()) return null
            return try {
                val o = JSONObject(f.readText())
                var len = 0
                o.optJSONArray("tracks")?.let { a -> for (i in 0 until a.length()) len = maxOf(len, a.getJSONObject(i).optInt("length", 0)) }
                ProjectInfo(dir.name, o.optString("name", "Untitled"), o.optLong("modified", f.lastModified()), len)
            } catch (_: Exception) {
                null
            }
        }
    }
}

data class Marker(var name: String, var frame: Long)

data class ProjectInfo(val id: String, val name: String, val modified: Long, val lengthFrames: Int)
