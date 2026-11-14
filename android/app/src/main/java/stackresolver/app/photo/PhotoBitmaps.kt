// PhotoBitmaps.kt: getting a photo into memory: the file the camera writes to, and a bounded decode.
//
// Camera: the system camera app is started with ActivityResultContracts.TakePicture and a content://
// address (FileProvider) of a file in this app's cache folder. Because the camera app writes into OUR
// file, the app needs no camera permission. Pick: PickVisualMedia hands us a content:// address.
// Decoding: phone photos are 12+ megapixels (about 48 MB as a bitmap); the text of a card title is
// readable at far less, so the long side is capped, and the EXIF "orientation" tag (phones store
// portrait photos as sideways pixels plus a tag) is applied once here.
package stackresolver.app.photo

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import android.net.Uri
import androidx.core.content.FileProvider
import java.io.File
import kotlin.math.max

/** Files and bitmaps for the photo import. */
object PhotoBitmaps {
    /** Longest side of the decoded photo in pixels. */
    const val MAX_SIDE = 2400

    /** The FileProvider authority declared in AndroidManifest.xml. */
    private fun authority(context: Context) = "${context.packageName}.fileprovider"

    /** A new empty file in the cache for the camera to write the photo into (cache/photos/, see res/xml/file_paths.xml). */
    fun newCaptureFile(context: Context): File {
        val dir = File(context.cacheDir, "photos").apply { mkdirs() }
        // remove captures left behind by sessions that were killed halfway
        dir.listFiles()?.forEach { if (System.currentTimeMillis() - it.lastModified() > 60 * 60 * 1000L) it.delete() }
        return File.createTempFile("capture-", ".jpg", dir)
    }

    /** The content:// address the camera app can write to for [file]. */
    fun uriFor(context: Context, file: File): Uri = FileProvider.getUriForFile(context, authority(context), file)

    /**
     * Reads the picture at [uri] with its long side at most [maxSide] pixels and the EXIF rotation applied.
     * Call off the main thread. Throws if it is not a readable image.
     */
    fun decode(context: Context, uri: Uri, maxSide: Int = MAX_SIDE): Bitmap {
        val resolver = context.contentResolver
        // First pass reads only the size, so a huge photo is never decoded at full size.
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        resolver.openInputStream(uri).use { BitmapFactory.decodeStream(it, null, bounds) }
        val w = bounds.outWidth
        val h = bounds.outHeight
        require(w > 0 && h > 0) { "this file is not a picture" }
        // inSampleSize shrinks by whole powers of two while decoding (cheap); the exact size comes next.
        var sample = 1
        while (max(w, h) / (sample * 2) >= maxSide) sample *= 2
        val options = BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.ARGB_8888 // ML Kit needs ARGB_8888
        }
        var bitmap = resolver.openInputStream(uri).use { BitmapFactory.decodeStream(it, null, options) }
            ?: throw IllegalArgumentException("this picture could not be decoded")
        val longSide = max(bitmap.width, bitmap.height)
        if (longSide > maxSide) {
            val k = maxSide.toFloat() / longSide
            val scaled = Bitmap.createScaledBitmap(bitmap, (bitmap.width * k).toInt(), (bitmap.height * k).toInt(), true)
            if (scaled !== bitmap) bitmap.recycle()
            bitmap = scaled
        }
        val orientation = try {
            resolver.openInputStream(uri).use {
                if (it == null) ExifInterface.ORIENTATION_NORMAL
                else ExifInterface(it).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
            }
        } catch (e: java.io.IOException) {
            ExifInterface.ORIENTATION_NORMAL // no readable EXIF: take the pixels as they are
        }
        return applyOrientation(bitmap, orientation)
    }

    /** Rotates/flips [bitmap] as the EXIF [orientation] tag says; returns the same bitmap if nothing is needed. */
    private fun applyOrientation(bitmap: Bitmap, orientation: Int): Bitmap {
        val m = Matrix()
        when (orientation) {
            ExifInterface.ORIENTATION_ROTATE_90 -> m.postRotate(90f)
            ExifInterface.ORIENTATION_ROTATE_180 -> m.postRotate(180f)
            ExifInterface.ORIENTATION_ROTATE_270 -> m.postRotate(270f)
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> m.postScale(-1f, 1f)
            ExifInterface.ORIENTATION_FLIP_VERTICAL -> m.postScale(1f, -1f)
            ExifInterface.ORIENTATION_TRANSPOSE -> { m.postRotate(90f); m.postScale(-1f, 1f) }
            ExifInterface.ORIENTATION_TRANSVERSE -> { m.postRotate(270f); m.postScale(-1f, 1f) }
            else -> return bitmap
        }
        val out = Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, m, true)
        if (out !== bitmap) bitmap.recycle()
        return out
    }

    /** A copy of [bitmap] turned clockwise by [quarterTurnsCw] quarter turns (0 returns the bitmap itself). */
    fun rotated(bitmap: Bitmap, quarterTurnsCw: Int): Bitmap {
        if (quarterTurnsCw % 4 == 0) return bitmap
        val m = Matrix().apply { postRotate(90f * (quarterTurnsCw % 4)) }
        return Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, m, true)
    }
}
