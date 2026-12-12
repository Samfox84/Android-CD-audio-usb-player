package uk.samfox.fiestaprobe

import android.content.Context
import android.os.SystemClock
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Does the unit really switch off when the car is off, or just sleep (draining the battery)?
 *
 * Android counts two clocks: time awake, and time including deep sleep. If the unit has been "asleep"
 * for hours without a new boot, it's sleeping, not switching off. Every real boot is recorded by the
 * toolkit (BootReceiver), so the boot history shows how often it truly powered off.
 * Many of these units have a "sleep time" / "ACC off delay" in Factory settings (code 16176699).
 */
object Power {
    private val fmt = SimpleDateFormat("EEE d MMM HH:mm", Locale.UK)

    fun recordBoot(ctx: Context) {
        val p = ctx.getSharedPreferences("power", Context.MODE_PRIVATE)
        val bootAt = System.currentTimeMillis() - SystemClock.elapsedRealtime()
        val list = (p.getString("boots", "") ?: "").split(',').filter { it.isNotBlank() }.toMutableList()
        // Same boot seen again (within 2 minutes) isn't a new boot
        if (list.lastOrNull()?.toLongOrNull()?.let { kotlin.math.abs(it - bootAt) < 120_000 } == true) return
        list.add(bootAt.toString())
        p.edit().putString("boots", list.takeLast(60).joinToString(",")).apply()
    }

    private fun dur(ms: Long): String {
        val m = ms / 60000
        return if (m < 60) "${m} min" else if (m < 1440) "${m / 60} h ${m % 60} min" else "${m / 1440} days ${(m % 1440) / 60} h"
    }

    fun report(ctx: Context): String {
        recordBoot(ctx)
        val since = SystemClock.elapsedRealtime()
        val awake = SystemClock.uptimeMillis()
        val slept = since - awake
        val boots = (ctx.getSharedPreferences("power", Context.MODE_PRIVATE).getString("boots", "") ?: "")
            .split(',').mapNotNull { it.toLongOrNull() }
        val verdict = when {
            slept > 30 * 60_000 -> "SLEEPING, NOT SWITCHING OFF: since the last real start it has spent ${dur(slept)} in deep sleep. " +
                "While asleep it still draws power from the car battery. Look for 'sleep time' / 'ACC off' / 'standby' in Factory settings (16176699) and set it to off / 0."
            since > 12 * 3600_000 -> "Running ${dur(since)} without a restart, with little sleep: it may be staying on. Check after the car has been off overnight."
            else -> "Looks fine so far: last real start ${dur(since)} ago, with ${dur(slept)} of sleep. Check again after the car has been off overnight."
        }
        return buildString {
            appendLine("POWER / SLEEP CHECK")
            appendLine(" Last real start: ${fmt.format(Date(System.currentTimeMillis() - since))} (${dur(since)} ago)")
            appendLine(" Time awake: ${dur(awake)} · time in deep sleep: ${dur(slept)}")
            appendLine(" >>> $verdict")
            appendLine(" Real starts recorded by the toolkit (${boots.size}): " + boots.takeLast(10).joinToString(" | ") { fmt.format(Date(it)) })
        }
    }

    /** Raw evidence for the report: sleep-related properties, wake locks, power supply, suspend stats. */
    fun raw(): String = listOf(
        "getprop | grep -iE 'sleep|acc|standby|suspend|fastboot|quickboot|power|mcu|ill|battery|volt'",
        "cat /sys/power/state /sys/power/mem_sleep /sys/power/wakeup_count 2>&1",
        "cat /sys/kernel/debug/suspend_stats 2>&1 | head -40",
        "cat /proc/wakelocks 2>&1 | head -40; cat /sys/power/wake_lock 2>&1",
        "for f in /sys/class/power_supply/*/*; do [ -f \$f ] && echo \"\$f = \$(cat \$f 2>/dev/null | head -1)\"; done 2>&1 | head -80",
        "dumpsys power 2>&1 | head -120",
        "dumpsys alarm 2>&1 | head -60",
    ).joinToString("\n\n") { "$ $it\n" + Priv.sh(it, 30).out }
}
