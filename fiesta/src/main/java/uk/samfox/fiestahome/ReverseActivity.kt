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
    private lateinit var typeBtn: TextView
    private lateinit var sizeBtn: TextView
    private val bg = java.util.concurrent.Executors.newSingleThreadExecutor()
    /**
     * Camera types the "Type" button steps through. NTSC first (the 16 Dec drive: PAL gave black-and-white
     * and misaligned = an NTSC camera; it was never tried because of a crash), then Auto, then every HD
     * type the chip supports. Left out because they're known not to work with this camera:
     * 4 = CVBS PAL (black and white, misaligned) and 1 = AHD 720p 25Hz (the unit's default; scrambled).
     */
    private val typeOrder = intArrayOf(3, 0, 2, 7, 6, 5, 8, 9, 10)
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
        // No guide lines of our own: the camera draws its own (16 Dec photo showed both, doubled up)
        label = TextView(this).apply {
            setTextColor(Color.YELLOW); textSize = 18f; setPadding(16, 10, 16, 10); setBackgroundColor(Color.argb(120, 0, 0, 0))
            visibility = View.GONE
        }
        box.addView(label, FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.START))
        box.isLongClickable = true
        box.setOnLongClickListener { nextSize(); true }

        // Two buttons on the reverse screen itself, so the right picture can be found while reversing:
        // "Type" = what kind of camera the video chip expects (the usual cause of a scrambled picture),
        // "Size" = picture size. Both are remembered.
        fun btn() = TextView(this).apply {
            setTextColor(Color.WHITE); textSize = 20f; setPadding(28, 18, 28, 18)
            background = android.graphics.drawable.GradientDrawable().apply { setColor(Color.argb(150, 0, 0, 0)); cornerRadius = 24f }
        }
        val buttons = android.widget.LinearLayout(this).apply { orientation = android.widget.LinearLayout.VERTICAL }
        typeBtn = btn().apply { setOnClickListener { nextType() } }
        sizeBtn = btn().apply { setOnClickListener { nextSize() } }
        buttons.addView(typeBtn)
        buttons.addView(sizeBtn, android.widget.LinearLayout.LayoutParams(-2, -2).apply { topMargin = 14 })
        flipBtn = btn().apply {
            fun label() { text = if (prefs().getBoolean("flip180", true)) "Flip: upside down ▸" else "Flip: normal ▸" }
            label()
            setOnClickListener {
                prefs().edit().putBoolean("flip180", !prefs().getBoolean("flip180", true)).apply()
                label(); startCamera()
            }
        }
        buttons.addView(flipBtn, android.widget.LinearLayout.LayoutParams(-2, -2).apply { topMargin = 14 })
        box.addView(buttons, FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.END).apply { setMargins(0, 20, 20, 0) })
        showType()
        // Start on CVBS NTSC by itself (once - after that whatever you picked is kept): PAL and the unit's
        // AHD default both gave a scrambled picture with this camera.
        if (!prefs().contains("std2")) setType(3)
        setContentView(box)
        showing = this
    }

    override fun onDestroy() {
        if (showing === this) showing = null
        stopCamera()
        bg.shutdown()
        super.onDestroy()
    }

    private fun prefs() = Store.prefs(this, PREFS)

    /** Tries to open the camera, retrying for a few seconds if NWD's reverse app still has it. */
    private var tries = 0

    private lateinit var flipBtn: TextView

    private fun startCamera() {
        val st = surface ?: return
        stopCamera()
        // The chosen camera type is applied straight to the video chip before every opening (nothing saved
        // in NWD's factory settings any more)
        prefs().getInt("std2", -1).takeIf { it >= 0 }?.let { std ->
            runCatching { Class.forName("android.os.Hardware").getMethod("setModeFmt", Int::class.javaPrimitiveType).invoke(null, std) }
        }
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
            // Camera mounted upside down (16 Dec): turn the picture 180°. On by default; the "Flip" button
            // on the reverse screen switches it off again if the camera is ever mounted the right way up.
            val flip = prefs().getBoolean("flip180", true)
            val turned = runCatching { c.setDisplayOrientation(if (flip) 180 else 0) }
            Log.i(TAG, "picture turned ${if (flip) 180 else 0}° - " + if (turned.isSuccess) "ok" else "refused: ${turned.exceptionOrNull()}")
            c.setPreviewDisplay(st)
            c.startPreview()
            cam = c
            runCatching { c.parameters.previewSize.let { sizeBtn.text = "Size: ${it.width}x${it.height}  ▸" } }
            Log.i(TAG, "camera $id showing, size ${runCatching { c.parameters.previewSize.let { "${it.width}x${it.height}" } }.getOrDefault("?")} (offered: $sizes)")
        }
        if (r.isFailure) {
            Log.w(TAG, "camera $id open failed (try $tries): ${r.exceptionOrNull()}" +
                " camera permission=${checkSelfPermission(android.Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED}")
            if (++tries <= 6) { flash("Camera busy - trying again…"); main.postDelayed({ startCamera() }, 800); return }
            flash("Camera couldn't open: ${r.exceptionOrNull()?.message ?: "error"}. If NWD's reverse app is still on, restart the unit (Toolkit → Camera test).")
        } else tries = 0
    }

    private fun showType() {
        val std = prefs().getInt("std2", -1)
        typeBtn.text = "Type: " + (if (std >= 0) CameraStd.names.getOrElse(std) { "$std" } else "…") + "  ▸"
    }

    private fun nextType() {
        val now = prefs().getInt("std2", 3)
        val next = typeOrder[(typeOrder.indexOf(now) + 1).mod(typeOrder.size)]
        setType(next)
    }

    /** Tells the video chip which kind of camera it is, then restarts the picture. */
    private fun setType(std: Int) {
        prefs().edit().putInt("std2", std).apply()
        showType()
        flash("Camera type: ${CameraStd.names.getOrElse(std) { "$std" }} - tap Type for the next")
        // The picture size that goes with each type: PAL = 960x288, NTSC = 960x240
        when (std) {
            4 -> prefs().edit().putString("size2", "960x288").apply()
            3 -> prefs().edit().putString("size2", "960x240").apply()
            1, 2, 6, 7 -> prefs().edit().putString("size2", "1280x720").apply()
            5, 8, 9, 10 -> prefs().edit().putString("size2", "1920x1080").apply()
        }
        bg.execute {
            val ok = runCatching { CameraStd.set(this, std) }.getOrDefault(false)
            main.post {
                if (!ok) flash("Couldn't change the camera type")
                stopCamera(); main.postDelayed({ startCamera() }, 700)
            }
        }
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
        flash("Picture size ${next.first}x${next.second}  (tap Size for the next)")
    }

    private val hideLabel = Runnable { label.visibility = View.GONE }

    private fun flash(t: String) {
        label.text = t; label.visibility = View.VISIBLE
        main.removeCallbacks(hideLabel)
        main.postDelayed(hideLabel, 4000)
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
