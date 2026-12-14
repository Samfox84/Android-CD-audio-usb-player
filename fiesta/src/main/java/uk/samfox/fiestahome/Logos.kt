package uk.samfox.fiestahome

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import org.json.JSONArray
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/**
 * Station logos, fetched automatically. No logos ship inside the app: they belong to the stations. The first
 * time a station is shown while the unit has internet (home WiFi or a phone hotspot), its logo is looked up
 * in the free, open radio-browser.info directory and saved on the unit. After that it's used offline.
 * A station with no logo just shows its name.
 */
object Logos {
    private fun dir(ctx: Context) = File(Store.files(ctx), "logos").apply { mkdirs() }
    private fun key(name: String) = name.lowercase().replace(Regex("[^a-z0-9]+"), "_")
    private fun file(ctx: Context, name: String) = File(dir(ctx), key(name) + ".png")
    private fun missFile(ctx: Context, name: String) = File(dir(ctx), key(name) + ".none")

    /** What to search radio-browser for, per station name (London versions where there are several). */
    private val SEARCH = mapOf(
        "heart" to "Heart London", "capital" to "Capital London", "hits radio" to "Hits Radio London",
        "magic" to "Magic Radio", "smooth" to "Smooth London", "bbc radio 1" to "BBC Radio 1",
        "bbc radio 2" to "BBC Radio 2", "greatest hits" to "Greatest Hits Radio London",
        "radio x" to "Radio X London", "classic fm" to "Classic FM", "lbc" to "LBC London",
        "bbc london" to "BBC Radio London",
    )

    fun cached(ctx: Context, name: String): Bitmap? =
        file(ctx, name).takeIf { it.exists() }?.let { runCatching { BitmapFactory.decodeFile(it.path) }.getOrNull() }

    /** Fetch any missing logos in the background, then call [done] (on the background thread). */
    fun fetchMissing(ctx: Context, names: List<String>, done: () -> Unit) {
        val todo = names.filter { !file(ctx, it).exists() && !missFile(ctx, it).exists() }
        if (todo.isEmpty()) return
        Thread {
            var got = false
            for (n in todo) {
                val ok = runCatching { fetch(ctx, n) }.getOrDefault(false)
                if (ok) got = true
                // Remember "no logo found" so we don't look again every time (delete logos/*.none to retry)
                else if (online) runCatching { missFile(ctx, n).createNewFile() }
            }
            if (got) done()
        }.start()
    }

    @Volatile private var online = false

    private fun get(url: String): ByteArray {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 5000; c.readTimeout = 8000
        c.setRequestProperty("User-Agent", "FiestaHome/1.0 (github.com/Samfox84)")
        return c.inputStream.use { it.readBytes() }.also { online = true }
    }

    private fun fetch(ctx: Context, name: String): Boolean {
        val q = SEARCH[name.lowercase()] ?: name
        val api = "https://all.api.radio-browser.info/json/stations/search?countrycode=GB&hidebroken=true" +
            "&order=clickcount&reverse=true&limit=8&name=" + URLEncoder.encode(q, "UTF-8")
        val arr = JSONArray(String(get(api)))
        for (i in 0 until arr.length()) {
            val fav = arr.getJSONObject(i).optString("favicon")
            if (fav.isBlank() || fav.endsWith(".svg", true) || fav.endsWith(".ico", true)) continue
            val bytes = runCatching { get(fav) }.getOrNull() ?: continue
            val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: continue
            val scaled = Bitmap.createScaledBitmap(bmp, 160, (160f * bmp.height / bmp.width).toInt().coerceIn(40, 320), true)
            file(ctx, name).outputStream().use { scaled.compress(Bitmap.CompressFormat.PNG, 100, it) }
            return true
        }
        return false
    }
}
