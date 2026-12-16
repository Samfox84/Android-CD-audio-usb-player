package uk.samfox.fiestahome

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.IBinder
import android.os.Parcel
import android.util.Log
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * The reversing camera's picture TYPE, which the unit's video chip (PR2000) must be told.
 *
 * Found in NWD's Factory settings app: a "HD backcar standard" setting that NWD hides from the menu.
 * Its default (when never set) is 1 = AHD 720P. An ordinary reversing camera sends CVBS (PAL in the UK),
 * so with the chip expecting AHD every picture size comes out as a black-and-white, misaligned mess.
 *
 * Changed the same way the Factory app does it: its service (action com.nwd.ACTION_FACTORY_SETTING_SERVICE,
 * interface com.nwd.factory.service.FactoryFeature) gets CMD_SET_HD_BACKCAR_STANDARD, then saveSetting
 * (which saves it and applies it to the chip with Hardware.setModeFmt). Also applied straight to the chip.
 */
object CameraStd {
    private const val TAG = "FiestaReverse"
    val names = arrayOf("AUTO", "AHD 720p 25Hz", "TVI 720p 25Hz", "CVBS NTSC", "CVBS PAL (UK)", "AHD 1080p 25Hz",
        "TVI 720p 30Hz", "AHD 720p 30Hz", "AHD 1080p 30Hz", "TVI 1080p 25Hz", "TVI 1080p 30Hz")
    private const val DESCRIPTOR = "com.nwd.factory.service.FactoryFeature"
    private const val SEND = 33
    private const val QUERY = 34
    private const val SAVE = 15
    private const val CMD = "CMD_SET_HD_BACKCAR_STANDARD"

    private fun <T> withFactory(ctx: Context, block: (IBinder) -> T): T? {
        val i = Intent("com.nwd.ACTION_FACTORY_SETTING_SERVICE")
        val ri = ctx.packageManager.queryIntentServices(i, 0).firstOrNull()
            ?: run { Log.w(TAG, "couldn't find NWD's factory settings service"); return null }
        i.component = ComponentName(ri.serviceInfo.packageName, ri.serviceInfo.name)
        var binder: IBinder? = null
        val ready = CountDownLatch(1)
        val conn = object : ServiceConnection {
            override fun onServiceConnected(n: ComponentName?, b: IBinder?) { binder = b; ready.countDown() }
            override fun onServiceDisconnected(n: ComponentName?) {}
        }
        if (!ctx.applicationContext.bindService(i, conn, Context.BIND_AUTO_CREATE)) { Log.w(TAG, "factory service refused to connect"); return null }
        try {
            ready.await(5, TimeUnit.SECONDS)
            val b = binder ?: run { Log.w(TAG, "factory service didn't answer"); return null }
            return block(b)
        } finally { runCatching { ctx.applicationContext.unbindService(conn) } }
    }

    private fun call(b: IBinder, code: Int, write: (Parcel) -> Unit): Parcel {
        val d = Parcel.obtain(); val r = Parcel.obtain()
        d.writeInterfaceToken(DESCRIPTOR); write(d)
        b.transact(code, d, r, 0); r.readException(); d.recycle()
        return r
    }

    /** Current setting (index into [names]), or -1 if it can't be read. */
    fun current(ctx: Context): Int = withFactory(ctx) { b ->
        call(b, QUERY) { it.writeString(CMD) }.let { r -> r.readString().also { r.recycle() } }?.trim()?.toIntOrNull() ?: -1
    } ?: -1

    fun set(ctx: Context, std: Int): Boolean {
        Log.i(TAG, "Camera type -> ${names.getOrElse(std) { "$std" }}")
        // Straight to the video chip first: quick and reliable (16 Dec log: this works from our apps)
        val direct = runCatching {
            Class.forName("android.os.Hardware").getMethod("setModeFmt", Int::class.javaPrimitiveType).invoke(null, std)
        }
        // Then save it in NWD's factory settings so it's kept after restarts. The factory service can throw
        // (16 Dec log: NullPointerException inside it on the second change, which crashed Fiesta Home), so
        // every failure here is caught - the picture change above has already happened anyway.
        val ok = runCatching {
            withFactory(ctx) { b ->
                call(b, SEND) { it.writeStringArray(arrayOf(CMD, std.toString())) }.recycle()
                call(b, SAVE) {}.recycle()
                true
            } == true
        }.getOrElse { Log.w(TAG, "factory settings didn't save it: $it"); false }
        if (ok) Log.i(TAG, "saved in the unit's factory settings (kept after restarts)") else Log.w(TAG, "not saved - it may reset after a restart")
        if (direct.isSuccess) Log.i(TAG, "applied to the camera input now") else Log.i(TAG, "direct apply: ${direct.exceptionOrNull()}")
        return ok || direct.isSuccess
    }
}
