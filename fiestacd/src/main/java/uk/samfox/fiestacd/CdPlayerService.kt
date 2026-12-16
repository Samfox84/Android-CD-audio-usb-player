package uk.samfox.fiestacd

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.media.MediaMetadata
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.util.Log
import uk.samfox.fiestacd.usb.ScsiException
import uk.samfox.fiestacd.usb.TocTrack
import uk.samfox.fiestacd.usb.UsbScsiDrive
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.TimeUnit

/**
 * Plays audio CDs from a USB drive, in the background, so CarPlay can stay on screen.
 * - A disc going in starts playing on its own (and resumes where it left off for the same disc).
 * - Audio focus: pauses for other music, ducks for sat-nav voice, pauses for calls.
 * - MediaSession: steering-wheel / media buttons (play, pause, next, previous).
 */
class CdPlayerService : Service() {

    companion object {
        private const val TAG = "MgCd"
        const val ACTION_TOGGLE = "uk.samfox.fiestacd.TOGGLE"
        const val ACTION_PLAY = "uk.samfox.fiestacd.PLAY"
        const val ACTION_PAUSE = "uk.samfox.fiestacd.PAUSE"
        const val ACTION_NEXT = "uk.samfox.fiestacd.NEXT"
        const val ACTION_PREV = "uk.samfox.fiestacd.PREV"
        const val ACTION_EJECT = "uk.samfox.fiestacd.EJECT"
        const val ACTION_RESCAN = "uk.samfox.fiestacd.RESCAN"
        private const val ACTION_USB_PERMISSION = "uk.samfox.fiestacd.USB_PERMISSION"
        private const val CHANNEL = "cd"
        private const val NOTE_ID = 1

        private const val SECTOR = 2352
        private const val SECTORS_PER_CHUNK = 25 // ~0.33 s of audio per read
        private const val BUFFER_CHUNKS = 45 // ~15 s read ahead (anti-skip)
        private const val SECTORS_PER_SECOND = 75

        fun send(ctx: Context, action: String) {
            val i = Intent(ctx, CdPlayerService::class.java).setAction(action)
            if (Build.VERSION.SDK_INT >= 26) ctx.startForegroundService(i) else ctx.startService(i)
        }
    }

    private class Chunk(val lba: Int, val data: ByteArray, val generation: Int)

    private lateinit var usb: UsbManager
    private lateinit var audio: AudioManager
    private lateinit var session: MediaSession
    private var wakeLock: PowerManager.WakeLock? = null

    @Volatile private var drive: UsbScsiDrive? = null
    @Volatile private var tracks: List<TocTrack> = emptyList()
    @Volatile private var discId: String = ""
    @Volatile private var permissionAsked = false

    // Playback
    @Volatile private var running = true
    @Volatile private var wantPlay = false
    @Volatile private var generation = 0
    @Volatile private var readLba = 0
    @Volatile private var playedLba = 0
    @Volatile private var endLba = 0
    @Volatile private var duckVolume = 1f
    @Volatile private var resumeAfterTransientLoss = false
    private val queue = ArrayBlockingQueue<Chunk>(BUFFER_CHUNKS)
    @Suppress("PLATFORM_CLASS_MAPPED_TO_KOTLIN")
    private val lock: java.lang.Object = java.lang.Object()
    private var track: AudioTrack? = null
    private var readerThread: Thread? = null
    private var writerThread: Thread? = null
    private var pollThread: Thread? = null

