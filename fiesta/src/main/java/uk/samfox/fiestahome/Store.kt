package uk.samfox.fiestahome

import android.content.Context
import android.content.SharedPreferences
import android.os.UserManager
import java.io.File

/**
 * Where Fiesta Home keeps its settings and files: Android's "device protected" storage, which is readable
 * from the very first second of start-up (before Android finishes unlocking normal storage).
 *
 * Why: at start-up the unit is briefly in "direct boot". Only apps marked able to run then can be the home
 * screen, so Android picked NWD's launcher (the logs showed "Ignoring non-encryption-aware service ...
 * HomeWatcher" and the old launcher starting first). Fiesta Home is now marked direct-boot aware, so it is
 * the home screen from the start - and so it must keep its settings here.
 *
 * Settings saved by older versions (in normal storage) are moved over automatically the first time.
 */
object Store {
    private fun dp(c: Context): Context = c.applicationContext.createDeviceProtectedStorageContext()

    private fun unlocked(c: Context) = runCatching {
        (c.getSystemService(Context.USER_SERVICE) as UserManager).isUserUnlocked
    }.getOrDefault(true)

    fun prefs(c: Context, name: String): SharedPreferences {
        val d = dp(c)
        val p = d.getSharedPreferences(name, Context.MODE_PRIVATE)
        if (!p.getBoolean("_moved", false) && unlocked(c)) {
            runCatching { d.moveSharedPreferencesFrom(c.applicationContext, name) }
            d.getSharedPreferences(name, Context.MODE_PRIVATE).edit().putBoolean("_moved", true).apply()
            return d.getSharedPreferences(name, Context.MODE_PRIVATE)
        }
        return p
    }

    fun files(c: Context): File = dp(c).filesDir

    /** Copy a file saved by an older version (normal storage) across, once. */
    fun adopt(c: Context, old: File?, now: File) {
        if (now.exists() || old == null || !unlocked(c)) return
        runCatching { if (old.exists()) old.copyTo(now) }
    }
}
