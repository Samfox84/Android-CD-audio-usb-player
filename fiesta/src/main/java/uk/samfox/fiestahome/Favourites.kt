package uk.samfox.fiestahome

import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.widget.Toast

/**
 * Her favourite contacts on the home screen, and one-tap calling through CarPlay.
 *
 * Calling: CarPlay is brought to the front, then the unit's Bluetooth service is asked to dial the number
 * (broadcast com.nwd.bluetooth.hfp.operation, extra_hfp_operation = 1, extra_hfp_callnum = number - found
 * in the unit's own com.bt.bc03 Bluetooth app). The iPhone places the call; with the iPhone in CarPlay it
 * shows in CarPlay like any other call. If no call has started 12 s later, she's told to use CarPlay's
 * Phone instead (CarPlay is already on screen).
 *
 * Everything is logged under the tag FiestaCall so it can be checked from the car's logs.
 */
data class Fav(val name: String, val number: String)

object Favourites {
    private const val TAG = "FiestaCall"
    const val MAX = 6
    private val main = Handler(Looper.getMainLooper())

    fun load(c: Context): List<Fav> =
        Store.prefs(c, "home").getString("contacts", "").orEmpty().split(";").mapNotNull {
            val p = it.split("|"); if (p.size == 2 && p[1].isNotBlank()) Fav(p[0], p[1]) else null
        }

    fun save(c: Context, list: List<Fav>) {
        Store.prefs(c, "home").edit().putString("contacts",
            list.take(MAX).joinToString(";") { "${it.name.replace("|", " ").replace(";", " ")}|${it.number}" }).apply()
        Log.i(TAG, "favourites saved: ${list.size} (${list.joinToString { it.name }})")
    }

    /** Digits and a leading + only. */
    fun clean(n: String): String = n.trim().let { (if (it.startsWith("+")) "+" else "") + it.filter { ch -> ch.isDigit() } }

    /** For the logs: last 3 digits only. */
    private fun masked(n: String) = "…" + n.takeLast(3)

    @Volatile var pending: Fav? = null
    @Volatile var dialledAt = 0L

    /** Called by HomeWatcher when the unit reports a call starting. */
    fun callSeen(action: String?) {
        val p = pending ?: return
        Log.i(TAG, "call signal ($action) ${System.currentTimeMillis() - dialledAt} ms after dialling ${p.name} - call is going")
        pending = null
    }

    fun call(c: Context, f: Fav) {
        val app = c.applicationContext
        val number = clean(f.number)
        // Her phone not connected yet: don't open anything or dial - just say so. Nothing is queued,
        // so a call can never start by itself later.
        if (HomeWatcher.phoneConnected == false) {
            Log.i(TAG, "tap: ${f.name} ${masked(number)} - phone not connected, nothing dialled")
            runCatching { Toast.makeText(app, "Your phone isn't connected yet - try again in a moment", Toast.LENGTH_LONG).show() }
            return
        }
        Log.i(TAG, "tap: ${f.name} ${masked(number)} (phone link: ${HomeWatcher.phoneConnected ?: "not reported yet"}) - bringing CarPlay up, then dialling")
        HomeWatcher.carPlayAsked()
        runCatching {
            app.packageManager.getLaunchIntentForPackage(CarPlayBar.ZLINK)?.let {
                app.startActivity(it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT))
            } ?: Log.w(TAG, "ZLink (CarPlay) not found")
        }.onFailure { Log.w(TAG, "couldn't open CarPlay: $it") }
        main.postDelayed({
            pending = f; dialledAt = System.currentTimeMillis()
            runCatching {
                app.sendBroadcast(Intent("com.nwd.bluetooth.hfp.operation")
                    .putExtra("extra_hfp_operation", 1)
                    .putExtra("extra_hfp_callnum", number))
                Log.i(TAG, "dial request sent to the unit's Bluetooth service for ${f.name} ${masked(number)}")
            }.onFailure { Log.w(TAG, "dial request failed: $it") }
        }, 800)
        main.postDelayed({
            if (pending == f) {
                pending = null
                Log.w(TAG, "no call signal 12 s after dialling ${f.name} - told her to use CarPlay's Phone")
                runCatching { Toast.makeText(app, "Couldn't start the call - use Phone in CarPlay", Toast.LENGTH_LONG).show() }
            }
        }, 12_800)
    }
}
