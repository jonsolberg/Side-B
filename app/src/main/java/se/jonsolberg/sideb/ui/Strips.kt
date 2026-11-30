/*
 * Side B – an eight-track portastudio for Android
 * Copyright (C) 2026 Jon Solberg
 * Licensed under the GNU General Public License v3 or later. See the LICENSE file for details.
 */
package se.jonsolberg.sideb.ui

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Typeface
import android.content.res.ColorStateList
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import se.jonsolberg.sideb.R
import se.jonsolberg.sideb.audio.DelaySync
import se.jonsolberg.sideb.project.Project
import se.jonsolberg.sideb.project.TrackState
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.roundToInt

object Fmt {
    fun pct(v: Float) = "${(v * 100).roundToInt()}%"
    fun db(v: Float) = (if (v > 0.05f) "+" else "") + String.format("%.1f dB", v)
    fun pan(v: Float): String {
        val n = (v * 50).roundToInt()
        return when { n == 0 -> "C"; n < 0 -> "L${-n}"; else -> "R$n" }
    }
    fun hz(v: Float) = if (v >= 1000f) String.format("%.1fk", v / 1000f) else "${v.roundToInt()}"
    fun ms(v: Float) = "${v.roundToInt()} ms"

    // Normalization helpers for knobs
    val nLin = Pair({ v: Float -> v }, { n: Float -> n })
    val nPan = Pair({ v: Float -> (v + 1f) / 2f }, { n: Float -> (n * 2f - 1f).let { if (abs(it) < 0.03f) 0f else it } })
    val nTrim = Pair({ v: Float -> (v + 24f) / 48f }, { n: Float -> (n * 48f - 24f).let { if (abs(it) < 0.5f) 0f else (it * 2).roundToInt() / 2f } })
    val nEq = Pair({ v: Float -> (v + 12f) / 24f }, { n: Float -> (n * 24f - 12f).let { if (abs(it) < 0.3f) 0f else it } })
    val nFreq = Pair({ v: Float -> (ln(v / 200f) / ln(25f)) }, { n: Float -> 200f * exp(n * ln(25f)) })
    val nDelayMs = Pair({ v: Float -> (ln(v / 20f) / ln(75f)) }, { n: Float -> 20f * exp(n * ln(75f)) })
}

fun panelBackground(ctx: Context, color: Int = Pal.PANEL, radiusDp: Float = 8f) = GradientDrawable().apply {
    setColor(color)
    cornerRadius = ctx.dp(radiusDp)
}

fun knob(
    ctx: Context, label: String, n: Pair<(Float) -> Float, (Float) -> Float>, def: Float,
    fmt: (Float) -> String, bipolar: Boolean = false, color: Int = Pal.ACCENT, onChange: (Float) -> Unit
) = KnobView(ctx, label, n.first, n.second, def, fmt, bipolar, color, onChange)

/** Height of the name row at the top of every strip (the master's title too), so the strips line up. */
const val STRIP_HEAD_DP = 30f

interface StripCallbacks {
    fun onTrackChanged()
    fun onTrackMenu(track: Int)
    fun onInputPick(track: Int)
}

