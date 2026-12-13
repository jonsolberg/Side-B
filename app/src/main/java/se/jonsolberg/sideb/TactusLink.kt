package se.jonsolberg.sideb

import android.content.Context
import android.content.pm.PackageManager
import android.os.Handler
import android.os.Looper
import com.garmin.android.connectiq.ConnectIQ
import com.garmin.android.connectiq.IQApp
import com.garmin.android.connectiq.IQDevice

/**
 * Sends the tempo (and play/stop) to Tactus, the vibrating metronome for Garmin watches,
 * directly over Bluetooth through Garmin Connect (Connect IQ Mobile SDK). Does nothing on
 * phones without Garmin Connect; Tactus only follows when "Follow the phone" is on there.
 *
 * Message: {t: "tempo", bpm: Int, sig: "4/4", play: Boolean, from: "Side B"}
 *
 * Licensed under the GNU General Public License v3 or later.
 */
object TactusLink {
    /** Tactus's application id (manifest.xml in jonsolberg/tactus). */
    private const val TACTUS_ID = "b9bc9f85-fafa-444c-a3c9-f2f361773a8b"
    private const val GARMIN_CONNECT = "com.garmin.android.apps.connectmobile"
    private const val FROM = "Side B"

    private val main = Handler(Looper.getMainLooper())
    private val app = IQApp(TACTUS_ID)
    private var ciq: ConnectIQ? = null
    private var ready = false
    private var last: String? = null
    private var pending: Map<String, Any>? = null

    fun init(ctx: Context) {
        if (ciq != null) return
        val c = ctx.applicationContext
        try {
            c.packageManager.getPackageInfo(GARMIN_CONNECT, 0)
        } catch (e: PackageManager.NameNotFoundException) {
            return
        }
        try {
            val i = ConnectIQ.getInstance(c, ConnectIQ.IQConnectType.WIRELESS)
            ciq = i
            i.initialize(c, false, object : ConnectIQ.ConnectIQListener {
                override fun onSdkReady() {
                    ready = true
                    pending?.let { deliver(it) }
                }
                override fun onInitializeError(status: ConnectIQ.IQSdkErrorStatus?) { ready = false }
                override fun onSdkShutDown() { ready = false }
            })
        } catch (t: Throwable) {
            ciq = null
        }
    }

    /** Sends only when something changed. [sig] like "4/4" or "6/8". */
    fun send(bpm: Float, sig: String, play: Boolean) {
        if (ciq == null) return
        val b = Math.round(bpm).coerceIn(30, 250)
        val key = "$b|$sig|$play"
        if (key == last) return
        last = key
        val msg = mapOf<String, Any>("t" to "tempo", "bpm" to b, "sig" to sig, "play" to play, "from" to FROM)
        if (ready) deliver(msg) else pending = msg
    }

    private fun deliver(msg: Map<String, Any>) {
        pending = null
        main.post {
            val i = ciq ?: return@post
            try {
                val devices: List<IQDevice> = i.connectedDevices ?: emptyList()
                for (d in devices) {
                    try {
                        i.sendMessage(d, app, HashMap(msg)) { _, _, _ -> }
                    } catch (t: Throwable) {
                        // Tactus not installed on that watch
                    }
                }
            } catch (t: Throwable) {
            }
        }
    }
}
