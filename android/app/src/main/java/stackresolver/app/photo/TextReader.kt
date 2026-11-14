// TextReader.kt: the one thing the photo import needs from an OCR engine, behind a small interface.
//
// Today the only implementation is MlKitTextReader. The interface exists so the engine can be swapped
// (for Tesseract, which is open source, if Google's closed-source ML Kit turns out to be a problem for a
// GPL-3.0 release) without touching anything else: PhotoScanner and PhotoCards only see OcrLine objects.
package stackresolver.app.photo

import android.graphics.Bitmap
import stackresolver.app.model.OcrLine

/** Reads the text in a picture. */
interface TextReader {
    /**
     * Every line of text found in [bitmap], with the polygon around it in the bitmap's own pixel
     * coordinates (the polygon's corner order tells the text direction, see [OcrLine]).
     */
    suspend fun read(bitmap: Bitmap): List<OcrLine>

    /** Frees the engine's resources; the reader is not used afterwards. */
    fun close()
}
