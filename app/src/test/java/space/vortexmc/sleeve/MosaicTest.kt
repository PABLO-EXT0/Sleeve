package space.vortexmc.sleeve

import android.graphics.Bitmap
import android.graphics.Color
import android.os.SystemClock
import android.view.MotionEvent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.math.abs
import kotlin.random.Random

@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w411dp-h891dp-420dpi")
class MosaicTest {
    private fun noise(w: Int, h: Int, alpha: Boolean = false) = Random(5).let { r -> Bitmap.createBitmap(IntArray(w * h) { if (alpha) r.nextInt() else r.nextInt() or 0xFF000000.toInt() }, w, h, Bitmap.Config.ARGB_8888) }
    private fun Bitmap.all() = IntArray(width * height).also { getPixels(it, 0, width, 0, 0, width, height) }
    private fun box(l: Float, t: Float, r: Float, b: Float, square: Float = 0.04f) = Mark.Mosaic(listOf(l, t, r, b), 0f, square)

    /** Which pixels a mosaic changes in a picture of noise. */
    private fun hidden(b: Bitmap, marks: List<Mark.Mosaic>) = Mosaics.apply(b, marks).let { o -> val x = b.all(); val y = o.all(); BooleanArray(x.size) { x[it] != y[it] } }

    @Test fun nothingToDoGivesTheSamePicture() {
        val b = noise(300, 200)
        assertSame(b, Mosaics.apply(b, emptyList()))
        assertSame(b, Mosaics.apply(b, listOf(box(3f, 3f, 4f, 4f))))
    }

    @Test fun onlyFlatSquaresAreLeft() {
        for (alpha in listOf(false, true)) {
            val b = noise(1300, 970, alpha)
            // Two sizes on top of each other, a brush, and squares asked for far below the minimum.
            val marks = listOf(box(0.1f, 0.1f, 0.5f, 0.5f, 0.09f), Mark.Mosaic(listOf(0.3f, 0.3f, 0.9f, 0.6f), 0.08f, 0.0001f), box(0.2f, 0.4f, 1f, 0.74f, 0.05f))
            val out = Mosaics.apply(b, marks)
            assertEquals(b.hasAlpha(), out.hasAlpha()); assertEquals(b.colorSpace, out.colorSpace)
            // Another photo with the same averages must give the very same squares: swapping two pixels inside a square changes nothing.
            val grid = Mosaics.Squares(b.width, b.height, 0.05f).apply { cover(marks[2]) }
            val changed = b.copy(Bitmap.Config.ARGB_8888, true)
            grid.each { _, i, j ->
                val x = grid.x(i) + 3; val y = grid.y(j) + 5
                val v = b.getPixel(x, y); changed.setPixel(x, y, b.getPixel(x + 9, y + 11)); changed.setPixel(x + 9, y + 11, v)
                val flat = out.getPixel(x, y)
                for (yy in grid.y(j) until grid.y(j + 1)) for (xx in grid.x(i) until grid.x(i + 1)) assertEquals(flat, out.getPixel(xx, yy))
            }
            val again = Mosaics.apply(changed, listOf(marks[2]))
            val once = Mosaics.apply(b, listOf(marks[2]))
            grid.each { _, i, j -> assertEquals(once.getPixel(grid.x(i), grid.y(j)), again.getPixel(grid.x(i), grid.y(j))) }
            assertTrue(grid.x(1) >= 32 && grid.y(1) >= 32)
        }
    }

    @Test fun theBrightnessMapGoesToo() {
        val b = noise(400, 300).apply { gainmap = android.graphics.Gainmap(noise(100, 75)) }
        assertEquals(null, Mosaics.apply(b, listOf(box(0f, 0f, 0.2f, 0.2f))).gainmap)
        assertTrue(b.hasGainmap())
    }

    @Test fun squaresHoldTheAverage() {
        val b = noise(400, 300)
        val s = Mosaics.Squares(400, 300, 0.1f).apply { cover(box(0f, 0f, 1f, 1f)) }
        val out = Mosaics.apply(b, listOf(box(0f, 0f, 1f, 1f, 0.1f)))
        s.each { _, i, j ->
            var sum = 0; var n = 0
            for (y in s.y(j) until s.y(j + 1)) for (x in s.x(i) until s.x(i + 1)) { sum += Color.green(b.getPixel(x, y)); n++ }
            assertTrue(abs(sum / n - Color.green(out.getPixel(s.x(i), s.y(j)))) <= 1)
        }
    }

