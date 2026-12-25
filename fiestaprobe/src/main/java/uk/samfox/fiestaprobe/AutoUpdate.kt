package uk.samfox.fiestaprobe

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.os.Build
import android.provider.Settings
import android.util.Log
import org.json.JSONArray
import java.net.HttpURLConnection
import java.net.URL

/**
 * Keeps Fiesta Home, Fiesta CD and the Toolkit itself on the newest GitHub release, with nobody touching
 * anything. Checked whenever the car is on the home WiFi (the log shipper calls [maybe] when the server
 * answers), at most every 5 minutes.
 *
 * Only installs Sam's own releases from github.com/Samfox84/Android-CD-audio-usb-player - the same files
 * the Install buttons use. It never runs anything from the server.
 *
 * Careful moments:
 *  - never while the car is in reverse (the camera screen must not disappear)
 *  - Fiesta CD waits while music is playing, so a CD isn't cut off mid-song
 *  - whatever app was on screen is opened again straight after its update
 */
object AutoUpdate {
    private const val TAG = "FiestaUpdate"
    private const val API = "https://api.github.com/repos/Samfox84/Android-CD-audio-usb-player/releases?per_page=50"
    private const val EVERY = 5 * 60_000L
    @Volatile private var lastCheck = 0L
    @Volatile private var busy = false

    private data class App(val prefix: String, val pkg: String, val label: String, val installIfMissing: Boolean = false)
    private val apps = listOf(
        App("fiesta-home-v", "uk.samfox.fiestahome", "Fiesta Home"),
        App("fiesta-cd-v", "uk.samfox.fiestacd", "Fiesta CD"),
        // Invisible helper that keeps NWD's car settings (start-up app, floating button, sensor picture)
        App("fiesta-helper-v", "uk.samfox.fiestahelper", "Fiesta Helper", installIfMissing = true),
        // "Ford Navigation" on the home screen: Organic Maps (open source, offline). The F-Droid build is
        // copied into Sam's own releases by the "Ford Navigation" workflow, so this still only installs
        // from Sam's repo.
        App("ford-navigation-v", "app.organicmaps", "Ford Navigation", installIfMissing = true),
    )

    /** The "Update everything now" button: check and install straight away, even if music is playing. */
    fun now(ctx: Context) {
        if (busy) { Vlog.info("an update check is already running"); return }
        busy = true
        lastCheck = System.currentTimeMillis()
        try {
            Vlog.step("Update everything")
            val r = runCatching { check(ctx.applicationContext, manual = true) }
            r.exceptionOrNull()?.let { Vlog.fail("update: ${Vlog.why(it)} (is the unit on WiFi?)") }
        } finally { busy = false }
    }

    /** The car has just reached the home WiFi (after start-up or coming home): check straight away. */
    fun onReachedWifi(ctx: Context) { lastCheck = 0L; maybe(ctx) }

    /** Called often; only really checks every few minutes (or straight away the first time). */
    fun maybe(ctx: Context) {
        val now = System.currentTimeMillis()
        if (busy || now - lastCheck < EVERY) return
        if (!ctx.getSharedPreferences("toolkit", Context.MODE_PRIVATE).getBoolean("autoUpdate", true)) return
        lastCheck = now
        busy = true
        Thread { try { check(ctx.applicationContext) } catch (e: Throwable) { Log.w(TAG, "update check failed: $e") } finally { busy = false } }.start()
    }

    private fun build(ctx: Context, pkg: String): Int = runCatching {
        val pi = ctx.packageManager.getPackageInfo(pkg, 0)
        if (Build.VERSION.SDK_INT >= 28) pi.longVersionCode.toInt() else @Suppress("DEPRECATION") pi.versionCode
    }.getOrDefault(-1)

    private fun reversing(ctx: Context) =
        runCatching { Settings.System.getInt(ctx.contentResolver, "mcu_backcar_state", 0) == 1 }.getOrDefault(false)

    private fun musicPlaying(ctx: Context) =
        runCatching { (ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager).isMusicActive }.getOrDefault(false)

    /** NWD records the screen on top here (e.g. "uk.samfox.fiestacd.PlayerActivity"). */
    private fun topClass(ctx: Context): String =
        runCatching { Settings.System.getString(ctx.contentResolver, "key_top_cls") }.getOrNull().orEmpty()

    /** Newest build number + download link for each tag prefix, from one GitHub request. */
    private fun releases(): Map<String, Pair<Int, String>> {
        val c = URL(API).openConnection() as HttpURLConnection
        c.setRequestProperty("Accept", "application/vnd.github+json")
        c.connectTimeout = 10000; c.readTimeout = 20000
        val arr = JSONArray(c.inputStream.bufferedReader().readText())
        val out = HashMap<String, Pair<Int, String>>()
        val prefixes = apps.map { it.prefix } + "fiesta-toolkit-v"
        for (i in 0 until arr.length()) {
            val r = arr.getJSONObject(i)
            val tag = r.optString("tag_name")
            val prefix = prefixes.firstOrNull { tag.startsWith(it) } ?: continue
            val n = tag.substringAfterLast('.').toIntOrNull() ?: continue
            if ((out[prefix]?.first ?: -1) >= n) continue
            val assets = r.optJSONArray("assets") ?: continue
            // The Toolkit release has two APKs; pick the one matching the Toolkit that's installed
            var url: String? = null
            for (j in 0 until assets.length()) {
                val a = assets.getJSONObject(j); val name = a.optString("name")
                if (!name.endsWith(".apk")) continue
                if (prefix == "fiesta-toolkit-v" && name.contains("SYSTEM") != Updater.isSystemFlavor(appCtx ?: continue)) continue
                url = a.optString("browser_download_url")
            }
            if (url != null) out[prefix] = n to url
        }
        return out
    }

