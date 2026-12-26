package uk.samfox.fiestahome

import android.accessibilityservice.AccessibilityService
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Handler
import android.os.Looper
import android.graphics.Color
import android.graphics.PixelFormat
import android.view.View
import android.view.WindowManager
import android.provider.Settings
import android.view.accessibility.AccessibilityEvent

/**
 * The home-button fix.
 *
 * This NWD unit's home buttons don't ask Android which home screen to use - they open the original
 * launcher (com.android.launcher) directly by name. So whenever that launcher comes to the front,
 * this watcher sends you straight back to Fiesta Home.
 *
 * The exception: when you tap Settings (the logo) in Fiesta Home, the launcher is allowed to stay until
 * you leave it for another app.
 *
 * It only reacts when the screen changes to a different app. Nothing polls, nothing runs on a timer.
 */
class HomeWatcher : AccessibilityService() {

    companion object {
        const val LAUNCHER = "com.android.launcher"

        /**
         * CarPlay only when asked. ZLink connects to the iPhone by itself in the background (over
         * Bluetooth + WiFi) and, when it does, jumps to the front - minutes into a drive, over the radio.
         * So the first time ZLink comes to the front after each start-up WITHOUT the CarPlay button having
         * just been pressed, it's sent back behind Fiesta Home (CarPlay stays connected in the background,
         * ready). After that it is never blocked again that drive - so later things like an incoming call
         * screen still come up - and pressing CarPlay always opens it.
         */
        @Volatile private var askedAt = 0L
        /** Phone link from the unit's Bluetooth service: true/false once known, null until the first report. */
        @Volatile var phoneConnected: Boolean? = null
        /** When a call last started or rang (CarPlay or Bluetooth). Calls always win. */
        @Volatile private var callAt = 0L
        private val CALL_ACTIONS = listOf(
            "com.nwd.ACTION_CARPLAY_CALL_ON",        // sent by the unit's Bluetooth service for a CarPlay call
            "com.bt.ACTION_BT_INCOMING_CALL", "com.bt.ACTION_BT_OUTGOING_CALL", "com.bt.ACTION_BT_BEGIN_CALL_ONLINE")
        /** 25 Dec: OFF. ZLink is never sent away, held back or interfered with - if it wants the screen it
         *  gets it. (Sending it back while it was still connecting could leave CarPlay stuck.) */
        private const val HOLD_BACK = false
        /** CarPlay apps: ZLink, DiPlay (public) and FiestaLink. */
        val CARPLAY_APPS = setOf("com.zjinnova.zlink", "com.shihab.diplay", "com.shihab.diplay.hudtest")
        @Volatile var volAt = 0L
        @Volatile private var lastCarPlayAt = 0L
        @Volatile private var lastCarPlayPkg: String? = null
        @Volatile private var zlinkSeen = false
        @Volatile private var lastPopToast = 0L
        fun carPlayAsked() { askedAt = System.currentTimeMillis(); zlinkSeen = true; bounces.clear() }
        /** Only going back to the Fiesta Home screen ends "she is using CarPlay" - not pop-ups, system
         *  dialogs or other windows flicking past (25 Dec: those reset it and CarPlay got bounced back home
         *  over and over, so it felt jammed). */
        fun userWentHome() {
            val now = System.currentTimeMillis()
            if (now - askedAt > 5_000 && now - callAt > 120_000) zlinkSeen = false
        }
        private val bounces = ArrayDeque<Long>()

        /**
         * Fiesta Home's Settings button (and the launcher's own all-apps requests, which we pass back to it)
         * open the original launcher on purpose. For the next few seconds it's allowed to appear; once it has,
         * it stays allowed until you go to another app.
         */
        @Volatile private var allowUntil = 0L
        @Volatile private var inLauncher = false

        fun allowLauncher() { allowUntil = System.currentTimeMillis() + 4000; inLauncher = false }

        /** Fiesta Home is back on screen normally: the old launcher is no longer allowed. */
        fun backHome() { if (System.currentTimeMillis() > allowUntil) inLauncher = false }

        private val launcherAllowed get() = inLauncher || System.currentTimeMillis() < allowUntil

        @Volatile private var instance: HomeWatcher? = null

        /**
         * When Fiesta Home switches the sound to the radio, NWD may pop its own radio screen up too. For a few
         * seconds after that, the NWD radio screen is sent away again (Fiesta Home has its own radio screen).
         */
        @Volatile private var radioAwayUntil = 0L
        fun keepRadioScreenAway() { radioAwayUntil = System.currentTimeMillis() + 4000 }
        fun allowRadioScreen() { radioAwayUntil = 0 }
        private const val NWD_RADIO = "com.nwd.radio"

        /** Start-up: run the "is the old launcher showing?" checks (no-op if the fix isn't switched on). */
        fun startup() { instance?.let { w -> w.main.post { w.startupCheck() } } }

        /** Called by Fiesta Home once it's on screen: take the black cover away. */
        fun shown() { instance?.let { w -> w.main.post { w.hideCover() } } }

        /** Packages that pop up over other apps and shouldn't count as "you left". */
        private val IGNORE = setOf("android", "com.android.systemui", "com.google.android.inputmethod.latin")

        private const val PROP = "persist.nwd.launcher.default"

        /**
         * The real fix. This NWD firmware picks the home screen from the system property
         * persist.nwd.launcher.default (PackageManagerService.chooseBestActivity checks it before Android's own
         * default), and it's set to com.android.launcher. NWD's framework sets properties for any app that sends
         * com.nwd.action.ACTION_SET_SYSTEM_PROP (NwdSendKeyManager.SetPropReceiver), which is how their own
         * Factory settings does it. So we point it at Fiesta Home - and do it again on every start in case
         * Factory settings puts it back.
         */
        fun claimHome(ctx: Context) {
            val now = runCatching {
                Class.forName("android.os.SystemProperties").getMethod("get", String::class.java, String::class.java)
                    .invoke(null, PROP, "") as String
            }.getOrDefault("")
            if (now == ctx.packageName) return
            runCatching {
                ctx.sendBroadcast(Intent("com.nwd.action.ACTION_SET_SYSTEM_PROP")
                    .putExtra("extra_prop_name", PROP)
                    .putExtra("extra_prop_value", ctx.packageName))
            }
        }

        fun isOn(ctx: Context): Boolean {
            val list = Settings.Secure.getString(ctx.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES) ?: return false
            return list.split(':').any { it.startsWith(ctx.packageName + "/") }
        }
    }

