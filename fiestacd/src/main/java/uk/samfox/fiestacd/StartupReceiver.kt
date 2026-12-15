package uk.samfox.fiestacd

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build

/** Fiesta: start the CD player in the background at power-on (and after an update), so it grabs the drive first. */
class StartupReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) {
        val s = Intent(c, CdPlayerService::class.java)
        runCatching { if (Build.VERSION.SDK_INT >= 26) c.startForegroundService(s) else c.startService(s) }
    }
}
