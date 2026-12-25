package uk.samfox.fiestaprobe

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.SharedPreferences
import android.graphics.Color
import android.graphics.Typeface
import android.net.Uri
import android.net.VpnService
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.text.InputType
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.Button
import android.widget.EditText
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Fiesta Toolkit: see everything about the head unit, strip it down, block apps from the internet,
 * copy apps/system files/partitions to a USB stick or the home server, switch on ADB, control the CD drive.
 * Every step is written to the log panel at the bottom, with the reason when something can't be done.
 */
class ToolkitActivity : Activity() {

    private val main = Handler(Looper.getMainLooper())
    private lateinit var prefs: SharedPreferences
    private lateinit var content: LinearLayout
    private lateinit var logView: TextView
    private lateinit var logScroll: ScrollView
    private lateinit var bar: ProgressBar
    private lateinit var barText: TextView
    private lateinit var stopBtn: Button
    private val logBuf = StringBuilder()
    private var watching = false

    private val bg = Color.rgb(16, 18, 22)
    private val panel = Color.rgb(32, 36, 44)
    private val accent = Color.rgb(90, 170, 255)
    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    // ------------------------------------------------------------------ set-up

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        prefs = getSharedPreferences("toolkit", MODE_PRIVATE)
        LogShipper.start(this)
        if (prefs.getBoolean("bootAppAuto", true) &&
            runCatching { android.provider.Settings.System.getString(contentResolver, "new_resume_source_mode") }.getOrNull() != "3")
            Thread { runCatching { CarSetup.bootToFiestaHome(this, true) } }.start()
        if (prefs.getString("server", null) in setOf("192.168.1.199:8765", "192.168.1.199:8770")) prefs.edit().putString("server", "192.168.1.199:18770").apply()
        Vlog.file = File(filesDir, "toolkit-log.txt")

        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(bg) }
        val tabs = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        fun tab(t: String, f: () -> Unit) = tabs.addView(button(t) { f() })
        tab("Fiesta set-up") { showCarSetup() }
        tab("Overview") { showOverview() }
        tab("Send everything") { showSend() }
        tab("Keys") { showKeys() }
        tab("Apps") { showApps("suggested") }
        tab("Firewall") { showFirewall() }
        tab("Connections") { showConnections() }
        tab("Copy") { showCopy() }
        tab("Camera test") { showCamera() }
        tab("USB & CD") { showUsb() }
        tab("ADB") { showAdb() }
        tab("Fiesta Home") { showFiestaHome() }
        tab("Setup") { showSetup() }
        root.addView(HorizontalScrollView(this).apply { addView(tabs) })

        content = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(10), dp(6), dp(10), dp(6)) }
        root.addView(ScrollView(this).apply { addView(content) }, LinearLayout.LayoutParams(-1, 0, 58f))

        val status = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setBackgroundColor(panel); setPadding(dp(8), dp(2), dp(8), dp(2)) }
        bar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply { max = 1000 }
        barText = TextView(this).apply { setTextColor(Color.WHITE); textSize = 12f; text = "Idle" }
        stopBtn = button("Stop") { Task.cancelled = true; Vlog.warn("stopping after the current file…") }
        status.addView(bar, LinearLayout.LayoutParams(dp(180), -2))
        status.addView(barText, LinearLayout.LayoutParams(0, -2, 1f).apply { leftMargin = dp(8) })
        // Send log: the toolkit's own log plus the system log and kernel USB lines, so whatever just went wrong
        // (CD player, Fiesta Home, camera, start-up) is captured in one tap.
        status.addView(button("Send log") { runJob("Send log") {
            val s = sink("log") ?: return@runJob
            s.putText("toolkit-log.txt", Vlog.all())
            runCatching { s.putText("logcat-main.txt", Priv.run(listOf("logcat", "-d", "-v", "time", "-t", "8000"), 60).out) }
            runCatching { s.putText("kernel-usb.txt", Priv.sh("dmesg 2>&1 | tail -400").out) }
        } })
        status.addView(stopBtn)
        root.addView(status)

        logView = TextView(this).apply { setTextColor(Color.rgb(200, 220, 200)); typeface = Typeface.MONOSPACE; textSize = 11f; setPadding(dp(8), dp(4), dp(8), dp(4)); setTextIsSelectable(true) }
        logScroll = ScrollView(this).apply { setBackgroundColor(Color.BLACK); addView(logView) }
        root.addView(logScroll, LinearLayout.LayoutParams(-1, 0, 42f))
        setContentView(root)

        Vlog.listener = { l -> main.post { appendLog(l) } }
        Progress.listener = { label, done, total -> main.post { showProgress(label, done, total) } }
        Task.onChange = { main.post { stopBtn.isEnabled = Task.running != null } }
        stopBtn.isEnabled = false

        askForEverything()

        Vlog.info("Fiesta Toolkit started. Every step shows here: ▶ doing · ✓ worked · ✗ failed (with why) · ! warning")
        Vlog.info("Power: platform key ${if (Priv.platformKey(this)) "MATCHES" else "doesn't match"}, root ${Priv.suPath ?: "none"}, uid ${android.os.Process.myUid()}")
        showCarSetup()
        autoRun()
        main.postDelayed(jobPoller, 20000)
    }

    /** Every 30 s: is there a suggested next step waiting on the server? Shown on screen for Run/Cancel. */
    private var jobDialogOpen = false
    private val jobPoller = object : Runnable {
        override fun run() {
            val base = prefs.getString("server", "192.168.1.199:18770") ?: ""
            if (base.isNotBlank() && Task.running == null && !jobDialogOpen && prefs.getBoolean("jobs", true)) Thread {
                val job = Jobs.next(this@ToolkitActivity, base)
                if (job != null) main.post { askJob(base, job) }
            }.start()
            main.postDelayed(this, 30000)
        }
    }

    private fun askJob(base: String, job: Jobs.Job) {
        if (jobDialogOpen || isFinishing) return
        jobDialogOpen = true
        Vlog.warn("next step from the server: ${job.name} (${job.steps.size} step(s)) - waiting for you to tap Run or Cancel")
        val body = TextView(this).apply {
            text = job.steps.mapIndexed { i, st -> "${i + 1}. $st" }.joinToString("\n")
            typeface = Typeface.MONOSPACE; textSize = 13f; setPadding(dp(16), dp(8), dp(16), dp(8)); setTextIsSelectable(true)
        }
        AlertDialog.Builder(this)
            .setTitle("Next step from the server: ${job.name}")
            .setView(ScrollView(this).apply { addView(body) })
            .setCancelable(false)
            .setPositiveButton("Run") { _, _ ->
                jobDialogOpen = false; Jobs.markSeen(this, job.name)
                runJob("Job ${job.name}") { Jobs.run(this, base, job) }
            }
            .setNegativeButton("Cancel") { _, _ ->
                jobDialogOpen = false; Jobs.markSeen(this, job.name); Vlog.info("you cancelled ${job.name}")
                Thread { runCatching { ServerSink(base, "jobs-out/${job.name.removeSuffix(".txt")}").putText("cancelled.txt", "Cancelled on the head unit") } }.start()
            }
            .setNeutralButton("Later") { _, _ -> jobDialogOpen = false; Vlog.info("${job.name} left for later") }
            .show()
    }

    override fun onDestroy() { main.removeCallbacks(jobPoller); Vlog.listener = null; Progress.listener = null; watching = false; super.onDestroy() }

    private fun appendLog(l: String) {
        logBuf.append(l).append('\n')
        if (logBuf.length > 60000) logBuf.delete(0, logBuf.length - 50000)
        logView.text = logBuf
        logScroll.post { logScroll.fullScroll(View.FOCUS_DOWN) }
    }

    private fun showProgress(label: String, done: Long, total: Long) {
        if (label.isEmpty()) { bar.isIndeterminate = false; bar.progress = 0; barText.text = if (Task.running == null) "Idle" else "${Task.running}…"; return }
        if (total <= 0) { bar.isIndeterminate = true; barText.text = label; return }
        bar.isIndeterminate = false
        bar.progress = (done * 1000 / total).toInt().coerceIn(0, 1000)
        val big = total > 1_000_000
        barText.text = "$label  ·  ${if (big) human(done) else done.toString()} of ${if (big) human(total) else total.toString()} (${done * 100 / total}%)"
    }

    // ------------------------------------------------------------------ helpers

    private fun button(t: String, f: () -> Unit) = Button(this).apply { text = t; isAllCaps = false; textSize = 14f; setOnClickListener { f() } }

    private fun clear(title: String) {
        content.removeAllViews()
        content.addView(TextView(this).apply { text = title; setTextColor(accent); textSize = 20f; setTypeface(typeface, Typeface.BOLD) })
    }
    private fun text(t: String, mono: Boolean = false, color: Int = Color.WHITE) = content.addView(TextView(this).apply {
        text = t; setTextColor(color); textSize = if (mono) 12f else 14f; if (mono) typeface = Typeface.MONOSPACE; setTextIsSelectable(true); setPadding(0, dp(4), 0, dp(4))
    })
    private fun row(vararg b: Pair<String, () -> Unit>) = content.addView(LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        b.forEach { (t, f) -> addView(button(t, f)) }
    })
    private fun confirm(title: String, msg: String, yes: String = "Go", f: () -> Unit) {
        AlertDialog.Builder(this).setTitle(title).setMessage(msg).setPositiveButton(yes) { _, _ -> f() }.setNegativeButton("Cancel", null).show()
    }
    private fun runJob(name: String, f: () -> Unit) = Task.run(name, f)
    private fun session(kind: String) = "fiesta-${SimpleDateFormat("yyyyMMdd-HHmmss", Locale.UK).format(Date())}-$kind"

    /** Where files go: USB stick, server or both (Setup tab). Returns null (and says why) if nothing is set up. */
    private fun sink(kind: String): Sink? {
        val s = session(kind)
        val list = ArrayList<Sink>()
        val mode = prefs.getString("dest", "server") ?: "server"
        if (mode != "usb") prefs.getString("server", "192.168.1.199:18770")?.takeIf { it.isNotBlank() }?.let {
            val p = ServerSink.ping(it)
            if (p.startsWith("fiesta")) { list.add(ServerSink(it, s)); Vlog.ok("server $it is ready ($p)") }
            else Vlog.fail("server $it: $p — is fiesta-receiver running on the server? (Setup tab explains)")
        }
        if (mode != "server") prefs.getString("usbTree", null)?.let { list.add(UsbSink(this, Uri.parse(it), s)) }
            ?: run { if (mode != "server") Vlog.fail("no USB stick folder chosen yet (Setup tab → Pick USB folder)") }
        if (list.isEmpty()) { Vlog.fail("nowhere to save: set up the server or a USB stick in the Setup tab"); return null }
        Vlog.info("saving to: ${list.joinToString { it.name }} in folder $s")
        return if (list.size == 1) list[0] else MultiSink(list)
    }

    // ------------------------------------------------------------------ screens

    private fun showOverview() {
        clear("Overview")
        nextSteps()
        text(Facts.summary(this), mono = true)
        row("Refresh" to { showOverview() }, "Send everything to the server" to { showSend() })
    }

    private fun showCarSetup() {
        clear("Fiesta set-up")
        text("Everything for the car, in order. Each step says what it does in the log below.")
        text("Update everything", color = accent)
        text("Fiesta Home, Fiesta CD and this Toolkit, all to the newest version in one go (needs WiFi). " +
            "This also happens by itself every time the car starts on the home WiFi.")
        row("⟳ Update everything now" to { runJob("Update everything") { AutoUpdate.now(this) } })
        row("🗺 Get Ford Navigation (offline maps)" to { runJob("Get Ford Navigation") { AutoUpdate.getOne(this, "ford-navigation-v") } })
        // DiPlay: the public, open CarPlay receiver (github.com/shihabal3amri/DiPlay) - a ZLink alternative.
        // Only ever downloads the newest .apk from that official public release page, when this is pressed.
        row("⬇ Get DiPlay (CarPlay without ZLink)" to { runJob("Get DiPlay") {
            val arr = org.json.JSONArray(java.net.URL("https://api.github.com/repos/shihabal3amri/DiPlay/releases?per_page=5").readText())
            var url: String? = null; var tag = ""
            for (i in 0 until arr.length()) {
                val r = arr.getJSONObject(i); val a2 = r.optJSONArray("assets") ?: continue
                for (j in 0 until a2.length()) { val n = a2.getJSONObject(j).optString("name")
                    if (n.endsWith(".apk")) { url = a2.getJSONObject(j).optString("browser_download_url"); tag = r.optString("tag_name"); break } }
                if (url != null) break
            }
            if (url == null || !url.startsWith("https://github.com/shihabal3amri/DiPlay/releases/download/")) Vlog.fail("couldn't find the DiPlay download (is the unit on WiFi?)")
            else { Vlog.info("DiPlay $tag from the official release page"); Updater.installAndWait(this, url, "DiPlay", "com.shihab.diplay") }
        } })
        // Only OPENS NWD's own factory menu (it asks for the code itself). Changes nothing - never automate factory saves.
        row("⚙ Open factory settings (code 16176699)" to {
            val pkg = "com.nwd.factory.setting"
            val ok = listOf("$pkg.LoginActivity", "$pkg.FactorySettingActivity").any { cls ->
                runCatching { startActivity(android.content.Intent().setClassName(pkg, cls).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)); true }.getOrDefault(false)
            }
            android.util.Log.i("FiestaToolkit", "open factory settings: " + if (ok) "opened" else "couldn't open")
            if (!ok) android.widget.Toast.makeText(this, "Couldn't open factory settings - use Settings > Factory settings", android.widget.Toast.LENGTH_LONG).show()
        })
        text("1. Stop the unit draining the battery", color = accent)
        text("It's sleeping instead of switching off (12½ h of sleep measured overnight). In Factory settings enter 16176699, " +
            "find 'Sleep power off' and choose 'Power off after sleeping for 2 hours'. Set 'ACC Delayed Shutdown' to the lowest if it's there.")
        row("Open Factory settings" to { runCatching { CarSetup.openFactorySettings(this) }.onFailure { Vlog.fail(Vlog.why(it)) } })
        text("2. Put Fiesta Home back (fixed: no more crashing)", color = accent)
        text("Downloads the newest Fiesta Home from GitHub and installs it without asking, then makes it the home screen.")
        row("Install Fiesta Home" to { runJob("Install Fiesta Home") { CarSetup.installFiestaHome(this) } },
            "Make it the home screen" to { runJob("Set home") { CarSetup.setHome(this); CarSetup.enableHomeFix(this) } })
        text("This unit's home buttons open the original launcher by name. 'Make it the home screen' also switches on " +
            "Fiesta Home's home-button fix, which sends them back to Fiesta Home.")
        row("Install CD player" to { runJob("Install CD player") { CarSetup.installCdPlayer(this) } },
            "Remove old MG CD app" to { runJob("Remove old MG CD") { CarSetup.removeOldMgCd(this) } })
        row("Switch on home-button fix" to { runJob("Home-button fix") { CarSetup.enableHomeFix(this) } },
            "Original launcher back" to { runJob("Restore home") { CarSetup.restoreHome(this) } })
        text("Start-up: make the unit open Fiesta Home first when it starts or wakes, instead of the old launcher. " +
            "(The radio may then not come back on by itself at start-up - tap Radio. Undo any time.)")
        row("Start up on Fiesta Home" to { prefs.edit().putBoolean("bootAppAuto", true).apply(); runJob("Start-up app") { CarSetup.bootToFiestaHome(this, true) } },
            "Undo" to { prefs.edit().putBoolean("bootAppAuto", false).apply(); runJob("Start-up app") { CarSetup.bootToFiestaHome(this, false) } })
        text("3. Clean up: switch off what the car doesn't need", color = accent)
        text("Switches off ${CarSetup.SWITCH_OFF.size} apps that phone home, update themselves or eat memory:\n" +
            CarSetup.SWITCH_OFF.joinToString("\n") { "• ${it.pkg} - ${it.why}" } +
            "\n\nNever touched: " + CarSetup.KEEP.joinToString(" · ") + "\n\nAll reversible: Undo below, or Apps → Disabled → Enable.")
        row("Clean up" to { confirm("Switch off ${CarSetup.SWITCH_OFF.size} apps?", "CarPlay, radio, Bluetooth, the CAN box, camera and settings are not touched. You can undo it.", "Switch off") { runJob("Clean up") { CarSetup.cleanUp(this) } } },
            "Undo clean-up" to { runJob("Undo clean-up") { CarSetup.undo(this) } })
        text("4. Send a fresh report so Claude can check it worked", color = accent)
        row("Send report" to { runJob("Full report") { val s = sink("after-setup") ?: return@runJob; Facts.fullReport(this, s) } })
    }

    private fun showSend() {
        clear("Send everything")
        text("Collects every detail about the unit (settings, apps, permissions, services, logs, connections, USB, " +
            "kernel, build files, Fiesta Home's crash) into about 30 text files, and saves them to the server/USB " +
            "(choose in Setup). Takes about a minute. Nothing on the unit is changed.")
        row("Collect & send report" to { runJob("Full report") { val s = sink("report") ?: return@runJob; Facts.fullReport(this, s) } })
        text("The big one: report + every app's APK + every readable system file. Several GB, 10–40 minutes.")
        row("Report + APKs + system files" to {
            confirm("Copy everything?", "This copies several GB. Keep the unit powered (engine running or on a charger). You can press Stop at any time.") {
                runJob("Everything") {
                    val s = sink("everything") ?: return@runJob
                    Facts.fullReport(this, s); Copier.apks(this, s); Copier.systemFiles(s)
                    if (Priv.suPath != null) Copier.partitions(s)
                    s.putText("toolkit-log.txt", Vlog.all())
                }
            }
        })
    }

    private fun showApps(filter: String) {
        clear("Apps")
        row("Suggested" to { showApps("suggested") }, "All" to { showApps("all") }, "System" to { showApps("system") },
            "Added" to { showApps("user") }, "Disabled" to { showApps("disabled") }, "Use internet" to { showApps("net") })
        val apps = Facts.apps(this)
        val list = when (filter) {
            "suggested" -> apps.filter { it.bloat != null }
            "system" -> apps.filter { it.system }
            "user" -> apps.filter { !it.system }
            "disabled" -> apps.filter { !it.enabled }
            "net" -> apps.filter { it.internet }
            else -> apps
        }
        val blocked = FirewallVpn.blocked(this)
        text("${list.size} of ${apps.size} apps. Tap one for options. " +
            (if (filter == "suggested") "These match known phone-home / China-market / memory-hungry patterns. Nothing changes until you choose." else ""))
        if (filter == "suggested" && list.isNotEmpty()) row(
            "Disable all HIGH-risk" to { bulk(list.filter { it.bloat?.risk == "HIGH" && it.enabled }) },
            "Disable all suggested" to { bulk(list.filter { it.enabled && !(it.bloat?.reason ?: "").contains("check") }) },
            "Block all from internet" to { list.filter { it.internet }.forEach { FirewallVpn.setBlocked(this, it.pkg, true) }; Vlog.ok("added ${list.count { it.internet }} apps to the firewall - start it in the Firewall tab"); showApps(filter) },
        )
        for (a in list) {
            val tags = listOfNotNull(if (a.system) "system" else "added", if (!a.enabled) "DISABLED" else null, if (a.internet) "net" else null,
                if (a.home) "HOME" else null, if (a.pkg in blocked) "BLOCKED" else null).joinToString(" · ")
            content.addView(TextView(this).apply {
                text = "${a.label}\n  ${a.pkg} · $tags" + (a.bloat?.let { "\n  ⚑ ${it.risk}: ${it.reason}" } ?: "")
                setTextColor(when { !a.enabled -> Color.GRAY; a.bloat?.risk == "HIGH" -> Color.rgb(255, 140, 120); a.bloat != null -> Color.rgb(255, 210, 120); else -> Color.WHITE })
                textSize = 14f; setPadding(dp(4), dp(8), dp(4), dp(8))
                setBackgroundColor(panel); layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(3) }
                setOnClickListener { appMenu(a, filter) }
            })
        }
    }

    private fun bulk(list: List<Facts.App>) {
        if (list.isEmpty()) { Vlog.info("nothing to do"); return }
        confirm("Disable ${list.size} apps?", list.joinToString("\n") { "• ${it.label} (${it.pkg})" } +
            "\n\nDisabling is fully reversible (Apps → Disabled → Enable). If something stops working, re-enable it.", "Disable") {
            runJob("Disable ${list.size} apps") { list.forEachIndexed { i, a -> Task.checkCancel(); Progress.set("Disabling ${a.pkg}", i + 1L, list.size.toLong()); Priv.setEnabled(this, a.pkg, false) } }
        }
    }

    private fun appMenu(a: Facts.App, back: String) {
        val blocked = a.pkg in FirewallVpn.blocked(this)
        val items = arrayListOf<Pair<String, () -> Unit>>()
        items += (if (a.enabled) "Disable" else "Enable") to { runJob("${if (a.enabled) "Disable" else "Enable"} ${a.pkg}") { Priv.setEnabled(this, a.pkg, !a.enabled) } }
        items += "Force stop" to { runJob("Force stop ${a.pkg}") { Priv.forceStop(this, a.pkg) } }
        items += (if (blocked) "Allow internet (firewall)" else "Block internet (firewall)") to {
            FirewallVpn.setBlocked(this, a.pkg, !blocked); if (FirewallVpn.active) FirewallVpn.start(this) else Vlog.info("start the firewall in the Firewall tab")
        }
        items += "Uninstall (keeps factory copy)" to { confirm("Uninstall ${a.label}?", "Removes it for this user. Restore with 'Restore' later, or a factory reset brings it back.") { runJob("Uninstall ${a.pkg}") { Priv.uninstall(this, a.pkg) } } }
        items += "Restore (undo uninstall)" to { runJob("Restore ${a.pkg}") { Priv.reinstall(a.pkg) } }
        items += "Copy its APK" to { runJob("Copy APK ${a.pkg}") { val s = sink("apk") ?: return@runJob; Copier.apks(this, s, listOf(a.pkg)) } }
        items += "Open Android's app page" to { runCatching { startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${a.pkg}"))) }.onFailure { Vlog.fail(Vlog.why(it)) } }
        AlertDialog.Builder(this)
            .setTitle(a.label)
            .setMessage("${a.pkg}\nversion ${a.version}\n${if (a.system) "system app" else "added app"} · uid ${a.uid} · ${human(a.size)}\n${a.apk}" +
                (a.bloat?.let { "\n\n⚑ ${it.risk}: ${it.reason}" } ?: "") + if (Bloat.protectedApp(a.pkg)) "\n\nLooks like something the car needs - be careful." else "")
            .setItems(items.map { it.first }.toTypedArray()) { _, w -> items[w].second(); main.postDelayed({ if (Task.running == null) showApps(back) }, 1500) }
            .setNegativeButton("Close", null).show()
    }

    private fun showFirewall() {
        clear("Firewall (no root needed)")
        val list = FirewallVpn.blocked(this)
        text("Status: ${if (FirewallVpn.active) "ON - ${FirewallVpn.dropped} packets thrown away" else "off"}\n" +
            "Blocked apps can't reach the internet at all. CarPlay, your phone and the home network are never touched. " +
            "Android shows a small key icon while it's on. It starts again by itself after a reboot.")
        row("Start" to { startFirewall() }, "Stop" to { FirewallVpn.setWanted(this, false); FirewallVpn.stop(this); main.postDelayed({ showFirewall() }, 800) },
            "Block all suggested" to { Facts.apps(this).filter { it.bloat != null && it.internet }.forEach { FirewallVpn.setBlocked(this, it.pkg, true) }; showFirewall() })
        text("${list.size} blocked (tap to unblock):")
        list.sorted().forEach { p -> content.addView(button("✕ $p") { FirewallVpn.setBlocked(this, p, false); if (FirewallVpn.active) FirewallVpn.start(this); showFirewall() }) }
    }

    private fun startFirewall() {
        val i = VpnService.prepare(this)
        if (i != null) { Vlog.info("Android asks once to allow the firewall - tap OK"); startActivityForResult(i, 7); return }
        FirewallVpn.setWanted(this, true); FirewallVpn.start(this)
        if (Priv.platformKey(this)) runCatching {
            Settings.Secure.putString(contentResolver, "always_on_vpn_app", packageName)
            Vlog.ok("set as always-on VPN (survives reboots, can't be closed by other apps)")
        }.onFailure { Vlog.info("always-on VPN not set: ${Vlog.why(it)}") }
        main.postDelayed({ showFirewall() }, 1200)
    }

    private fun showConnections() {
        clear("Connections")
        text("Live view of who is talking to what. '<- INTERNET' marks traffic leaving the car. Watch logs new ones with their web name.")
        row("Snapshot" to { showConnections() }, (if (watching) "Stop watching" else "Watch every 5 s") to { watching = !watching; if (watching) watch(); showConnections() })
        val snap = Net.snapshot(this)
        text(if (snap.isEmpty()) "(no connections visible)" else snap.joinToString("\n"), mono = true)
    }

    private fun watch() {
        val seen = HashSet<String>()
        Thread {
            Vlog.step("watching connections (every 5 s)")
            while (watching) {
                for (c in Net.snapshot(this)) if (c.public && seen.add("${c.uid}|${c.remote}")) Vlog.warn("NET ${c.app} -> ${c.remote} (${Net.name(c.remoteIp)}) ${c.state}")
                Thread.sleep(5000)
            }
            Vlog.info("stopped watching connections")
        }.apply { isDaemon = true; start() }
    }

    private fun showCopy() {
        clear("Copy to USB / server")
        text("Destination: ${prefs.getString("dest", "server")} (change in Setup). Every file is listed in the log, with a running total.")
        row("All app APKs" to { runJob("Copy APKs") { val s = sink("apks") ?: return@runJob; Copier.apks(this, s) } },
            "System files (no root)" to { confirm("Copy system files?", "Copies every readable file in /system, /vendor, /product… (often 2–4 GB).") { runJob("Copy system files") { val s = sink("system") ?: return@runJob; Copier.systemFiles(s) } } })
        row("Partition images (root only)" to { runJob("Partition images") { val s = sink("partitions") ?: return@runJob; Copier.partitions(s) } },
            "Fiesta Home crash + log" to { runJob("Crash log") { val s = sink("crash") ?: return@runJob; s.putText("fiesta-home-crash.txt", Facts.fiestaHomeCrash()); s.putText("toolkit-log.txt", Vlog.all()) } })
        text(if (Priv.suPath == null) "No root on this unit, so whole-partition images aren't possible; 'System files' gets everything readable instead." else "Root found: partition images available.")
    }

    private fun showCamera() {
        clear("Camera test")
        text("Test the reversing camera without reversing. 'Live view' shows each video input full screen - " +
            "a picture means the camera and wiring work. Black or an error means no signal on that input.")
        if (checkSelfPermission(android.Manifest.permission.CAMERA) != android.content.pm.PackageManager.PERMISSION_GRANTED)
            requestPermissions(arrayOf(android.Manifest.permission.CAMERA), 77)
        val n = CameraTest.count()
        text("Video inputs Android can see: $n")
        if (n > 0) row(*(0 until n).map { i -> "Live view $i" to { CameraTest.live(this, i) } }.toTypedArray())
        for (i in 0 until n) {
            val sz = CameraTest.sizes(i)
            if (sz.isNotEmpty()) {
                text("Input $i picture sizes - try each; the right one gives a clean picture (the wrong one looks like grey tiles):")
                sz.chunked(4).forEach { chunk -> row(*chunk.map { s -> s to { CameraTest.live(this, i, s) } }.toTypedArray()) }
            }
        }
        text("Reverse camera: Fiesta Home can show the camera itself when you reverse (hold its screen to change the picture size). " +
            "This switches NWD's reverse app off; 'NWD reverse camera back' undoes it.")
        text("Camera picture type", color = accent)
        text("If every picture size is a black-and-white, misaligned mess, the unit's video chip is expecting the wrong " +
            "kind of camera. NWD hides this setting; it defaults to AHD 720p. An ordinary reversing camera is CVBS - " +
            "PAL in the UK. Try CVBS PAL first, then put the car in reverse.")
        row("CVBS PAL (UK)" to { runJob("Camera type") { CameraStd.set(this, 4) } },
            "CVBS NTSC" to { runJob("Camera type") { CameraStd.set(this, 3) } },
            "Auto" to { runJob("Camera type") { CameraStd.set(this, 0) } })
        row("AHD 720p" to { runJob("Camera type") { CameraStd.set(this, 1) } },
            "Show current type" to { runJob("Camera type") { val c = CameraStd.current(this); Vlog.info("current camera type: ${CameraStd.names.getOrElse(c) { "unknown ($c)" }}") } })
        text("Only one app may use the camera. If two open it at once, the camera locks up ('Too many users' in the log) " +
            "until the unit restarts - so switching over also stops NWD's reverse app, then restart the unit.")
        row("Use Fiesta Home's reverse camera" to { runJob("Reverse camera") {
                Priv.setEnabled(this, "com.nwd.backcar", false); Priv.forceStop(this, "com.nwd.backcar")
                Vlog.info("now restart the unit (button below) so the camera is free for Fiesta Home")
            } },
            "NWD reverse camera back" to { runJob("Reverse camera") { Priv.setEnabled(this, "com.nwd.backcar", true) } })
        row("Restart the head unit" to { runJob("Restart") { CarSetup.restartUnit(this) } })
        row("NWD reverse screen" to { CameraTest.openNwd(this) }, "Refresh" to { showCamera() })
        text("Camera chip status:")
        text(CameraTest.chipStatus(), mono = true)
    }

    private fun showUsb() {
        clear("USB & CD")
        val drives = Cd.drives(this)
        text("CD/USB drives: ${drives.size}. Spin down stops the disc when you're not playing (saves power).")
        drives.forEach { d -> row("${d.productName ?: d.deviceName}:" to {}, "Spin down" to { runJob("CD spin down") { Cd.startStop(this, d, 0) } },
            "Spin up" to { runJob("CD spin up") { Cd.startStop(this, d, 1) } }, "Eject" to { runJob("CD eject") { Cd.startStop(this, d, 2) } }) }
        text("USB devices in the kernel (tap Off/On to try switching one off by software):")
        Cd.sysDevices().forEach { (path, label) -> text(label, mono = true); row("Off" to { runJob("USB off") { Cd.authorize(path, false) } }, "On" to { runJob("USB on") { Cd.authorize(path, true) } }) }
        row("Refresh" to { showUsb() })
    }

    private fun showAdb() {
        clear("ADB (developer connection)")
        text("Now: adbd=${Priv.prop("init.svc.adbd")} · WiFi port 5555 ${if (Net.portOpen(5555)) "OPEN" else "closed"} · IP ${Facts.ip()}")
        row("Turn on ADB over WiFi" to { runJob("ADB over WiFi") { Adb.wifiOn(this) } },
            "USB to 'device' mode" to { runJob("USB device mode") { Adb.usbDeviceMode(this) } },
            "USB back to normal" to { runJob("USB host mode") { Adb.usbHostMode() } })
        row("Open Developer options" to { runCatching { startActivity(Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS)) }.onFailure { Vlog.fail(Vlog.why(it)) } }, "Refresh" to { showAdb() })
        text("After 'device' mode, use the cable to the Mac/server and run 'adb devices'. Put USB back to normal afterwards, or the CD drive and USB sockets won't work.")
    }

    private fun showFiestaHome() {
        clear("Fiesta Home")
        text(Facts.fiestaHomeCrash().take(8000), mono = true)
        row("Send crash to server/USB" to { runJob("Crash log") { val s = sink("crash") ?: return@runJob; s.putText("fiesta-home-crash.txt", Facts.fiestaHomeCrash()); s.putText("toolkit-log.txt", Vlog.all()) } },
            "Force stop it" to { runJob("Stop Fiesta Home") { Priv.forceStop(this, "uk.samfox.fiestahome") } },
            "Clear its data" to { runJob("Clear Fiesta Home") { Priv.tryCmd("pm clear", "pm clear uk.samfox.fiestahome") } })
        row("Uninstall it" to { runCatching { startActivity(Intent(Intent.ACTION_DELETE, Uri.parse("package:uk.samfox.fiestahome"))) } },
            "Make it the home screen" to { runJob("Set home") { Priv.tryCmd("set home", "cmd package set-home-activity uk.samfox.fiestahome/.HomeActivity") } },
            "Refresh" to { showFiestaHome() })
    }

    private fun showSetup() {
        clear("Setup")
        text("Where to save: ${prefs.getString("dest", "server")}")
        row("Server" to { prefs.edit().putString("dest", "server").apply(); showSetup() }, "USB stick" to { prefs.edit().putString("dest", "usb").apply(); showSetup() },
            "Both" to { prefs.edit().putString("dest", "both").apply(); showSetup() })
        text("Server address (the MacBook server running fiesta-receiver):")
        val edit = EditText(this).apply { setText(prefs.getString("server", "192.168.1.199:18770")); setTextColor(Color.WHITE); inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI }
        content.addView(edit, LinearLayout.LayoutParams(-1, -2))
        row("Save" to { prefs.edit().putString("server", edit.text.toString().trim()).apply(); Vlog.ok("server set to ${edit.text}") },
            "Test" to { val a = edit.text.toString().trim(); Thread { Vlog.info("server $a: ${ServerSink.ping(a)}") }.start() })
        text("Next steps from the server: ${if (prefs.getBoolean("jobs", true)) "ON - each one is shown here and only runs when you tap Run" else "off"}")
        row("Turn ${if (prefs.getBoolean("jobs", true)) "off" else "on"}" to { prefs.edit().putBoolean("jobs", !prefs.getBoolean("jobs", true)).apply(); showSetup() },
            "Forget seen steps" to { prefs.edit().remove("jobsSeen").apply(); Vlog.ok("seen-steps list cleared") })
        text("USB stick: ${prefs.getString("usbTree", null) ?: "not chosen"}")
        row("Pick USB folder" to { runCatching { startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT_TREE), 9) }.onFailure { Vlog.fail("no folder picker: ${Vlog.why(it)}") } })
        text("Tip: plug the stick in, press 'Pick USB folder', choose the stick (top-left menu if needed), then 'Use this folder'.")
    }

    @Deprecated("plain Activity API")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == 9 && resultCode == RESULT_OK && data?.data != null) {
            val u = data.data!!
            runCatching { contentResolver.takePersistableUriPermission(u, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION) }
            prefs.edit().putString("usbTree", u.toString()).apply()
            Vlog.ok("USB folder chosen: $u"); showSetup()
        }
        if (requestCode == 7) { if (resultCode == RESULT_OK) startFirewall() else Vlog.fail("firewall permission refused") }
    }

    /**
     * Asks Android for every permission an app is allowed to ask for, straight away, so no job trips up later.
     * (Higher powers than these only come from the unit's platform key or root - the toolkit uses those
     * automatically when they're there, and the log says when they aren't.)
     */
    private fun askForEverything() {
        if (Build.VERSION.SDK_INT < 23) return
        val wanted = packageManager.getPackageInfo(packageName, android.content.pm.PackageManager.GET_PERMISSIONS).requestedPermissions
            ?.filter { checkSelfPermission(it) != android.content.pm.PackageManager.PERMISSION_GRANTED }
            ?.filter { runCatching { packageManager.getPermissionInfo(it, 0).protectionLevel and android.content.pm.PermissionInfo.PROTECTION_MASK_BASE == android.content.pm.PermissionInfo.PROTECTION_DANGEROUS }.getOrDefault(false) }
            .orEmpty()
        if (wanted.isNotEmpty()) { Vlog.info("asking for: ${wanted.joinToString { it.substringAfterLast('.') }} - tap Allow on each"); requestPermissions(wanted.toTypedArray(), 1) }
        val pm = getSystemService(POWER_SERVICE) as android.os.PowerManager
        if (!pm.isIgnoringBatteryOptimizations(packageName)) runCatching {
            Vlog.info("asking to never be paused by battery saving (long copies need this) - tap Allow")
            startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName")))
        }.onFailure { Vlog.info("battery-saving exemption not available here: ${Vlog.why(it)}") }
        if (Build.VERSION.SDK_INT >= 26 && !packageManager.canRequestPackageInstalls() && !prefs.getBoolean("askedInstall", false)) {
            prefs.edit().putBoolean("askedInstall", true).apply()
            main.postDelayed({ runCatching {
                Vlog.info("allow 'install unknown apps' for the toolkit so it can update itself - switch it on, then press Back")
                startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:$packageName")))
            } }, 4000)
        }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        permissions.forEachIndexed { i, p -> if (grantResults.getOrNull(i) == android.content.pm.PackageManager.PERMISSION_GRANTED) Vlog.ok("granted ${p.substringAfterLast('.')}") else Vlog.fail("refused ${p.substringAfterLast('.')}") }
    }

    // ------------------------------------------------------------------ automatic first look + next steps

    /**
     * Once per new version: a read-only first look (power check, signing keys, full report, log) sent to the
     * server, so Claude can see everything straight away. Nothing on the unit is changed by this.
     */
    private fun autoRun() {
        val build = Updater.myBuild(this)
        if (prefs.getInt("autoRanBuild", -1) >= 0) {
            // One first look is enough: updates no longer start another 10-40 min upload (it flattened the battery).
            Vlog.info("first look already sent (Send everything tab to send again)"); return
        }
        Vlog.info("In 15 seconds: the full first look starts and sends everything to the server: self-test, signing keys, full report, " +
            "every app's APK, every readable system file, partition images (if root), then tries to switch on ADB over WiFi " +
            "so the next stages can be done from the server without going to the car. Takes 10-40 min - keep the engine running " +
            "or the unit powered. Press Stop to skip.")
        main.postDelayed({
            if (Task.cancelled) { Task.cancelled = false; Vlog.info("first look skipped"); return@postDelayed }
            runJob("First look") {
                val s = sink("firstlook") ?: return@runJob
                Actions.selfTest(this, s)
                Facts.fullReport(this, s)
                s.putText("toolkit-log.txt", Vlog.all())
                Vlog.step("first look 2/4: every app's APK")
                Copier.apks(this, s)
                s.putText("toolkit-log.txt", Vlog.all())
                Vlog.step("first look 3/4: every readable system file")
                Copier.systemFiles(s)
                if (Priv.suPath != null) Copier.partitions(s)
                s.putText("toolkit-log.txt", Vlog.all())
                Vlog.step("first look 4/4: ADB over WiFi (so the rest can be done from the server)")
                Adb.wifiOn(this)
                s.putText("summary-after-adb.txt", Facts.summary(this))
                s.putText("toolkit-log.txt", Vlog.all())
                prefs.edit().putInt("autoRanBuild", build).apply()
                Vlog.ok("first look sent. Tell Claude it's done.")
                main.post { showOverview() }
            }
        }, 15000)
    }

    /** What to do next, worked out from what the unit turned out to support. Each is one tap and asks first. */
    private fun nextSteps() {
        val key = Priv.platformKey(this)
        val root = Priv.suPath != null
        val sys = Updater.isSystemFlavor(this)
        val sysInstalled = Updater.installed(this, "uk.samfox.fiestaprobe.sys")
        text("NEXT STEPS (worked out from this unit)", color = accent)
        when {
            key && !sys && !sysInstalled -> {
                text("✓ The unit uses the public AOSP key, like your MG4. Install the SYSTEM build to unlock full control (app removal, ADB, settings).")
                row("Install SYSTEM build" to { confirm("Install the SYSTEM build?", "Downloads it from GitHub and installs it next to this one.") { runJob("Install SYSTEM") { Actions.run(this, "install-system", null) } } })
            }
            key && !sys && sysInstalled -> {
                text("✓ SYSTEM build is installed. Open it (\"Fiesta Toolkit (system)\") for full control.")
                row("Open SYSTEM build" to { runCatching { startActivity(packageManager.getLaunchIntentForPackage("uk.samfox.fiestaprobe.sys")) }.onFailure { Vlog.fail(Vlog.why(it)) } })
            }
            key || sys || root -> text("✓ ${if (sys) "Running as the system user" else if (key) "Platform key matches" else "Root found"}: the Apps, ADB and Copy tabs can do everything. Suggested order: ADB → Turn on WiFi ADB; Apps → Disable all HIGH-risk; Firewall → Block all suggested.")
            else -> text("This unit uses its own private keys and has no root, so Android limits what any app can do. " +
                "What still works: the report, copying APKs/system files, the firewall (blocks apps' internet), and opening each app's page to disable it by hand. " +
                "Send the report and Claude will pick the next route (e.g. the K2401 firmware route) with you.")
        }
        row("Check for a newer toolkit" to { runJob("Update check") { Actions.run(this, "update", null) } })
    }

    private fun showKeys() {
        clear("Signing keys")
        text("Which key signed Android and each app. Apps signed with a PUBLIC key can be replaced or extended by us, like on the MG4. " +
            "(A private key can never be copied out of another app: APKs only contain the public half.)")
        row("Scan" to { runJob("Key scan") { val k = Keys.scan(this); main.post { clear("Signing keys"); text(k.text, mono = true); row("Send to server" to { runJob("Send keys") { sink("keys")?.putText("signing-keys.txt", k.text) } }) } } })
    }
}
