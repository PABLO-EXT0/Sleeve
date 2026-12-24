package space.vortexmc.sleeve

import android.graphics.RectF
import java.io.OutputStream
import java.util.Locale

/** Page sizes, in points of 1/72 inch. */
enum class Paper(val label: String, private val short: Float, private val long: Float) {
    A4("A4", 595.28f, 841.89f), LETTER("Letter", 612f, 792f), PHOTO("Fit to photo", 595.28f, 0f);

    /** One page: its size, and where the photo goes, measured from the top. */
    class Page(val w: Float, val h: Float, val photo: RectF)

    /** The page for a photo of [w] by [h] pixels. Wide photos get a page on its side. */
    fun page(w: Int, h: Int, margin: Boolean): Page {
        val edge = if (margin) 24f else 0f
        if (this == PHOTO) {
            // Readers can't open pages longer than 200 inches.
            val k = minOf(short / minOf(w, h), 14000f / maxOf(w, h))
            return Page(w * k + 2 * edge, h * k + 2 * edge, RectF(edge, edge, edge + w * k, edge + h * k))
        }
        val x = if (w > h) long else short; val y = if (w > h) short else long
        val k = minOf((x - 2 * edge) / w, (y - 2 * edge) / h)
        val l = (x - w * k) / 2; val t = (y - h * k) / 2
        return Page(x, y, RectF(l, t, l + w * k, t + h * k))
    }
}

/** Writes a PDF with one JPEG on each page, straight to [stream], so only one page is in memory at a time. */
class Pdf(private val stream: OutputStream, private val title: String) {
    private var length = 0L
    /** Where each object begins. The first two are written at the end, once the pages are known. */
    private val starts = arrayListOf(0L, 0L)
    var pages = 0; private set

    init { put("%PDF-1.4\n%\u00E2\u00E3\u00CF\u00D3\n") }

    private fun put(b: ByteArray) { stream.write(b); length += b.size }
    private fun put(s: String) = put(s.toByteArray(Charsets.ISO_8859_1))
    private fun begin(n: Int) { if (n > starts.size) starts += length else starts[n - 1] = length; put("$n 0 obj\n") }
    private fun data(head: String, b: ByteArray) { put("<<$head/Length ${b.size}>>\nstream\n"); put(b); put("\nendstream\nendobj\n") }
    private fun n(v: Float) = String.format(Locale.US, "%.2f", v)

    fun add(jpeg: ByteArray, w: Int, h: Int, page: Paper.Page) {
        val at = 3 + pages++ * 3
        begin(at); put("<</Type/Page/Parent 2 0 R/MediaBox[0 0 ${n(page.w)} ${n(page.h)}]/Resources<</XObject<</P ${at + 2} 0 R>>>>/Contents ${at + 1} 0 R>>\nendobj\n")
        val r = page.photo
        begin(at + 1); data("", "q ${n(r.width())} 0 0 ${n(r.height())} ${n(r.left)} ${n(page.h - r.bottom)} cm /P Do Q".toByteArray())
        begin(at + 2); data("/Type/XObject/Subtype/Image/Width $w/Height $h/ColorSpace/DeviceRGB/BitsPerComponent 8/Filter/DCTDecode", jpeg)
    }

    fun end() {
        begin(1); put("<</Type/Catalog/Pages 2 0 R>>\nendobj\n")
        begin(2); put("<</Type/Pages/Count $pages/Kids[${(0 until pages).joinToString(" ") { "${3 + it * 3} 0 R" }}]>>\nendobj\n")
        val info = starts.size + 1
        begin(info); put("<</Title<FEFF${title.toByteArray(Charsets.UTF_16BE).joinToString("") { "%02X".format(it) }}>/Creator(Sleeve)>>\nendobj\n")
        val table = length
        put("xref\n0 ${starts.size + 1}\n0000000000 65535 f \n" + starts.joinToString("") { String.format(Locale.US, "%010d 00000 n \n", it) })
        put("trailer\n<</Size ${starts.size + 1}/Root 1 0 R/Info $info 0 R>>\nstartxref\n$table\n%%EOF\n")
        stream.flush()
    }
}
