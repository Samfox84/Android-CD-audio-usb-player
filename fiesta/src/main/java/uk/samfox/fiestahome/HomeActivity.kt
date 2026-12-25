package uk.samfox.fiestahome

import android.app.Activity
import android.app.AlertDialog
import android.content.ComponentName
import android.content.Intent
import android.content.SharedPreferences
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextClock
import android.widget.TextView
import android.widget.Toast
import java.io.File

/**
 * Fiesta Home (rebuilt): the simplest possible home screen for Georgia's Fiesta.
 *
 *   [logo]            12:34            Sun 13 Dec
 *   ┌──────────────┐ ┌──────────────┐
 *   │   CarPlay    │ │    Radio     │
 *   │              │ │ BBC R2 · 88.1│
 *   │              │ │   ◀     ▶    │
 *   └──────────────┘ └──────────────┘
 *
 * - Tap CarPlay to open it. Tap Radio for Fiesta Home's own radio screen (favourites with logos). Long-press to choose a different app.
 * - Tap the logo (top left) for the original launcher, which has all the settings. Long-press it to choose
 *   the logo picture.
 * The home-button fix (HomeWatcher) sends this unit's home buttons here instead of the original launcher.
 */
class HomeActivity : Activity() {

    private lateinit var prefs: SharedPreferences
    private lateinit var logo: ImageView
    private lateinit var logoText: TextView
    private lateinit var fixHint: TextView
    private lateinit var station: TextView
    private lateinit var radio: NwdRadio

    private val defaults = mapOf(
        "carplay" to "com.zjinnova.zlink",
        "nav" to "app.organicmaps", // "Ford Navigation" = Organic Maps, offline maps (installed by the Toolkit)
        "cd" to "uk.samfox.fiestacd",
        "radio" to "com.nwd.radio",
        "settings" to "com.android.launcher",
    )

