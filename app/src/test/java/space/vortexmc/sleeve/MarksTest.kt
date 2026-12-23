package space.vortexmc.sleeve

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Matrix
import android.view.MotionEvent
import android.view.View
import android.widget.EditText
import android.widget.TextView
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog
import kotlin.math.abs

@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w411dp-h891dp-420dpi")
class MarksTest {
    private val red = 0xFFE5342B.toInt()
    private val drawings = listOf(
        Mark.Stroke(Mark.Pen.PEN, listOf(0.1f, 0.1f, 0.2f, 0.3f, 0.35f, 0.12f, 0.5f, 0.3f), red, 0.02f),
        Mark.Stroke(Mark.Pen.HIGHLIGHTER, listOf(0.1f, 0.4f, 0.6f, 0.4f, 0.6f, 0.41f, 0.1f, 0.42f), Color.YELLOW, 0.05f),
        Mark.Figure(Mark.Kind.ARROW, 0.1f, 0.9f, 0.5f, 0.6f, Color.BLUE, 0.02f),
        Mark.Figure(Mark.Kind.OVAL, 0.4f, 0.6f, 0.7f, 0.9f, Color.WHITE, 0.01f, 20f),
        Mark.Stroke(Mark.Pen.PEN, listOf(0.6f, 0.15f), Color.GREEN, 0.05f),
    )

