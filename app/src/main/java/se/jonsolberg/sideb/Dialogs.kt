/*
 * Side B – an eight-track portastudio for Android
 * Copyright (C) 2026 Jon Solberg
 * Licensed under the GNU General Public License v3 or later. See the LICENSE file for details.
 */
package se.jonsolberg.sideb

import android.app.AlertDialog
import se.jonsolberg.sideb.io.StemImport
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.Intent
import android.net.Uri
import android.os.SystemClock
import android.provider.DocumentsContract
import android.text.InputType
import android.text.format.DateUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.NumberPicker
import android.widget.ProgressBar
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import se.jonsolberg.sideb.audio.AudioEngine
import se.jonsolberg.sideb.audio.DelaySync
import se.jonsolberg.sideb.audio.Offline
import se.jonsolberg.sideb.io.ShareProvider
import se.jonsolberg.sideb.project.ProjectInfo
import se.jonsolberg.sideb.project.TrackState
import se.jonsolberg.sideb.ui.Fmt
import se.jonsolberg.sideb.ui.KnobView
import se.jonsolberg.sideb.ui.Pal
import se.jonsolberg.sideb.ui.PillButton
import se.jonsolberg.sideb.ui.dpi
import se.jonsolberg.sideb.ui.knob
import java.io.File
import kotlin.math.ln
import kotlin.math.roundToLong
import kotlin.math.floor
import kotlin.math.roundToInt

/** All dialogs and the jobs they start. */
object Dialogs {

    // ---------------- helpers ----------------

    private fun MainActivity.builder(): AlertDialog.Builder = StyledBuilder(this)

    /**
     * Every dialog goes through this: lists get the same rows as the ⋮ menu (with › on items that open
     * something more, and destructive items in red), and dividers in the desk's colours.
     */
    private class StyledBuilder(private val a: MainActivity) : AlertDialog.Builder(a) {
        override fun setItems(items: Array<out CharSequence>, listener: android.content.DialogInterface.OnClickListener?): AlertDialog.Builder {
            val labels = items.map { it.toString() }
            val adapter = object : android.widget.BaseAdapter() {
                override fun getCount() = labels.size
                override fun getItem(position: Int) = labels[position]
                override fun getItemId(position: Int) = position.toLong()
                override fun getView(position: Int, convertView: View?, parent: ViewGroup) = menuRow(a, labels[position])
            }
            return setAdapter(adapter, listener)
        }

        override fun create(): AlertDialog {
            val d = super.create()
            // (dialogs are made wide by the theme's windowMinWidth, so text wraps less)
            d.setOnShowListener { d.listView?.let { styleList(a, it) } }
            return d
        }
    }

    private val dangerWords = intArrayOf(R.string.delete, R.string.clear_track, R.string.auto_clear, R.string.take_delete)

    fun styleList(a: MainActivity, lv: ListView) {
        lv.divider = android.graphics.drawable.ColorDrawable(Pal.withAlpha(Pal.LINE, 0.6f))
        lv.dividerHeight = 1
        lv.isVerticalScrollBarEnabled = false
        lv.setPadding(0, a.dpi(4f), 0, a.dpi(4f))
        lv.clipToPadding = false
    }

