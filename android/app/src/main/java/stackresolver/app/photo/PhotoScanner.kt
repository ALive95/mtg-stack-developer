// PhotoScanner.kt: from a photo's address to the text lines found in it, in the photo's own coordinates.
//
// Stage 1 reads the whole photo once, upright. ML Kit reads vertical text (tapped cards) by itself, but often
// from the wrong end: a title reading downwards comes back as upside-down gibberish ("I|ədStunog" for
// "Counterspell"), and turning the whole photo does not change that. So stage 2 takes only the lines that
// matched no card and look sideways or upside down, cuts each one out of the full-resolution photo (a small
// crop with some margin), turns the crop both ways (or half a turn), and reads it again. Small crops are
// fast. The best reading that names a card replaces the gibberish, keeping the original line's box.
// Which cards the lines name is decided by PhotoCards on the engine thread.
package stackresolver.app.photo

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import stackresolver.app.model.Confidence
import stackresolver.app.model.OcrLine
import stackresolver.app.model.PhotoCards

/** Where the time went, for the log (milliseconds; [crops] is the number of crops read). */
class ScanTiming(var decodeMs: Long = 0, var ocrMs: Long = 0, var cropMs: Long = 0, var crops: Int = 0, var matchMs: Long = 0)

/** The decoded photo, every text line read in it (original photo coordinates), and the timing of the stages. */
class PhotoScan(val bitmap: Bitmap, val lines: List<OcrLine>, val timing: ScanTiming)

/**
 * Asks the card name index (on the engine thread) which texts name a card: for each text, how sure the best
 * match is, or null when it matches nothing. Implemented by the caller so this file knows nothing about Forge.
 */
fun interface TitleLookup {
    suspend fun confidences(texts: List<String>): List<Confidence?>
}

/** Decodes a photo and reads it: one full pass, then crops of the sideways and upside-down lines. */
object PhotoScanner {
    private const val TAG = "StackResolver"

    /** [onProgress] gets a short message before each step. */
    suspend fun scan(context: Context, uri: Uri, reader: TextReader, lookup: TitleLookup, onProgress: (String) -> Unit): PhotoScan {
        val timing = ScanTiming()
        var t0 = System.nanoTime()
        fun lap(): Long { val now = System.nanoTime(); val ms = (now - t0) / 1_000_000; t0 = now; return ms }

        onProgress("Opening the photo")
        val bitmap = withContext(Dispatchers.IO) { PhotoBitmaps.decode(context, uri) }
        timing.decodeMs = lap()

        onProgress("Reading the text")
        val lines0 = reader.read(bitmap)
        timing.ocrMs = lap()
        // One log line per OCR line, to see what the reader really saw: `scripts/device.sh log` (tag StackResolver).
        // box = upright bounds in photo coordinates (left,top,right,bottom); angle = text direction.
        for (l in lines0) {
            val b = l.bounds
            Log.d(TAG, "ocr full text=\"${l.text}\" box=${b[0].toInt()},${b[1].toInt()},${b[2].toInt()},${b[3].toInt()} angle=${l.angle.toInt()}")
        }

        // Which lines already name a card? The others, if sideways or upside down, are read again from crops.
        onProgress("Looking for sideways text")
        val distinct = lines0.map { it.text }.distinct()
        val known = distinct.zip(lookup.confidences(distinct)).toMap()
        timing.matchMs += lap()
        val requests = PhotoCards.cropRequests(lines0, { known[it] != null }, bitmap.width, bitmap.height)

        val replaced = HashMap<Int, OcrLine>() // index in lines0 -> the line with the text read from the crop
        if (requests.isNotEmpty()) {
            onProgress("Reading ${requests.size} sideways or upside-down title${if (requests.size > 1) "s" else ""}")
            lap()
            // every crop reading that lies on the original line's spot, per request
            val candidates = requests.associateWith { mutableListOf<String>() }
            for (req in requests) {
                val crop = withContext(Dispatchers.Default) { Bitmap.createBitmap(bitmap, req.left, req.top, req.width, req.height) }
                for (turns in req.quarterTurnsCw) {
                    val turned = withContext(Dispatchers.Default) { PhotoBitmaps.rotated(crop, turns) }
                    val found = PhotoCards.fromCrop(reader.read(turned), req, turns)
                    for (f in found) {
                        val onSpot = PhotoCards.isSameSpot(f, req.line)
                        Log.d(TAG, "ocr crop line=${req.index} turns=$turns text=\"${f.text}\" onSpot=$onSpot")
                        if (onSpot) candidates.getValue(req) += f.text
                    }
                }
            }
            timing.cropMs = lap()
            timing.crops = requests.size
            val texts = candidates.values.flatten().distinct()
            val conf = texts.zip(lookup.confidences(texts)).toMap()
            timing.matchMs += lap()
            for ((req, cand) in candidates) {
                // best reading that names a card: surer first, then the longer text
                val best = cand.filter { conf[it] != null }.maxWithOrNull(compareBy<String> { 3 - conf.getValue(it)!!.ordinal }.thenBy { it.length })
                if (best != null) {
                    Log.d(TAG, "ocr crop result: \"${req.line.text}\" -> \"$best\" (${conf[best]})")
                    replaced[req.index] = OcrLine(best, req.line.corners) // keep the line's own box and direction
                }
            }
        }
        return PhotoScan(bitmap, lines0.mapIndexed { i, l -> replaced[i] ?: l }, timing)
    }
}
