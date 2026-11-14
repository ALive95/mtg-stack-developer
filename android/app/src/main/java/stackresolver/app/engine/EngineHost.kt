package stackresolver.app.engine

import android.content.Context
import android.util.Log
import com.google.gson.JsonObject
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.withContext
import stackresolver.core.CardCatalog
import stackresolver.core.ForgeBootstrap
import stackresolver.core.Resolver
import java.io.File
import java.util.concurrent.Executors
import java.util.zip.ZipInputStream

/**
 * Owns the Forge engine: one thread with a large stack (Forge recurses deeply), the card database
 * loaded once in the background at app start, and every call into the engine.
 */
object EngineHost {
    private const val TAG = "StackResolver"

    /**
     * Every engine call runs here, one at a time: Forge's static data is not thread safe. The thread
     * runs at background priority, so loading the card database or resolving never starves the UI or
     * the rest of the phone (on a slow emulator that showed as "Process system isn't responding").
     */
    val dispatcher: CoroutineDispatcher = Executors.newSingleThreadExecutor { r ->
        Thread(null, {
            android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND)
            r.run()
        }, "forge-engine", 64L * 1024 * 1024).apply { isDaemon = true }
    }.asCoroutineDispatcher()

    sealed interface State {
        data class Loading(val what: String) : State
        data class Ready(val loadMs: Long) : State
        data class Failed(val error: String) : State
    }

    /** Unpacks the card scripts (first launch of a build) and loads the card database. */
    suspend fun start(context: Context, progress: (State) -> Unit) = withContext(dispatcher) {
        if (ForgeBootstrap.isInitialized()) {
            progress(State.Ready(0))
            return@withContext
        }
        try {
            val t0 = System.nanoTime()
            progress(State.Loading("Unpacking card scripts"))
            val res = unpackResources(context)
            progress(State.Loading("Loading the card database"))
            ForgeBootstrap.initialize(res, true, context.cacheDir)
            CardCatalog.search("bolt", 1) // builds the search index now rather than on the first keystroke
            val ms = (System.nanoTime() - t0) / 1_000_000
            Log.i(TAG, "engine ready in $ms ms")
            progress(State.Ready(ms))
        } catch (t: Throwable) {
            Log.e(TAG, "engine failed to start", t)
            progress(State.Failed(t.toString()))
        }
    }

    suspend fun run(scenario: JsonObject): JsonObject = withContext(dispatcher) { Resolver.run(scenario) }

    /** Runs a scenario from the engine thread itself (for [stackresolver.app.model.Resolution]). */
    fun runBlockingOnEngineThread(scenario: JsonObject): JsonObject = Resolver.run(scenario)

    /** Runs [block] on the engine thread: for code that calls into Forge (e.g. the photo import's name matching). */
    suspend fun <T> onEngineThread(block: () -> T): T = withContext(dispatcher) { block() }

    suspend fun search(query: String, max: Int = 30): List<String> =
        withContext(dispatcher) { CardCatalog.search(query, max) }

    suspend fun info(name: String): CardCatalog.CardInfo? = withContext(dispatcher) {
        try {
            CardCatalog.info(name)
        } catch (e: RuntimeException) {
            Log.w(TAG, "no info for $name", e)
            null
        }
    }

    /** Unpacks assets/forge-res.zip into the app's files folder once per installed build. */
    private fun unpackResources(context: Context): File {
        // lastUpdateTime changes on every (re)install, so a new build with new card scripts unpacks again
        val installed = context.packageManager.getPackageInfo(context.packageName, 0).lastUpdateTime
        val dir = File(context.filesDir, "forge-res")
        val marker = File(dir, ".unpacked-$installed")
        if (marker.exists()) return dir
        dir.deleteRecursively()
        dir.mkdirs()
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
                    }
                }
            }
        }
        marker.createNewFile()
        return dir
    }
}
