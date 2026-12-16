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
 * so Fiesta Toolkit can send it to the server.
 */
class FiestaApp : Application() {

    companion object {
        private const val PREFS = "crash"
        private const val SAFE_WINDOW_MS = 120_000L

        fun crashFile(ctx: Context) = File(Store.files(ctx), "crash.txt")

        /** True when the app has crashed 3+ times in the last 2 minutes. */
        fun inSafeMode(ctx: Context): Boolean {
            val p = Store.prefs(ctx, PREFS)
            val now = System.currentTimeMillis()
            val recent = (p.getString("times", "") ?: "").split(',')
                .mapNotNull { it.toLongOrNull() }.filter { now - it < SAFE_WINDOW_MS }
            return recent.size >= 3
        }

        /** Gives Fiesta Home camera access itself (platform key), so reverse works even after a reinstall. */
        fun grantCamera(ctx: Context) {
            val perm = android.Manifest.permission.CAMERA
            if (ctx.checkSelfPermission(perm) == android.content.pm.PackageManager.PERMISSION_GRANTED) return
            val pm = ctx.packageManager
            runCatching {
                pm.javaClass.getMethod("grantRuntimePermission", String::class.java, String::class.java, android.os.UserHandle::class.java)
                    .invoke(pm, ctx.packageName, perm, android.os.Process.myUserHandle())
                android.util.Log.i("FiestaReverse", "camera access granted to Fiesta Home")
            }.onFailure { android.util.Log.w("FiestaReverse", "couldn't grant camera access: ${it.cause ?: it}") }
        }

        fun clearCrashes(ctx: Context) {
            Store.prefs(ctx, PREFS).edit().remove("times").commit()
            crashFile(ctx).delete()
        }
    }

    override fun onCreate() {
        super.onCreate()
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, e ->
            runCatching { record(thread, e) }
            // Fail-safe: an error in a background job (logos, WiFi, camera-type change...) is recorded but
            // does NOT close Fiesta Home - otherwise the home screen and the reverse camera go with it.
            // Only an error on the screen's own (main) thread is passed on, because the screen can't carry on.
            if (thread === android.os.Looper.getMainLooper().thread) previous?.uncaughtException(thread, e)
            else android.util.Log.e("FiestaSafe", "kept running after an error in ${thread.name}", e)
        }
        grantCamera(this)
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
        val p = Store.prefs(this, PREFS)
        val now = System.currentTimeMillis()
        val times = ((p.getString("times", "") ?: "").split(',').mapNotNull { it.toLongOrNull() }
            .filter { now - it < SAFE_WINDOW_MS } + now).joinToString(",")
        p.edit().putString("times", times).commit() // commit: the process is about to die
    }
}