/** One channel strip of the desk. */
@SuppressLint("ViewConstructor")
class ChannelStrip(ctx: Context, val index: Int, private val cb: StripCallbacks) : LinearLayout(ctx) {
    private var t: TrackState? = null
    private val color = Pal.TRACK[index]
    val name = TextView(ctx)
    val input = PillButton(ctx, "IN 1", Pal.BLUE, 10f)
    // Input gain, like the gain knob at the top of a desk channel: −24 … +24 dB, double-tap for 0
    private val trim = knob(ctx, ctx.getString(R.string.k_trim), Fmt.nTrim, 0f, Fmt::db, true, color) { v -> t?.inputGainDb = v; cb.onTrackChanged() }
    private val pan = knob(ctx, ctx.getString(R.string.k_pan), Fmt.nPan, 0f, Fmt::pan, true, color) { v -> t?.pan = v; cb.onTrackChanged() }
    private val rev = knob(ctx, ctx.getString(R.string.k_reverb), Fmt.nLin, 0f, Fmt::pct, false, color) { v -> t?.reverbSend = v; cb.onTrackChanged() }
    private val cue = knob(ctx, ctx.getString(R.string.k_cue), Pair({ v: Float -> v / 1.5f }, { n: Float -> (n * 1.5f).let { if (kotlin.math.abs(it - 1f) < 0.04f) 1f else it } }),
        1f, Fmt::pct, false, color) { v -> t?.cue = v; cb.onTrackChanged() }
    private val dly = knob(ctx, ctx.getString(R.string.k_delay), Fmt.nLin, 0f, Fmt::pct, false, color) { v -> t?.delaySend = v; cb.onTrackChanged() }
    private val hi = knob(ctx, ctx.getString(R.string.k_high), Fmt.nEq, 0f, Fmt::db, true, color) { v -> t?.eqHigh = v; cb.onTrackChanged() }
    private val mid = knob(ctx, ctx.getString(R.string.k_mid), Fmt.nEq, 0f, Fmt::db, true, color) { v -> t?.eqMid = v; cb.onTrackChanged() }
    private val freq = knob(ctx, ctx.getString(R.string.k_freq), Fmt.nFreq, 1000f, Fmt::hz, false, color) { v -> t?.eqMidFreq = v; cb.onTrackChanged() }
    private val lo = knob(ctx, ctx.getString(R.string.k_low), Fmt.nEq, 0f, Fmt::db, true, color) { v -> t?.eqLow = v; cb.onTrackChanged() }
    private val comp = knob(ctx, ctx.getString(R.string.k_comp), Fmt.nLin, 0f, Fmt::pct, false, color) { v -> t?.comp = v; cb.onTrackChanged() }
    private val lowCut = PillButton(ctx, ctx.getString(R.string.b_lowcut), color, 9f)
    private val mixPage = LinearLayout(ctx)
    private val eqPage = LinearLayout(ctx)
    val fader = FaderView(ctx, color) { v -> t?.volumeDb = v; cb.onTrackChanged() }
    val meter = MeterView(ctx, 1)
    private val rec = PillButton(ctx, "R", Pal.REC, 11f)
    private val mute = PillButton(ctx, "M", Pal.YELLOW, 11f)
    private val solo = PillButton(ctx, "S", Pal.PLAY, 11f)
    private val mon = PillButton(ctx, ctx.getString(R.string.b_mon), Pal.BLUE, 9f)
    private val auto = PillButton(ctx, ctx.getString(R.string.b_auto_off), Pal.PLAY, 9f)

