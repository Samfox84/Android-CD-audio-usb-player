package uk.samfox.fiestaprobe

import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import java.io.InputStream
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/** Somewhere to put files: the USB stick, the home server, or both. */
interface Sink {
    val name: String
    /** Copies [input] to [path] (e.g. "apks/com.x/base.apk"). [size] = -1 if unknown. */
    fun put(path: String, input: InputStream, size: Long, onBytes: (Long) -> Unit)
    fun putText(path: String, text: String) {
        val b = text.toByteArray()
        put(path, b.inputStream(), b.size.toLong()) {}
    }
}

private fun pump(input: InputStream, out: OutputStream, onBytes: (Long) -> Unit): Long {
    val buf = ByteArray(256 * 1024)
    var total = 0L
    var lastReport = 0L
    while (true) {
        if (Task.cancelled) throw InterruptedException("cancelled")
        val n = input.read(buf)
        if (n < 0) break
        out.write(buf, 0, n)
        total += n
        if (total - lastReport > 512 * 1024) { onBytes(total); lastReport = total }
    }
    onBytes(total)
    return total
}

/** Writes into the folder picked on the USB stick (Android's folder picker, works without root). */
class UsbSink(private val ctx: Context, private val tree: Uri, private val session: String) : Sink {
    override val name = "USB stick"
    private val cr: ContentResolver = ctx.contentResolver
    private val dirs = HashMap<String, Uri>()

    private fun rootDoc(): Uri = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))

    private fun child(parent: Uri, name: String): Uri? {
        val parentId = DocumentsContract.getDocumentId(parent)
        val q = DocumentsContract.buildChildDocumentsUriUsingTree(tree, parentId)
        cr.query(q, arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME), null, null, null)?.use { c ->
            while (c.moveToNext()) if (c.getString(1) == name) return DocumentsContract.buildDocumentUriUsingTree(tree, c.getString(0))
        }
        return null
    }

    @Synchronized private fun dir(path: String): Uri {
        if (path.isEmpty()) return rootDoc()
        dirs[path]?.let { return it }
        val parentPath = path.substringBeforeLast('/', "")
        val name = path.substringAfterLast('/')
        val parent = dir(parentPath)
        val u = child(parent, name) ?: DocumentsContract.createDocument(cr, parent, DocumentsContract.Document.MIME_TYPE_DIR, name)
            ?: throw IllegalStateException("can't create folder $path on the stick")
        dirs[path] = u
        return u
    }

    override fun put(path: String, input: InputStream, size: Long, onBytes: (Long) -> Unit) {
        val full = "$session/$path"
        val parent = dir(full.substringBeforeLast('/', ""))
        val name = full.substringAfterLast('/')
        child(parent, name)?.let { runCatching { DocumentsContract.deleteDocument(cr, it) } }
        val f = DocumentsContract.createDocument(cr, parent, "application/octet-stream", name)
            ?: throw IllegalStateException("can't create $full on the stick (full or read-only?)")
        (cr.openOutputStream(f) ?: throw IllegalStateException("can't open $full for writing")).use { pump(input, it, onBytes) }
    }
}

/** Uploads to the little receiver on the home server (tools/fiesta-receiver.py), over the home WiFi. */
class ServerSink(private val base: String, private val session: String) : Sink {
    override val name = "server $base"

    companion object {
        fun ping(base: String): String = runCatching {
            val c = URL("http://$base/ping").openConnection() as HttpURLConnection
            c.connectTimeout = 4000; c.readTimeout = 4000
            c.inputStream.bufferedReader().readText().trim().also { c.disconnect() }
        }.getOrElse { "unreachable (${Vlog.why(it)})" }
    }

    override fun put(path: String, input: InputStream, size: Long, onBytes: (Long) -> Unit) {
        val enc = ("$session/$path").split('/').joinToString("/") { URLEncoder.encode(it, "UTF-8").replace("+", "%20") }
        val c = URL("http://$base/$enc").openConnection() as HttpURLConnection
        c.requestMethod = "PUT"
        c.doOutput = true
        c.connectTimeout = 8000
        c.readTimeout = 120000
        if (size >= 0) c.setFixedLengthStreamingMode(size) else c.setChunkedStreamingMode(256 * 1024)
        c.outputStream.use { pump(input, it, onBytes) }
        val code = c.responseCode
        c.disconnect()
        if (code !in 200..299) throw IllegalStateException("server said HTTP $code for $path")
    }
}

/** Sends to several places; a failure on one is logged and the others carry on. */
class MultiSink(private val sinks: List<Sink>) : Sink {
    override val name = sinks.joinToString(" + ") { it.name }
    override fun put(path: String, input: InputStream, size: Long, onBytes: (Long) -> Unit) {
        if (sinks.size == 1) return sinks[0].put(path, input, size, onBytes)
        // Buffer to a temp file so each destination gets the full stream
        val tmp = java.io.File.createTempFile("fp", ".bin")
        try {
            tmp.outputStream().use { pump(input, it, onBytes) }
            for (s in sinks) runCatching { tmp.inputStream().use { s.put(path, it, tmp.length()) {} } }
                .onFailure { Vlog.fail("${s.name}: $path — ${Vlog.why(it)}") }
        } finally { tmp.delete() }
    }
}
