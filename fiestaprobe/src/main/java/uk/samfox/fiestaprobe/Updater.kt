package uk.samfox.fiestaprobe

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageInstaller
import android.os.Build
import org.json.JSONArray
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/**
 * Keeps the toolkit up to date from its GitHub releases, and installs the SYSTEM build when the unit's key
 * matches. Installs silently when the platform key gives us INSTALL_PACKAGES, otherwise Android asks once.
 */
object Updater {
    private const val API = "https://api.github.com/repos/Samfox84/Android-CD-audio-usb-player/releases?per_page=40"

    data class Rel(val build: Int, val plainUrl: String?, val systemUrl: String?)

    fun latest(): Rel? = runCatching {
        val c = URL(API).openConnection() as HttpURLConnection
        c.setRequestProperty("Accept", "application/vnd.github+json")
        c.connectTimeout = 10000; c.readTimeout = 20000
        val arr = JSONArray(c.inputStream.bufferedReader().readText())
        var best: Rel? = null
        for (i in 0 until arr.length()) {
            val r = arr.getJSONObject(i)
            val tag = r.optString("tag_name")
            if (!tag.startsWith("fiesta-toolkit-v")) continue
            val build = tag.substringAfterLast('.').toIntOrNull() ?: continue
            var plain: String? = null
            var sys: String? = null
            val assets = r.optJSONArray("assets") ?: JSONArray()
            for (j in 0 until assets.length()) {
                val a = assets.getJSONObject(j)
                val n = a.optString("name")
                if (n.contains("SYSTEM")) sys = a.optString("browser_download_url") else if (n.endsWith(".apk")) plain = a.optString("browser_download_url")
            }
            if (best == null || build > best.build) best = Rel(build, plain, sys)
        }
        best
    }.onFailure { Vlog.fail("update check: ${Vlog.why(it)} (needs internet)") }.getOrNull()

    /** Newest release whose tag starts with [prefix] (e.g. "fiesta-home-v"): its APK download link. */
    fun latestAsset(prefix: String): Pair<String, String>? = runCatching {
        val c = URL(API).openConnection() as HttpURLConnection
        c.setRequestProperty("Accept", "application/vnd.github+json")
        c.connectTimeout = 10000; c.readTimeout = 20000
        val arr = JSONArray(c.inputStream.bufferedReader().readText())
        var best: Pair<Int, Pair<String, String>>? = null
        for (i in 0 until arr.length()) {
            val r = arr.getJSONObject(i)
            val tag = r.optString("tag_name")
            if (!tag.startsWith(prefix)) continue
            val build = tag.substringAfterLast('.').toIntOrNull() ?: continue
            val assets = r.optJSONArray("assets") ?: continue
            for (j in 0 until assets.length()) {
                val a = assets.getJSONObject(j)
                if (a.optString("name").endsWith(".apk") && (best == null || build > best.first)) best = build to (tag to a.optString("browser_download_url"))
            }
        }
        best?.second
    }.onFailure { Vlog.fail("release check: ${Vlog.why(it)}") }.getOrNull()

    fun myBuild(ctx: Context): Int = runCatching {
        val pi = ctx.packageManager.getPackageInfo(ctx.packageName, 0)
        if (Build.VERSION.SDK_INT >= 28) pi.longVersionCode.toInt() else @Suppress("DEPRECATION") pi.versionCode
    }.getOrDefault(0)

    fun isSystemFlavor(ctx: Context) = ctx.packageName.endsWith(".sys")

    fun installed(ctx: Context, pkg: String) = runCatching { ctx.packageManager.getPackageInfo(pkg, 0); true }.getOrDefault(false)

    /** Downloads [url] and installs it. Returns after Android accepts or asks the user. */
    fun downloadAndInstall(ctx: Context, url: String, label: String) {
        Vlog.step("downloading $label")
        val f = File(ctx.cacheDir, "dl.apk")
        val c = URL(url).openConnection() as HttpURLConnection
        c.instanceFollowRedirects = true
        c.connectTimeout = 15000; c.readTimeout = 60000
        val total = c.contentLengthLong
        c.inputStream.use { inp -> f.outputStream().use { out ->
            val buf = ByteArray(128 * 1024); var done = 0L
            while (true) { val n = inp.read(buf); if (n < 0) break; out.write(buf, 0, n); done += n; Progress.set("Downloading $label", done, total) }
        } }
        Vlog.ok("downloaded ${human(f.length())}")
        install(ctx, f, label)
    }

