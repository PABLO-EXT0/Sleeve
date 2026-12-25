package space.vortexmc.sleeve

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.util.Locale

class ModelTest {
    private val zone = ZoneId.of("Africa/Cairo")
    private val today = LocalDate.of(2026, 12, 23)
    private var next = 1L

    private fun media(at: String, name: String = "IMG.jpg", bucket: String = "Camera", video: Boolean = false, size: Long = 1000, mime: String = "image/jpeg") =
        Media(next++, video, name, bucket.hashCode().toLong(), bucket, "DCIM/$bucket/", "external_primary", mime,
            LocalDateTime.parse(at).atZone(zone).toInstant().toEpochMilli(), 0, size, 100, 100, 0, false)

    private fun rows(items: List<Media>, mode: Sections) = Rows.of(items, mode, zone, today, Locale.ENGLISH)

    @Test fun videosAreFoundByPartOfTheirNameAsItIsTyped() {
        val trip = media("2026-12-01T10:00", "Beach_trip 2026.mp4", video = true)
        val cake = media("2026-12-02T10:00", "Birthday cake.MOV", bucket = "Beach", video = true)
        val photo = media("2026-12-03T10:00", "beach.jpg")
        val all = listOf(trip, cake, photo)
        assertEquals(listOf(trip, cake), Search.videos("", all))
        for (q in listOf("b", "BEA", "trip beach", "ach_tr")) assertEquals(q, true, trip in Search.videos(q, all))
        // Not by album, not by the ending of the file, and never a photo.
        assertEquals(listOf(trip), Search.videos("beach", all))
        assertEquals(emptyList<Media>(), Search.videos("mp4", all))
    }

    @Test fun daysSplitAtLocalMidnight() {
        val r = rows(listOf(media("2026-12-23T00:00"), media("2026-12-22T23:59"), media("2026-12-17T10:00"), media("2026-12-16T10:00"), media("2025-11-30T10:00")), Sections.DAY)
        assertEquals(listOf("Today", "Yesterday", "Thursday", "December 16", "November 30, 2025"), r.cards.map { it.name })
        assertEquals(listOf(0, 1, 2, 3, 4), r.cards.map { it.start })
    }

    @Test fun monthsNameTheYearOnlyWhenItIsAnother() {
        val r = rows(listOf(media("2026-12-23T00:00"), media("2026-12-01T10:00"), media("2025-12-30T10:00")), Sections.MONTH)
        assertEquals(listOf("December", "December 2025"), r.cards.map { it.name })
        assertEquals(listOf("2", "1"), r.cards.map { it.detail })
    }

    @Test fun everyItemIsOnOneCard() {
        val items = (0 until 3000).map { i -> media(LocalDateTime.of(2026, 12, 1, 0, 0).minusHours(i * 7L).toString()) }
        for (mode in Sections.entries) {
            val r = rows(items, mode)
            assertEquals(items.indices.toList(), r.cards.flatMap { it.start until it.start + it.count })
            assertEquals(r.cards.size, r.cards.map { it.key }.toSet().size)
            for (i in items.indices step 37) assertTrue(r.cards[r.cardOf(i)].let { i in it.start until it.start + it.count })
        }
    }

    @Test fun snapshotComesBackTheSameOrNotAtAll() {
        val f = File.createTempFile("newest", null)
        val items = (0 until 300).map { i -> media(LocalDateTime.of(2026, 12, 1, 0, 0).minusHours(i * 7L).toString(), "Фото \uD83D\uDE00 $i.jpg", video = i % 5 == 0) }
        Snapshot.write(f, Snapshot(12345, items))
        val back = Snapshot.read(f)!!
        assertEquals(12345, back.total); assertEquals(items, back.items)
        val good = f.readBytes()
        for (cut in listOf(0, 3, 11, good.size / 2, good.size - 1)) { f.writeBytes(good.copyOf(cut)); assertNull(Snapshot.read(f)) }
        f.writeBytes(good.clone().also { it[good.size / 2] = (it[good.size / 2] + 1).toByte() }); assertNull(Snapshot.read(f))
        f.delete(); assertNull(Snapshot.read(f))
    }

    @Test fun searchCombinesWords() {
        val a = media("2025-03-04T10:00", "beach.jpg")
        val b = media("2025-03-09T10:00", "clip.mp4", video = true)
        val c = media("2026-03-04T10:00", "beach2.jpg", bucket = "WhatsApp Images")
        val all = listOf(c, b, a)
        fun find(q: String) = Search.run(q, all, zone, today)
        assertEquals(listOf(b, a), find("march 2025"))
        assertEquals(listOf(b), find("video march"))
        assertEquals(listOf(c, a), find("mar 4"))
        assertEquals(listOf(c, a), find("BEACH"))
        assertEquals(listOf(c), find("whatsapp"))
        assertEquals(emptyList<Media>(), find("  "))
        assertEquals(emptyList<Media>(), find("today"))
    }

    @Test fun namesAreMadeSafe() {
        assertEquals("a b", clean("a/b"))
        assertEquals("Trip", clean("  ..Trip.. "))
        assertNull(clean("../.."))
        assertNull(clean("   "))
    }

    @Test fun sizesAndTimes() {
        assertEquals("1 KB", bytes(12)); assertEquals("1.5 MB", bytes(1_500_000)); assertEquals("12 MB", bytes(12_400_000)); assertEquals("2.1 GB", bytes(2_100_000_000))
        assertEquals("0:07", clock(7_900)); assertEquals("1:02:03", clock(3_723_000))
    }
}