    init {
        orientation = VERTICAL
        background = panelBackground(ctx)
        val pad = ctx.dpi(2f)
        setPadding(pad, pad, pad, pad)

        name.setTextColor(color)
        name.typeface = Typeface.DEFAULT_BOLD
        name.textSize = 11f
        name.gravity = Gravity.CENTER
        name.isSingleLine = true
        name.ellipsize = TextUtils.TruncateAt.END
        // Looks like a button: outlined in the track colour, with a ▾ and a ripple when tapped.
        name.setPadding(ctx.dpi(4f), ctx.dpi(5f), ctx.dpi(2f), ctx.dpi(5f))
        val tc = color
        val shape = GradientDrawable().apply {
            setColor(Pal.withAlpha(tc, 0.12f))
            setStroke(ctx.dpi(1f), Pal.withAlpha(tc, 0.55f))
            cornerRadius = ctx.dp(6f)
        }
        name.background = RippleDrawable(ColorStateList.valueOf(Pal.withAlpha(color, 0.35f)), shape, null)
        ctx.getDrawable(R.drawable.ic_expand)?.mutate()?.let { d ->
            d.setTint(color)
            d.setBounds(0, 0, ctx.dpi(14f), ctx.dpi(14f))
            name.setCompoundDrawables(null, null, d, null)
        }
        name.compoundDrawablePadding = 0
        name.isClickable = true
        name.contentDescription = ctx.getString(R.string.track_menu_hint)
        name.setOnClickListener { cb.onTrackMenu(index) }
        addView(name, LayoutParams(LayoutParams.MATCH_PARENT, ctx.dpi(STRIP_HEAD_DP)).apply { bottomMargin = ctx.dpi(2f) })

        input.setOnClickListener { cb.onInputPick(index) }
        addView(input, LayoutParams(LayoutParams.MATCH_PARENT, ctx.dpi(28f)))

        mixPage.orientation = VERTICAL
        mixPage.addView(trim); mixPage.addView(pan); mixPage.addView(rev); mixPage.addView(dly); mixPage.addView(cue)
        eqPage.orientation = VERTICAL
        eqPage.addView(hi); eqPage.addView(mid); eqPage.addView(freq); eqPage.addView(lo); eqPage.addView(comp)
        lowCut.setOnClickListener { val tr = t ?: return@setOnClickListener; tr.lowCut = !tr.lowCut; lowCut.checked = tr.lowCut; cb.onTrackChanged() }
        eqPage.addView(lowCut, LayoutParams(LayoutParams.MATCH_PARENT, ctx.dpi(26f)))
        val pages = FrameLayout(ctx)
        pages.addView(mixPage, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT))
        pages.addView(eqPage, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT))
        addView(pages, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        setPage(false)

        val faderRow = LinearLayout(ctx)
        faderRow.orientation = HORIZONTAL
        faderRow.addView(fader, LayoutParams(0, LayoutParams.MATCH_PARENT, 1f))
        faderRow.addView(meter, LayoutParams(ctx.dpi(6f), LayoutParams.MATCH_PARENT).apply {
            topMargin = ctx.dpi(18f); bottomMargin = ctx.dpi(6f); rightMargin = ctx.dpi(2f)
        })
        addView(faderRow, LayoutParams(LayoutParams.MATCH_PARENT, ctx.dpi(170f)))

        val row1 = LinearLayout(ctx)
        row1.addView(rec, LayoutParams(0, ctx.dpi(32f), 1f))
        row1.addView(mute, LayoutParams(0, ctx.dpi(32f), 1f))
        val row2 = LinearLayout(ctx)
        row2.addView(solo, LayoutParams(0, ctx.dpi(32f), 1f))
        row2.addView(mon, LayoutParams(0, ctx.dpi(32f), 1f))
        addView(row1, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        addView(row2, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        addView(auto, LayoutParams(LayoutParams.MATCH_PARENT, ctx.dpi(30f)))
        auto.setOnClickListener { val tr = t ?: return@setOnClickListener; tr.autoMode = (tr.autoMode + 1) % 3; refreshButtons(); cb.onTrackChanged() }
        fader.onTouchState = { on -> t?.touchVol = on }
        pan.onTouchState = { on -> t?.touchPan = on }

        rec.setOnClickListener { val tr = t ?: return@setOnClickListener; tr.armed = !tr.armed; refreshButtons(); cb.onTrackChanged() }
        mute.setOnClickListener { val tr = t ?: return@setOnClickListener; tr.mute = !tr.mute; refreshButtons(); cb.onTrackChanged() }
        solo.setOnClickListener { val tr = t ?: return@setOnClickListener; tr.solo = !tr.solo; refreshButtons(); cb.onTrackChanged() }
        mon.setOnClickListener { val tr = t ?: return@setOnClickListener; tr.monitor = !tr.monitor; refreshButtons(); cb.onTrackChanged() }
    }

    fun setPage(eq: Boolean) {
        mixPage.visibility = if (eq) View.INVISIBLE else View.VISIBLE
        eqPage.visibility = if (eq) View.VISIBLE else View.INVISIBLE
    }

    fun bind(track: TrackState) {
        t = track
        name.text = track.name
        trim.setValue(track.inputGainDb); pan.setValue(track.pan); rev.setValue(track.reverbSend); dly.setValue(track.delaySend); cue.setValue(track.cue)
        hi.setValue(track.eqHigh); mid.setValue(track.eqMid); freq.setValue(track.eqMidFreq); lo.setValue(track.eqLow); comp.setValue(track.comp)
        lowCut.checked = track.lowCut
        fader.setDb(track.volumeDb)
        meter.reset()
        refreshButtons()
    }

    fun refreshButtons() {
        val tr = t ?: return
        rec.checked = tr.armed
        mute.checked = tr.mute
        solo.checked = tr.solo
        mon.checked = tr.monitor
        auto.text = context.getString(when (tr.autoMode) { 1 -> R.string.b_auto_read; 2 -> R.string.b_auto_write; else -> R.string.b_auto_off })
        auto.onColor = if (tr.autoMode == 2) Pal.REC else Pal.PLAY
        auto.checked = tr.autoMode != 0
        auto.invalidate()
        name.text = tr.name
    }

    fun setInputLabel(text: String) { if (input.text != text) { input.text = text; input.requestLayout(); input.invalidate() } }

    fun setRecBlink(b: Boolean) { rec.blink = b; if (b) rec.invalidate() }

    /** While the tape plays, fader and pan follow the automation (unless you're holding them). */
    fun followAutomation(playing: Boolean) {
        val tr = t ?: return
        // the trim can also be set in the input dialog
        if (!trim.isDragging && kotlin.math.abs(trim.value - tr.inputGainDb) > 0.01f) trim.setValue(tr.inputGainDb)
        if (!playing || tr.autoMode == 0) return
        if (!tr.autoVol.isEmpty && !fader.isDragging && kotlin.math.abs(fader.db - tr.effVolDb) > 0.05f) fader.setDb(tr.effVolDb)
        if (!tr.autoPan.isEmpty && !pan.isDragging && kotlin.math.abs(pan.value - tr.effPan) > 0.005f) pan.setValue(tr.effPan)
        if (tr.autoMode == 1 && !tr.autoMute.isEmpty && mute.checked != tr.effMute) mute.checked = tr.effMute
    }
}

/** The master section: effect returns and the master fader. */
@SuppressLint("ViewConstructor")
class MasterStrip(ctx: Context, onFx: () -> Unit, private val onChanged: () -> Unit) : LinearLayout(ctx) {
    private var p: Project? = null
    private val revRet = knob(ctx, ctx.getString(R.string.k_rev_return), Fmt.nLin, 0.8f, Fmt::pct) { v -> p?.fx?.reverbReturn = v; onChanged() }
    private val dlyRet = knob(ctx, ctx.getString(R.string.k_dly_return), Fmt.nLin, 0.7f, Fmt::pct) { v -> p?.fx?.delayReturn = v; onChanged() }
    private val dlyFb = knob(ctx, ctx.getString(R.string.k_feedback), Fmt.nLin, 0.35f, Fmt::pct) { v -> p?.fx?.delayFeedback = v; onChanged() }
    private val bal = knob(ctx, ctx.getString(R.string.k_balance), Fmt.nPan, 0f, Fmt::pan, true) { v -> p?.masterBal = v; onChanged() }
    private val syncBtn = PillButton(ctx, "1/8", Pal.ACCENT, 10f)
    private val mono = PillButton(ctx, ctx.getString(R.string.b_mono), Pal.YELLOW, 10f)
    val fader = FaderView(ctx, Pal.REC) { v -> p?.masterDb = v; onChanged() }
    private val limit = PillButton(ctx, ctx.getString(R.string.b_limit), Pal.ACCENT, 9f)
    val meter = MeterView(ctx, 2)

    init {
        orientation = VERTICAL
        background = panelBackground(ctx, Pal.MASTER)
        // same padding and row heights as the channel strips, so knobs, faders and buttons line up
        val pad = ctx.dpi(2f)
        setPadding(pad, pad, pad, pad)
        val title = TextView(ctx).apply {
            text = ctx.getString(R.string.master)
            setTextColor(Pal.TEXT); typeface = Typeface.DEFAULT_BOLD; textSize = 11f; gravity = Gravity.CENTER
        }
        addView(title, LayoutParams(LayoutParams.MATCH_PARENT, ctx.dpi(STRIP_HEAD_DP)).apply { bottomMargin = ctx.dpi(2f) })
        val fx = PillButton(ctx, ctx.getString(R.string.b_fx), Pal.ACCENT, 10f)
        fx.setOnClickListener { onFx() }
        addView(fx, LayoutParams(LayoutParams.MATCH_PARENT, ctx.dpi(28f)))
        val knobs = LinearLayout(ctx).apply { orientation = VERTICAL }
        knobs.addView(revRet); knobs.addView(dlyRet); knobs.addView(dlyFb); knobs.addView(bal)
        syncBtn.setOnClickListener {
            val pr = p ?: return@setOnClickListener
            pr.fx.delaySync = (pr.fx.delaySync + 1) % DelaySync.labels.size
            refreshSync(); onChanged()
        }
        knobs.addView(syncBtn, LayoutParams(LayoutParams.MATCH_PARENT, ctx.dpi(26f)))
        // listen to the mix in mono, to check it holds up on one speaker
        mono.setOnClickListener { val pr = p ?: return@setOnClickListener; pr.masterMono = !pr.masterMono; mono.checked = pr.masterMono; onChanged() }
        knobs.addView(mono, LayoutParams(LayoutParams.MATCH_PARENT, ctx.dpi(26f)))
        addView(knobs, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        val spacer = View(ctx)
        addView(spacer, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))
        val faderRow = LinearLayout(ctx)
        faderRow.addView(fader, LayoutParams(0, LayoutParams.MATCH_PARENT, 1f))
        faderRow.addView(meter, LayoutParams(ctx.dpi(6f), LayoutParams.MATCH_PARENT).apply {
            topMargin = ctx.dpi(18f); bottomMargin = ctx.dpi(6f); rightMargin = ctx.dpi(2f)
        })
        addView(faderRow, LayoutParams(LayoutParams.MATCH_PARENT, ctx.dpi(170f)))
        limit.setOnClickListener { val pr = p ?: return@setOnClickListener; pr.masterLimit = !pr.masterLimit; limit.checked = pr.masterLimit; onChanged() }
        addView(limit, LayoutParams(LayoutParams.MATCH_PARENT, ctx.dpi(32f)))
        val clip = PillButton(ctx, ctx.getString(R.string.b_clip_reset), Pal.REC, 9f)
        clip.setOnClickListener { meter.reset() }
        addView(clip, LayoutParams(LayoutParams.MATCH_PARENT, ctx.dpi(32f)))
        // the channels' AUTO row
        addView(View(ctx), LayoutParams(LayoutParams.MATCH_PARENT, ctx.dpi(30f)))
    }

    private fun refreshSync() {
        val pr = p ?: return
        syncBtn.text = context.getString(R.string.delay_sync_label, DelaySync.labels[pr.fx.delaySync.coerceIn(0, DelaySync.labels.size - 1)])
        syncBtn.requestLayout(); syncBtn.invalidate()
    }

    fun bind(pr: Project) {
        p = pr
        revRet.setValue(pr.fx.reverbReturn)
        dlyRet.setValue(pr.fx.delayReturn)
        dlyFb.setValue(pr.fx.delayFeedback)
        bal.setValue(pr.masterBal)
        mono.checked = pr.masterMono
        fader.setDb(pr.masterDb)
        limit.checked = pr.masterLimit
        meter.reset()
        refreshSync()
    }
}
