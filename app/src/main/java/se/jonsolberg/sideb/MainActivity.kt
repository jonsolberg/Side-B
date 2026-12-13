/*
 * Side B – an eight-track portastudio for Android
 * Copyright (C) 2026 Jon Solberg
 *
 * This program is free software: you can redistribute it and/or modify it under the terms of the
 * GNU General Public License as published by the Free Software Foundation, either version 3 of the
 * License, or (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful, but WITHOUT ANY WARRANTY; without
 * even the implied warranty of MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE. See the
 * GNU General Public License for more details.
 */
package se.jonsolberg.sideb

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Choreographer
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.WindowManager
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.PopupWindow
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import se.jonsolberg.sideb.audio.AudioEngine
import se.jonsolberg.sideb.project.Project
import se.jonsolberg.sideb.project.TrackState
import se.jonsolberg.sideb.ui.ChannelStrip
import se.jonsolberg.sideb.ui.MasterStrip
import se.jonsolberg.sideb.ui.Pal
import se.jonsolberg.sideb.ui.PillButton
import se.jonsolberg.sideb.ui.StripCallbacks
import se.jonsolberg.sideb.ui.TimelineView
import se.jonsolberg.sideb.ui.TransportKey
import se.jonsolberg.sideb.ui.dp
import se.jonsolberg.sideb.ui.dpi
import se.jonsolberg.sideb.ui.panelBackground
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors
import kotlin.math.abs
import kotlin.math.floor

class MainActivity : Activity(), AudioEngine.Listener, StripCallbacks, TimelineView.Callbacks {
    companion object {
        const val REQ_MIC = 1
        const val REQ_SAVE_MIX = 10
        const val REQ_SAVE_STEMS = 11
        const val REQ_SAVE_BACKUP = 12
        const val REQ_IMPORT_AUDIO = 13
        const val REQ_IMPORT_BACKUP = 14
        const val REQ_IMPORT_STEMS_TREE = 15
        const val REQ_IMPORT_STEMS_FILES = 16
        const val PREFS = "sideb"
    }

    val engine get() = Studio.engine
    val project: Project? get() = Studio.project
    val handler = Handler(Looper.getMainLooper())
    val io = Executors.newSingleThreadExecutor()
    lateinit var prefs: SharedPreferences

    // Views
    lateinit var timeline: TimelineView
    private lateinit var scroll: ScrollView
    private lateinit var projectName: TextView
    private lateinit var timeText: TextView
    private lateinit var barText: TextView
    private lateinit var stateText: TextView
    private lateinit var tempoBtn: PillButton
    private var moreButton: View? = null
    private lateinit var speedKnob: se.jonsolberg.sideb.ui.KnobView
    private lateinit var inputBtn: PillButton
    private lateinit var undoBtn: ImageButton
    private lateinit var redoBtn: ImageButton
    private lateinit var loopBtn: PillButton
    private lateinit var punchBtn: PillButton
    private lateinit var clickBtn: PillButton
    private lateinit var mixTab: PillButton
    private lateinit var eqTab: PillButton
    private val strips = ArrayList<ChannelStrip>()
    private lateinit var stripRow: LinearLayout
    private lateinit var bankTab: se.jonsolberg.sideb.ui.BankTab
    private var bankBtns: List<PillButton> = emptyList()
    /** Which four strips the desk shows: 0 = 1–4, 1 = 5–8. */
    var bank = 0; private set
    private lateinit var master: MasterStrip
    private lateinit var keyPlay: TransportKey
    private lateinit var keyRec: TransportKey
    private lateinit var keyStop: TransportKey

    private var resumed = false
    private var lastInputLabel = ""
    private var lastUndo: Any? = null
    private var lastRedo: Any? = null

    // ======================= Lifecycle =======================

    override fun attachBaseContext(newBase: android.content.Context) = super.attachBaseContext(Lang.wrap(newBase))

    override fun onCreate(savedInstanceState: Bundle?) {
        prefs = getSharedPreferences(PREFS, MODE_PRIVATE)
        if (BuildConfig.DEBUG) intent?.getStringExtra("theme")?.let { prefs.edit().putString("theme", it).commit() }
        val mode = prefs.getString("theme", "auto")
        val night = (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
        val dark = mode == "dark" || (mode != "light" && night)
        Pal.apply(dark)
        setTheme(if (dark) R.style.Theme_SideB else R.style.Theme_SideB_Light)
        super.onCreate(savedInstanceState)
        Studio.init(this)
        engine.inputPref = prefs.getString("inputPref", AudioEngine.INPUT_AUTO) ?: AudioEngine.INPUT_AUTO
        engine.latencyAuto = prefs.getBoolean("latencyAuto", true)
        engine.manualLatencyMs = prefs.getFloat("latencyMs", 0f)
        engine.autoReturn = prefs.getBoolean("autoReturn", false)
        updateKeepScreen()
        @Suppress("DEPRECATION")
        if (Build.VERSION.SDK_INT < 35) {
            window.statusBarColor = Pal.BG
            window.navigationBarColor = Pal.BG
        }
        setContentView(buildUi())
        if (!dark) lightSystemBars()

        val current = Studio.project
        if (current != null && engine.project === current) {
            // Re-created (e.g. after a theme change): keep the engine, the position and the undo history.
            bindProject()
        } else {
            val p = current ?: run {
                val last = prefs.getString("lastProject", null)
                val loaded = try { if (last != null && Studio.store.exists(last)) Studio.store.open(last) else null } catch (_: Exception) { null }
                loaded ?: Studio.store.create(newProjectName())
            }
            openProject(p, force = true)
        }
        if (BuildConfig.DEBUG && intent?.getBooleanExtra("demo", false) == true) runDemo(intent.getStringExtra("shot") ?: "main")

        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            val perms = if (Build.VERSION.SDK_INT >= 33) arrayOf(Manifest.permission.RECORD_AUDIO, Manifest.permission.POST_NOTIFICATIONS)
            else arrayOf(Manifest.permission.RECORD_AUDIO)
            requestPermissions(perms, REQ_MIC)
        }
    }

