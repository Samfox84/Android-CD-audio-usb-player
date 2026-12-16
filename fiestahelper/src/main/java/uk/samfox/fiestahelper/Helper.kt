package uk.samfox.fiestahelper

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.Log

/**
 * Keeps a few of NWD's own car settings the way Sam wants. Re-applied at start-up (twice, because NWD's
 * apps set things up during start-up too) and whenever the Toolkit asks.
 *  - Start-up opens Fiesta Home (NWD "resume source" mode 3 + the app to open)
 *  - The car-settings app's floating white button (CAN float menu) off
 *  - The parking-sensor car picture on the reverse screen off (this Fiesta has no parking sensors)
 */
object Helper {
    private const val TAG = "FiestaHelper"

    private val ints = listOf(
        "new_resume_source_mode" to 3,
        "car_config_can_float_menu_display" to 0,
        "car_config_can_float_menu_visible" to 0,
        "can_backcar_radar_switch" to 0,
    )
    private val strings = listOf(
        "key_acc_on_app" to "uk.samfox.fiestahome,uk.samfox.fiestahome.HomeActivity",
    )

    fun apply(c: Context) {
        val cr = c.contentResolver
        for ((k, v) in ints) runCatching {
            val now = Settings.System.getInt(cr, k, Int.MIN_VALUE)
            if (now != v) { Settings.System.putInt(cr, k, v); Log.i(TAG, "$k: $now -> $v") }
        }.onFailure { Log.w(TAG, "couldn't set $k: $it") }
        for ((k, v) in strings) runCatching {
            val now = Settings.System.getString(cr, k)
            if (now != v) { Settings.System.putString(cr, k, v); Log.i(TAG, "$k: $now -> $v") }
        }.onFailure { Log.w(TAG, "couldn't set $k: $it") }
    }

    fun applySoon(c: Context) {
        val app = c.applicationContext
        val h = Handler(Looper.getMainLooper())
        h.post { apply(app) }
        h.postDelayed({ apply(app) }, 8_000)
        h.postDelayed({ apply(app) }, 30_000)
    }
}

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) { Helper.applySoon(c) }
}

class ApplyReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) { Helper.apply(c) }
}
