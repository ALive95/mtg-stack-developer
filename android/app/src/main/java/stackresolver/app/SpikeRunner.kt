package stackresolver.app

// The Phase 2 measurements (unpack the card scripts, load the card database, run the proof-of-concept
// scenarios and time them), kept as the "Engine check" page in About. Used by ui/Screens.kt
// (EngineCheckScreen). Everything runs on the engine thread. Not part of the normal use of the app.

import android.content.Context
import android.os.Build
import android.util.Log
import stackresolver.core.ForgeBootstrap
import stackresolver.core.poc.PocScenarios
import java.io.File
import java.util.zip.ZipInputStream

/** One line of the spike report: a label, a value, and whether it is good news. */
data class Line(val label: String, val value: String, val ok: Boolean? = null)

/** The outcome of one proof-of-concept scenario: passed, first and warm run time, determinism, and its stack, checks and log. */
data class ScenarioResult(
    val name: String,
    val passed: Boolean,
    val firstMs: Long,
    val warmMs: Long,
    val deterministic: Boolean,
    val stack: List<String>,
    val checks: List<String>,
    val log: List<String>,
)

/** Runs the Phase 2 measurements. Everything here runs on the engine thread, never the UI thread. */
class SpikeRunner(private val context: Context, private val report: (Line) -> Unit) {

    /** Device, Android version, CPU architecture, memory limit and APK size, as report lines. */
    fun deviceInfo(): List<Line> {
        val rt = Runtime.getRuntime()
        val apk = File(context.applicationInfo.sourceDir).length()
        return listOf(
            Line("Device", "${Build.MANUFACTURER} ${Build.MODEL}"),
            Line("Android", "${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})"),
            Line("ABI", Build.SUPPORTED_ABIS.joinToString()),
            Line("Max heap", "${rt.maxMemory() / MB} MB"),
            Line("APK size", "${apk / MB} MB", apk < 150 * MB),
        )
    }

    /** Unpacks assets/forge-res.zip into the app's files folder once per installed build. */
    fun unpackResources(): File {
        // (the marker file name carries the install time; a marker from an older install does not match, so the unzip repeats)
        // changes on every (re)install, so a new build with new card scripts unpacks again
        val installed = context.packageManager.getPackageInfo(context.packageName, 0).lastUpdateTime
        val dir = File(context.filesDir, "forge-res")
        val marker = File(dir, ".unpacked-$installed")
        if (marker.exists()) {
            report(Line("Unpack resources", "already unpacked", true))
            return dir
        }
        val t0 = System.nanoTime()
        dir.deleteRecursively()
        dir.mkdirs()
        var files = 0
        context.assets.open("forge-res.zip").use { input ->
            ZipInputStream(input.buffered(1 shl 16)).use { zip ->
                while (true) {
                    val entry = zip.nextEntry ?: break
                    val out = File(dir, entry.name)
                    require(out.canonicalPath.startsWith(dir.canonicalPath)) { "bad zip entry ${entry.name}" }
                    if (entry.isDirectory) {
                        out.mkdirs()
                    } else {
                        out.parentFile?.mkdirs()
                        out.outputStream().buffered(1 shl 16).use { zip.copyTo(it) }
                        files++
                    }
                }
            }
        }
        marker.createNewFile()
        report(Line("Unpack resources (first launch)", "${ms(t0)} ms, $files files, ${dirSize(dir) / MB} MB", true))
        return dir
    }

    /** Loads the Forge card database (`lazy`: card scripts are parsed on first use, much faster at start) and reports the timings. */
    fun loadForge(resDir: File, lazy: Boolean) {
        if (ForgeBootstrap.isInitialized()) {
            report(Line("Load card database", "already loaded (restart the app to measure again)"))
            return
        }
        val t0 = System.nanoTime()
        ForgeBootstrap.initialize(resDir, lazy, context.cacheDir)
        val t = ms(t0)
        report(Line("Load card database (${if (lazy) "lazy" else "eager"})", "$t ms", t < 5000))
        val hasIndex = File(resDir, "cardsfolder/cardsfolder.idx").isFile
        report(Line("  prebuilt card name index", if (hasIndex) "present" else "MISSING", hasIndex))
        ForgeBootstrap.TIMINGS.forEach { report(Line("  ${it.substringBefore(": ")}", it.substringAfter(": "))) }
        report(heap())
    }

    /** Runs every proof-of-concept scenario twice (first and warm), and one of them 20 times to check the result never changes. */
    fun runScenarios(): List<ScenarioResult> {
        val results = mutableListOf<ScenarioResult>()
        for (name in PocScenarios.names()) {
            val first = PocScenarios.timed(name)
            val warm = PocScenarios.timed(name)
            val det = PocScenarios.deterministic(name, 20)
            val r = first.report()
            val result = ScenarioResult(
                name = name,
                passed = r.passed(),
                firstMs = first.nanos() / 1_000_000,
                warmMs = warm.nanos() / 1_000_000,
                deterministic = det,
                stack = r.stackBeforeResolving(),
                checks = r.checks().map { it.toString() },
                log = r.gameLog(),
            )
            results += result
            report(
                Line(
                    name,
                    "${if (result.passed) "PASSED" else "FAILED"} · first ${result.firstMs} ms · " +
                        "warm ${result.warmMs} ms · 20 runs ${if (det) "identical" else "DIFFER"}",
                    result.passed && det && result.warmMs < 1000,
                )
            )
        }
        report(heap())
        return results
    }

    /** Java heap in use (the memory the engine and app objects occupy). */
    private fun heap(): Line {
        val rt = Runtime.getRuntime()
        return Line("Heap used", "${(rt.totalMemory() - rt.freeMemory()) / MB} MB of ${rt.maxMemory() / MB} MB")
    }

    // total size of a folder tree, in bytes
    private fun dirSize(f: File): Long = if (f.isFile) f.length() else (f.listFiles()?.sumOf { dirSize(it) } ?: 0L)

    // milliseconds since `t0` (a System.nanoTime reading)
    private fun ms(t0: Long) = (System.nanoTime() - t0) / 1_000_000

    // constants and helpers shared by all instances (Kotlin has no `static`)
    companion object {
        const val MB = 1024L * 1024L
        const val TAG = "StackSpike"

        fun logLine(l: Line) = Log.i(TAG, "${l.label}: ${l.value}")
    }
}