    private var backgrounded = false

    override fun onStart() {
        super.onStart()
        backgrounded = false
        Studio.ui = java.lang.ref.WeakReference(this)
        engine.listener = this
        engine.sendClock = prefs.getBoolean("midiClock", false)
        engine.outMode = prefs.getInt("outMode", 0)
        engine.start()
    }

    override fun onResume() {
        super.onResume()
        resumed = true
        Choreographer.getInstance().postFrameCallback(frame)
        refreshAll()
    }

    override fun onPause() {
        super.onPause()
        resumed = false
        saveNow()
    }

    override fun onStop() {
        super.onStop()
        if (Studio.ui?.get() === this) Studio.ui = null
        if (engine.playing) {
            // The tape is running: keep going in the background (TransportService holds us up).
            backgrounded = true
        } else {
            engine.shutdown()
            if (engine.listener === this) engine.listener = null
        }
    }

    // ---------------- foot switches ----------------

    /** Set while a pedal button is being learned. */
    var learn: ((String) -> Unit)? = null

    fun onPedal(key: String) {
        learn?.let { it(key); return }
        val a = Foot.actionFor(prefs, key)
        if (a != null) { perform(a); return }
        if (prefs.getBoolean("midiFollow", true)) when (key) {
            "rt:start", "rt:continue" -> engine.play()
            "rt:stop" -> engine.stop()
        }
    }

    fun perform(a: Foot.Action) {
        val p = project ?: return
        when (a) {
            Foot.Action.PLAY_STOP -> engine.togglePlay()
            Foot.Action.RECORD -> engine.record()
            Foot.Action.STOP -> engine.stop()
            Foot.Action.TO_START -> engine.locate(0)
            Foot.Action.UNDO -> if (engine.undoEdit != null && !engine.busy) Dialogs.undo(this)
            Foot.Action.LOOP -> { p.loop = !p.loop; refreshAll(); saveSoon() }
            Foot.Action.PUNCH -> { p.punch = !p.punch; refreshAll(); saveSoon() }
            Foot.Action.MARK -> Dialogs.addMarker(this)
            Foot.Action.PREV -> jumpToMark(-1)
            Foot.Action.NEXT -> jumpToMark(1)
        }
    }

    override fun onKeyDown(keyCode: Int, event: android.view.KeyEvent): Boolean {
        if (keyCode != android.view.KeyEvent.KEYCODE_BACK && event.repeatCount == 0) {
            val key = "key:$keyCode"
            learn?.let { it(key); return true }
            Foot.actionFor(prefs, key)?.let { perform(it); return true }
        }
        return super.onKeyDown(keyCode, event)
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQ_MIC) {
            if (grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED) engine.inputSettingsChanged()
            else toast(getString(R.string.msg_no_mic_permission))
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (resultCode != RESULT_OK || data == null) return
        if (requestCode == REQ_IMPORT_STEMS_FILES) {
            val uris = ArrayList<Uri>()
            data.clipData?.let { c -> for (i in 0 until c.itemCount) uris += c.getItemAt(i).uri }
            if (uris.isEmpty()) data.data?.let { uris += it }
            if (uris.isNotEmpty()) Dialogs.doImportStems(this, null, uris)
            return
        }
        val uri = data.data ?: return
        if (requestCode == REQ_IMPORT_STEMS_TREE) { Dialogs.doImportStems(this, uri, emptyList()); return }
        when (requestCode) {
            REQ_SAVE_MIX -> Dialogs.doSaveMix(this, uri)
            REQ_SAVE_STEMS -> Dialogs.doSaveStems(this, uri)
            REQ_SAVE_BACKUP -> Dialogs.doSaveBackup(this, uri)
            REQ_IMPORT_AUDIO -> Dialogs.doImportAudio(this, uri)
            REQ_IMPORT_BACKUP -> Dialogs.doImportBackup(this, uri)
        }
    }

    @Suppress("DEPRECATION")
    private fun lightSystemBars() {
        if (Build.VERSION.SDK_INT >= 30) {
            val f = android.view.WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or android.view.WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
            window.insetsController?.setSystemBarsAppearance(f, f)
        } else {
            window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR or View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
        }
    }

    // ======================= Projects =======================

    fun newProjectName(): String =
        getString(R.string.new_project_name, SimpleDateFormat("d MMM HH:mm", Locale.getDefault()).format(Date()))

