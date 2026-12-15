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
 *
 * CarPlay comes first: ZLink switches on the unit's own WiFi hotspot for wireless CarPlay, and on this unit
 * that switches normal WiFi off. The 15 Dec drive log showed us switching WiFi back on, which killed the
 * hotspot, ZLink restarting it a minute later, and round again all drive. So: whenever the hotspot is on
 * (or ZLink started it in the last 2 minutes), we leave WiFi alone.
 *
 * Except the "home window": the unit's WiFi can't be on the home network and be the CarPlay hotspot at
 * once, and ZLink keeps the hotspot on almost all the time - so with CarPlay always winning, the car never
 * reached home WiFi and logs and auto-updates never arrived. So for the first 2 minutes after each start-up
 * home WiFi comes first: WiFi goes on, and if it joins a known network within 25 s it is kept for the rest
 * of the 2 minutes (logs upload, updates install), then handed to CarPlay. Away from home nothing joins,
 * so CarPlay gets the WiFi back after 25 s.
 */
object Wifi {
    private const val TAG = "FiestaWifi"
    private val main = Handler(Looper.getMainLooper())
    private var watching = false
    @Volatile private var hotspotAt = 0L
    @Volatile private var wakeAt = System.currentTimeMillis()
    @Volatile private var homeJoined = false
    private const val HOME_WINDOW = 120_000L
    private const val JOIN_TIME = 25_000L

    private fun onNetwork(c: Context): Boolean = runCatching {
        (c.getSystemService(Context.WIFI_SERVICE) as WifiManager).connectionInfo.networkId != -1
    }.getOrDefault(false)

    /** True in the first 2 minutes after start-up while home WiFi should come first (see above). */
    private fun homeWindow(c: Context): Boolean {
        val since = System.currentTimeMillis() - wakeAt
        if (since < HOME_WINDOW && onNetwork(c)) homeJoined = true
        return since < HOME_WINDOW && (since < JOIN_TIME || homeJoined)
    }

    /** True while the unit's WiFi hotspot (used by ZLink for wireless CarPlay) is on or starting. */
    private fun hotspotOn(c: Context): Boolean {
        val st = runCatching {
            val wm = c.getSystemService(Context.WIFI_SERVICE) as WifiManager
            wm.javaClass.getMethod("getWifiApState").invoke(wm) as Int
        }.getOrDefault(11)
        return st == 12 || st == 13 // ENABLING, ENABLED
    }

    private fun carPlayNeedsHotspot(c: Context): Boolean =
        hotspotOn(c) || System.currentTimeMillis() - hotspotAt < 120_000

    private fun awake(c: Context) = runCatching { (c.getSystemService(Context.POWER_SERVICE) as PowerManager).isInteractive }.getOrDefault(true)

    @Suppress("DEPRECATION")
    fun on(ctx: Context) {
        val c = ctx.applicationContext
        if (!awake(c)) return
        watch(c)
        if (carPlayNeedsHotspot(c) && !homeWindow(c)) { Log.i(TAG, "CarPlay hotspot is on - leaving WiFi alone so CarPlay keeps working"); return }
        if (carPlayNeedsHotspot(c)) Log.i(TAG, "start-up home window: home WiFi first for a moment (logs + updates), then CarPlay")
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
    }

    /** Puts WiFi back on if something switches it off while the unit is awake. */
    private fun watch(c: Context) {
        if (watching) return
        watching = true
        // first start-up after power-on: watch for home WiFi joining during the window too
        for (t in 5_000L..JOIN_TIME step 5_000L) main.postDelayed({ homeWindow(c) }, t)
        val rx = object : BroadcastReceiver() {
            override fun onReceive(x: Context, i: Intent) {
                when (i.action) {
                    Intent.ACTION_SCREEN_ON -> {
                        wakeAt = System.currentTimeMillis(); homeJoined = false
                        for (t in 5_000L..JOIN_TIME step 5_000L) main.postDelayed({ homeWindow(c) }, t) // notes when home WiFi joins
                        main.postDelayed({ on(c) }, 1500); main.postDelayed({ on(c) }, 6000)
                        main.postDelayed({ Log.i(TAG, if (onNetwork(c)) "home WiFi joined - keeping it until 2 min after start-up" else "no known WiFi in 25 s - away from home, CarPlay can have the WiFi") }, JOIN_TIME)
                        main.postDelayed({ Log.i(TAG, "home window over - CarPlay can have the WiFi") }, HOME_WINDOW)
                    }
                    "android.net.wifi.WIFI_AP_STATE_CHANGED" -> {
                        val st = i.getIntExtra("wifi_state", -1)
                        if (st == 12 || st == 13) { hotspotAt = System.currentTimeMillis(); Log.i(TAG, "CarPlay hotspot switched on ($st) - WiFi stays off while it's needed") }
                        else if (st == 11) {
                            Log.i(TAG, "CarPlay hotspot switched off - WiFi back on in 2 min if it's still off")
                            main.postDelayed({ on(c) }, 121_000)
                        }
                    }
                    WifiManager.WIFI_STATE_CHANGED_ACTION ->
                        if (i.getIntExtra(WifiManager.EXTRA_WIFI_STATE, -1) == WifiManager.WIFI_STATE_DISABLED && awake(c)) {
                            Log.i(TAG, "WiFi went off while awake - checking in 3 s (unless the CarPlay hotspot took over)")
                            main.postDelayed({ on(c) }, 3000)
                        }
                }
            }
        }
        runCatching {
            c.registerReceiver(rx, IntentFilter().apply {
                addAction(Intent.ACTION_SCREEN_ON); addAction(WifiManager.WIFI_STATE_CHANGED_ACTION)
                addAction("android.net.wifi.WIFI_AP_STATE_CHANGED")
            })
        }
    }
}
