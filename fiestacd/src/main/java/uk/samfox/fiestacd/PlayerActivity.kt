/*
 * Fiesta CD — the CD player screen.
 *
 * Opens from Calm Launcher, and on its own when a USB CD drive is plugged in. Shows the disc
 * status, track and time, with large previous / play-pause / next / eject buttons that also
 * respond to the car's joystick (they take focus, so the rotary/arrows move between them and
 * the centre press activates them). Transport also works through the car's media buttons via
 * the player's MediaSession, even when this screen isn't on top.
 *
 * Distributed under the GNU General Public License v3.0.
 */
package uk.samfox.fiestacd

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.hardware.usb.UsbManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast

class PlayerActivity : Activity() {

    private val bg = Color.rgb(10, 14, 20)
    private val panel = Color.rgb(28, 39, 51)
    private val panelPressed = Color.rgb(44, 62, 82)
    private val accent = Color.rgb(74, 144, 217)
    private val textMain = Color.rgb(235, 240, 245)
    private val textDim = Color.rgb(150, 165, 180)

    private lateinit var status: TextView
    private lateinit var timeLine: TextView
    private lateinit var playButton: TextView
    private lateinit var floatButton: TextView

    private val cdListener: () -> Unit = { refresh() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        setContentView(buildScreen())
        CdPlayerService.send(this, CdPlayerService.ACTION_RESCAN)
        handleUsbAttach(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleUsbAttach(intent)
    }

    private fun handleUsbAttach(intent: Intent?) {
        if (intent?.action == UsbManager.ACTION_USB_DEVICE_ATTACHED) {
            CdPlayerService.send(this, CdPlayerService.ACTION_RESCAN)
        }
    }

    override fun onResume() {
        super.onResume()
        CdState.addListener(cdListener)
        refresh()
    }

    override fun onPause() {
        CdState.removeListener(cdListener)
        super.onPause()
    }

    /** Back to the home screen (Fiesta Home). The CD keeps playing in the background. */
    private fun goHome() {
        runCatching {
            startActivity(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
    }

    override fun onBackPressed() = goHome()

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

    private fun buildScreen(): View {
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setBackgroundColor(bg)
            setPadding(dp(24), dp(16), dp(24), dp(24))
        }

        // Top bar: ⌂ Home (back to Fiesta Home) and the title. The music keeps playing.
        val top = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        val home = text(26f, textMain, bold = true).apply {
            this.text = "⌂  Home"
            background = rounded(panel)
            setPadding(dp(22), dp(10), dp(22), dp(10))
            isClickable = true
            isFocusable = true
            setOnClickListener { goHome() }
        }
        top.addView(home, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        val title = text(22f, textDim).apply {
            this.text = "CD"
            gravity = Gravity.END or Gravity.CENTER_VERTICAL
        }
        top.addView(title, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        col.addView(top, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        status = text(40f, textMain, bold = true)
        col.addView(status, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        powerNote = text(22f, textDim).apply {
            this.text = "The CD drive isn't getting enough power. Check the charger in the lighter socket is plugged in, and the engine is running."
            visibility = View.GONE
        }
        col.addView(powerNote)
        timeLine = text(24f, textDim)
        col.addView(timeLine)

        val buttons = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        buttonRow = buttons
        fun button(label: String, action: String): TextView = text(36f, textMain, bold = true).apply {
            this.text = label
            background = rounded(panel)
            isClickable = true
            isFocusable = true // so the car's joystick can move onto it and press it
            setOnTouchListener { v, e ->
                when (e.actionMasked) {
                    android.view.MotionEvent.ACTION_DOWN -> v.background = rounded(panelPressed)
                    android.view.MotionEvent.ACTION_UP, android.view.MotionEvent.ACTION_CANCEL -> v.background = rounded(panel)
                }
                false
            }
            setOnClickListener { CdPlayerService.send(this@PlayerActivity, action) }
        }
        val lp = { LinearLayout.LayoutParams(0, dp(110), 1f).apply { marginStart = dp(8); marginEnd = dp(8) } }
        buttons.addView(button("⏮", CdPlayerService.ACTION_PREV), lp())
        playButton = button("▶", CdPlayerService.ACTION_TOGGLE)
        buttons.addView(playButton, lp())
        buttons.addView(button("⏭", CdPlayerService.ACTION_NEXT), lp())
        buttons.addView(button("⏏", CdPlayerService.ACTION_EJECT).apply { tag = "eject" }, lp())
        col.addView(buttons, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(20) })

        // Floating controls toggle + auto-play toggle
        val switches = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        floatButton = text(20f, textMain).apply {
            background = rounded(panel)
            setPadding(dp(16), dp(14), dp(16), dp(14))
            isClickable = true
            isFocusable = true
            setOnClickListener { toggleFloating() }
        }
        switches.addView(floatButton, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = dp(8); marginEnd = dp(8) })
        val autoPlayButton = text(20f, textMain).apply {
            background = rounded(panel)
            setPadding(dp(16), dp(14), dp(16), dp(14))
            isClickable = true
            isFocusable = true
            fun label() { text = "Auto-play a disc: " + (if (autoPlayOn()) "ON" else "OFF") }
            label()
            setOnClickListener {
                val p = getSharedPreferences("fiestacd", MODE_PRIVATE)
                p.edit().putBoolean("cdAutoPlay", !autoPlayOn()).apply()
                label()
            }
        }
        switches.addView(autoPlayButton, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = dp(8); marginEnd = dp(8) })
        col.addView(switches, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(16) })

        playButton.requestFocus()
        return col
    }

    // ---------------------------------------------------------------- state

    private fun autoPlayOn() = getSharedPreferences("fiestacd", MODE_PRIVATE).getBoolean("cdAutoPlay", true)

    private fun floatOn() = getSharedPreferences("fiestacd", MODE_PRIVATE).getBoolean("floatControls", true)

    private lateinit var powerNote: TextView
    private lateinit var buttonRow: LinearLayout

    private fun refresh() {
        // Fiesta: greyed out with a note while the drive is short of power
        val low = CdState.lowPower
        powerNote.visibility = if (low) View.VISIBLE else View.GONE
        buttonRow.alpha = if (low) 0.3f else 1f
        for (i in 0 until buttonRow.childCount) {
            val b = buttonRow.getChildAt(i)
            // Eject still works so a disc can always come out
            if (b.tag != "eject") { b.isEnabled = !low; b.isClickable = !low }
        }
        if (low) {
            status.text = CdState.LOW_POWER_TEXT
            timeLine.text = ""
            playButton.text = "▶"
            floatButton.text = "Floating controls: " + (if (floatOn()) "ON" else "OFF")
            return
        }
        status.text = when (CdState.status) {
            CdState.Status.PLAYING, CdState.Status.PAUSED -> "Track ${CdState.track} of ${CdState.trackCount}"
            else -> CdState.shortText()
        }
        timeLine.text = when (CdState.status) {
            CdState.Status.PLAYING, CdState.Status.PAUSED -> CdState.timeText()
            else -> ""
        }
        playButton.text = if (CdState.status == CdState.Status.PLAYING) "⏸" else "▶"
        floatButton.text = "Floating controls: " + (if (floatOn()) "ON" else "OFF")
    }

    // ---------------------------------------------------------------- floating controls permission

    private fun toggleFloating() {
        val p = getSharedPreferences("fiestacd", MODE_PRIVATE)
        if (floatOn()) {
            p.edit().putBoolean("floatControls", false).apply()
            FloatingControlsService.hide(this)
            refresh()
            return
        }
        // Turning it on
        if (!FloatingControlsService.canShow(this)) {
            AlertDialog.Builder(this)
                .setTitle("Allow the floating controls")
                .setMessage("To show the CD controls on top of CarPlay and the map, allow Fiesta CD to \"display over other apps\" on the next screen, then press Back.")
                .setPositiveButton("OK") { _, _ ->
                    runCatching {
                        startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName"))
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                    }
                    p.edit().putBoolean("floatControls", true).apply()
                }
                .setNegativeButton("Not now", null)
                .show()
            return
        }
        p.edit().putBoolean("floatControls", true).apply()
        val hasDisc = CdState.status == CdState.Status.READY || CdState.status == CdState.Status.PLAYING ||
            CdState.status == CdState.Status.PAUSED
        if (hasDisc) FloatingControlsService.show(this) else Toast.makeText(this, "Will appear when a disc is in", Toast.LENGTH_SHORT).show()
        refresh()
    }
}
