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
