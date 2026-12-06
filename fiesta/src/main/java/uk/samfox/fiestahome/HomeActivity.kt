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
import android.hardware.usb.UsbManager
import android.os.Bundle
import android.os.SystemClock
import android.provider.Settings
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextClock
import android.widget.TextView
import android.widget.Toast
import java.io.File

/**
 * Fiesta Home: logo (top left), time (top middle), date (top right),
 * then three equal panels: CarPlay · CD · Radio / Ford SatNav (right box split in two).
 *
 * Tap the logo to open the unit's original launcher (its car settings, radio, etc.).
 * Long-press the time for the setup menu (choose apps, all apps, Android settings).
 * Long-press the logo, CarPlay, Radio or Ford SatNav to choose which app it opens.
 */
class HomeActivity : Activity() {

    private lateinit var prefs: SharedPreferences
    private lateinit var root: FrameLayout
    private lateinit var cdSubtitle: TextView
    private lateinit var cdOverlay: View
    private lateinit var cdStatus: TextView
    private lateinit var cdTime: TextView
    private lateinit var playButton: TextView
    private lateinit var logo: ImageView
    private lateinit var logoPlaceholder: TextView

    private val bg = Color.rgb(10, 14, 20)
    private val panel = Color.rgb(28, 39, 51)
    private val panelPressed = Color.rgb(44, 62, 82)
    private val accent = Color.rgb(74, 144, 217)
    private val textMain = Color.rgb(235, 240, 245)
    private val textDim = Color.rgb(150, 165, 180)

    private val cdListener: () -> Unit = { refreshCd() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = getSharedPreferences("home", MODE_PRIVATE)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        root = FrameLayout(this).apply { setBackgroundColor(bg) }
        root.addView(buildHome())
        cdOverlay = buildCdScreen().also { it.visibility = View.GONE }
        root.addView(cdOverlay)
        setContentView(root)
        CdPlayerService.send(this, CdPlayerService.ACTION_RESCAN)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (intent.action == UsbManager.ACTION_USB_DEVICE_ATTACHED) {
            CdPlayerService.send(this, CdPlayerService.ACTION_RESCAN)
        } else {
            cdOverlay.visibility = View.GONE // pressing Home always returns to the three panels
        }
    }

    override fun onResume() {
        super.onResume()
        CdState.addListener(cdListener)
        refreshCd()
        loadLogo()
        autoStartCarPlayOncePerBoot()
        // Back from the original launcher (by any route): remove the floating button and close that launcher
        FloatingBackService.hide(this)
        prefs.getString("closeOnReturn", null)?.let {
            prefs.edit().remove("closeOnReturn").apply()
            FloatingBackService.closeApp(this, it)
        }
    }

    override fun onPause() {
        CdState.removeListener(cdListener)
        super.onPause()
    }

    // Any other app now covers Fiesta Home (CarPlay, Radio, Ford SatNav, original launcher...):
    // show the floating Home button on top of it. onResume hides it again.
    override fun onStop() {
        super.onStop()
        if (FloatingBackService.canShow(this)) {
            FloatingBackService.show(this, prefs.getString("closeOnReturn", null))
        }
    }

    @Deprecated("Launcher: Back only closes the CD screen")
    override fun onBackPressed() {
        if (cdOverlay.visibility == View.VISIBLE) cdOverlay.visibility = View.GONE
    }

    // ---------------------------------------------------------------- layout

