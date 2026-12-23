package space.vortexmc.sleeve

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.ColorSpace
import android.view.View
import android.widget.EditText
import androidx.test.core.app.ApplicationProvider
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog
import java.io.File
import kotlin.math.abs

@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w411dp-h891dp-420dpi")
class TonesTest {
    private val sliders: List<Pair<String, Look.(Float) -> Look>> = listOf(
        "brightness" to { copy(brightness = it) }, "contrast" to { copy(contrast = it) }, "highlights" to { copy(highlights = it) }, "shadows" to { copy(shadows = it) },
        "warmth" to { copy(warmth = it) }, "tint" to { copy(tint = it) }, "color" to { copy(color = it) }, "fade" to { copy(fade = it) }, "fix" to { copy(fix = it) },
    )
    private val looks = Filters.all.map { it.id to Look(it.id) } +
        sliders.flatMap { (n, set) -> listOf(-1f, -0.5f, 0.5f, 1f).filter { it > 0 || n != "fade" && n != "fix" }.map { "$n $it" to Look().set(it) } } +
        ("everything" to Look("noir", 0.6f, 1f, 1f, 1f, -1f, 1f, 1f, -1f, 1f, 0.5f)) + ("flat" to Look("matte", 1f, 0f, -1f, -1f, -1f, 1f, 0f, 0f, 0f, 1f))

    private fun light(c: Int) = luma(Color.red(c).toFloat(), Color.green(c).toFloat(), Color.blue(c).toFloat())

    @Test fun nothingToDoGivesTheSameBitmap() {
        val b = Shots.sample(300, 400)
        assertSame(b, Tones.apply(b, Look()))
        assertSame(b, Tones.apply(b, Look("noir", 0f)))
        assertSame(b, Tones.apply(b, Look("gone")))
        assertSame(b, Tones.apply(b, Look(vignette = 1f)))
        val close = Tones.apply(b, Look("noir", 0.0001f))
        for (y in 0 until 400 step 7) for (x in 0 until 300 step 7) assertEquals(b.getPixel(x, y), close.getPixel(x, y))
    }

    @Test fun graysNeverTurnAround() {
        val ramp = Bitmap.createBitmap(256, 4, Bitmap.Config.ARGB_8888).apply { for (x in 0..255) for (y in 0..3) setPixel(x, y, Color.rgb(x, x, x)) }
        for ((name, l) in looks) {
            val out = Tones.apply(ramp, l)
            var last = -1f
            for (x in 0..255) { val v = light(out.getPixel(x, 1)); assertTrue("$name turns around at $x: $last then $v", v >= last - 1.01f); last = maxOf(last, v) }
            assertTrue("$name leaves only gray", light(out.getPixel(240, 1)) - light(out.getPixel(15, 1)) > 50)
        }
    }

    @Test fun blackAndWhiteStaysSo() {
        val gray = Tones.apply(Shots.sample(600, 800), Look(color = -1f))
        val fixed = Tones.apply(gray, Look(fix = 1f, color = 1f))
        for (y in 0 until 800 step 9) for (x in 0 until 600 step 9) fixed.getPixel(x, y).let { assertTrue(abs(Color.red(it) - Color.green(it)) <= 1 && abs(Color.blue(it) - Color.green(it)) <= 1) }
    }

    @Test fun previewMatchesTheFullPhoto() {
        val full = Shots.sample(3000, 4000)
        val small = Bitmap.createScaledBitmap(Bitmap.createScaledBitmap(full, 1500, 2000, true), 750, 1000, true)
        for (l in listOf(Look("teal", 0.8f, 0f, 0.3f, 0.4f, -0.5f, 0.5f, 0.2f, 0.1f, 0.4f), Look(fix = 1f), Look(sharpness = 1f))) {
            val a = Tones.apply(full, l); val b = Tones.apply(small, l)
            val shrunk = Bitmap.createScaledBitmap(Bitmap.createScaledBitmap(a, 1500, 2000, true), 750, 1000, true)
            var sum = 0f; var n = 0
            for (y in 3 until 1000 step 5) for (x in 3 until 750 step 5) { sum += abs(light(shrunk.getPixel(x, y)) - light(b.getPixel(x, y))); n++ }
            assertTrue("$l differs by ${sum / n}", sum / n < 0.6f)
        }
    }

    @Test fun keepsWideColorsAndTransparency() {
        val p3 = ColorSpace.get(ColorSpace.Named.DISPLAY_P3)
        val b = Bitmap.createBitmap(40, 200, Bitmap.Config.ARGB_8888, true, p3)
        b.eraseColor(Color.pack(1f, 0f, 0f, 1f, p3))
        val out = Tones.apply(b, Look(shadows = 0.001f))
        assertEquals(p3, out.colorSpace)
        // The strongest red of the wide space is still there, not squeezed into sRGB.
        out.getColor(20, 150).let { assertTrue("$it", it.red() > 0.99f && it.green() < 0.01f) }
        assertEquals(p3, Render.photo(b, Edit(look = Look("noir"))).colorSpace)

        val clear = Bitmap.createBitmap(10, 10, Bitmap.Config.ARGB_8888).apply { eraseColor(0x80FF8040.toInt()); setPixel(1, 1, 0) }
        Tones.apply(clear, Look("vivid", sharpness = 1f)).let { assertEquals(0x80, Color.alpha(it.getPixel(5, 5))); assertEquals(0, it.getPixel(1, 1)) }

        val hdr = Bitmap.createBitmap(10, 10, Bitmap.Config.RGBA_F16, true, ColorSpace.get(ColorSpace.Named.LINEAR_EXTENDED_SRGB)).apply { eraseColor(Color.rgb(200, 120, 60)) }
        Tones.apply(hdr, Look(color = 0.001f)).let { assertEquals(Bitmap.Config.ARGB_8888, it.config); assertTrue(abs(Color.red(it.getPixel(5, 5)) - 200) <= 2) }
    }

