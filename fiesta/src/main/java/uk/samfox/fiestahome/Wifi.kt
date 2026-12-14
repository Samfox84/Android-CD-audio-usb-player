package uk.samfox.fiestahome

import android.content.Context
import android.net.wifi.WifiManager

/**
 * Keeps WiFi on. The unit switches WiFi off at every start-up, so Fiesta Home switches it back on at start-up
 * and whenever it opens. (Allowed because Fiesta Home targets Android 9, where apps may still turn WiFi on.)
 */
object Wifi {
    @Suppress("DEPRECATION")
    fun on(ctx: Context) {
        runCatching {
            val wm = ctx.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
            if (!wm.isWifiEnabled) wm.isWifiEnabled = true
        }
    }
}
