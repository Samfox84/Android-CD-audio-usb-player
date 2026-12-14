package uk.samfox.fiestaprobe

import android.content.Context
import java.net.HttpURLConnection
import java.net.URL

/**
 * Suggested next steps from the server, always approved on the head unit's screen.
 *
 * While the toolkit is open it looks in the server's ~/fiesta-dump/jobs/ folder every 30 seconds.
 * A new .txt file there is shown on screen IN FULL, with Run and Cancel. Nothing runs until you tap Run.
 * Results and the log go back to ~/fiesta-dump/jobs-out/<job name>/.
 *
 * Steps (one per line, # for comments):
 *   report | keys | apks [pkg ...] | system | partitions | crash | log | adbwifi | usbdevice | usbhost
 *   disable PKG | enable PKG | stop PKG | uninstall PKG | restore PKG | block PKG | unblock PKG
 *   update | install-system | homefix | cd spindown|spinup|eject
 *   sh: COMMAND   (runs as this app; output saved)
 */
object Jobs {
    data class Job(val name: String, val steps: List<String>)

    private fun get(url: String): String? = runCatching {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 4000; c.readTimeout = 10000
        if (c.responseCode != 200) null else c.inputStream.bufferedReader().readText()
    }.getOrNull()

    /** Returns the next job not yet seen (approved or cancelled), or null. */
    fun next(ctx: Context, base: String): Job? {
        val listing = get("http://$base/jobs/") ?: return null
        val seen = ctx.getSharedPreferences("toolkit", Context.MODE_PRIVATE).getStringSet("jobsSeen", emptySet()) ?: emptySet()
        val name = listing.lines().map { it.substringBefore('\t') }.filter { it.endsWith(".txt") }.sorted().firstOrNull { it !in seen } ?: return null
        val text = get("http://$base/jobs/$name") ?: return null
        return Job(name, text.lines().map { it.trim() }.filter { it.isNotEmpty() && !it.startsWith("#") })
    }

    fun markSeen(ctx: Context, name: String) {
        val p = ctx.getSharedPreferences("toolkit", Context.MODE_PRIVATE)
        p.edit().putStringSet("jobsSeen", (p.getStringSet("jobsSeen", emptySet()) ?: emptySet()) + name).apply()
    }

    /** Runs an approved job, one step at a time, each shown in the log. */
    fun run(ctx: Context, base: String, job: Job) {
        val sink = ServerSink(base, "jobs-out/${job.name.removeSuffix(".txt")}")
        val logStart = Vlog.all().length
        job.steps.forEachIndexed { i, l ->
            Task.checkCancel()
            Progress.set("Step ${i + 1}/${job.steps.size}: $l", i.toLong(), job.steps.size.toLong())
            Vlog.step("step ${i + 1}: $l")
            runCatching { step(ctx, l, sink) }.onFailure { if (it is InterruptedException) throw it; Vlog.fail("$l: ${Vlog.why(it)}") }
        }
        val all = Vlog.all()
        sink.putText("log.txt", all.substring(logStart.coerceAtMost(all.length)))
    }

    private fun step(ctx: Context, line: String, sink: Sink) {
        val parts = line.split(Regex("\\s+"))
        val arg = parts.drop(1)
        if (line.startsWith("sh:")) {
            val r = Priv.sh(line.removePrefix("sh:").trim(), 300)
            Vlog.info("exit ${r.code}: ${r.out.trim().take(300)}")
            sink.putText("sh-${System.currentTimeMillis()}.txt", "$ ${line.removePrefix("sh:").trim()}\n${r.out}")
            return
        }
        when (parts[0].lowercase()) {
            "report" -> Facts.fullReport(ctx, sink)
            "keys" -> sink.putText("signing-keys.txt", Keys.scan(ctx).text)
            "apks" -> Copier.apks(ctx, sink, arg.ifEmpty { null })
            "system" -> Copier.systemFiles(sink)
            "partitions" -> Copier.partitions(sink)
            "crash" -> sink.putText("fiesta-home-crash.txt", Facts.fiestaHomeCrash())
            "log" -> sink.putText("toolkit-log.txt", Vlog.all())
            "adbwifi" -> Adb.wifiOn(ctx)
            "usbdevice" -> Adb.usbDeviceMode(ctx)
            "usbhost" -> Adb.usbHostMode()
            "disable" -> arg.forEach { Priv.setEnabled(ctx, it, false) }
            "enable" -> arg.forEach { Priv.setEnabled(ctx, it, true) }
            "stop" -> arg.forEach { Priv.forceStop(ctx, it) }
            "uninstall" -> arg.forEach { Priv.uninstall(ctx, it) }
            "restore" -> arg.forEach { Priv.reinstall(it) }
            "block" -> { arg.forEach { FirewallVpn.setBlocked(ctx, it, true) }; if (FirewallVpn.active) FirewallVpn.start(ctx) }
            "unblock" -> { arg.forEach { FirewallVpn.setBlocked(ctx, it, false) }; if (FirewallVpn.active) FirewallVpn.start(ctx) }
            "homefix" -> CarSetup.enableHomeFix(ctx)
            "sethome" -> CarSetup.setHome(ctx)
            "installcd" -> CarSetup.installCdPlayer(ctx)
            "restorehome" -> CarSetup.restoreHome(ctx)
            "bootapp" -> CarSetup.bootToFiestaHome(ctx, arg.firstOrNull() != "off")
            "update" -> Actions.run(ctx, "update", sink)
            "install-system" -> Actions.run(ctx, "install-system", sink)
            "cd" -> { val w = when (arg.firstOrNull()) { "spinup" -> 1; "eject" -> 2; else -> 0 }; Cd.drives(ctx).forEach { Cd.startStop(ctx, it, w) } }
            else -> Vlog.fail("unknown step '$line'")
        }
    }
}
