package uk.samfox.fiestaprobe

import android.content.Context

/** Named actions shared by the buttons and the automatic first look. All run on this unit, started by a tap. */
object Actions {
    /** The power check, saved as selftest.txt: what this unit allows, in plain words. */
    fun selfTest(ctx: Context, sink: Sink) {
        Vlog.step("Self-test")
        val k = Keys.scan(ctx)
        Vlog.info("platform key: ${k.platformName} · matches this toolkit: ${if (k.matches) "YES" else "no"}")
        Vlog.info("root: ${Priv.suPath ?: "none"} · uid ${android.os.Process.myUid()} · system build installed: ${Updater.installed(ctx, "uk.samfox.fiestaprobe.sys")}")
        val perms = listOf("WRITE_SECURE_SETTINGS", "READ_LOGS", "DUMP", "CHANGE_COMPONENT_ENABLED_STATE", "FORCE_STOP_PACKAGES", "DELETE_PACKAGES", "INSTALL_PACKAGES", "MANAGE_USB")
            .joinToString("\n") { "  ${if (Priv.has(ctx, "android.permission.$it")) "YES" else "no "}  $it" }
        Vlog.info("granted:\n$perms")
        sink.putText("selftest.txt", Facts.summary(ctx) + "\n\nPermissions:\n$perms\n\n" + k.text)
        sink.putText("signing-keys.txt", k.text)
    }

    fun run(ctx: Context, what: String, sink: Sink?) {
        when (what) {
            "update" -> {
                val r = Updater.latest() ?: return
                val mine = Updater.myBuild(ctx)
                if (r.build > mine) {
                    val url = (if (Updater.isSystemFlavor(ctx)) r.systemUrl else r.plainUrl) ?: return Vlog.fail("newer build ${r.build} has no APK")
                    Updater.downloadAndInstall(ctx, url, "Fiesta Toolkit build ${r.build}")
                } else Vlog.ok("already the newest (build $mine)")
            }
            "install-system" -> Updater.latest()?.systemUrl?.let { Updater.downloadAndInstall(ctx, it, "Fiesta Toolkit SYSTEM") } ?: Vlog.fail("no SYSTEM build found on GitHub")
            else -> Vlog.fail("unknown action $what")
        }
    }
}
