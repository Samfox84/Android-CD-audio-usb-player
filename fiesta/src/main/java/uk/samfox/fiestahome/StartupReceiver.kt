package uk.samfox.fiestahome

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper

/**
 * Start-up: when the unit finishes starting, open Fiesta Home (after 1.5 s, and again at 5 s in case NWD
 * re-opened its old launcher on top). Android 10 lets apps with a running accessibility service (the
 * home-button fix) open screens from the background, which is what makes this allowed.
 */
class StartupReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent?) {
        val app = ctx.applicationContext
        val pending = goAsync()
        val h = Handler(Looper.getMainLooper())
        fun open() = runCatching {
            app.startActivity(Intent(app, HomeActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT))
        }
        h.postDelayed({ Wifi.on(app); open(); HomeWatcher.startup() }, 1500)
        h.postDelayed({ Wifi.on(app); HomeWatcher.startup(); runCatching { pending.finish() } }, 5000)
        // NWD sometimes switches WiFi off a little after start-up, so check once more later
        h.postDelayed({ Wifi.on(app) }, 15000)
    }
}
