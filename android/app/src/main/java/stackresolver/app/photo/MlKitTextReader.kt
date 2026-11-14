// MlKitTextReader.kt: TextReader on top of Google ML Kit Text Recognition v2 (Latin script, bundled model).
//
// "Bundled" means the recognition model ships inside the APK, so it works offline from the first launch
// (the Play-services variant would download a model first). Licence note for the release: ML Kit is
// closed source; see the decision recorded in docs/workplan-2026-11-14.md, item 5.
package stackresolver.app.photo

import android.graphics.Bitmap
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import kotlinx.coroutines.suspendCancellableCoroutine
import stackresolver.app.model.OcrLine
import stackresolver.app.model.Pt
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** ML Kit's on-device text recogniser, wrapped as a [TextReader]. */
class MlKitTextReader : TextReader {
    private val recognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)

    override suspend fun read(bitmap: Bitmap): List<OcrLine> = suspendCancellableCoroutine { cont ->
        // ML Kit works on its own threads and reports through listeners; this turns that into a suspend call.
        // The rotation argument is 0: we rotate the bitmap ourselves and want coordinates in that bitmap.
        recognizer.process(InputImage.fromBitmap(bitmap, 0))
            .addOnSuccessListener { text ->
                val lines = ArrayList<OcrLine>()
                for (block in text.textBlocks) {
                    for (line in block.lines) {
                        // cornerPoints: four corners, clockwise from the top-left of the text as it reads
                        val pts = line.cornerPoints
                        val corners = if (pts != null && pts.size == 4) {
                            pts.map { Pt(it.x.toFloat(), it.y.toFloat()) }
                        } else {
                            // no polygon: fall back to the upright bounding box
                            val b = line.boundingBox ?: continue
                            listOf(
                                Pt(b.left.toFloat(), b.top.toFloat()), Pt(b.right.toFloat(), b.top.toFloat()),
                                Pt(b.right.toFloat(), b.bottom.toFloat()), Pt(b.left.toFloat(), b.bottom.toFloat()),
                            )
                        }
                        lines += OcrLine(line.text, corners)
                    }
                }
                if (cont.isActive) cont.resume(lines)
            }
            .addOnFailureListener { e -> if (cont.isActive) cont.resumeWithException(e) }
    }

    override fun close() = recognizer.close()
}
