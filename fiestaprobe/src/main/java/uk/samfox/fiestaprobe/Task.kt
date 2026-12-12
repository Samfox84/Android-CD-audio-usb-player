package uk.samfox.fiestaprobe

import java.util.concurrent.Executors

/** Runs one job at a time in the background, with a Stop button. Errors are logged, never crash the app. */
object Task {
    private val exec = Executors.newSingleThreadExecutor()
    @Volatile var cancelled = false
    @Volatile var running: String? = null
    var onChange: (() -> Unit)? = null

    fun run(name: String, job: () -> Unit) {
        if (running != null) { Vlog.warn("Busy with \"$running\" — press Stop first, or wait"); return }
        running = name; cancelled = false; onChange?.invoke()
        exec.execute {
            val t0 = System.currentTimeMillis()
            Vlog.step("=== $name ===")
            try { job(); Vlog.ok("=== $name finished in ${(System.currentTimeMillis() - t0) / 1000}s ===") }
            catch (e: InterruptedException) { Vlog.warn("=== $name stopped by you ===") }
            catch (e: Throwable) { Vlog.fail("=== $name failed: ${Vlog.why(e)} ===") }
            finally { running = null; Progress.clear(); onChange?.invoke() }
        }
    }

    fun checkCancel() { if (cancelled) throw InterruptedException() }
}
