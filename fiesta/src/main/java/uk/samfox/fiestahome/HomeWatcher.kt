package uk.samfox.fiestahome

import android.accessibilityservice.AccessibilityService
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.accessibility.AccessibilityEvent

/**
 * The home-button fix.
 *
 * This NWD unit's home buttons don't ask Android which home screen to use - they open the original
 * launcher (com.android.launcher) directly by name. So whenever that launcher comes to the front,
 * this watcher sends you straight back to Fiesta Home.
 *
 * The exception: when you tap Settings (the logo) in Fiesta Home, the launcher is allowed to stay until
 * you leave it for another app.
 *
 * It only reacts when the screen changes to a different app. Nothing polls, nothing runs on a timer.
 */
class HomeWatcher : AccessibilityService() {

    companion object {
        const val LAUNCHER = "com.android.launcher"

        /**
         * Fiesta Home's Settings button (and the launcher's own all-apps requests, which we pass back to it)
         * open the original launcher on purpose. For the next few seconds it's allowed to appear; once it has,
         * it stays allowed until you go to another app.
         */
        @Volatile private var allowUntil = 0L
        @Volatile private var inLauncher = false

        fun allowLauncher() { allowUntil = System.currentTimeMillis() + 4000; inLauncher = false }

        /** Fiesta Home is back on screen normally: the old launcher is no longer allowed. */
        fun backHome() { if (System.currentTimeMillis() > allowUntil) inLauncher = false }

        private val launcherAllowed get() = inLauncher || System.currentTimeMillis() < allowUntil

        /** Packages that pop up over other apps and shouldn't count as "you left". */
        private val IGNORE = setOf("android", "com.android.systemui", "com.google.android.inputmethod.latin")

        private const val PROP = "persist.nwd.launcher.default"

        /**
         * The real fix. This NWD firmware picks the home screen from the system property
         * persist.nwd.launcher.default (PackageManagerService.chooseBestActivity checks it before Android's own
         * default), and it's set to com.android.launcher. NWD's framework sets properties for any app that sends
         * com.nwd.action.ACTION_SET_SYSTEM_PROP (NwdSendKeyManager.SetPropReceiver), which is how their own
         * Factory settings does it. So we point it at Fiesta Home - and do it again on every start in case
         * Factory settings puts it back.
         */
        fun claimHome(ctx: Context) {
            val now = runCatching {
                Class.forName("android.os.SystemProperties").getMethod("get", String::class.java, String::class.java)
                    .invoke(null, PROP, "") as String
            }.getOrDefault("")
            if (now == ctx.packageName) return
            runCatching {
                ctx.sendBroadcast(Intent("com.nwd.action.ACTION_SET_SYSTEM_PROP")
                    .putExtra("extra_prop_name", PROP)
                    .putExtra("extra_prop_value", ctx.packageName))
            }
        }

        fun isOn(ctx: Context): Boolean {
            val list = Settings.Secure.getString(ctx.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES) ?: return false
            return list.split(':').any { it.startsWith(ctx.packageName + "/") }
        }
    }

    private val main = Handler(Looper.getMainLooper())

    /** The app on screen, as far as we've seen. null = nothing seen yet (just started). */
    private var lastPkg: String? = null

    /**
     * Start-up and wake-up. NWD's system re-opens the original launcher itself when the unit starts or wakes
     * (it "resumes the last source"), and nothing changes on screen afterwards, so there's no event to react
     * to. So 1 second after start-up / wake-up we check: if the original launcher (or nothing yet) is on screen,
     * go to Fiesta Home. If CarPlay or the radio came back instead, we leave it alone.
     */
    private val wake = object : BroadcastReceiver() {
        override fun onReceive(c: Context?, i: Intent?) { goHomeSoon() }
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        runCatching {
            registerReceiver(wake, IntentFilter().apply {
                addAction(Intent.ACTION_SCREEN_ON); addAction(Intent.ACTION_USER_PRESENT)
            })
        }
        goHomeSoon()
    }

    override fun onDestroy() {
        runCatching { unregisterReceiver(wake) }
        super.onDestroy()
    }

    private fun goHomeSoon() {
        main.postDelayed({
            val p = lastPkg
            if ((p == null || p == LAUNCHER) && !launcherAllowed) goHome()
        }, 1000)
    }

    private fun goHome() {
        runCatching {
            startActivity(Intent(this, HomeActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT))
        }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event?.eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) return
        val pkg = event.packageName?.toString() ?: return
        if (pkg in IGNORE) return
        lastPkg = pkg
        if (pkg != LAUNCHER) {
            // You've moved on to another app: the Settings exception is used up.
            if (pkg != packageName) inLauncher = false else backHome()
            return
        }
        if (launcherAllowed) { inLauncher = true; return }
        goHome()
    }

    override fun onInterrupt() {}
}
