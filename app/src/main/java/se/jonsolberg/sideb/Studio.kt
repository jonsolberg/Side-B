/*
 * Side B – an eight-track portastudio for Android
 * Copyright (C) 2026 Jon Solberg
 * Licensed under the GNU General Public License v3 or later. See the LICENSE file for details.
 */
package se.jonsolberg.sideb

import android.content.Context
import se.jonsolberg.sideb.audio.AudioEngine
import se.jonsolberg.sideb.io.MidiHub
import se.jonsolberg.sideb.project.Project
import se.jonsolberg.sideb.project.ProjectStore
import java.io.File
import java.lang.ref.WeakReference

/** App-wide singletons, so the engine and the open project survive activity re-creation. */
object Studio {
    lateinit var engine: AudioEngine
        private set
    lateinit var store: ProjectStore
        private set
    lateinit var midi: MidiHub
        private set
    /** The project the UI shows. The engine switches to it asynchronously. */
    var project: Project? = null

    /** The visible main screen, if any (pedal actions that need dialogs go through it). */
    var ui: WeakReference<MainActivity>? = null

    /** Audio clipboard for the edit tools. */
    lateinit var clipFile: File
        private set
    @Volatile var clipFrames = 0

    fun init(ctx: Context) {
        if (::engine.isInitialized) return
        val app = ctx.applicationContext
        engine = AudioEngine(app)
        store = ProjectStore(app)
        midi = MidiHub(app)
        engine.midiOut = midi
        clipFile = File(app.cacheDir, "clipboard.f32")
        midi.listener = { key -> onPedal(app, key) }
        midi.start()
        TactusLink.init(app)
    }

    /** Tempo, time signature and play/stop to Tactus on a Garmin watch (if there is one). */
    fun tellTactus() {
        val p = project ?: return
        TactusLink.send(p.bpm * p.speed, "${p.beatsPerBar}/${p.beatUnit}", engine.playing)
    }

    /** Routes a foot-switch / MIDI event: to learning or the screen if it's open, otherwise straight to the transport. */
    private fun onPedal(ctx: Context, key: String) {
        val a = ui?.get()
        if (a != null) { a.onPedal(key); return }
        val prefs = ctx.getSharedPreferences(MainActivity.PREFS, Context.MODE_PRIVATE)
        when (Foot.actionFor(prefs, key)) {
            Foot.Action.PLAY_STOP -> engine.togglePlay()
            Foot.Action.RECORD -> engine.record()
            Foot.Action.STOP -> engine.stop()
            Foot.Action.TO_START -> engine.locate(0)
            Foot.Action.LOOP -> project?.let { it.loop = !it.loop }
            Foot.Action.PUNCH -> project?.let { it.punch = !it.punch }
            else -> if (prefs.getBoolean("midiFollow", true)) when (key) {
                "rt:start", "rt:continue" -> engine.play()
                "rt:stop" -> engine.stop()
            }
        }
    }
}

/** Foot-switch actions and their learned buttons. */
object Foot {
    enum class Action(val label: Int) {
        PLAY_STOP(R.string.foot_play_stop), RECORD(R.string.foot_record), STOP(R.string.stop),
        TO_START(R.string.to_start), UNDO(R.string.undo), LOOP(R.string.b_loop), PUNCH(R.string.b_punch),
        MARK(R.string.foot_mark), PREV(R.string.foot_prev), NEXT(R.string.foot_next)
    }

    fun keyFor(prefs: android.content.SharedPreferences, a: Action): String? = prefs.getString("foot_" + a.name, null)

    fun actionFor(prefs: android.content.SharedPreferences, key: String): Action? =
        Action.values().firstOrNull { keyFor(prefs, it) == key }

    fun assign(prefs: android.content.SharedPreferences, a: Action, key: String?) {
        val e = prefs.edit()
        // One button, one action.
        if (key != null) Action.values().forEach { if (keyFor(prefs, it) == key) e.remove("foot_" + it.name) }
        if (key == null) e.remove("foot_" + a.name) else e.putString("foot_" + a.name, key)
        e.apply()
    }
}
