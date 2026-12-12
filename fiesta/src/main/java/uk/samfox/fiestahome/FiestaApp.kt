package uk.samfox.fiestahome

import android.app.Application
import android.content.Context
import android.os.Build
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Catches any crash, writes it to crash.txt (and a copy in Android/data/uk.samfox.fiestahome/files),
 * so Fiesta Home can show it on screen next time it opens. If it crashes 3 times within
 * 2 minutes, Fiesta Home starts in "safe mode" (no CD player, no floating button, no auto CarPlay)
 * so the unit is always usable.
 */
class FiestaApp : Application() {

    companion object {
        private const val PREFS = "crash"
        private const val SAFE_WINDOW_MS = 120_000L

        fun crashFile(ctx: Context) = File(ctx.filesDir, "crash.txt")

        /** True when the app has crashed 3+ times in the last 2 minutes. */
        fun inSafeMode(ctx: Context): Boolean {
            val p = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            val now = System.currentTimeMillis()
            val recent = (p.getString("times", "") ?: "").split(',')
                .mapNotNull { it.toLongOrNull() }.filter { now - it < SAFE_WINDOW_MS }
            return recent.size >= 3
        }

        fun clearCrashes(ctx: Context) {
            ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().remove("times").commit()
            crashFile(ctx).delete()
        }
    }

    override fun onCreate() {
        super.onCreate()
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, e ->
            runCatching { record(thread, e) }
            previous?.uncaughtException(thread, e)
        }
    }

    private fun record(thread: Thread, e: Throwable) {
        val sw = StringWriter()
        e.printStackTrace(PrintWriter(sw))
        val stamp = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.UK).format(Date())
        val version = runCatching { packageManager.getPackageInfo(packageName, 0).versionName }.getOrNull()
        val text = buildString {
            append("Fiesta Home $version crashed at $stamp\n")
            append("Android ${Build.VERSION.RELEASE} (SDK ${Build.VERSION.SDK_INT}) · ${Build.MODEL} · ${Build.HARDWARE}\n")
            append("Thread: ${thread.name}\n\n")
            append(sw.toString().take(6000))
        }
        crashFile(this).writeText(text)
        runCatching { getExternalFilesDir(null)?.let { File(it, "crash.txt").writeText(text) } }
        val p = getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val now = System.currentTimeMillis()
        val times = ((p.getString("times", "") ?: "").split(',').mapNotNull { it.toLongOrNull() }
            .filter { now - it < SAFE_WINDOW_MS } + now).joinToString(",")
        p.edit().putString("times", times).commit() // commit: the process is about to die
    }
}
