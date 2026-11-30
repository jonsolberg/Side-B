/*
 * Side B – an eight-track portastudio for Android
 * Copyright (C) 2026 Jon Solberg
 * Licensed under the GNU General Public License v3 or later. See the LICENSE file for details.
 */
package se.jonsolberg.sideb.ui

import se.jonsolberg.sideb.project.TrackState

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Path
import android.os.SystemClock
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import se.jonsolberg.sideb.audio.AudioEngine
import se.jonsolberg.sideb.audio.TrackBuffer
import se.jonsolberg.sideb.project.Project
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToLong

/**
 * The "tape": a ruler with locators and eight lanes of waveforms with a playhead.
 * Tap to locate, drag to scroll, pinch to zoom, drag the IN/OUT flags on the ruler,
 * long-press a lane number for the track menu; hold on a lane and drag to select sound.
 */
class TimelineView(ctx: Context) : View(ctx) {
    interface Callbacks {
        fun onLocate(frame: Long)
        fun onLocatorsChanged()
        fun onLaneLongPress(track: Int)
        fun onArmToggle(track: Int)
        fun onMarkerTap(marker: se.jonsolberg.sideb.project.Marker)
        /** A sound selection was made, changed or cleared. */
        fun onSelectionChanged()
        /** The selection was dragged to [at] on lane [dst]. */
        fun onMoveSelection(src: Int, start: Long, end: Long, dst: Int, at: Long)
    }

    // ---- Sound selection on a lane: hold and drag to select, drag it to move, drag its edges to resize ----
    /** Lane of the selection, or −1 for none. */
    var selTrack = -1; private set
    var selStart = 0L; private set
    var selEnd = 0L; private set
    /** The lane last tapped: where Paste puts the clipboard. */
    var pasteLane = -1
    /** Set when the clipboard holds sound, to mark the paste lane. */
    var pasteReady = false
        set(v) { field = v; invalidate() }
    private var moveDF = 0L
    private var moveLane = 0
    private var selMoved = false

    fun setSelection(track: Int, start: Long, end: Long) {
        selTrack = track; selStart = min(start, end); selEnd = max(start, end)
        invalidate(); callbacks?.onSelectionChanged()
    }

    fun clearSelection() {
        if (selTrack < 0) return
        selTrack = -1; invalidate(); callbacks?.onSelectionChanged()
    }

    private fun laneAt(y: Float) = ((y - rulerH) / laneH()).toInt().coerceIn(0, TrackState.TRACKS - 1)

    var project: Project? = null
    var callbacks: Callbacks? = null
    var playhead = 0L
    var recording = false
    var following = true

