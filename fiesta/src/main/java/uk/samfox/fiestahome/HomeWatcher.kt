package uk.samfox.fiestahome

import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.content.Intent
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

        /** Set by Fiesta Home's Settings button: let the original launcher stay this time. */
        @Volatile var allowLauncher = false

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

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event?.eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) return
        val pkg = event.packageName?.toString() ?: return
        if (pkg in IGNORE) return
        if (pkg != LAUNCHER) {
            // You've moved on to another app (or Fiesta Home): the Settings exception is used up.
            allowLauncher = false
            return
        }
        if (allowLauncher) return
        runCatching {
            startActivity(Intent(this, HomeActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT))
        }
    }

    override fun onInterrupt() {}
}
