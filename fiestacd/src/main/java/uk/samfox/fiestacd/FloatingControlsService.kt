/*
 * Fiesta CD — floating controls bar.
 *
 * A small, draggable bar that floats on top of every screen (CarPlay, the map, anything),
 * so the CD can be controlled without leaving what's on screen. Shows the track and time,
 * with previous / play-pause / next / eject, and an ✕ to tuck it away.
 *
 * The overlay pattern is adapted from FloatingBackService.kt in the Fiesta Home module.
 * Distributed under the GNU General Public License v3.0.
 */
package uk.samfox.fiestacd

import android.app.Service
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.provider.Settings
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.math.abs

class FloatingControlsService : Service() {

    companion object {
        /** Overlay permission: granted automatically for a platform-signed app; otherwise asked once. */
        fun canShow(ctx: Context) = Build.VERSION.SDK_INT < 23 || Settings.canDrawOverlays(ctx)

        fun show(ctx: Context) {
            if (!canShow(ctx)) return
            ctx.startService(Intent(ctx, FloatingControlsService::class.java))
        }

        fun hide(ctx: Context) {
            ctx.stopService(Intent(ctx, FloatingControlsService::class.java))
        }
    }

    private lateinit var wm: WindowManager
    private val main = Handler(Looper.getMainLooper())
    private var bar: View? = null
    private var trackText: TextView? = null
    private var playButton: TextView? = null
    private val listener: () -> Unit = { main.post { refresh() } }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (bar == null) addBar()
        return START_NOT_STICKY
    }

    private fun dp(v: Int) = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), resources.displayMetrics).toInt()

    private fun button(glyph: String, action: String): TextView = TextView(this).apply {
        text = glyph
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 24f)
        setTextColor(Color.WHITE)
        gravity = Gravity.CENTER
        setPadding(dp(10), dp(6), dp(10), dp(6))
        isClickable = true
        setOnClickListener { CdPlayerService.send(this@FloatingControlsService, action) }
    }

    private fun addBar() {
        wm = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        val prefs = getSharedPreferences("fiestacd", MODE_PRIVATE)

        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(6), dp(4), dp(6), dp(4))
            background = GradientDrawable().apply {
                cornerRadius = dp(26).toFloat()
                setColor(Color.argb(235, 18, 24, 32))
                setStroke(dp(1), Color.argb(150, 120, 150, 180))
            }
            elevation = dp(8).toFloat()
        }

        // Drag handle: a grip plus the track/time text. Dragging here moves the whole bar.
        val handle = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(8), dp(2), dp(10), dp(2))
        }
        handle.addView(TextView(this).apply {
            text = "⠿"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f)
            setTextColor(Color.argb(170, 150, 170, 190))
            setPadding(0, 0, dp(8), 0)
        })
        trackText = TextView(this).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            setTextColor(Color.rgb(235, 240, 245))
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            maxLines = 1
            text = "CD"
        }
        handle.addView(trackText)
        row.addView(handle)

        row.addView(button("⏮", CdPlayerService.ACTION_PREV))
        playButton = button("▶", CdPlayerService.ACTION_TOGGLE)
        row.addView(playButton)
        row.addView(button("⏭", CdPlayerService.ACTION_NEXT))
        row.addView(button("⏏", CdPlayerService.ACTION_EJECT))
        row.addView(TextView(this).apply {
            text = "✕"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f)
            setTextColor(Color.argb(200, 200, 150, 150))
            gravity = Gravity.CENTER
            setPadding(dp(10), dp(6), dp(8), dp(6))
            isClickable = true
            // ✕ tucks the bar away and stops it coming back on its own until switched on again in Fiesta CD.
            setOnClickListener {
                prefs.edit().putBoolean("floatControls", false).apply()
                hide(this@FloatingControlsService)
            }
        })

        @Suppress("DEPRECATION")
        val type = if (Build.VERSION.SDK_INT >= 26) WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
            else WindowManager.LayoutParams.TYPE_PHONE
        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT, type,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = prefs.getInt("floatX", dp(24))
            y = prefs.getInt("floatY", dp(24))
        }

        // Drag the handle to move; a tap on it does nothing (the buttons do the work).
        var downX = 0f; var downY = 0f; var startX = 0; var startY = 0; var moved = false
        handle.setOnTouchListener { _, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = e.rawX; downY = e.rawY; startX = lp.x; startY = lp.y; moved = false; true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = e.rawX - downX; val dy = e.rawY - downY
                    if (abs(dx) > dp(6) || abs(dy) > dp(6)) moved = true
                    if (moved) {
                        lp.x = startX + dx.toInt(); lp.y = startY + dy.toInt()
                        runCatching { wm.updateViewLayout(bar, lp) }
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (moved) prefs.edit().putInt("floatX", lp.x).putInt("floatY", lp.y).apply()
                    true
                }
                else -> false
            }
        }

        runCatching { wm.addView(row, lp) }.onSuccess {
            bar = row
            CdState.addListener(listener)
            refresh()
        }
    }

    private fun refresh() {
        trackText?.text = when (CdState.status) {
            CdState.Status.PLAYING, CdState.Status.PAUSED ->
                "Track ${CdState.track}/${CdState.trackCount}   ${CdState.timeText()}"
            else -> CdState.shortText()
        }
        playButton?.text = if (CdState.status == CdState.Status.PLAYING) "⏸" else "▶"
    }

    override fun onDestroy() {
        CdState.removeListener(listener)
        bar?.let { runCatching { wm.removeView(it) } }
        bar = null
        super.onDestroy()
    }
}
