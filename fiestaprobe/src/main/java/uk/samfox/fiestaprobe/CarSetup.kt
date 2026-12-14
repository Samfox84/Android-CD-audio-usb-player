package uk.samfox.fiestaprobe

import android.content.ComponentName
import android.content.Context
import android.content.Intent

/**
 * The Fiesta set-up, worked out from the first look (K2401, NWD firmware S212802, Android 10):
 * keep only what the car needs (CarPlay/ZLink, radio, CD via Fiesta Home, Bluetooth phone/music,
 * CAN box, reversing camera, settings) and switch off the rest. Everything here is reversible.
 */
object CarSetup {
    data class Item(val pkg: String, val why: String)

    /** Switched off by "Clean up". Re-enable any of them from Apps → Disabled. */
    val SWITCH_OFF = listOf(
        Item("com.nwd.appmall", "NWD app store - installs/updates apps from the internet"),
        Item("com.nwd.check.appver", "NWD app-version checker - looks for updates"),
        Item("com.nwd.install.ex.service", "NWD background installer - can (re)install apps"),
        Item("com.nwd.n.remote", "N-Remote - remote control/remote access of the unit"),
        Item("com.nwd.ivicarModelShop", "3D car-model shop - downloads models from the internet"),
        Item("com.nwd.guidebookskin", "Instructions/guide app"),
        Item("com.nwd.whole.machine", "factory test app"),
        Item("com.nwd.complete.test", "factory test app"),
        Item("com.nwd.android.video.ui", "video player (not wanted in the car)"),
        Item("com.nwd.android.music.ui", "vendor music player (Fiesta Home's CD player + CarPlay replace it)"),
        Item("com.android.soundrecorder", "sound recorder (can record the microphone)"),
        Item("com.android.chrome", "Chrome browser - ~75 MB of memory, talks to Google"),
        Item("com.android.vending", "Google Play Store - ~100 MB, auto-updates apps"),
        Item("com.google.android.youtube", "YouTube"),
        Item("com.google.android.apps.pdfviewer", "PDF viewer"),
        Item("com.google.android.apps.maps", "Google Maps (CarPlay has maps; offline backup to be added separately)"),
        Item("com.waze", "Waze (needs Google Play services; CarPlay has Waze)"),
        Item("com.google.android.gms", "Google Play services - the biggest memory user (~200 MB with its helpers), constant Google traffic"),
        Item("com.google.android.gsf", "Google services framework (goes with Play services)"),
    )

    /** Never touched: the car needs these. */
    val KEEP = listOf("com.zjinnova.zlink (CarPlay)", "com.nwd.radio + radio.service", "com.nwd.can.setting / can.help (CAN box)",
        "com.nwd.backcar (reversing camera)", "com.nwd.android.phone / bt.music / com.bt.bc03 (Bluetooth)", "com.nwd.kernel / setting.service (power, MCU)",
        "com.nwd.factory.setting", "com.nwd.audioset (EQ)", "com.nwd.auxin", "com.android.launcher (original launcher, reached from Fiesta Home's logo)",
        "Google Keyboard (typing WiFi passwords)", "uk.samfox.* (yours)")

    fun cleanUp(ctx: Context) {
        val installed = SWITCH_OFF.filter { Updater.installed(ctx, it.pkg) }
        Vlog.info("switching off ${installed.size} apps (reversible: Apps → Disabled → Enable)")
        installed.forEachIndexed { i, it ->
            Task.checkCancel()
            Progress.set("Switching off ${it.pkg}", i + 1L, installed.size.toLong())
            Vlog.info("${it.pkg}: ${it.why}")
            Priv.forceStop(ctx, it.pkg)
            Priv.setEnabled(ctx, it.pkg, false)
        }
        Vlog.ok("clean-up done")
    }

    fun undo(ctx: Context) = SWITCH_OFF.forEach { Priv.setEnabled(ctx, it.pkg, true) }

    /** Downloads the newest Fiesta Home from GitHub and installs it (silently - this unit lets the toolkit install). */
    fun installFiestaHome(ctx: Context) {
        val (tag, url) = Updater.latestAsset("fiesta-home-v") ?: return Vlog.fail("couldn't find Fiesta Home on GitHub (is the unit online?)")
        Updater.downloadAndInstall(ctx, url, "Fiesta Home ($tag)")
    }