    /** Debug builds only: opens a synthesized demo song and a given screen, for the README screenshots. */
    private fun runDemo(shot: String) {
        val existing = Studio.store.list().firstOrNull { it.name == "Rainy Tuesday" }
        val p = if (existing != null) Studio.store.open(existing.id) else DemoSong.create(Studio.store)
        openProject(p)
        engine.locate((p.barFrames * 6.25).toLong())
        if (shot == "main" || shot == "mixer" || shot == "eq") handler.postDelayed({ engine.play() }, 800)
        handler.postDelayed({
            val bottom = scroll.getChildAt(0).height
            if (shot != "bank2") setBank(0, false)
            when (shot) {
                "mixer" -> scroll.scrollTo(0, bottom)
                "eq" -> { setEqPage(true); scroll.scrollTo(0, bottom) }
                "bank2" -> { setBank(1, false); scroll.scrollTo(0, bottom) }
                "timing" -> project?.let { p -> Dialogs.timing(this, 0, (p.barFrames * 2).toLong(), (p.barFrames * 3.8).toLong()) }
                "select" -> project?.let { p -> timeline.pasteLane = 4; timeline.setSelection(2, (p.barFrames * 9).toLong(), (p.barFrames * 11).toLong()) }
                "fx" -> Dialogs.effects(this)
                "export" -> Dialogs.export(this)
                "projects" -> Dialogs.projects(this)
                "track" -> Dialogs.trackMenu(this, 3)
                "manual" -> openManual()
                "speed" -> Dialogs.varispeed(this)
                "tuner" -> Dialogs.tuner(this, demo = true)
                "settings" -> moreButton?.let { showMenu(it) }
                "tempo" -> Dialogs.tempo(this)
                "audio" -> Dialogs.audioSettings(this)
                "input" -> Dialogs.inputPick(this, 0)
                "markers" -> Dialogs.markers(this)
                "takes" -> Dialogs.takes(this, 2)
                "edit" -> Dialogs.editRange(this, 2)
                "pedals" -> Dialogs.pedals(this)
                "markermenu" -> project?.markers?.getOrNull(1)?.let { Dialogs.markerMenu(this, it) }
                "about" -> Dialogs.about(this)
            }
        }, 2500)
    }

    /** Switches the UI and the engine to [p]. [after] runs once the engine has let go of the old project. */
    fun openProject(p: Project, force: Boolean = false, after: (() -> Unit)? = null) {
        val old = Studio.project
        if (old === p && !force) return
        if (old != null && old !== p) old.save()
        Studio.project = p
        p.tracks.forEach { it.armed = false }
        engine.setProject(p) { prev ->
            if (prev != null && prev !== p) prev.close()
            after?.invoke()
        }
        prefs.edit().putString("lastProject", p.id).apply()
        bindProject()
        io.execute { p.tracks.forEach { it.buffer.preload() } }
    }

    fun bindProject(zoom: Boolean = true) {
        val p = project ?: return
        projectName.text = p.name
        strips.forEachIndexed { i, s -> s.bind(p.tracks[i]) }
        timeline.clearSelection()
        master.bind(p)
        timeline.project = p
        if (zoom) timeline.post { timeline.zoomToFit() }
        refreshAll()
    }

    private val saveRunnable = Runnable { saveNow() }

    /** Debounced autosave of the project settings (the audio is already on disk). */
    fun saveSoon() {
        handler.removeCallbacks(saveRunnable)
        handler.postDelayed(saveRunnable, 1500)
    }

    fun saveNow() {
        handler.removeCallbacks(saveRunnable)
        val p = project ?: return
        io.execute { try { p.save() } catch (_: Exception) { } }
    }

    // ======================= UI =======================

    private fun buildUi(): View {
        val root = LinearLayout(this)
        root.orientation = LinearLayout.VERTICAL
        root.setBackgroundColor(Pal.BG)
        root.setOnApplyWindowInsetsListener { v, insets ->
            if (Build.VERSION.SDK_INT >= 30) {
                val i = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
                v.setPadding(i.left, i.top, i.right, i.bottom)
            } else {
                @Suppress("DEPRECATION")
                v.setPadding(insets.systemWindowInsetLeft, insets.systemWindowInsetTop, insets.systemWindowInsetRight, insets.systemWindowInsetBottom)
            }
            insets
        }

        // --- Top bar ---
        val top = LinearLayout(this)
        top.gravity = Gravity.CENTER_VERTICAL
        top.setPadding(dpi(12f), dpi(4f), dpi(4f), dpi(4f))
        val logo = TextView(this).apply {
            text = getString(R.string.logo)
            setTextColor(Pal.ACCENT); typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD); textSize = 16f
            letterSpacing = 0.12f
        }
        top.addView(logo)
        projectName = TextView(this).apply {
            setTextColor(Pal.TEXT); textSize = 15f; isSingleLine = true
            ellipsize = android.text.TextUtils.TruncateAt.END
            setPadding(dpi(12f), dpi(8f), dpi(8f), dpi(8f))
            setOnClickListener { Dialogs.projects(this@MainActivity) }
            // a ▾ shows that the name opens the project list
            getDrawable(R.drawable.ic_expand)?.mutate()?.let { d ->
                d.setTint(Pal.DIM); d.setBounds(0, 0, dpi(18f), dpi(18f)); setCompoundDrawables(null, null, d, null)
            }
            compoundDrawablePadding = dpi(2f)
            contentDescription = getString(R.string.menu_projects)
        }
        top.addView(projectName, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        undoBtn = iconButton(R.drawable.ic_undo, R.string.undo) { Dialogs.undo(this) }
        redoBtn = iconButton(R.drawable.ic_redo, R.string.redo) { Dialogs.redo(this) }
        top.addView(undoBtn); top.addView(redoBtn)
        top.addView(iconButton(R.drawable.ic_export, R.string.export) { Dialogs.export(this) })
        val more = iconButton(R.drawable.ic_more, R.string.more) {}
        moreButton = more
        more.setOnClickListener { showMenu(it) }
        top.addView(more)
        root.addView(top, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dpi(52f)))

