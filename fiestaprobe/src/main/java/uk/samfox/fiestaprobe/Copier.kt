package uk.samfox.fiestaprobe

import android.content.Context
import java.io.File
import java.io.FileInputStream

/** Copies apps, readable system files and (with root) whole partitions, with a running total so it never looks stuck. */
object Copier {

    /** Every installed app's APK files (base + splits), plus apps.tsv. [only] = null for all apps. */
    fun apks(ctx: Context, sink: Sink, only: Collection<String>? = null) {
        val apps = Facts.apps(ctx).filter { only == null || it.pkg in only }
        val pm = ctx.packageManager
        data class Item(val pkg: String, val file: File)
        val items = apps.flatMap { a ->
            val ai = runCatching { pm.getApplicationInfo(a.pkg, 0) }.getOrNull() ?: return@flatMap emptyList<Item>()
            (listOfNotNull(ai.sourceDir) + (ai.splitSourceDirs?.toList() ?: emptyList())).map { Item(a.pkg, File(it)) }
        }
        val total = items.sumOf { it.file.length() }
        Vlog.info("${apps.size} apps, ${items.size} APK files, ${human(total)} to copy to ${sink.name}")
        var done = 0L
        var ok = 0
        items.forEachIndexed { i, item ->
            Task.checkCancel()
            val dest = "apks/${item.pkg}/${item.file.name}"
            val start = done
            val len = item.file.length()
            runCatching {
                FileInputStream(item.file).use { inp -> sink.put(dest, inp, len) { b -> Progress.set("APK ${i + 1}/${items.size}: ${item.pkg}", start + b, total) } }
            }.onSuccess { ok++; Vlog.ok("$dest (${human(len)})") }
                .onFailure { e -> if (e is InterruptedException) throw e; Vlog.fail("${item.file} — ${Vlog.why(e)}") }
            done = start + len
        }
        sink.putText("apks/apps.tsv", apps.joinToString("\n") { "${it.pkg}\t${it.label}\t${it.version}\t${if (it.system) "system" else "user"}\t${it.apk}" })
        Vlog.ok("APKs: $ok of ${items.size} copied")
    }

    val SYSTEM_ROOTS = listOf("/system", "/vendor", "/product", "/odm", "/oem", "/system_ext")

    /** Every file Android lets this app read under /system, /vendor, /product… (no root needed). */
    fun systemFiles(sink: Sink, roots: List<String> = SYSTEM_ROOTS) {
        Vlog.step("Listing files (pass 1 of 2)…")
        val files = ArrayList<File>()
        var unreadable = 0
        val seen = HashSet<String>()
        fun walk(d: File) {
            Task.checkCancel()
            val canon = runCatching { d.canonicalPath }.getOrDefault(d.path)
            if (!seen.add(canon)) return
            val kids = d.listFiles()
            if (kids == null) { unreadable++; Vlog.info("can't list ${d.path} (no permission)"); return }
            for (k in kids) {
                val isLink = runCatching { java.nio.file.Files.isSymbolicLink(k.toPath()) }.getOrDefault(false)
                if (isLink) continue
                if (k.isDirectory) walk(k) else if (k.isFile) { if (k.canRead()) files.add(k) else unreadable++ }
            }
            if (files.size % 500 == 0) Progress.set("Listing: ${files.size} files found", files.size.toLong(), 0)
        }
        roots.map(::File).filter { it.exists() }.forEach { walk(it) }
        val total = files.sumOf { it.length() }
        Vlog.ok("found ${files.size} readable files (${human(total)}), $unreadable unreadable/skipped — copying (pass 2 of 2) to ${sink.name}")
        var done = 0L
        var fails = 0
        files.forEachIndexed { i, f ->
            Task.checkCancel()
            val start = done
            runCatching { FileInputStream(f).use { sink.put("filesystem${f.path}", it, f.length()) { b -> Progress.set("${i + 1}/${files.size} ${f.path}", start + b, total) } } }
                .onFailure { e -> if (e is InterruptedException) throw e; fails++; Vlog.fail("${f.path}: ${Vlog.why(e)}") }
            done = start + f.length()
            if (i % 200 == 0) Vlog.info("${i + 1}/${files.size} files, ${human(done)} of ${human(total)}")
        }
        Vlog.ok("system files: ${files.size - fails} copied, $fails failed, $unreadable not readable without root")
    }

    /** Whole-partition images (needs root). Skips the user data partition unless asked. */
    fun partitions(sink: Sink, includeUserData: Boolean = false) {
        if (Priv.suPath == null) { Vlog.fail("partition images need root (su) and this unit has none. Use 'Copy system files' instead."); return }
        val dirR = Priv.su("for d in /dev/block/by-name /dev/block/platform/*/by-name /dev/block/bootdevice/by-name; do [ -d \$d ] && echo \$d && break; done") ?: return
        val dir = dirR.out.trim().lines().firstOrNull { it.startsWith("/dev") }
        if (dir == null) { Vlog.fail("couldn't find the partition list (by-name): ${dirR.out.trim()}"); return }
        val names = Priv.su("ls $dir")!!.out.lines().map { it.trim() }.filter { it.isNotEmpty() }
        Vlog.ok("partitions in $dir: ${names.joinToString()}")
        val skip = if (includeUserData) emptySet() else setOf("userdata", "UDISK", "data", "cache", "metadata")
        for (n in names) {
            Task.checkCancel()
            if (n in skip) { Vlog.info("skipping $n (your data / temp files)"); continue }
            val size = Priv.su("blockdev --getsize64 $dir/$n")?.out?.trim()?.toLongOrNull() ?: -1
            Vlog.step("imaging $n (${human(size)})")
            val p = ProcessBuilder(Priv.suPath!!, "-c", "cat $dir/$n").start()
            runCatching { p.inputStream.use { sink.put("partitions/$n.img", it, -1) { b -> Progress.set("Partition $n", b, size) } } }
                .onSuccess { Vlog.ok("partitions/$n.img") }
                .onFailure { e -> p.destroy(); if (e is InterruptedException) throw e; Vlog.fail("$n: ${Vlog.why(e)}") }
            p.waitFor()
        }
        sink.putText("partitions/README.txt", "Raw images from $dir taken by Fiesta Toolkit.\n${names.joinToString("\n")}")
    }
}
