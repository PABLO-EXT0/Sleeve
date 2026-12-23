package space.vortexmc.sleeve

import android.graphics.Bitmap
import android.graphics.Color
import android.os.Looper
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.Duration
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin
import kotlin.random.Random

@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w411dp-h891dp-420dpi")
class CropTest {
    private val sizes = listOf(1200 to 1600, 1600 to 1067, 1600 to 1600, 1600 to 40, 30 to 1600, 40 to 30, 7 to 5)

    /** Any order of drags, presets, turns, mirrors and tilts, on photos of any shape. */
    @Test fun cropNeverLeavesThePhoto() {
        val rnd = Random(4)
        repeat(700) { round ->
            val (w, h) = sizes[round % sizes.size]
            val m = CropMath(w, h, maxOf(w, h) * 2)
            var s = Shape()
            var chosen = m.box(s); var ratio = 0f
            val trail = StringBuilder()
            fun near() = (rnd.nextDouble() - 0.5) * if (rnd.nextBoolean()) 0.1 else 3.0
            repeat(25) {
                when (val op = rnd.nextInt(7)) {
                    0 -> { ratio = CropTool.PRESETS.random(rnd).second; s = m.place(s, chosen, ratio) }
                    1 -> { s = m.place(s.copy(tilt = rnd.nextInt(-450, 451) / 10f), chosen, ratio) }
                    2 -> { s = CropMath.turn(s); chosen = chosen.turned(); ratio = CropMath.turn(ratio) }
                    3 -> { s = CropMath.mirror(s); chosen = chosen.mirrored() }
                    else -> {
                        val b = m.box(s)
                        val grab = if (s.ratio == 0f) listOf(1, 2, 4, 8, 5, 6, 9, 10).random(rnd) else listOf(5, 6, 9, 10).random(rnd)
                        val next = when (op) { 4 -> m.move(s, b, near(), near()); 5 -> m.zoom(s, b, rnd.nextDouble(0.2, 5.0), near(), near()); else -> m.drag(s, b, grab, near(), near()) }
                        s = m.with(s, next); chosen = m.level(s, m.box(s)); ratio = s.ratio
                    }
                }
                trail.append("\n").append(s)
                assertTrue("$w x $h$trail", m.inside(s))
                val x = s.outWidth(w, h) * 2.0; val y = s.outHeight(w, h) * 2.0
                assertTrue("$w x $h too small: $x x $y$trail", min(x, y) >= min(96.0, min(w, h) * 2 / 3.0) - 0.1)
                if (s.ratio != 0f) assertEquals("$w x $h$trail", 1.0, x / y / m.ratio(s), 0.002)
            }
        }
    }

    @Test fun turnsAndMirrorsComeBackToTheStart() {
        val s = Shape(1, false, 7.3f, 0.25f, 0.125f, 0.75f, 0.5f, 3 / 4f)
        assertEquals(4 / 3f, CropMath.turn(s).ratio)
        assertEquals(s, (1..4).fold(s) { x, _ -> CropMath.turn(x) })
        assertEquals(s, CropMath.mirror(CropMath.mirror(s)))
        assertEquals(Shape(), CropMath.mirror(CropMath.mirror(Shape())))
        assertEquals(Shape(mirrored = true), CropMath.mirror(Shape()))
    }

    @Test fun tiltTakenBackGivesTheBoxBack() {
        val m = CropMath(1200, 1600)
        val s = Shape(left = 0.05f, top = 0.1f, right = 0.6f, bottom = 0.9f)
        val chosen = m.level(s, m.box(s))
        val far = m.place(s.copy(tilt = 30f), chosen)
        assertTrue(far.outHeight(1200, 1600) < s.outHeight(1200, 1600))
        val back = m.place(far.copy(tilt = 0f), chosen)
        for ((x, y) in listOf(s.left to back.left, s.top to back.top, s.right to back.right, s.bottom to back.bottom)) assertEquals(x, y, 1e-5f)
        // A crop with room around it keeps its size and only turns.
        val small = Shape(left = 0.4f, top = 0.4f, right = 0.6f, bottom = 0.6f)
        val turned = m.place(small.copy(tilt = 20f), m.box(small))
        assertEquals(small.right - small.left, turned.right - turned.left, 1e-5f)
    }

