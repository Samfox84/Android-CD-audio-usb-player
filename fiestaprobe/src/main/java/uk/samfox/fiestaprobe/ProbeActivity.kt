package uk.samfox.fiestaprobe

import android.Manifest
import android.app.Activity
import android.app.ActivityManager
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.provider.Settings
import android.util.DisplayMetrics
import android.util.TypedValue
import android.view.Gravity
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.io.File
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.Socket
import java.util.concurrent.TimeUnit

/**
 * Fiesta Probe: one screen of facts about the head unit, plus three buttons:
 *  - Turn on WiFi ADB (tries every safe route: system property, secure setting, su)
 *  - Fiesta Home crash (reads the crash log)
 *  - Save report (writes Download/fiesta-probe.txt)
 */
class ProbeActivity : Activity() {

    private lateinit var out: TextView
    private val main = Handler(Looper.getMainLooper())

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(Color.BLACK) }
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER }
        fun btn(t: String, f: () -> Unit) = Button(this).apply { text = t; setOnClickListener { f() } }
            .also { row.addView(it, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)) }
        btn("Refresh") { show(report()) }
        btn("Turn on WiFi ADB") { background { enableWifiAdb() } }
        btn("Fiesta Home crash") { background { crashLog() } }
        btn("Save report") { background { saveReport() } }
        col.addView(row)
        out = TextView(this).apply {
            setTextColor(Color.WHITE); typeface = Typeface.MONOSPACE
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f); setPadding(24, 16, 24, 16); setTextIsSelectable(true)
        }
        col.addView(ScrollView(this).apply { addView(out) }, LinearLayout.LayoutParams(-1, 0, 1f))
        setContentView(col)
        if (Build.VERSION.SDK_INT >= 23 &&
            checkSelfPermission(Manifest.permission.READ_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE, Manifest.permission.WRITE_EXTERNAL_STORAGE), 1)
        }
        show(report())
    }

    private fun show(s: String) = main.post { out.text = s }
    private fun background(f: () -> Unit) { out.text = "Working…"; Thread { runCatching(f).onFailure { show("Error: $it") } }.start() }

    // ------------------------------------------------------------------ facts

    private fun prop(k: String): String = runCatching {
        Class.forName("android.os.SystemProperties").getMethod("get", String::class.java).invoke(null, k) as String
    }.getOrDefault("?")

    private fun granted(p: String) = if (checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED) "YES" else "no"

    private fun suPath(): String? = listOf("/system/xbin/su", "/system/bin/su", "/sbin/su", "/su/bin/su", "/vendor/bin/su",
        "/system/xbin/daemonsu").firstOrNull { File(it).exists() }

    private fun ip(): String = runCatching {
        NetworkInterface.getNetworkInterfaces().toList().flatMap { it.inetAddresses.toList() }
            .filter { !it.isLoopbackAddress && it.hostAddress?.contains(':') == false }.joinToString { it.hostAddress ?: "" }
    }.getOrDefault("?")

    private fun portOpen(port: Int): Boolean = runCatching {
        Socket().use { it.connect(InetSocketAddress("127.0.0.1", port), 800) }; true
    }.getOrDefault(false)

    private fun report(): String {
        val dm = DisplayMetrics().also { @Suppress("DEPRECATION") windowManager.defaultDisplay.getRealMetrics(it) }
        val mi = ActivityManager.MemoryInfo().also { (getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager).getMemoryInfo(it) }
        val platformKey = checkSelfPermission(Manifest.permission.WRITE_SECURE_SETTINGS) == PackageManager.PERMISSION_GRANTED
        val adbEnabled = runCatching { Settings.Global.getInt(contentResolver, Settings.Global.ADB_ENABLED) }.getOrDefault(-1)
        return buildString {
            appendLine("FIESTA PROBE ${packageManager.getPackageInfo(packageName, 0).versionName}  ($packageName)")
            appendLine("Running as uid ${Process.myUid()} ${if (Process.myUid() == 1000) "= SYSTEM USER" else ""}")
            appendLine()
            appendLine("== Is the unit signed with the public AOSP key? ==")
            appendLine("WRITE_SECURE_SETTINGS granted: ${granted(Manifest.permission.WRITE_SECURE_SETTINGS)}")
            appendLine("READ_LOGS granted:             ${granted(Manifest.permission.READ_LOGS)}")
            appendLine(if (platformKey) ">>> YES - platform key matches (system-level access possible)"
                       else ">>> no - unit uses its own private keys")
            appendLine()
            appendLine("== Android ==")
            appendLine("Real Android: ${Build.VERSION.RELEASE}  (SDK ${Build.VERSION.SDK_INT})   shown as: ${prop("ro.build.version.release")}")
            appendLine("Build type/tags: ${prop("ro.build.type")} / ${prop("ro.build.tags")}   debuggable=${prop("ro.debuggable")} secure=${prop("ro.secure")}")
            appendLine("Model: ${Build.MODEL}   board: ${prop("ro.board.platform")}   hardware: ${Build.HARDWARE}")
            appendLine("Fingerprint: ${Build.FINGERPRINT}")
            appendLine("Screen: ${dm.widthPixels}x${dm.heightPixels} @ ${dm.densityDpi}dpi")
            appendLine("Memory: total ${mi.totalMem / 1048576} MB, free ${mi.availMem / 1048576} MB")
            appendLine()
            appendLine("== Root / ADB ==")
            appendLine("su binary: ${suPath() ?: "none found"}")
            appendLine("adb_enabled=$adbEnabled  adbd=${prop("init.svc.adbd")}  usb=${prop("sys.usb.config")}")
            appendLine("tcp port: service=${prop("service.adb.tcp.port")} persist=${prop("persist.adb.tcp.port")}")
            appendLine("ADB WiFi port 5555 open now: ${if (portOpen(5555)) "YES" else "no"}")
            appendLine("Unit IP: ${ip()}")
        }
    }

    // ------------------------------------------------------------------ actions

    private fun enableWifiAdb() {
        val log = StringBuilder("== Turning on WiFi ADB ==\n")
        fun step(name: String, f: () -> Any?) {
            val r = runCatching(f)
            log.appendLine("$name: " + r.fold({ "ok ${it ?: ""}" }, { "FAILED (${it.javaClass.simpleName}: ${it.message})" }))
        }
        val sp = Class.forName("android.os.SystemProperties").getMethod("set", String::class.java, String::class.java)
        step("set service.adb.tcp.port=5555") { sp.invoke(null, "service.adb.tcp.port", "5555") }
        step("set persist.adb.tcp.port=5555") { sp.invoke(null, "persist.adb.tcp.port", "5555") }
        step("restart ADB (adb_enabled 0 -> 1)") {
            Settings.Global.putInt(contentResolver, Settings.Global.ADB_ENABLED, 0)
            Thread.sleep(1500)
            Settings.Global.putInt(contentResolver, Settings.Global.ADB_ENABLED, 1)
        }
        suPath()?.let { su ->
            step("via su") {
                val p = ProcessBuilder(su, "-c", "setprop service.adb.tcp.port 5555; setprop persist.adb.tcp.port 5555; stop adbd; start adbd")
                    .redirectErrorStream(true).start()
                p.waitFor(15, TimeUnit.SECONDS); p.inputStream.bufferedReader().readText().trim()
            }
        } ?: log.appendLine("via su: skipped (no su)")
        Thread.sleep(3000)
        log.appendLine()
        log.appendLine("tcp port now: service=${prop("service.adb.tcp.port")} persist=${prop("persist.adb.tcp.port")}  adbd=${prop("init.svc.adbd")}")
        log.appendLine(if (portOpen(5555)) ">>> WiFi ADB is ON. On the computer: adb connect ${ip()}:5555"
                       else ">>> port 5555 still closed")
        log.appendLine(); log.append(report())
        show(log.toString())
    }

    private fun crashLog() {
        val sb = StringBuilder()
        val f = File(Environment.getExternalStorageDirectory(), "Android/data/uk.samfox.fiestahome/files/crash.txt")
        sb.appendLine("== Fiesta Home saved crash (${f.path}) ==")
        sb.appendLine(runCatching { f.readText() }.getOrElse { "(can't read: ${it.message})" })
        sb.appendLine()
        sb.appendLine("== System crash log (needs READ_LOGS: ${granted(Manifest.permission.READ_LOGS)}) ==")
        val text = runCatching {
            val p = ProcessBuilder("logcat", "-d", "-b", "crash", "-t", "300").redirectErrorStream(true).start()
            p.waitFor(10, TimeUnit.SECONDS); p.inputStream.bufferedReader().readText()
        }.getOrElse { "(failed: ${it.message})" }
        val fh = text.lines().filter { it.contains("fiestahome", true) || it.contains("FATAL", true) || it.contains("Exception") || it.contains("\tat ") || it.contains(" at ") }
        sb.appendLine(if (fh.isEmpty()) text.takeLast(6000).ifBlank { "(empty)" } else fh.takeLast(120).joinToString("\n"))
        show(sb.toString())
    }

    private fun saveReport() {
        val apps = packageManager.getInstalledPackages(0).map {
            val sys = (it.applicationInfo?.flags ?: 0) and android.content.pm.ApplicationInfo.FLAG_SYSTEM != 0
            "${if (sys) "sys " else "user"} ${it.packageName}"
        }.sorted()
        val text = report() + "\n== Installed apps (${apps.size}) ==\n" + apps.joinToString("\n")
        val dir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS).also { it.mkdirs() }
        val f = File(dir, "fiesta-probe.txt")
        val ok = runCatching { f.writeText(text) }.isSuccess
        show((if (ok) "Saved to ${f.path}\n\n" else "Couldn't save (allow storage permission and try again)\n\n") + text)
    }
}
