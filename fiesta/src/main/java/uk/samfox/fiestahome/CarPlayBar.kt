package uk.samfox.fiestahome

import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.Log
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextClock
import android.widget.TextView

/**
 * A thin bar along the bottom of the screen while CarPlay (ZLink) is showing: "⌂ Fiesta Home", the date,
 * the time and the outside temperature. Tapping anywhere on it goes back to Fiesta Home.
 * Drawn by the HomeWatcher accessibility service, so it sits on top of ZLink without extra permissions.
 */
class CarPlayBar(private val ctx: Context) {
    companion object {
        const val ZLINK = "com.zjinnova.zlink"
        private const val TAG = "FiestaBar"
    }

    private val wm = ctx.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val main = Handler(Looper.getMainLooper())
    private var bar: View? = null
    private var tempView: TextView? = null
    private val tick = object : Runnable {
        override fun run() { tempView?.text = OutsideTemp.text(ctx); main.postDelayed(this, 30_000) }
    }

    private fun dp(v: Int) = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), ctx.resources.displayMetrics).toInt()

    val showing get() = bar != null

    fun show() {
        if (bar != null) return
        runCatching {
            fun label(size: Float, bold: Boolean = false) = TextView(ctx).apply {
                setTextColor(Color.WHITE); textSize = size; if (bold) typeface = Typeface.DEFAULT_BOLD
                setPadding(dp(14), 0, dp(14), 0); gravity = Gravity.CENTER_VERTICAL
            }
            val row = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                setBackgroundColor(Color.argb(225, 0, 0, 0))
                setOnClickListener { goHome() }
            }
            row.addView(label(20f, true).apply { text = "⌂  Fiesta Home" })
            row.addView(View(ctx), LinearLayout.LayoutParams(0, 1, 1f))
            row.addView(TextClock(ctx).apply {
                format12Hour = "EEE d MMM"; format24Hour = "EEE d MMM"
                setTextColor(Color.LTGRAY); textSize = 18f; setPadding(dp(14), 0, dp(14), 0)
            })
            row.addView(TextClock(ctx).apply {
                format12Hour = "HH:mm"; format24Hour = "HH:mm"
                setTextColor(Color.WHITE); textSize = 22f; typeface = Typeface.DEFAULT_BOLD; setPadding(dp(14), 0, dp(14), 0)
            })
            tempView = label(20f).apply { text = OutsideTemp.text(ctx) }
            row.addView(tempView)
            val lp = WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT, dp(46),
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT).apply { gravity = Gravity.BOTTOM }
            wm.addView(row, lp)
            bar = row
            main.post(tick)
            Log.i(TAG, "CarPlay showing - bottom bar on")
        }.onFailure { Log.w(TAG, "couldn't show the bar: $it") }
    }

    fun hide() {
        main.removeCallbacks(tick)
        val v = bar ?: return
        bar = null; tempView = null
        runCatching { wm.removeView(v) }
        Log.i(TAG, "bottom bar off")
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
