package uk.samfox.fiestacd

import android.os.Handler
import android.os.Looper

/** What the CD player is doing right now. The service writes it; the home screen shows it. */
object CdState {
    enum class Status { NO_DRIVE, WAITING_PERMISSION, NO_DISC, LOADING, READY, PLAYING, PAUSED, ERROR }

    @Volatile var status: Status = Status.NO_DRIVE
    @Volatile var trackCount: Int = 0
    @Volatile var track: Int = 0
    /** Seconds into the current track */
    @Volatile var positionSec: Int = 0
    @Volatile var trackLengthSec: Int = 0
    @Volatile var message: String = ""
    /** Fiesta: the drive keeps dropping out the way it does without enough power (lighter charger unplugged / engine off). */
    @Volatile var lowPower: Boolean = false
    const val LOW_POWER_TEXT = "Plug in the lighter-socket charger to play CDs"

    private val main = Handler(Looper.getMainLooper())
    private val listeners = LinkedHashSet<() -> Unit>()

    fun addListener(l: () -> Unit) { synchronized(listeners) { listeners.add(l) } }
    fun removeListener(l: () -> Unit) { synchronized(listeners) { listeners.remove(l) } }

    fun changed() {
        val copy = synchronized(listeners) { listeners.toList() }
        main.post { copy.forEach { it() } }
    }

    /** One short line for the CD panel on the home screen */
    fun shortText(): String = if (lowPower) "Plug in lighter charger" else when (status) {
        Status.NO_DRIVE -> "No CD drive"
        Status.WAITING_PERMISSION -> "Allow the CD drive"
        Status.NO_DISC -> "No disc"
        Status.LOADING -> message.takeIf { it.startsWith("CD drive is waking") } ?: "Reading disc…"
        Status.READY -> "$trackCount tracks"
        Status.PLAYING -> "Track $track of $trackCount"
        Status.PAUSED -> "Paused · Track $track"
        Status.ERROR -> message.ifBlank { "CD problem" }
    }

    fun timeText(): String {
        fun mmss(s: Int) = "%d:%02d".format(s / 60, s % 60)
        return if (trackLengthSec > 0) "${mmss(positionSec)} / ${mmss(trackLengthSec)}" else ""
    }
}