    @Test fun previewAndFullSizeCoverTheSame() {
        val r = Random(2)
        for ((w, h) in listOf(4000 to 3000, 3024 to 4032, 1080 to 2340, 5000 to 811, 2571 to 3999)) repeat(40) {
            val big = maxOf(w, h)
            val square = 0.025f + r.nextFloat() * 0.1f
            val full = Mosaics.Squares(w, h, square); val small = Mosaics.Squares((w.toLong() * 1600 / big).toInt(), (h.toLong() * 1600 / big).toInt(), square)
            val m = if (it % 3 == 0) box(r.nextFloat(), r.nextFloat(), r.nextFloat(), r.nextFloat()) else Mark.Mosaic(List(8) { r.nextFloat() }, 0.05f, square)
            full.cover(m); small.cover(m)
            assertEquals(full.across, small.across); assertEquals(full.down, small.down)
            for (n in 0 until full.across * full.down) assertEquals(full[n], small[n])
        }
    }

    @Test fun aBigPhotoIsQuick() {
        val b = Bitmap.createBitmap(8160, 6120, Bitmap.Config.ARGB_8888)
        val t = System.nanoTime()
        Mosaics.apply(b, listOf(box(0f, 0f, 1f, 1f)))
        println("50 megapixels: ${(System.nanoTime() - t) / 1_000_000} ms")
    }

    private fun mosaics(a: EditorActivity) = a.edit.marks.filterIsInstance<Mark.Mosaic>()

    /** A place in the picture on screen, as shares of its size. */
    private fun at(a: EditorActivity, x: Float, y: Float) = a.view.picture.let { floatArrayOf(it.left + it.width() * x, it.top + it.height() * y) }

    private fun covered(a: EditorActivity, s: BooleanArray, x: Float, y: Float): Boolean {
        val p = floatArrayOf(x, y); a.view.toPhoto.mapPoints(p); val b = a.view.photo!!
        return s[p[1].toInt() * b.width + p[0].toInt()]
    }

    @Test fun touchedPlacesAreHiddenOnATurnedCroppedPhoto() {
        val photo = noise(1200, 1600)
        for (shape in listOf(Shape(), Shape(1), Shape(3, true, 7f, 0.1f, 0.2f, 0.8f, 0.9f), Shape(2, false, -20f, 0.2f, 0.2f, 0.8f, 0.8f))) {
            val a = Shots.editor("Mosaic", photo)
            a.commit(Edit(shape)); Shots.screen(a, "mosaic_shape")
            // Unrelated marks must stay where they are.
            val words = Mark.Words("hi", 0.5f, 0.5f, 0.1f, 0f, -1)
            a.commit(a.edit.copy(marks = listOf(words)))
            val p = at(a, 0.2f, 0.2f) + at(a, 0.7f, 0.4f) + at(a, 0.6f, 0.6f)
            Shots.drag(a.view, *p)
            assertEquals(words, a.edit.marks[0]); assertEquals(1, mosaics(a).size)
            val r = mosaics(a)[0].width / 2 * a.view.unit
            var s = hidden(photo, mosaics(a))
            for (i in 0..2) for (d in listOf(0f to 0f, r - 2 to 0f, 0f to 2 - r)) assertTrue(covered(a, s, p[i * 2] + d.first, p[i * 2 + 1] + d.second))
            Shots.tap(a, "Undo"); assertEquals(listOf(words), a.edit.marks)

            Shots.tap(a, "Box")
            val l = at(a, 0.3f, 0.3f); val o = at(a, 0.6f, 0.5f)
            Shots.drag(a.view, l[0], l[1], (l[0] + o[0]) / 2, l[1] + 5, o[0], o[1])
            val m = mosaics(a).single()
            // Straight on screen, whatever the photo is turned by.
            val q = m.points.map { it * 1600 }.toFloatArray().also { a.view.toView.mapPoints(it) }
            for ((i, v) in listOf(l[0], l[1], o[0], l[1], o[0], o[1], l[0], o[1]).withIndex()) assertEquals(v, q[i], 0.5f)
            s = hidden(photo, mosaics(a))
            for (x in 0..10) for (y in 0..10) assertTrue(covered(a, s, l[0] + (o[0] - l[0]) * x / 10, l[1] + (o[1] - l[1]) * y / 10))
            assertTrue(!covered(a, s, at(a, 0.95f, 0.95f)[0], at(a, 0.95f, 0.95f)[1]))
            a.finish()
        }
    }

