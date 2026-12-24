package space.vortexmc.sleeve

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.ByteArrayOutputStream
import java.io.File

@RunWith(RobolectricTestRunner::class)
class PdfTest {
    @Test fun pagesFollowThePhotos() {
        Paper.A4.page(3000, 4000, false).let { assertTrue(it.w < it.h); assertEquals(0f, it.photo.left, 0.1f); assertEquals(it.h, it.photo.top + it.photo.bottom, 0.1f) }
        Paper.A4.page(4000, 3000, true).let { assertTrue(it.w > it.h); assertTrue(it.photo.left >= 23.9f && it.photo.top >= 23.9f); assertEquals(4 / 3f, it.photo.width() / it.photo.height(), 0.01f) }
        Paper.PHOTO.page(1080, 2340, true).let { assertEquals(1080 / 2340f, it.photo.width() / it.photo.height(), 0.001f); assertEquals(it.w, it.photo.right + 24, 0.1f) }
        assertTrue(Paper.PHOTO.page(1080, 60000, false).h <= 14400)
    }

    @Test fun writesPagesInOrder() {
        val f = File.createTempFile("test", ".pdf")
        f.outputStream().use { o ->
            val pdf = Pdf(o, "Été (1)")
            for (i in 1..12) {
                val b = Shots.sample(300 + i, 400)
                val jpeg = ByteArrayOutputStream().also { b.compress(Bitmap.CompressFormat.JPEG, 80, it) }.toByteArray()
                pdf.add(jpeg, b.width, b.height, Paper.PHOTO.page(b.width, b.height, i % 2 == 0))
            }
            pdf.end()
        }
        check(f, 12)
        val widths = Regex("/Width (\\d+)").findAll(f.readText(Charsets.ISO_8859_1)).map { it.groupValues[1].toInt() }.toList()
        assertEquals((301..312).toList(), widths)
        f.copyTo(File(System.getProperty("shots"), "pdf-order.pdf"), true); f.delete()
    }

    companion object {
        /** Follows the file's own table, the way a reader does, and opens every picture. */
        fun check(f: File, pages: Int) {
            val b = f.readBytes(); val s = String(b, Charsets.ISO_8859_1)
            assertTrue(s.startsWith("%PDF-1.4"))
            val table = s.substringAfterLast("startxref\n").substringBefore('\n').toInt()
            val rows = s.substring(table).lines()
            assertEquals("xref", rows[0])
            val starts = rows.drop(3).takeWhile { it.endsWith("n ") }.map { it.take(10).toInt() }
            starts.forEachIndexed { i, at -> assertTrue("object ${i + 1}", s.startsWith("${i + 1} 0 obj\n", at)) }
            assertTrue(s.contains("/Count $pages/"))
            assertEquals(pages, Regex("/Type/Page/Parent").findAll(s).count())
            val images = Regex("/Width (\\d+)/Height (\\d+)[^>]*/Length (\\d+)>>\nstream\n").findAll(s).toList()
            assertEquals(pages, images.size)
            for (m in images) BitmapFactory.decodeByteArray(b, m.range.last + 1, m.groupValues[3].toInt()).let {
                assertNotNull(it); assertEquals(m.groupValues[1].toInt(), it.width); assertEquals(m.groupValues[2].toInt(), it.height)
            }
        }
    }
}
