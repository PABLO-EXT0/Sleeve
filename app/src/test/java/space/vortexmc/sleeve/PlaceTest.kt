package space.vortexmc.sleeve

import android.graphics.Bitmap
import android.graphics.Bitmap.CompressFormat
import android.graphics.BitmapFactory
import androidx.exifinterface.media.ExifInterface
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer

/** Reads every byte back, because "removed" has to mean removed. */
@RunWith(RobolectricTestRunner::class)
class PlaceTest {
    @get:Rule val folder = TemporaryFolder()

    private fun photo(format: CompressFormat, name: String) = File(folder.root, name).apply {
        outputStream().use { Shots.sample(300, 400).compress(format, 90, it) }
        ExifInterface(this).apply {
            setLatLong(48.8583, 2.2945); setAltitude(35.0); setAttribute(ExifInterface.TAG_MODEL, "Camera"); setAttribute(ExifInterface.TAG_ORIENTATION, "6")
            setAttribute(ExifInterface.TAG_GPS_AREA_INFORMATION, "Somewhere"); setAttribute(ExifInterface.TAG_USER_COMMENT, "lat:gps 48.8583")
            saveAttributes()
        }
    }
    private fun sample(name: String) = File(folder.root, name).apply { writeBytes(PlaceTest::class.java.getResource("/place/$name")!!.readBytes()) }
    private fun look(f: File) = RandomAccessFile(f, "r").use { Place.look(it.channel) }
    private fun wipe(f: File) = RandomAccessFile(f, "rw").use { Place.wipe(it.channel) }
    private fun File.has(s: String) = String(readBytes(), Charsets.ISO_8859_1).contains(s)
    private fun segment(m: Int, b: ByteArray) = byteArrayOf(-1, m.toByte()) + ByteBuffer.allocate(2).putShort((b.size + 2).toShort()).array() + b
    private fun box(type: String, b: ByteArray) = ByteBuffer.allocate(4).putInt(b.size + 8).array() + type.toByteArray(Charsets.ISO_8859_1) + b
    private fun pixels(f: File): Bitmap = BitmapFactory.decodeFile(f.path)

    private val xmp = """<x:xmpmeta xmlns:x="adobe:ns:meta/"><rdf:RDF><rdf:Description hdrgm:Version="1.0" exif:GPSLatitude="48,51.498N" photoshop:City='Paris'><Iptc4xmpCore:Location>Trocadero</Iptc4xmpCore:Location><dc:title>Kept</dc:title></rdf:Description></rdf:RDF></x:xmpmeta>"""

    private fun checkPhoto(f: File, samePixels: Boolean = true) {
        val before = pixels(f); val size = f.length()
        assertNotNull(ExifInterface(f).latLong)
        assertEquals(Place.Seen.SOME, look(f)); assertEquals("Looking changes nothing", size, f.length()); assertNotNull(ExifInterface(f).latLong)
        assertTrue(wipe(f))
        val x = ExifInterface(f)
        assertNull(x.latLong); assertNull(x.getAttribute(ExifInterface.TAG_GPS_ALTITUDE)); assertNull(x.getAttribute(ExifInterface.TAG_GPS_AREA_INFORMATION))
        assertEquals("Camera", x.getAttribute(ExifInterface.TAG_MODEL)); assertEquals(6, x.getAttributeInt(ExifInterface.TAG_ORIENTATION, 0))
        for (s in listOf("Somewhere", "48.8583", "48,51")) assertFalse(s, f.has(s))
        if (samePixels) assertTrue(before.sameAs(pixels(f)))
        assertEquals(size, f.length())
    }

    @Test fun jpeg() = checkPhoto(photo(CompressFormat.JPEG, "a.jpg"))
    @Test fun png() = checkPhoto(photo(CompressFormat.PNG, "a.png"))
    @Suppress("DEPRECATION") @Test fun webp() = checkPhoto(photo(CompressFormat.WEBP, "a.webp"))

