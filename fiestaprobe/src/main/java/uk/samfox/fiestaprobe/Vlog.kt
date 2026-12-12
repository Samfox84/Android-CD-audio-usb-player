package uk.samfox.fiestaprobe

import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * The verbose log. Every step the toolkit takes is written here with a time, a marker and the reason,
 * shown live on screen, kept in a file, and sent along with every report.
 *   ▶ starting a step   ✓ worked   ✗ failed (with why)   ! warning   · detail
 */
object Vlog {
    private val lines = ArrayList<String>()
    private val fmt = SimpleDateFormat("HH:mm:ss", Locale.UK)
    @Volatile var listener: ((String) -> Unit)? = null
    @Volatile var file: File? = null

    fun step(m: String) = add("▶", m)
    fun ok(m: String) = add("✓", m)
    fun fail(m: String) = add("✗", m)
    fun warn(m: String) = add("!", m)
    fun info(m: String) = add("·", m)

    /** Short, human reason for an exception, e.g. "SecurityException: needs WRITE_SECURE_SETTINGS". */
    fun why(t: Throwable): String {
        val c = if (t is java.lang.reflect.InvocationTargetException && t.targetException != null) t.targetException else t
        return "${c.javaClass.simpleName}: ${c.message ?: "(no message)"}"
    }

    @Synchronized private fun add(mark: String, m: String) {
        val l = "${fmt.format(Date())} $mark $m"
        lines.add(l)
        if (lines.size > 20000) lines.subList(0, 5000).clear()
        runCatching { file?.appendText(l + "\n") }
        listener?.invoke(l)
    }

    @Synchronized fun all(): String = lines.joinToString("\n")
}

/** Progress for long jobs, shown as a bar plus "x of y" so nothing ever looks frozen. */
object Progress {
    @Volatile var listener: ((label: String, done: Long, total: Long) -> Unit)? = null
    fun set(label: String, done: Long, total: Long) { listener?.invoke(label, done, total) }
    fun clear() = set("", 0, 0)
}

fun human(bytes: Long): String = when {
    bytes < 0 -> "?"
    bytes < 1024 -> "$bytes B"
    bytes < 1048576 -> String.format(Locale.UK, "%.1f KB", bytes / 1024.0)
    bytes < 1073741824 -> String.format(Locale.UK, "%.1f MB", bytes / 1048576.0)
    else -> String.format(Locale.UK, "%.2f GB", bytes / 1073741824.0)
}