    // ---------------------------------------------------------------- lifecycle

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        usb = getSystemService(Context.USB_SERVICE) as UsbManager
        audio = getSystemService(Context.AUDIO_SERVICE) as AudioManager
        startForeground(NOTE_ID, buildNotification())
        wakeLock = (getSystemService(Context.POWER_SERVICE) as PowerManager)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "MgCd:cd")

        val f = IntentFilter().apply {
            addAction(UsbManager.ACTION_USB_DEVICE_ATTACHED)
            addAction(UsbManager.ACTION_USB_DEVICE_DETACHED)
            addAction(ACTION_USB_PERMISSION)
        }
        registerReceiver(usbReceiver, f)

        session = MediaSession(this, "MgCd").apply {
            @Suppress("DEPRECATION")
            setFlags(MediaSession.FLAG_HANDLES_MEDIA_BUTTONS or MediaSession.FLAG_HANDLES_TRANSPORT_CONTROLS)
            setCallback(object : MediaSession.Callback() {
                override fun onPlay() = play()
                override fun onPause() = pause()
                override fun onStop() = pause()
                override fun onSkipToNext() = nextTrack()
                override fun onSkipToPrevious() = previousTrack()
            })
        }

        installSafety()
        CdState.addListener(stateToHome)
        Thread { Rivals.stop(this) }.start()
        startPolling()
        startWriter()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_TOGGLE -> if (wantPlay) pause() else play()
            ACTION_PLAY -> play()
            ACTION_PAUSE -> pause()
            ACTION_NEXT -> nextTrack()
            ACTION_PREV -> previousTrack()
            ACTION_EJECT -> Thread { eject() }.start()
            ACTION_RESCAN -> { synchronized(lock) { permissionAsked = false; lock.notifyAll() }; stateToHome() }
        }
        return START_STICKY
    }

    override fun onDestroy() {
        running = false
        saveResume()
        synchronized(lock) { lock.notifyAll() }
        runCatching { unregisterReceiver(usbReceiver) }
        stopReader()
        writerThread?.interrupt()
        pollThread?.interrupt()
        runCatching { track?.release() }
        session.release()
        @Suppress("DEPRECATION")
        audio.abandonAudioFocus(focusListener)
        drive?.close()
        if (wakeLock?.isHeld == true) wakeLock?.release()
        super.onDestroy()
    }

    // ---------------------------------------------------------------- USB drive

    private val usbReceiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            when (i.action) {
                UsbManager.ACTION_USB_DEVICE_DETACHED -> {
                    @Suppress("DEPRECATION")
                    val d = i.getParcelableExtra<UsbDevice>(UsbManager.EXTRA_DEVICE)
                    if (d != null && d.deviceName == drive?.deviceName) { detachedAt = System.currentTimeMillis(); Thread { driveLost("CD drive unplugged") }.start() }
                }
                UsbManager.ACTION_USB_DEVICE_ATTACHED -> {
                    // Dropping off and coming straight back is what the drive does when its power sags
                    if (System.currentTimeMillis() - detachedAt < 30000) powerTrouble("drive dropped off USB and came back")
                    synchronized(lock) { lock.notifyAll() }
                }
                else -> synchronized(lock) { lock.notifyAll() } // attached or permission answered: look again
            }
        }
    }

    // ---------------------------------------------------------------- Fiesta: power check
    //
    // A USB CD drive can't report its own voltage. But without the lighter-socket charger it shows clear
    // signs: it stops answering completely, or drops off USB and comes back. (A slow disc spinning up
    // answers "becoming ready" instead, so that isn't counted.) Two of these within 90 s = low power.
    // It clears as soon as the drive reads a disc properly again.

    private var detachedAt = 0L
    private val powerEvents = ArrayDeque<Long>()

    private fun powerTrouble(why: String) {
        val now = System.currentTimeMillis()
        synchronized(powerEvents) {
            powerEvents.addLast(now)
            while (powerEvents.isNotEmpty() && now - powerEvents.first() > 90000) powerEvents.removeFirst()
            Log.w(TAG, "power check: $why (${powerEvents.size} in 90 s)")
            if (powerEvents.size >= 2 && !CdState.lowPower) {
                Log.w(TAG, "power check: LOW POWER - asking for the lighter-socket charger")
                CdState.lowPower = true
                if (wantPlay) pause()
                CdState.changed()
                updateSession()
            }
        }
    }

    private fun powerOk() {
        if (!CdState.lowPower) return
        synchronized(powerEvents) { powerEvents.clear() }
        CdState.lowPower = false
        Log.i(TAG, "power check: drive reading properly again - power OK")
        CdState.changed()
    }

    /** Sends the player's state to Fiesta Home's CD panel (at most twice a second). */
    private var lastStateSent = 0L
    private var lastStateText = ""
    private val stateToHome: () -> Unit = {
        val text = CdState.shortText()
        val now = System.currentTimeMillis()
        if (text != lastStateText || now - lastStateSent > 500) {
            lastStateText = text; lastStateSent = now
            runCatching {
                sendBroadcast(Intent("uk.samfox.fiestacd.STATE").setPackage("uk.samfox.fiestahome")
                    .putExtra("text", text)
                    .putExtra("status", CdState.status.name)
                    .putExtra("track", CdState.track)
                    .putExtra("count", CdState.trackCount)
                    .putExtra("playing", CdState.status == CdState.Status.PLAYING)
                    .putExtra("lowPower", CdState.lowPower))
            }
        }
    }

    /**
     * Fail-safe: an unexpected error in one of the drive/reader/writer threads is logged and that thread
     * ends, instead of Android closing the whole CD player. The drive check loop restarts reading.
     */
    private fun installSafety() {
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { t, e ->
            if (t === android.os.Looper.getMainLooper().thread) previous?.uncaughtException(t, e)
            else Log.e(TAG, "kept running after an error in ${t.name}", e)
        }
    }

    private fun findDriveDevice(): UsbDevice? =
        usb.deviceList.values.firstOrNull { UsbScsiDrive.findInterface(it) != null }

    /** Background loop: finds the drive, asks permission once, notices discs going in and out. */
    private fun startPolling() {
        pollThread = Thread {
            while (running) {
                try {
                    pollOnce()
                } catch (e: Exception) {
                    Log.w(TAG, "poll", e)
                }
                synchronized(lock) { runCatching { lock.wait(1500) } }
            }
        }.apply { name = "cd-poll"; isDaemon = true; start() }
    }

    /**
     * Grants this app USB access without the system dialog, using the platform signature.
     * UsbManager.grantPermission(UsbDevice) is a system method guarded by MANAGE_USB (which a
     * platform-signed app holds); it isn't in the public SDK so it's called by reflection.
     * Returns true if the app has permission afterwards.
     */
    private fun tryGrantUsb(dev: android.hardware.usb.UsbDevice): Boolean {
        if (usb.hasPermission(dev)) return true
        return try {
            usb.javaClass.getMethod("grantPermission", android.hardware.usb.UsbDevice::class.java)
                .invoke(usb, dev)
            usb.hasPermission(dev)
        } catch (e: Throwable) {
            Log.w(TAG, "self-grant USB unavailable: ${e.javaClass.simpleName}")
            false
        }
    }

    /** Fiesta: how many times in a row the drive hasn't answered (it can be slow while it spins up). */
    private var notResponding = 0
    private var lostAt = 0L

    private fun pollOnce() {
        var d = drive
        if (d == null) {
            // After losing the drive, give it a few seconds to settle before grabbing it again
            if (System.currentTimeMillis() - lostAt < 1500) return
            val dev = findDriveDevice()
            if (dev == null) { setStatus(CdState.Status.NO_DRIVE); return }
            if (!usb.hasPermission(dev)) {
                // The MG head unit suppresses the system USB permission dialog, so as a
                // platform-signed app we grant ourselves access directly. The normal dialog is
                // kept only as a fallback for a non-platform install.
                if (!tryGrantUsb(dev) && !permissionAsked) {
                    permissionAsked = true
                    val pi = PendingIntent.getBroadcast(
                        this, 0, Intent(ACTION_USB_PERMISSION).setPackage(packageName),
                        if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0,
                    )
                    usb.requestPermission(dev, pi)
                }
                if (!usb.hasPermission(dev)) { setStatus(CdState.Status.WAITING_PERMISSION); return }
            }
            Rivals.stop(this)
            d = UsbScsiDrive.open(usb, dev)
            drive = d
            Log.i(TAG, "Opened drive ${d.name} - holding it")
        }
        // Fiesta: keep hold. Force-grab it again every check, so nothing else can take it.
        if (!d.reclaim()) Log.w(TAG, "couldn't re-grab the drive this time")
        // While playing, the reader notices problems itself; don't disturb the drive.
        if (wantPlay && tracks.isNotEmpty()) return
        val ready = try {
            d.testUnitReady(); notResponding = 0; if (CdState.message.startsWith("CD drive is waking")) CdState.message = ""; true
        } catch (e: ScsiException) {
            if (e.senseKey == -1) {
                // Fiesta: don't let go of the drive straight away. Letting go hands it back to the
                // unit's own USB-storage driver, which then fights us for it. Clear the jam and retry.
                notResponding++
                if (notResponding >= 6) { notResponding = 0; regrab(d); return }
                runCatching { d.recover() }
                CdState.message = "CD drive is waking up…"
                setStatus(CdState.Status.LOADING)
                return
            }
            notResponding = 0
            logSense(e)
            // Sense 2 / 04: "becoming ready" - the disc is still spinning up
            if (e.senseKey == 2 && e.asc == 0x04) { setStatus(CdState.Status.LOADING); return }
            false
        }
        if (!ready) {
            if (tracks.isNotEmpty()) { stopReader(); tracks = emptyList(); discId = "" }
            setStatus(CdState.Status.NO_DISC)
            return
        }
        if (tracks.isEmpty()) loadDisc(d)
    }

    /** Log what the drive says while it isn't ready (only when it changes), for the automatic logs. */
    private var lastSense = ""
    private fun logSense(e: ScsiException) {
        val s = "sense ${e.senseKey}/${"%02X".format(e.asc)}/${"%02X".format(e.ascq)}"
        if (s != lastSense) { lastSense = s; Log.i(TAG, "drive not ready: $s (${e.message})") }
    }

    private var tocFails = 0

    private fun loadDisc(d: UsbScsiDrive) {
        setStatus(CdState.Status.LOADING)
        val t0 = System.currentTimeMillis()
        val (all, leadOut) = try {
            d.readToc().also { tocFails = 0; powerOk(); Log.i(TAG, "track list read in ${System.currentTimeMillis() - t0} ms") }
        } catch (e: ScsiException) {
            // Fiesta: the 15 Dec logs showed the same thing twice: the first track-list read after the
            // drive wakes up hangs, and the moment the connection is opened afresh it reads in a few ms.
            // So: on the first failure, reopen straight away (not a power problem). Only a failure after
            // a fresh reopen counts towards the low-power warning.
            tocFails++
            Log.w(TAG, "track list failed (try $tocFails) after ${System.currentTimeMillis() - t0} ms: ${e.message}")
            if (tocFails == 1) { regrab(d, countAsPower = false); return }
            if (e.senseKey == -1) powerTrouble("no answer while reading the track list, even after reopening")
            runCatching { d.recover() }
            if (tocFails >= 8) { tocFails = 0; CdState.message = "Can't read this disc"; setStatus(CdState.Status.ERROR) }
            return
        }
        val audioTracks = all.filter { it.isAudio }
        if (audioTracks.isEmpty()) {
            CdState.message = "Not a music CD"
            setStatus(CdState.Status.ERROR)
            return
        }
        runCatching { d.setSpeed(176 * 4) } // 4x: plenty of speed, much quieter
        tracks = audioTracks
        discId = "${audioTracks.size}-$leadOut-${audioTracks.first().startLba}"
        CdState.trackCount = audioTracks.size
        val prefs = getSharedPreferences("cd", MODE_PRIVATE)
        val resume = if (prefs.getString("disc", "") == discId) prefs.getInt("lba", -1) else -1
        val startLba = if (resume in audioTracks.first().startLba until audioTracks.last().endLba) resume
            else audioTracks.first().startLba
        playedLba = startLba
        updatePosition()
        setStatus(CdState.Status.READY)
        if (!CdState.lowPower && getSharedPreferences("fiestacd", MODE_PRIVATE).getBoolean("cdAutoPlay", true)) {
            seekTo(startLba, andPlay = true)
        }
    }

    /**
     * Fiesta: the drive has gone quiet. Instead of letting go (which hands it to the unit's own
     * driver), open a fresh connection straight away and grab it again by force.
     */
    private fun regrab(old: UsbScsiDrive, countAsPower: Boolean = true) {
        Log.w(TAG, "drive quiet - re-grabbing it without letting go for long")
        if (countAsPower) powerTrouble("drive stopped answering")
        val dev = findDriveDevice() ?: run { driveLost("CD drive unplugged"); return }
        old.close()
        val fresh = runCatching { UsbScsiDrive.open(usb, dev) }.getOrNull()
        if (fresh == null) { driveLost("CD drive not responding"); return }
        drive = fresh
        CdState.message = "CD drive is waking up…"
        setStatus(CdState.Status.LOADING)
    }

    private fun driveLost(why: String) {
        Log.w(TAG, why)
        stopReader()
        wantPlay = false
        runCatching { track?.pause(); track?.flush() }
        drive?.close()
        drive = null
        lostAt = System.currentTimeMillis()
        tracks = emptyList()
        discId = ""
        CdState.message = why
        setStatus(CdState.Status.NO_DRIVE)
        updateSession()
    }

    private fun eject() {
        saveResume()
        pause()
        stopReader()
        tracks = emptyList()
        discId = ""
        runCatching { drive?.eject() }
        setStatus(CdState.Status.NO_DISC)
    }

    // ---------------------------------------------------------------- playback control

    fun play() {
        if (tracks.isEmpty()) return
        if (CdState.lowPower) { CdState.changed(); return } // greyed out until the charger is back
        @Suppress("DEPRECATION")
        val granted = audio.requestAudioFocus(focusListener, AudioManager.STREAM_MUSIC, AudioManager.AUDIOFOCUS_GAIN)
        if (granted != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) return
        duckVolume = 1f
        track?.setVolume(1f)
        if (readerThread?.isAlive != true) seekTo(playedLba, andPlay = false) // start reading before we start playing
        wantPlay = true
        if (wakeLock?.isHeld == false) wakeLock?.acquire()
        runCatching { track?.play() }
        synchronized(lock) { lock.notifyAll() }
        setStatus(CdState.Status.PLAYING)
        updateSession()
    }

    fun pause() {
        wantPlay = false
        runCatching { track?.pause() }
        saveResume()
        if (wakeLock?.isHeld == true) wakeLock?.release()
        if (tracks.isNotEmpty()) setStatus(CdState.Status.PAUSED)
        updateSession()
    }

    private fun currentIndex(): Int {
        val t = tracks
        for (i in t.indices.reversed()) if (playedLba >= t[i].startLba) return i
        return 0
    }

    fun nextTrack() {
        val t = tracks
        if (t.isEmpty()) return
        val i = currentIndex()
        if (i + 1 < t.size) seekTo(t[i + 1].startLba, andPlay = true)
    }

    fun previousTrack() {
        val t = tracks
        if (t.isEmpty()) return
        val i = currentIndex()
        // More than 3 seconds in: back to the start of this track, like a normal CD player
        val target = if (playedLba - t[i].startLba > 3 * SECTORS_PER_SECOND || i == 0) t[i].startLba else t[i - 1].startLba
        seekTo(target, andPlay = true)
    }

    private fun seekTo(lba: Int, andPlay: Boolean) {
        stopReader()
        generation++
        queue.clear()
        runCatching { track?.pause(); track?.flush() }
        readLba = lba
        playedLba = lba
        endLba = tracks.lastOrNull()?.endLba ?: lba
        updatePosition()
        startReader()
        if (andPlay) play()
    }

    // ---------------------------------------------------------------- reading and writing audio

    private fun startReader() {
        val gen = generation
        val askedAt = System.currentTimeMillis()
        readerThread = Thread {
            var failures = 0
            var first = true
            while (running && gen == generation && readLba < endLba) {
                val d = drive ?: break
                val count = minOf(SECTORS_PER_CHUNK, endLba - readLba)
                val data = try {
                    d.readCd(readLba, count).also {
                        failures = 0; if (CdState.lowPower) powerOk()
                        if (first) { first = false; Log.i(TAG, "music arriving ${System.currentTimeMillis() - askedAt} ms after the track was picked") }
                    }
                } catch (e: ScsiException) {
                    if (e.senseKey == -1) { powerTrouble("no answer while playing"); driveLost("CD drive not responding"); break }
                    if (e.senseKey == 2) { // not ready: disc removed
                        tracks = emptyList(); discId = ""; wantPlay = false
                        setStatus(CdState.Status.NO_DISC); updateSession(); break
                    }
                    failures++
                    if (failures < 4) continue // retry the same sectors
                    failures = 0
                    ByteArray(count * SECTOR) // give up on this bit: a moment of silence, then carry on
                } catch (e: Exception) {
                    Log.w(TAG, "read", e); break
                }
                val chunk = Chunk(readLba, data, gen)
                try {
                    while (running && gen == generation && !queue.offer(chunk, 200, TimeUnit.MILLISECONDS)) { /* buffer full */ }
                } catch (e: InterruptedException) { break }
                readLba += count
            }
        }.apply { name = "cd-reader"; isDaemon = true; start() }
    }

    private fun stopReader() {
        generation++
        readerThread?.interrupt()
        readerThread = null
    }

    private fun ensureTrack(): AudioTrack {
        track?.let { return it }
        val min = AudioTrack.getMinBufferSize(44100, AudioFormat.CHANNEL_OUT_STEREO, AudioFormat.ENCODING_PCM_16BIT)
        @Suppress("DEPRECATION")
        val t = AudioTrack(
            AudioManager.STREAM_MUSIC, 44100, AudioFormat.CHANNEL_OUT_STEREO, AudioFormat.ENCODING_PCM_16BIT,
            maxOf(min * 2, SECTOR * SECTORS_PER_CHUNK * 2), AudioTrack.MODE_STREAM,
        )
        track = t
        return t
    }

    private fun startWriter() {
        writerThread = Thread {
            var lastTick = 0L
            while (running) {
                try {
                    if (!wantPlay) { synchronized(lock) { lock.wait(300) }; continue }
                    val c = queue.poll(300, TimeUnit.MILLISECONDS)
                    if (c == null) {
                        // Nothing buffered: either still reading, or the end of the disc
                        if (readerThread?.isAlive != true && tracks.isNotEmpty() && readLba >= endLba && queue.isEmpty()) {
                            pause()
                            playedLba = tracks.first().startLba // next play starts from track 1
                            saveResume()
                            updatePosition()
                        }
                        continue
                    }
                    if (c.generation != generation) continue
                    val t = ensureTrack()
                    if (t.playState != AudioTrack.PLAYSTATE_PLAYING) t.play()
                    t.setVolume(duckVolume)
                    var off = 0
                    while (off < c.data.size && wantPlay && c.generation == generation) {
                        val w = t.write(c.data, off, c.data.size - off)
                        if (w <= 0) break
                        off += w
                    }
                    if (c.generation == generation) playedLba = c.lba + c.data.size / SECTOR
                    val now = System.currentTimeMillis()
                    if (now - lastTick > 500) {
                        lastTick = now
                        val before = CdState.track
                        updatePosition()
                        if (before != CdState.track) updateSession()
                    }
                } catch (e: InterruptedException) {
                    if (!running) break
                } catch (e: Exception) {
                    Log.w(TAG, "write", e)
                }
            }
        }.apply { name = "cd-writer"; isDaemon = true; start() }
    }

    // ---------------------------------------------------------------- audio focus (CarPlay, sat-nav, calls)

    private val focusListener = AudioManager.OnAudioFocusChangeListener { change ->
        when (change) {
            AudioManager.AUDIOFOCUS_LOSS -> { resumeAfterTransientLoss = false; pause() } // other music started
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> { // a call, for example
                resumeAfterTransientLoss = wantPlay
                pause()
            }
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> { duckVolume = 0.25f; track?.setVolume(duckVolume) } // sat-nav voice
            AudioManager.AUDIOFOCUS_GAIN -> {
                duckVolume = 1f
                track?.setVolume(1f)
                if (resumeAfterTransientLoss) { resumeAfterTransientLoss = false; play() }
            }
        }
    }

    // ---------------------------------------------------------------- state, notification, media session

    private fun updatePosition() {
        val t = tracks
        if (t.isEmpty()) return
        val i = currentIndex()
        CdState.track = i + 1
        CdState.positionSec = ((playedLba - t[i].startLba).coerceAtLeast(0)) / SECTORS_PER_SECOND
        CdState.trackLengthSec = (t[i].endLba - t[i].startLba) / SECTORS_PER_SECOND
        CdState.changed()
    }

    private fun setStatus(s: CdState.Status) {
        if (CdState.status == s && s != CdState.Status.PLAYING) { CdState.changed(); return }
        CdState.status = s
        CdState.changed()
        reflectFloatingControls(s)
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.notify(NOTE_ID, buildNotification())
    }

    /**
     * Shows the floating controls bar whenever there is a disc to control, and hides it when
     * the disc or drive is gone. Only if the user has it switched on (default) and the
     * "draw over other apps" permission is granted. The bar is what lets the CD be controlled
     * from on top of CarPlay, the map, or any other screen.
     */
    private fun reflectFloatingControls(s: CdState.Status) {
        val wanted = getSharedPreferences("fiestacd", MODE_PRIVATE).getBoolean("floatControls", true)
        val hasDisc = s == CdState.Status.READY || s == CdState.Status.PLAYING ||
            s == CdState.Status.PAUSED || s == CdState.Status.LOADING
        if (wanted && hasDisc && FloatingControlsService.canShow(this)) {
            FloatingControlsService.show(this)
        } else if (!hasDisc) {
            FloatingControlsService.hide(this)
        }
    }

    private fun saveResume() {
        if (discId.isEmpty()) return
        getSharedPreferences("cd", MODE_PRIVATE).edit()
            .putString("disc", discId).putInt("lba", playedLba).apply()
    }

    private fun updateSession() {
        val playing = wantPlay
        session.isActive = tracks.isNotEmpty()
        session.setPlaybackState(
            PlaybackState.Builder()
                .setActions(
                    PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PAUSE or PlaybackState.ACTION_PLAY_PAUSE or
                        PlaybackState.ACTION_SKIP_TO_NEXT or PlaybackState.ACTION_SKIP_TO_PREVIOUS,
                )
                .setState(
                    if (playing) PlaybackState.STATE_PLAYING else PlaybackState.STATE_PAUSED,
                    CdState.positionSec * 1000L, if (playing) 1f else 0f,
                )
                .build(),
        )
        session.setMetadata(
            MediaMetadata.Builder()
                .putString(MediaMetadata.METADATA_KEY_TITLE, "Track ${CdState.track}")
                .putString(MediaMetadata.METADATA_KEY_ALBUM, "CD")
                .putLong(MediaMetadata.METADATA_KEY_DURATION, CdState.trackLengthSec * 1000L)
                .build(),
        )
    }

    private fun buildNotification(): Notification {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val b = if (Build.VERSION.SDK_INT >= 26) {
            if (nm.getNotificationChannel(CHANNEL) == null) {
                nm.createNotificationChannel(NotificationChannel(CHANNEL, "CD player", NotificationManager.IMPORTANCE_MIN))
            }
            Notification.Builder(this, CHANNEL)
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(this).setPriority(Notification.PRIORITY_MIN)
        }
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, PlayerActivity::class.java),
            if (Build.VERSION.SDK_INT >= 23) PendingIntent.FLAG_IMMUTABLE else 0,
        )
        return b.setSmallIcon(R.drawable.ic_app)
            .setContentTitle("Fiesta CD")
            .setContentText(CdState.shortText())
            .setContentIntent(open)
            .setOngoing(true)
            .build()
    }
}
