package stackresolver.app.images

// Card pictures from Scryfall: download on demand, keep in memory and on disk, never alter. Used by
// ui/CardViews.kt (CardImage), the table view and the photo import. Scryfall's rules (a descriptive
// User-Agent, at most 10 requests a second, no cropping or editing of the images) are part of the
// deal for using their images; the app also has an off switch in About.

import android.content.Context
import android.graphics.BitmapFactory
import android.util.Log
import android.util.LruCache
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.net.HttpURLConnection
import java.net.URI
import java.net.URLEncoder
import java.security.MessageDigest

/**
 * Card images from Scryfall, fetched on demand and cached (memory and disk); never bundled,
 * cropped or altered (Scryfall's image guidelines, Wizards' Fan Content Policy).
 *
 * Scryfall asks for at most 10 API requests per second with a descriptive User-Agent: requests are
 * made one at a time with [SPACING_MS] between them. A card that fails (offline, unknown name) is
 * not asked for again in this session; the app then draws its own card frame.
 */
object CardImages {
    /** Which Scryfall rendition to ask for: "normal" (488x680) for the big cards, "small" (146x204) for thumbnails. */
    enum class Size(val scryfall: String) { NORMAL("normal"), SMALL("small") }

    private const val TAG = "CardImages"
    private const val SPACING_MS = 120L
    private const val USER_AGENT = "StackResolver/0.2 (Android; +https://github.com/ALive95/mtg-stack-developer)"

    // `@Volatile`: written on the UI thread (the About switch), read on the IO thread; this makes the write visible at once.
    /** Whether downloads from Scryfall are allowed (images already on disk are still shown). */
    @Volatile
    var enabled = true

    // `lateinit`: assigned later, in [init], not at construction (a Context is needed to find the cache folder).
    // The disk cache lives in the app's cache directory, which Android may empty when space is short.
    private lateinit var dir: File
    // An LruCache (least recently used) drops the oldest entries when it is full; `sizeOf` tells it how big an entry is.
    // by size: an eighth of the heap (a "normal" image is about 1.3 MB decoded)
    private val memory = object : LruCache<String, ImageBitmap>((Runtime.getRuntime().maxMemory() / 8).toInt()) {
        override fun sizeOf(key: String, value: ImageBitmap): Int = value.width * value.height * 4
    }
    // Keys that could not be had this session, so a broken name is not requested again on every redraw. A synchronized set: several threads use it.
    private val failed = java.util.Collections.synchronizedSet(HashSet<String>())
    // A Mutex lets one coroutine at a time through `withLock`; this is how "one request at a time" is kept.
    private val network = Mutex()
    // time (ms) of the previous request, to keep [SPACING_MS] between two
    private var lastRequest = 0L

    /** Finds the cache folder and reads the on/off setting. Called once from AppViewModel. */
    fun init(context: Context) {
        dir = File(context.cacheDir, "scryfall").apply { mkdirs() }
        enabled = context.getSharedPreferences("settings", Context.MODE_PRIVATE).getBoolean("images", true)
    }

    /** Turns downloads on or off and remembers it; turning on forgives earlier failures. */
    fun setEnabled(context: Context, on: Boolean) {
        enabled = on
        context.getSharedPreferences("settings", Context.MODE_PRIVATE).edit().putBoolean("images", on).apply()
        if (on) failed.clear()
    }

    // the cache key: size, front or back face, card name
    private fun key(name: String, size: Size, back: Boolean) = "${size.scryfall}|${if (back) "back" else "front"}|$name"

    /** The image if it is already in memory (no I/O). */
    fun cached(name: String, size: Size, back: Boolean = false): ImageBitmap? = memory.get(key(name, size, back))

    /** The image from memory, disk or Scryfall; `null` if it cannot be had (offline, not a real card, disabled). */
    suspend fun load(name: String, size: Size, back: Boolean = false): ImageBitmap? {
        if (!::dir.isInitialized || name.isBlank()) return null
        val k = key(name, size, back)
        memory.get(k)?.let { return it }
        if (k in failed) return null
        // the whole lookup runs on an IO thread (disk and network), never on the UI thread
        return withContext(Dispatchers.IO) {
            // the file name is a hash of the key, so names with odd characters are safe on disk
            val file = File(dir, sha1(k) + ".jpg")
            var bmp = if (file.isFile) decode(file) else null
            if (bmp == null && enabled) {
                bmp = network.withLock {
                    // politeness delay: sleep (blocking this IO thread only) until 120 ms have passed since the last request
                    val wait = lastRequest + SPACING_MS - System.currentTimeMillis()
                    if (wait > 0) Thread.sleep(wait)
                    lastRequest = System.currentTimeMillis()
                    if (download(name, size, back, file)) decode(file) else null
                }
            }
            if (bmp == null) {
                failed += k
            } else {
                memory.put(k, bmp)
            }
            bmp
        }
    }

    // JPEG file to an ImageBitmap (what Compose draws); `null` if the file is damaged
    private fun decode(file: File): ImageBitmap? = try {
        BitmapFactory.decodeFile(file.path)?.asImageBitmap()
    } catch (e: Throwable) {
        null
    }

    /** Downloads one card image to `to` (through a `.part` file, so a half download is never used). `true` on success. */
    private fun download(name: String, size: Size, back: Boolean, to: File): Boolean {
        val url = "https://api.scryfall.com/cards/named?exact=" + URLEncoder.encode(name, "UTF-8") +
            "&format=image&version=" + size.scryfall + if (back) "&face=back" else ""
        var conn: HttpURLConnection? = null
        return try {
            conn = URI(url).toURL().openConnection() as HttpURLConnection
            conn.connectTimeout = 8000
            conn.readTimeout = 15000
            conn.instanceFollowRedirects = true
            conn.setRequestProperty("User-Agent", USER_AGENT)
            conn.setRequestProperty("Accept", "image/*;q=0.9,*/*;q=0.8")
            if (conn.responseCode != 200) {
                Log.i(TAG, "$name: HTTP ${conn.responseCode}")
                return false
            }
            // written to a temporary name and renamed at the end, so an interrupted download never leaves a broken .jpg
            val tmp = File(to.path + ".part")
            conn.inputStream.use { input -> tmp.outputStream().use { input.copyTo(it) } }
            tmp.renameTo(to)
        } catch (e: Exception) {
            Log.i(TAG, "$name: ${e.javaClass.simpleName} ${e.message}")
            false
        } finally {
            conn?.disconnect()
        }
    }

    // hex SHA-1 of a string, used only to make file names
    private fun sha1(s: String): String =
        MessageDigest.getInstance("SHA-1").digest(s.toByteArray()).joinToString("") { "%02x".format(it) }

    /** Frees the disk cache (Settings). */
    fun clear() {
        if (::dir.isInitialized) dir.listFiles()?.forEach { it.delete() }
        memory.evictAll()
        failed.clear()
    }

    /** Size of the disk cache in bytes (shown in About). */
    fun diskBytes(): Long = if (::dir.isInitialized) dir.listFiles()?.sumOf { it.length() } ?: 0L else 0L
}