        // --- Scrolling desk ---
        scroll = ScrollView(this)
        scroll.isVerticalScrollBarEnabled = false
        scroll.isFillViewport = true
        val content = LinearLayout(this)
        content.orientation = LinearLayout.VERTICAL
        content.setPadding(dpi(4f), 0, dpi(4f), dpi(6f))
        scroll.addView(content)

        // Counter row: one panel with the tape counter, the varispeed wheel and the quick buttons
        val counter = LinearLayout(this)
        counter.gravity = Gravity.CENTER_VERTICAL
        counter.background = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
            intArrayOf(Pal.shade(Pal.PANEL, if (Pal.dark) 1.06f else 1f), Pal.shade(Pal.PANEL, if (Pal.dark) 0.92f else 0.97f))).apply {
            cornerRadius = dp(8f); setStroke(dpi(1f), Pal.withAlpha(Pal.LINE, 0.7f))
        }
        counter.setPadding(dpi(6f), dpi(6f), dpi(6f), dpi(6f))
        val lcd = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_VERTICAL
            // a recessed display window: dark glass with a darker rim and a faint highlight
            background = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(Pal.shade(Pal.LCD, 0.7f), Pal.LCD, Pal.shade(Pal.LCD, 1.06f))).apply {
                cornerRadius = dp(5f); setStroke(dpi(1.5f), 0xFF000000.toInt())
            }
            setPadding(dpi(10f), dpi(4f), dpi(10f), dpi(5f))
        }
        val caption = LinearLayout(this)
        fun lcdCaption(t: String) = TextView(this).apply {
            text = t; setTextColor(Pal.withAlpha(Pal.LCD_TEXT, 0.45f)); textSize = 8f; typeface = Typeface.DEFAULT_BOLD; letterSpacing = 0.12f
        }
        caption.addView(lcdCaption(getString(R.string.lcd_time)), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        stateText = TextView(this).apply { setTextColor(Pal.REC); typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD); textSize = 10f; gravity = Gravity.END }
        caption.addView(stateText)
        timeText = TextView(this).apply {
            setTextColor(Pal.LCD_TEXT); typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD); text = "00:00.000"
            maxLines = 1
            setShadowLayer(dp(6f), 0f, 0f, Pal.withAlpha(Pal.LCD_TEXT, 0.45f)) // a little glow, like a lit display
            setAutoSizeTextTypeUniformWithConfiguration(16, 28, 1, android.util.TypedValue.COMPLEX_UNIT_SP)
        }
        barText = TextView(this).apply { setTextColor(Pal.withAlpha(Pal.LCD_TEXT, 0.75f)); typeface = Typeface.MONOSPACE; textSize = 12f; maxLines = 1 }
        lcd.addView(caption, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        lcd.addView(timeText, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dpi(36f)))
        lcd.addView(barText, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        counter.addView(lcd, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f))
        val side = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_VERTICAL }
        tempoBtn = PillButton(this, "120 BPM", Pal.ACCENT, 11f).apply { setOnClickListener { Dialogs.tempo(this@MainActivity) } }
        inputBtn = PillButton(this, "IN", Pal.BLUE, 11f).apply { setOnClickListener { Dialogs.audioSettings(this@MainActivity) } }
        // Varispeed wheel: drag to change, double-tap for normal speed, tap for the dialog.
        speedKnob = se.jonsolberg.sideb.ui.KnobView(this, getString(R.string.speed_normal),
            { v -> ((v - 0.88f) / 0.24f) }, { n -> (0.88f + n * 0.24f).let { if (abs(it - 1f) < 0.004f) 1f else it } },
            1f, { v -> speedLabel(v) }, true, Pal.YELLOW) { v ->
            project?.let { it.speed = v; refreshSpeed(); saveSoon() }
        }
        speedKnob.heightDp = 96f
        speedKnob.scaleLabels = arrayOf("−12%", "0", "+12%")
        speedKnob.onTap = { Dialogs.varispeed(this@MainActivity) }
        speedKnob.contentDescription = getString(R.string.title_speed)
        val tunerBtn = PillButton(this, getString(R.string.b_tuner), Pal.PLAY, 11f).apply { setOnClickListener { Dialogs.tuner(this@MainActivity) } }
        val pillH = dpi(30f)
        side.addView(tempoBtn, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, pillH))
        side.addView(tunerBtn, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, pillH))
        side.addView(inputBtn, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, pillH))
        counter.addView(speedKnob, LinearLayout.LayoutParams(dpi(100f), ViewGroup.LayoutParams.WRAP_CONTENT).apply { leftMargin = dpi(4f); rightMargin = dpi(2f) })
        counter.addView(side, LinearLayout.LayoutParams(dpi(104f), ViewGroup.LayoutParams.MATCH_PARENT))
        content.addView(counter, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = dpi(6f)
        })

        // Tape
        timeline = TimelineView(this)
        timeline.callbacks = this
        timeline.background = panelBackground(this, Pal.PANEL, 6f)
        timeline.clipToOutline = true
        content.addView(timeline, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dpi(300f)))

        // Locators
        locRow = LinearLayout(this)
        locRow.setPadding(0, dpi(4f), 0, dpi(4f))
        val setIn = PillButton(this, getString(R.string.b_in), Pal.ACCENT, 11f)
        // Setting IN past OUT (or OUT before IN) pushes the other marker one bar away instead of refusing.
        setIn.setOnClickListener {
            project?.let { p ->
                p.locIn = engine.position.coerceAtLeast(0)
                if (p.locOut <= p.locIn) p.locOut = p.locIn + p.barFrames.toLong()
                onLocatorsChanged()
            }
        }
        setIn.setOnLongClickListener { project?.let { engine.locate(it.locIn) }; true }
        val setOut = PillButton(this, getString(R.string.b_out), Pal.ACCENT, 11f)
        setOut.setOnClickListener {
            project?.let { p ->
                p.locOut = engine.position.coerceAtLeast(AudioEngine.SR / 10L)
                if (p.locIn >= p.locOut) p.locIn = (p.locOut - p.barFrames.toLong()).coerceAtLeast(0)
                onLocatorsChanged()
            }
        }
        setOut.setOnLongClickListener { project?.let { engine.locate(it.locOut) }; true }
        loopBtn = PillButton(this, getString(R.string.b_loop), Pal.ACCENT, 11f)
        loopBtn.setOnClickListener { project?.let { it.loop = !it.loop; refreshAll(); saveSoon() } }
        punchBtn = PillButton(this, getString(R.string.b_punch), Pal.REC, 11f)
        punchBtn.setOnClickListener { project?.let { it.punch = !it.punch; refreshAll(); saveSoon() } }
        clickBtn = PillButton(this, getString(R.string.b_click), Pal.YELLOW, 11f)
        clickBtn.setOnClickListener { project?.let { it.clickMode = (it.clickMode + 1) % 3; refreshAll(); saveSoon() } }
        val markBtn = PillButton(this, getString(R.string.b_mark), Pal.BLUE, 11f)
        markBtn.setOnClickListener { Dialogs.addMarker(this) }
        markBtn.setOnLongClickListener { Dialogs.markers(this); true }
        for (b in listOf(setIn, setOut, loopBtn, punchBtn, clickBtn, markBtn)) {
            locRow.addView(b, LinearLayout.LayoutParams(0, dpi(34f), 1f))
        }
        // While sound is selected on a lane, the edit keys take the locator row's place.
        editRow = LinearLayout(this).apply { setPadding(0, dpi(4f), 0, dpi(4f)); visibility = View.GONE }
        fun editKey(label: Int, color: Int, run: () -> Unit) = PillButton(this, getString(label), color, 11f).apply {
            setOnClickListener { run() }
            editRow.addView(this, LinearLayout.LayoutParams(0, dpi(34f), 1f))
        }
        editKey(R.string.e_copy, Pal.TEXT) { editSelection(EditOp.COPY) }
        editKey(R.string.e_cut, Pal.TEXT) { editSelection(EditOp.CUT) }
        pasteKey = editKey(R.string.e_paste, Pal.TEXT) { editSelection(EditOp.PASTE) }
        editKey(R.string.e_silence, Pal.REC) { editSelection(EditOp.SILENCE) }
        editKey(R.string.e_timing, Pal.ACCENT) { editSelection(EditOp.TIMING) }
        editKey(R.string.e_done, Pal.TEXT) { timeline.clearSelection() }
        val locFrame = android.widget.FrameLayout(this)
        locFrame.addView(locRow)
        locFrame.addView(editRow)
        content.addView(locFrame)

        // Mixer page tabs
        val tabs = LinearLayout(this)
        tabs.gravity = Gravity.CENTER_VERTICAL
        mixTab = PillButton(this, getString(R.string.tab_mix), Pal.TEXT, 11f).apply { setOnClickListener { setEqPage(false) } }
        eqTab = PillButton(this, getString(R.string.tab_eq), Pal.TEXT, 11f).apply { setOnClickListener { setEqPage(true) } }
        tabs.addView(mixTab, LinearLayout.LayoutParams(dpi(64f), dpi(32f)))
        tabs.addView(eqTab, LinearLayout.LayoutParams(dpi(64f), dpi(32f)))
        tabs.addView(View(this), LinearLayout.LayoutParams(0, 1, 1f))
        // Which four strips are on the desk: 1–4 or 5–8 (the master is always there)
        bankBtns = (0 until TrackState.TRACKS / TrackState.BANK).map { b ->
            PillButton(this, "${b * TrackState.BANK + 1}–${(b + 1) * TrackState.BANK}", Pal.TEXT, 11f).apply {
                setOnClickListener { setBank(b, true) }
                tabs.addView(this, LinearLayout.LayoutParams(dpi(64f), dpi(32f)))
            }
        }
        content.addView(tabs)
        // An engraved seam between the button rows and the desk: a dark line with a faint light one below
        content.addView(View(this).apply { setBackgroundColor(Pal.withAlpha(0xFF000000.toInt(), if (Pal.dark) 0.6f else 0.18f)) },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dpi(1f)).apply { topMargin = dpi(7f); leftMargin = dpi(2f); rightMargin = dpi(2f) })
        content.addView(View(this).apply { setBackgroundColor(Pal.withAlpha(0xFFFFFFFF.toInt(), if (Pal.dark) 0.07f else 0.8f)) },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dpi(1f)).apply { bottomMargin = dpi(3f); leftMargin = dpi(2f); rightMargin = dpi(2f) })

        // Desk: four strips at a time, a tab to flip to the other four, and the master.
        val desk = LinearLayout(this)
        desk.setPadding(0, dpi(4f), 0, 0)
        stripRow = LinearLayout(this)
        for (i in 0 until TrackState.TRACKS) {
            val s = ChannelStrip(this, i, this)
            strips.add(s)
            stripRow.addView(s, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { rightMargin = dpi(3f) })
        }
        desk.addView(stripRow, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, TrackState.BANK.toFloat()))
        bankTab = se.jonsolberg.sideb.ui.BankTab(this).apply {
            setOnClickListener { setBank(1 - this@MainActivity.bank, true) }
            contentDescription = getString(R.string.bank_switch)
        }
        desk.addView(bankTab, LinearLayout.LayoutParams(dpi(18f), ViewGroup.LayoutParams.MATCH_PARENT).apply { rightMargin = dpi(3f) })
        master = MasterStrip(this, { Dialogs.effects(this) }) { saveSoon() }
        desk.addView(master, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f))
        content.addView(desk, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        setEqPage(false)
        setBank(prefs.getInt("bank", 0).coerceIn(0, TrackState.TRACKS / TrackState.BANK - 1), false)

        root.addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

        // --- Transport ---
        val transport = LinearLayout(this)
        transport.setBackgroundColor(Pal.TRANSPORT)
        transport.setPadding(dpi(4f), dpi(4f), dpi(4f), dpi(4f))
        fun key(kind: TransportKey.Kind, desc: Int, action: () -> Unit): TransportKey {
            val k = TransportKey(this, kind)
            k.contentDescription = getString(desc)
            k.setOnClickListener { it.performHapticFeedback(android.view.HapticFeedbackConstants.VIRTUAL_KEY); action() }
            transport.addView(k, LinearLayout.LayoutParams(0, dpi(60f), 1f))
            return k
        }
        key(TransportKey.Kind.HOME, R.string.to_start) { engine.locate(0) }
        // Tap: one bar. Long-press: previous/next marker (or locator).
        key(TransportKey.Kind.REW, R.string.rewind) { engine.nudge(-jumpFrames()) }
            .setOnLongClickListener { jumpToMark(-1); true }
        key(TransportKey.Kind.FFWD, R.string.forward) { engine.nudge(jumpFrames()) }
            .setOnLongClickListener { jumpToMark(1); true }
        keyStop = key(TransportKey.Kind.STOP, R.string.stop) { engine.stop() }
        keyPlay = key(TransportKey.Kind.PLAY, R.string.play) { engine.togglePlay() }
        keyRec = key(TransportKey.Kind.REC, R.string.record) { engine.record() }
        root.addView(transport, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        return root
    }

    fun refreshSpeed() {
        Studio.tellTactus()
        val p = project ?: return
        if (!speedKnob.isDragging && abs(speedKnob.value - p.speed) > 0.0001f) speedKnob.setValue(p.speed)
        speedKnob.label = if (abs(p.speed - 1f) < 0.0001f) getString(R.string.speed_normal) else speedLabel(p.speed)
        speedKnob.invalidate()
    }

    fun speedLabel(s: Float): String {
        val pct = (s - 1f) * 100f
        return if (abs(pct) < 0.05f) getString(R.string.speed_normal) else String.format(Locale.getDefault(), "%+.1f%%", pct)
    }

    /** Jumps to the previous (-1) or next (+1) marker, IN/OUT or the start. */
    private fun jumpToMark(dir: Int) {
        val p = project ?: return
        val here = engine.position
        val points = (p.markers.map { it.frame } + p.locIn + p.locOut + 0L).distinct().sorted()
        val target = if (dir < 0) points.lastOrNull { it < here - AudioEngine.SR / 4 } ?: 0L
        else points.firstOrNull { it > here + AudioEngine.SR / 20 } ?: return
        hapticTick()
        engine.locate(target)
    }

    private fun hapticTick() = window.decorView.performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS)

    /** Keeps the screen on: always (default), only while the tape runs, or never. */
    fun updateKeepScreen() {
        val mode = prefs.getString("keepScreen", "always")
        val on = mode == "always" || (mode == "playing" && engine.playing)
        if (on) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }

    /** Rewind/forward jump: one bar. */
    private fun jumpFrames(): Long = project?.barFrames?.toLong() ?: (AudioEngine.SR * 2L)

    private fun iconButton(icon: Int, desc: Int, onClick: () -> Unit): ImageButton {
        val b = ImageButton(this)
        b.setImageResource(icon)
        b.setColorFilter(Pal.TEXT)
        b.contentDescription = getString(desc)
        b.setBackgroundResource(android.R.drawable.list_selector_background)
        b.setOnClickListener { onClick() }
        b.setPadding(dpi(10f), dpi(10f), dpi(10f), dpi(10f))
        b.layoutParams = LinearLayout.LayoutParams(dpi(44f), dpi(44f))
        return b
    }

    /** Shows strips 1–4 or 5–8, sliding the new ones in from the side they come from. */
    fun setBank(b: Int, animate: Boolean) {
        val old = bank
        bank = b
        strips.forEachIndexed { i, s -> s.visibility = if (i / TrackState.BANK == b) View.VISIBLE else View.GONE }
        bankBtns.forEachIndexed { i, btn -> btn.checked = i == b }
        bankTab.bank = b
        timeline.bank = b
        prefs.edit().putInt("bank", b).apply()
        if (animate && old != b) {
            stripRow.translationX = (if (b > old) 1 else -1) * stripRow.width * 0.25f
            stripRow.alpha = 0.3f
            stripRow.animate().translationX(0f).alpha(1f).setDuration(180).start()
        }
    }

    private fun setEqPage(eq: Boolean) {
        strips.forEach { it.setPage(eq) }
        mixTab.checked = !eq
        eqTab.checked = eq
    }

    /**
     * The ⋮ menu, drawn like the dialogs: the settings sections straight away, then About. Everything
     * else has its own place on screen (projects on the name, zoom on the tape, tempo, tuner, input and
     * FX on their buttons, bounce in a track's menu, the manual in About).
     */
    private fun showMenu(anchor: View) {
        val items = listOf(
            getString(R.string.sec_audio) + "…" to { Dialogs.audioSettings(this) },
            getString(R.string.pedals_midi) + "…" to { Dialogs.pedalSettings(this) },
            getString(R.string.sec_click) + "…" to { Dialogs.clickSettings(this) },
            getString(R.string.sec_transport) + "…" to { Dialogs.transportSettings(this) },
            getString(R.string.sec_look) + "…" to { Dialogs.lookSettings(this) },
            getString(R.string.menu_about) to { Dialogs.about(this) },
        )
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dpi(6f), 0, dpi(6f))
            background = GradientDrawable().apply {
                setColor(if (Pal.dark) 0xFF1B2029.toInt() else 0xFFFFFFFF.toInt())
                cornerRadius = dp(12f)
                setStroke(dpi(1f), Pal.withAlpha(Pal.LINE, 0.8f))
            }
        }
        val pop = PopupWindow(box, dpi(260f), ViewGroup.LayoutParams.WRAP_CONTENT, true)
        pop.elevation = dp(10f)
        items.forEachIndexed { i, (label, run) ->
            if (i == items.size - 1) box.addView(View(this).apply { setBackgroundColor(Pal.withAlpha(Pal.LINE, 0.6f)) },
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 1).apply { setMargins(0, dpi(4f), 0, dpi(4f)) })
            box.addView(Dialogs.menuRow(this, label).apply { setOnClickListener { pop.dismiss(); run() } })
        }
        pop.showAsDropDown(anchor, 0, -anchor.height / 2, Gravity.END)
    }

    fun refreshAll() {
        val p = project ?: return
        projectName.text = p.name
        loopBtn.checked = p.loop
        punchBtn.checked = p.punch
        clickBtn.checked = p.clickMode > 0
        clickBtn.text = when (p.clickMode) {
            0 -> getString(R.string.b_click)
            1 -> getString(R.string.b_click_rec)
            else -> getString(R.string.b_click_on)
        }
        clickBtn.requestLayout()
        tempoBtn.text = getString(R.string.tempo_label, formatBpm(p.bpm), p.beatsPerBar, p.beatUnit)
        tempoBtn.requestLayout()
        refreshSpeed()
        strips.forEach { it.refreshButtons() }
        refreshInputs()
        refreshUndo()
        keyPlay.lit = engine.playing
        keyRec.lit = engine.recording
        timeline.invalidate()
        Studio.tellTactus()
    }

    fun formatBpm(b: Float) = if (abs(b - Math.round(b)) < 0.05f) Math.round(b).toString() else String.format("%.1f", b)

    fun inputChannelLabel(input: Int): String = when (input) {
        TrackState.INPUT_SUM -> getString(R.string.input_sum_short)
        else -> getString(R.string.input_short, input + 1)
    }

    private fun refreshInputs() {
        val p = project ?: return
        val label = when {
            engine.inputChannels > 0 -> if (engine.inputIsUsb)
                getString(R.string.input_usb_label, engine.inputChannels) else getString(R.string.input_mic_label)
            engine.inputFailed -> getString(R.string.input_none)
            else -> if (engine.inputPref == AudioEngine.INPUT_MIC) getString(R.string.input_mic_label) else getString(R.string.input_label_idle)
        }
        if (label != lastInputLabel) { inputBtn.text = label; inputBtn.requestLayout(); inputBtn.invalidate(); lastInputLabel = label }
        strips.forEachIndexed { i, s -> s.setInputLabel(inputChannelLabel(p.tracks[i].input)) }
    }

    private fun refreshUndo() {
        val u = engine.undoEdit; val r = engine.redoEdit
        if (u !== lastUndo || r !== lastRedo) {
            lastUndo = u; lastRedo = r
        }
        undoBtn.isEnabled = u != null && !engine.busy
        undoBtn.alpha = if (undoBtn.isEnabled) 1f else 0.35f
        redoBtn.isEnabled = r != null && !engine.busy
        redoBtn.alpha = if (redoBtn.isEnabled) 1f else 0.35f
    }

    fun openManual() = startActivity(Intent(this, ManualActivity::class.java))

    fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()

    // ======================= Frame loop =======================

    private var frameCount = 0

    private val frame = object : Choreographer.FrameCallback {
        override fun doFrame(frameTimeNanos: Long) {
            if (!resumed) return
            updateFrame()
            Choreographer.getInstance().postFrameCallback(this)
        }
    }

    private fun updateFrame() {
        val p = project ?: return
        val e = engine
        val pos = e.position
        frameCount++

        timeline.playhead = pos
        timeline.recording = e.recording
        if (e.playing) timeline.follow()
        timeline.invalidate()

        // Counter
        val neg = pos < 0
        val ap = abs(pos)
        val ms = ap * 1000 / AudioEngine.SR
        timeText.text = String.format(Locale.US, "%s%02d:%02d.%03d", if (neg) "-" else " ", ms / 60000, (ms / 1000) % 60, ms % 1000)
        val beatIdx = floor(pos / p.beatFrames).toLong()
        val bar = Math.floorDiv(beatIdx, p.beatsPerBar.toLong()) + 1
        val beat = Math.floorMod(beatIdx, p.beatsPerBar.toLong()) + 1
        barText.text = getString(R.string.bar_beat, bar, beat)
        val countIn = e.recording && pos < e.recStart
        val punchWait = e.recording && p.punch && (pos < p.locIn || pos >= p.locOut)
        stateText.text = when {
            e.busy -> getString(R.string.state_busy)
            countIn -> getString(R.string.state_count_in)
            e.recording && punchWait -> getString(R.string.state_punch_wait)
            e.recording -> getString(R.string.state_rec)
            e.playing -> getString(R.string.state_play)
            else -> ""
        }
        stateText.setTextColor(if (e.recording) Pal.REC else Pal.LCD_TEXT)

        // Transport lights
        keyPlay.lit = e.playing
        keyRec.lit = e.recording
        keyRec.blink = countIn || punchWait
        keyRec.invalidate()
        keyPlay.invalidate()

        // Meters
        for (i in 0 until TrackState.TRACKS) {
            val s = strips[i]
            s.meter.update(0, e.trackPeak[i]); e.trackPeak[i] = 0f
            s.meter.invalidate()
            s.setRecBlink(p.tracks[i].armed && !e.recording)
            s.followAutomation(e.playing)
        }
        master.meter.update(0, e.masterPeak[0]); master.meter.update(1, e.masterPeak[1])
        e.masterPeak[0] = 0f; e.masterPeak[1] = 0f
        master.meter.invalidate()

        if (frameCount % 15 == 0) {
            refreshInputs()
            refreshUndo()
            loopBtn.checked = p.loop
            punchBtn.checked = p.punch
        }
    }

    // ======================= Engine callbacks =======================

    override fun onTransport() {
        updateKeepScreen()
        if (engine.playing) TransportService.start(this, engine.recording)
        else {
            TransportService.stop(this)
            if (backgrounded) { engine.shutdown(); if (engine.listener === this) engine.listener = null }
        }
        keyPlay.lit = engine.playing
        keyRec.lit = engine.recording
        strips.forEach { it.refreshButtons() }
        refreshUndo()
        Studio.tellTactus()
    }

    override fun onDevices() { refreshInputs() }

    override fun onMessage(text: String) {
        toast(text)
        strips.forEach { it.refreshButtons() }
    }

    override fun onTakeFinished() {
        saveNow()
        refreshUndo()
        timeline.invalidate()
    }

    override fun onCalibration(ms: Float?) { Dialogs.calibrationDone(this, ms) }

    // ======================= Strip / timeline callbacks =======================

    override fun onTrackChanged() {
        saveSoon()
        timeline.invalidate()
    }

    override fun onTrackMenu(track: Int) = Dialogs.trackMenu(this, track)

    override fun onInputPick(track: Int) = Dialogs.inputPick(this, track)

    override fun onLocate(frame: Long) { engine.locate(frame) }

    override fun onLocatorsChanged() {
        timeline.invalidate()
        saveSoon()
    }

    override fun onLaneLongPress(track: Int) = Dialogs.trackMenu(this, track)

    // ---- Editing sound on the tape ----
    private lateinit var editRow: LinearLayout
    private lateinit var locRow: LinearLayout
    private lateinit var pasteKey: PillButton
    private enum class EditOp { COPY, CUT, PASTE, SILENCE, TIMING }

    override fun onSelectionChanged() {
        val has = timeline.selTrack >= 0
        editRow.visibility = if (has) View.VISIBLE else View.GONE
        locRow.visibility = if (has) View.INVISIBLE else View.VISIBLE
        pasteKey.dimmed = Studio.clipFrames <= 0
        timeline.pasteReady = Studio.clipFrames > 0
    }

    override fun onMoveSelection(src: Int, start: Long, end: Long, dst: Int, at: Long) {
        val p = project ?: return
        Dialogs.job(this, R.string.e_moving, {
            engine.pushEdit(se.jonsolberg.sideb.audio.Offline.moveRange(engine, p, src, start, end, dst, at, java.io.File(cacheDir, "move.f32")))
        })
    }

    private fun editSelection(op: EditOp) {
        val p = project ?: return
        val tr = timeline.selTrack
        if (tr < 0) return
        val s = timeline.selStart; val e = timeline.selEnd
        val Off = se.jonsolberg.sideb.audio.Offline
        when (op) {
            EditOp.COPY -> Dialogs.job(this, R.string.edit_range, { Studio.clipFrames = Off.copyRange(p, tr, s, e, Studio.clipFile) }) {
                toast(getString(R.string.msg_copied)); onSelectionChanged()
            }
            EditOp.CUT -> Dialogs.job(this, R.string.edit_range, {
                Studio.clipFrames = Off.copyRange(p, tr, s, e, Studio.clipFile)
                engine.pushEdit(Off.eraseRange(engine, p, tr, s, e))
            }) { onSelectionChanged() }
            EditOp.PASTE -> {
                if (Studio.clipFrames <= 0) { toast(getString(R.string.msg_clipboard_empty)); return }
                val lane = timeline.pasteLane.takeIf { it >= 0 } ?: tr
                val at = engine.position.coerceAtLeast(0)
                val n = Studio.clipFrames
                Dialogs.job(this, R.string.edit_range, { engine.pushEdit(Off.pasteAt(engine, p, lane, at, Studio.clipFile, n)) }) {
                    timeline.setSelection(lane, at, at + n) // select what was pasted, ready to move
                }
            }
            EditOp.SILENCE -> Dialogs.job(this, R.string.edit_range, { engine.pushEdit(Off.eraseRange(engine, p, tr, s, e)) })
            EditOp.TIMING -> Dialogs.timing(this, tr, s, e)
        }
    }

    override fun onMarkerTap(marker: se.jonsolberg.sideb.project.Marker) = Dialogs.markerMenu(this, marker)

    override fun onArmToggle(track: Int) {
        val t = project?.tracks?.get(track) ?: return
        t.armed = !t.armed
        strips[track].refreshButtons()
        timeline.invalidate()
    }
}