    @Test fun ownFiltersSurviveAReload() {
        val c = ApplicationProvider.getApplicationContext<android.app.Application>()
        fun reload() { Thread.sleep(150); Filters::class.java.getDeclaredField("file").apply { isAccessible = true }.set(Filters, null); Filters.load(c) }
        val file = File(c.filesDir, "filters.json")
        file.delete(); reload()
        val look = Look("film", 0.7f, 0.6f, 0.1f, sharpness = 0.3f)
        val a = Filters.add("Beach", look); val b = Filters.add("beach", look)
        assertEquals("beach 2", b.name)
        Filters.rename(b.id, "Night"); reload()
        assertEquals(listOf("Beach", "Night"), Filters.own.map { it.name }); assertEquals(look, Filters.own[0].look)
        Filters.delete(a.id); reload()
        assertEquals(listOf("Night"), Filters.own.map { it.name })
        file.writeText("""[{"id":"1","name":"Good","look":{"filter":"noir"}},{"id":"2"},7,{"name":"No id","look":{}}]"""); reload()
        assertEquals(listOf("Good"), Filters.own.map { it.name })
        file.writeText("[{\"id\":\"1\",\"na"); reload()
        assertTrue(Filters.own.isEmpty())
        file.delete()
    }

    @Test fun lookKeepsItsSavedForm() {
        val old = JSONObject("""{"filter":"noir","strength":0.5}""")
        assertEquals(Look("noir", 0.5f), Look.of(old))
        val l = Look("film", 0.5f, own = "x", amount = 0.4f)
        assertEquals(l, Look.of(JSONObject(l.json().toString())))
    }

    @Test fun lightTab() {
        val a = Shots.editor("Light")
        Shots.tap(a, "Fix"); assertEquals(0.6f, a.edit.look.fix)
        Shots.tap(a, "Contrast")
        val s = Shots.find(a.window.decorView) { it is Slide }!!
        Shots.drag(s, 540f, 100f, 640f, 100f, 740f, 100f)
        assertTrue(a.edit.look.contrast > 0.3f)
        Shots.screen(a, "light")
        Shots.tap(a, "Undo")
        assertEquals(0f, (s as Slide).value)
        Shots.tap(a, "Fix"); assertEquals("The first tap only shows the strength", 0.6f, a.edit.look.fix)
        Shots.tap(a, "Fix"); assertEquals(0f, a.edit.look.fix)
    }

    @Test fun filtersTab() {
        val a = Shots.editor("Filters")
        for (f in Filters.own) Filters.delete(f.id)
        Shots.tap(a, "Film"); assertEquals("film", a.edit.look.filter)
        val slide = Shots.find(a.window.decorView) { it is Slide } as Slide
        Shots.drag(slide, 600f, 100f, 500f, 100f, 400f, 100f)
        assertTrue(a.edit.look.strength in 0.3f..0.9f)
        a.commit(a.edit.copy(look = a.edit.look.copy(brightness = 0.3f)))
        val before = a.edit.look
        Shots.tap(a, "Save filter")
        (ShadowDialog.getLatestDialog() as android.app.AlertDialog).let { d ->
            (Shots.find(d.window!!.decorView) { it is EditText } as EditText).setText("Beach")
            d.getButton(android.app.AlertDialog.BUTTON_POSITIVE).performClick(); Shots.settle(2)
        }
        val own = Filters.own.single()
        assertEquals(before, own.look)
        Shots.find(a.window.decorView) { it.contentDescription == "Beach" }!!.performLongClick(); Shots.settle(2)
        assertTrue(ShadowDialog.getLatestDialog().isShowing && ShadowDialog.getLatestDialog() !is android.app.AlertDialog)
        ShadowDialog.getLatestDialog().dismiss()
        Shots.tap(a, "Vivid"); assertEquals("Leaving a saved filter takes its sliders along", Look("vivid"), a.edit.look)
        Shots.tap(a, "Beach")
        assertEquals(own.look.copy(own = own.id), a.edit.look)
        Shots.of(a.window.decorView, 1080, 2340)
        Shots.screen(a, "filters")
        slide.value = 0.5f; Shots.drag(slide, 500f, 100f, 450f, 100f, 400f, 100f)
        assertTrue(a.edit.look.brightness < 0.15f)
        Shots.tap(a, "Noir"); assertEquals(Look("noir"), a.edit.look)
        Shots.tap(a, "None"); assertEquals(Look(), a.edit.look)
        assertEquals(View.INVISIBLE, slide.visibility)
        Filters.delete(own.id)
    }
}
