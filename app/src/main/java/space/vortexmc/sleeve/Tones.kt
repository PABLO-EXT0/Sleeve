package space.vortexmc.sleeve

import android.graphics.Bitmap
import android.graphics.BlendMode
import android.graphics.Canvas
import android.graphics.ColorSpace
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.Shader
import java.util.concurrent.Callable
import java.util.concurrent.ExecutionException
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.exp

/** Color changes: filters, the light and color sliders, and the one-tap fix. */
object Tones {
    private val SRGB: ColorSpace = ColorSpace.get(ColorSpace.Named.SRGB)
    private val cores = Runtime.getRuntime().availableProcessors().coerceIn(2, 8)
    private val pool = ThreadPoolExecutor(cores, cores, 10, TimeUnit.SECONDS, LinkedBlockingQueue()).apply { allowCoreThreadTimeOut(true) }

    /**
     * Returns [src] itself when the look changes no pixels, otherwise a new bitmap of the same size. The vignette isn't in it,
     * because it belongs to the cropped picture: see [vignette]. [like] is the photo the one-tap fix looks at.
     */
    fun apply(src: Bitmap, look: Look, like: Bitmap = src): Bitmap {
        val color = ColorMath.of(look) { Fix.of(like) }
        val sharp = if (look.sharpness > 0) Sharp(look.sharpness, maxOf(src.width, src.height)) else null
        if (color == null && sharp == null) return src
        val table = color?.let(::Table)
        val from = readable(src)
        val w = src.width; val h = src.height
        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888, src.hasAlpha(), SRGB)
        val pad = sharp?.reach ?: 0
        val step = maxOf(64, pad * 4)
        val next = AtomicInteger()
        each(minOf(cores, (h + step - 1) / step)) {
            val strip = Strip(from, step + 2 * pad)
            val room = sharp?.Room(w, step + 2 * pad)
            while (true) {
                val y = next.getAndIncrement() * step
                if (y >= h) break
                val rows = minOf(step, h - y)
                val top = maxOf(0, y - pad)
                val n = minOf(h, y + rows + pad) - top
                val px = strip.read(top, n)
                table?.map(px, n * w)
                room?.run(px, n, y - top, rows)
                out.setPixels(px, (y - top) * w, w, 0, y, w, rows)
            }
            strip.close()
        }
        if (from !== src) from.recycle()
        // The numbers were written untouched, so this only says what they mean.
        out.setColorSpace(space(src))
        return out
    }

    /** Darkens the corners of the finished picture. Drawn instead of baked in, so it always follows the crop. */
    fun vignette(c: Canvas, w: Float, h: Float, amount: Float) {
        if (amount <= 0) return
        val v = shade?.takeIf { it.w == w && it.h == h && it.amount == amount } ?: Shade(w, h, amount).also { shade = it }
        c.drawRect(0f, 0f, w, h, v.paint)
    }

    private class Shade(val w: Float, val h: Float, val amount: Float) {
        val paint = Paint(Paint.DITHER_FLAG).apply {
            blendMode = BlendMode.SRC_ATOP
            val at = FloatArray(17) { it / 16f }
            val dark = IntArray(17) { (smooth(0.3f, 1.15f, at[it]) * 0.95f * amount * 255).toInt() shl 24 }
            shader = RadialGradient(0f, 0f, 1f, dark, at, Shader.TileMode.CLAMP).apply {
                setLocalMatrix(Matrix().apply { setScale(w * 0.7072f, h * 0.7072f); postTranslate(w / 2, h / 2) })
            }
        }
    }
    @Volatile private var shade: Shade? = null

    /** The color space to work and save in: the photo's own, unless it is one that 8 bits per color can't carry, such as HDR. */
    fun space(b: Bitmap): ColorSpace {
        val s = b.colorSpace ?: return SRGB
        if (s is ColorSpace.Rgb && s.getMinValue(0) == 0f && s.getMaxValue(0) == 1f && s.eotf.applyAsDouble(0.5) in 0.15..0.3) return s
        return if (s.isWideGamut) ColorSpace.get(ColorSpace.Named.DISPLAY_P3) else SRGB
    }

    fun readable(b: Bitmap): Bitmap = if (b.config == Bitmap.Config.HARDWARE) b.copy(Bitmap.Config.ARGB_8888, false) else b

    /** Runs [work] for 0 until [n] on all cores and waits for it. */
    fun each(n: Int, work: (Int) -> Unit) {
        try { pool.invokeAll(List(n) { i -> Callable { work(i) } }).forEach { it.get() } } catch (e: ExecutionException) { throw e.cause ?: e }
    }

    /** Reads rows of any kind of bitmap as plain numbers of its [space]. getPixels alone would squeeze wide colors into sRGB. */
    class Strip(private val from: Bitmap, rows: Int) {
        private val space = space(from)
        private val w = from.width
        private val part = Bitmap.createBitmap(w, minOf(rows, from.height), Bitmap.Config.ARGB_8888, true, space)
        private val px = IntArray(w * part.height)
        private val over = Paint().apply { blendMode = BlendMode.SRC }
        fun read(top: Int, rows: Int): IntArray {
            part.setColorSpace(space)
            Canvas(part).drawBitmap(from, 0f, -top.toFloat(), over)
            part.setColorSpace(SRGB)
            part.getPixels(px, 0, w, 0, 0, w, rows)
            return px
        }
        fun close() = part.recycle()
    }

    /** Every color's result on a grid of 33 x 33 x 33, with the colors in between worked out from the four nearest corners. */
    private class Table(color: ColorMath) {
        /** Red, green and blue in one number, 21 bits each, so one multiplication does all three. */
        private val t = LongArray(N * N * N)
        init {
            each(N) { r ->
                val p = FloatArray(3)
                fun part(i: Int) = (p[i].coerceIn(0f, 1f) * 4080 + 0.5f).toLong()
                for (g in 0 until N) for (b in 0 until N) {
                    p[0] = r / 32f; p[1] = g / 32f; p[2] = b / 32f
                    color.run(p)
                    t[(r * N + g) * N + b] = part(0) shl 42 or (part(1) shl 21) or part(2)
                }
            }
        }

        fun map(px: IntArray, n: Int) {
            val t = t; val cell = CELL; val part = PART
            for (i in 0 until n) {
                val c = px[i]
                val r = c shr 16 and 255; val g = c shr 8 and 255; val b = c and 255
                val a = (cell[r] * N + cell[g]) * N + cell[b]
                val x = part[r]; val y = part[g]; val z = part[b]
                val v = if (x >= y) {
                    if (y >= z) t[a] * (512 - x) + t[a + R] * (x - y) + t[a + R + G] * (y - z) + t[a + ALL] * z
                    else if (x >= z) t[a] * (512 - x) + t[a + R] * (x - z) + t[a + R + 1] * (z - y) + t[a + ALL] * y
                    else t[a] * (512 - z) + t[a + 1] * (z - x) + t[a + R + 1] * (x - y) + t[a + ALL] * y
                } else {
                    if (z >= y) t[a] * (512 - z) + t[a + 1] * (z - y) + t[a + G + 1] * (y - x) + t[a + ALL] * x
                    else if (z >= x) t[a] * (512 - y) + t[a + G] * (y - z) + t[a + G + 1] * (z - x) + t[a + ALL] * x
                    else t[a] * (512 - y) + t[a + G] * (y - x) + t[a + R + G] * (x - z) + t[a + ALL] * z
                } + HALF
                px[i] = c and (255 shl 24) or ((v shr 55).toInt() and 255 shl 16) or ((v shr 34).toInt() and 255 shl 8) or ((v shr 13).toInt() and 255)
            }
        }

        private companion object {
            const val N = 33
            const val R = N * N
            const val G = N
            const val ALL = R + G + 1
            const val HALF = (4096L shl 42) or (4096L shl 21) or 4096L
            val CELL = IntArray(256) { minOf(31, it * 32 / 255) }
            val PART = IntArray(256) { Math.round((it * 32 / 255f - CELL[it]) * 512) }
        }
    }

    /** Brings out edges by their difference from a soft copy. The softness follows the picture's size, so every size looks the same. */
    private class Sharp(private val amount: Float, long: Int) {
        private val blur = (long * 0.0007f).coerceAtLeast(0.3f)
        val reach = ceil(blur * 2.5f).toInt()
        private val weights = FloatArray(reach + 1) { exp(-it * it / (2 * blur * blur)) }.also { w ->
            val sum = 2 * w.sum() - w[0]
            for (i in w.indices) w[i] /= sum
        }

        inner class Room(private val w: Int, rows: Int) {
            private val light = FloatArray(w * rows)
            private val across = FloatArray(w * rows)
            private val soft = FloatArray(w)

            /** Sharpens [count] rows of [px] from row [first] on. The rows around them, [n] in all, are only looked at. */
            fun run(px: IntArray, n: Int, first: Int, count: Int) {
                for (i in 0 until n * w) { val c = px[i]; light[i] = 0.2126f * (c shr 16 and 255) + 0.7152f * (c shr 8 and 255) + 0.0722f * (c and 255) }
                for (y in 0 until n) {
                    val o = y * w
                    for (x in 0 until w) {
                        var s = light[o + x] * weights[0]
                        if (x >= reach && x < w - reach) for (k in 1..reach) s += weights[k] * (light[o + x - k] + light[o + x + k])
                        else for (k in 1..reach) s += weights[k] * (light[o + maxOf(0, x - k)] + light[o + minOf(w - 1, x + k)])
                        across[o + x] = s
                    }
                }
                for (y in first until first + count) {
                    val o = y * w
                    for (x in 0 until w) soft[x] = across[o + x] * weights[0]
                    for (k in 1..reach) {
                        val up = maxOf(0, y - k) * w; val down = minOf(n - 1, y + k) * w; val f = weights[k]
                        for (x in 0 until w) soft[x] += f * (across[up + x] + across[down + x])
                    }
                    for (x in 0 until w) {
                        val d = light[o + x] - soft[x]
                        // Noise is left alone, and strong edges get less so they don't grow bright outlines.
                        val add = Math.round(amount * 2.6f * d * (d * d / (d * d + 5f)) * 28f / (28f + abs(d)))
                        if (add == 0) continue
                        val c = px[o + x]
                        px[o + x] = c and (255 shl 24) or ((c shr 16 and 255) + add).coerceIn(0, 255).shl(16) or
                            ((c shr 8 and 255) + add).coerceIn(0, 255).shl(8) or ((c and 255) + add).coerceIn(0, 255)
                    }
                }
            }
        }
    }
}
