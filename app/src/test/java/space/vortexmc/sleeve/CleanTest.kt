package space.vortexmc.sleeve

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** What cleaning up, deleting later and comparing work out. No Android needed. */
class CleanTest {
    private fun photo(id: Long, size: Long = 1000 + id, name: String = "IMG_$id.jpg") =
        Media(id, false, name, 1, "Camera", "DCIM/Camera/", "external_primary", "image/jpeg", 1_700_000_000_000 - id, 0, size, 3000, 4000, 0, false)
    private val ten = List(10) { photo(it + 1L) }
    private fun Cleanup.ids() = generateSequence(0) { it + 1 }.map(::card).takeWhile { it != null }.map { it!!.id }.toList()

    @Test fun choicesCanBeTakenBackAllTheWay() {
        val c = Cleanup(ten, Progress())
        for (bin in listOf(true, false, true, true)) c.decide(bin)
        assertEquals(listOf(1L, 3L, 4L), c.tossed.map { it.id }); assertEquals(6, c.left)
        assertEquals(listOf(true, true, false, true, null), List(5) { c.undo() })
        assertEquals(ten.map { it.id }, c.ids())
        repeat(12) { c.decide(false) }
        assertEquals(0, c.left); assertEquals(10, c.decided); assertTrue(c.tossed.isEmpty())
        assertEquals(false, c.undo()); assertEquals(listOf(10L), c.ids())
    }

    @Test fun theLastLookTakesPhotosOut() {
        val c = Cleanup(ten, Progress())
        repeat(4) { c.decide(true) }
        val shown = c.tossed
        c.recheck(shown, setOf(1, 4)); assertEquals(listOf(1L, 4L), c.tossed.map { it.id })
        c.recheck(shown, setOf(1, 2, 4)); assertEquals(listOf(1L, 2L, 4L), c.tossed.map { it.id })
        c.drop { it.id in setOf(1L, 2L, 4L, 7L) } // Deleted here, or by another app.
        assertTrue(c.tossed.isEmpty()); assertEquals(1, c.decided); assertEquals(listOf(5L, 6L, 8L, 9L, 10L), c.ids())
        assertEquals(false, c.undo()); assertEquals(3L, c.card(0)!!.id)
    }

    @Test fun remembersWhatWasKeptAndWhatWaits() {
        val c = Cleanup(ten, Progress())
        for (bin in listOf(false, true, false, true)) c.decide(bin)
        val again = Cleanup(ten, c.progress())
        assertEquals(2, again.skipped); assertEquals(listOf(2L, 4L), again.tossed.map { it.id }); assertEquals(5L, again.card(0)!!.id)
        assertEquals(true, again.undo()); assertEquals(4L, again.card(0)!!.id)
        again.decide(false)
        // One was deleted elsewhere, one changed, and one is a new photo with an old id.
        val now = listOf(photo(1, 5), photo(3), photo(5), photo(11))
        val third = Cleanup(now, again.progress())
        assertEquals(1, third.skipped); assertEquals(listOf(1L, 5L, 11L), third.ids())
        assertArrayEquals(intArrayOf(Progress.sign(photo(3))), third.progress().kept)
        third.decide(true); third.startOver()
        assertEquals(0, third.skipped); assertEquals(listOf(1L), third.tossed.map { it.id }); assertEquals(listOf(3L, 5L, 11L), third.ids())
    }

    @Test fun aBigLibraryIsReadyAtOnce() {
        val many = List(50_000) { photo(it + 1L) }
        assertEquals("signs should differ", 50_000, many.mapTo(HashSet(), Progress::sign).size)
        val c = Cleanup(many, Progress(many.take(30_000).map(Progress::sign).toIntArray().apply { sort() }))
        assertEquals(30_000, c.skipped); assertEquals(30_001L, c.card(0)!!.id)
    }

    // Deleting later

    private val day = Due.DAY
    private val hour = 3_600_000L
    private val start = 1_800_000_000_000L
    private val mark = Due(5, "a b c.png", 77, "content://media/external_primary/images/media/5", start, start + 7 * day)

