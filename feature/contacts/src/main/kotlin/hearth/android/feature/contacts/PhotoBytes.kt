package hearth.android.feature.contacts

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.net.Uri
import android.os.Build
import java.io.ByteArrayOutputStream

/** Photos made to size on the phone: a small copy for the list and the card, and a picked image that fits the suite. */
object PhotoBytes {
    /** The phone's copy: 384 px on the long side at most (a 120 dp circle at 3x), JPEG. */
    const val THUMB = 384
    /** The suite takes 2 MB at most (docs/contacts.md "The photo"); a picked image is made to fit under it. */
    const val SERVER_MAX = 2 * 1024 * 1024
    const val UPLOAD_SIDE = 1600

    /** [bytes] as a small JPEG, or the bytes as they are when they cannot be decoded (or are small already). */
    fun thumbnail(bytes: ByteArray): ByteArray {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return bytes
        if (bounds.outWidth <= THUMB && bounds.outHeight <= THUMB && bytes.size <= 64 * 1024) return bytes
        val opts = BitmapFactory.Options().apply { inSampleSize = sampleFor(bounds.outWidth, bounds.outHeight, THUMB) }
        val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts) ?: return bytes
        return jpeg(scaleDown(bmp, THUMB), 85)
    }

    /**
     * A picked image as the suite takes it: turned the way the camera held it (Android 9 and later), 1600 px on the
     * long side at most, JPEG, made smaller until it is under 2 MB. Null when it is no image.
     */
    fun forUpload(context: Context, uri: Uri): ByteArray? = runCatching {
        val bmp: Bitmap = if (Build.VERSION.SDK_INT >= 28) {
            ImageDecoder.decodeBitmap(ImageDecoder.createSource(context.contentResolver, uri)) { d, info, _ ->
                val (w, h) = info.size.width to info.size.height
                val scale = minOf(1.0, UPLOAD_SIDE.toDouble() / maxOf(w, h))
                if (scale < 1.0) d.setTargetSize((w * scale).toInt().coerceAtLeast(1), (h * scale).toInt().coerceAtLeast(1))
                d.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            }
        } else {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
            val opts = BitmapFactory.Options().apply { inSampleSize = sampleFor(bounds.outWidth, bounds.outHeight, UPLOAD_SIDE) }
            context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, opts) } ?: return null
        }
        fit(scaleDown(bmp, UPLOAD_SIDE))
    }.getOrNull()

    /** JPEG at falling quality, then smaller, until it is under the suite's 2 MB. */
    fun fit(bmp: Bitmap): ByteArray {
        var b = bmp
        while (true) {
            for (q in intArrayOf(88, 80, 70, 60)) { val out = jpeg(b, q); if (out.size < SERVER_MAX) return out }
            b = Bitmap.createScaledBitmap(b, (b.width * 3 / 4).coerceAtLeast(1), (b.height * 3 / 4).coerceAtLeast(1), true)
        }
    }

    private fun sampleFor(w: Int, h: Int, side: Int): Int { var s = 1; while (maxOf(w, h) / (s * 2) >= side) s *= 2; return s }

    private fun scaleDown(bmp: Bitmap, side: Int): Bitmap {
        val long = maxOf(bmp.width, bmp.height)
        if (long <= side) return bmp
        val f = side.toDouble() / long
        return Bitmap.createScaledBitmap(bmp, (bmp.width * f).toInt().coerceAtLeast(1), (bmp.height * f).toInt().coerceAtLeast(1), true)
    }

    private fun jpeg(bmp: Bitmap, quality: Int): ByteArray = ByteArrayOutputStream().also { bmp.compress(Bitmap.CompressFormat.JPEG, quality, it) }.toByteArray()
}
