package uk.samfox.fiestahome

import android.app.ActivityManager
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
import android.widget.TextView
import kotlin.math.abs

/**
 * A round "Home" button that floats on top of every app while the unit's original launcher is open.
 * Drag it anywhere (its position is remembered). Tap it to go back to Fiesta Home and close the
 * original launcher so it stops using memory in the background.
 */
class FloatingBackService : Service() {

    companion object {
        const val EXTRA_PACKAGE = "pkg"

        fun canShow(ctx: Context) = Build.VERSION.SDK_INT < 23 || Settings.canDrawOverlays(ctx)

        fun show(ctx: Context, packageToClose: String?) {
            if (!canShow(ctx)) return
            ctx.startService(Intent(ctx, FloatingBackService::class.java).putExtra(EXTRA_PACKAGE, packageToClose))
        }

        fun hide(ctx: Context) {
            ctx.stopService(Intent(ctx, FloatingBackService::class.java))
        }

        /** Closes an app that is now in the background (only works once it is no longer on screen). */
        fun closeApp(ctx: Context, pkg: String?) {
            if (pkg.isNullOrEmpty() || pkg == ctx.packageName) return
            val am = ctx.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
            Handler(Looper.getMainLooper()).postDelayed({ runCatching { am.killBackgroundProcesses(pkg) } }, 1200)
        }
    }

    private lateinit var wm: WindowManager
    private var button: View? = null
    private var packageToClose: String? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        packageToClose = intent?.getStringExtra(EXTRA_PACKAGE)
        if (button == null) addButton()
        return START_NOT_STICKY
    }

    private fun dp(v: Int) = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), resources.displayMetrics).toInt()

    private fun addButton() {
        wm = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        val prefs = getSharedPreferences("home", MODE_PRIVATE)
        val size = dp(64)

        val b = TextView(this).apply {
            text = "⌂"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 30f)
            setTextColor(Color.WHITE)
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.argb(220, 74, 144, 217))
                setStroke(dp(2), Color.argb(200, 255, 255, 255))
            }
            elevation = dp(6).toFloat()
        }

        @Suppress("DEPRECATION")
        val type = if (Build.VERSION.SDK_INT >= 26) WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
            else WindowManager.LayoutParams.TYPE_PHONE
        val lp = WindowManager.LayoutParams(
            size, size, type,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = prefs.getInt("floatX", dp(16))
            y = prefs.getInt("floatY", dp(80))
        }

        // Drag to move; a tap (finger barely moved) goes home
        var downX = 0f; var downY = 0f; var startX = 0; var startY = 0; var moved = false
        b.setOnTouchListener { v, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = e.rawX; downY = e.rawY; startX = lp.x; startY = lp.y; moved = false; true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = e.rawX - downX; val dy = e.rawY - downY
                    if (abs(dx) > dp(8) || abs(dy) > dp(8)) moved = true
                    if (moved) {
                        lp.x = startX + dx.toInt(); lp.y = startY + dy.toInt()
                        runCatching { wm.updateViewLayout(v, lp) }
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (moved) prefs.edit().putInt("floatX", lp.x).putInt("floatY", lp.y).apply()
                    else goHome()
                    true
                }
                else -> false
            }
        }
        runCatching { wm.addView(b, lp) }.onSuccess { button = b }
    }

    private fun goHome() {
        startActivity(
            Intent(this, HomeActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT),
        )
        closeApp(this, packageToClose)
        stopSelf()
    }

    override fun onDestroy() {
        button?.let { runCatching { wm.removeView(it) } }
        button = null
        super.onDestroy()
    }
}