    val main = Handler(Looper.getMainLooper())

    /**
     * A plain black screen laid over everything while we switch to Fiesta Home, so the original launcher
     * isn't seen flashing up first. Accessibility services can draw this without any extra permission.
     * It's removed as soon as Fiesta Home is showing, and after 3 seconds at most whatever happens.
     */
    private var cover: View? = null
    private val coverTimeout = Runnable { hideCover() }

    private fun showCover() {
        if (cover != null) return
        runCatching {
            val v = View(this).apply { setBackgroundColor(Color.BLACK) }
            val lp = WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or WindowManager.LayoutParams.FLAG_FULLSCREEN,
                PixelFormat.OPAQUE)
            (getSystemService(WINDOW_SERVICE) as WindowManager).addView(v, lp)
            cover = v
        }
        main.removeCallbacks(coverTimeout)
        main.postDelayed(coverTimeout, 3000)
    }

    fun hideCover() {
        main.removeCallbacks(coverTimeout)
        val v = cover ?: return
        cover = null
        runCatching { (getSystemService(WINDOW_SERVICE) as WindowManager).removeView(v) }
    }

    /** The app on screen, as far as we've seen. null = nothing seen yet (just started). */
    private var lastPkg: String? = null

    /**
     * Start-up and wake-up. NWD's system re-opens the original launcher itself when the unit starts or wakes
     * (it "resumes the last source"), and nothing changes on screen afterwards, so there's no event to react
     * to. So 1 second after start-up / wake-up we check: if the original launcher (or nothing yet) is on screen,
     * go to Fiesta Home. If CarPlay or the radio came back instead, we leave it alone.
     */
    private val wake = object : BroadcastReceiver() {
        override fun onReceive(c: Context?, i: Intent?) {
            if (i?.action == Intent.ACTION_SCREEN_ON) zlinkSeen = false // new drive: CarPlay only when asked again
            goHomeSoon(); Wifi.on(this@HomeWatcher)
        }
    }

    /**
     * Reverse gear. NWD's kernel announces it (com.android.action.ACTION_BACKCAR_STATE_CHANGE, byte
     * extra_back_state: 1 = in reverse) and also stores it as the system setting mcu_backcar_state.
     * When NWD's own reverse app is switched off (toolkit: "Use Fiesta Home's reverse camera"), Fiesta Home
     * shows its own camera screen.
     */
    private val reverseRx = object : BroadcastReceiver() {
        override fun onReceive(c: Context?, i: Intent?) {
            val st = runCatching { i?.getByteExtra("extra_back_state", 0)?.toInt() }.getOrNull()
                ?: i?.getIntExtra("extra_back_state", 0) ?: 0
            reverse(st == 1)
        }
    }
    private val reverseObs = object : android.database.ContentObserver(Handler(Looper.getMainLooper())) {
        override fun onChange(selfChange: Boolean) {
            val v = runCatching { android.provider.Settings.System.getInt(contentResolver, "mcu_backcar_state", 0) }.getOrDefault(0)
            reverse(v == 1)
        }
    }
    private var inReverse = false

    private fun reverse(on: Boolean) {
        if (on == inReverse) return
        inReverse = on
        if (!ReverseActivity.inCharge(this)) return
        if (on) {
            hideCover()
            runCatching {
                startActivity(Intent(this, ReverseActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION))
            }
        } else {
            ReverseActivity.showing?.let { a -> a.runOnUiThread { a.finish() } }
            // A call during reverse: bring CarPlay back once the camera has gone, so she can see the call.
            if (System.currentTimeMillis() - callAt < 120_000) runCatching {
                android.util.Log.i("FiestaCall", "reverse finished during a call - bringing CarPlay back")
                packageManager.getLaunchIntentForPackage(CarPlayBar.ZLINK)?.let { startActivity(it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
            }
        }
    }

    /**
     * Calls always win: the moment a call rings or starts, CarPlay is never held back, and if CarPlay
     * isn't on screen it's brought up so she can see who's calling and answer. (Not during reverse.)
     */
    private val callRx = object : BroadcastReceiver() {
        override fun onReceive(c: Context?, i: Intent?) {
            callAt = System.currentTimeMillis()
            zlinkSeen = true
            Favourites.callSeen(i?.action)
            android.util.Log.i("FiestaBar", "call (${i?.action}) - CarPlay allowed and brought to the front")
            if (inReverse || lastPkg == CarPlayBar.ZLINK) return
            if (i?.action != "com.nwd.ACTION_CARPLAY_CALL_ON") return // Bluetooth-only calls: the unit's phone screen shows them
            runCatching {
                packageManager.getLaunchIntentForPackage(CarPlayBar.ZLINK)?.let {
                    startActivity(it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT))
                }
            }
        }
    }

    /** The unit's Bluetooth service reports her phone connecting / disconnecting (event 1 / 0). */
    private val phoneRx = object : BroadcastReceiver() {
        override fun onReceive(c: Context?, i: Intent?) {
            val ev = i?.getIntExtra("extra_bt_connection_event", -1) ?: return
            if (ev == 1 || ev == 0) {
                phoneConnected = ev == 1
                android.util.Log.i("FiestaCall", "phone ${if (ev == 1) "connected" else "disconnected"} (Bluetooth)")
            }
        }
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        runCatching { registerReceiver(phoneRx, IntentFilter("com.bt.ACTION_BT_CONNECTION_CHANGE")) }
        runCatching { registerReceiver(callRx, IntentFilter().apply { CALL_ACTIONS.forEach { addAction(it) } }) }
        // Volume changes (knob, wheel or screen) - used to keep CarPlay on screen
        runCatching { registerReceiver(object : android.content.BroadcastReceiver() {
            override fun onReceive(c: android.content.Context, i: Intent) { volAt = System.currentTimeMillis() }
        }, IntentFilter("android.media.VOLUME_CHANGED_ACTION")) }
        runCatching { registerReceiver(reverseRx, IntentFilter("com.android.action.ACTION_BACKCAR_STATE_CHANGE")) }
        runCatching {
            contentResolver.registerContentObserver(android.provider.Settings.System.getUriFor("mcu_backcar_state"), false, reverseObs)
        }
        runCatching {
            registerReceiver(wake, IntentFilter().apply {
                addAction(Intent.ACTION_SCREEN_ON); addAction(Intent.ACTION_USER_PRESENT)
            })
        }
        goHomeSoon()
        Wifi.on(this)
    }

    /**
     * The car-settings app's floating button (NWD CAN "float menu": sync etc.) isn't used with Fiesta Home.
     * Switched off by the same setting NWD's own car settings use; done at every start-up so it stays off.
     */
    private fun hideCanFloatButton() {
        for (k in listOf("car_config_can_float_menu_display", "car_config_can_float_menu_visible")) runCatching {
            if (android.provider.Settings.System.getInt(contentResolver, k, -1) != 0) {
                android.provider.Settings.System.putInt(contentResolver, k, 0)
                android.util.Log.i("FiestaBar", "switched off the car-settings floating button ($k)")
            }
        }.onFailure { android.util.Log.w("FiestaBar", "couldn't switch off $k: $it") }
    }

    override fun onDestroy() {
        carPlayBar.hide()
        instance = null
        runCatching { unregisterReceiver(reverseRx) }
        runCatching { contentResolver.unregisterContentObserver(reverseObs) }
        hideCover()
        runCatching { unregisterReceiver(wake) }
        super.onDestroy()
    }

    private fun goHomeSoon() {
        // Cover the screen straight away if the old launcher is what's (probably) coming back
        val p0 = lastPkg
        if ((p0 == null || p0 == LAUNCHER) && !launcherAllowed) showCover()
        // NWD can bring the old launcher back a few seconds later (it waits for the radio etc.), so check
        // again at 1, 3, 6 and 10 seconds.
        for (ms in longArrayOf(1000, 3000, 6000, 10000)) main.postDelayed({
            val p = lastPkg
            if ((p == null || p == LAUNCHER) && !launcherAllowed) goHome() else if (ms == 1000L) hideCover()
        }, ms)
    }

    /** Also used by the start-up receiver. */
    fun startupCheck() = goHomeSoon()

    private fun goHome() {
        showCover()
        runCatching {
            startActivity(Intent(this, HomeActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT))
        }
    }

    private val carPlayBar by lazy { CarPlayBar(this) }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event?.eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) return
        val pkg = event.packageName?.toString() ?: return
        if (pkg in IGNORE) return
        // Bottom bar over CarPlay: on while ZLink is showing; off when any real screen of another app
        // (including Fiesta Home itself or its reverse camera) takes over.
        val cls = event.className?.toString().orEmpty()
        val now = System.currentTimeMillis()
        // CarPlay stays on screen when the volume is changed (26 Dec): if a CarPlay app (ZLink or DiPlay) was
        // showing and the volume changed in the last 4 s, anything that replaced it (the home screen, the
        // unit's volume screen) is put behind CarPlay again straight away.
        if (pkg in CARPLAY_APPS) { lastCarPlayPkg = pkg; lastCarPlayAt = now }
        else if (pkg != "com.android.systemui" && pkg != packageName + ".none" && !inReverse &&
                 now - volAt < 4_000 && now - lastCarPlayAt < 15_000 && lastCarPlayPkg != null &&
                 !cls.contains("Reverse") && pkg != "com.nwd.backcar") {
            val back = lastCarPlayPkg!!
            android.util.Log.i("FiestaBar", "volume changed while CarPlay was showing - back to CarPlay ($back) from $pkg/$cls")
            runCatching { packageManager.getLaunchIntentForPackage(back)?.let {
                startActivity(it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or Intent.FLAG_ACTIVITY_NO_ANIMATION)) } }
            lastCarPlayAt = now
            return
        }
        // Reverse camera ALWAYS wins - nothing covers it, not even CarPlay during a call (16 Dec: ZLink jumped
        // over the camera while reversing). The call carries on in the background; CarPlay comes back after.
        if (pkg == CarPlayBar.ZLINK && inReverse && ReverseActivity.inCharge(this)) {
            android.util.Log.i("FiestaBar", "CarPlay tried to cover the reverse camera - putting the camera back on top")
            runCatching {
                startActivity(Intent(this, ReverseActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or Intent.FLAG_ACTIVITY_NO_ANIMATION))
            }
            return
        }
        // CarPlay only when asked - EVERY time, not just the first time per drive (16 Dec: ZLink kept popping up
        // over the home screen while it retried the phone). zlinkSeen now means "she is using CarPlay": set when
        // she presses CarPlay, cleared as soon as she leaves it for anything else.
        if (HOLD_BACK && pkg == CarPlayBar.ZLINK && !zlinkSeen && now - askedAt > 30_000 && now - callAt > 120_000 && !inReverse) {
            while (bounces.isNotEmpty() && now - bounces.first() > 60_000) bounces.removeFirst()
            if (bounces.size >= 2) {
                // Never fight ZLink in a loop: after 2 send-backs in a minute, let CarPlay stay.
                android.util.Log.w("FiestaBar", "CarPlay keeps coming back - leaving it on screen instead of fighting it")
                zlinkSeen = true; carPlayBar.show(); lastPkg = pkg
                return
            }
            bounces.addLast(now)
            android.util.Log.i("FiestaBar", "CarPlay popped up by itself - sending it back until CarPlay is pressed")
            runCatching {
                startActivity(Intent(this, HomeActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT))
                // No pop-up message any more - nothing appears over anything.
            }
            return
        }
        if (pkg == CarPlayBar.ZLINK) { zlinkSeen = true; carPlayBar.show() }
        else if (pkg != packageName || cls.endsWith("Activity")) carPlayBar.hide()
        lastPkg = pkg
        if (pkg == NWD_RADIO && System.currentTimeMillis() < radioAwayUntil) { goHome(); return }
        if (pkg != LAUNCHER) {
            // You've moved on to another app: the Settings exception is used up.
            if (pkg != packageName) inLauncher = false else backHome()
            return
        }
        if (launcherAllowed) { inLauncher = true; return }
        goHome()
    }

    override fun onInterrupt() {}
}
