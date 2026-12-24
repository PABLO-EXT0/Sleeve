package space.vortexmc.sleeve

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Bitmap.CompressFormat
import android.graphics.ColorSpace
import android.graphics.ImageDecoder
import android.net.Uri
import android.os.Build
import android.util.Log
import java.io.File
import kotlin.math.roundToInt

/** Sizes for sharing. A picture gets [long] pixels on its longer side, or more if the shorter one would end up below [short], so tall screenshots stay readable. */
enum class Shrink(val label: String, private val long: Int, private val short: Int, private val quality: Int) {
    SMALL("Small, for chats", 1600, 1080, 80), MEDIUM("Medium", 2560, 1440, 86);

    fun scale(w: Int, h: Int) = scale(w, h, long, short)

    /** Writes a smaller copy into [folder]. Null if there is nothing to gain, or if the picture moves, so the original should be sent. */
    fun copy(c: Context, m: Media, folder: File): File? {
        if (m.video || m.mime == "image/gif") return null
        val made = ArrayList<File>()
        try {
            var smaller = false
            val b = read(c, m.uri) { w, h -> scale(w, h).also { smaller = it < 1f } } ?: return null
            folder.mkdirs()
            fun write(format: CompressFormat, quality: Int, end: String) {
                val f = File(folder, m.name.substringBeforeLast('.') + end)
                made += f
                f.outputStream().buffered(1 shl 16).use { check(b.compress(format, quality, it)) }
            }
            val png = m.mime == "image/png"
            val clear = b.hasAlpha() && clear(b)
            // Flat pictures with text are often smallest as PNG, and screenshots of photos as JPEG. Text needs a finer JPEG.
            if (png && smaller || clear) write(CompressFormat.PNG, 100, ".png")
            if (!clear) write(CompressFormat.JPEG, if (png) quality + 10 else quality, ".jpg")
            b.recycle()
            val best = made.minBy { it.length() }
            made.forEach { if (it != best) it.delete() }
            // A tiny gain isn't worth losing quality for. The photo details still have to fit in, too.
            return best.takeIf { it.length() < m.size * 0.95 - 1000 } ?: null.also { best.delete() }
        } catch (e: Exception) { Log.w("Sleeve", "Shrinking failed", e) } catch (e: OutOfMemoryError) { Log.w("Sleeve", "Shrinking ran out of memory") }
        made.forEach { it.delete() }
        return null
    }

    companion object {
        fun scale(w: Int, h: Int, long: Int, short: Int) = maxOf(long.toFloat() / maxOf(w, h), short.toFloat() / minOf(w, h)).coerceAtMost(1f)

        /**
         * A picture, upright and scaled by what [fit] says for its size. Null if it moves, unless it should be [still]: then this is its first
         * frame, in the colors that every program knows.
         */
        fun read(c: Context, uri: Uri, still: Boolean = false, fit: (Int, Int) -> Float = { _, _ -> 1f }): Bitmap? {
            var w = 0; var h = 0; var moves = false
            var b = ImageDecoder.decodeBitmap(ImageDecoder.createSource(c.contentResolver, uri)) { d, i, _ ->
                d.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                if (still) d.setTargetColorSpace(ColorSpace.get(ColorSpace.Named.SRGB))
                moves = i.isAnimated
                val k = fit(i.size.width, i.size.height)
                w = maxOf(1, (i.size.width * k).roundToInt()); h = maxOf(1, (i.size.height * k).roundToInt())
                // JPEGs are averaged when they are read at half the size. Other formats skip pixels, which makes text jagged, so those are read whole if they fit.
                var n = if (i.mimeType == "image/jpeg") (1 / k).toInt().takeHighestOneBit() else 1
                while (i.size.width.toLong() * i.size.height / (n * n) > 64_000_000) n *= 2
                if (n > 1) d.setTargetSampleSize(n)
            }
            if (moves && !still) { b.recycle(); return null }
            // The light map of an HDR photo takes up a lot of space, and the photo looks right without it.
            if (Build.VERSION.SDK_INT >= 34) b.gainmap = null
            fun to(x: Int, y: Int) { val next = Bitmap.createScaledBitmap(b, x, y, true); if (next !== b) b.recycle(); b = next }
            // In halves, so every pixel counts and fine lines don't break up.
            while (b.width >= w * 2 && b.height >= h * 2) to(b.width / 2, b.height / 2)
            if (b.width > w || b.height > h) to(w, h)
            return b
        }

        private fun clear(b: Bitmap): Boolean {
            val row = IntArray(b.width)
            for (y in 0 until b.height) { b.getPixels(row, 0, b.width, 0, y, b.width, 1); if (row.any { it ushr 24 != 255 }) return true }
            return false
        }
    }
}