    /** A corner slides along the tilted edge of the photo instead of getting stuck on it. */
    @Test fun cornerSlidesAlongATiltedEdge() {
        val m = CropMath(1200, 1600)
        val s = m.place(Shape(tilt = 15f), m.box(Shape()))
        val b = m.box(s)
        val slid = m.drag(s, b, CropMath.LEFT or CropMath.TOP, 0.2, -0.5)
        assertTrue(slid.b > b.b); assertTrue(slid.a < b.a); assertTrue(m.inside(m.with(s, slid)))
        assertEquals(b.x + b.a, slid.x + slid.a, 1e-9); assertEquals(b.y + b.b, slid.y + slid.b, 1e-9)
    }

    /** Red says how far right and green how far down a pixel was in the original. */
    private fun map(w: Int, h: Int) = Bitmap.createBitmap(IntArray(w * h) { Color.rgb(it % w * 255 / (w - 1), it / w * 255 / (h - 1), 128) }, w, h, Bitmap.Config.ARGB_8888)

    @Test fun savedPhotoIsTheChosenPart() {
        val w = 400; val h = 300; val src = map(w, h); val m = CropMath(w, h, 4000)
        val rnd = Random(9)
        repeat(60) {
            val turns = rnd.nextInt(4); val mirrored = rnd.nextBoolean()
            val s = m.place(Shape(turns, mirrored, rnd.nextInt(-45, 46).toFloat()), Box(rnd.nextDouble(-0.2, 0.2), rnd.nextDouble(-0.2, 0.2), rnd.nextDouble(0.1, 0.5), rnd.nextDouble(0.1, 0.5)))
            val out = Render.photo(src, Edit(s)); val b = m.box(s)
            assertEquals(b.a / b.b, out.width / out.height.toDouble(), 0.02)
            for ((fx, fy) in listOf(0.02 to 0.02, 0.98 to 0.02, 0.5 to 0.5, 0.02 to 0.98, 0.98 to 0.98)) {
                val px = (fx * out.width).toInt(); val py = (fy * out.height).toInt()
                // From the crop back to the photo by hand: take off the tilt, the mirror and the turns.
                var x = b.x + ((px + 0.5) / out.width * 2 - 1) * b.a; var y = b.y + ((py + 0.5) / out.height * 2 - 1) * b.b
                val t = Math.toRadians(s.tilt.toDouble())
                val u = x * cos(t) + y * sin(t); y = y * cos(t) - x * sin(t); x = if (mirrored) -u else u
                repeat(turns) { val o = x; x = y; y = -o }
                val c = out.getPixel(px, py)
                assertEquals("$s", ((x * 400 + 200 - 0.5) * 255 / 399), Color.red(c).toDouble(), 3.0)
                assertEquals("$s", ((y * 400 + 150 - 0.5) * 255 / 299), Color.green(c).toDouble(), 3.0)
            }
            for (x in 0 until out.width) { assertEquals(255, Color.alpha(out.getPixel(x, 0))); assertEquals(255, Color.alpha(out.getPixel(x, out.height - 1))) }
            for (y in 0 until out.height) { assertEquals(255, Color.alpha(out.getPixel(0, y))); assertEquals(255, Color.alpha(out.getPixel(out.width - 1, y))) }
        }
    }

    private fun same(a: Bitmap, b: Bitmap, bx: (Int, Int) -> Int, by: (Int, Int) -> Int) {
        for (x in 5 until a.width - 5 step 7) for (y in 5 until a.height - 5 step 7) {
            val p = a.getPixel(x, y); val q = b.getPixel(bx(x, y).coerceIn(0, b.width - 1), by(x, y).coerceIn(0, b.height - 1))
            assertTrue("$x $y", abs(Color.red(p) - Color.red(q)) < 5 && abs(Color.green(p) - Color.green(q)) < 5)
        }
    }

    @Test fun turnAndMirrorKeepTheSamePicture() {
        val src = map(400, 300)
        for (mirrored in listOf(false, true)) for (turns in 0..3) {
            val s = Shape(turns, mirrored, 12f, 0.3f, 0.35f, 0.7f, 0.6f)
            val was = Render.photo(src, Edit(s))
            val flipped = Render.photo(src, Edit(CropMath.mirror(s)))
            assertEquals(was.width, flipped.width); assertEquals(was.height, flipped.height)
            same(was, flipped, { x, _ -> was.width - 1 - x }, { _, y -> y })
            // Clockwise: what was at the top left goes to the top right.
            val turned = Render.photo(src, Edit(CropMath.turn(s)))
            assertEquals(was.width, turned.height); assertEquals(was.height, turned.width)
            same(was, turned, { _, y -> was.height - 1 - y }, { x, _ -> x })
        }
    }

