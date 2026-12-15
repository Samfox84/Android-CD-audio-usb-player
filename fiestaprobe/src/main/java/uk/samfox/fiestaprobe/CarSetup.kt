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
        val pkg = "uk.samfox.fiestahome"
        // Old Fiesta Home builds were signed with a key that changed every build, so Android refuses to
        // update them. If the one on the unit is one of those, remove it first (one time only), then
        // install and put the home-screen settings straight back.
        val swap = Updater.installed(ctx, pkg) && Updater.keyDiffers(ctx, pkg)
        if (swap) {
            Vlog.info("the Fiesta Home on the unit has an old signing key - removing it first (one time only)")
            if (!Updater.uninstall(ctx, pkg, "old Fiesta Home")) return Vlog.fail("couldn't remove the old Fiesta Home - uninstall it in Settings → Apps, then tap Install again")
        }
        if (!Updater.installAndWait(ctx, url, "Fiesta Home ($tag)", pkg)) return Vlog.warn("install still going - when it finishes tap 'Make it the home screen'")
        if (swap) {
            Vlog.info("putting the home-screen settings back")
            setHome(ctx); enableHomeFix(ctx)
            if (ctx.getSharedPreferences("toolkit", Context.MODE_PRIVATE).getBoolean("bootAppAuto", false)) bootToFiestaHome(ctx, true)
        }
    }

    /** Removes the old MG CD app (made for the MG4). On the Fiesta it fought Fiesta CD for the CD drive. */
    fun removeOldMgCd(ctx: Context) {
        Priv.forceStop(ctx, "uk.samfox.mgcd")
        Updater.uninstall(ctx, "uk.samfox.mgcd", "old MG CD app")
    }

    /** The CD player: Fiesta CD, the Fiesta's own USB CD player (released as fiesta-cd-v…). */
    fun installCdPlayer(ctx: Context) {
        Vlog.step("Install the CD player")
        val (tag, url) = Updater.latestAsset("fiesta-cd-v") ?: return Vlog.fail("couldn't find the CD player on GitHub (is the unit online?)")
        Updater.downloadAndInstall(ctx, url, "CD player ($tag)")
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

    /**
     * Start-up app. NWD's kernel (SourceMgr) decides what to open at start-up / wake-up. In "power on start"
     * mode (Settings.System new_resume_source_mode = 3) it opens the app named in key_acc_on_app
     * ("package,class") instead of resuming the last screen - so Fiesta Home comes up first, not the old launcher.
     * Takes effect from the next start-up. Undo puts NWD's normal "resume what was on before" back.
     */
    fun bootToFiestaHome(ctx: Context, on: Boolean) {
        Vlog.step(if (on) "Start up on Fiesta Home" else "Start up as NWD normally does")
        val cr = ctx.contentResolver
        val r = runCatching {
            if (on) {
                android.provider.Settings.System.putString(cr, "key_acc_on_app", "uk.samfox.fiestahome,uk.samfox.fiestahome.HomeActivity")
                android.provider.Settings.System.putInt(cr, "new_resume_source_mode", 3)
            } else {
                android.provider.Settings.System.putInt(cr, "new_resume_source_mode", -1)
            }
        }
        if (r.isFailure) {
            Vlog.info("direct write refused (${Vlog.why(r.exceptionOrNull()!!)}), trying the settings command")
            if (on) {
                Priv.tryCmd("start-up app", "settings put system key_acc_on_app uk.samfox.fiestahome,uk.samfox.fiestahome.HomeActivity")
                Priv.tryCmd("start-up mode", "settings put system new_resume_source_mode 3")
            } else Priv.tryCmd("start-up mode", "settings put system new_resume_source_mode -1")
        }
        val mode = runCatching { android.provider.Settings.System.getString(cr, "new_resume_source_mode") }.getOrNull()
        val app = runCatching { android.provider.Settings.System.getString(cr, "key_acc_on_app") }.getOrNull()
        Vlog.info("now: new_resume_source_mode=$mode key_acc_on_app=$app")
        if (on && mode == "3") Vlog.ok("done - from the next start-up the unit opens Fiesta Home first")
        else if (!on && mode == "-1") Vlog.ok("done - back to NWD's normal start-up")
        else Vlog.fail("the unit didn't take it")
    }

    /** Restarts the head unit (frees a locked-up camera, finishes switching apps off). */
    fun restartUnit(ctx: Context) {
        Vlog.step("Restart the head unit")
        val r = runCatching { (ctx.getSystemService(Context.POWER_SERVICE) as android.os.PowerManager).reboot(null) }
        if (r.isSuccess) return
        Vlog.info("direct restart refused (${Vlog.why(r.exceptionOrNull()!!)}), trying the command")
        if (Priv.tryCmd("restart", "svc power reboot")) return
        if (Priv.tryCmd("restart", "reboot")) return
        Vlog.fail("the unit won't let the toolkit restart it - hold the unit's power button, or disconnect the battery for 10 s")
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
