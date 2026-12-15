package uk.samfox.fiestacd

import android.app.ActivityManager
import android.content.Context
import android.content.pm.PackageManager
import android.util.Log

/**
 * Fiesta: other apps that try to use the CD drive. The old MG CD app was still on the unit and
 * the logs show it opening the drive at the same time as this one, so the two fought over it.
 * Fiesta CD stops and switches off any of these whenever it starts or grabs the drive.
 * (The unit's own USB-storage driver is dealt with by holding the drive and re-grabbing it.)
 */
object Rivals {
    private const val TAG = "FiestaCd"
    private val apps = listOf("uk.samfox.mgcd")

    fun stop(c: Context) {
        val pm = c.packageManager
        for (p in apps) {
            val installed = runCatching { pm.getApplicationInfo(p, 0) }.getOrNull() ?: continue
            runCatching {
                val am = c.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
                am.javaClass.getMethod("forceStopPackage", String::class.java).invoke(am, p)
            }.onFailure { Log.w(TAG, "couldn't stop $p: ${it.cause ?: it}") }
            if (installed.enabled) runCatching {
                pm.setApplicationEnabledSetting(p, PackageManager.COMPONENT_ENABLED_STATE_DISABLED, 0)
                Log.i(TAG, "switched off $p so it can't take the CD drive")
            }.onFailure { Log.w(TAG, "couldn't switch off $p: $it") }
        }
    }
}
