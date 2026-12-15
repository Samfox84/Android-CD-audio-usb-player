package uk.samfox.fiestahome

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.wifi.WifiManager
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings
import android.util.Log

/**
 * Keeps WiFi on while the unit is awake.
 *
 * Why it goes off: NWD's system service (NwdManagerService) switches on AIRPLANE MODE whenever the
 * car is switched off and the unit goes to sleep (to save the battery). Airplane mode turns WiFi off,
 * and on this unit it doesn't always come back on when the car starts.
 *
 * What we do: whenever the unit is awake (start-up, screen on, Fiesta Home opening) we switch airplane
 * mode off and WiFi on. While awake, if anything switches WiFi off, we put it back after 3 s.
 * We never fight airplane mode while the screen is off, so NWD's battery saving at switch-off still works.
 */
object Wifi {
    private const val TAG = "FiestaWifi"
    private val main = Handler(Looper.getMainLooper())
    private var watching = false

    private fun awake(c: Context) = runCatching { (c.getSystemService(Context.POWER_SERVICE) as PowerManager).isInteractive }.getOrDefault(true)

    @Suppress("DEPRECATION")
    fun on(ctx: Context) {
        val c = ctx.applicationContext
        if (!awake(c)) return
        // Airplane mode left on from switch-off: turn it off (Fiesta Home has the platform key for this)
        val airplane = runCatching { Settings.Global.getInt(c.contentResolver, Settings.Global.AIRPLANE_MODE_ON, 0) == 1 }.getOrDefault(false)
        if (airplane) {
            Log.i(TAG, "airplane mode was still on from switch-off - turning it off")
            val r = runCatching {
                val cm = c.getSystemService(Context.CONNECTIVITY_SERVICE)
                cm.javaClass.getMethod("setAirplaneMode", Boolean::class.javaPrimitiveType).invoke(cm, false)
            }
            if (r.isFailure) runCatching {
                Settings.Global.putInt(c.contentResolver, Settings.Global.AIRPLANE_MODE_ON, 0)
                c.sendBroadcast(Intent(Intent.ACTION_AIRPLANE_MODE_CHANGED).putExtra("state", false))
            }.onFailure { Log.w(TAG, "couldn't turn airplane mode off: $it") }
        }
        runCatching {
            val wm = c.getSystemService(Context.WIFI_SERVICE) as WifiManager
            if (!wm.isWifiEnabled) {
                val ok = wm.setWifiEnabled(true)
                Log.i(TAG, "WiFi was off - switching it on: ${if (ok) "accepted" else "REFUSED"}")
            }
        }.onFailure { Log.w(TAG, "couldn't switch WiFi on: $it") }
        watch(c)
    }

    /** Puts WiFi back on if something switches it off while the unit is awake. */
    private fun watch(c: Context) {
        if (watching) return
        watching = true
        val rx = object : BroadcastReceiver() {
            override fun onReceive(x: Context, i: Intent) {
                when (i.action) {
                    Intent.ACTION_SCREEN_ON -> { main.postDelayed({ on(c) }, 1500); main.postDelayed({ on(c) }, 6000) }
                    WifiManager.WIFI_STATE_CHANGED_ACTION ->
                        if (i.getIntExtra(WifiManager.EXTRA_WIFI_STATE, -1) == WifiManager.WIFI_STATE_DISABLED && awake(c)) {
                            Log.i(TAG, "something switched WiFi off while the unit is awake - putting it back in 3 s")
                            main.postDelayed({ on(c) }, 3000)
                        }
                }
            }
        }
        runCatching {
            c.registerReceiver(rx, IntentFilter().apply {
                addAction(Intent.ACTION_SCREEN_ON); addAction(WifiManager.WIFI_STATE_CHANGED_ACTION)
            })
        }
    }
}
