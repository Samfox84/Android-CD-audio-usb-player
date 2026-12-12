package uk.samfox.fiestaprobe

import android.content.Context
import android.content.pm.PackageManager
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * Everything that needs extra power, tried in the safest order, each attempt logged with its result:
 *  1. normal Android APIs, 2. platform-key permissions (if the unit uses the public AOSP key),
 *  3. the system user (SYSTEM build), 4. root (su), if the firmware has it.
 */
object Priv {
    fun has(ctx: Context, perm: String) = ctx.checkSelfPermission(perm) == PackageManager.PERMISSION_GRANTED
    fun platformKey(ctx: Context) = has(ctx, "android.permission.WRITE_SECURE_SETTINGS")
    fun isSystemUser() = android.os.Process.myUid() == 1000

    fun prop(k: String): String = runCatching {
        Class.forName("android.os.SystemProperties").getMethod("get", String::class.java).invoke(null, k) as String
    }.getOrDefault("")

    /** Sets a system property. Logs and returns true on success. */
    fun setProp(k: String, v: String): Boolean {
        val r = runCatching {
            Class.forName("android.os.SystemProperties").getMethod("set", String::class.java, String::class.java).invoke(null, k, v)
        }
        return if (r.isSuccess && prop(k) == v) { Vlog.ok("setprop $k=$v"); true } else {
            Vlog.fail("setprop $k=$v — " + (r.exceptionOrNull()?.let { Vlog.why(it) } ?: "value didn't stick (SELinux blocks it for this app)"))
            false
        }
    }

    val suPath: String? by lazy {
        listOf("/system/xbin/su", "/system/bin/su", "/sbin/su", "/su/bin/su", "/vendor/bin/su", "/system/sbin/su",
            "/debug_ramdisk/su", "/system/xbin/daemonsu").firstOrNull { File(it).exists() }
    }

    data class Res(val code: Int, val out: String) { val ok get() = code == 0 }

    /** Runs a command and returns its exit code and output (stdout + stderr). Never throws. */
    fun run(cmd: List<String>, timeoutSec: Long = 30): Res = try {
        val p = ProcessBuilder(cmd).redirectErrorStream(true).start()
        val out = StringBuilder()
        val t = Thread { runCatching { p.inputStream.bufferedReader().forEachLine { if (out.length < 4_000_000) out.appendLine(it) } } }
        t.start()
        if (!p.waitFor(timeoutSec, TimeUnit.SECONDS)) { p.destroy(); t.join(500); Res(-2, out.toString() + "\n(timed out after ${timeoutSec}s)") }
        else { t.join(2000); Res(p.exitValue(), out.toString()) }
    } catch (e: Throwable) { Res(-1, Vlog.why(e)) }

    fun sh(c: String, timeoutSec: Long = 30) = run(listOf("sh", "-c", c), timeoutSec)

    /** Runs a command as root, or returns null if this firmware has no su. */
    fun su(c: String, timeoutSec: Long = 60): Res? = suPath?.let { run(listOf(it, "-c", c), timeoutSec) }

    /** Tries a shell command normally, then as root. Logs every attempt. */
    fun tryCmd(label: String, c: String): Boolean {
        val r = sh(c)
        if (r.ok) { Vlog.ok("$label  [$c] ${r.out.trim().take(300)}"); return true }
        Vlog.fail("$label  [$c] exit ${r.code}: ${r.out.trim().take(300)}")
        val s = su(c) ?: run { Vlog.info("$label: no root (su) on this unit, can't retry as root"); return false }
        return if (s.ok) { Vlog.ok("$label as root: ${s.out.trim().take(300)}"); true }
        else { Vlog.fail("$label as root: exit ${s.code}: ${s.out.trim().take(300)}"); false }
    }

    /** Writes text into a /sys or /proc file, directly then via root. */
    fun writeSys(path: String, value: String): Boolean {
        val direct = runCatching { File(path).writeText(value) }
        if (direct.isSuccess) { Vlog.ok("wrote '$value' to $path"); return true }
        Vlog.fail("write $path — ${Vlog.why(direct.exceptionOrNull()!!)}")
        val s = su("echo '$value' > '$path'") ?: run { Vlog.info("no root to retry $path"); return false }
        return if (s.ok) { Vlog.ok("wrote $path as root"); true } else { Vlog.fail("as root: ${s.out.trim()}"); false }
    }

    // ---------------------------------------------------------------- app control

    fun setEnabled(ctx: Context, pkg: String, enable: Boolean): Boolean {
        Vlog.step((if (enable) "Enable " else "Disable ") + pkg)
        if (tryCmd("pm", if (enable) "pm enable $pkg" else "pm disable-user --user 0 $pkg")) return true
        val r = runCatching {
            ctx.packageManager.setApplicationEnabledSetting(pkg,
                if (enable) PackageManager.COMPONENT_ENABLED_STATE_DEFAULT else PackageManager.COMPONENT_ENABLED_STATE_DISABLED_USER, 0)
        }
        return if (r.isSuccess) { Vlog.ok("PackageManager: ${if (enable) "enabled" else "disabled"} $pkg"); true }
        else { Vlog.fail("PackageManager: ${Vlog.why(r.exceptionOrNull()!!)} — needs the platform key or root"); false }
    }

    fun forceStop(ctx: Context, pkg: String): Boolean {
        Vlog.step("Force-stop $pkg")
        if (tryCmd("am", "am force-stop $pkg")) return true
        val r = runCatching {
            val am = ctx.getSystemService(Context.ACTIVITY_SERVICE)
            am.javaClass.getMethod("forceStopPackage", String::class.java).invoke(am, pkg)
        }
        return if (r.isSuccess) { Vlog.ok("ActivityManager.forceStopPackage $pkg"); true }
        else { Vlog.fail("forceStopPackage: ${Vlog.why(r.exceptionOrNull()!!)}"); false }
    }

    /** Removes an app for the user (system apps come back after a factory reset; data is kept with -k). */
    fun uninstall(ctx: Context, pkg: String): Boolean {
        Vlog.step("Uninstall $pkg (for user 0, keeps a copy in the firmware)")
        return tryCmd("pm", "pm uninstall -k --user 0 $pkg")
    }

    fun reinstall(pkg: String): Boolean {
        Vlog.step("Restore $pkg")
        return tryCmd("pm", "cmd package install-existing $pkg")
    }
}