    @Test fun boxesCanBeMovedResizedAndDeleted() {
        val a = Shots.editor("Mosaic", noise(1200, 1600)); Shots.tap(a, "Box"); Shots.screen(a, "mosaic_noise")
        val l = at(a, 0.2f, 0.2f); val r = at(a, 0.6f, 0.6f); val mid = at(a, 0.4f, 0.4f); val to = at(a, 0.5f, 0.5f); val out = at(a, 0.9f, 0.9f)
        Shots.drag(a.view, *l, *r); Shots.settle()
        val first = mosaics(a).single()
        Shots.drag(a.view, *mid, *to, *to); Shots.settle()
        val second = mosaics(a).single()
        assertTrue(second.points[0] > first.points[0] && abs((second.points[2] - second.points[0]) - (first.points[2] - first.points[0])) < 0.001f)
        // A tap next to it lets go, a tap on it selects it again.
        Shots.drag(a.view, *out, *out); Shots.tap(a, "Remove all"); assertEquals(0, mosaics(a).size); Shots.tap(a, "Undo")
        Shots.drag(a.view, *to, *to); assertEquals(second, mosaics(a).single())
        val c = second.points.map { it * 1600 }.toFloatArray().also { a.view.toView.mapPoints(it) }
        Shots.drag(a.view, c[4], c[5], c[4] - 60, c[5] - 60, c[4] - 120, c[5] - 90)
        val third = mosaics(a).single()
        assertEquals(second.points[0], third.points[0], 0.001f); assertTrue(third.points[4] < second.points[4])
        // A second finger during a move puts everything back.
        val t = SystemClock.uptimeMillis()
        for ((what, p) in listOf(MotionEvent.ACTION_DOWN to l.map { it + 200 }, MotionEvent.ACTION_MOVE to l.map { it + 400 }, MotionEvent.ACTION_CANCEL to l.map { it + 400 }))
            MotionEvent.obtain(t, t, what, p[0], p[1], 0).let { a.tool!!.touch(it); it.recycle() }
        assertEquals(third, mosaics(a).single())
        Shots.tap(a, "Delete box"); assertEquals(0, a.edit.marks.size)
        repeat(3) { Shots.tap(a, "Undo") }
        assertEquals(first, mosaics(a).single())
        Shots.tap(a, "Undo"); assertTrue(a.edit.untouched)
        // Undone before the squares were worked out: they must not turn up afterwards.
        Shots.settle(10); val clean = Shots.of(a.view)
        Shots.drag(a.view, *l, *r); a.findViewById<android.view.View>(android.R.id.content).let { root -> Shots.find(root) { it.contentDescription == "Undo" }!!.performClick() }
        Shots.settle(10)
        assertTrue(a.view.settled && a.edit.untouched && clean.sameAs(Shots.of(a.view)))
    }

    @Test fun pictures() {
        val a = Shots.editor("Mosaic")
        Shots.screen(a, "mosaic_start")
        val p = at(a, 0.2f, 0.4f) + at(a, 0.35f, 0.45f) + at(a, 0.5f, 0.42f)
        val t = SystemClock.uptimeMillis()
        fun send(what: Int, i: Int) = MotionEvent.obtain(t, t, what, p[i * 2], p[i * 2 + 1], 0).let { a.view.dispatchTouchEvent(it); it.recycle() }
        send(MotionEvent.ACTION_DOWN, 0); send(MotionEvent.ACTION_MOVE, 1); send(MotionEvent.ACTION_MOVE, 2)
        val during = Shots.of(a.window.decorView, 1080, 2340).also { Shots.save(it, "mosaic_drag") }
        send(MotionEvent.ACTION_UP, 2)
        Shots.save(Shots.of(a.window.decorView, 1080, 2340), "mosaic_released")
        Shots.screen(a, "mosaic_brushed")
        // What was drawn under the finger is what the real thing looks like.
        val after = Shots.of(a.view); val y = IntArray(2).also(a.view::getLocationInWindow)[1]
        val x = at(a, 0.22f, 0.45f)
        val c1 = during.getPixel(x[0].toInt(), x[1].toInt() + y); val c2 = after.getPixel(x[0].toInt(), x[1].toInt())
        assertTrue(abs(Color.red(c1) - Color.red(c2)) <= 2 && abs(Color.blue(c1) - Color.blue(c2)) <= 2)
        assertNotEquals(0, a.edit.marks.size)
        val slide = Shots.find(a.window.decorView) { it is Slide }!!
        val s = { what: Int, x: Float -> MotionEvent.obtain(t, t, what, x, 100f, 0).let { slide.dispatchTouchEvent(it); it.recycle() } }
        s(MotionEvent.ACTION_DOWN, 200f); s(MotionEvent.ACTION_MOVE, 350f); Shots.screen(a, "mosaic_size"); s(MotionEvent.ACTION_UP, 350f)
        Shots.tap(a, "Box")
        Shots.drag(a.view, *at(a, 0.52f, 0.68f), *at(a, 0.7f, 0.7f), *at(a, 0.9f, 0.77f))
        Shots.screen(a, "mosaic_box")
        a.commit(a.edit.copy(shape = Shape(1, false, 8f, 0.1f, 0.1f, 0.9f, 0.9f)))
        Shots.screen(a, "mosaic_tilted")
        Shots.save(Render.photo(Shots.sample(), a.edit), "mosaic_file")
    }
}