    private fun dp(v: Int) = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), resources.displayMetrics).toInt()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN)
        prefs = Store.prefs(this, "home")
        radio = NwdRadio(this) { onStation(it) }

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.BLACK)
            setPadding(dp(20), dp(12), dp(20), dp(20))
        }

        // Top bar: logo · time · date
        val top = FrameLayout(this)
        val logoBox = FrameLayout(this).apply {
            setOnClickListener { showApps() }
            setOnLongClickListener { chooseLogo(); true }
        }
        logo = ImageView(this).apply { scaleType = ImageView.ScaleType.FIT_START; adjustViewBounds = true }
        logoText = TextView(this).apply {
            text = "⚙ Settings"; setTextColor(Color.LTGRAY); textSize = 20f; gravity = Gravity.CENTER_VERTICAL
        }
        logoBox.addView(logo, FrameLayout.LayoutParams(-1, -1))
        logoBox.addView(logoText, FrameLayout.LayoutParams(-1, -1))
        top.addView(logoBox, FrameLayout.LayoutParams(dp(170), dp(56), Gravity.START or Gravity.CENTER_VERTICAL))
        top.addView(TextClock(this).apply {
            format24Hour = "HH:mm"; format12Hour = "HH:mm"; setTextColor(Color.WHITE); textSize = 40f; typeface = Typeface.DEFAULT_BOLD
        }, FrameLayout.LayoutParams(-2, -2, Gravity.CENTER))
        top.addView(TextClock(this).apply {
            format24Hour = "EEE d MMM"; format12Hour = "EEE d MMM"; setTextColor(Color.LTGRAY); textSize = 22f
        }, FrameLayout.LayoutParams(-2, -2, Gravity.END or Gravity.CENTER_VERTICAL))
        root.addView(top, LinearLayout.LayoutParams(-1, dp(72)))

        // CarPlay | Radio over CD | Favourites
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        // Left: CarPlay over Ford Navigation (offline maps - works with no phone and no signal)
        val left = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        left.addView(panel("CarPlay", "carplay"), LinearLayout.LayoutParams(-1, 0, 1.3f).apply { bottomMargin = dp(8) })
        left.addView(panel("Ford Navigation", "nav"), LinearLayout.LayoutParams(-1, 0, 1f).apply { topMargin = dp(8) })
        row.addView(left, LinearLayout.LayoutParams(0, -1, 1f).apply { rightMargin = dp(8) })
        val middle = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        middle.addView(radioPanel(), LinearLayout.LayoutParams(-1, 0, 1f).apply { bottomMargin = dp(8) })
        middle.addView(cdPanel(), LinearLayout.LayoutParams(-1, 0, 1f).apply { topMargin = dp(8) })
        row.addView(middle, LinearLayout.LayoutParams(0, -1, 1.15f).apply { leftMargin = dp(8); rightMargin = dp(8) })
        row.addView(favPanel(), LinearLayout.LayoutParams(0, -1, 1f).apply { leftMargin = dp(8) })
        root.addView(row, LinearLayout.LayoutParams(-1, 0, 1f).apply { topMargin = dp(16) })

        // Shown only while the home-button fix is off
        fixHint = TextView(this).apply {
            text = "Home button fix is off - tap here, then switch on \"Fiesta Home button fix\" (or use Fiesta Toolkit)"
            setTextColor(Color.rgb(255, 200, 90)); textSize = 18f; gravity = Gravity.CENTER
            setPadding(0, dp(10), 0, 0)
            setOnClickListener { runCatching { startActivity(Intent(android.provider.Settings.ACTION_ACCESSIBILITY_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } }
        }
        root.addView(fixHint, LinearLayout.LayoutParams(-1, -2))

        setContentView(root)
        forwardLauncherRequest(intent)
        // The reversing camera needs camera access (asked once)
        if (android.os.Build.VERSION.SDK_INT >= 23 && checkSelfPermission(android.Manifest.permission.CAMERA) != android.content.pm.PackageManager.PERMISSION_GRANTED)
            runCatching { requestPermissions(arrayOf(android.Manifest.permission.CAMERA), 5) }
    }

    override fun onNewIntent(intent: Intent?) {
        super.onNewIntent(intent)
        forwardLauncherRequest(intent)
    }

    /**
     * The original launcher opens its own all-apps screen and desktop pages with a plain "go home" request
     * plus an extra (show_app_in_launcher_start / show_desktop_page). Now that Home means Fiesta Home, those
     * land here - so pass them straight back to the original launcher.
     */
    private fun forwardLauncherRequest(i: Intent?) {
        // The old launcher crashes (ArrayIndexOutOfBounds in Workspace.getChangeStateAnimation - 15 Dec log,
        // 9 times in 2 minutes) whenever it is sent to its all-apps screen, and Home presses were reaching it.
        // So nothing is passed on to it any more: an "all apps" request opens Fiesta Home's own app list.
        val extras = i?.extras ?: return
        val wantsApps = extras.containsKey("show_app_in_launcher_start")
        i.replaceExtras(null as android.os.Bundle?)
        if (wantsApps) window.decorView.post { showApps() }
    }

    /** Fiesta Home's own list of every app on the unit (replaces the old launcher's all-apps screen). */
    private fun showApps() {
        val dialog = android.app.Dialog(this, android.R.style.Theme_Black_NoTitleBar_Fullscreen)
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(Color.BLACK); setPadding(dp(20), dp(10), dp(20), dp(12)) }
        val head = FrameLayout(this)
        head.addView(TextView(this).apply {
            text = "← Home"; setTextColor(Color.WHITE); textSize = 26f; setPadding(dp(4), dp(8), dp(24), dp(8))
            setOnClickListener { dialog.dismiss() }
        }, FrameLayout.LayoutParams(-2, -2, Gravity.START or Gravity.CENTER_VERTICAL))
        head.addView(TextView(this).apply { text = "Apps"; setTextColor(Color.WHITE); textSize = 30f; typeface = Typeface.DEFAULT_BOLD },
            FrameLayout.LayoutParams(-2, -2, Gravity.CENTER))
        root.addView(head, LinearLayout.LayoutParams(-1, dp(56)))

        val apps = packageManager.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)
            .filter { it.activityInfo.packageName != packageName && it.activityInfo.packageName != HomeWatcher.LAUNCHER }
            .map { it to it.loadLabel(packageManager).toString() }
            .sortedBy { it.second.lowercase() }
        val grid = android.widget.GridLayout(this).apply { columnCount = 6 }
        for ((ri, label) in apps) {
            val cell = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL; setPadding(dp(6), dp(10), dp(6), dp(10))
                setOnClickListener {
                    dialog.dismiss()
                    val ai = ri.activityInfo
                    runCatching {
                        startActivity(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
                            .setComponent(ComponentName(ai.packageName, ai.name)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                    }.onFailure { Toast.makeText(this@HomeActivity, "Couldn't open $label", Toast.LENGTH_LONG).show() }
                }
            }
            cell.addView(ImageView(this).apply { setImageDrawable(runCatching { ri.loadIcon(packageManager) }.getOrNull()) },
                LinearLayout.LayoutParams(dp(64), dp(64)))
            cell.addView(TextView(this).apply {
                text = label; setTextColor(Color.WHITE); textSize = 15f; gravity = Gravity.CENTER
                maxLines = 2; ellipsize = android.text.TextUtils.TruncateAt.END
            }, LinearLayout.LayoutParams(dp(130), -2))
            grid.addView(cell)
        }
        val scroll = android.widget.ScrollView(this).apply { addView(grid) }
        root.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        dialog.setContentView(root)
        dialog.show()
    }

    override fun onResume() {
        super.onResume()
        loadLogo()
        HomeWatcher.backHome()
        HomeWatcher.userWentHome()
        HomeWatcher.claimHome(this)
        Wifi.on(this)
        Logos.fetchMissing(this, Stations.load(this).map { it.name }) { runOnUiThread { onStation(station.text.toString()) } }
        fixHint.visibility = if (HomeWatcher.isOn(this)) View.GONE else View.VISIBLE
        radio.start()
        runCatching { registerReceiver(cdStateRx, android.content.IntentFilter("uk.samfox.fiestacd.STATE")) }
        cdCommand("state")
        // Give the screen a moment to draw, then lift the black cover (if the home-button fix put one up)
        window.decorView.postDelayed({ HomeWatcher.shown() }, 150)
    }

    override fun onPause() {
        radio.stop()
        runCatching { unregisterReceiver(cdStateRx) }
        super.onPause()
    }

    // Home screen: Back does nothing
    @Deprecated("Activity API")
    override fun onBackPressed() {}

    private fun panel(title: String, slot: String): View = TextView(this).apply {
        text = title
        gravity = Gravity.CENTER
        setTextColor(Color.WHITE)
        textSize = 46f
        typeface = Typeface.DEFAULT_BOLD
        background = GradientDrawable().apply { setColor(Color.rgb(28, 32, 40)); cornerRadius = dp(20).toFloat(); setStroke(dp(2), Color.rgb(60, 70, 86)) }
        isClickable = true
        setOnClickListener { open(slot) }
        setOnLongClickListener { choose(slot, title); true }
    }

    /**
     * The Radio panel on the home screen: tap it for Fiesta Home's own radio screen. Shows the station playing,
     * with ◀ ▶ to step through the favourites (hold to tune down / up).
     */
    private fun radioPanel(): View {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            background = GradientDrawable().apply { setColor(Color.rgb(28, 32, 40)); cornerRadius = dp(20).toFloat(); setStroke(dp(2), Color.rgb(60, 70, 86)) }
            isClickable = true
            setOnClickListener { showRadio() }
            setOnLongClickListener { choose("radio", "Radio"); true }
        }
        box.addView(TextView(this).apply {
            text = "Radio"; gravity = Gravity.CENTER; setTextColor(Color.WHITE); textSize = 30f; typeface = Typeface.DEFAULT_BOLD
        })
        homeLogo = ImageView(this).apply { scaleType = ImageView.ScaleType.FIT_CENTER; visibility = View.GONE }
        box.addView(homeLogo, LinearLayout.LayoutParams(-1, dp(46)).apply { setMargins(dp(20), dp(2), dp(20), 0) })
        station = TextView(this).apply {
            text = ""; gravity = Gravity.CENTER; setTextColor(Color.rgb(150, 200, 255)); textSize = 19f
            setSingleLine(); ellipsize = android.text.TextUtils.TruncateAt.END; setPadding(dp(12), dp(2), dp(12), dp(4))
        }
        box.addView(station, LinearLayout.LayoutParams(-1, -2))
        val buttons = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER }
        buttons.addView(arrow("◀", false), LinearLayout.LayoutParams(dp(96), dp(54)).apply { rightMargin = dp(20) })
        buttons.addView(arrow("▶", true), LinearLayout.LayoutParams(dp(96), dp(54)))
        box.addView(buttons, LinearLayout.LayoutParams(-1, -2))
        return box
    }

    // ------------------------------------------------------------------ CD panel
    private lateinit var cdStatus: TextView
    private lateinit var cdPlay: TextView

    /** CD panel: tap it to open Fiesta CD; ⏮ ⏯ ⏭ ⏏ control the player without leaving the home screen. */
    private fun cdPanel(): View {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER
            background = GradientDrawable().apply { setColor(Color.rgb(28, 32, 40)); cornerRadius = dp(20).toFloat(); setStroke(dp(2), Color.rgb(60, 70, 86)) }
            isClickable = true
            setOnClickListener { open("cd") }
            setOnLongClickListener { choose("cd", "CD"); true }
        }
        box.addView(TextView(this).apply { text = "CD"; gravity = Gravity.CENTER; setTextColor(Color.WHITE); textSize = 30f; typeface = Typeface.DEFAULT_BOLD })
        cdStatus = TextView(this).apply {
            text = ""; gravity = Gravity.CENTER; setTextColor(Color.rgb(150, 200, 255)); textSize = 19f
            setSingleLine(); ellipsize = android.text.TextUtils.TruncateAt.END; setPadding(dp(12), dp(2), dp(12), dp(6))
        }
        box.addView(cdStatus, LinearLayout.LayoutParams(-1, -2))
        val buttons = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER }
        fun b(label: String, cmd: String) = TextView(this).apply {
            text = label; gravity = Gravity.CENTER; setTextColor(Color.WHITE); textSize = 26f
            background = GradientDrawable().apply { setColor(Color.rgb(44, 52, 66)); cornerRadius = dp(14).toFloat() }
            isClickable = true
            setOnClickListener { cdCommand(cmd) }
        }
        cdPlay = b("⏯", "toggle")
        for (v in listOf(b("⏮", "prev"), cdPlay, b("⏭", "next"), b("⏏", "eject")))
            buttons.addView(v, LinearLayout.LayoutParams(dp(62), dp(54)).apply { setMargins(dp(5), 0, dp(5), 0) })
        box.addView(buttons, LinearLayout.LayoutParams(-1, -2))
        return box
    }

    private fun cdCommand(cmd: String) {
        android.util.Log.i("FiestaCdPanel", "button: $cmd")
        runCatching {
            sendBroadcast(Intent("uk.samfox.fiestacd.REMOTE").setComponent(ComponentName("uk.samfox.fiestacd", "uk.samfox.fiestacd.RemoteReceiver"))
                .putExtra("cmd", cmd).addFlags(Intent.FLAG_INCLUDE_STOPPED_PACKAGES))
        }.onFailure { android.util.Log.w("FiestaCdPanel", "couldn't reach Fiesta CD: $it") }
    }

    private val cdStateRx = object : android.content.BroadcastReceiver() {
        override fun onReceive(c: android.content.Context?, i: Intent?) {
            i ?: return
            cdStatus.text = i.getStringExtra("text").orEmpty()
            cdPlay.text = if (i.getBooleanExtra("playing", false)) "⏸" else "▶"
        }
    }

    // ------------------------------------------------------------------ Favourite contacts
    private lateinit var favList: LinearLayout

    /** Favourites: tap a name to call through CarPlay; hold to change or remove; "+ Add" for a new one. */
    private fun favPanel(): View {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply { setColor(Color.rgb(28, 32, 40)); cornerRadius = dp(20).toFloat(); setStroke(dp(2), Color.rgb(60, 70, 86)) }
            setPadding(dp(10), dp(8), dp(10), dp(8))
        }
        box.addView(TextView(this).apply { text = "★  Call"; gravity = Gravity.CENTER; setTextColor(Color.WHITE); textSize = 24f; typeface = Typeface.DEFAULT_BOLD },
            LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(6) })
        favList = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        box.addView(favList, LinearLayout.LayoutParams(-1, 0, 1f))
        refreshFavs()
        return box
    }

    private fun refreshFavs() {
        favList.removeAllViews()
        val list = Favourites.load(this)
        for ((i, f) in list.withIndex()) {
            favList.addView(TextView(this).apply {
                text = f.name; setTextColor(Color.WHITE); textSize = 22f; gravity = Gravity.CENTER_VERTICAL
                setSingleLine(); ellipsize = android.text.TextUtils.TruncateAt.END; setPadding(dp(16), 0, dp(10), 0)
                background = GradientDrawable().apply { setColor(Color.rgb(40, 70, 52)); cornerRadius = dp(12).toFloat() }
                isClickable = true
                setOnClickListener { Favourites.call(this@HomeActivity, f) }
                setOnLongClickListener { editFav(i); true }
            }, LinearLayout.LayoutParams(-1, 0, 1f).apply { setMargins(0, dp(3), 0, dp(3)) })
        }
        if (list.size < Favourites.MAX) favList.addView(TextView(this).apply {
            text = "+ Add"; setTextColor(Color.LTGRAY); textSize = 20f; gravity = Gravity.CENTER
            background = GradientDrawable().apply { setColor(Color.rgb(44, 52, 66)); cornerRadius = dp(12).toFloat() }
            isClickable = true
            setOnClickListener { editFav(-1) }
        }, LinearLayout.LayoutParams(-1, 0, 1f).apply { setMargins(0, dp(3), 0, dp(3)) })
        // keep rows a sensible size when there are only a few
        for (k in favList.childCount until Favourites.MAX) favList.addView(View(this), LinearLayout.LayoutParams(-1, 0, 1f))
    }

    /** Add (index -1) or change / remove a favourite. */
    private fun editFav(index: Int) {
        val list = Favourites.load(this).toMutableList()
        val cur = list.getOrNull(index)
        val form = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(24), dp(8), dp(24), 0) }
        val name = android.widget.EditText(this).apply { hint = "Name"; setText(cur?.name ?: ""); textSize = 22f; setSingleLine() }
        val number = android.widget.EditText(this).apply {
            hint = "Phone number"; setText(cur?.number ?: ""); textSize = 22f; setSingleLine()
            inputType = android.text.InputType.TYPE_CLASS_PHONE
        }
        form.addView(name); form.addView(number)
        val d = AlertDialog.Builder(this)
            .setTitle(if (cur == null) "Add a favourite" else "Change ${cur.name}")
            .setView(form)
            .setPositiveButton("Save") { _, _ ->
                val n = name.text.toString().trim(); val num = Favourites.clean(number.text.toString())
                if (n.isEmpty() || num.length < 3) { Toast.makeText(this, "Needs a name and a number", Toast.LENGTH_LONG).show(); return@setPositiveButton }
                if (cur == null) list.add(Fav(n, num)) else list[index] = Fav(n, num)
                Favourites.save(this, list); refreshFavs()
            }
            .setNegativeButton("Cancel", null)
        if (cur != null) d.setNeutralButton("Remove") { _, _ -> list.removeAt(index); Favourites.save(this, list); refreshFavs() }
        d.show()
    }

    /** ◀ / ▶: next favourite (and make the radio the sound). Hold: tune down / up. */
    private fun arrow(label: String, next: Boolean) = TextView(this).apply {
        text = label; gravity = Gravity.CENTER; setTextColor(Color.WHITE); textSize = 34f
        background = GradientDrawable().apply { setColor(Color.rgb(44, 52, 66)); cornerRadius = dp(14).toFloat() }
        isClickable = true
        setOnClickListener {
            Stations.step(Stations.load(this@HomeActivity), radio.currentFm, next)?.let { radio.takeSound(); radio.tuneFm(it.mhz) }
        }
        setOnLongClickListener { radio.takeSound(); radio.seek(next); true }
    }

    private var radioDialog: android.app.Dialog? = null
    private var homeLogo: ImageView? = null
    private var nowLogo: ImageView? = null
    private var nowName: TextView? = null
    private var refreshGrid: (() -> Unit)? = null

    /** Called whenever the radio reports a new station: update the home panel and the radio screen. */
    private fun onStation(text: String) {
        station.text = text
        nowName?.text = text
        val fm = radio.currentFm
        val fav = Stations.load(this).firstOrNull { fm != null && Math.abs(it.mhz - fm) < 0.05 }
        val bmp = fav?.let { Logos.cached(this, it.name) }
        nowLogo?.setImageBitmap(bmp)
        homeLogo?.let { it.setImageBitmap(bmp); it.visibility = if (bmp != null) View.VISIBLE else View.GONE }
        refreshGrid?.invoke()
    }

    /**
     * Fiesta Home's own radio screen. Opening it makes the radio the sound (without NWD's radio screen).
     *   ← Home         Radio                          NWD radio app
     *   [logo]  Heart · 106.2 FM
     *   ⏪  ◀  ▶  ⏩
     *   [Heart] [Capital] [Hits] [Magic] ...  (tap = listen, hold = swap/remove)   [+ Add]
     */
    private fun showRadio() {
        radio.takeSound()
        val list = Stations.load(this).toMutableList()
        val dialog = android.app.Dialog(this, android.R.style.Theme_Black_NoTitleBar_Fullscreen)
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(Color.BLACK); setPadding(dp(20), dp(10), dp(20), dp(12)) }

        val head = FrameLayout(this)
        head.addView(TextView(this).apply {
            text = "← Home"; setTextColor(Color.WHITE); textSize = 26f; setPadding(dp(4), dp(8), dp(24), dp(8))
            setOnClickListener { dialog.dismiss() }
        }, FrameLayout.LayoutParams(-2, -2, Gravity.START or Gravity.CENTER_VERTICAL))
        head.addView(TextView(this).apply { text = "Radio"; setTextColor(Color.WHITE); textSize = 30f; typeface = Typeface.DEFAULT_BOLD },
            FrameLayout.LayoutParams(-2, -2, Gravity.CENTER))
        head.addView(TextView(this).apply {
            text = "Radio settings"; setTextColor(Color.GRAY); textSize = 18f; setPadding(dp(16), dp(8), dp(4), dp(8))
            setOnClickListener { HomeWatcher.allowRadioScreen(); dialog.dismiss(); open("radio") }
        }, FrameLayout.LayoutParams(-2, -2, Gravity.END or Gravity.CENTER_VERTICAL))
        root.addView(head, LinearLayout.LayoutParams(-1, dp(56)))

        // Now playing + controls
        val now = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        nowLogo = ImageView(this).apply { scaleType = ImageView.ScaleType.FIT_CENTER }
        now.addView(nowLogo, LinearLayout.LayoutParams(dp(110), dp(80)).apply { rightMargin = dp(16) })
        nowName = TextView(this).apply {
            text = station.text; setTextColor(Color.rgb(150, 200, 255)); textSize = 30f; typeface = Typeface.DEFAULT_BOLD
            setSingleLine(); ellipsize = android.text.TextUtils.TruncateAt.END
        }
        now.addView(nowName, LinearLayout.LayoutParams(0, -2, 1f))
        fun seekBtn(label: String, up: Boolean) = TextView(this).apply {
            text = label; gravity = Gravity.CENTER; setTextColor(Color.WHITE); textSize = 26f
            background = GradientDrawable().apply { setColor(Color.rgb(44, 52, 66)); cornerRadius = dp(14).toFloat() }
            setOnClickListener { radio.takeSound(); radio.seek(up) }
        }
        now.addView(seekBtn("⏪", false), LinearLayout.LayoutParams(dp(84), dp(64)).apply { rightMargin = dp(8) })
        now.addView(arrow("◀", false), LinearLayout.LayoutParams(dp(84), dp(64)).apply { rightMargin = dp(8) })
        now.addView(arrow("▶", true), LinearLayout.LayoutParams(dp(84), dp(64)).apply { rightMargin = dp(8) })
        now.addView(seekBtn("⏩", true), LinearLayout.LayoutParams(dp(84), dp(64)))
        root.addView(now, LinearLayout.LayoutParams(-1, dp(96)).apply { topMargin = dp(4) })

        // Favourites grid
        val grid = android.widget.GridLayout(this).apply { columnCount = 5 }
        root.addView(android.widget.ScrollView(this).apply { addView(grid) }, LinearLayout.LayoutParams(-1, 0, 1f).apply { topMargin = dp(8) })

        fun rebuild() {
            grid.removeAllViews()
            val w = (resources.displayMetrics.widthPixels - dp(40)) / 5 - dp(12)
            fun tile(st: Stations.Station?, onTap: () -> Unit, onHold: (() -> Unit)?): View {
                val fm = radio.currentFm
                val playing = st != null && fm != null && Math.abs(st.mhz - fm) < 0.05
                val t = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER
                    background = GradientDrawable().apply {
                        setColor(Color.rgb(28, 32, 40)); cornerRadius = dp(16).toFloat()
                        setStroke(dp(if (playing) 4 else 2), if (playing) Color.rgb(120, 190, 255) else Color.rgb(60, 70, 86))
                    }
                    isClickable = true
                    setOnClickListener { onTap() }
                    if (onHold != null) setOnLongClickListener { onHold(); true }
                    layoutParams = android.widget.GridLayout.LayoutParams().apply { width = w; height = dp(130); setMargins(dp(6), dp(6), dp(6), dp(6)) }
                }
                val logo = st?.let { Logos.cached(this, it.name) }
                if (logo != null) t.addView(ImageView(this).apply { setImageBitmap(logo); scaleType = ImageView.ScaleType.FIT_CENTER },
                    LinearLayout.LayoutParams(-1, dp(62)).apply { setMargins(dp(10), 0, dp(10), dp(4)) })
                t.addView(TextView(this).apply {
                    text = if (st == null) "+ Add\nplaying now" else if (logo != null) st.label else "${st.name}\n${st.label}"
                    gravity = Gravity.CENTER; setTextColor(Color.WHITE); textSize = if (logo != null) 18f else 22f
                })
                return t
            }
            list.forEachIndexed { i, st ->
                grid.addView(tile(st, onTap = { radio.takeSound(); radio.tuneFm(st.mhz) }, onHold = {
                    AlertDialog.Builder(this).setTitle("${st.name} ${st.label}")
                        .setItems(arrayOf("Swap for the station playing now", "Remove")) { _, which ->
                            if (which == 0) {
                                val f = radio.currentFm
                                if (f == null) Toast.makeText(this, "Turn the radio on first", Toast.LENGTH_LONG).show()
                                else list[i] = Stations.Station(radio.currentName ?: String.format(java.util.Locale.UK, "%.1f FM", f), f)
                            } else list.removeAt(i)
                            Stations.save(this, list); rebuild()
                        }.setNegativeButton("Cancel", null).show()
                }))
            }
            grid.addView(tile(null, onTap = {
                val f = radio.currentFm
                if (f == null) Toast.makeText(this, "Turn the radio on first", Toast.LENGTH_LONG).show()
                else { list.add(Stations.Station(radio.currentName ?: String.format(java.util.Locale.UK, "%.1f FM", f), f)); Stations.save(this, list); rebuild() }
            }, onHold = null))
        }
        rebuild()
        refreshGrid = { rebuild() }
        Logos.fetchMissing(this, list.map { it.name }) { runOnUiThread { if (radioDialog?.isShowing == true) { rebuild(); onStation(station.text.toString()) } } }

        dialog.setOnDismissListener { radioDialog = null; nowLogo = null; nowName = null; refreshGrid = null }
        dialog.setContentView(root)
        dialog.show()
        radioDialog = dialog
    }

    /** Opens the app chosen for [slot]. The original launcher is opened through its home screen. */
    private fun open(slot: String) {
        val pkg = prefs.getString("pkg_$slot", null) ?: defaults[slot] ?: return
        if (pkg == CarPlayBar.ZLINK) HomeWatcher.carPlayAsked() // she asked for CarPlay: let it show
        val intent = if (slot == "settings")
            homeIntentFor(pkg)?.apply { if (pkg == defaults["settings"]) putExtra("show_app_in_launcher_start", true) }
        else packageManager.getLaunchIntentForPackage(pkg)
        if (intent == null) {
            Toast.makeText(this, "Can't find $pkg - long-press to choose the app", Toast.LENGTH_LONG).show()
            return
        }
        try {
            startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (e: Exception) {
            Toast.makeText(this, "Couldn't open $pkg (${e.javaClass.simpleName}) - long-press to choose another", Toast.LENGTH_LONG).show()
        }
    }

    private fun homeIntentFor(pkg: String): Intent? {
        val home = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME).setPackage(pkg)
        val ri = packageManager.queryIntentActivities(home, 0).firstOrNull()
        return ri?.let { Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME).setComponent(ComponentName(it.activityInfo.packageName, it.activityInfo.name)) }
            ?: packageManager.getLaunchIntentForPackage(pkg)
    }

    /** Long-press: choose which app a button opens. Home-screen apps are listed first. */
    private fun choose(slot: String, title: String) {
        val pm = packageManager
        val launchers = pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)
        val homes = pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME), 0)
        val apps = (homes + launchers).map { it.activityInfo.packageName }.distinct().filter { it != packageName }
            .map { it to (runCatching { pm.getApplicationLabel(pm.getApplicationInfo(it, 0)).toString() }.getOrDefault(it)) }
            .sortedBy { it.second.lowercase() }
        AlertDialog.Builder(this)
            .setTitle("What should \"$title\" open?")
            .setItems(apps.map { "${it.second}  (${it.first})" }.toTypedArray()) { _, i ->
                prefs.edit().putString("pkg_$slot", apps[i].first).apply()
            }
            .setNeutralButton("Default") { _, _ -> prefs.edit().remove("pkg_$slot").apply() }
            .setNegativeButton("Cancel", null)
            .show()
    }

    // ---------------------------------------------------------------- logo

    private fun logoFile() = File(Store.files(this), "logo.png").also { Store.adopt(this, runCatching { File(getExternalFilesDir(null) ?: filesDir, "logo.png") }.getOrNull(), it) }

    private fun loadLogo() {
        val bmp = logoFile().takeIf { it.exists() }?.let { BitmapFactory.decodeFile(it.path) }
        logo.setImageBitmap(bmp)
        logoText.visibility = if (bmp == null) View.VISIBLE else View.GONE
    }

    private fun chooseLogo() {
        try {
            @Suppress("DEPRECATION")
            startActivityForResult(Intent(Intent.ACTION_GET_CONTENT).setType("image/*").addCategory(Intent.CATEGORY_OPENABLE), 42)
        } catch (e: Exception) {
            Toast.makeText(this, "No picture picker. Copy logo.png to ${logoFile().parent}", Toast.LENGTH_LONG).show()
        }
    }

    @Deprecated("Activity API")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        val uri = data?.data ?: return
        if (requestCode != 42 || resultCode != RESULT_OK) return
        runCatching {
            contentResolver.openInputStream(uri)!!.use { inp -> logoFile().outputStream().use { inp.copyTo(it) } }
            loadLogo()
        }.onFailure { Toast.makeText(this, "Couldn't read that picture", Toast.LENGTH_LONG).show() }
    }
}
