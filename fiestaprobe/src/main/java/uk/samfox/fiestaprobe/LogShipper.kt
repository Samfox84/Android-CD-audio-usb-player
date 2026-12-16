package uk.samfox.fiestaprobe

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.IBinder
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Always-on log recorder.
 *
 * From the moment the unit starts (BootReceiver) it records everything the system logs (logcat: main, system,
 * crash, events) plus the kernel's messages every few minutes, into files on the unit. Logcat keeps what
 * happened since start-up, so the first file includes the start-up itself.
 *
 * Whenever the home server can be reached (home WiFi), it sends every file it hasn't sent yet - including
 * everything recorded while the car was out of WiFi - into one folder per start-up on the server:
 *   ~/fiesta-dump/autolog-<date-time of start-up>/part-0001.txt, part-0002.txt, ... kernel-<time>.txt
 * The file being written is re-sent every 30 seconds, so the server is never more than ~30 s behind.
 *
 * Nothing to press. It only ever sends logs; it never runs anything from the server.
 * Storage: keeps at most ~40 MB on the unit (oldest already-sent files go first).
 */
class LogShipper : Service() {

    companion object {
        private const val PART_BYTES = 400 * 1024L
        private const val KEEP_BYTES = 40L * 1024 * 1024
        @Volatile private var running = false

        fun start(ctx: Context) {
            val i = Intent(ctx, LogShipper::class.java)
            runCatching { if (Build.VERSION.SDK_INT >= 26) ctx.startForegroundService(i) else ctx.startService(i) }
        }
    }

    private lateinit var dir: File
    private lateinit var session: String
    private var part = 0
    private var out: FileOutputStream? = null
    private var current: File? = null
    private var proc: Process? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        startForeground(41, note())
        ReverseGuard.start(this) // reverse camera safety net (independent of Fiesta Home)
        // Every start-up: ask Fiesta Helper to put the car settings back (after NWD's own start-up)
        android.os.Handler(mainLooper).postDelayed({ AutoUpdate.pokeHelper(this) }, 10_000)
        android.os.Handler(mainLooper).postDelayed({ AutoUpdate.pokeHelper(this) }, 40_000)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (running) return START_STICKY
        running = true
        // Name this start-up by when the unit actually booted (not when we started)
        val bootTime = System.currentTimeMillis() - android.os.SystemClock.elapsedRealtime()
        session = "autolog-" + SimpleDateFormat("yyyyMMdd-HHmmss", Locale.UK).format(Date(bootTime))
        dir = File(filesDir, "autolog/$session").apply { mkdirs() }
        part = (dir.listFiles()?.count { it.name.startsWith("part-") } ?: 0)
        Thread({ capture() }, "log-capture").apply { isDaemon = true; start() }
        Thread({ kernelLoop() }, "log-kernel").apply { isDaemon = true; start() }
        Thread({ uploadLoop() }, "log-upload").apply { isDaemon = true; start() }
        return START_STICKY
    }

    override fun onDestroy() {
        running = false
        runCatching { proc?.destroy() }
        runCatching { out?.close() }
        super.onDestroy()
    }

    private fun note(): Notification {
        if (Build.VERSION.SDK_INT >= 26) {
            (getSystemService(NOTIFICATION_SERVICE) as NotificationManager)
                .createNotificationChannel(NotificationChannel("logs", "Log recorder", NotificationManager.IMPORTANCE_MIN))
        }
        val b = if (Build.VERSION.SDK_INT >= 26) Notification.Builder(this, "logs") else Notification.Builder(this)
        return b.setContentTitle("Fiesta Toolkit").setContentText("Recording logs for the home server")
            .setSmallIcon(android.R.drawable.stat_sys_upload_done).setOngoing(true).build()
    }

    @Synchronized private fun newPart() {
        runCatching { out?.close() }
        part++
        current = File(dir, "part-%04d.txt".format(part))
        out = FileOutputStream(current!!, true)
    }

    @Synchronized private fun write(line: String) {
        if (out == null || (current?.length() ?: 0) > PART_BYTES) newPart()
        runCatching { out!!.write((line + "\n").toByteArray()) }
    }

    /** logcat -v time, following live; starts with everything already in the buffer (i.e. since start-up). */
    private fun capture() {
        while (running) {
            runCatching {
                write("==== log recorder started ${Date()} (uptime ${android.os.SystemClock.elapsedRealtime() / 1000}s) ====")
                val p = ProcessBuilder("logcat", "-v", "time", "-b", "main", "-b", "system", "-b", "crash", "-b", "events")
                    .redirectErrorStream(true).start()
                proc = p
                p.inputStream.bufferedReader().useLines { lines -> lines.forEach { if (!running) return@runCatching; write(it) } }
            }
            Thread.sleep(3000) // logcat ended (shouldn't): start it again
        }
    }

    /** Kernel messages (USB, CD drive, power) every 3 minutes, only when they've changed. */
    private fun kernelLoop() {
        var last = ""
        while (running) {
            runCatching {
                val k = Priv.sh("dmesg 2>&1 | tail -300").out
                val tail = k.takeLast(2000)
                if (tail != last) {
                    last = tail
                    File(dir, "kernel-" + SimpleDateFormat("HHmmss", Locale.UK).format(Date()) + ".txt").writeText(k)
                }
            }
            Thread.sleep(180_000)
        }
    }

    /** Every 30 s: if the server answers, send every file it hasn't got (all start-ups), plus the live file. */
    private fun uploadLoop() {
        val prefs = getSharedPreferences("toolkit", MODE_PRIVATE)
        var reachable = false
        while (running) {
            runCatching {
                val host = prefs.getString("server", "192.168.1.199:18770").orEmpty().ifBlank { "192.168.1.199:18770" }
                val up = ServerSink.ping(host).startsWith("fiesta")
                if (up && !reachable) AutoUpdate.onReachedWifi(this) // just reached home WiFi: check for updates now
                reachable = up
                if (up) {
                    // On the home WiFi: keep all the Fiesta apps on the newest version (checked before the
                    // logs go up, because home WiFi may only be there for the 2-minute start-up window)
                    AutoUpdate.maybe(this)
                    val root = File(filesDir, "autolog")
                    for (sdir in root.listFiles()?.sortedBy { it.name } ?: emptyList()) {
                        val sink = ServerSink(host, sdir.name)
                        val files = sdir.listFiles()?.filter { it.isFile && !it.name.endsWith(".sent") }?.sortedBy { it.name } ?: continue
                        for (f in files) {
                            val live = f == current
                            f.inputStream().use { sink.put(f.name, it, f.length()) {} }
                            // Mark finished files as sent (the live one is re-sent next time as it grows)
                            if (!live) f.renameTo(File(sdir, f.name + ".sent"))
                        }
                    }
                }
                trim()
            }
            Thread.sleep(10_000)
        }
    }

    /** Keep the unit's copy under ~40 MB: delete the oldest files that are already on the server. */
    private fun trim() {
        val all = File(filesDir, "autolog").walkTopDown().filter { it.isFile }.sortedBy { it.lastModified() }.toMutableList()
        var total = all.sumOf { it.length() }
        for (f in all) {
            if (total <= KEEP_BYTES) break
            if (f.name.endsWith(".sent")) { total -= f.length(); f.delete() }
        }
        File(filesDir, "autolog").listFiles()?.forEach { if (it.isDirectory && it.list()?.isEmpty() == true && it != dir) it.delete() }
    }
}
