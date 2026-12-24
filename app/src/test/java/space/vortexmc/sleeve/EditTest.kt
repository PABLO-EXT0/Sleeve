package space.vortexmc.sleeve

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w411dp-h891dp-420dpi")
class EditTest {
    private val full = Edit(
        Shape(1, true, 3.5f, 0.1f, 0.2f, 0.9f, 0.8f, 1f), Look("noir", 0.5f, 0.4f, 0.1f, -0.2f, 0.3f, -0.4f, 0.5f, -0.6f, 0.7f, 0.8f, 0.9f, 1f),
        listOf(
            Mark.Stroke(Mark.Pen.PEN, listOf(0.1f, 0.2f, 0.3f, 0.4f), -65536, 0.02f),
            Mark.Figure(Mark.Kind.ARROW, 0.1f, 0.1f, 0.5f, 0.5f, -1, 0.01f, 12f),
            Mark.Words("Hello \"you\"\n2", 0.5f, 0.5f, 0.1f, -10f, -1, 0x7F000000, 1),
            Mark.Mosaic(listOf(0.2f, 0.2f, 0.4f, 0.4f), 0f, 0.05f),
        ),
        Frame(Frame.Style.POLAROID, -1, 0.5f, "Summer"),
    )

    @Test fun recipeSurvivesSaving() = assertEquals(full, Edit.of(org.json.JSONObject(full.json().toString())))

    @Test fun shapeMapsCornersToTheRightPlace() {
        val b = Shots.sample(400, 300)
        val out = Render.photo(b, Edit(Shape(turns = 1)))
        assertEquals(300, out.width); assertEquals(400, out.height)
        // A quarter turn clockwise puts the top left of the photo at the top right.
        assertEquals(b.getPixel(2, 2), out.getPixel(297, 2))
        val flipped = Render.photo(b, Edit(Shape(mirrored = true)))
        assertEquals(b.getPixel(2, 2), flipped.getPixel(397, 2))
    }

    @Test fun undoAndRedo() {
        val a = Shots.editor()
        a.commit(a.edit.copy(shape = Shape(turns = 1)))
        Shots.screen(a, "editor")
        Shots.tap(a, "Undo"); assertTrue(a.edit.untouched)
        Shots.tap(a, "Redo"); assertEquals(1, a.edit.shape.turns)
    }
}
