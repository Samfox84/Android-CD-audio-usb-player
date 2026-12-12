package uk.samfox.fiestaprobe

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.hardware.usb.UsbManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.StatFs
import android.provider.Settings
import android.util.DisplayMetrics
import android.view.WindowManager
import java.io.File
import java.net.NetworkInterface

/** Collects facts about the head unit. Each item says where it came from and what failed. */
object Facts {

    data class App(
        val pkg: String, val label: String, val version: String, val system: Boolean, val enabled: Boolean,
        val uid: Int, val apk: String, val size: Long, val internet: Boolean, val home: Boolean, val launcher: Boolean,
        val bloat: Bloat.Hit?,
    )

    fun apps(ctx: Context): List<App> {
        val pm = ctx.packageManager
        val homes = pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME), 0).map { it.activityInfo.packageName }.toSet()
        val launchers = pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0).map { it.activityInfo.packageName }.toSet()
        @Suppress("DEPRECATION")
        val list: List<PackageInfo> = pm.getInstalledPackages(PackageManager.GET_PERMISSIONS or PackageManager.MATCH_DISABLED_COMPONENTS or PackageManager.MATCH_UNINSTALLED_PACKAGES)
        return list.mapNotNull { pi ->
            val ai = pi.applicationInfo ?: return@mapNotNull null
            val label = runCatching { pm.getApplicationLabel(ai).toString() }.getOrDefault(pi.packageName)
            val apk = ai.sourceDir ?: ""
            App(pi.packageName, label, "${pi.versionName} (${if (Build.VERSION.SDK_INT >= 28) pi.longVersionCode else @Suppress("DEPRECATION") pi.versionCode.toLong()})",
                ai.flags and ApplicationInfo.FLAG_SYSTEM != 0, ai.enabled, ai.uid, apk, runCatching { File(apk).length() }.getOrDefault(0),
                pi.requestedPermissions?.contains("android.permission.INTERNET") == true, pi.packageName in homes, pi.packageName in launchers,
                Bloat.check(pi.packageName, label))
        }.sortedWith(compareBy({ it.bloat == null }, { !it.system }, { it.label.lowercase() }))
    }

    fun ip(): String = runCatching {
        NetworkInterface.getNetworkInterfaces().toList().flatMap { n -> n.inetAddresses.toList().map { n.name to it } }
            .filter { !it.second.isLoopbackAddress && it.second.hostAddress?.contains(':') == false }
            .joinToString { "${it.second.hostAddress} (${it.first})" }
    }.getOrDefault("?")

    /** The one-screen summary. */
    fun summary(ctx: Context): String {
        val dm = DisplayMetrics().also { @Suppress("DEPRECATION") (ctx.getSystemService(Context.WINDOW_SERVICE) as WindowManager).defaultDisplay.getRealMetrics(it) }
        val mi = ActivityManager.MemoryInfo().also { (ctx.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager).getMemoryInfo(it) }
        val st = runCatching { StatFs(Environment.getDataDirectory().path) }.getOrNull()
        val key = Priv.platformKey(ctx)
        return buildString {
            appendLine("FIESTA TOOLKIT ${ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName} · ${ctx.packageName}")
            appendLine("Runs as uid ${android.os.Process.myUid()}${if (Priv.isSystemUser()) " = SYSTEM USER (full control)" else ""}")
            appendLine()
            appendLine("POWER LEVEL")
            appendLine(" Platform key matches (public AOSP key): ${if (key) "YES - can disable apps, change settings, read logs" else "no - the unit uses its own keys"}")
            appendLine(" Root (su): ${Priv.suPath ?: "none"}")
            appendLine(" READ_LOGS ${yn(ctx, "android.permission.READ_LOGS")} · DUMP ${yn(ctx, "android.permission.DUMP")} · WRITE_SECURE_SETTINGS ${yn(ctx, "android.permission.WRITE_SECURE_SETTINGS")} · CHANGE_COMPONENT_ENABLED_STATE ${yn(ctx, "android.permission.CHANGE_COMPONENT_ENABLED_STATE")}")
            appendLine()
            appendLine("UNIT")
            appendLine(" Real Android ${Build.VERSION.RELEASE} (SDK ${Build.VERSION.SDK_INT}) · shown as ${Priv.prop("ro.build.version.release")} · patch ${Build.VERSION.SECURITY_PATCH}")
            appendLine(" Model ${Build.MODEL} · device ${Build.DEVICE} · board ${Priv.prop("ro.board.platform")} · hw ${Build.HARDWARE} · ${Build.SUPPORTED_ABIS.joinToString()}")
            appendLine(" Build ${Build.TYPE}/${Build.TAGS} · debuggable=${Priv.prop("ro.debuggable")} secure=${Priv.prop("ro.secure")} · ${Build.DISPLAY}")
            appendLine(" Screen ${dm.widthPixels}x${dm.heightPixels} @${dm.densityDpi}dpi · RAM ${mi.totalMem / 1048576} MB (free ${mi.availMem / 1048576}) · storage free ${st?.let { human(it.availableBytes) } ?: "?"} of ${st?.let { human(it.totalBytes) } ?: "?"}")
            appendLine(" Fingerprint ${Build.FINGERPRINT}")
            appendLine()
            append(Power.report(ctx))
            appendLine()
            appendLine("ADB")
            appendLine(" adb_enabled=${runCatching { Settings.Global.getInt(ctx.contentResolver, Settings.Global.ADB_ENABLED) }.getOrDefault(-1)} · adbd=${Priv.prop("init.svc.adbd")} · usb=${Priv.prop("sys.usb.config")} (persist ${Priv.prop("persist.sys.usb.config")})")
            appendLine(" WiFi port: service=${Priv.prop("service.adb.tcp.port").ifEmpty { "-" }} persist=${Priv.prop("persist.adb.tcp.port").ifEmpty { "-" }} · 5555 open: ${if (Net.portOpen(5555)) "YES" else "no"}")
            appendLine(" Unit IP ${ip()}")
        }
    }

    private fun yn(ctx: Context, p: String) = if (Priv.has(ctx, p)) "yes" else "no"

    /** Gathers EVERYTHING into separate text files in [sink] under report/. */
    fun fullReport(ctx: Context, sink: Sink) {
        val files = linkedMapOf<String, () -> String>(
            "summary.txt" to { summary(ctx) },
            "getprop.txt" to { Priv.run(listOf("getprop")).out },
            "apps.tsv" to {
                "package\tlabel\tversion\tsystem\tenabled\tuid\tinternet\thome\tlauncher\tsize\tapk\tsuggestion\n" +
                    apps(ctx).joinToString("\n") { a -> listOf(a.pkg, a.label, a.version, a.system, a.enabled, a.uid, a.internet, a.home, a.launcher, a.size, a.apk, a.bloat?.let { "${it.risk}: ${it.reason}" } ?: "").joinToString("\t") }
            },
            "apps-permissions.txt" to { appPerms(ctx) },
            "apps-components.txt" to { components(ctx) },
            "connections.txt" to { Net.snapshot(ctx).joinToString("\n") },
            "network.txt" to { listOf("ip addr", "ip route", "ip rule", "cat /etc/hosts", "getprop | grep -i dns", "cat /proc/net/arp").joinToString("\n\n") { "$ $it\n" + Priv.sh(it).out } },
            "usb.txt" to { usb(ctx) },
            "settings-global.txt" to { settings(ctx, Settings.Global.CONTENT_URI) },
            "settings-secure.txt" to { settings(ctx, Settings.Secure.CONTENT_URI) },
            "settings-system.txt" to { settings(ctx, Settings.System.CONTENT_URI) },
            "processes.txt" to { Priv.sh("ps -A -o USER,PID,PPID,RSS,NAME 2>/dev/null || ps").out },
            "memory.txt" to { Priv.sh("cat /proc/meminfo; echo; dumpsys meminfo 2>&1 | head -120").out },
            "cpu.txt" to { Priv.sh("cat /proc/cpuinfo; echo; uptime; cat /proc/loadavg; echo; top -b -n 1 2>&1 | head -40").out },
            "storage.txt" to { Priv.sh("df -h; echo; mount; echo; ls -la /dev/block/by-name /dev/block/platform/*/by-name 2>&1").out },
            "kernel.txt" to { Priv.sh("uname -a; cat /proc/version; cat /proc/cmdline 2>&1; echo; getenforce; echo; lsmod 2>&1; echo; dmesg 2>&1 | tail -300").out },
            "build-props.txt" to { listOf("/system/build.prop", "/vendor/build.prop", "/product/build.prop", "/odm/etc/build.prop", "/vendor/default.prop", "/default.prop").joinToString("\n\n") { "### $it\n" + runCatching { File(it).readText() }.getOrElse { e -> "(can't read: ${Vlog.why(e)})" } } },
            "init-services.txt" to { Priv.sh("getprop | grep init.svc; echo; ls -la /system/etc/init /vendor/etc/init 2>&1").out },
            "files-system.txt" to { Priv.sh("ls -la /system/app /system/priv-app /vendor/app /product/app /product/priv-app /oem /odm 2>&1").out },
            "files-vendor-oem.txt" to { Priv.sh("ls -laR /oem /mnt/vendor /persist /mnt/private /data/local/tmp 2>&1 | head -2000").out },
            "dumpsys-activity-services.txt" to { Priv.sh("dumpsys activity services 2>&1 | head -4000").out },
            "dumpsys-package.txt" to { Priv.sh("dumpsys package 2>&1 | head -20000", 90).out },
            "dumpsys-usb.txt" to { Priv.sh("dumpsys usb 2>&1").out },
            "dumpsys-connectivity.txt" to { Priv.sh("dumpsys connectivity 2>&1 | head -2000").out },
            "dumpsys-wifi.txt" to { Priv.sh("dumpsys wifi 2>&1 | head -1500").out },
            "dumpsys-media-audio.txt" to { Priv.sh("dumpsys media_session 2>&1 | head -800; dumpsys audio 2>&1 | head -800").out },
            "logcat-main.txt" to { Priv.run(listOf("logcat", "-d", "-v", "time", "-t", "8000"), 60).out },
            "logcat-crash.txt" to { Priv.run(listOf("logcat", "-d", "-b", "crash", "-v", "time"), 30).out },
            "logcat-events.txt" to { Priv.run(listOf("logcat", "-d", "-b", "events", "-v", "time", "-t", "3000"), 30).out },
            "fiesta-home-crash.txt" to { fiestaHomeCrash() },
            "signing-keys.txt" to { Keys.scan(ctx).text },
            "power-sleep.txt" to { Power.report(ctx) + "\n\n" + Power.raw() },
            "mcu-canbus-factory.txt" to { listOf(
                "getprop | grep -iE 'mcu|can|car|factory|customer|model|ui|style|zlink|carplay|radio|swc|key|logo|boot'",
                "find /oem /vendor/etc /system/etc /odm /mnt/vendor /persist /product/etc -maxdepth 4 \\( -iname '*factory*' -o -iname '*config*.xml' -o -iname '*canbus*' -o -iname '*mcu*' -o -iname '*car*' -o -iname '*.ini' \\) 2>/dev/null | head -300",
                "ls -la /dev/tty* 2>&1 | head -60",
                "ls -la /sys/class/misc /dev/block/by-name 2>&1 | head -80",
            ).joinToString("\n\n") { "$ $it\n" + Priv.sh(it, 60).out } },
            "factory-config-files.txt" to { factoryFiles() },
            "bluetooth-wifi-gps.txt" to { Priv.sh("dumpsys bluetooth_manager 2>&1 | head -150; echo; dumpsys location 2>&1 | head -120; echo; getprop | grep -iE 'bt|bluetooth|gps|gnss|wifi|wlan'").out },
            "audio-display-input.txt" to { Priv.sh("dumpsys display 2>&1 | head -120; echo; dumpsys input 2>&1 | head -150; echo; cat /proc/asound/cards 2>&1").out },
            "packages-disabled.txt" to { Priv.sh("pm list packages -d 2>&1; echo; pm list packages -s 2>&1 | wc -l; pm list packages -3 2>&1").out },
        )
        var i = 0
        for ((name, make) in files) {
            Task.checkCancel()
            i++
            Progress.set("Report: $name", i.toLong(), files.size.toLong())
            val text = runCatching(make).getOrElse { "(failed: ${Vlog.why(it)})" }
            val note = when {
                text.isBlank() -> "empty"
                text.contains("Permission denial", true) || text.contains("permission denied", true) -> "partly blocked by permissions"
                else -> human(text.length.toLong())
            }
            runCatching { sink.putText("report/$name", text) }
                .onSuccess { Vlog.ok("report/$name ($note)") }
                .onFailure { Vlog.fail("report/$name: ${Vlog.why(it)}") }
        }
        runCatching { sink.putText("report/toolkit-log.txt", Vlog.all()) }
    }

    /** Small config files (factory settings, CAN box, MCU, UI) that hold the unit's set-up - copied in full. */
    fun factoryFiles(): String {
        val roots = listOf("/oem", "/vendor/etc", "/system/etc", "/odm/etc", "/mnt/vendor", "/persist", "/product/etc", "/data/local/tmp")
        val hit = Regex("factory|canbus|mcu|carconfig|customer|zlink|carplay|style|ui_|launcher|logo", RegexOption.IGNORE_CASE)
        val sb = StringBuilder()
        var n = 0
        fun walk(d: File, depth: Int) {
            if (depth > 4 || n > 60) return
            for (f in d.listFiles() ?: return) {
                if (f.isDirectory) walk(f, depth + 1)
                else if (hit.containsMatchIn(f.name) && f.length() in 1..200_000 && f.canRead()) {
                    n++
                    sb.append("\n##### ${f.path} (${f.length()} bytes)\n")
                    sb.append(runCatching { f.readText().take(60_000) }.getOrElse { "(can't read: ${Vlog.why(it)})" })
                }
            }
        }
        roots.map(::File).filter { it.exists() }.forEach { walk(it, 0) }
        return if (n == 0) "(no readable factory/config files found - they may need root, or use Factory settings > Export to USB)" else "$n file(s):\n$sb"
    }

    fun fiestaHomeCrash(): String {
        val f = File(Environment.getExternalStorageDirectory(), "Android/data/uk.samfox.fiestahome/files/crash.txt")
        val saved = runCatching { f.readText() }.getOrElse { "(no saved crash file: ${Vlog.why(it)})" }
        val log = Priv.run(listOf("logcat", "-d", "-b", "crash", "-v", "time"), 20).out
        val fh = log.lines().filter { it.contains("fiesta", true) || it.contains("FATAL", true) || it.contains("Exception") || it.trimStart().startsWith("at ") }
        return "== Saved by Fiesta Home ==\n$saved\n\n== System crash log ==\n" + (if (fh.isEmpty()) log.ifBlank { "(empty - needs READ_LOGS)" } else fh.joinToString("\n"))
    }

    private fun settings(ctx: Context, uri: Uri): String = runCatching {
        ctx.contentResolver.query(uri, arrayOf("name", "value"), null, null, "name")?.use { c ->
            buildString { while (c.moveToNext()) appendLine("${c.getString(0)} = ${c.getString(1)}") }
        } ?: "(no data)"
    }.getOrElse { "(can't read: ${Vlog.why(it)})" }

    private fun appPerms(ctx: Context): String {
        val pm = ctx.packageManager
        return pm.getInstalledPackages(PackageManager.GET_PERMISSIONS).joinToString("\n\n") { pi ->
            val req = pi.requestedPermissions ?: emptyArray()
            val flags = pi.requestedPermissionsFlags ?: IntArray(0)
            "${pi.packageName} (uid ${pi.applicationInfo?.uid}, shared ${pi.sharedUserId ?: "-"})\n" +
                req.mapIndexed { i, p -> "  ${if (i < flags.size && flags[i] and PackageInfo.REQUESTED_PERMISSION_GRANTED != 0) "+" else "-"} $p" }.joinToString("\n")
        }
    }

    private fun components(ctx: Context): String {
        val pm = ctx.packageManager
        val f = PackageManager.GET_SERVICES or PackageManager.GET_RECEIVERS or PackageManager.GET_ACTIVITIES or PackageManager.GET_PROVIDERS
        return pm.getInstalledPackages(0).joinToString("\n\n") { p0 ->
            runCatching {
                val pi = pm.getPackageInfo(p0.packageName, f)
                buildString {
                    appendLine(pi.packageName)
                    pi.activities?.forEach { appendLine("  A ${it.name}${if (it.exported) " (exported)" else ""}") }
                    pi.services?.forEach { appendLine("  S ${it.name}${if (it.exported) " (exported)" else ""}") }
                    pi.receivers?.forEach { appendLine("  R ${it.name}") }
                    pi.providers?.forEach { appendLine("  P ${it.name} ${it.authority}") }
                }
            }.getOrElse { "${p0.packageName}: ${Vlog.why(it)}" }
        }
    }

    private fun usb(ctx: Context): String {
        val um = ctx.getSystemService(Context.USB_SERVICE) as UsbManager
        val api = um.deviceList.values.joinToString("\n\n") { d ->
            "${d.deviceName} vid=%04x pid=%04x class=${d.deviceClass} ${d.manufacturerName} / ${d.productName}\n".format(d.vendorId, d.productId) +
                (0 until d.interfaceCount).joinToString("\n") { i -> d.getInterface(i).let { "  if$i class=${it.interfaceClass} sub=${it.interfaceSubclass} proto=${it.interfaceProtocol} eps=${it.endpointCount}" } }
        }
        val sys = Priv.sh("for d in /sys/bus/usb/devices/*; do echo \"\$d: $(cat \$d/idVendor 2>/dev/null):$(cat \$d/idProduct 2>/dev/null) $(cat \$d/manufacturer 2>/dev/null) $(cat \$d/product 2>/dev/null) speed=$(cat \$d/speed 2>/dev/null) power=$(cat \$d/power/control 2>/dev/null) maxpower=$(cat \$d/bMaxPower 2>/dev/null) auth=$(cat \$d/authorized 2>/dev/null)\"; done; echo; ls -la /sys/devices/platform/soc/usbc* /sys/devices/platform/soc/*usb* 2>&1 | head -80").out
        return "== Android USB devices ==\n${api.ifBlank { "(none)" }}\n\n== /sys ==\n$sys"
    }
}
