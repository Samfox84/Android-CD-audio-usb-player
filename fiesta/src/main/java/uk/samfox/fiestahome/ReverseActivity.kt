package uk.samfox.fiestahome

import android.app.Activity
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.hardware.Camera
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.util.Log
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.TextView

/**
 * Fiesta Home's own reversing-camera screen.
 *
 * Used instead of NWD's reverse app (which showed "No signal" on this unit). It opens when the car goes into
 * reverse and closes when it comes out (HomeWatcher listens for NWD's reverse signal). Shows the camera full
 * screen with simple guide lines.
 *
 * Picture format: the camera input reports several sizes, and only the one that matches the camera gives a
 * clean picture (the wrong one looks like repeated grey tiles with green at the bottom). HOLD the screen to try
 * the next size; the one you stop on is remembered.
 */
@Suppress("DEPRECATION")
class ReverseActivity : Activity() {

    companion object {
        @Volatile var showing: ReverseActivity? = null

        /** True when NWD's own reverse app is switched off, so Fiesta Home looks after reverse. */
        fun inCharge(ctx: Context): Boolean = runCatching {
            val s = ctx.packageManager.getApplicationEnabledSetting("com.nwd.backcar")
            s == PackageManager.COMPONENT_ENABLED_STATE_DISABLED || s == PackageManager.COMPONENT_ENABLED_STATE_DISABLED_USER
        }.getOrDefault(false)

        private const val PREFS = "reverse"
        private const val TAG = "FiestaReverse"
    }

    private var cam: Camera? = null
    private var surface: SurfaceHolder? = null
    private lateinit var label: TextView
    private val main = Handler(Looper.getMainLooper())

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON or WindowManager.LayoutParams.FLAG_FULLSCREEN)
        FiestaApp.grantCamera(this)
        val box = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
        // SurfaceView, not TextureView: Fiesta Home draws without the graphics chip (hardwareAccelerated=false,
        // because this unit's PowerVR driver crashed it), and a TextureView never gets a picture surface in
        // that mode - so the camera was never even opened and the screen stayed black.
        val tv = SurfaceView(this)
        tv.holder.addCallback(object : SurfaceHolder.Callback {
            override fun surfaceCreated(h: SurfaceHolder) { Log.i(TAG, "picture surface ready - opening camera"); surface = h; startCamera() }
            override fun surfaceChanged(h: SurfaceHolder, f: Int, w: Int, hh: Int) {}
            override fun surfaceDestroyed(h: SurfaceHolder) { stopCamera(); surface = null }
        })
        box.addView(tv, FrameLayout.LayoutParams(-1, -1))
        box.addView(GuideLines(this), FrameLayout.LayoutParams(-1, -1))
        label = TextView(this).apply {
            setTextColor(Color.YELLOW); textSize = 18f; setPadding(16, 10, 16, 10); setBackgroundColor(Color.argb(120, 0, 0, 0))
            visibility = View.GONE
        }
        box.addView(label, FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.START))
        box.isLongClickable = true
        box.setOnLongClickListener { nextSize(); true }
        setContentView(box)
        showing = this
    }

    override fun onDestroy() {
        if (showing === this) showing = null
        stopCamera()
        super.onDestroy()
    }

    private fun prefs() = Store.prefs(this, PREFS)

    /** Tries to open the camera, retrying for a few seconds if NWD's reverse app still has it. */
    private var tries = 0

    private fun startCamera() {
        val st = surface ?: return
        stopCamera()
        val id = prefs().getInt("camera", 0)
        val r = runCatching {
            val c = Camera.open(id)
            val sizes = runCatching { c.parameters.supportedPreviewSizes.map { it.width to it.height } }.getOrDefault(emptyList())
            // This unit's camera input offers 1920x1080, 1280x720, 960x288, 960x240 (15 Dec log). An ordinary
            // reversing camera sends standard definition: 960x288 is the UK/PAL picture, 960x240 the NTSC one.
            val want = prefs().getString("size2", null)?.split("x")?.let { it[0].toInt() to it[1].toInt() }
                ?: sizes.firstOrNull { it == 960 to 288 } ?: sizes.firstOrNull { it == 960 to 240 }
                ?: sizes.firstOrNull { it == 720 to 576 } ?: sizes.firstOrNull { it == 720 to 480 }
            if (want != null && want in sizes) runCatching {
                val p = c.parameters; p.setPreviewSize(want.first, want.second); c.parameters = p
            }
            c.setPreviewDisplay(st)
            c.startPreview()
            cam = c
            Log.i(TAG, "camera $id showing, size ${runCatching { c.parameters.previewSize.let { "${it.width}x${it.height}" } }.getOrDefault("?")} (offered: $sizes)")
        }
        if (r.isFailure) {
            Log.w(TAG, "camera $id open failed (try $tries): ${r.exceptionOrNull()}" +
                " camera permission=${checkSelfPermission(android.Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED}")
            if (++tries <= 6) { flash("Camera busy - trying again…"); main.postDelayed({ startCamera() }, 800); return }
            flash("Camera couldn't open: ${r.exceptionOrNull()?.message ?: "error"}. If NWD's reverse app is still on, restart the unit (Toolkit → Camera test).")
        } else tries = 0
    }

    private fun stopCamera() {
        runCatching { cam?.stopPreview(); cam?.release() }
        cam = null
    }

    /** Long-press: try the next picture size the camera input offers (and remember it). */
    private fun nextSize() {
        val c = cam ?: return
        val sizes = runCatching { c.parameters.supportedPreviewSizes.map { it.width to it.height } }.getOrDefault(emptyList())
        if (sizes.isEmpty()) return flash("No other sizes")
        val now = runCatching { c.parameters.previewSize.let { it.width to it.height } }.getOrNull()
        val next = sizes[(sizes.indexOf(now) + 1).mod(sizes.size)]
        prefs().edit().putString("size2", "${next.first}x${next.second}").apply()
        startCamera()
        flash("Picture size ${next.first}x${next.second}  (hold to try the next)")
    }

    private fun flash(t: String) {
        label.text = t; label.visibility = View.VISIBLE
        main.removeCallbacksAndMessages(null)
        main.postDelayed({ label.visibility = View.GONE }, 4000)
    }

    /** Simple parking guide lines: green (far), yellow, red (close). */
    private class GuideLines(ctx: Context) : View(ctx) {
        private val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeWidth = 6f; style = Paint.Style.STROKE }
        override fun onDraw(c: Canvas) {
            val w = width.toFloat(); val h = height.toFloat()
            // Two side lines from the bottom corners towards the middle, split into three coloured bands
            val bands = listOf(Color.GREEN to (0.45f to 0.62f), Color.YELLOW to (0.62f to 0.80f), Color.RED to (0.80f to 0.98f))
            for ((col, b) in bands) {
                p.color = col
                val (y0, y1) = b
                fun x(y: Float, left: Boolean): Float { val t = (y - 0.45f) / 0.53f; val off = 0.30f - 0.18f * t; return if (left) w * off else w * (1 - off) }
                c.drawLine(x(y0, true), h * y0, x(y1, true), h * y1, p)
                c.drawLine(x(y0, false), h * y0, x(y1, false), h * y1, p)
                c.drawLine(x(y0, true), h * y0, x(y0, true) + w * 0.04f, h * y0, p)
                c.drawLine(x(y0, false), h * y0, x(y0, false) - w * 0.04f, h * y0, p)
            }
        }
    }
}