    /** One row of a menu: the label, an optional second line, and a › when it opens something more. */
    fun menuRow(a: MainActivity, label: String, sub: String? = null, color: Int? = null): View {
        val more = label.endsWith("…")
        val danger = color == null && dangerWords.any { label.startsWith(a.getString(it).trimEnd('…')) }
        val row = LinearLayout(a).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = a.dpi(50f)
            setPadding(a.dpi(24f), a.dpi(8f), a.dpi(18f), a.dpi(8f))
            val tv = android.util.TypedValue()
            a.theme.resolveAttribute(android.R.attr.selectableItemBackground, tv, true)
            if (tv.resourceId != 0) background = a.getDrawable(tv.resourceId)
        }
        val texts = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL }
        texts.addView(TextView(a).apply {
            text = if (more) label.removeSuffix("…") else label
            textSize = 15f
            setTextColor(color ?: if (danger) Pal.REC else Pal.TEXT)
        })
        if (sub != null) texts.addView(TextView(a).apply { text = sub; textSize = 12f; setTextColor(Pal.DIM) })
        row.addView(texts, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        if (more) row.addView(TextView(a).apply { text = "›"; textSize = 20f; setTextColor(Pal.DIM); setPadding(a.dpi(8f), 0, 0, a.dpi(2f)) })
        return row
    }

    /** A button inside a dialog: outlined, or filled in the accent colour for the main action. */
    private fun MainActivity.dialogButton(label: String, primary: Boolean = false, onClick: () -> Unit): TextView = TextView(this).apply {
        text = label
        textSize = 14f
        typeface = android.graphics.Typeface.DEFAULT_BOLD
        gravity = Gravity.CENTER
        isSingleLine = true
        setTextColor(if (primary) (if (Pal.isDark(Pal.ACCENT)) 0xFFFFFFFF.toInt() else Pal.INK) else Pal.TEXT)
        val shape = android.graphics.drawable.GradientDrawable().apply {
            cornerRadius = dpi(8f).toFloat()
            if (primary) setColor(Pal.ACCENT) else { setColor(Pal.withAlpha(Pal.TEXT, 0.04f)); setStroke(dpi(1f), Pal.LINE) }
        }
        background = android.graphics.drawable.RippleDrawable(android.content.res.ColorStateList.valueOf(Pal.withAlpha(Pal.TEXT, 0.2f)), shape, null)
        isClickable = true
        setOnClickListener { onClick() }
    }

    private fun MainActivity.buttonParams(weight: Boolean = false) =
        (if (weight) LinearLayout.LayoutParams(0, dpi(44f), 1f) else LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dpi(44f)))
            .apply { setMargins(dpi(3f), dpi(4f), dpi(3f), dpi(4f)) }

    private fun MainActivity.vbox(): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dpi(20f), dpi(8f), dpi(20f), dpi(4f))
    }

    private fun MainActivity.header(parent: LinearLayout, text: Int) {
        parent.addView(TextView(this).apply {
            setText(text); setTextColor(Pal.ACCENT); textSize = 13f
            setPadding(0, dpi(14f), 0, dpi(4f))
        })
    }

    private fun MainActivity.note(parent: LinearLayout, text: String) {
        parent.addView(TextView(this).apply {
            this.text = text; setTextColor(Pal.DIM); textSize = 12f
            setPadding(0, dpi(2f), 0, dpi(4f))
        })
    }

    private fun MainActivity.radios(parent: LinearLayout, labels: List<String>, selected: Int, onPick: (Int) -> Unit): RadioGroup {
        val g = RadioGroup(this)
        labels.forEachIndexed { i, l ->
            g.addView(RadioButton(this).apply { text = l; id = View.generateViewId(); tag = i })
        }
        (g.getChildAt(selected.coerceIn(0, labels.size - 1)) as RadioButton).isChecked = true
        g.setOnCheckedChangeListener { grp, id -> onPick(grp.findViewById<View>(id).tag as Int) }
        parent.addView(g)
        return g
    }

    private fun MainActivity.scrolled(v: View) = ScrollView(this).apply {
        isVerticalScrollBarEnabled = false; overScrollMode = View.OVER_SCROLL_NEVER; addView(v)
    }

    private fun MainActivity.prompt(title: Int, initial: String, onOk: (String) -> Unit) {
        val et = EditText(this).apply {
            setText(initial); setSelectAllOnFocus(true); inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            isSingleLine = true
        }
        val box = vbox(); box.addView(et)
        val d = builder().setTitle(title).setView(box)
            .setPositiveButton(android.R.string.ok) { _, _ -> et.text.toString().trim().takeIf { it.isNotEmpty() }?.let(onOk) }
            .setNegativeButton(android.R.string.cancel, null)
            .create()
        d.window?.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE)
        d.show()
        et.requestFocus()
    }

    /** Runs offline work with a progress dialog. */
    fun job(a: MainActivity, title: Int, work: ((Float) -> Unit) -> Unit, done: () -> Unit = {}) {
        val bar = ProgressBar(a, null, android.R.attr.progressBarStyleHorizontal).apply { max = 1000 }
        val box = a.vbox(); box.addView(bar)
        val dlg = a.builder().setTitle(title).setView(box).setCancelable(false).show()
        val prog = FloatArray(1)
        val ticker = object : Runnable {
            override fun run() { bar.progress = (prog[0] * 1000).roundToInt(); a.handler.postDelayed(this, 100) }
        }
        a.handler.post(ticker)
        a.engine.runJob({ work { prog[0] = it } }) { err ->
            a.handler.removeCallbacks(ticker)
            try { dlg.dismiss() } catch (_: Exception) { }
            if (err != null) a.toast(a.getString(R.string.msg_failed, err.message ?: err.javaClass.simpleName))
            else done()
            a.timeline.invalidate()
            a.refreshAll()
            a.saveNow()
        }
    }

    fun undo(a: MainActivity) = job(a, R.string.undo, { a.engine.undoNow() })
    fun redo(a: MainActivity) = job(a, R.string.redo, { a.engine.redoNow() })

    // ---------------- projects ----------------

    fun projects(a: MainActivity) {
        a.saveNow()
        val list = Studio.store.list()
        val current = a.project?.id
        val lv = ListView(a)
        val adapter = object : android.widget.BaseAdapter() {
            override fun getCount() = list.size
            override fun getItem(position: Int) = list[position]
            override fun getItemId(position: Int) = position.toLong()
            override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
                val info = list[position]
                val secs = info.lengthFrames / AudioEngine.SR
                val sub = a.getString(R.string.project_sub,
                    DateUtils.getRelativeTimeSpanString(info.modified, System.currentTimeMillis(), DateUtils.MINUTE_IN_MILLIS), secs / 60, secs % 60)
                return a.menuRowProject(if (info.id == current) "● ${info.name}" else info.name, sub, info.id == current)
            }
        }
        lv.adapter = adapter
        styleList(a, lv)
        val dlg = a.builder().setTitle(R.string.title_projects).setView(lv)
            .setPositiveButton(R.string.new_project) { _, _ -> newProject(a) }
            .setNeutralButton(R.string.import_backup) { _, _ -> importMenu(a) }
            .setNegativeButton(R.string.close, null)
            .create()
        lv.setOnItemClickListener { _, _, pos, _ ->
            dlg.dismiss()
            val info = list[pos]
            if (info.id != current) {
                try { a.openProject(Studio.store.open(info.id)) } catch (e: Exception) { a.toast(a.getString(R.string.msg_failed, e.message ?: "")) }
            }
        }
        lv.setOnItemLongClickListener { _, _, pos, _ ->
            dlg.dismiss()
            projectMenu(a, list[pos])
            true
        }
        dlg.show()
    }

    private fun MainActivity.menuRowProject(name: String, sub: String, current: Boolean) =
        menuRow(this, name, sub, if (current) Pal.ACCENT else Pal.TEXT)

    private fun projectMenu(a: MainActivity, info: ProjectInfo) {
        val items = arrayOf(
            a.getString(R.string.rename), a.getString(R.string.duplicate),
            a.getString(R.string.export_backup), a.getString(R.string.delete)
        )
        a.builder().setTitle(info.name).setItems(items) { _, which ->
            val isCurrent = info.id == a.project?.id
            when (which) {
                0 -> a.prompt(R.string.rename, info.name) { name ->
                    if (isCurrent) { a.project?.name = name; a.saveNow(); a.refreshAll() } else Studio.store.rename(info.id, name)
                }
                1 -> {
                    a.project?.save()
                    val id = Studio.store.duplicate(info.id, a.getString(R.string.copy_of, info.name))
                    a.openProject(Studio.store.open(id))
                }
                2 -> {
                    if (!isCurrent) a.openProject(Studio.store.open(info.id))
                    a.handler.postDelayed({ exportBackupChooser(a) }, 300)
                }
                3 -> a.builder().setTitle(R.string.delete_project_title)
                    .setMessage(a.getString(R.string.delete_project_msg, info.name))
                    .setPositiveButton(R.string.delete) { _, _ ->
                        if (isCurrent) {
                            val other = Studio.store.list().firstOrNull { it.id != info.id }
                            val next = if (other != null) Studio.store.open(other.id) else Studio.store.create(a.newProjectName())
                            a.openProject(next) { Studio.store.delete(info.id) }
                        } else Studio.store.delete(info.id)
                    }
                    .setNegativeButton(android.R.string.cancel, null).show()
            }
        }.show()
    }

    fun newProject(a: MainActivity) {
        a.prompt(R.string.new_project, a.newProjectName()) { name ->
            a.openProject(Studio.store.create(name))
        }
    }

    private fun importMenu(a: MainActivity) {
        val items = arrayOf(a.getString(R.string.import_stamma_folder), a.getString(R.string.import_stamma_files),
            a.getString(R.string.import_backup_file))
        a.builder().setTitle(R.string.import_backup).setItems(items) { _, which ->
            when (which) {
                0 -> start(a, Intent(Intent.ACTION_OPEN_DOCUMENT_TREE), MainActivity.REQ_IMPORT_STEMS_TREE)
                1 -> start(a, Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*")
                    .putExtra(Intent.EXTRA_MIME_TYPES, arrayOf("audio/*", "application/zip", "application/x-zip-compressed"))
                    .putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true), MainActivity.REQ_IMPORT_STEMS_FILES)
                2 -> pickBackup(a)
            }
        }.show()
    }

    /** Songs recorded with Stämma: a folder (song or album), or picked files / a zip. */
    fun doImportStems(a: MainActivity, tree: Uri?, files: List<Uri>) {
        val ids = ArrayList<String>()
        job(a, R.string.importing, { prog ->
            val songs = if (tree != null) StemImport.fromTree(a, tree) else StemImport.fromFiles(a, files)
            if (songs.isEmpty()) throw java.io.IOException(a.getString(R.string.msg_no_stamma_audio))
            ids += StemImport.import(a, Studio.store, songs, prog)
        }) {
            ids.firstOrNull()?.let { a.openProject(Studio.store.open(it)) }
            if (ids.size > 1) a.toast(a.getString(R.string.msg_stamma_songs, ids.size))
        }
    }

    private fun pickBackup(a: MainActivity) {
        val i = Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*")
        start(a, i, MainActivity.REQ_IMPORT_BACKUP)
    }

    fun doImportBackup(a: MainActivity, uri: Uri) {
        var id: String? = null
        job(a, R.string.importing, { _ ->
            a.contentResolver.openInputStream(uri)!!.use { id = Studio.store.importBackup(it) }
        }) {
            id?.let { a.openProject(Studio.store.open(it)) }
        }
    }

    private fun start(a: MainActivity, i: Intent, req: Int) {
        try {
            @Suppress("DEPRECATION")
            a.startActivityForResult(i, req)
        } catch (_: ActivityNotFoundException) {
            a.toast(a.getString(R.string.msg_no_file_app))
        }
    }

    // ---------------- tracks ----------------

    fun trackMenu(a: MainActivity, track: Int) {
        val p = a.project ?: return
        val t = p.tracks[track]
        data class Item(val label: String, val run: () -> Unit)
        val items = listOf(
            Item(a.getString(R.string.rename)) { a.prompt(R.string.rename, t.name) { t.name = it; a.refreshAll(); a.saveSoon() } },
            Item(a.getString(R.string.takes_item, t.take + 1, t.takeCount)) { takes(a, track) },
            Item(a.getString(R.string.edit_range)) { editRange(a, track) },
            Item(a.getString(R.string.import_audio)) {
                pendingImportTrack = track
                val i = Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("audio/*")
                start(a, i, MainActivity.REQ_IMPORT_AUDIO)
            },
            Item(a.getString(R.string.bounce_here)) { bounce(a, track) },
            Item(a.getString(R.string.auto_clear)) {
                t.autoVol.clear(); t.autoPan.clear(); t.autoMute.clear()
                a.timeline.invalidate(); a.saveSoon(); a.toast(a.getString(R.string.msg_auto_cleared, t.name))
            },
            Item(a.getString(R.string.clear_track)) {
                a.builder().setTitle(R.string.clear_track)
                    .setMessage(a.getString(R.string.clear_track_msg, t.name))
                    .setPositiveButton(R.string.clear) { _, _ ->
                        job(a, R.string.clear_track, { a.engine.pushEdit(Offline.clearTrack(a.engine, p, track)) })
                    }
                    .setNegativeButton(android.R.string.cancel, null).show()
            },
        )
        a.builder().setTitle(a.getString(R.string.track_title, track + 1, t.name))
            .setItems(items.map { it.label }.toTypedArray()) { _, which -> items[which].run() }.show()
    }

    // ---------------- takes ----------------

    fun takes(a: MainActivity, track: Int) {
        val p = a.project ?: return
        val t = p.tracks[track]
        val labels = (0 until t.takeCount).map { k ->
            val len = if (k == t.take) t.buffer.length else t.takeLengths[k]
            val secs = len / AudioEngine.SR
            a.getString(R.string.take_line, k + 1, secs / 60, secs % 60)
        }.toTypedArray()
        val box = a.vbox()
        a.radios(box, labels.toList(), t.take) { k ->
            if (k != t.take) job(a, R.string.title_takes, { a.engine.clearHistoryNow(); p.switchTake(track, k) }) { a.timeline.invalidate(); a.refreshAll() }
        }
        a.note(box, a.getString(R.string.takes_note))
        val row = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL }
        fun btn(label: Int, run: () -> Unit) = row.addView(a.dialogButton(a.getString(label)) { run() }, a.buttonParams())
        var dlg: AlertDialog? = null
        btn(R.string.take_new_empty) { dlg?.dismiss(); job(a, R.string.title_takes, { a.engine.clearHistoryNow(); p.newTake(track, false) }) { a.refreshAll(); a.saveNow() } }
        btn(R.string.take_new_copy) { dlg?.dismiss(); job(a, R.string.title_takes, { a.engine.clearHistoryNow(); p.newTake(track, true) }) { a.refreshAll(); a.saveNow() } }
        if (t.takeCount > 1) btn(R.string.take_delete) {
            dlg?.dismiss()
            a.builder().setTitle(R.string.take_delete).setMessage(a.getString(R.string.take_delete_msg, t.take + 1))
                .setPositiveButton(R.string.delete) { _, _ ->
                    job(a, R.string.title_takes, { a.engine.clearHistoryNow(); p.deleteTake(track, t.take) }) { a.refreshAll(); a.saveNow() }
                }.setNegativeButton(android.R.string.cancel, null).show()
        }
        box.addView(row)
        dlg = a.builder().setTitle(a.getString(R.string.title_takes_track, track + 1, t.name)).setView(a.scrolled(box))
            .setPositiveButton(R.string.close, null).show()
    }

    // ---------------- editing ----------------

    fun editRange(a: MainActivity, track: Int) {
        val p = a.project ?: return
        val t = p.tracks[track]
        val s0 = minOf(p.locIn, p.locOut); val s1 = maxOf(p.locIn, p.locOut)
        val e = a.engine
        data class Item(val label: String, val run: () -> Unit)
        val others = (0 until TrackState.TRACKS).filter { it != track }
        fun pickTrack(title: Int, then: (Int) -> Unit) {
            a.builder().setTitle(title).setItems(others.map { a.getString(R.string.track_title, it + 1, p.tracks[it].name) }.toTypedArray()) { _, w -> then(others[w]) }.show()
        }
        val items = listOf(
            Item(a.getString(R.string.edit_copy)) {
                job(a, R.string.edit_range, { Studio.clipFrames = Offline.copyRange(p, track, s0, s1, Studio.clipFile) }) { a.toast(a.getString(R.string.msg_copied)) }
            },
            Item(a.getString(R.string.edit_cut)) {
                job(a, R.string.edit_range, {
                    Studio.clipFrames = Offline.copyRange(p, track, s0, s1, Studio.clipFile)
                    e.pushEdit(Offline.eraseRange(e, p, track, s0, s1))
                })
            },
            Item(a.getString(R.string.edit_paste)) {
                if (Studio.clipFrames <= 0) a.toast(a.getString(R.string.msg_clipboard_empty))
                else { val at = e.position.coerceAtLeast(0); job(a, R.string.edit_range, { e.pushEdit(Offline.pasteAt(e, p, track, at, Studio.clipFile, Studio.clipFrames)) }) }
            },
            Item(a.getString(R.string.edit_erase)) { job(a, R.string.edit_range, { e.pushEdit(Offline.eraseRange(e, p, track, s0, s1)) }) },
            Item(a.getString(R.string.edit_fade_in)) { job(a, R.string.edit_range, { e.pushEdit(Offline.fadeRange(e, p, track, s0, s1, true)) }) },
            Item(a.getString(R.string.edit_fade_out)) { job(a, R.string.edit_range, { e.pushEdit(Offline.fadeRange(e, p, track, s0, s1, false)) }) },
            Item(a.getString(R.string.edit_copy_track)) {
                pickTrack(R.string.edit_copy_track) { dst -> job(a, R.string.edit_range, { e.pushEdit(Offline.copyTrack(e, p, track, dst)) }) }
            },
            Item(a.getString(R.string.edit_swap)) {
                pickTrack(R.string.edit_swap) { other -> job(a, R.string.edit_range, { e.pushEdit(Offline.swapTracks(e, p, track, other)) }) }
            },
        )
        val ms0 = s0 * 1000 / AudioEngine.SR; val ms1 = s1 * 1000 / AudioEngine.SR
        val title = a.getString(R.string.edit_title, t.name,
            String.format(java.util.Locale.US, "%d:%02d.%d", ms0 / 60000, (ms0 / 1000) % 60, (ms0 / 100) % 10),
            String.format(java.util.Locale.US, "%d:%02d.%d", ms1 / 60000, (ms1 / 1000) % 60, (ms1 / 100) % 10))
        a.builder().setTitle(title).setItems(items.map { it.label }.toTypedArray()) { _, w -> items[w].run() }.show()
    }

    // ---------------- foot switches and MIDI ----------------

    fun pedals(a: MainActivity) {
        val actions = Foot.Action.values()
        fun labels() = actions.map { act ->
            val k = Foot.keyFor(a.prefs, act)
            a.getString(act.label) + "  —  " + (k?.let { se.jonsolberg.sideb.io.MidiHub.describe(it) } ?: a.getString(R.string.pedal_none))
        }.toTypedArray()
        a.builder().setTitle(R.string.title_pedals).setItems(labels()) { _, w ->
            val act = actions[w]
            val d = a.builder().setTitle(a.getString(act.label))
                .setMessage(R.string.pedal_learn_msg)
                .setNegativeButton(android.R.string.cancel) { _, _ -> a.learn = null }
                .setNeutralButton(R.string.pedal_clear) { _, _ -> a.learn = null; Foot.assign(a.prefs, act, null); pedals(a) }
                .setOnDismissListener { a.learn = null }
                .create()
            // Let the dialog pass key presses (Bluetooth page-turner pedals) on to the learner.
            d.setOnKeyListener { _, code, ev ->
                if (ev.action == android.view.KeyEvent.ACTION_DOWN && code != android.view.KeyEvent.KEYCODE_BACK && ev.repeatCount == 0) {
                    a.learn?.invoke("key:$code"); true
                } else false
            }
            a.learn = { key ->
                Foot.assign(a.prefs, act, key)
                a.learn = null
                a.toast(a.getString(R.string.pedal_assigned, se.jonsolberg.sideb.io.MidiHub.describe(key), a.getString(act.label)))
                d.dismiss()
                pedals(a)
            }
            d.show()
        }.setPositiveButton(R.string.close, null).show()
    }

    private var pendingImportTrack = 0

    fun doImportAudio(a: MainActivity, uri: Uri) {
        val p = a.project ?: return
        val at = a.engine.position.coerceAtLeast(0)
        val track = pendingImportTrack
        job(a, R.string.importing, { prog ->
            a.engine.pushEdit(Offline.importAudio(a, a.engine, p, uri, track, at, prog))
        }) { a.timeline.zoomToFit() }
    }

    fun inputPick(a: MainActivity, track: Int) {
        val p = a.project ?: return
        val t = p.tracks[track]
        val n = maxOf(2, a.engine.inputChannels)
        val values = (0 until n).toList() + TrackState.INPUT_SUM
        val labels = values.map {
            if (it == TrackState.INPUT_SUM) a.getString(R.string.input_sum) else a.getString(R.string.input_n, it + 1)
        }
        val box = a.vbox()
        a.radios(box, labels, values.indexOf(t.input).coerceAtLeast(0)) { t.input = values[it]; a.refreshAll(); a.saveSoon() }
        // Input trim: −24 … +24 dB in 0.5 dB steps
        a.header(box, R.string.input_trim)
        val txt = TextView(a).apply { setTextColor(Pal.TEXT) }
        val sb = SeekBar(a).apply { max = 96; progress = ((t.inputGainDb + 24f) * 2).roundToInt().coerceIn(0, 96) }
        fun show() { txt.text = Fmt.db(t.inputGainDb) }
        sb.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(s: SeekBar, v: Int, fromUser: Boolean) { if (fromUser) { t.inputGainDb = v / 2f - 24f; show(); a.saveSoon() } }
            override fun onStartTrackingTouch(s: SeekBar) {}
            override fun onStopTrackingTouch(s: SeekBar) {}
        })
        show()
        box.addView(txt); box.addView(sb)
        a.note(box, a.getString(R.string.input_trim_note))
        a.builder().setTitle(a.getString(R.string.track_input_title, track + 1)).setView(a.scrolled(box))
            .setPositiveButton(R.string.close, null)
            .setNeutralButton(R.string.reset) { _, _ -> t.inputGainDb = 0f; a.saveSoon() }
            .show()
    }

    // ---------------- varispeed, tuner, markers ----------------

    fun varispeed(a: MainActivity) {
        val p = a.project ?: return
        val box = a.vbox()
        val txt = TextView(a).apply { setTextColor(Pal.TEXT); textSize = 22f; gravity = Gravity.CENTER }
        val sub = TextView(a).apply { setTextColor(Pal.DIM); gravity = Gravity.CENTER }
        // −12 % … +12 % in 0.1 % steps
        val sb = SeekBar(a).apply { max = 240; progress = ((p.speed - 0.88f) * 1000).roundToInt().coerceIn(0, 240) }
        fun show() {
            txt.text = String.format(java.util.Locale.getDefault(), "%+.1f %%", (p.speed - 1f) * 100f)
            val st = 12 * ln(p.speed.toDouble()) / ln(2.0)
            sub.text = a.getString(R.string.speed_sub, String.format(java.util.Locale.getDefault(), "%+.2f", st), a.formatBpm(p.bpm * p.speed))
            a.refreshAll()
        }
        fun set(v: Float) { p.speed = v.coerceIn(0.88f, 1.12f); sb.progress = ((p.speed - 0.88f) * 1000).roundToInt(); show(); a.saveSoon() }
        sb.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(s: SeekBar, v: Int, fromUser: Boolean) { if (fromUser) { p.speed = 0.88f + v / 1000f; show(); a.saveSoon() } }
            override fun onStartTrackingTouch(s: SeekBar) {}
            override fun onStopTrackingTouch(s: SeekBar) {}
        })
        box.addView(txt); box.addView(sub); box.addView(sb)
        val row = LinearLayout(a)
        val semi = 1.0594631f
        row.addView(a.dialogButton(a.getString(R.string.semitone_down)) { set(p.speed / semi) }, a.buttonParams(true))
        row.addView(a.dialogButton(a.getString(R.string.reset)) { set(1f) }, a.buttonParams(true))
        row.addView(a.dialogButton(a.getString(R.string.semitone_up)) { set(p.speed * semi) }, a.buttonParams(true))
        box.addView(row)
        a.note(box, a.getString(R.string.speed_note))
        show()
        a.builder().setTitle(R.string.title_speed).setView(a.scrolled(box)).setPositiveButton(R.string.close, null).show()
    }

    fun tuner(a: MainActivity, demo: Boolean = false) {
        val e = a.engine
        val box = a.vbox()
        val view = se.jonsolberg.sideb.ui.TunerView(a)
        box.addView(view)
        val n = maxOf(2, e.inputChannels)
        val values = (0 until n).toList() + TrackState.INPUT_SUM
        var ch = a.prefs.getInt("tunerInput", 0).let { if (it in values) it else 0 }
        a.radios(box, values.map { if (it == TrackState.INPUT_SUM) a.getString(R.string.input_sum_short) else a.getString(R.string.input_short, it + 1) },
            values.indexOf(ch).coerceAtLeast(0)) { ch = values[it]; e.tunerInput = ch; a.prefs.edit().putInt("tunerInput", ch).apply() }
        a.note(box, a.getString(R.string.tuner_note))
        e.tunerInput = ch
        view.hintTuneUp = a.getString(R.string.tuner_up)
        view.hintTuneDown = a.getString(R.string.tuner_down)
        view.hintInTune = a.getString(R.string.tuner_in)
        view.hintListen = a.getString(R.string.tuner_listen)
        val reading = se.jonsolberg.sideb.ui.TunerReading()
        view.reading = reading
        val pitch = se.jonsolberg.sideb.ui.Pitch()
        val buf = FloatArray(4096)
        val tick = object : Runnable {
            override fun run() {
                val ring = e.tunerRing
                val w = e.tunerWrite
                val len = buf.size
                for (i in 0 until len) buf[i] = ring[(w - len + i + ring.size * 2) and (ring.size - 1)]
                if (demo) {
                    // screenshots: a low E a little flat, synthesized
                    val f0 = 82.2f
                    for (i in 0 until len) buf[i] = (0.3 * kotlin.math.sin(2 * Math.PI * f0 * i / AudioEngine.SR) + 0.15 * kotlin.math.sin(4 * Math.PI * f0 * i / AudioEngine.SR)).toFloat()
                }
                val r = pitch.detect(buf, AudioEngine.SR)
                view.level = r?.db ?: run {
                    var s = 0.0; for (v in buf) s += v * v
                    (20 * kotlin.math.log10(kotlin.math.sqrt(s / len) + 1e-9)).toFloat()
                }
                reading.feed(r)
                a.handler.postDelayed(this, 50)
            }
        }
        a.handler.postDelayed(tick, 200)
        a.builder().setTitle(R.string.title_tuner).setView(a.scrolled(box))
            .setPositiveButton(R.string.close, null)
            .setOnDismissListener { a.handler.removeCallbacks(tick); e.tunerInput = -1 }
            .show()
    }

    fun addMarker(a: MainActivity) {
        val p = a.project ?: return
        val pos = a.engine.position.coerceAtLeast(0)
        val name = a.getString(R.string.marker_n, p.markers.size + 1)
        p.markers.add(se.jonsolberg.sideb.project.Marker(name, pos))
        p.sortMarkers()
        a.timeline.invalidate(); a.saveSoon()
        a.toast(a.getString(R.string.msg_marker_added, name))
    }

    fun markers(a: MainActivity) {
        val p = a.project ?: return
        if (p.markers.isEmpty()) { a.toast(a.getString(R.string.msg_no_markers)); return }
        val list = p.markers.toList()
        val labels = list.map { m ->
            val ms = m.frame * 1000 / AudioEngine.SR
            String.format(java.util.Locale.US, "%s   %d:%02d.%d", m.name, ms / 60000, (ms / 1000) % 60, (ms / 100) % 10)
        }.toTypedArray()
        a.builder().setTitle(R.string.title_markers).setItems(labels) { _, which -> markerMenu(a, list[which]) }
            .setNegativeButton(R.string.close, null).show()
    }

    /** Quick edit for one marker (also opened by tapping its flag on the ruler). */
    fun markerMenu(a: MainActivity, m: se.jonsolberg.sideb.project.Marker) {
        val p = a.project ?: return
        val ms = m.frame * 1000 / AudioEngine.SR
        val title = String.format(java.util.Locale.US, "%s · %d:%02d.%d", m.name, ms / 60000, (ms / 1000) % 60, (ms / 100) % 10)
        a.builder().setTitle(title).setItems(arrayOf(a.getString(R.string.go_to), a.getString(R.string.rename),
            a.getString(R.string.marker_move_here), a.getString(R.string.marker_snap), a.getString(R.string.delete))) { _, w ->
            when (w) {
                0 -> a.engine.locate(m.frame)
                1 -> a.prompt(R.string.rename, m.name) { m.name = it; a.timeline.invalidate(); a.saveSoon() }
                2 -> { m.frame = a.engine.position.coerceAtLeast(0); p.sortMarkers(); a.timeline.invalidate(); a.saveSoon() }
                3 -> { m.frame = a.timeline.snap(m.frame); p.sortMarkers(); a.timeline.invalidate(); a.saveSoon() }
                4 -> { p.markers.remove(m); a.timeline.invalidate(); a.saveSoon() }
            }
        }.show()
    }

    fun bounce(a: MainActivity, target: Int?) {
        val p = a.project ?: return
        val box = a.vbox()
        a.header(box, R.string.bounce_sources)
        val checks = (0 until TrackState.TRACKS).map { i ->
            CheckBox(a).apply {
                text = a.getString(R.string.track_title, i + 1, p.tracks[i].name)
                isChecked = i != target && !p.tracks[i].buffer.isEmpty()
                box.addView(this)
            }
        }
        a.header(box, R.string.bounce_target)
        var tgt = target ?: (0 until TrackState.TRACKS).firstOrNull { p.tracks[it].buffer.isEmpty() } ?: 3
        a.radios(box, (0 until TrackState.TRACKS).map { a.getString(R.string.track_title, it + 1, p.tracks[it].name) }, tgt) { tgt = it }
        a.header(box, R.string.range)
        var range = 0
        a.radios(box, listOf(a.getString(R.string.range_song), a.getString(R.string.range_locators)), 0) { range = it }
        val fx = CheckBox(a).apply { text = a.getString(R.string.bounce_with_fx); box.addView(this) }
        val clear = CheckBox(a).apply { text = a.getString(R.string.bounce_clear_sources); box.addView(this) }
        a.note(box, a.getString(R.string.bounce_note))
        a.builder().setTitle(R.string.title_bounce).setView(a.scrolled(box))
            .setPositiveButton(R.string.bounce) { _, _ ->
                var mask = 0
                checks.forEachIndexed { i, c -> if (c.isChecked) mask = mask or (1 shl i) }
                if (mask == 0) { a.toast(a.getString(R.string.msg_pick_sources)); return@setPositiveButton }
                val r = if (range == 0) Offline.songRange(p) else Offline.locatorRange(p)
                job(a, R.string.bouncing, { prog ->
                    a.engine.pushEdit(Offline.bounce(a.engine, p, mask, tgt, r, fx.isChecked, clear.isChecked, prog))
                })
            }
            .setNegativeButton(android.R.string.cancel, null).show()
    }

    // ---------------- tempo / effects / settings ----------------

    /** A small toggle chip for dialogs, filled when selected. */
    private class Chip(private val a: MainActivity, label: String) : TextView(a) {
        var selected2 = false
            set(v) { field = v; paint() }
        init {
            text = label; textSize = 14f; gravity = Gravity.CENTER; isSingleLine = true
            typeface = android.graphics.Typeface.DEFAULT_BOLD
            isClickable = true
            paint()
        }
        private fun paint() {
            setTextColor(if (selected2) (if (Pal.isDark(Pal.ACCENT)) 0xFFFFFFFF.toInt() else Pal.INK) else Pal.TEXT)
            val shape = android.graphics.drawable.GradientDrawable().apply {
                cornerRadius = a.dpi(8f).toFloat()
                if (selected2) setColor(Pal.ACCENT) else { setColor(Pal.withAlpha(Pal.TEXT, 0.04f)); setStroke(a.dpi(1f), Pal.LINE) }
            }
            background = android.graphics.drawable.RippleDrawable(android.content.res.ColorStateList.valueOf(Pal.withAlpha(Pal.TEXT, 0.2f)), shape, null)
        }
    }

    /**
     * Tempo and time signature: the BPM with −/+ and tap tempo, any time signature (1–32 over 2, 4, 8
     * or 16), and the common ones one tap away.
     */
    fun tempo(a: MainActivity) {
        val p = a.project ?: return
        val box = a.vbox()
        var bpm = p.bpm
        var top = p.beatsPerBar
        var unit = p.beatUnit

        // BPM: − [ 120 ] +
        val bpmRow = LinearLayout(a).apply { gravity = Gravity.CENTER_VERTICAL }
        val bpmText = EditText(a).apply {
            textSize = 34f; gravity = Gravity.CENTER; isSingleLine = true
            typeface = android.graphics.Typeface.create(android.graphics.Typeface.MONOSPACE, android.graphics.Typeface.BOLD)
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
            setTextColor(Pal.TEXT); background = null
            setSelectAllOnFocus(true)
        }
        fun showBpm() { val t = a.formatBpm(bpm); if (bpmText.text.toString() != t) bpmText.setText(t) }
        fun setBpm(v: Float) { bpm = (Math.round(v * 10f) / 10f).coerceIn(30f, 300f); showBpm() }
        bpmText.addTextChangedListener(object : android.text.TextWatcher {
            override fun afterTextChanged(e: android.text.Editable?) { e.toString().replace(',', '.').toFloatOrNull()?.let { if (it in 30f..300f) bpm = it } }
            override fun beforeTextChanged(x: CharSequence?, st: Int, c: Int, af: Int) {}
            override fun onTextChanged(x: CharSequence?, st: Int, b: Int, c: Int) {}
        })
        bpmRow.addView(a.dialogButton("−") { setBpm(Math.round(bpm) - 1f) }, LinearLayout.LayoutParams(a.dpi(56f), a.dpi(48f)))
        bpmRow.addView(bpmText, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        bpmRow.addView(a.dialogButton("+") { setBpm(Math.round(bpm) + 1f) }, LinearLayout.LayoutParams(a.dpi(56f), a.dpi(48f)))
        box.addView(bpmRow)
        box.addView(TextView(a).apply { text = a.getString(R.string.bpm); gravity = Gravity.CENTER; setTextColor(Pal.DIM); textSize = 12f })
        showBpm()
        val taps = ArrayList<Long>()
        box.addView(a.dialogButton(a.getString(R.string.tap_tempo), true) {
            val now = SystemClock.uptimeMillis()
            if (taps.isNotEmpty() && now - taps.last() > 2000) taps.clear()
            taps.add(now)
            if (taps.size > 6) taps.removeAt(0)
            if (taps.size >= 2) setBpm((60000.0 / ((taps.last() - taps.first()).toDouble() / (taps.size - 1))).toFloat())
        }, a.buttonParams().apply { height = a.dpi(52f) })

        // Time signature: − 7 + over 2 4 8 16
        a.header(box, R.string.time_signature)
        val sigRow = LinearLayout(a).apply { gravity = Gravity.CENTER_VERTICAL }
        val topText = TextView(a).apply { textSize = 26f; gravity = Gravity.CENTER; setTextColor(Pal.TEXT); typeface = android.graphics.Typeface.DEFAULT_BOLD }
        val units = intArrayOf(2, 4, 8, 16)
        val unitChips = units.map { Chip(a, "/ $it") }
        val presets = listOf(4 to 4, 3 to 4, 2 to 4, 6 to 8, 5 to 4, 7 to 8, 9 to 8, 12 to 8, 5 to 8, 7 to 4)
        val presetChips = presets.map { (t, u) -> Chip(a, "$t/$u") }
        fun showSig() {
            topText.text = "$top"
            unitChips.forEachIndexed { i, c -> c.selected2 = units[i] == unit }
            presetChips.forEachIndexed { i, c -> c.selected2 = presets[i].first == top && presets[i].second == unit }
        }
        sigRow.addView(a.dialogButton("−") { top = (top - 1).coerceAtLeast(1); showSig() }, LinearLayout.LayoutParams(a.dpi(48f), a.dpi(44f)))
        sigRow.addView(topText, LinearLayout.LayoutParams(a.dpi(48f), ViewGroup.LayoutParams.WRAP_CONTENT))
        sigRow.addView(a.dialogButton("+") { top = (top + 1).coerceAtMost(32); showSig() }, LinearLayout.LayoutParams(a.dpi(48f), a.dpi(44f)))
        sigRow.addView(View(a), LinearLayout.LayoutParams(a.dpi(10f), 1))
        unitChips.forEachIndexed { i, c ->
            c.setOnClickListener { unit = units[i]; showSig() }
            sigRow.addView(c, LinearLayout.LayoutParams(0, a.dpi(44f), 1f).apply { setMargins(a.dpi(2f), 0, a.dpi(2f), 0) })
        }
        box.addView(sigRow)
        a.note(box, a.getString(R.string.sig_presets))
        for (r in presetChips.chunked(5)) {
            val row = LinearLayout(a)
            r.forEach { c ->
                val i = presetChips.indexOf(c)
                c.setOnClickListener { top = presets[i].first; unit = presets[i].second; showSig() }
                row.addView(c, LinearLayout.LayoutParams(0, a.dpi(40f), 1f).apply { setMargins(a.dpi(2f), a.dpi(2f), a.dpi(2f), a.dpi(2f)) })
            }
            box.addView(row)
        }
        showSig()
        a.note(box, a.getString(R.string.tempo_note))
        a.builder().setTitle(R.string.title_tempo).setView(a.scrolled(box))
            .setPositiveButton(android.R.string.ok) { _, _ ->
                p.bpm = bpm; p.beatsPerBar = top; p.beatUnit = unit
                a.refreshAll(); a.timeline.invalidate(); a.saveSoon()
            }
            .setNegativeButton(android.R.string.cancel, null).show()
    }

    /**
     * Timing for a selection on the tape: stretch it to a number of beats (or to IN–OUT), keeping the
     * pitch or tape style, and quantize its hits to a grid.
     */
    fun timing(a: MainActivity, track: Int, start: Long, end: Long) {
        val p = a.project ?: return
        val e = a.engine
        val box = a.vbox()
        val len = end - start
        val beat = p.beatFrames
        fun beatsText(b: Double) = a.getString(R.string.t_bars, String.format(java.util.Locale.getDefault(), "%.2f", b / p.beatsPerBar))
        a.note(box, a.getString(R.string.t_now, beatsText(len / beat), String.format(java.util.Locale.getDefault(), "%.2f", len.toDouble() / AudioEngine.SR)))

        // ---- stretch ----
        a.header(box, R.string.t_stretch)
        var target = maxOf(1, Math.round(len / beat).toInt())
        val tText = TextView(a).apply { textSize = 18f; gravity = Gravity.CENTER; setTextColor(Pal.TEXT); typeface = android.graphics.Typeface.DEFAULT_BOLD }
        fun showT() { tText.text = a.getString(R.string.t_target, target, beatsText(target.toDouble())) }
        val row = LinearLayout(a).apply { gravity = Gravity.CENTER_VERTICAL }
        row.addView(a.dialogButton("−") { target = maxOf(1, target - 1); showT() }, LinearLayout.LayoutParams(a.dpi(52f), a.dpi(44f)))
        row.addView(tText, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        row.addView(a.dialogButton("+") { target = minOf(64 * p.beatsPerBar, target + 1); showT() }, LinearLayout.LayoutParams(a.dpi(52f), a.dpi(44f)))
        box.addView(row)
        showT()
        val quick = LinearLayout(a)
        for (bars in intArrayOf(1, 2, 4, 8)) quick.addView(a.dialogButton(if (bars == 1) a.getString(R.string.t_one_bar) else a.getString(R.string.t_n_bars, bars)) { target = bars * p.beatsPerBar; showT() }, a.buttonParams(true))
        box.addView(quick)
        val keep = CheckBox(a).apply { text = a.getString(R.string.t_keep_pitch); isChecked = a.prefs.getBoolean("keepPitch", true) }
        box.addView(keep)
        var dlg: AlertDialog? = null
        fun stretchTo(newLen: Long) {
            val kp = keep.isChecked
            a.prefs.edit().putBoolean("keepPitch", kp).apply()
            dlg?.dismiss()
            job(a, R.string.t_stretching, { e.pushEdit(Offline.stretchRange(e, p, track, start, end, newLen.toInt(), kp)) }) {
                a.timeline.setSelection(track, start, start + newLen)
            }
        }
        box.addView(a.dialogButton(a.getString(R.string.t_stretch_go), true) { stretchTo((target * beat).roundToLong()) }, a.buttonParams())
        if (p.locOut > p.locIn) box.addView(a.dialogButton(a.getString(R.string.t_fit_inout)) { stretchTo(p.locOut - p.locIn) }, a.buttonParams())
        a.note(box, a.getString(R.string.t_stretch_note))

        // ---- quantize ----
        a.header(box, R.string.t_quantize)
        val hits = TextView(a).apply { setTextColor(Pal.DIM); textSize = 12f }
        box.addView(hits)
        Thread { val n = Offline.countHits(p, track, start, end); a.handler.post { hits.text = a.getString(R.string.t_hits, n) } }.start()
        // grid as fractions of a whole note
        val grids = listOf("1/4" to 0.25, "1/8" to 0.125, "1/16" to 0.0625, "1/8T" to 1.0 / 12, "1/16T" to 1.0 / 24)
        var gi = a.prefs.getInt("quantGrid", 1).coerceIn(0, grids.size - 1)
        val chips = grids.map { Chip(a, it.first) }
        val gRow = LinearLayout(a)
        chips.forEachIndexed { k, c ->
            c.selected2 = k == gi
            c.setOnClickListener { gi = k; chips.forEachIndexed { m, x -> x.selected2 = m == k } }
            gRow.addView(c, LinearLayout.LayoutParams(0, a.dpi(40f), 1f).apply { setMargins(a.dpi(2f), a.dpi(2f), a.dpi(2f), a.dpi(2f)) })
        }
        box.addView(gRow)
        val strText = TextView(a).apply { setTextColor(Pal.TEXT) }
        var strength = a.prefs.getInt("quantStrength", 100)
        fun showS() { strText.text = a.getString(R.string.t_strength, strength) }
        val sb = SeekBar(a).apply { max = 100; progress = strength }
        sb.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(s: SeekBar, v: Int, fromUser: Boolean) { strength = v; showS() }
            override fun onStartTrackingTouch(s: SeekBar) {}
            override fun onStopTrackingTouch(s: SeekBar) {}
        })
        showS()
        box.addView(strText); box.addView(sb)
        box.addView(a.dialogButton(a.getString(R.string.t_quantize_go), true) {
            a.prefs.edit().putInt("quantGrid", gi).putInt("quantStrength", strength).apply()
            dlg?.dismiss()
            val grid = p.quarterFrames * 4 * grids[gi].second
            var res: se.jonsolberg.sideb.audio.TimeStretch.QuantizeResult? = null
            job(a, R.string.t_quantizing, {
                val (ed, q) = Offline.quantizeRange(e, p, track, start, end, grid, strength / 100f)
                e.pushEdit(ed); res = q
            }) { res?.let { a.toast(a.getString(R.string.t_quantized, it.moved, it.hits)) } }
        }, a.buttonParams())
        a.note(box, a.getString(R.string.t_quantize_note))

        // ---- locators ----
        a.header(box, R.string.t_locators)
        box.addView(a.dialogButton(a.getString(R.string.t_set_inout)) {
            p.locIn = start; p.locOut = end; a.timeline.invalidate(); a.saveSoon(); dlg?.dismiss()
            a.toast(a.getString(R.string.msg_inout_set))
        }, a.buttonParams())

        dlg = a.builder().setTitle(a.getString(R.string.t_title, p.tracks[track].name)).setView(a.scrolled(box))
            .setPositiveButton(R.string.close, null).show()
    }

    fun effects(a: MainActivity) {
        val p = a.project ?: return
        val f = p.fx
        val box = a.vbox()
        fun row(vararg knobs: View): LinearLayout {
            val r = LinearLayout(a)
            knobs.forEach { r.addView(it, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)) }
            box.addView(r)
            return r
        }
        fun k(label: Int, n: Pair<(Float) -> Float, (Float) -> Float>, def: Float, v: Float, fmt: (Float) -> String, set: (Float) -> Unit): KnobView =
            knob(a, a.getString(label), n, def, fmt) { set(it); a.saveSoon() }.apply { setValue(v) }

        a.header(box, R.string.reverb)
        row(
            k(R.string.k_size, Fmt.nLin, 0.6f, f.reverbSize, Fmt::pct) { f.reverbSize = it },
            k(R.string.k_tone, Fmt.nLin, 0.5f, f.reverbTone, Fmt::pct) { f.reverbTone = it },
            k(R.string.k_return, Fmt.nLin, 0.8f, f.reverbReturn, Fmt::pct) { f.reverbReturn = it }
        )
        a.header(box, R.string.delay)
        // TIME is in milliseconds when the delay runs free, and steps through note values when it's synced
        val time = k(R.string.k_time, Fmt.nDelayMs, 350f, f.delayMs, Fmt::ms) { f.delayMs = it }
        val notes = DelaySync.labels.size - 1
        val noteKnob = k(R.string.k_time, Pair({ v: Float -> (v - 1f) / (notes - 1) }, { n: Float -> (1 + Math.round(n * (notes - 1))).toFloat() }),
            3f, f.delaySync.coerceAtLeast(1).toFloat(), { v -> DelaySync.labels[v.toInt().coerceIn(1, notes)] }) {
            f.delaySync = it.toInt().coerceIn(1, notes)
        }
        val timeSlot = android.widget.FrameLayout(a).apply {
            addView(time); addView(noteKnob)
        }
        row(
            timeSlot,
            k(R.string.k_feedback, Fmt.nLin, 0.35f, f.delayFeedback, Fmt::pct) { f.delayFeedback = it },
            k(R.string.k_tone, Fmt.nLin, 0.5f, f.delayTone, Fmt::pct) { f.delayTone = it },
            k(R.string.k_return, Fmt.nLin, 0.7f, f.delayReturn, Fmt::pct) { f.delayReturn = it }
        )
        val syncRow = LinearLayout(a)
        val sync = PillButton(a, a.getString(R.string.delay_sync_tempo), Pal.ACCENT, 11f)
        var lastNote = f.delaySync.takeIf { it > 0 } ?: 3
        fun refreshSync() {
            val s = f.delaySync.coerceIn(0, notes)
            sync.checked = s != 0
            time.visibility = if (s == 0) View.VISIBLE else View.INVISIBLE
            noteKnob.visibility = if (s == 0) View.INVISIBLE else View.VISIBLE
            noteKnob.label = if (s == 0) a.getString(R.string.k_time) else DelaySync.labels[s]
            if (s != 0) noteKnob.setValue(s.toFloat())
            sync.invalidate()
        }
        noteKnob.onTouchState = { if (!it) refreshSync() }
        sync.setOnClickListener {
            if (f.delaySync == 0) f.delaySync = lastNote else { lastNote = f.delaySync; f.delaySync = 0 }
            refreshSync(); a.saveSoon()
        }
        val pp = PillButton(a, a.getString(R.string.ping_pong), Pal.ACCENT, 11f).apply { checked = f.delayPingPong }
        pp.setOnClickListener { f.delayPingPong = !f.delayPingPong; pp.checked = f.delayPingPong; a.saveSoon() }
        syncRow.addView(sync, LinearLayout.LayoutParams(0, a.dpi(38f), 1f))
        syncRow.addView(pp, LinearLayout.LayoutParams(0, a.dpi(38f), 1f))
        box.addView(syncRow)
        refreshSync()
        a.note(box, a.getString(R.string.fx_note))
        a.builder().setTitle(R.string.title_effects).setView(a.scrolled(box))
            .setPositiveButton(R.string.close, null)
            .setOnDismissListener { a.bindProject(zoom = false) }
            .show()
    }

    private var calibDialog: AlertDialog? = null

    /** Opens one settings section; [fill] builds its content and gets a way to close the page. */
    private fun section(a: MainActivity, title: Int, fill: (box: LinearLayout, close: () -> Unit) -> Unit) {
        val box = a.vbox()
        var dlg: AlertDialog? = null
        fill(box) { dlg?.dismiss() }
        dlg = a.builder().setTitle(title).setView(a.scrolled(box))
            .setPositiveButton(R.string.close, null).show()
    }

    /** Input source, latency and outputs. Also what the INPUT button by the counter opens. */
    fun audioSettings(a: MainActivity) = section(a, R.string.sec_audio) { box, _ ->
        val e = a.engine
        a.header(box, R.string.input)
        val prefs = listOf(AudioEngine.INPUT_AUTO, AudioEngine.INPUT_MIC, AudioEngine.INPUT_USB)
        a.radios(box, listOf(a.getString(R.string.input_auto), a.getString(R.string.input_mic), a.getString(R.string.input_usb)),
            prefs.indexOf(e.inputPref).coerceAtLeast(0)) {
            e.inputPref = prefs[it]
            a.prefs.edit().putString("inputPref", e.inputPref).apply()
            e.inputSettingsChanged()
        }
        val now = if (e.inputChannels > 0) a.getString(R.string.input_now, e.inputName, e.inputChannels)
        else a.getString(R.string.input_now_idle)
        a.note(box, now)
        a.note(box, a.getString(R.string.input_note))

        a.header(box, R.string.latency)
        val latText = TextView(a).apply { setTextColor(Pal.TEXT) }
        val seek = SeekBar(a).apply { max = 400 }
        val auto = CheckBox(a).apply { text = a.getString(R.string.latency_auto); isChecked = e.latencyAuto }
        fun refreshLat() {
            latText.text = a.getString(R.string.latency_value, e.latencyMs)
            seek.isEnabled = !e.latencyAuto
            seek.progress = e.latencyMs.roundToInt().coerceIn(0, 400)
        }
        auto.setOnCheckedChangeListener { _, c ->
            if (!c) e.manualLatencyMs = e.latencyMs
            e.latencyAuto = c
            a.prefs.edit().putBoolean("latencyAuto", c).putFloat("latencyMs", e.manualLatencyMs).apply()
            refreshLat()
        }
        seek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar, v: Int, fromUser: Boolean) {
                if (!fromUser) return
                e.manualLatencyMs = v.toFloat()
                a.prefs.edit().putFloat("latencyMs", e.manualLatencyMs).apply()
                latText.text = a.getString(R.string.latency_value, e.latencyMs)
            }
            override fun onStartTrackingTouch(sb: SeekBar) {}
            override fun onStopTrackingTouch(sb: SeekBar) {}
        })
        box.addView(auto); box.addView(latText); box.addView(seek)
        val measure = a.dialogButton(a.getString(R.string.latency_measure)) {
            calibDialog = a.builder().setTitle(R.string.latency_measure)
                .setMessage(R.string.latency_measure_msg)
                .setNegativeButton(android.R.string.cancel) { _, _ -> e.cancelCalibration() }
                .setCancelable(false)
                .show()
            e.calibrate()
        }
        box.addView(measure, a.buttonParams())
        a.note(box, a.getString(R.string.latency_note))
        refreshLat()

        a.header(box, R.string.cue_mix)
        a.radios(box, listOf(a.getString(R.string.cue_off), a.getString(R.string.cue_phone), a.getString(R.string.cue_split)),
            a.prefs.getInt("outMode", 0)) {
            a.prefs.edit().putInt("outMode", it).apply(); e.outMode = it
            if (it == 2) a.handler.postDelayed({ if (e.cueSplitFailed) a.toast(a.getString(R.string.msg_cue_split_failed)) }, 1500)
        }
        a.note(box, a.getString(R.string.cue_note))
    }

    fun pedalSettings(a: MainActivity) = section(a, R.string.pedals_midi) { box, close ->
        val e = a.engine
        val names = Studio.midi.deviceNames
        a.note(box, if (names.isEmpty()) a.getString(R.string.midi_none) else a.getString(R.string.midi_devices, names.joinToString(", ")))
        box.addView(a.dialogButton(a.getString(R.string.pedal_assign)) { close(); pedals(a) }, a.buttonParams())
        box.addView(CheckBox(a).apply {
            text = a.getString(R.string.midi_follow); isChecked = a.prefs.getBoolean("midiFollow", true)
            setOnCheckedChangeListener { _, c -> a.prefs.edit().putBoolean("midiFollow", c).apply() }
        })
        box.addView(CheckBox(a).apply {
            text = a.getString(R.string.midi_clock); isChecked = a.prefs.getBoolean("midiClock", false)
            setOnCheckedChangeListener { _, c -> a.prefs.edit().putBoolean("midiClock", c).apply(); e.sendClock = c }
        })
        a.note(box, a.getString(R.string.pedals_note))
    }

    fun clickSettings(a: MainActivity) = section(a, R.string.sec_click) { box, _ ->
        val p = a.project ?: return@section
        a.header(box, R.string.count_in)
        a.radios(box, listOf(a.getString(R.string.off), a.getString(R.string.one_bar), a.getString(R.string.two_bars)), p.countInBars) {
            p.countInBars = it; a.saveSoon()
        }
        // when the metronome plays is set with the CLICK button on the desk
        a.header(box, R.string.metronome)
        val vol = SeekBar(a).apply { max = 100; progress = (p.clickLevel * 100).roundToInt() }
        vol.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar, v: Int, fromUser: Boolean) { p.clickLevel = v / 100f; a.saveSoon() }
            override fun onStartTrackingTouch(sb: SeekBar) {}
            override fun onStopTrackingTouch(sb: SeekBar) {}
        })
        a.note(box, a.getString(R.string.click_volume))
        box.addView(vol)
    }

    fun transportSettings(a: MainActivity) = section(a, R.string.sec_transport) { box, _ ->
        val e = a.engine
        a.header(box, R.string.transport)
        box.addView(CheckBox(a).apply {
            text = a.getString(R.string.auto_return); isChecked = e.autoReturn
            setOnCheckedChangeListener { _, c -> e.autoReturn = c; a.prefs.edit().putBoolean("autoReturn", c).apply() }
        })
        a.note(box, a.getString(R.string.auto_return_note))
        a.header(box, R.string.keep_screen)
        val ks = listOf("always", "playing", "never")
        a.radios(box, listOf(a.getString(R.string.keep_always), a.getString(R.string.keep_playing), a.getString(R.string.keep_never)),
            ks.indexOf(a.prefs.getString("keepScreen", "always")).coerceAtLeast(0)) {
            a.prefs.edit().putString("keepScreen", ks[it]).apply(); a.updateKeepScreen()
        }
    }

    fun lookSettings(a: MainActivity) = section(a, R.string.sec_look) { box, close ->
        a.header(box, R.string.appearance)
        val themes = listOf("auto", "dark", "light")
        a.radios(box, listOf(a.getString(R.string.theme_auto), a.getString(R.string.theme_dark), a.getString(R.string.theme_light)),
            themes.indexOf(a.prefs.getString("theme", "auto")).coerceAtLeast(0)) {
            a.prefs.edit().putString("theme", themes[it]).apply()
            close()
            a.saveNow()
            a.recreate()
        }
        a.header(box, R.string.language)
        val langs = listOf("", "sv", "en")
        a.radios(box, listOf(a.getString(R.string.lang_auto), "Svenska", "English"), langs.indexOf(Lang.current(a)).coerceAtLeast(0)) {
            close()
            a.saveNow()
            Lang.set(a, langs[it])
        }
    }

    fun calibrationDone(a: MainActivity, ms: Float?) {
        try { calibDialog?.dismiss() } catch (_: Exception) { }
        calibDialog = null
        val e = a.engine
        if (ms == null) {
            a.builder().setTitle(R.string.latency_measure).setMessage(R.string.latency_failed)
                .setPositiveButton(android.R.string.ok, null).show()
        } else {
            e.manualLatencyMs = ms
            e.latencyAuto = false
            a.prefs.edit().putBoolean("latencyAuto", false).putFloat("latencyMs", ms).apply()
            a.builder().setTitle(R.string.latency_measure).setMessage(a.getString(R.string.latency_result, ms))
                .setPositiveButton(android.R.string.ok, null).show()
        }
    }

    fun about(a: MainActivity) {
        val box = a.vbox()
        a.note(box, a.getString(R.string.about_text, BuildConfig.VERSION_NAME))
        box.addView(a.dialogButton(a.getString(R.string.support_me), true) { open(a, "https://ko-fi.com/jonsolberg") }, a.buttonParams())
        box.addView(a.dialogButton(a.getString(R.string.manual_button)) { a.openManual() }, a.buttonParams())
        box.addView(a.dialogButton(a.getString(R.string.github)) { open(a, "https://github.com/jonsolberg/Side-B") }, a.buttonParams())
        a.note(box, a.getString(R.string.license_text))
        a.builder().setTitle(R.string.app_name).setView(a.scrolled(box))
            .setPositiveButton(R.string.close, null).show()
    }

    private fun open(a: MainActivity, url: String) {
        try { a.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) } catch (_: Exception) { }
    }

    // ---------------- export ----------------

    private enum class What { MIX, STEMS, BACKUP }

    private var exWhat = What.MIX
    private var exFormat = Offline.MixFormat.WAV24
    private var exRange = 0
    private var exProcessed = false
    private var exNormalize = false
    private var exFadeIn = false
    private var exFadeOut = false
    private fun mixOptions() = Offline.MixOptions(exNormalize, if (exFadeIn) 1f else 0f, if (exFadeOut) 3f else 0f)

    private fun safeName(s: String) = s.replace(Regex("[\\\\/:*?\"<>|]"), "_").trim().ifEmpty { "Side B" }

    fun export(a: MainActivity) {
        val p = a.project ?: return
        if (p.isEmpty) { a.toast(a.getString(R.string.msg_nothing_to_export)); return }
        val box = a.vbox()
        a.header(box, R.string.export_what)
        val fmtBox = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL }
        val stemBox = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL }
        val rangeBox = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL }
        fun vis() {
            fmtBox.visibility = if (exWhat == What.MIX) View.VISIBLE else View.GONE
            stemBox.visibility = if (exWhat == What.STEMS) View.VISIBLE else View.GONE
            rangeBox.visibility = if (exWhat == What.BACKUP) View.GONE else View.VISIBLE
        }
        a.radios(box, listOf(a.getString(R.string.export_mix), a.getString(R.string.export_stems), a.getString(R.string.export_backup)),
            exWhat.ordinal) { exWhat = What.values()[it]; vis() }
        val normBox = CheckBox(a).apply { text = a.getString(R.string.export_normalize); isChecked = exNormalize; setOnCheckedChangeListener { _, c -> exNormalize = c } }
        val fadeInBox = CheckBox(a).apply { text = a.getString(R.string.export_fade_in); isChecked = exFadeIn; setOnCheckedChangeListener { _, c -> exFadeIn = c } }
        val fadeOutBox = CheckBox(a).apply { text = a.getString(R.string.export_fade_out); isChecked = exFadeOut; setOnCheckedChangeListener { _, c -> exFadeOut = c } }
        a.header(fmtBox, R.string.format)
        val formats = Offline.MixFormat.values()
        a.radios(fmtBox, listOf(a.getString(R.string.fmt_wav16), a.getString(R.string.fmt_wav24), a.getString(R.string.fmt_m4a)),
            exFormat.ordinal) { exFormat = formats[it] }
        fmtBox.addView(normBox); fmtBox.addView(fadeInBox); fmtBox.addView(fadeOutBox)
        box.addView(fmtBox)
        a.header(stemBox, R.string.stems_kind)
        a.radios(stemBox, listOf(a.getString(R.string.stems_dry), a.getString(R.string.stems_processed)), if (exProcessed) 1 else 0) {
            exProcessed = it == 1
        }
        box.addView(stemBox)
        a.header(rangeBox, R.string.range)
        a.radios(rangeBox, listOf(a.getString(R.string.range_song), a.getString(R.string.range_locators)), exRange) { exRange = it }
        box.addView(rangeBox)
        vis()
        a.builder().setTitle(R.string.export).setView(a.scrolled(box))
            .setPositiveButton(R.string.save_to) { _, _ -> exportSave(a) }
            .setNeutralButton(R.string.share) { _, _ -> exportShare(a) }
            .setNegativeButton(android.R.string.cancel, null).show()
    }

    private fun MainActivity.range(): Offline.Range {
        val p = project!!
        return if (exRange == 0) Offline.songRange(p) else Offline.locatorRange(p)
    }

    private fun exportSave(a: MainActivity) {
        val p = a.project ?: return
        val base = safeName(p.name)
        when (exWhat) {
            What.MIX -> start(a, Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                .setType(exFormat.mime).putExtra(Intent.EXTRA_TITLE, "$base.${exFormat.ext}"), MainActivity.REQ_SAVE_MIX)
            What.STEMS -> start(a, Intent(Intent.ACTION_OPEN_DOCUMENT_TREE), MainActivity.REQ_SAVE_STEMS)
            What.BACKUP -> exportBackupChooser(a)
        }
    }

    private fun exportBackupChooser(a: MainActivity) {
        val p = a.project ?: return
        exWhat = What.BACKUP
        start(a, Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
            .setType("application/octet-stream").putExtra(Intent.EXTRA_TITLE, "${safeName(p.name)}.sideb"), MainActivity.REQ_SAVE_BACKUP)
    }

    private fun copyToUri(a: MainActivity, f: File, uri: Uri) {
        a.contentResolver.openOutputStream(uri, "wt")!!.use { out -> f.inputStream().use { it.copyTo(out, 1 shl 16) } }
    }

    fun doSaveMix(a: MainActivity, uri: Uri) {
        val p = a.project ?: return
        val r = a.range()
        val fmt = exFormat
        val opts = mixOptions()
        job(a, R.string.exporting, { prog ->
            val tmp = File(ShareProvider.dir(a), "mix.${fmt.ext}")
            Offline.exportMix(p, tmp, fmt, r, prog, opts)
            copyToUri(a, tmp, uri)
            tmp.delete()
        }) { a.toast(a.getString(R.string.msg_exported)) }
    }

    fun doSaveStems(a: MainActivity, tree: Uri) {
        val p = a.project ?: return
        val r = a.range()
        val processed = exProcessed
        job(a, R.string.exporting, { prog ->
            val dir = File(ShareProvider.dir(a), "stems").apply { deleteRecursively(); mkdirs() }
            val files = Offline.exportStems(p, dir, safeName(p.name), processed, r, prog)
            val parent = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
            for (f in files) {
                val doc = DocumentsContract.createDocument(a.contentResolver, parent, "audio/wav", f.name)
                    ?: throw java.io.IOException("Couldn't create ${f.name}")
                copyToUri(a, f, doc)
            }
            dir.deleteRecursively()
        }) { a.toast(a.getString(R.string.msg_exported)) }
    }

    fun doSaveBackup(a: MainActivity, uri: Uri) {
        val p = a.project ?: return
        a.saveNow()
        job(a, R.string.exporting, { prog ->
            a.contentResolver.openOutputStream(uri, "wt")!!.use { Studio.store.exportBackup(p, it, prog) }
        }) { a.toast(a.getString(R.string.msg_exported)) }
    }

    private fun exportShare(a: MainActivity) {
        val p = a.project ?: return
        val base = safeName(p.name)
        val what = exWhat
        val fmt = exFormat
        val processed = exProcessed
        val opts = mixOptions()
        val r = a.range()
        val shareDir = ShareProvider.dir(a)
        shareDir.listFiles()?.forEach { if (it.isFile) it.delete() }
        val out = ArrayList<File>()
        job(a, R.string.exporting, { prog ->
            when (what) {
                What.MIX -> {
                    val f = File(shareDir, "$base.${fmt.ext}")
                    Offline.exportMix(p, f, fmt, r, prog, opts); out.add(f)
                }
                What.STEMS -> out.addAll(Offline.exportStems(p, shareDir, base, processed, r, prog))
                What.BACKUP -> {
                    val f = File(shareDir, "$base.sideb")
                    f.outputStream().use { Studio.store.exportBackup(p, it, prog) }
                    out.add(f)
                }
            }
        }) {
            if (out.isEmpty()) return@job
            val uris = ArrayList(out.map { ShareProvider.uriFor(it) })
            val i = if (uris.size == 1) {
                Intent(Intent.ACTION_SEND).setType(ShareProvider.mimeFor(out[0].name)).putExtra(Intent.EXTRA_STREAM, uris[0])
            } else {
                Intent(Intent.ACTION_SEND_MULTIPLE).setType("audio/*").putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris)
            }
            val clip = ClipData.newRawUri(out[0].name, uris[0])
            for (k in 1 until uris.size) clip.addItem(ClipData.Item(uris[k]))
            i.clipData = clip
            i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            a.startActivity(Intent.createChooser(i, a.getString(R.string.share)))
        }
    }
}