    private fun flat(w: Int, h: Int, color: Int = 0xFF3A7BD5.toInt()) = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).apply { eraseColor(color) }
    private fun pixels(b: Bitmap) = IntArray(b.width * b.height).also { b.getPixels(it, 0, b.width, 0, 0, b.width, b.height) }
    /** The average difference between two pictures, 0 to 255. */
    private fun apart(a: Bitmap, b: Bitmap): Double {
        assertEquals(a.width, b.width); assertEquals(a.height, b.height)
        val x = pixels(a); val y = pixels(b)
        return x.indices.sumOf { i -> (abs(Color.red(x[i]) - Color.red(y[i])) + abs(Color.green(x[i]) - Color.green(y[i])) + abs(Color.blue(x[i]) - Color.blue(y[i]))) / 3.0 } / x.size
    }

    private fun send(v: View, action: Int, vararg at: Float) {
        val n = at.size / 2
        val p = Array(n) { MotionEvent.PointerProperties().apply { id = it; toolType = MotionEvent.TOOL_TYPE_FINGER } }
        val q = Array(n) { MotionEvent.PointerCoords().apply { x = at[it * 2]; y = at[it * 2 + 1]; pressure = 1f; size = 1f } }
        MotionEvent.obtain(0, 0, action, n, p, q, 0, 0, 1f, 1f, 0, 0, 0, 0).let { v.dispatchTouchEvent(it); it.recycle() }
    }
    private val second = 1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT
    private fun fingers(v: View, from: FloatArray, to: FloatArray) {
        send(v, MotionEvent.ACTION_DOWN, from[0], from[1])
        send(v, MotionEvent.ACTION_POINTER_DOWN or second, *from)
        for (i in 1..8) send(v, MotionEvent.ACTION_MOVE, *FloatArray(4) { from[it] + (to[it] - from[it]) * i / 8 })
        send(v, MotionEvent.ACTION_POINTER_UP or second, *to)
        send(v, MotionEvent.ACTION_UP, to[0], to[1])
    }

    private fun undo(a: EditorActivity) = Shots.tap(a, "Undo")
    private fun look(a: EditorActivity) { Shots.settle(4); Shots.of(a.window.decorView, 1080, 2340) }
    private fun words(a: EditorActivity) = a.edit.marks.filterIsInstance<Mark.Words>()
    private fun write(a: EditorActivity, text: String, button: String = "Add text", end: String = "Done") {
        if (button.isNotEmpty()) Shots.tap(a, button)
        val d = ShadowDialog.getLatestDialog().window!!.decorView
        (Shots.find(d) { it is EditText } as EditText).setText(text)
        Shots.find(d) { (it as? TextView)?.text?.toString() == end }!!.performClick()
        look(a)
    }
    /** Where the middle of a text is on screen. */
    private fun place(a: EditorActivity, w: Mark.Words) = floatArrayOf(w.x, w.y).also { p ->
        val long = a.view.photo!!.let { maxOf(it.width, it.height) }
        p[0] *= long.toFloat(); p[1] *= long.toFloat(); a.view.toView.mapPoints(p)
    }
    private fun touch(a: EditorActivity, x: Float, y: Float) { Shots.drag(a.view, x, y); look(a) }

    @Test fun smallAndLargeLookTheSame() {
        val e = Edit(Shape(tilt = 4f, left = 0.05f, right = 0.95f), marks = drawings + Mark.Stroke(Mark.Pen.ERASER, listOf(0.2f, 0.05f, 0.4f, 0.5f), 0, 0.04f) +
            Mark.Words("Summer at the lake with everyone \uD83C\uDF1E مرحبا", 0.4f, 0.5f, 0.07f, -12f, Color.WHITE, Color.BLACK, 1, wrap = 6f))
        val small = Render.photo(flat(600, 800), e); val large = Render.photo(flat(2400, 3200), e)
        Shots.save(large, "marks_large")
        assertTrue("differs by ${apart(small, Bitmap.createScaledBitmap(large, small.width, small.height, true))}",
            apart(small, Bitmap.createScaledBitmap(large, small.width, small.height, true)) < 1.0)
    }

    @Test fun eraserRubsOutDrawingsButNotThePhoto() {
        val photo = Shots.sample(600, 800)
        val rub = Mark.Stroke(Mark.Pen.ERASER, listOf(0f, 0f, 0.75f, 1f, 0f, 1f, 0.75f, 0f), 0, 3f)
        assertEquals(0.0, apart(photo, Render.photo(photo, Edit(marks = drawings + rub))), 0.01)
        assertTrue(apart(photo, Render.photo(photo, Edit(marks = listOf(rub) + drawings))) > 5)
    }

    @Test fun highlighterIsFlat() {
        val out = Render.photo(flat(600, 800), Edit(marks = listOf(Mark.Stroke(Mark.Pen.HIGHLIGHTER, listOf(0.1f, 0.4f, 0.6f, 0.4f, 0.1f, 0.4f, 0.6f, 0.4f), Color.YELLOW, 0.05f))))
        assertEquals(2, pixels(out).toList().groupingBy { it }.eachCount().count { it.value > 600 })
    }

    @Test fun textIsReadableOnAMirroredPhoto() {
        val w = Mark.Words("Left to right", 0.375f, 0.5f, 0.08f, 0f, Color.WHITE, Color.BLACK, 1)
        val plain = Render.photo(flat(600, 800), Edit(marks = listOf(w)))
        assertTrue(apart(plain, Render.photo(flat(600, 800), Edit(Shape(mirrored = true), marks = listOf(w)))) < 0.5)
        val turned = w.copy(angle = Shape(1, true).level)
        val side = w.copy(x = 0.5f, y = 0.375f)
        assertTrue(apart(Render.photo(flat(800, 600), Edit(marks = listOf(side))), Render.photo(flat(600, 800), Edit(Shape(1, true), marks = listOf(turned)))) < 0.5)
    }

    @Test fun aBoxIsStraightOnATurnedPhoto() {
        for (shape in listOf(Shape(1, false, 7f, 0.1f, 0.1f, 0.9f, 0.9f), Shape(0, true, -9f, 0.1f, 0.1f, 0.9f, 0.9f), Shape(3, true, 5f, 0.1f, 0.1f, 0.9f, 0.9f))) {
            val a = Shots.editor("Draw", flat(1200, 1600)); a.commit(Edit(shape)); look(a)
            Shots.tap(a, "Box")
            val r = a.view.picture; val x1 = r.left + 100; val y1 = r.top + 150; val x2 = r.right - 200; val y2 = r.bottom - 250
            Shots.drag(a.view, x1, y1, r.centerX(), r.centerY(), x2, y2)
            look(a)
            val shot = Shots.of(a.view)
            fun red(x: Float, y: Float) = shot.getPixel(x.toInt(), y.toInt()).let { Color.red(it) > 180 && Color.blue(it) < 90 }
            for (i in 0..10) {
                val x = x1 + (x2 - x1) * i / 10; val y = y1 + (y2 - y1) * i / 10
                assertTrue("$shape $i", red(x, y1) && red(x, y2) && red(x1, y) && red(x2, y))
            }
            a.finish()
        }
    }

    @Test fun drawingMakesOneStepPerLine() {
        val a = Shots.editor("Draw"); Shots.tap(a, "Pen"); look(a)
        val r = a.view.picture; val x = r.centerX(); val y = r.centerY()
        Shots.drag(a.view, *FloatArray(500) { if (it % 2 == 0) r.left + 60 + it * 1.2f else y + 150 * Math.sin(it / 50.0).toFloat() })
        val line = a.edit.marks.single() as Mark.Stroke
        assertTrue("${line.points.size}", line.points.size in 60..350)
        assertEquals(6 * a.density / a.view.unit, line.width, 0.0001f)
        for (b in listOf("Line", "Arrow", "Box", "Oval")) { Shots.tap(a, b); touch(a, x, y); assertEquals(b, 1, a.edit.marks.size) }
        // A second finger throws the line away.
        Shots.tap(a, "Pen")
        fingers(a.view, floatArrayOf(x, y, x + 200, y), floatArrayOf(x - 100, y, x + 300, y)); look(a)
        assertEquals(1, a.edit.marks.size)
        // Zoomed in, the same brush is finer on the photo, and the line is still under the finger.
        Shots.drag(a.view, x, y, x + 100, y)
        val fine = a.edit.marks.last() as Mark.Stroke
        assertEquals(line.width / 2, fine.width, 0.0005f)
        val p = floatArrayOf(fine.points[0] * 1600, fine.points[1] * 1600).also { a.view.toView.mapPoints(it) }
        assertEquals(x, p[0], 1f); assertEquals(y, p[1], 1f)
        // Rubbing where nothing is drawn is no step.
        Shots.tap(a, "Eraser"); Shots.drag(a.view, x, y + 400, x + 100, y + 400); assertEquals(2, a.edit.marks.size)
        Shots.drag(a.view, x, y - 50, x, y + 50); assertEquals(3, a.edit.marks.size)
        undo(a); undo(a); assertEquals(listOf<Mark>(line), a.edit.marks)
        undo(a); assertTrue(a.edit.untouched)
    }

    @Test fun textFollowsTheFingerOnACroppedAndTurnedPhoto() {
        val a = Shots.editor("Text"); a.commit(Edit(Shape(1, true, 6f, 0.1f, 0.2f, 0.8f, 0.9f))); look(a)
        write(a, "Hello")
        val first = words(a).single(); val p = place(a, first)
        assertEquals(a.view.picture.centerX(), p[0], 1f); assertEquals(a.view.picture.centerY(), p[1], 1f)
        val before = a.edit
        Shots.drag(a.view, p[0], p[1], p[0] + 60, p[1] + 60, p[0] + 170, p[1] + 90); look(a)
        val q = place(a, words(a).single())
        assertEquals(p[0] + 170, q[0], 1f); assertEquals(p[1] + 90, q[1], 1f)
        // Never out of the picture.
        Shots.drag(a.view, q[0], q[1], q[0] + 400, q[1] + 60, q[0] + 5000, q[1] + 60); look(a)
        assertEquals(a.view.picture.right, place(a, words(a).single())[0], 1f)
        undo(a); undo(a); assertEquals(before, a.edit)
        // Two fingers turn and resize it, and don't zoom.
        val unit = a.view.unit
        fingers(a.view, floatArrayOf(p[0] - 150, p[1] + 200, p[0] + 150, p[1] + 200), floatArrayOf(p[0], p[1] - 100, p[0], p[1] + 500)); look(a)
        val big = words(a).single()
        assertEquals(unit, a.view.unit, 0.01f); assertEquals(first.size * 2, big.size, 0.001f)
        val s = a.edit.shape; assertEquals(90f, s.level - big.angle, 0.01f)
        undo(a); assertEquals(before, a.edit)
    }

    @Test fun selectingEditingAndDeleting() {
        val a = Shots.editor("Text"); look(a)
        write(a, "  "); write(a, "Nothing", end = "Cancel"); assertTrue(a.edit.untouched)
        write(a, "One"); val p = place(a, words(a).single())
        assertTrue(a.tool!!.wantsTwoFingers)
        Shots.drag(a.view, p[0], p[1]); write(a, "Two", ""); assertEquals("Two", words(a).single().text)
        Shots.tap(a, "Serif"); Shots.tap(a, "Outline")
        assertEquals(2, words(a).single().font); assertTrue(words(a).single().outline)
        undo(a); undo(a); undo(a); assertTrue(a.tool!!.wantsTwoFingers)
        undo(a); assertTrue(!a.tool!!.wantsTwoFingers); Shots.tap(a, "Redo")
        // A tiny, turned text can still be hit a little beside it, and an empty place lets go of it.
        a.commit(a.edit.copy(marks = listOf(words(a).single().copy(size = 0.012f, angle = 40f)))); look(a)
        touch(a, p[0] + 15 * a.density, p[1] + 10 * a.density); assertTrue(a.tool!!.wantsTwoFingers)
        touch(a, p[0], p[1] + 300); assertTrue(!a.tool!!.wantsTwoFingers)
        touch(a, p[0], p[1])
        // The delete handle sits at the top left of the outline.
        val m = Matrix().apply { setRotate(40f) }; val h = floatArrayOf(-34 * a.density, -24 * a.density).also { m.mapPoints(it) }
        touch(a, p[0] + h[0], p[1] + h[1]); assertTrue(words(a).isEmpty())
        undo(a); assertEquals(1, words(a).size)
        touch(a, p[0], p[1]); Shots.tap(a, "Draw"); Shots.tap(a, "Text"); assertTrue(!a.tool!!.wantsTwoFingers)
    }

    @Test fun screens() {
        val a = Shots.editor("Draw"); Shots.tap(a, "Pen"); look(a)
        val r = a.view.picture
        fun x(f: Float) = r.left + r.width() * f
        fun y(f: Float) = r.top + r.height() * f
        Shots.drag(a.view, *FloatArray(160) { if (it % 2 == 0) x(0.08f + it * 0.0027f) else y(0.12f) + 70 * Math.sin(it / 9.0).toFloat() })
        Shots.tap(a, "Arrow"); Shots.drag(a.view, x(0.9f), y(0.2f), x(0.7f), y(0.3f), x(0.45f), y(0.4f))
        Shots.tap(a, "Box"); Shots.drag(a.view, x(0.5f), y(0.68f), x(0.6f), y(0.7f), x(0.95f), y(0.78f))
        Shots.tap(a, "Oval"); Shots.drag(a.view, x(0.15f), y(0.3f), x(0.4f), y(0.5f), x(0.55f), y(0.6f))
        Shots.tap(a, "Line"); Shots.drag(a.view, x(0.1f), y(0.9f), x(0.4f), y(0.9f), x(0.9f), y(0.88f))
        Shots.tap(a, "Highlighter"); Shots.drag(a.view, x(0.55f), y(0.73f), x(0.7f), y(0.735f), x(0.9f), y(0.73f))
        Shots.screen(a, "draw")
        Shots.tap(a, "Eraser"); Shots.drag(a.view, x(0.3f), y(0.05f), x(0.3f), y(0.1f), x(0.3f), y(0.3f))
        send(a.view, MotionEvent.ACTION_DOWN, x(0.6f), y(0.6f)); send(a.view, MotionEvent.ACTION_MOVE, x(0.7f), y(0.9f))
        Shots.screen(a, "draw_eraser"); send(a.view, MotionEvent.ACTION_UP, x(0.7f), y(0.9f))
        Shots.tap(a, "Text"); Shots.screen(a, "text_empty")
        write(a, "Summer at the lake"); Shots.screen(a, "text_selected")
        Shots.drag(a.view, x(0.5f), y(0.5f), x(0.5f), y(0.3f), x(0.5f), y(0.15f)); look(a)
        Shots.tap(a, "Outline"); Shots.tap(a, "Bold"); Shots.tap(a, "Color #FFC93A")
        write(a, "مرحبا بالعالم \uD83C\uDF1E")
        Shots.screen(a, "text_arabic")
        a.commit(a.edit.copy(shape = Shape(0, true, 8f, 0.1f, 0.1f, 0.9f, 0.9f))); look(a)
        Shots.tap(a, "Filled")
        val p = place(a, words(a).last())
        send(a.view, MotionEvent.ACTION_DOWN, p[0], p[1]); send(a.view, MotionEvent.ACTION_MOVE, p[0] + 60, p[1] + 60); send(a.view, MotionEvent.ACTION_MOVE, p[0], p[1] + 260)
        Shots.screen(a, "text_mirrored"); send(a.view, MotionEvent.ACTION_UP, p[0], p[1] + 260)
        val b = Shots.editor("Text", Shots.sample(1600, 700)); look(b); Shots.tap(b, "Script")
        write(b, "A very long story about one afternoon that never seemed to end, with boats and ice cream and Aunt Rosalind. ".repeat(3) + "Donaudampfschifffahrtsgesellschaftskapitänsmütze".repeat(3))
        Shots.screen(b, "text_long")
        Shots.tap(b, "Add text"); Shots.settle()
        ShadowDialog.getLatestDialog().window!!.decorView.let { Shots.save(Shots.of(it, 1080, 2340), "text_field") }
    }
}