    @Test fun countsDaysOfTwentyFourHours() {
        assertEquals(7, Due.days(mark.due, start)); assertEquals(7, Due.days(mark.due, start + 1)); assertEquals(6, Due.days(mark.due, start + day))
        assertEquals(1, Due.days(mark.due, mark.due - 1)); assertEquals(0, Due.days(mark.due, mark.due)); assertEquals(0, Due.days(mark.due, mark.due + 9 * day))
    }

    @Test fun aChangedClockMovesTheMarksAlong() {
        val old = Clock(start, 50 * hour, 3)
        assertEquals("Nothing happened", 0, Clock(start + day, 74 * hour, 3).jump(old))
        assertEquals("A small correction", 0, Clock(start + day + 60_000, 74 * hour, 3).jump(old))
        // Two years ahead by mistake: still seven days, minus the one that has passed.
        val ahead = Clock(start + 731 * day, 74 * hour, 3)
        assertEquals(730 * day, ahead.jump(old)); assertEquals(6, Due.days(mark.moved(ahead.jump(old)).due, ahead.wall))
        val back = Clock(start - 99 * day, 74 * hour, 3)
        assertEquals(6, Due.days(mark.moved(back.jump(old)).due, back.wall))
        // After a restart the running time says nothing.
        assertEquals(0, Clock(start - 99 * day, hour, 4).jump(old)); assertEquals(0, ahead.jump(null))
        assertEquals(7, Due.days(mark.sane(start - 99 * day).due, start - 99 * day)); assertEquals(mark, mark.sane(start + day)); assertEquals(mark, mark.sane(start - 60_000))
    }

    @Test fun aReusedIdIsAnotherPhoto() {
        val m = photo(5, 77, "a b c.png")
        assertTrue(mark.fits(m)); assertFalse(mark.fits(m.copy(name = "d.png"))); assertFalse(mark.fits(m.copy(size = 78)))
        assertEquals(mark, Due.read(5, mark.write())); assertNull(Due.read(5, "12 nonsense"))
    }

    // Comparing

    private fun near(want: Float, is0: Float) = assertEquals(want, is0, 0.001f)

    @Test fun bothPhotosShowTheSamePart() {
        val big = Fit(4000f, 3000f, 1000f, 900f); val small = Fit(1600f, 1200f, 1000f, 900f)
        near(0.25f, big.whole); near(0.625f, small.whole)
        // The point under the finger stays there, on both.
        val x = 300f; val y = -100f
        fun under(f: Fit, s: Sight) = f.seen(s).let { it.u + x / (f.w * f.whole * it.zoom) to it.v + y / (f.h * f.whole * it.zoom) }
        val s = big.zoom(Sight(), 4f, x, y)
        near(under(big, Sight()).first, under(big, s).first); near(under(big, Sight()).second, under(big, s).second)
        near(under(big, s).first, under(small, s).first); near(under(big, s).second, under(small, s).second)
        // Dragging the full width of what is seen, on either.
        near(s.u - 1000f / (4000 * 0.25f * 4), big.pan(s, 1000f, 0f).u); near(big.pan(s, 40f, 0f).u, small.pan(s, 40f, 0f).u)
    }

    @Test fun edgesStayAtTheEdges() {
        val f = Fit(4000f, 3000f, 1000f, 900f)
        assertEquals(Sight(), f.seen(Sight(1f, 0.9f, 0.1f)))
        near(0.125f, f.pan(Sight(4f), 99_999f, 0f).u); near(0.875f, f.pan(Sight(4f), -99_999f, 0f).u)
        assertEquals(Sight(), f.zoom(f.zoom(Sight(), 4f, 500f, 400f), 1f, -200f, 30f).let(f::seen))
        // An upright photo fits sideways while it is this small, so dragging it never moves the wide one sideways.
        val tall = Fit(3000f, 9000f, 1000f, 900f)
        val s = Sight(2f, 0.7f, 0.5f)
        near(0.7f, tall.pan(s, 200f, 0f).u); near(0.5f, tall.seen(s).u)
    }
}