    /** True if [pkg] is installed but signed with a different key from this Toolkit (so an update would be refused). */
    fun keyDiffers(ctx: Context, pkg: String): Boolean = runCatching {
        @Suppress("DEPRECATION")
        fun sig(p: String) = ctx.packageManager.getPackageInfo(p, android.content.pm.PackageManager.GET_SIGNATURES).signatures?.map { it.toCharsString() }?.toSet() ?: emptySet<String>()
        sig(pkg) != sig(ctx.packageName)
    }.getOrDefault(false)

    /** Removes an app completely, without asking (the Toolkit has the platform key). Waits until it's done. */
    fun uninstall(ctx: Context, pkg: String, label: String): Boolean {
        if (!installed(ctx, pkg)) { Vlog.info("$label isn't installed"); return true }
        Vlog.step("Remove $label ($pkg)")
        val done = java.util.concurrent.CountDownLatch(1)
        var ok = false
        val action = "uk.samfox.fiestaprobe.UNINSTALL.$pkg"
        val r = object : BroadcastReceiver() {
            override fun onReceive(c: Context, i: Intent) {
                val st = i.getIntExtra(PackageInstaller.EXTRA_STATUS, -999)
                if (st == PackageInstaller.STATUS_PENDING_USER_ACTION) {
                    Vlog.warn("$label: Android wants you to confirm - tap OK")
                    @Suppress("DEPRECATION")
                    (i.getParcelableExtra<Intent>(Intent.EXTRA_INTENT))?.let { c.startActivity(it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
                    return
                }
                ok = st == PackageInstaller.STATUS_SUCCESS
                if (!ok) Vlog.fail("$label couldn't be removed ($st): ${i.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)}")
                done.countDown()
            }
        }
        ctx.applicationContext.registerReceiver(r, IntentFilter(action))
        runCatching {
            ctx.packageManager.packageInstaller.uninstall(pkg, PendingIntent.getBroadcast(ctx, pkg.hashCode(),
                Intent(action).setPackage(ctx.packageName),
                PendingIntent.FLAG_UPDATE_CURRENT or (if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0)).intentSender)
        }.onFailure { Vlog.fail("remove $label: ${Vlog.why(it)}"); done.countDown() }
        done.await(60, java.util.concurrent.TimeUnit.SECONDS)
        runCatching { ctx.applicationContext.unregisterReceiver(r) }
        if (ok || !installed(ctx, pkg)) { Vlog.ok("$label removed"); return true }
        return false
    }

    /** Installs and waits until Android has finished (or 2 minutes pass). */
    fun installAndWait(ctx: Context, url: String, label: String, pkg: String): Boolean {
        val before = runCatching { ctx.packageManager.getPackageInfo(pkg, 0).lastUpdateTime }.getOrDefault(0L)
        downloadAndInstall(ctx, url, label)
        repeat(120) {
            val now = runCatching { ctx.packageManager.getPackageInfo(pkg, 0).lastUpdateTime }.getOrDefault(0L)
            if (now != 0L && now != before) return true
            Thread.sleep(1000)
        }
        return false
    }

    fun install(ctx: Context, apk: File, label: String) {
        val pi = ctx.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
        val id = pi.createSession(params)
        pi.openSession(id).use { s ->
            apk.inputStream().use { inp -> s.openWrite("base.apk", 0, apk.length()).use { out -> inp.copyTo(out); s.fsync(out) } }
            val action = "uk.samfox.fiestaprobe.INSTALL.$id"
            ctx.applicationContext.registerReceiver(object : BroadcastReceiver() {
                override fun onReceive(c: Context, i: Intent) {
                    when (val st = i.getIntExtra(PackageInstaller.EXTRA_STATUS, -999)) {
                        PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                            Vlog.warn("$label: Android wants you to confirm - tap Install")
                            @Suppress("DEPRECATION")
                            (i.getParcelableExtra<Intent>(Intent.EXTRA_INTENT))?.let { c.startActivity(it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
                        }
                        PackageInstaller.STATUS_SUCCESS -> { Vlog.ok("$label installed"); runCatching { c.unregisterReceiver(this) } }
                        else -> { Vlog.fail("$label install failed ($st): ${i.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)}" +
                            if (st == PackageInstaller.STATUS_FAILURE_INCOMPATIBLE || i.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)?.contains("SHARED_USER") == true)
                                " - the unit's system key doesn't match, so the SYSTEM build can't install" else ""); runCatching { c.unregisterReceiver(this) } }
                    }
                }
            }, IntentFilter(action))
            s.commit(PendingIntent.getBroadcast(ctx, id, Intent(action).setPackage(ctx.packageName),
                PendingIntent.FLAG_UPDATE_CURRENT or (if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0)).intentSender)
            Vlog.info("$label handed to Android's installer (${if (Priv.has(ctx, "android.permission.INSTALL_PACKAGES")) "silent" else "will ask"})")
        }
    }
}
