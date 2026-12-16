package uk.samfox.fiestaprobe

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.Log

/**
 * Safety net for the reverse camera. The Toolkit runs all the time, separately from Fiesta Home.
 * When the car goes into reverse, it checks 2.5 s later that Fiesta Home's reverse screen is actually
 * showing. If it isn't (Fiesta Home crashed, or didn't start), it switches NWD's own reverse camera
 * app straight back on and opens it, so there is always a camera picture.
 */
object ReverseGuard {
    private const val TAG = "FiestaGuard"
    private const val NWD_BACKCAR = "com.nwd.backcar"
    private val main = Handler(Looper.getMainLooper())
    private var registered = false

    private fun reversing(c: Context) =
        runCatching { Settings.System.getInt(c.contentResolver, "mcu_backcar_state", 0) == 1 }.getOrDefault(false)

    private fun top(c: Context): String {
        @Suppress("DEPRECATION")
        val real = runCatching {
            (c.getSystemService(Context.ACTIVITY_SERVICE) as android.app.ActivityManager).getRunningTasks(1)
                .firstOrNull()?.topActivity?.className
        }.getOrNull().orEmpty()
        val nwd = runCatching { Settings.System.getString(c.contentResolver, "key_top_cls") }.getOrNull().orEmpty()
        return "$real|$nwd"
    }

    fun start(ctx: Context) {
        if (registered) return
        registered = true
        val c = ctx.applicationContext
        runCatching {
            c.registerReceiver(object : BroadcastReceiver() {
                override fun onReceive(x: Context, i: Intent) {
                    if (i.getByteExtra("extra_back_state", 0).toInt() != 1) return
                    main.postDelayed({ check(c) }, 2500)
                }
            }, IntentFilter("com.android.action.ACTION_BACKCAR_STATE_CHANGE"))
        }
    }

    private fun check(c: Context) {
        if (!reversing(c)) return
        val t = top(c)
        if (t.contains("ReverseActivity") || t.contains(NWD_BACKCAR)) return
        Log.w(TAG, "in reverse but no camera screen showing (top: $t) - switching NWD's reverse camera back on")
        Thread {
            runCatching {
                c.packageManager.setApplicationEnabledSetting(NWD_BACKCAR,
                    android.content.pm.PackageManager.COMPONENT_ENABLED_STATE_DEFAULT, 0)
            }.onFailure { Log.w(TAG, "couldn't re-enable $NWD_BACKCAR: $it") }
            runCatching {
                c.packageManager.getLaunchIntentForPackage(NWD_BACKCAR)
                    ?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)?.let { c.startActivity(it) }
            }
        }.start()
    }
}
