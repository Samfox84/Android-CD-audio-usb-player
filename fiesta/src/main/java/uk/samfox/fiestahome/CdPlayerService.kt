package uk.samfox.fiestahome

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
import android.os.SystemClock
import android.os.IBinder
import android.os.PowerManager
import android.util.Log
import uk.samfox.fiestahome.usb.ScsiException
import uk.samfox.fiestahome.usb.TocTrack
import uk.samfox.fiestahome.usb.UsbScsiDrive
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
        private const val LOADING_GRACE_MS = 8_000L
        private const val TAG = "FiestaCd"
        const val ACTION_TOGGLE = "uk.samfox.fiestahome.TOGGLE"
        const val ACTION_PLAY = "uk.samfox.fiestahome.PLAY"
        const val ACTION_PAUSE = "uk.samfox.fiestahome.PAUSE"
        const val ACTION_NEXT = "uk.samfox.fiestahome.NEXT"
        const val ACTION_PREV = "uk.samfox.fiestahome.PREV"
        const val ACTION_EJECT = "uk.samfox.fiestahome.EJECT"
        const val ACTION_RESCAN = "uk.samfox.fiestahome.RESCAN"
        private const val ACTION_USB_PERMISSION = "uk.samfox.fiestahome.USB_PERMISSION"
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
    private var session: MediaSession? = null
    private var wakeLock: PowerManager.WakeLock? = null

    @Volatile private var drive: UsbScsiDrive? = null
    @Volatile private var tracks: List<TocTrack> = emptyList()
    @Volatile private var discId: String = ""
    @Volatile private var permissionAsked = false
    /** When the drive last looked like a disc was on its way in (for showing "Loading CD…"). */
    @Volatile private var loadingSince = 0L
    private var loadAttempts = 0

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
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "FiestaHome:cd")

        val f = IntentFilter().apply {
            addAction(UsbManager.ACTION_USB_DEVICE_ATTACHED)
            addAction(UsbManager.ACTION_USB_DEVICE_DETACHED)
            addAction(ACTION_USB_PERMISSION)
        }
        runCatching { registerReceiver(usbReceiver, f) }.onFailure { Log.w(TAG, "usb receiver", it) }

        session = runCatching { MediaSession(this, "FiestaCd").apply {
            @Suppress("DEPRECATION")
            setFlags(MediaSession.FLAG_HANDLES_MEDIA_BUTTONS or MediaSession.FLAG_HANDLES_TRANSPORT_CONTROLS)
            setCallback(object : MediaSession.Callback() {
                override fun onPlay() = play()
                override fun onPause() = pause()
                override fun onStop() = pause()
                override fun onSkipToNext() = nextTrack()
                override fun onSkipToPrevious() = previousTrack()
            })
        } }.onFailure { Log.w(TAG, "media session", it) }.getOrNull()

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
            ACTION_RESCAN -> synchronized(lock) { permissionAsked = false; lock.notifyAll() }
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
        session?.release()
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
                    if (d != null && d.deviceName == drive?.deviceName) Thread { driveLost("CD drive unplugged") }.start()
                }
                else -> synchronized(lock) { lock.notifyAll() } // attached or permission answered: look again
            }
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
     * Same fix as MG CD: some head units hide Android's "Allow USB access?" pop-up.
     * If this app is ever signed with the unit's platform key it can grant itself access
     * silently. On a normal install this just fails quietly and the usual pop-up is used.
     */
    private fun tryGrantUsb(dev: android.hardware.usb.UsbDevice): Boolean {
        if (usb.hasPermission(dev)) return true
        return try {
            usb.javaClass.getMethod("grantPermission", android.hardware.usb.UsbDevice::class.java).invoke(usb, dev)
            usb.hasPermission(dev)
        } catch (e: Throwable) {
            Log.w(TAG, "self-grant USB unavailable: ${e.javaClass.simpleName}")
            false
        }
    }

    private fun pollOnce() {
        var d = drive
        if (d == null) {
            val dev = findDriveDevice()
            if (dev == null) { setStatus(CdState.Status.NO_DRIVE); return }
            if (!usb.hasPermission(dev) && !tryGrantUsb(dev)) {
                setStatus(CdState.Status.WAITING_PERMISSION)
                if (!permissionAsked) {
                    permissionAsked = true
                    val pi = PendingIntent.getBroadcast(
                        this, 0, Intent(ACTION_USB_PERMISSION).setPackage(packageName),
                        if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0,
                    )
                    usb.requestPermission(dev, pi)
                }
                return
            }
            d = UsbScsiDrive.open(usb, dev)
            drive = d
            Log.i(TAG, "Opened drive ${d.name}")
        }
        // While playing, the reader notices problems itself; don't disturb the drive.
        if (wantPlay && tracks.isNotEmpty()) return
        val notReady: ScsiException? = try {
            d.testUnitReady(); null
        } catch (e: ScsiException) {
            if (e.senseKey == -1) { driveLost("CD drive not responding"); return }
            e
        }
        if (notReady != null) {
            if (tracks.isNotEmpty()) { stopReader(); tracks = emptyList(); discId = "" }
            val now = SystemClock.elapsedRealtime()
            if (isNoDisc(notReady)) {
                // Right after a disc goes in, some drives say "no disc" for a moment before spinning up:
                // keep showing "Loading CD…" for a little while instead of flicking to "No disc".
                if (now - loadingSince > LOADING_GRACE_MS) setStatus(CdState.Status.NO_DISC)
            } else {
                // Spinning up / disc just changed / still reading: that's a disc on its way in
                loadingSince = now
                setStatus(CdState.Status.LOADING)
                loadAttempts = 0
            }
            return
        }
        if (tracks.isEmpty()) {
            try {
                loadDisc(d)
                loadAttempts = 0
            } catch (e: ScsiException) {
                if (e.senseKey == -1) { driveLost("CD drive not responding"); return }
                // The drive said "ready" but can't give the track list yet: keep trying for a while
                loadingSince = SystemClock.elapsedRealtime()
                if (++loadAttempts < 15) {
                    setStatus(CdState.Status.LOADING)
                } else {
                    loadAttempts = 0
                    CdState.message = "Can't read this disc"
                    setStatus(CdState.Status.ERROR)
                }
            }
        }
    }

    /** Sense "medium not present" (ASC 3A): the drive really has no disc in it. */
    private fun isNoDisc(e: ScsiException) = e.senseKey == 2 && e.asc == 0x3A

    private fun loadDisc(d: UsbScsiDrive) {
        setStatus(CdState.Status.LOADING)
        val (all, leadOut) = d.readToc()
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
        if (getSharedPreferences("home", MODE_PRIVATE).getBoolean("cdAutoPlay", true)) {
            seekTo(startLba, andPlay = true)
        }
    }

    private fun driveLost(why: String) {
        Log.w(TAG, why)
        stopReader()
        wantPlay = false
        runCatching { track?.pause(); track?.flush() }
        drive?.close()
        drive = null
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
        readerThread = Thread {
            var failures = 0
            while (running && gen == generation && readLba < endLba) {
                val d = drive ?: break
                val count = minOf(SECTORS_PER_CHUNK, endLba - readLba)
                val data = try {
                    d.readCd(readLba, count).also { failures = 0 }
                } catch (e: ScsiException) {
                    if (e.senseKey == -1) { driveLost("CD drive not responding"); break }
                    if (isNoDisc(e)) { // disc removed
                        tracks = emptyList(); discId = ""; wantPlay = false
                        setStatus(CdState.Status.NO_DISC); updateSession(); break
                    }
                    if (e.senseKey == 2 || e.senseKey == 6) {
                        // Spinning back up (or the drive noticed a change): wait a moment and try again,
                        // without counting it as a bad bit of disc
                        if (e.senseKey == 6 && e.asc == 0x28) { // a different disc went in
                            tracks = emptyList(); discId = ""; wantPlay = false
                            loadingSince = SystemClock.elapsedRealtime()
                            setStatus(CdState.Status.LOADING); updateSession(); break
                        }
                        try { Thread.sleep(300) } catch (ie: InterruptedException) { break }
                        continue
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
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.notify(NOTE_ID, buildNotification())
    }

    private fun saveResume() {
        if (discId.isEmpty()) return
        getSharedPreferences("cd", MODE_PRIVATE).edit()
            .putString("disc", discId).putInt("lba", playedLba).apply()
    }

    private fun updateSession() {
        val playing = wantPlay
        val session = session ?: return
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
            this, 0, Intent(this, HomeActivity::class.java),
            if (Build.VERSION.SDK_INT >= 23) PendingIntent.FLAG_IMMUTABLE else 0,
        )
        return b.setSmallIcon(R.drawable.ic_home)
            .setContentTitle("CD")
            .setContentText(CdState.shortText())
            .setContentIntent(open)
            .setOngoing(true)
            .build()
    }
}