    @Test fun jpegWithEverythingElseThatCanHoldAPlace() {
        val f = photo(CompressFormat.JPEG, "b.jpg")
        val plain = f.readBytes()
        val city = byteArrayOf(0x1C, 2, 90, 0, 5) + "Paris".toByteArray() + byteArrayOf(0x1C, 2, 120, 0, 4) + "Text".toByteArray()
        val iptc = "Photoshop 3.0\u00008BIM".toByteArray() + byteArrayOf(4, 4, 0, 0) + ByteBuffer.allocate(4).putInt(city.size).array() + city
        val more = "http://ns.adobe.com/xmp/extension/\u0000".toByteArray() + ByteArray(40) { '0'.code.toByte() }
        val split = xmp.length / 3 // In the middle of the name of a tag.
        val head = byteArrayOf(-1, 0xD8.toByte()) + segment(0xE1, "http://ns.adobe.com/xap/1.0/\u0000$xmp".toByteArray()) + segment(0xED, iptc) +
            segment(0xE1, more + xmp.take(split).toByteArray()) + segment(0xE1, more + xmp.drop(split).toByteArray()) + segment(0xE6, "GPMF+48.8583+002.2945".toByteArray())
        val map = head + plain.drop(2)
        val video = box("ftyp", "mp42".toByteArray() + ByteArray(4)) + box("moov", box("udta", box("\u00A9xyz", byteArrayOf(0, 18, 0x15, 0xC7.toByte()) + "+48.8583+002.2945/".toByteArray())))
        f.writeBytes(map + map + video)
        val size = f.length()
        checkPhoto(f)
        for (s in listOf("Paris", "Trocadero", "+48")) assertFalse(s, f.has(s))
        for (s in listOf("hdrgm:Version=\"1.0\"", "<dc:title>Kept</dc:title>", "Text", "moov")) assertTrue(s, f.has(s))
        assertEquals(size, f.length())
        // Notes behind the picture that nobody can read are cut off.
        f.writeBytes(plain + "SOMETHING 48.8583 SEFT".toByteArray())
        checkPhotoCut(f, plain.size)
    }

    private fun checkPhotoCut(f: File, size: Int) { assertTrue(wipe(f)); assertEquals(size.toLong(), f.length()); assertNotNull(pixels(f)) }

    @Test fun formatsWithBoxesAndChunks() {
        for (name in listOf("photo.avif", "photo.webp", "photo.png")) {
            val f = sample(name)
            val known = name != "photo.avif" // Only Android itself can read those details.
            if (known) assertNotNull(name, ExifInterface(f).latLong)
            assertEquals(name, Place.Seen.SOME, look(f))
            val size = f.length()
            assertTrue(name, wipe(f))
            if (known) { assertNull(name, ExifInterface(f).latLong); assertEquals("Maker", ExifInterface(f).getAttribute(ExifInterface.TAG_MAKE)) }
            assertFalse(name, f.has("48,51")); if (name != "photo.png") assertTrue(name, f.has("Kept"))
            assertEquals(size, f.length())
            f.copyTo(File(System.getProperty("shots"), "place/$name"), true)
        }
    }

    @Test fun videos() {
        for (name in listOf("video.mp4", "video.mov", "camera.mp4")) {
            val f = sample(name); val size = f.length()
            assertEquals(name, Place.Seen.SOME, look(f))
            assertTrue(name, wipe(f)); assertEquals(size, f.length())
            assertFalse(name, f.has("+48.8583")); assertFalse(name, f.has("loci")); assertFalse(name, f.has("\u00A9xyz"))
            f.copyTo(File(System.getProperty("shots"), "place/$name"), true)
        }
    }

    @Test fun neverClaimsWhatItCantKnow() {
        val f = File(folder.root, "x")
        fun of(b: ByteArray) = f.apply { writeBytes(b) }
        assertEquals(Place.Seen.UNSURE, look(of("Not a picture at all, just words".toByteArray())))
        assertEquals("Cut short", Place.Seen.UNSURE, look(of(sample("video.mp4").readBytes().let { it.copyOf(it.size - 200) })))
        val drone = sample("video.mp4").readBytes()
        val at = String(drone, Charsets.ISO_8859_1).indexOf("stsd") + 16
        "camm".toByteArray().copyInto(drone, at)
        assertEquals("A track with the way it went", Place.Seen.UNSURE, look(of(drone)))
        assertFalse(wipe(f))
    }
}