    /**
     * Makes Fiesta Home the home screen. This NWD firmware chooses the home screen from the property
     * persist.nwd.launcher.default (checked before Android's own default), so we set that the way NWD's
     * Factory settings does: a com.nwd.action.ACTION_SET_SYSTEM_PROP broadcast to their framework.
     */
    fun setHome(ctx: Context) {
        Vlog.step("Make Fiesta Home the home screen")
        if (!Updater.installed(ctx, "uk.samfox.fiestahome")) return Vlog.fail("Fiesta Home isn't installed yet")
        Vlog.info("before: persist.nwd.launcher.default = ${Priv.prop("persist.nwd.launcher.default")}")
        ctx.sendBroadcast(Intent("com.nwd.action.ACTION_SET_SYSTEM_PROP")
            .putExtra("extra_prop_name", "persist.nwd.launcher.default")
            .putExtra("extra_prop_value", "uk.samfox.fiestahome"))
        Thread.sleep(1500)
        val after = Priv.prop("persist.nwd.launcher.default")
        if (after == "uk.samfox.fiestahome") Vlog.ok("home screen is now Fiesta Home (press Home to check)")
        else Vlog.fail("the unit didn't take it (still '$after')")
    }

    /** Puts the original NWD launcher back as the home screen. */
    fun restoreHome(ctx: Context) {
        Vlog.step("Put the original launcher back as home")
        ctx.sendBroadcast(Intent("com.nwd.action.ACTION_SET_SYSTEM_PROP")
            .putExtra("extra_prop_name", "persist.nwd.launcher.default")
            .putExtra("extra_prop_value", "com.android.launcher"))
        Thread.sleep(1500)
        Vlog.info("persist.nwd.launcher.default = ${Priv.prop("persist.nwd.launcher.default")}")
    }

    /**
     * Switches on Fiesta Home's home-button fix (an accessibility service). This unit's home buttons open the
     * original launcher by name, so the fix sends them back to Fiesta Home. Needs WRITE_SECURE_SETTINGS,
     * which this unit grants the toolkit.
     */
    fun enableHomeFix(ctx: Context) {
        Vlog.step("Switch on Fiesta Home's home-button fix")
        val svc = "uk.samfox.fiestahome/uk.samfox.fiestahome.HomeWatcher"
        if (!Updater.installed(ctx, "uk.samfox.fiestahome")) return Vlog.fail("Fiesta Home isn't installed yet")
        val r = runCatching {
            val cr = ctx.contentResolver
            val now = android.provider.Settings.Secure.getString(cr, android.provider.Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES).orEmpty()
            val list = now.split(':').filter { it.isNotBlank() && !it.startsWith("uk.samfox.fiestahome/") } + svc
            android.provider.Settings.Secure.putString(cr, android.provider.Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES, list.joinToString(":"))
            android.provider.Settings.Secure.putInt(cr, android.provider.Settings.Secure.ACCESSIBILITY_ENABLED, 1)
        }
        if (r.isSuccess) return Vlog.ok("home-button fix is on - press a home button: it should land on Fiesta Home")
        Vlog.fail("couldn't switch it on (${Vlog.why(r.exceptionOrNull()!!)}) - opening Accessibility: switch on 'Fiesta Home button fix'")
        ctx.startActivity(Intent(android.provider.Settings.ACTION_ACCESSIBILITY_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    fun openFactorySettings(ctx: Context) {
        val pm = ctx.packageManager
        val i = pm.getLaunchIntentForPackage("com.nwd.factory.setting")
            ?: pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).setPackage("com.nwd.factory.setting"), 0).firstOrNull()
                ?.let { Intent(Intent.ACTION_MAIN).setComponent(ComponentName(it.activityInfo.packageName, it.activityInfo.name)) }
        if (i == null) return Vlog.fail("couldn't find the Factory settings screen")
        Vlog.info("opening Factory settings: code 16176699 → 'Sleep power off' → 'Power off after sleeping for 2 hours'")
        ctx.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }
}
