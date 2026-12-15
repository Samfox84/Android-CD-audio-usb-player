package uk.samfox.fiestaprobe

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.VpnService
import android.os.Build
import android.os.ParcelFileDescriptor
import java.io.FileInputStream

/**
 * A no-root firewall: Android's VPN feature is used to catch the internet traffic of the apps you block
 * and throw it away. Only the chosen apps go through it; everything else (CarPlay, your apps, the home
 * network) is untouched. Local/home-network addresses are never captured.
 */
class FirewallVpn : VpnService() {
    companion object {
        const val PREFS = "firewall"
        private var tun: ParcelFileDescriptor? = null
        @Volatile var dropped = 0L
        @Volatile var active = false

        fun blocked(ctx: Context): Set<String> = ctx.getSharedPreferences(PREFS, MODE_PRIVATE).getStringSet("blocked", emptySet()) ?: emptySet()
        fun setBlocked(ctx: Context, pkg: String, block: Boolean) {
            val s = blocked(ctx).toMutableSet()
            if (block) s.add(pkg) else s.remove(pkg)
            ctx.getSharedPreferences(PREFS, MODE_PRIVATE).edit().putStringSet("blocked", s).apply()
            Vlog.info("firewall list: ${if (block) "added" else "removed"} $pkg (${s.size} blocked)")
        }
        fun wanted(ctx: Context) = ctx.getSharedPreferences(PREFS, MODE_PRIVATE).getBoolean("on", false)
        fun setWanted(ctx: Context, on: Boolean) = ctx.getSharedPreferences(PREFS, MODE_PRIVATE).edit().putBoolean("on", on).apply()

        /** Public internet only: 0.0.0.0/0 minus 10/8, 172.16/12, 192.168/16 and multicast. */
        val PUBLIC_ROUTES = listOf("0.0.0.0/5", "8.0.0.0/7", "11.0.0.0/8", "12.0.0.0/6", "16.0.0.0/4", "32.0.0.0/3", "64.0.0.0/2",
            "128.0.0.0/3", "160.0.0.0/5", "168.0.0.0/6", "172.0.0.0/12", "172.32.0.0/11", "172.64.0.0/10", "172.128.0.0/9",
            "173.0.0.0/8", "174.0.0.0/7", "176.0.0.0/4", "192.0.0.0/9", "192.128.0.0/11", "192.160.0.0/13", "192.169.0.0/16",
            "192.170.0.0/15", "192.172.0.0/14", "192.176.0.0/12", "192.192.0.0/10", "193.0.0.0/8", "194.0.0.0/7",
            "196.0.0.0/6", "200.0.0.0/5", "208.0.0.0/4")

        fun start(ctx: Context) { ctx.startService(Intent(ctx, FirewallVpn::class.java)) }
        fun stop(ctx: Context) { ctx.startService(Intent(ctx, FirewallVpn::class.java).setAction("stop")) }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == "stop") { close(); stopSelf(); Vlog.ok("firewall stopped"); return START_NOT_STICKY }
        val list = blocked(this)
        if (list.isEmpty()) { Vlog.warn("firewall: nothing on the block list, not starting"); stopSelf(); return START_NOT_STICKY }
        close()
        Vlog.step("firewall: starting for ${list.size} app(s)")
        val b = Builder().setSession("Fiesta firewall").addAddress("10.231.0.1", 32).setMtu(1500)
        PUBLIC_ROUTES.forEach { b.addRoute(it.substringBefore('/'), it.substringAfter('/').toInt()) }
        runCatching { b.addAddress("fd00:231::1", 128); b.addRoute("2000::", 3) }
        var n = 0
        for (p in list) runCatching { b.addAllowedApplication(p); n++ }.onFailure { Vlog.fail("firewall: can't add $p (${Vlog.why(it)})") }
        if (n == 0) { Vlog.fail("firewall: none of the apps could be added - not starting (it would block everything)"); stopSelf(); return START_NOT_STICKY }
        tun = runCatching { b.establish() }.getOrElse { Vlog.fail("firewall: Android refused the VPN: ${Vlog.why(it)} (press Start in the Firewall tab to allow it)"); null }
        val fd = tun ?: run { stopSelf(); return START_NOT_STICKY }
        active = true
        Vlog.ok("firewall ON: internet cut for $n app(s); home network still allowed")
        runCatching { if (Build.VERSION.SDK_INT >= 26) startForeground(7, note()) }
        Thread {
            val buf = ByteArray(32767)
            val input = FileInputStream(fd.fileDescriptor)
            while (active) {
                val r = runCatching { input.read(buf) }.getOrDefault(-1)
                if (r < 0) break
                dropped++
            }
        }.apply { name = "fw-drop"; isDaemon = true; start() }
        return START_STICKY
    }

    private fun note(): Notification {
        val nm = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= 26) nm.createNotificationChannel(NotificationChannel("fw", "Firewall", NotificationManager.IMPORTANCE_MIN))
        val open = PendingIntent.getActivity(this, 0, Intent(this, ToolkitActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        @Suppress("DEPRECATION")
        val b = if (Build.VERSION.SDK_INT >= 26) Notification.Builder(this, "fw") else Notification.Builder(this)
        return b.setSmallIcon(android.R.drawable.ic_lock_lock).setContentTitle("Fiesta firewall on").setContentIntent(open).build()
    }

    private fun close() { active = false; runCatching { tun?.close() }; tun = null }
    override fun onRevoke() { Vlog.warn("firewall: Android turned the VPN off (another VPN started, or permission removed)"); close(); super.onRevoke() }
    override fun onDestroy() { close(); super.onDestroy() }
}

/** Starts the firewall again after the unit boots, if it was on. */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        if (intent.action == Intent.ACTION_MY_PACKAGE_REPLACED) {
            // The Toolkit just updated itself: start the log recorder again and reopen it if it was on screen
            LogShipper.start(ctx)
            AutoUpdate.afterSelfUpdate(ctx)
            return
        }
        runCatching { Power.recordBoot(ctx) }
        // Always-on log recorder: everything from start-up, sent to the server whenever it's reachable
        LogShipper.start(ctx)
        // Start-up app: make NWD open Fiesta Home first (stops the old launcher fighting it at start-up).
        // Applied automatically unless "Undo" was pressed on the Fiesta set-up tab.
        if (ctx.getSharedPreferences("toolkit", Context.MODE_PRIVATE).getBoolean("bootAppAuto", true)) {
            val mode = runCatching { android.provider.Settings.System.getString(ctx.contentResolver, "new_resume_source_mode") }.getOrNull()
            if (mode != "3") Thread { runCatching { CarSetup.bootToFiestaHome(ctx, true) } }.start()
        }
        if (FirewallVpn.wanted(ctx) && VpnService.prepare(ctx) == null) runCatching { FirewallVpn.start(ctx) }
    }
}