    /** Frames per pixel. */
    private var fpp = 400.0
    private var left = 0.0 // frame at x = 0
    private var lastUserScroll = 0L
    private var dragLoc = 0 // 0 none, 1 in, 2 out
    private var downX = 0f
    private var downY = 0f
    private val slop = android.view.ViewConfiguration.get(ctx).scaledTouchSlop

    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val t = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = dp(10f); color = Pal.DIM }
    private val path = Path()
    private val rulerH get() = dp(24f)
    private val labelW get() = dp(32f)
    /** Which bank of strips (0 = 1–4, 1 = 5–8) the desk shows. */
    var bank = 0
        set(v) { field = v; invalidate() }

    private val scale = ScaleGestureDetector(ctx, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScale(d: ScaleGestureDetector): Boolean {
            val fx = left + (d.focusX - labelW) * fpp
            fpp = (fpp / d.scaleFactor).coerceIn(20.0, AudioEngine.SR * 2.0)
            left = max(0.0, fx - (d.focusX - labelW) * fpp)
            lastUserScroll = SystemClock.uptimeMillis()
            invalidate()
            return true
        }
    })

    private val gestures = GestureDetector(ctx, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDown(e: MotionEvent) = true

        override fun onScroll(e1: MotionEvent?, e2: MotionEvent, dx: Float, dy: Float): Boolean {
            if (dragLoc != 0) return true
            left = max(0.0, left + dx * fpp)
            lastUserScroll = SystemClock.uptimeMillis()
            invalidate()
            return true
        }

        override fun onSingleTapUp(e: MotionEvent): Boolean {
            if (dragLoc != 0 || consumed) return true
            if (e.x < labelW && e.y < rulerH) {
                // the corner button: show the whole song
                performHapticFeedback(android.view.HapticFeedbackConstants.VIRTUAL_KEY)
                zoomToFit()
                return true
            }
            if (e.x < labelW && e.y > rulerH) {
                val lane = ((e.y - rulerH) / laneH()).toInt().coerceIn(0, TrackState.TRACKS - 1)
                performHapticFeedback(android.view.HapticFeedbackConstants.VIRTUAL_KEY)
                callbacks?.onArmToggle(lane)
                return true
            }
            // A tap on the ruler jumps to the nearest bar line; a tap on the tape goes exactly there.
            if (e.y < rulerH) {
                // On the ruler: a marker nearby wins, otherwise the nearest bar line.
                val m = markerNear(e.x)
                if (m != null) callbacks?.onMarkerTap(m)
                else callbacks?.onLocate(snap(frameAt(e.x)))
            } else {
                pasteLane = laneAt(e.y)
                invalidate()
                callbacks?.onLocate(frameAt(e.x))
            }
            return true
        }

        override fun onLongPress(e: MotionEvent) {
            if (e.y < rulerH || dragLoc != 0) return
            val lane = laneAt(e.y)
            if (e.x < labelW) {
                // on the lane number: the track menu
                performLongClick()
                callbacks?.onLaneLongPress(lane)
                return
            }
            // on the tape: start selecting sound on this lane
            performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS)
            parent?.requestDisallowInterceptTouchEvent(true)
            selTrack = lane; pasteLane = lane
            selStart = frameAt(e.x); selEnd = selStart
            selAnchor = selStart
            dragLoc = 4
            invalidate()
        }
    })

    private fun laneH() = (height - rulerH) / TrackState.TRACKS.toFloat()
    private fun frameAt(x: Float): Long = max(0.0, left + (x - labelW) * fpp).roundToLong()
    private fun xOf(frame: Long): Float = (labelW + (frame - left) / fpp).toFloat()

    fun zoomToFit() {
        val p = project ?: return
        val len = max(p.lengthFrames.toLong(), AudioEngine.SR * 20L)
        fpp = (len * 1.1 / max(1f, width - labelW)).coerceIn(20.0, AudioEngine.SR * 2.0)
        left = 0.0
        invalidate()
    }

    fun zoom(factor: Double) {
        val center = playhead.toDouble()
        val cx = (center - left) / fpp
        fpp = (fpp * factor).coerceIn(20.0, AudioEngine.SR * 2.0)
        left = max(0.0, center - cx * fpp)
        invalidate()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        if (oldw == 0) zoomToFit()
    }

    /** Keeps the playhead in view while playing. */
    fun follow() {
        if (!following || SystemClock.uptimeMillis() - lastUserScroll < 2500) return
        val w = width - labelW
        if (w <= 0) return
        val x = (playhead - left) / fpp
        if (x > w * 0.85 || x < 0) {
            left = max(0.0, playhead - w * 0.15 * fpp)
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (e.actionMasked == MotionEvent.ACTION_DOWN) {
            downX = e.x; downY = e.y
            dragLoc = 0
            val pr = project
            if (pr != null && e.y < rulerH + dp(6f) && e.x >= labelW) {
                val xi = xOf(pr.locIn); val xo = xOf(pr.locOut)
                val di = abs(e.x - xi); val dO = abs(e.x - xo)
                val grab = dp(22f)
                // a touch on a marker's name tag is for the marker, even right next to a locator flag
                val onTag = e.y < dp(15f) && markerTags.values.any { e.x >= it.left && e.x <= it.right }
                if (!onTag && (di < grab || dO < grab)) dragLoc = if (di <= dO) 1 else 2
                if (dragLoc == 0) markerNear(e.x)?.let { m -> dragMarker = m; dragLoc = 3 }
            }
            if (pr != null && dragLoc == 0 && selTrack >= 0 && e.y > rulerH && e.x >= labelW && laneAt(e.y) == selTrack) {
                val xs = xOf(selStart); val xe = xOf(selEnd)
                val edge = dp(14f)
                when {
                    abs(e.x - xs) < edge && abs(e.x - xs) <= abs(e.x - xe) -> { dragLoc = 6; selAnchor = selEnd }
                    abs(e.x - xe) < edge -> { dragLoc = 7; selAnchor = selStart }
                    e.x > xs && e.x < xe -> { dragLoc = 5; moveDF = 0; moveLane = selTrack }
                }
                selMoved = false
                if (dragLoc >= 5) { parent?.requestDisallowInterceptTouchEvent(true); consumed = false; flagMoved = false; return true.also { gestures.onTouchEvent(e) } }
            }
            consumed = false
            flagMoved = false
            if (dragLoc != 0 && pr != null) {
                parent?.requestDisallowInterceptTouchEvent(true)
                flagOffset = when (dragLoc) { 1 -> xOf(pr.locIn); 2 -> xOf(pr.locOut); else -> xOf(dragMarker?.frame ?: 0) } - e.x
                if (dragLoc != 3 && SystemClock.uptimeMillis() - lastFlagTapAt < 350 && lastFlagTapWhich == dragLoc) {
                    // Double-tap: snap this flag to the nearest bar.
                    if (dragLoc == 1) pr.locIn = min(snap(pr.locIn), pr.locOut - AudioEngine.SR / 10).coerceAtLeast(0)
                    else pr.locOut = max(snap(pr.locOut), pr.locIn + AudioEngine.SR / 10)
                    performHapticFeedback(android.view.HapticFeedbackConstants.VIRTUAL_KEY)
                    lastFlagTapAt = 0
                    flagMoved = true // not a tap
                    consumed = true
                    invalidate()
                }
            }
        }
        // Sideways drags and pinches belong to the tape; vertical swipes scroll the page.
        if (e.actionMasked == MotionEvent.ACTION_POINTER_DOWN) parent?.requestDisallowInterceptTouchEvent(true)
        if (e.actionMasked == MotionEvent.ACTION_MOVE) {
            val dx = abs(e.x - downX); val dy = abs(e.y - downY)
            if (dx > slop && dx > dy) parent?.requestDisallowInterceptTouchEvent(true)
        }
        if (dragLoc >= 4) {
            when (e.actionMasked) {
                MotionEvent.ACTION_MOVE -> {
                    if (abs(e.x - downX) > slop || abs(e.y - downY) > slop) selMoved = true
                    when (dragLoc) {
                        4, 6, 7 -> { val f = frameAt(e.x); selStart = min(selAnchor, f); selEnd = max(selAnchor, f) }
                        5 -> if (selMoved) {
                            moveDF = ((e.x - downX) * fpp).roundToLong().coerceAtLeast(-selStart)
                            moveLane = laneAt(e.y)
                        }
                    }
                    invalidate()
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    val up = e.actionMasked == MotionEvent.ACTION_UP
                    when (dragLoc) {
                        4, 6, 7 -> if (selEnd - selStart < AudioEngine.SR / 50) clearSelection() else callbacks?.onSelectionChanged()
                        5 -> if (selMoved && up && (moveDF != 0L || moveLane != selTrack)) {
                            callbacks?.onMoveSelection(selTrack, selStart, selEnd, moveLane, selStart + moveDF)
                            selTrack = moveLane; selStart += moveDF; selEnd += moveDF; pasteLane = moveLane
                            callbacks?.onSelectionChanged()
                        } else if (!selMoved && up) { pasteLane = selTrack; callbacks?.onLocate(frameAt(e.x)) }
                    }
                    moveDF = 0
                    dragLoc = 0
                    consumed = true
                    parent?.requestDisallowInterceptTouchEvent(false)
                    invalidate()
                }
            }
            gestures.onTouchEvent(e)
            return true
        }
        if (dragLoc != 0 && !consumed && e.actionMasked == MotionEvent.ACTION_MOVE) {
            val pr = project
            if (pr != null) {
                if (abs(e.x - downX) > slop) flagMoved = true
                if (flagMoved) {
                    val f = frameAt(e.x + flagOffset)
                    when (dragLoc) {
                        1 -> pr.locIn = min(f, pr.locOut - AudioEngine.SR / 10).coerceAtLeast(0)
                        2 -> pr.locOut = max(f, pr.locIn + AudioEngine.SR / 10)
                        else -> dragMarker?.frame = f.coerceAtLeast(0)
                    }
                    val barIdx = floor((when (dragLoc) { 1 -> pr.locIn; 2 -> pr.locOut; else -> dragMarker?.frame ?: 0 }) / pr.barFrames).toLong()
                    if (lastBarCrossed != Long.MIN_VALUE && barIdx != lastBarCrossed) {
                        performHapticFeedback(android.view.HapticFeedbackConstants.CLOCK_TICK)
                    }
                    lastBarCrossed = barIdx
                    invalidate()
                }
            }
        }
        scale.onTouchEvent(e)
        if (!scale.isInProgress) gestures.onTouchEvent(e)
        if (e.actionMasked == MotionEvent.ACTION_UP || e.actionMasked == MotionEvent.ACTION_CANCEL) {
            if (dragLoc != 0) {
                if (!flagMoved && e.actionMasked == MotionEvent.ACTION_UP) {
                    lastFlagTapAt = SystemClock.uptimeMillis(); lastFlagTapWhich = dragLoc
                    // A tap (no drag) on a marker opens its menu.
                    if (dragLoc == 3) dragMarker?.let { callbacks?.onMarkerTap(it) }
                }
                if (dragLoc == 3 && flagMoved) project?.sortMarkers()
                callbacks?.onLocatorsChanged()
            }
            consumed = consumed || dragLoc == 3
            dragLoc = 0
            dragMarker = null
            lastBarCrossed = Long.MIN_VALUE
            parent?.requestDisallowInterceptTouchEvent(false)
        }
        return true
    }

    /** Snaps to the nearest beat when zoomed in enough for beats to be a few pixels apart. */
    /** The nearest bar line. */
    fun snap(f: Long): Long {
        val pr = project ?: return f
        val bar = pr.barFrames
        return ((f / bar).roundToLong() * bar).roundToLong().coerceAtLeast(0)
    }

    // Flag gestures: drag freely (with a tick at each bar line), double-tap to snap to the nearest bar.
    private var flagOffset = 0f
    private var selAnchor = 0L
    private var flagMoved = false
    private var lastBarCrossed = Long.MIN_VALUE
    private var lastFlagTapAt = 0L
    private var lastFlagTapWhich = 0
    private var consumed = false
    private var dragMarker: se.jonsolberg.sideb.project.Marker? = null

    /** Where each marker's name tag was drawn, so tapping the tag opens the marker too. */
    private val markerTags = HashMap<se.jonsolberg.sideb.project.Marker, RectF>()

    private fun markerNear(x: Float): se.jonsolberg.sideb.project.Marker? {
        markerTags.entries.firstOrNull { x >= it.value.left - dp(2f) && x <= it.value.right + dp(2f) }?.let { return it.key }
        val m = project?.markers?.minByOrNull { abs(xOf(it.frame) - x) } ?: return null
        return if (abs(xOf(m.frame) - x) < dp(16f)) m else null
    }

    override fun onDraw(c: Canvas) {
        val pr = project ?: return
        val w = width.toFloat()
        val lh = laneH()
        val rh = rulerH

        // Lanes
        for (i in 0 until TrackState.TRACKS) {
            val tr = pr.tracks[i]
            val y0 = rh + i * lh
            p.style = Paint.Style.FILL
            p.color = if (i % 2 == 0) Pal.PANEL else Pal.LANE_ALT
            c.drawRect(0f, y0, w, y0 + lh, p)
            if (tr.armed) {
                p.color = Pal.withAlpha(Pal.REC, 0.10f)
                c.drawRect(0f, y0, w, y0 + lh, p)
            }
        }

        // Locator region
        val xi = xOf(pr.locIn); val xo = xOf(pr.locOut)
        val regionColor = when {
            pr.punch -> Pal.REC
            pr.loop -> Pal.ACCENT
            else -> Pal.DIM
        }
        p.color = Pal.withAlpha(regionColor, if (pr.loop || pr.punch) 0.13f else 0.06f)
        c.drawRect(max(labelW, xi), rh, min(w, xo), height.toFloat(), p)

        // Bar grid
        val bar = pr.barFrames
        val pxPerBar = bar / fpp
        var step = 1
        while (pxPerBar * step < dp(48f)) step *= 2
        val firstBar = max(0, floor(left / bar).toInt())
        val lastBar = ceil((left + (w - labelW) * fpp) / bar).toInt()
        p.strokeWidth = dp(1f)
        var b = firstBar - firstBar % step
        while (b <= lastBar) {
            val x = xOf((b * bar).roundToLong())
            if (x >= labelW) {
                p.color = Pal.LINE
                c.drawLine(x, rh, x, height.toFloat(), p)
            }
            b += step
        }
        // Beat ticks when zoomed in
        if (pxPerBar / pr.beatsPerBar > dp(10f)) {
            val beat = pr.beatFrames
            var k = floor(left / beat).toLong()
            p.color = Pal.withAlpha(Pal.LINE, 0.6f)
            while (true) {
                val x = xOf((k * beat).roundToLong())
                if (x > w) break
                if (x >= labelW) c.drawLine(x, rh - dp(5f), x, rh, p)
                k++
            }
        }

        // Waveforms
        for (i in 0 until TrackState.TRACKS) {
            val tr = pr.tracks[i]
            val buf = tr.buffer
            val y0 = rh + i * lh
            val mid = y0 + lh / 2
            val col = Pal.TRACK[i]
            p.color = if (tr.mute) Pal.withAlpha(col, 0.35f) else col
            p.strokeWidth = max(1f, dp(1f))
            val peaks = buf.peaks
            val len = buf.length
            if (len > 0) {
                var x = labelW
                while (x < w) {
                    val f0 = left + (x - labelW) * fpp
                    val f1 = f0 + fpp
                    if (f0 >= len) break
                    val b0 = (f0 / TrackBuffer.PEAK_BLOCK).toInt()
                    val b1 = min(peaks.size - 1, max(b0, (f1 / TrackBuffer.PEAK_BLOCK).toInt()))
                    var m = 0f
                    for (k in b0..b1) if (k >= 0 && peaks[k] > m) m = peaks[k]
                    if (m > 0.002f) {
                        val a = min(1f, m) * (lh / 2 - dp(3f))
                        c.drawLine(x, mid - a, x, mid + a, p)
                    }
                    x += 1f
                }
            }
            // Volume automation as a thin line over the lane
            if (tr.autoMode != 0 && !tr.autoVol.isEmpty) {
                val pts = tr.autoVol.points()
                p.color = Pal.withAlpha(if (tr.autoMode == 2) Pal.REC else Pal.PLAY, 0.9f)
                p.strokeWidth = dp(1.5f)
                fun yOf(db: Float) = y0 + dp(3f) + (1f - FaderView.dbToNorm(db)) * (lh - dp(6f))
                var px0 = labelW; var py0 = yOf(pts.first().second)
                for ((f, v) in pts) {
                    val x = xOf(f).coerceIn(labelW, w); val y = yOf(v)
                    c.drawLine(px0, py0, x, y, p)
                    px0 = x; py0 = y
                }
                c.drawLine(px0, py0, w, py0, p)
            }

            // Lane header: track number and a record-arm button
            p.style = Paint.Style.FILL
            p.color = Pal.RULER
            c.drawRect(0f, y0, labelW, y0 + lh, p)
            // the lanes whose strips are on the desk right now get a bar in their colour
            if (i / TrackState.BANK == bank) {
                p.color = col
                c.drawRect(0f, y0 + dp(2f), dp(2.5f), y0 + lh - dp(2f), p)
            }
            // number and arm button side by side, so they fit the narrower lanes
            t.color = col
            t.textSize = dp(10.5f)
            t.isFakeBoldText = true
            val num = (i + 1).toString()
            val cy = y0 + lh / 2
            c.drawText(num, dp(9f) - t.measureText(num) / 2, cy + dp(3.8f), t)
            t.isFakeBoldText = false
            val r = min(dp(6f), lh * 0.2f)
            val cx = labelW - dp(9.5f)
            if (tr.armed) {
                p.color = if (recording) Pal.REC else Pal.withAlpha(Pal.REC, if ((SystemClock.uptimeMillis() / 350) % 2 == 0L) 1f else 0.45f)
                c.drawCircle(cx, cy, r, p)
            } else {
                p.style = Paint.Style.STROKE
                p.strokeWidth = dp(1.5f)
                p.color = Pal.withAlpha(Pal.REC, 0.6f)
                c.drawCircle(cx, cy, r, p)
                p.style = Paint.Style.FILL
            }
            p.color = Pal.LINE
            c.drawLine(0f, y0, w, y0, p)
        }

        // Ruler
        p.color = Pal.RULER
        c.drawRect(0f, 0f, w, rh, p)
        t.color = Pal.DIM
        b = firstBar - firstBar % step
        while (b <= lastBar) {
            val x = xOf((b * bar).roundToLong())
            if (x >= labelW) {
                p.color = Pal.LINE
                c.drawLine(x, rh * 0.45f, x, rh, p)
                t.textSize = dp(10f)
                c.drawText((b + 1).toString(), x + dp(3f), rh * 0.62f, t)
            }
            b += step
        }
        // Markers: a small diamond on the ruler, a faint line down the tape and the name
        t.textSize = dp(9f)
        markerTags.clear()
        for (m in pr.markers) {
            val x = xOf(m.frame)
            if (x < labelW - dp(4f) || x > w + dp(4f)) continue
            p.color = Pal.withAlpha(Pal.BLUE, 0.35f)
            p.strokeWidth = dp(1f)
            c.drawLine(x, rh, x, height.toFloat(), p)
            p.color = Pal.BLUE
            path.reset()
            val my = rh - dp(5f)
            path.moveTo(x, my - dp(5f)); path.lineTo(x + dp(4f), my); path.lineTo(x, my + dp(5f)); path.lineTo(x - dp(4f), my); path.close()
            p.style = Paint.Style.FILL
            c.drawPath(path, p)
            // the name in an outlined tag with a ▾, like the track names: tap it to edit the marker
            val label = m.name + " ▾"
            val tl = x + dp(5f); val tw = t.measureText(label)
            val tag = markerTags.getOrPut(m) { RectF() }
            tag.set(tl, dp(1f), tl + tw + dp(8f), dp(13f))
            p.color = Pal.withAlpha(Pal.BLUE, if (m === dragMarker) 0.35f else 0.14f)
            c.drawRoundRect(tag, dp(3f), dp(3f), p)
            p.style = Paint.Style.STROKE
            p.strokeWidth = dp(1f)
            p.color = Pal.withAlpha(Pal.BLUE, 0.75f)
            c.drawRoundRect(tag, dp(3f), dp(3f), p)
            p.style = Paint.Style.FILL
            t.color = Pal.BLUE
            c.drawText(label, tl + dp(4f), dp(10.3f), t)
        }

        // Sound selection: a box in the track's colour with grab bars at the edges; while moving, a
        // second box shows where it will land
        val lhh = lh
        if (pasteReady && pasteLane >= 0) {
            p.style = Paint.Style.STROKE
            p.strokeWidth = dp(1.5f)
            p.color = Pal.withAlpha(Pal.TRACK[pasteLane], 0.9f)
            val py = rh + pasteLane * lhh
            c.drawRect(dp(1f), py + dp(1f), labelW - dp(1f), py + lhh - dp(1f), p)
            p.style = Paint.Style.FILL
        }
        if (selTrack >= 0) {
            val col = Pal.TRACK[selTrack]
            val y0 = rh + selTrack * lhh
            val xs = max(labelW, xOf(selStart)); val xe = min(w, xOf(selEnd))
            if (xe > labelW && xs < w) {
                p.style = Paint.Style.FILL
                p.color = Pal.withAlpha(col, if (dragLoc == 5 && selMoved) 0.12f else 0.28f)
                c.drawRect(xs, y0 + dp(1f), xe, y0 + lhh - dp(1f), p)
                p.style = Paint.Style.STROKE
                p.strokeWidth = dp(1.5f)
                p.color = col
                c.drawRect(xs, y0 + dp(1f), xe, y0 + lhh - dp(1f), p)
                p.style = Paint.Style.FILL
                for (x in floatArrayOf(xOf(selStart), xOf(selEnd))) if (x >= labelW && x <= w) {
                    c.drawRoundRect(x - dp(2.5f), y0 + lhh * 0.25f, x + dp(2.5f), y0 + lhh * 0.75f, dp(2f), dp(2f), p)
                }
            }
            if (dragLoc == 5 && selMoved) {
                val ty = rh + moveLane * lhh
                val gx0 = max(labelW, xOf(selStart + moveDF)); val gx1 = min(w, xOf(selEnd + moveDF))
                p.color = Pal.withAlpha(Pal.TRACK[moveLane], 0.35f)
                c.drawRect(gx0, ty + dp(1f), gx1, ty + lhh - dp(1f), p)
                p.style = Paint.Style.STROKE
                p.strokeWidth = dp(2f)
                p.color = Pal.TEXT
                c.drawRect(gx0, ty + dp(1f), gx1, ty + lhh - dp(1f), p)
                p.style = Paint.Style.FILL
            }
        }

        // Locator flags
        drawFlag(c, xi, regionColor, true)
        drawFlag(c, xo, regionColor, false)
        p.color = Pal.withAlpha(regionColor, 0.8f)
        if (xo > xi) c.drawRect(max(labelW, xi), rh - dp(3f), min(w, xo), rh, p)

        // Playhead
        val px = xOf(playhead)
        if (px >= labelW && px <= w) {
            p.color = if (recording) Pal.REC else Pal.TEXT
            p.strokeWidth = dp(1.5f)
            c.drawLine(px, 0f, px, height.toFloat(), p)
            path.reset()
            path.moveTo(px - dp(5f), 0f); path.lineTo(px + dp(5f), 0f); path.lineTo(px, dp(7f)); path.close()
            p.style = Paint.Style.FILL
            c.drawPath(path, p)
        }

        // Corner button over the lane buttons: show the whole song (|↔|)
        p.style = Paint.Style.FILL
        p.color = Pal.RULER
        c.drawRect(0f, 0f, labelW, rh, p)
        val icx = labelW / 2; val icy = rh / 2
        val hw = dp(8f)
        p.color = Pal.withAlpha(Pal.TEXT, 0.06f)
        c.drawRoundRect(icx - hw - dp(3f), icy - dp(8f), icx + hw + dp(3f), icy + dp(8f), dp(4f), dp(4f), p)
        p.style = Paint.Style.STROKE
        p.strokeWidth = dp(1.5f)
        p.strokeCap = Paint.Cap.ROUND
        p.color = Pal.DIM
        c.drawLine(icx - hw, icy - dp(5f), icx - hw, icy + dp(5f), p)
        c.drawLine(icx + hw, icy - dp(5f), icx + hw, icy + dp(5f), p)
        c.drawLine(icx - hw + dp(2.5f), icy, icx + hw - dp(2.5f), icy, p)
        c.drawLine(icx - hw + dp(2.5f), icy, icx - hw + dp(5.5f), icy - dp(3f), p)
        c.drawLine(icx - hw + dp(2.5f), icy, icx - hw + dp(5.5f), icy + dp(3f), p)
        c.drawLine(icx + hw - dp(2.5f), icy, icx + hw - dp(5.5f), icy - dp(3f), p)
        c.drawLine(icx + hw - dp(2.5f), icy, icx + hw - dp(5.5f), icy + dp(3f), p)
        p.strokeCap = Paint.Cap.BUTT
        p.style = Paint.Style.FILL
    }

    private fun drawFlag(c: Canvas, x: Float, color: Int, isIn: Boolean) {
        if (x < labelW - dp(10f) || x > width + dp(10f)) return
        path.reset()
        val top = dp(2f)
        val h = dp(12f)
        if (isIn) {
            path.moveTo(x, top); path.lineTo(x + dp(9f), top + h / 2); path.lineTo(x, top + h); path.close()
        } else {
            path.moveTo(x, top); path.lineTo(x - dp(9f), top + h / 2); path.lineTo(x, top + h); path.close()
        }
        p.style = Paint.Style.FILL
        p.color = color
        c.drawPath(path, p)
        p.strokeWidth = dp(1f)
        c.drawLine(x, top, x, rulerH, p)
    }

    @Suppress("unused")
    private fun seconds(frames: Long) = frames.toDouble() / AudioEngine.SR
}
