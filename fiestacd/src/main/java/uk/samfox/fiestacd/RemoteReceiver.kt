package uk.samfox.fiestacd

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.util.Log

/**
 * Lets Fiesta Home's CD panel control the player: ⏮ ⏯ ⏭ ⏏ and "send me the state".
 * Only these harmless actions are accepted. The player's state goes back to Fiesta Home as a broadcast
 * (see CdPlayerService.sendState).
 */
class RemoteReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) {
        val action = when (i.getStringExtra("cmd")) {
            "toggle" -> CdPlayerService.ACTION_TOGGLE
            "next" -> CdPlayerService.ACTION_NEXT
            "prev" -> CdPlayerService.ACTION_PREV
            "eject" -> CdPlayerService.ACTION_EJECT
            "state" -> CdPlayerService.ACTION_RESCAN
            else -> return
        }
        Log.i("FiestaCd", "Fiesta Home panel: ${i.getStringExtra("cmd")}")
        runCatching {
            val s = Intent(c, CdPlayerService::class.java).setAction(action)
            if (Build.VERSION.SDK_INT >= 26) c.startForegroundService(s) else c.startService(s)
        }.onFailure { Log.w("FiestaCd", "panel command failed: $it") }
    }
}