    private fun dp(v: Int) = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), resources.displayMetrics).toInt()

    private fun rounded(color: Int) = GradientDrawable().apply {
        cornerRadius = dp(18).toFloat()
        setColor(color)
    }

    private fun text(size: Float, color: Int, bold: Boolean = false) = TextView(this).apply {
        setTextSize(TypedValue.COMPLEX_UNIT_SP, size)
        setTextColor(color)
        typeface = Typeface.create(if (bold) "sans-serif-medium" else "sans-serif-light", Typeface.NORMAL)
        gravity = Gravity.CENTER
    }

    private fun buildHome(): View {
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(10), dp(16), dp(16))
        }

        // Top bar: logo · time · date
        val top = FrameLayout(this)
        // Logo = button to the unit's original launcher (car settings live there)
        val logoBox = FrameLayout(this).apply {
            setOnClickListener { openApp("factory") }
            setOnLongClickListener { pickApp("factory"); true }
        }
        logo = ImageView(this).apply { scaleType = ImageView.ScaleType.FIT_START; adjustViewBounds = true }
        logoBox.addView(logo, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        logoPlaceholder = text(18f, textDim).apply {
            this.text = "⚙ Car"
            gravity = Gravity.START or Gravity.CENTER_VERTICAL
        }
        logoBox.addView(logoPlaceholder, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        top.addView(logoBox, FrameLayout.LayoutParams(dp(140), dp(48), Gravity.START or Gravity.CENTER_VERTICAL))
        val time = TextClock(this).apply {
            format12Hour = "HH:mm"; format24Hour = "HH:mm"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 30f)
            setTextColor(textMain)
            typeface = Typeface.create("sans-serif-light", Typeface.NORMAL)
            setOnLongClickListener { showSetupMenu(); true }
        }
        top.addView(time, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER))
        val date = TextClock(this).apply {
            format12Hour = "EEE d MMM"; format24Hour = "EEE d MMM"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f)
            setTextColor(textDim)
            typeface = Typeface.create("sans-serif-light", Typeface.NORMAL)
        }
        top.addView(date, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.END or Gravity.CENTER_VERTICAL))
        col.addView(top, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(56)))

        // Three equal panels
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        row.addView(buildPanel("CarPlay", null, { openApp("carplay") }, { pickApp("carplay") }), panelParams())
        val cd = buildPanel("CD", "", { showCdScreen() }, null)
        cdSubtitle = cd.getChildAt(1) as TextView
        row.addView(cd, panelParams())
        // Right-hand box split in two: Radio on top, Ford SatNav underneath
        val right = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        right.addView(buildPanel("Radio", null, { openApp("radio") }, { pickApp("radio") }, 34f),
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f).apply { bottomMargin = dp(8) })
        right.addView(buildPanel("Ford SatNav", null, { openApp("satnav") }, { pickApp("satnav") }, 30f),
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f).apply { topMargin = dp(8) })
        row.addView(right, panelParams())
        col.addView(row, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f).apply { topMargin = dp(10) })
        return col
    }

    private fun panelParams() = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f).apply {
        marginStart = dp(8); marginEnd = dp(8)
    }

    private fun buildPanel(title: String, subtitle: String?, onTap: () -> Unit, onLong: (() -> Unit)?, titleSize: Float = 40f): LinearLayout {
        val p = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            background = rounded(panel)
            isClickable = true
            setOnTouchListener { v, e ->
                when (e.actionMasked) {
                    android.view.MotionEvent.ACTION_DOWN -> v.background = rounded(panelPressed)
                    android.view.MotionEvent.ACTION_UP, android.view.MotionEvent.ACTION_CANCEL -> v.background = rounded(panel)
                }
                false
            }
            setOnClickListener { onTap() }
            if (onLong != null) setOnLongClickListener { onLong(); true }
        }
        p.addView(text(titleSize, textMain, bold = true).apply { this.text = title; gravity = Gravity.CENTER })
        val sub = text(18f, textDim).apply { this.text = subtitle ?: "" }
        p.addView(sub, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(8) })
        if (subtitle == null) sub.visibility = View.GONE
        return p
    }

    private fun buildCdScreen(): View {
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setBackgroundColor(bg)
            isClickable = true
            setPadding(dp(24), dp(16), dp(24), dp(24))
        }
        val back = text(22f, accent).apply {
            this.text = "‹  Home"
            gravity = Gravity.START or Gravity.CENTER_VERTICAL
            setPadding(dp(8), dp(8), dp(24), dp(8))
            setOnClickListener { cdOverlay.visibility = View.GONE }
        }
        col.addView(back, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        cdStatus = text(40f, textMain, bold = true)
        col.addView(cdStatus, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        cdTime = text(24f, textDim)
        col.addView(cdTime)

        val buttons = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        fun button(label: String, action: String): TextView = text(36f, textMain, bold = true).apply {
            this.text = label
            background = rounded(panel)
            setOnClickListener { CdPlayerService.send(this@HomeActivity, action) }
        }
        val lp = { LinearLayout.LayoutParams(0, dp(110), 1f).apply { marginStart = dp(8); marginEnd = dp(8) } }
        buttons.addView(button("⏮", CdPlayerService.ACTION_PREV), lp())
        playButton = button("▶", CdPlayerService.ACTION_TOGGLE)
        buttons.addView(playButton, lp())
        buttons.addView(button("⏭", CdPlayerService.ACTION_NEXT), lp())
        buttons.addView(button("⏏", CdPlayerService.ACTION_EJECT), lp())
        col.addView(buttons, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(20) })
        return col
    }

    // ---------------------------------------------------------------- CD

    private fun showCdScreen() {
        cdOverlay.visibility = View.VISIBLE
        refreshCd()
        // Tapping CD with a disc in and nothing playing starts it, like pressing CD on the old radio
        if (CdState.status == CdState.Status.READY || CdState.status == CdState.Status.PAUSED) {
            CdPlayerService.send(this, CdPlayerService.ACTION_PLAY)
        }
    }

    private fun refreshCd() {
        if (!::cdSubtitle.isInitialized) return
        cdSubtitle.text = CdState.shortText()
        cdStatus.text = when (CdState.status) {
            CdState.Status.PLAYING, CdState.Status.PAUSED -> "Track ${CdState.track}"
            else -> CdState.shortText()
        }
        cdTime.text = when (CdState.status) {
            CdState.Status.PLAYING, CdState.Status.PAUSED -> "${CdState.timeText()}   ·   ${CdState.trackCount} tracks"
            else -> ""
        }
        playButton.text = if (CdState.status == CdState.Status.PLAYING) "⏸" else "▶"
    }

    // ---------------------------------------------------------------- opening apps

    /** Logo button: opens the unit's original launcher with a floating Home button on top. */
    /** Asks once for "display over other apps" (needed for the floating Home button), then runs [then]. */
    private fun withOverlayPermission(then: () -> Unit) {
        if (!FloatingBackService.canShow(this) && !prefs.getBoolean("overlayAsked", false)) {
            prefs.edit().putBoolean("overlayAsked", true).apply()
            AlertDialog.Builder(this)
                .setTitle("Allow the floating Home button")
                .setMessage("To show a Home button on top of CarPlay, the radio, the sat-nav and the original launcher, allow Fiesta Home to \"display over other apps\" on the next screen, then press Back.")
                .setPositiveButton("OK") { _, _ ->
                    runCatching {
                        startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, android.net.Uri.parse("package:$packageName"))
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                    }
                }
                .setNegativeButton("Not now") { _, _ -> then() }
                .show()
            return
        }
        then()
    }

    private fun slotPkg(slot: String) =
        prefs.getString("app_$slot", null)?.let { ComponentName.unflattenFromString(it)?.packageName }

    /**
     * Opens an app that gets force-closed when the floating Home button brings her back
     * (the original launcher and the Ford SatNav, so they don't hog the 2GB of memory).
     * Never closes the radio or CarPlay, even if they live in the same app.
     */
    private fun openAndCloseOnReturn(slot: String) {
        val pkg = slotPkg(slot)
        if (pkg == null) { pickApp(slot); return }
        val keep = setOf(slotPkg("radio"), slotPkg("carplay"))
        if (pkg !in keep) prefs.edit().putString("closeOnReturn", pkg).apply()
        launch(slot)
    }

    private fun openApp(slot: String) {
        withOverlayPermission {
            when (slot) {
                "factory", "satnav" -> openAndCloseOnReturn(slot)
                else -> launch(slot)
            }
        }
    }

    private fun launch(slot: String) {
        val comp = prefs.getString("app_$slot", null)
        if (comp == null) { pickApp(slot); return }
        val cn = ComponentName.unflattenFromString(comp)
        try {
            startActivity(Intent(Intent.ACTION_MAIN).setComponent(cn)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED))
        } catch (e: Exception) {
            Toast.makeText(this, "That app isn't available. Long-press to choose another.", Toast.LENGTH_LONG).show()
        }
    }

    /** Apps that can be opened. includeHome also lists other launchers (e.g. the unit's original one). */
    private fun launchableApps(includeHome: Boolean = false): List<Pair<String, ComponentName>> {
        val found = LinkedHashMap<String, Pair<String, ComponentName>>()
        val intents = mutableListOf(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER))
        if (includeHome) intents.add(0, Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME))
        for (i in intents) {
            for (r in packageManager.queryIntentActivities(i, 0)) {
                if (r.activityInfo.packageName == packageName) continue
                val cn = ComponentName(r.activityInfo.packageName, r.activityInfo.name)
                val home = i.hasCategory(Intent.CATEGORY_HOME)
                val label = r.loadLabel(packageManager).toString() + if (home) "  (launcher)" else ""
                found.putIfAbsent(cn.flattenToString(), label to cn)
            }
        }
        return found.values.sortedWith(compareBy({ !it.first.endsWith("(launcher)") }, { it.first.lowercase() }))
    }

    private fun pickApp(slot: String) {
        val apps = launchableApps(includeHome = slot == "factory")
        AlertDialog.Builder(this)
            .setTitle(when (slot) {
                "carplay" -> "Which app is CarPlay?"
                "radio" -> "Which app is the radio?"
                "satnav" -> "Which app is the Ford SatNav?"
                else -> "Which app should the logo open? (usually the original launcher)"
            })
            .setItems(apps.map { it.first }.toTypedArray()) { _, which ->
                prefs.edit().putString("app_$slot", apps[which].second.flattenToString()).apply()
                Toast.makeText(this, "Saved: ${apps[which].first}", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    /** Opens CarPlay by itself once after each start of the car (if switched on in the setup menu). */
    private fun autoStartCarPlayOncePerBoot() {
        if (!prefs.getBoolean("autoCarPlay", true)) return
        if (prefs.getString("app_carplay", null) == null) return
        // Boot time to the nearest minute identifies this "start of the car"
        val bootId = (System.currentTimeMillis() - SystemClock.elapsedRealtime()) / 60_000
        if (prefs.getLong("lastBootId", -1) == bootId) return
        prefs.edit().putLong("lastBootId", bootId).apply()
        root.postDelayed({ openApp("carplay") }, 1500)
    }

    // ---------------------------------------------------------------- setup menu (long-press the time)

    private fun showSetupMenu() {
        val autoCp = prefs.getBoolean("autoCarPlay", true)
        val autoCd = prefs.getBoolean("cdAutoPlay", true)
        val items = arrayOf(
            "Choose the CarPlay app",
            "Choose the Radio app",
            "Choose the Ford SatNav app",
            "Choose what the logo opens (original launcher)",
            "Open CarPlay when the car starts: " + (if (autoCp) "ON" else "OFF"),
            "Play a CD as soon as it goes in: " + (if (autoCd) "ON" else "OFF"),
            "All apps",
            "Android settings",
            "Logo: put logo.png in " + logoFile().parent,
        )
        AlertDialog.Builder(this)
            .setTitle("Fiesta Home setup")
            .setItems(items) { _, which ->
                when (which) {
                    0 -> pickApp("carplay")
                    1 -> pickApp("radio")
                    2 -> pickApp("satnav")
                    3 -> pickApp("factory")
                    4 -> prefs.edit().putBoolean("autoCarPlay", !autoCp).apply()
                    5 -> prefs.edit().putBoolean("cdAutoPlay", !autoCd).apply()
                    6 -> showAllApps()
                    7 -> startActivity(Intent(Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                    8 -> loadLogo()
                }
            }
            .setNegativeButton("Close", null)
            .show()
    }

    private fun showAllApps() {
        val apps = launchableApps()
        AlertDialog.Builder(this)
            .setTitle("All apps")
            .setItems(apps.map { it.first }.toTypedArray()) { _, which ->
                runCatching {
                    startActivity(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
                        .setComponent(apps[which].second).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                }
            }
            .setNegativeButton("Close", null)
            .show()
    }

    // ---------------------------------------------------------------- logo (your own image file)

    private fun logoFile(): File = File(getExternalFilesDir(null) ?: filesDir, "logo.png")

    private fun loadLogo() {
        val f = logoFile()
        if (f.exists()) {
            logo.setImageBitmap(BitmapFactory.decodeFile(f.absolutePath))
            logo.visibility = View.VISIBLE
            logoPlaceholder.visibility = View.GONE
        } else {
            logo.visibility = View.INVISIBLE
            logoPlaceholder.visibility = View.VISIBLE
        }
    }
}
