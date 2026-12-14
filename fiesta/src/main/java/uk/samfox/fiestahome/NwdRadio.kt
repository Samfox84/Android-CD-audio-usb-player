package uk.samfox.fiestahome

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Binder
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Parcel
import java.util.Locale

/**
 * Talks to the head unit's own radio (NWD's com.nwd.radio.service), the same way the original launcher's
 * radio widget does. No NWD code is copied: the wire format below was read from the unit's apps
 * (RadioFeature / RadioCallback AIDL), and we speak it with plain Binder calls.
 *
 * Only connected while Fiesta Home is on screen (start() in onResume, stop() in onPause), so nothing runs
 * in the background. Every call is wrapped in runCatching: if the radio service misbehaves, Fiesta Home
 * just shows "Radio" with no station.
 */
class NwdRadio(private val ctx: Context, private val onStation: (String) -> Unit) {

    private companion object {
        const val FEATURE = "com.nwd.radio.service.RadioFeature"
        const val CALLBACK = "com.nwd.radio.service.RadioCallback"
        // RadioFeature transaction codes (from the unit's AIDL stub)
        const val T_SET_FREQUENCY = 1
        const val T_GET_FREQUENCY = 2
        const val T_SEEK = 3
        const val T_REGISTER = 24
        const val T_UNREGISTER = 25
        const val T_PRESET = 26
        // RadioCallback: notifyCurrentFrequency(byte band, int freq, String ps, int preset)
        const val CB_FREQUENCY = 2
    }

    private val main = Handler(Looper.getMainLooper())
    private var service: IBinder? = null

    /** Our listener, in the shape the radio service expects (a RadioCallback binder). */
    private val callback = object : Binder() {
        override fun getInterfaceDescriptor() = CALLBACK
        override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
            if (code == INTERFACE_TRANSACTION) { reply?.writeString(CALLBACK); return true }
            runCatching {
                data.enforceInterface(CALLBACK)
                if (code == CB_FREQUENCY) {
                    val band = data.readByte().toInt()
                    val freq = data.readInt()
                    val ps = data.readString()
                    show(band, freq, ps)
                }
            }
            reply?.writeNoException()
            return true
        }
    }

    private val conn = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
            service = binder
            call(T_REGISTER) { it.writeStrongBinder(callback) }
            refresh()
        }
        override fun onServiceDisconnected(name: ComponentName?) { service = null }
    }

    fun start() {
        runCatching {
            ctx.bindService(Intent("com.nwd.radio.service.ACTION_RADIO_SERVICE")
                .setComponent(ComponentName("com.nwd.radio.service", "com.nwd.radio.service.RadioService")),
                conn, Context.BIND_AUTO_CREATE)
        }
    }

    fun stop() {
        if (service != null) call(T_UNREGISTER) { it.writeStrongBinder(callback) }
        runCatching { ctx.unbindService(conn) }
        service = null
    }

    /** Next / previous saved station (the same as the radio widget's ◀ ▶). */
    fun preset(next: Boolean) = call(T_PRESET) { it.writeInt(if (next) 1 else 0) }

    /**
     * Make the radio the sound source, without opening NWD's radio screen. This is the request NWD's own apps
     * send to their kernel (KernelUtils.requestChangeSourceDirect, source 4 = radio).
     */
    fun takeSound() {
        HomeWatcher.keepRadioScreenAway()
        runCatching {
            ctx.sendBroadcast(Intent("com.nwd.action.ACTION_REQUEST_CHANGE_SOURCE").putExtra("extra_source_id", 4.toByte()))
        }
    }

    /** Tune straight to an FM frequency, in MHz (e.g. 95.8). */
    fun tuneFm(mhz: Double) = call(T_SET_FREQUENCY) {
        it.writeInt(Math.round(mhz * 100).toInt()); it.writeByte(0); it.writeInt(0)
    }

    /** The FM frequency playing now, in MHz, or null. */
    var currentFm: Double? = null
        private set

    /** The station name the radio is showing (RDS), or null. */
    var currentName: String? = null
        private set

    /** Tune up / down to the next station it can hear. */
    fun seek(up: Boolean) = call(T_SEEK) { it.writeInt(if (up) 1 else 0) }

    private fun refresh() {
        val reply = Parcel.obtain()
        val data = Parcel.obtain()
        runCatching {
            val b = service ?: return@runCatching
            data.writeInterfaceToken(FEATURE)
            b.transact(T_GET_FREQUENCY, data, reply, 0)
            reply.readException()
            if (reply.readInt() != 0) {
                // Frequency parcel: byte band, String ps, int frequency
                val band = reply.readByte().toInt()
                val ps = reply.readString()
                val freq = reply.readInt()
                show(band, freq, ps)
            }
        }
        data.recycle(); reply.recycle()
    }

    private fun call(code: Int, args: (Parcel) -> Unit) {
        val data = Parcel.obtain()
        val reply = Parcel.obtain()
        runCatching {
            val b = service ?: return@runCatching
            data.writeInterfaceToken(FEATURE)
            args(data)
            b.transact(code, data, reply, 0)
            reply.readException()
        }
        data.recycle(); reply.recycle()
    }

    /** Bands 0-2 are FM (frequency in 10 kHz: 9850 = 98.50), 3-4 are AM (in kHz). */
    private fun show(band: Int, freq: Int, ps: String?) {
        if (freq <= 0 || freq == 56789) return
        currentFm = if (band in 0..2) freq / 100.0 else null
        currentName = ps?.trim()?.takeIf { it.isNotEmpty() }
        val f = if (band in 0..2) String.format(Locale.UK, "%.1f FM", freq / 100.0) else "$freq AM"
        val name = ps?.trim().orEmpty()
        val text = if (name.isNotEmpty()) "$name  ·  $f" else f
        main.post { onStation(text) }
    }
}
