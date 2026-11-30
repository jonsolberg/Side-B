/*
 * Side B – an eight-track portastudio for Android
 * Copyright (C) 2026 Jon Solberg
 * Licensed under the GNU General Public License v3 or later. See the LICENSE file for details.
 */
package se.jonsolberg.sideb.io

import android.content.Context
import android.media.midi.MidiDevice
import android.media.midi.MidiDeviceInfo
import android.media.midi.MidiInputPort
import android.media.midi.MidiManager
import android.media.midi.MidiOutputPort
import android.media.midi.MidiReceiver
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Talks to every MIDI device Android knows about: listens for buttons (foot switches, pads, keys)
 * and sends clock and start/stop to anything that accepts MIDI.
 * Events are reported as keys like "cc:1:64", "note:10:36", "pc:1:5", "rt:start", "rt:stop".
 */
class MidiHub(ctx: Context) {
    private val mm = ctx.getSystemService(Context.MIDI_SERVICE) as? MidiManager
    private val main = Handler(Looper.getMainLooper())
    private val devices = HashMap<Int, MidiDevice>()
    private val outs = CopyOnWriteArrayList<MidiOutputPort>()
    private val ins = CopyOnWriteArrayList<MidiInputPort>()
    private val lastCc = HashMap<String, Long>()

    /** Called on the main thread for every button-like event. */
    @Volatile var listener: ((String) -> Unit)? = null
    @Volatile var deviceNames: List<String> = emptyList(); private set

    val canSend: Boolean get() = ins.isNotEmpty()

    private val callback = object : MidiManager.DeviceCallback() {
        override fun onDeviceAdded(device: MidiDeviceInfo) = open(device)
        override fun onDeviceRemoved(device: MidiDeviceInfo) = close(device.id)
    }

    private var started = false

    fun start() {
        val m = mm ?: return
        if (started) return
        started = true
        m.registerDeviceCallback(callback, main)
        @Suppress("DEPRECATION")
        val all = if (Build.VERSION.SDK_INT >= 33)
            m.getDevicesForTransport(MidiManager.TRANSPORT_MIDI_BYTE_STREAM).toList() else m.devices.toList()
        all.forEach { open(it) }
    }

    private fun open(info: MidiDeviceInfo) {
        val m = mm ?: return
        if (devices.containsKey(info.id)) return
        m.openDevice(info, { dev ->
            if (dev == null) return@openDevice
            devices[info.id] = dev
            for (p in info.ports) {
                try {
                    if (p.type == MidiDeviceInfo.PortInfo.TYPE_OUTPUT) {
                        dev.openOutputPort(p.portNumber)?.let { it.connect(receiver); outs.add(it) }
                    } else if (p.type == MidiDeviceInfo.PortInfo.TYPE_INPUT) {
                        dev.openInputPort(p.portNumber)?.let { ins.add(it) }
                    }
                } catch (_: Exception) { }
            }
            refreshNames()
        }, main)
    }

    private fun close(id: Int) {
        val dev = devices.remove(id) ?: return
        try { dev.close() } catch (_: Exception) { }
        // Ports belonging to the closed device stop working; drop the dead ones.
        outs.removeAll { p -> try { p.portNumber; false } catch (_: Exception) { true } }
        refreshNames()
    }

    private fun refreshNames() {
        deviceNames = devices.values.mapNotNull {
            it.info.properties.getString(MidiDeviceInfo.PROPERTY_NAME)
                ?: it.info.properties.getString(MidiDeviceInfo.PROPERTY_PRODUCT)
        }
    }

    fun stop() {
        if (!started) return
        started = false
        mm?.unregisterDeviceCallback(callback)
        outs.forEach { try { it.close() } catch (_: Exception) { } }
        ins.forEach { try { it.close() } catch (_: Exception) { } }
        outs.clear(); ins.clear()
        devices.values.forEach { try { it.close() } catch (_: Exception) { } }
        devices.clear()
        deviceNames = emptyList()
    }

    /** Sends raw MIDI bytes to every connected device, at [timestampNanos] (System.nanoTime base) or now. */
    fun send(bytes: ByteArray, count: Int = bytes.size, timestampNanos: Long = 0L) {
        for (p in ins) {
            try {
                if (timestampNanos > 0) p.send(bytes, 0, count, timestampNanos) else p.send(bytes, 0, count)
            } catch (_: Exception) {
                ins.remove(p)
            }
        }
    }

    private val receiver = object : MidiReceiver() {
        override fun onSend(msg: ByteArray, offset: Int, count: Int, timestamp: Long) {
            var i = offset
            val end = offset + count
            while (i < end) {
                val st = msg[i].toInt() and 0xFF
                when {
                    st == 0xFA -> { emit("rt:start"); i++ }
                    st == 0xFB -> { emit("rt:continue"); i++ }
                    st == 0xFC -> { emit("rt:stop"); i++ }
                    st >= 0xF8 -> i++ // other real-time bytes (clock, active sensing)
                    st >= 0xF0 -> { // system common / sysex: skip to the next status byte
                        i++
                        while (i < end && (msg[i].toInt() and 0x80) == 0) i++
                    }
                    st >= 0x80 -> {
                        val type = st and 0xF0
                        val ch = (st and 0x0F) + 1
                        val d1 = if (i + 1 < end) msg[i + 1].toInt() and 0x7F else 0
                        val d2 = if (i + 2 < end) msg[i + 2].toInt() and 0x7F else 0
                        when (type) {
                            0x90 -> { if (d2 > 0) emit("note:$ch:$d1"); i += 3 }
                            0xB0 -> { cc("cc:$ch:$d1"); i += 3 }
                            0xC0 -> { emit("pc:$ch:$d1"); i += 2 }
                            0xD0 -> i += 2
                            else -> i += 3
                        }
                    }
                    else -> i++
                }
            }
        }
    }

    /** Foot switches send 127 on press and often 0 on release: a second message within 350 ms is the release. */
    private fun cc(key: String) {
        val now = SystemClock.uptimeMillis()
        val last = synchronized(lastCc) { lastCc.put(key, now) } ?: 0L
        if (now - last > 350) emit(key)
    }

    private fun emit(key: String) { main.post { listener?.invoke(key) } }

    companion object {
        /** Human-readable form of an event key. */
        fun describe(key: String): String {
            val p = key.split(":")
            return when (p[0]) {
                "cc" -> "MIDI CC ${p[2]} (ch ${p[1]})"
                "note" -> "MIDI note ${p[2]} (ch ${p[1]})"
                "pc" -> "MIDI program ${p[2]} (ch ${p[1]})"
                "rt" -> "MIDI ${p[1]}"
                "key" -> android.view.KeyEvent.keyCodeToString(p[1].toInt()).removePrefix("KEYCODE_").replace('_', ' ')
                else -> key
            }
        }
    }
}
