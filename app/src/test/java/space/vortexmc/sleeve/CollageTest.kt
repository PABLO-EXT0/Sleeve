package space.vortexmc.sleeve

import android.app.Application
import android.content.Intent
import android.content.pm.ProviderInfo
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.RectF
import android.os.Bundle
import android.view.View
import androidx.test.core.app.ApplicationProvider
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowContentResolver
import java.io.File
import kotlin.math.abs

@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w411dp-h891dp-420dpi")
class CollageTest {
    private val app = ApplicationProvider.getApplicationContext<Application>()
    private lateinit var shelf: Shelf
    private lateinit var c: ActivityController<CollageActivity>
    private lateinit var a: CollageActivity
    private val table get() = Shots.find(a.window.decorView) { it is CollageActivity.Table } as CollageActivity.Table

    @Before fun setUp() {
        Shots.sample(10, 10)
        shelf = Shelf(File(app.cacheDir, "shelf").apply { deleteRecursively(); mkdirs() })
        shelf.attachInfo(app, ProviderInfo().apply { authority = "media" })
        ShadowContentResolver.registerProviderInternal("media", shelf)
        Actions.unsaid = null
    }
    @After fun tearDown() { if (::c.isInitialized) c.close(); Actions.unsaid = null }

    private fun plain(color: Int, w: Int = 600, h: Int = 800) = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).apply { eraseColor(color) }
    private fun start(photos: List<Media>, state: Bundle? = null, w: Int = 1080, h: Int = 2340) {
        Library::class.java.getDeclaredField("all").apply { isAccessible = true }.set(null, photos)
        c = Robolectric.buildActivity(CollageActivity::class.java, Intent().putExtra("ids", photos.map { it.id }.toLongArray()))
        a = (if (state == null) c.setup() else c.setup(state)).get()
        repeat(200) { if (!a.window.decorView.let { v -> Shots.find(v) { it.contentDescription == null && (it as? android.widget.TextView)?.text == "Save" }!!.isEnabled }) Shots.settle(1) }
        Shots.of(a.window.decorView, w, h)
    }
    /** Presses the middle of the place of a photo. */
    private fun press(photo: Int) = at(photo).let { Shots.drag(table, it[0], it[1], it[0], it[1]); Shots.settle(1); Shots.of(a.window.decorView, 1080, 2340) }
    private fun at(photo: Int) = table.places().first { it.photo == photo }.at.let { floatArrayOf(table.sheet.left + it.centerX(), table.sheet.top + it.centerY() + 60) }
    private fun near(what: String, want: Int, got: Int) = assertTrue("$what: ${Integer.toHexString(got)}", abs(Color.red(want) - Color.red(got)) + abs(Color.green(want) - Color.green(got)) + abs(Color.blue(want) - Color.blue(got)) < 24)

    @Test fun everyLayoutFillsThePicture() {
        for (n in 2..Collages.MOST) {
            val all = Collages.layouts(n)
            assertEquals("Twice the same", all.size, all.toSet().size)
            for (part in all) for ((w, h) in listOf(1080f to 1440f, 1001f to 563f)) {
                val whole = Collages.places(Collage(part, emptyList(), gap = 0f), w, h)
                assertEquals((0 until n).toList(), whole.map { it.photo }.sorted())
                assertEquals("No holes and nothing twice", w * h, whole.map { it.at.width() * it.at.height() }.sum(), 1f)
                assertTrue(whole.all { a -> whole.none { b -> a !== b && RectF.intersects(a.at, b.at) } })
                for (p in Collages.places(Collage(part, emptyList(), gap = 0.08f), w, h)) assertTrue("$n: too small", p.at.width() > 20 && p.at.height() > 20)
            }
        }
    }

    @Test fun photosAlwaysCoverTheirPlace() {
        val r = RectF(100f, 50f, 400f, 750f)
        for (turns in 0..3) for (mirror in listOf(false, true)) for (zoom in listOf(1f, 2.5f)) for ((x, y) in listOf(0f to 0f, 1f to 1f, 0.3f to 0.8f)) {
            val m = Collages.lay(640, 480, Shown(zoom, x, y, turns, mirror), r)
            val all = RectF(0f, 0f, 640f, 480f).also { m.mapRect(it) }
            assertTrue("$turns $mirror $zoom: $all", all.left <= r.left + 0.1 && all.top <= r.top + 0.1 && all.right >= r.right - 0.1 && all.bottom >= r.bottom - 0.1)
        }
        // The middle of what is seen stays in the middle, however it is turned, and four turns lead back.
        var s = Shown(2f, 0.2f, 0.7f, 0, true); val square = RectF(0f, 0f, 300f, 300f)
        fun middle(s: Shown) = FloatArray(2).also { p -> Collages.lay(500, 500, s, square).let { m -> val back = android.graphics.Matrix(); m.invert(back); back.mapPoints(p, floatArrayOf(150f, 150f)) } }
        val was = middle(s); val from = s
        repeat(4) { s = s.turned(); middle(s).let { assertEquals(was[0], it[0], 0.5f); assertEquals(was[1], it[1], 0.5f) } }
        assertEquals(from.copy(x = s.x, y = s.y), s)
        middle(from.mirrored()).let { assertEquals(was[0], it[0], 0.5f); assertEquals(was[1], it[1], 0.5f) }
    }

    @Test fun turnsToTheRightAlsoWhenMirrored() {
        val b = plain(Color.BLUE, 200, 200).apply { for (x in 0 until 100) for (y in 0 until 100) setPixel(x, y, Color.RED) } // Red at the top left.
        fun corner(s: Shown) = Bitmap.createBitmap(100, 100, Bitmap.Config.ARGB_8888).let { o ->
            Collages.draw(Canvas(o), 100f, 100f, Collage(Spot(0), listOf(s), 1f, 0f)) { _, _ -> b }
            listOf(o.getPixel(20, 20), o.getPixel(80, 20), o.getPixel(80, 80), o.getPixel(20, 80)).indexOfFirst { Color.red(it) > 200 }
        }
        assertEquals(listOf(0, 1, 2, 3), generateSequence(Shown()) { it.turned() }.take(4).map(::corner).toList())
        assertEquals(listOf(1, 2, 3, 0), generateSequence(Shown().mirrored()) { it.turned() }.take(4).map(::corner).toList())
    }

    @Test fun madeOnTheScreenAndSavedTheSame() {
        val colors = listOf(0xFFD04030.toInt(), 0xFF30A050.toInt(), 0xFF3050D0.toInt())
        val photos = colors.mapIndexed { i, k -> shelf.add(i + 1L, "IMG_$i.jpg", plain(k)) } + shelf.add(4, "IMG_4.jpg", Shots.sample(1200, 1600))
        start(photos); Shots.screen(a, "collage")
        assertEquals(Collages.layouts(4)[0], a.collage.part)

        // The line in the middle, a photo, and the choices.
        val s = table.sheet
        Shots.drag(table, s.centerX(), s.centerY(), s.centerX(), s.centerY() + 60, s.centerX(), s.centerY() + 200)
        assertTrue((a.collage.part as Cut).at in 0.55f..0.75f)
        press(3); assertEquals(3, a.chosen); Shots.screen(a, "collage-photo")
        at(3).let { Shots.drag(table, it[0], it[1], it[0] + 40, it[1] + 40, it[0] + 300, it[1] + 300) }
        assertTrue("Moved", a.collage.shown[3].let { it.x < 0.5f || it.y < 0.5f })
        Shots.tap(a, "Rotate"); Shots.tap(a, "Mirror")
        Shots.tap(a, "Swap"); press(0); assertEquals(0, a.chosen); assertEquals(1, a.collage.shown[0].turns); assertEquals(0, a.collage.shown[3].turns)
        Shots.screen(a, "collage-swapped")
        a.onBackPressedDispatcher.onBackPressed(); assertEquals(-1, a.chosen); assertFalse(a.isFinishing)
        Shots.tap(a, "Shape"); Shots.tap(a, "1:1"); Shots.screen(a, "collage-shape")
        Shots.tap(a, "Border"); Shots.tap(a, "Color #FFC93A"); Shots.screen(a, "collage-border")

        val seen = Shots.of(table)
        Shots.tap(a, "Save")
        repeat(300) { if (!a.isFinishing) Shots.settle(1) }
        assertTrue(a.isFinishing)
        val (id, row) = shelf.names.entries.single()
        assertEquals("Pictures/Collages/", row.getAsString("relative_path")); assertEquals(0, row.getAsInteger("is_pending"))
        val made = BitmapFactory.decodeFile(shelf.files[id]!!.path)
        assertEquals(made.width, made.height); assertTrue(made.width in 2000..4096)
        Shots.save(Bitmap.createScaledBitmap(made, 900, 900, true), "collage-made")
        for (p in table.places()) near("photo ${p.photo}", seen.getPixel((s.left + p.at.left + 12).toInt(), (s.top + p.at.top + 12).toInt()), made.getPixel(((p.at.left + 12) / s.width() * made.width).toInt(), ((p.at.top + 12) / s.height() * made.height).toInt()))
        near("border", 0xFFFFC93A.toInt(), made.getPixel(3, 3))
        assertTrue("Tells about it", Actions.unsaid != null)
        assertTrue("The photos are untouched", photos.all { shelf.files[it.id]!!.length() == it.size })
    }

    @Test fun comesBackAfterAndroidClosedIt() {
        val photos = (1L..3L).map { shelf.add(it, "IMG_$it.jpg", plain(Color.GRAY)) }
        start(photos)
        Shots.tap(a, "Layout 3"); Shots.tap(a, "Shape"); Shots.tap(a, "16:9")
        val was = a.collage; val state = Bundle()
        c.pause().stop().saveInstanceState(state).destroy()
        start(photos, state); assertEquals(was, a.collage)
    }

    @Test fun aPhotoThatCantBeReadStopsSavingAndSaysSo() {
        val photos = listOf(shelf.add(1, "IMG_1.jpg", plain(Color.GRAY)), shelf.add(2, "IMG_2.jpg", null).also { shelf.files[2]!!.writeText("no photo") })
        Library::class.java.getDeclaredField("all").apply { isAccessible = true }.set(null, photos)
        c = Robolectric.buildActivity(CollageActivity::class.java, Intent().putExtra("ids", longArrayOf(1, 2))); a = c.setup().get()
        Shots.settle(20)
        assertTrue(Shots.find(a.window.decorView) { (it as? android.widget.TextView)?.text?.contains("can't be opened") == true } != null)
        assertFalse(Shots.find(a.window.decorView) { (it as? android.widget.TextView)?.text == "Save" }!!.isEnabled)
        assertNull(Collages.make(app, Collage(Collages.layouts(2)[0], List(2) { Shown() }), photos.map { it.uri }, List(2) { 600 to 800 }) { true })
    }

    @Test @Config(qualifiers = "w891dp-h411dp-land-420dpi") fun onItsSideWithNine() {
        start((1L..9L).map { shelf.add(it, "IMG_$it.jpg", if (it % 2 == 0L) Shots.sample(400, 300) else Shots.sample(300, 400)) }, w = 2340, h = 1080)
        Shots.settle(8); Shots.save(Shots.of(a.window.decorView, 2340, 1080), "collage-side")
        assertEquals(9, table.places().size)
    }

    @Test fun onlyForTwoToNinePhotos() {
        val p = shelf.add(1, "IMG_1.jpg", plain(1)); val v = shelf.add(2, "Clip.mp4", null.also { shelf.files[2] = File(app.cacheDir, "x").apply { writeText("x") } })
        val act = Acts["collage"]!!
        assertFalse(act.on(listOf(p))); assertTrue(act.on(List(2) { p })); assertTrue(act.on(List(9) { p })); assertFalse(act.on(List(10) { p })); assertFalse(act.on(listOf(p, v)))
        assertNotEquals(0, act.icon)
    }
}
