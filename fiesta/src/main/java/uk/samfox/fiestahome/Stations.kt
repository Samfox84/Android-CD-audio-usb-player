package uk.samfox.fiestahome

import android.content.Context
import java.util.Locale

/**
 * Georgia's favourite stations. Starts with the most popular FM stations around London and Essex, so
 * nobody has to hunt around the dial. Long-press a station on the Stations screen to swap it for the one
 * playing now, or to remove it.
 *
 * KISS isn't here: it left FM in London in September 2024 and is digital-only now. Hits Radio took over
 * its 100.0 frequency.
 */
object Stations {
    data class Station(val name: String, val mhz: Double) {
        val label get() = String.format(Locale.UK, "%.1f", mhz)
    }

    val DEFAULTS = listOf(
        Station("Heart", 106.2),
        Station("Capital", 95.8),
        Station("Hits Radio", 100.0),
        Station("Magic", 105.4),
        Station("Smooth", 102.2),
        Station("BBC Radio 1", 98.8),
        Station("BBC Radio 2", 89.1),
        Station("Greatest Hits", 105.8),
        Station("Radio X", 104.9),
        Station("Classic FM", 100.9),
        Station("LBC", 97.3),
        Station("BBC London", 94.9),
    )

    private fun prefs(ctx: Context) = ctx.getSharedPreferences("home", Context.MODE_PRIVATE)

    fun load(ctx: Context): List<Station> {
        val raw = prefs(ctx).getString("favourites", null) ?: return DEFAULTS
        return raw.split(';').mapNotNull { e ->
            val i = e.lastIndexOf('|'); if (i <= 0) return@mapNotNull null
            e.substring(i + 1).toDoubleOrNull()?.let { Station(e.substring(0, i), it) }
        }
    }

    fun save(ctx: Context, list: List<Station>) {
        prefs(ctx).edit().putString("favourites", list.joinToString(";") { "${it.name.replace(";", " ").replace("|", " ")}|${it.mhz}" }).apply()
    }

    /** The next / previous favourite after the given frequency (wraps round). */
    fun step(list: List<Station>, now: Double?, next: Boolean): Station? {
        if (list.isEmpty()) return null
        val i = list.indexOfFirst { now != null && Math.abs(it.mhz - now) < 0.05 }
        if (i < 0) return if (next) list.first() else list.last()
        return list[(i + (if (next) 1 else -1) + list.size) % list.size]
    }
}
