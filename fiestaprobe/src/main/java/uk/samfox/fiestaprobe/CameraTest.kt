package uk.samfox.fiestaprobe

import android.app.Activity
import android.app.Dialog
import android.content.ComponentName
import android.content.Intent
import android.graphics.Color
import android.graphics.SurfaceTexture
import android.hardware.Camera
import android.view.Gravity
import android.view.TextureView
import android.widget.FrameLayout
import android.widget.TextView
import java.io.File

/**
 * Reversing-camera test, so you don't have to keep putting the car in reverse.
 *
 *  - Live view: opens each video input Android can see (the camera input usually shows up as a camera) and shows
 *    its picture full screen. Tap the picture to close it.
 *  - NWD's reverse screen: opens NWD's own camera app directly.
 *  - Chip status: reads what the PR2000 camera chip reports (whether it can see a signal).
 */
@Suppress("DEPRECATION")
object CameraTest {

    fun count(): Int = runCatching { Camera.getNumberOfCameras() }.getOrDefault(0)

    /** Full-screen live picture from video input [id]. */
    /** Picture sizes input [id] offers (each "WxH"). */
    fun sizes(id: Int): List<String> = runCatching {
        val c = Camera.open(id)
        try { c.parameters.supportedPreviewSizes.map { "${it.width}x${it.height}" }.distinct() } finally { c.release() }
    }.getOrDefault(emptyList())

    fun live(act: Activity, id: Int, size: String? = null) {
        Vlog.step("Camera test: live view from input $id")
        var cam: Camera? = null
        val d = Dialog(act, android.R.style.Theme_Black_NoTitleBar_Fullscreen)
        val box = FrameLayout(act).apply { setBackgroundColor(Color.BLACK) }
        val label = TextView(act).apply {
            setTextColor(Color.YELLOW); textSize = 20f; setPadding(20, 12, 20, 12)
            text = "Input $id - waiting for a picture… (tap anywhere to close)"
        }
        val tv = TextureView(act)
        tv.surfaceTextureListener = object : TextureView.SurfaceTextureListener {
            override fun onSurfaceTextureAvailable(st: SurfaceTexture, w: Int, h: Int) {
                val r = runCatching {
                    cam = Camera.open(id).apply {
                        if (size != null) runCatching {
                            val (w, h) = size.split("x").map { it.toInt() }
                            val p = parameters; p.setPreviewSize(w, h); parameters = p
                        }
                        setPreviewTexture(st)
                        startPreview()
                    }
                }
                if (r.isSuccess) {
                    val s = runCatching { cam!!.parameters.previewSize }.getOrNull()
                    label.text = "Input $id - live${s?.let { " (${it.width}x${it.height})" } ?: ""}. Black = no picture from the camera. Tap to close."
                    Vlog.ok("input $id opened${s?.let { " ${it.width}x${it.height}" } ?: ""} - look at the screen")
                } else {
                    label.text = "Input $id couldn't open: ${Vlog.why(r.exceptionOrNull()!!)}. Tap to close."
                    Vlog.fail("input $id: ${Vlog.why(r.exceptionOrNull()!!)}")
                }
            }
            override fun onSurfaceTextureSizeChanged(st: SurfaceTexture, w: Int, h: Int) {}
            override fun onSurfaceTextureDestroyed(st: SurfaceTexture): Boolean {
                runCatching { cam?.stopPreview(); cam?.release() }; cam = null; return true
            }
            override fun onSurfaceTextureUpdated(st: SurfaceTexture) {}
        }
        box.addView(tv, FrameLayout.LayoutParams(-1, -1))
        box.addView(label, FrameLayout.LayoutParams(-1, -2, Gravity.TOP))
        box.setOnClickListener { d.dismiss() }
        tv.setOnClickListener { d.dismiss() }
        d.setOnDismissListener { runCatching { cam?.stopPreview(); cam?.release() }; cam = null }
        d.setContentView(box)
        d.show()
    }

    /** Opens NWD's own reversing-camera screen without reversing. */
    fun openNwd(act: Activity) {
        Vlog.step("Camera test: open NWD's reverse screen")
        val pm = act.packageManager
        val launch = pm.getLaunchIntentForPackage("com.nwd.backcar")
        val tries = listOfNotNull(launch) + listOf(
            Intent().setComponent(ComponentName("com.nwd.backcar", "com.nwd.backcar.BackcarActivity")),
            Intent().setComponent(ComponentName("com.nwd.backcar", "com.nwd.backcar.MainActivity")),
        )
        for (i in tries) {
            val r = runCatching { act.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
            if (r.isSuccess) return Vlog.ok("opened ${i.component?.className ?: "NWD camera app"}")
        }
        // List what the backcar app has, so the next version can open the right screen
        val acts = runCatching {
            pm.getPackageInfo("com.nwd.backcar", android.content.pm.PackageManager.GET_ACTIVITIES).activities?.map { it.name }
        }.getOrNull()
        Vlog.fail("couldn't open NWD's camera screen. Its screens: ${acts?.joinToString() ?: "(none readable)"}")
    }

    /** What the PR2000 camera chip says about the signal. */
    fun chipStatus(): String {
        val dirs = listOf("/sys/kernel/pr2000", "/sys/class/video4linux")
        val sb = StringBuilder()
        for (d in dirs) {
            val f = File(d)
            val files = runCatching { f.listFiles()?.toList() }.getOrNull() ?: continue
            sb.append("== $d\n")
            for (x in files.sortedBy { it.name }) {
                val v = if (x.isFile) runCatching { x.readText().trim().take(120) }.getOrDefault("(not readable)") else "(folder)"
                sb.append("${x.name}: $v\n")
            }
        }
        return sb.toString().ifBlank { "(no camera chip files readable)" }
    }
}
