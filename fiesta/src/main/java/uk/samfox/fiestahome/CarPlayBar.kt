package uk.samfox.fiestahome

import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.net.Uri
import android.provider.Settings
import android.util.Log
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.TextView

/**
 * A small round "⌂" home button floating over CarPlay (ZLink). Tap it to go back to Fiesta Home; drag it
 * anywhere and it stays there (remembered). A bar along the bottom would cover CarPlay's own buttons, and
 * CarPlay's picture can't be squeezed up to make room: ZLink sets the CarPlay screen size with the iPhone
 * once, when it starts, so shrinking the screen afterwards would leave it cut off or stretched.
 * Drawn by the HomeWatcher accessibility service, so it sits on top of ZLink without extra permissions.
 */
private const val FLOATING_BUTTON = false
private var loggedOff = false

class CarPlayBar(private val ctx: Context) {
    companion object {
        const val ZLINK = "com.zjinnova.zlink"
        private const val TAG = "FiestaBar"
    }

    private val wm = ctx.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private var bar: View? = null
    private val prefs by lazy { Store.prefs(ctx, "homebutton") }

    private fun dp(v: Int) = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), ctx.resources.displayMetrics).toInt()

    val showing get() = bar != null

    fun show() {
        // 25 Dec: NOTHING is drawn over CarPlay any more - no floating button, no overlay of any kind, so
        // nothing can sit over ZLink or get in the way of its touches. The unit's own home key (left edge)
        // takes you back to Fiesta Home.
        if (!FLOATING_BUTTON) { if (!loggedOff) { loggedOff = true; Log.i(TAG, "CarPlay showing - no overlay drawn over it") }; return }
        if (bar != null) return
        runCatching {
            val size = dp(64)
            val b = TextView(ctx).apply {
                text = "⌂"; textSize = 30f; setTextColor(Color.WHITE); gravity = Gravity.CENTER
                typeface = Typeface.DEFAULT_BOLD
                background = android.graphics.drawable.GradientDrawable().apply {
                    shape = android.graphics.drawable.GradientDrawable.OVAL
                    setColor(Color.argb(170, 0, 0, 0)); setStroke(dp(2), Color.argb(200, 255, 255, 255))
                }
            }
            val dm = ctx.resources.displayMetrics
            val lp = WindowManager.LayoutParams(size, size,
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT).apply {
                gravity = Gravity.TOP or Gravity.START
                // Default: right-hand edge, just above the bottom
                x = prefs.getInt("x", dm.widthPixels - size - dp(12))
                y = prefs.getInt("y", dm.heightPixels - size - dp(90))
            }
            // Tap = home; drag = move (and remember where)
            var downX = 0f; var downY = 0f; var startX = 0; var startY = 0; var moved = false
            b.setOnTouchListener { _, e ->
                when (e.action) {
                    android.view.MotionEvent.ACTION_DOWN -> { downX = e.rawX; downY = e.rawY; startX = lp.x; startY = lp.y; moved = false }
                    android.view.MotionEvent.ACTION_MOVE -> {
                        val dx = e.rawX - downX; val dy = e.rawY - downY
                        if (moved || Math.abs(dx) > dp(8) || Math.abs(dy) > dp(8)) {
                            moved = true
                            lp.x = (startX + dx).toInt().coerceIn(0, dm.widthPixels - size)
                            lp.y = (startY + dy).toInt().coerceIn(0, dm.heightPixels - size)
                            runCatching { wm.updateViewLayout(b, lp) }
                        }
                    }
                    android.view.MotionEvent.ACTION_UP -> {
                        if (moved) prefs.edit().putInt("x", lp.x).putInt("y", lp.y).apply() else goHome()
                    }
                }
                true
            }
            wm.addView(b, lp)
            bar = b
            Log.i(TAG, "CarPlay showing - home button on")
            OutsideTemp.text(ctx) // logs the temperature-like settings once, to find the Fiesta's outside temp
        }.onFailure { Log.w(TAG, "couldn't show the home button: $it") }
    }

    fun hide() {
        val v = bar ?: return
        bar = null
        runCatching { wm.removeView(v) }
        Log.i(TAG, "home button off")
    }

    private fun goHome() {
        hide()
        runCatching {
            ctx.startActivity(Intent(ctx, HomeActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT))
        }
    }
}

/**
 * Outside temperature from the car's CAN box, if it reports one. NWD's CAN app keeps car values in
 * Settings.System; the Fiesta's key isn't known yet, so every temperature-like key is logged once
 * (so the right one can be picked from the logs) and any "outside"-looking one is shown.
 */
object OutsideTemp {
    private var logged = false
    private var key: String? = null

    fun text(c: Context): String {
        val rows = runCatching {
            val out = ArrayList<Pair<String, String>>()
            c.contentResolver.query(Uri.parse("content://settings/system"), arrayOf("name", "value"),
                "name LIKE '%temp%'", null, null)?.use { cur ->
                while (cur.moveToNext()) out += (cur.getString(0) ?: "") to (cur.getString(1) ?: "")
            }
            out
        }.getOrDefault(arrayListOf())
        if (!logged) { logged = true; Log.i("FiestaBar", "temperature-like settings: $rows") }
        if (key == null) key = rows.firstOrNull { (n, v) ->
            (n.contains("out", true) || n.contains("ext", true) || n.contains("ambient", true)) &&
                !n.contains("display", true) && !n.contains("switch", true) && v.trim().toDoubleOrNull() != null
        }?.first
        val v = key?.let { k -> runCatching { Settings.System.getString(c.contentResolver, k) }.getOrNull() }?.trim()?.toDoubleOrNull()
            ?: return ""
        return "${Math.round(v)}°C"
    }
}