    // The screen

    /** Lets the glide and the double tap timeout pass. */
    private fun still() = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(500))

    private fun dial(a: EditorActivity) = Shots.find(a.window.decorView) { it.contentDescription == "Straighten" }!!
    private fun straighten(a: EditorActivity, degrees: Float) = dial(a).let { d ->
        // The slop is lost first, then half a degree at the soft stop.
        val x = d.width / 2f; val on = if (degrees > 0) -1 else 1
        Shots.drag(d, x, 50f, x + on * 40, 50f, x + on * 40 + on * (abs(degrees) + 0.5f) * d.dp(9), 50f)
        Shots.settle(2)
    }

    @Test fun screens() {
        val a = Shots.editor("Crop")
        Shots.screen(a, "crop-untouched")
        Shots.tap(a, "1:1"); still(); Shots.screen(a, "crop-square")
        assertEquals(900f, a.edit.shape.outWidth(900, 1200), 0.1f); assertEquals(900f, a.edit.shape.outHeight(900, 1200), 0.1f)
        Shots.tap(a, "Reset"); assertEquals(Shape(), a.edit.shape)
        straighten(a, 12f)
        assertEquals(12f, a.edit.shape.tilt, 0.11f)
        still(); Shots.screen(a, "crop-tilted")
        Shots.tap(a, "Undo"); assertEquals(Shape(), a.edit.shape)

        straighten(a, -6f)
        Shots.tap(a, "4:3"); Shots.tap(a, "Rotate"); Shots.tap(a, "Mirror")
        assertEquals(3 / 4f, a.edit.shape.ratio); assertEquals(1, a.edit.shape.turns); assertEquals(6f, a.edit.shape.tilt, 0.11f)
        still(); Shots.screen(a, "crop-all")
        Shots.save(Render.photo(a.view.photo!!, a.edit), "crop-all-saved")

        for ((name, photo) in listOf("landscape" to Shots.sample(1600, 1000), "panorama" to Shots.sample(1600, 200), "tiny" to Shots.sample(40, 30))) {
            val o = Shots.editor("Crop", photo); Shots.screen(o, "crop-$name")
            straighten(o, 5f); still(); Shots.screen(o, "crop-$name-tilted")
        }
    }

    @Test fun fingers() {
        val a = Shots.editor("Crop"); val v = a.view
        val whole = min((v.width - 2f * v.dp(24)) / 900, (v.height - 2f * v.dp(24)) / 1200)
        val l = v.width / 2 - 450 * whole; val t = v.height / 2 - 600 * whole
        // A tap changes nothing.
        Shots.drag(v, l, t, l + 3, t + 3); assertTrue(a.edit.untouched)
        // The top left corner a quarter in.
        val dx = 225 * whole; val dy = 300 * whole
        Shots.drag(v, l, t, l + 30, t + 40, l + 30 + dx, t + 40 + dy)
        assertEquals(0.25f, a.edit.shape.left, 0.01f); assertEquals(0.25f, a.edit.shape.top, 0.01f); assertEquals(1f, a.edit.shape.right)
        still()
        // It fills the space again, so the same corner is where it was. Now a finger inside pushes the picture right.
        Shots.screen(a, "crop-corner")
        val made = a.edit.shape
        Shots.drag(v, 450f, 600f, 510f, 600f, 610f, 600f)
        assertEquals(made.left - 100 / (whole / 0.75f) / 900, a.edit.shape.left, 0.01f); assertEquals(made.top, a.edit.shape.top, 1e-5f)
        still()
        // Two fingers: twice as far apart shows half as much.
        val size = a.edit.shape.right - a.edit.shape.left
        val now = SystemClock.uptimeMillis()
        fun two(action: Int, x0: Float, x1: Float, n: Int = 2) = MotionEvent.obtain(now, now + 50, action, n, Array(n) { i -> MotionEvent.PointerProperties().apply { id = i } },
            Array(n) { i -> MotionEvent.PointerCoords().apply { x = if (i == 0) x0 else x1; y = 600f; pressure = 1f; this.size = 1f } }, 0, 0, 1f, 1f, 0, 0, 0, 0).let { v.dispatchTouchEvent(it); it.recycle() }
        val second = MotionEvent.ACTION_POINTER_DOWN or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT)
        two(MotionEvent.ACTION_DOWN, 440f, 0f, 1); two(second, 440f, 640f); two(MotionEvent.ACTION_MOVE, 340f, 740f)
        Shots.screen(a, "crop-pinch")
        two(MotionEvent.ACTION_POINTER_UP or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT), 340f, 740f); two(MotionEvent.ACTION_UP, 340f, 0f, 1)
        assertEquals(size / 2, a.edit.shape.right - a.edit.shape.left, 0.001f)
        // One step for each: pinch, move, corner.
        repeat(3) { Shots.tap(a, "Undo") }
        assertTrue(a.edit.untouched)
        assertEquals(View.INVISIBLE, Shots.find(a.window.decorView) { it.contentDescription == "Reset" }!!.visibility)
    }

    /** A corner held against the end of the screen lets the box grow past it. */
    @Test fun cornerCanGrowPastTheScreen() {
        val a = Shots.editor("Crop"); val v = a.view
        a.commit(a.edit.copy(shape = Shape(left = 0.4f, top = 0.4f, right = 0.6f, bottom = 0.6f))); a.tool!!.sync()
        still()
        val x = v.dp(24).toFloat(); val y = v.height / 2 - (v.width / 2 - x) * 4 / 3
        val now = SystemClock.uptimeMillis()
        fun one(action: Int, x: Float, y: Float) = MotionEvent.obtain(now, now + 50, action, x, y, 0).let { v.dispatchTouchEvent(it); it.recycle() }
        one(MotionEvent.ACTION_DOWN, x + 60, y + 60); one(MotionEvent.ACTION_MOVE, x + 10, y + 10); one(MotionEvent.ACTION_MOVE, 2f, y - 40)
        Shots.screen(a, "crop-dragging")
        repeat(4) { still() }
        one(MotionEvent.ACTION_UP, 2f, y - 40)
        val s = a.edit.shape
        assertTrue("$s", s.left < 0.1f && s.top < 0.1f); assertEquals(0.6f, s.right, 1e-5f); assertEquals(0.6f, s.bottom, 1e-5f)
    }

    /** Coming back from another tab changes nothing, and a turn doesn't forget the box chosen before the tilt. */
    @Test fun otherTabsAndTurns() {
        val a = Shots.editor("Crop")
        Shots.tap(a, "3:4"); straighten(a, 10f); still()
        val before = a.edit
        Shots.tap(a, "Filters"); Shots.tap(a, "Crop"); assertEquals(before, a.edit)
        repeat(4) { Shots.tap(a, "Rotate") }; assertEquals(before.shape.turns, a.edit.shape.turns)
        Shots.tap(a, "Rotate")
        // Tilting back after a turn still finds the box chosen before it.
        still(); val d = dial(a); Shots.drag(d, 500f, 50f); shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(100)); Shots.drag(d, 500f, 50f)
        assertEquals(Shape(turns = 1, ratio = 4 / 3f), a.edit.shape)
        repeat(6) { Shots.tap(a, "Undo") }; assertEquals(before, a.edit)
        Shots.tap(a, "16:9"); Shots.tap(a, "Rotate"); still(); Shots.screen(a, "crop-tall")
        assertEquals(9 / 16f, a.edit.shape.ratio)
    }

    @Test fun smallMovesGiveSmallAngles() {
        val a = Shots.editor("Crop")
        straighten(a, 0.3f); assertEquals(0.3f, a.edit.shape.tilt, 0.11f)
        val d = dial(a)
        Shots.drag(d, 500f, 50f, 460f, 50f, 460f - d.dp(9) * 0.5f, 50f)
        assertEquals(0.8f, a.edit.shape.tilt, 0.21f)
        straighten(a, 20f)
        // Twice on the dial goes back to 0 and brings the whole photo back.
        still()
        Shots.drag(d, 500f, 50f); shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(100)); Shots.drag(d, 500f, 50f)
        assertEquals(Shape(), a.edit.shape)
    }
}