    @Volatile private var appCtx: Context? = null

    private fun reopen(ctx: Context, top: String, pkg: String) {
        if (!top.startsWith("$pkg.")) return
        Thread.sleep(1500)
        runCatching {
            val i = if (pkg == "uk.samfox.fiestahome") Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
                    else Intent().setComponent(ComponentName(pkg, top))
            ctx.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            Log.i(TAG, "reopened $top")
        }.onFailure { Log.w(TAG, "couldn't reopen $top: $it") }
    }

    /** One app only, from its button (e.g. Ford Navigation): install or update it, then open it. */
    fun getOne(ctx: Context, prefix: String) {
        val a = apps.firstOrNull { it.prefix == prefix } ?: return
        val (n, url) = releases()[a.prefix] ?: run { Vlog.fail("couldn't find ${a.label} online (is the unit on WiFi?)"); return }
        val have = build(ctx, a.pkg)
        if (have >= n) Vlog.ok("${a.label} is already installed and up to date")
        else { Vlog.step("installing ${a.label} (build $n)"); Updater.installAndWait(ctx, url, a.label, a.pkg) }
        ctx.packageManager.getLaunchIntentForPackage(a.pkg)?.let { runCatching { ctx.startActivity(it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } }
    }

    private fun say(manual: Boolean, msg: String) { Log.i(TAG, msg); if (manual) Vlog.info(msg) }

    private fun check(ctx: Context, manual: Boolean = false) {
        appCtx = ctx
        if (reversing(ctx)) { Log.i(TAG, "in reverse - updates wait"); lastCheck = 0; return }
        val rel = releases()
        for (a in apps) {
            val (n, url) = rel[a.prefix] ?: continue
            val have = build(ctx, a.pkg)
            if (have >= 0 && n <= have) { say(manual, "${a.label} is up to date (build $have)"); continue }
            if (have < 0 && !manual && !a.installIfMissing) continue // not installed: only the button installs it
            if (reversing(ctx)) { Log.i(TAG, "in reverse - updates wait"); lastCheck = 0; return }
            if (!manual && a.pkg == "uk.samfox.fiestacd" && musicPlaying(ctx)) { Log.i(TAG, "${a.label} update waiting - music is playing"); lastCheck = System.currentTimeMillis() - EVERY + 120_000; continue }
            val top = topClass(ctx)
            say(manual, "updating ${a.label}: build $have -> $n")
            if (a.pkg == "uk.samfox.fiestahome") CarSetup.installFiestaHome(ctx) // handles the one-time signing-key swap
            else Updater.installAndWait(ctx, url, "${a.label} (auto-update)", a.pkg)
            Log.i(TAG, "${a.label} now build ${build(ctx, a.pkg)}")
            reopen(ctx, top, a.pkg)
        }
        pokeHelper(ctx)
        // The Toolkit itself last: installing it ends this process; it starts again from MY_PACKAGE_REPLACED
        val (tn, turl) = rel["fiesta-toolkit-v"] ?: return
        if (tn <= Updater.myBuild(ctx)) { say(manual, "Toolkit is up to date (build ${Updater.myBuild(ctx)})"); return }
        if (!reversing(ctx)) {
            val top = topClass(ctx)
            ctx.getSharedPreferences("toolkit", Context.MODE_PRIVATE).edit()
                .putString("reopenAfterUpdate", if (top.startsWith("${ctx.packageName}.")) top else "").commit()
            say(manual, "updating the Toolkit: build ${Updater.myBuild(ctx)} -> $tn (it closes and reopens itself)")
            Updater.downloadAndInstall(ctx, turl, "Toolkit (auto-update)")
        }
    }

    /** Asks Fiesta Helper to re-apply the car settings now. */
    fun pokeHelper(ctx: Context) = runCatching {
        // FLAG_INCLUDE_STOPPED_PACKAGES: the helper has no screen, so Android keeps it in "never opened"
        // (stopped) state after install and wouldn't deliver anything to it - this wakes it.
        ctx.sendBroadcast(Intent("uk.samfox.fiestahelper.APPLY").setPackage("uk.samfox.fiestahelper")
            .addFlags(Intent.FLAG_INCLUDE_STOPPED_PACKAGES))
    }

    /** After the Toolkit has updated itself: open it again if it was on screen. */
    fun afterSelfUpdate(ctx: Context) {
        val p = ctx.getSharedPreferences("toolkit", Context.MODE_PRIVATE)
        val top = p.getString("reopenAfterUpdate", "").orEmpty()
        p.edit().remove("reopenAfterUpdate").apply()
        if (top.isNotEmpty()) runCatching {
            ctx.startActivity(Intent().setComponent(ComponentName(ctx.packageName, top)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
    }
}
