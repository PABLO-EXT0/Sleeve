package space.vortexmc.sleeve

import android.app.Application
import android.content.Intent
import android.content.pm.ProviderInfo
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.os.Bundle
import android.view.View
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowContentResolver
import org.robolectric.shadows.ShadowDialog
import java.io.ByteArrayOutputStream
import java.io.File
import kotlin.random.Random

@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w411dp-h891dp-420dpi")
class JoinTest {
    private val app = ApplicationProvider.getApplicationContext<Application>()
    private lateinit var shelf: Shelf
    private lateinit var c: ActivityController<JoinActivity>
    private lateinit var a: JoinActivity

    @Before fun setUp() {
        Shots.sample(10, 10)
        shelf = Shelf(File(app.cacheDir, "shelf").apply { deleteRecursively(); mkdirs() })
        shelf.attachInfo(app, ProviderInfo().apply { authority = "media" })
        ShadowContentResolver.registerProviderInternal("media", shelf)
        Actions.unsaid = null
    }
    @After fun tearDown() { if (::c.isInitialized) c.close(); Actions.unsaid = null }

    private val W = 1080; private val H = 2000; private val HEAD = 230; private val FOOT = 170
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)

    /** A long chat, without the bars. */
    private val chat: Bitmap by lazy {
        Bitmap.createBitmap(W, 6000, Bitmap.Config.ARGB_8888).also { b ->
            val c = Canvas(b); c.drawColor(0xFFEFE9DF.toInt()); val r = Random(4); var y = 30f; var i = 0
            while (y < 5900) {
                val right = r.nextBoolean(); val w = 300f + r.nextInt(400); val x = if (right) W - w - 40 else 40f
                paint.color = if (right) 0xFFBFE3D0.toInt() else Color.WHITE; c.drawRoundRect(x, y, x + w, y + 100, 36f, 36f, paint)
                paint.color = 0xFF222222.toInt(); paint.textSize = 42f; c.drawText("Message ${i++} ${"abcdefghij".toList().shuffled(r).joinToString("").take(4 + r.nextInt(6))}", x + 34, y + 64, paint)
                y += 130
            }
        }
    }

    /** The phone's screen while the chat is scrolled to [at], with a clock, a title and a field at the bottom that stay where they are. */
    private fun screen(at: Int, clock: String, pattern: Boolean = false) = Bitmap.createBitmap(W, H, Bitmap.Config.ARGB_8888).also { b ->
        val c = Canvas(b)
        c.drawBitmap(chat, 0f, (HEAD - at).toFloat(), null)
        if (pattern) { paint.color = 0x0C000000; val r = Random(9); repeat(500) { c.drawCircle(r.nextInt(W).toFloat(), r.nextInt(H).toFloat(), 14f, paint) } }
        paint.color = 0xFF2F6F78.toInt(); c.drawRect(0f, 0f, W.toFloat(), HEAD.toFloat(), paint)
        paint.color = Color.WHITE; paint.textSize = 40f; c.drawText(clock, 60f, 60f, paint); paint.textSize = 54f; c.drawText("Weekend trip", 200f, 170f, paint)
        c.drawRect(0f, (H - FOOT).toFloat(), W.toFloat(), H.toFloat(), paint)
        paint.color = 0xFF999999.toInt(); c.drawText("Message", 60f, H - 60f, paint)
        paint.color = 0x66000000; c.drawRect(W - 12f, HEAD + at / 4f, W - 4f, HEAD + at / 4f + 200, paint) // A scroll bar.
    }
    private fun jpeg(b: Bitmap) = ByteArrayOutputStream().also { b.compress(Bitmap.CompressFormat.JPEG, 85, it) }.toByteArray().let { BitmapFactory.decodeByteArray(it, 0, it.size) }

    @Test fun findsHowFarItWasScrolled() {
        val first = Lines.of(screen(0, "9:41"))
        for (by in listOf(37, 700, 1130, 1400)) {
            val m = Join.meet(first, Lines.of(screen(by, "9:42")))!!
            assertEquals(by, m.shift); assertTrue("$m", m.at in HEAD until H - FOOT - by)
        }
        assertEquals("As JPEG", 911, Join.meet(Lines.of(jpeg(screen(100, "9:41"))), Lines.of(jpeg(screen(1011, "9:41"))))?.shift)
        assertEquals("With a pattern behind it", 640, Join.meet(Lines.of(screen(0, "9:41", true)), Lines.of(screen(640, "9:42", true)))?.shift)
    }

    @Test fun saysNothingWhenItDoesntKnow() {
        assertNull("Nothing in common", Join.meet(Lines.of(screen(0, "9:41")), Lines.of(screen(3000, "9:42"))))
        assertNull("Photos", Join.meet(Lines.of(Shelf.photo(1080, 1400, 1)), Lines.of(Shots.sample(1080, 1400).also { b -> Canvas(b).drawColor(0x55335577) })))
        val rows = Bitmap.createBitmap(W, H, Bitmap.Config.ARGB_8888).also { b -> val c = Canvas(b); c.drawColor(Color.WHITE); paint.color = Color.BLACK; for (y in 0 until H step 100) c.drawRect(50f, y + 20f, 500f, y + 70f, paint) }
        assertNull("The same line again and again fits everywhere", Join.meet(Lines.of(rows), Lines.of(rows)))
        val empty = Lines.of(Bitmap.createBitmap(W, H, Bitmap.Config.ARGB_8888)); assertNull(Join.meet(empty, empty))
    }

    @Test fun cutsNeverMeet() {
        // Three screenshots that show nearly the same.
        val met = listOf(Meeting(20, 0, 1900, 1500), Meeting(20, 0, 1900, 400))
        val t = Join.trims(listOf(2000, 2000, 2000), met)
        assertTrue(t.all { it.top >= 0 && it.bottom >= 0 && it.top + it.bottom < 2000 })
        assertEquals(1, 2000 - t[1].top - t[1].bottom)
    }

    private fun start(photos: List<Media>, state: Bundle? = null) {
        Library::class.java.getDeclaredField("all").apply { isAccessible = true }.set(null, photos)
        c = Robolectric.buildActivity(JoinActivity::class.java, Intent().putExtra("ids", photos.map { it.id }.toLongArray()))
        a = (if (state == null) c.setup() else c.setup(state)).get()
        ready(); lay()
    }
    private fun ready() { Shots.settle(2); repeat(400) { if (!Shots.find(a.window.decorView) { (it as? TextView)?.text == "Save" }!!.isEnabled) Shots.settle(1) } }
    private fun lay() { Shots.of(a.window.decorView, 1080, 2340); Shots.settle(1); Shots.of(a.window.decorView, 1080, 2340) }
    private fun says(t: String) = Shots.find(a.window.decorView) { it.isShown && (it as? TextView)?.text?.contains(t) == true } != null
    private fun grip(name: String) = Shots.find(a.window.decorView) { it.contentDescription == name }!!
    private fun three() = listOf(0, 1180, 2333).mapIndexed { i, at -> shelf.add(i + 1L, "Screenshot_$i.png", screen(at, "9:4$i"), Bitmap.CompressFormat.PNG) }

    @Test fun threeScreenshotsBecomeOneWithoutASeam() {
        val photos = three()
        start(photos); assertTrue(says("All joins fit")); Shots.screen(a, "join")
        assertEquals(listOf(1180, 1153), a.met.map { it?.shift })
        Shots.tap(a, "Save"); repeat(600) { if (!a.isFinishing) Shots.settle(1) }
        val (id, row) = shelf.names.entries.single()
        assertEquals("DCIM/Camera/", row.getAsString("relative_path")); assertEquals("image/png", row.getAsString("mime_type"))
        val made = BitmapFactory.decodeFile(shelf.files[id]!!.path)
        assertEquals(W, made.width); assertEquals(H + 2333, made.height)
        // Between the bars it is the chat, pixel for pixel, apart from the scroll bar.
        val x = IntArray(1000); val y = IntArray(1000)
        for (l in HEAD until made.height - FOOT) { made.getPixels(x, 0, 1000, 0, l, 1000, 1); chat.getPixels(y, 0, 1000, 0, l - HEAD, 1000, 1); assertTrue("line $l", x.contentEquals(y)) }
        Shots.save(Bitmap.createScaledBitmap(made, 540, made.height / 2, true), "join-made")
        assertNotNull(Actions.unsaid); assertTrue(photos.all { shelf.files[it.id]!!.length() == it.size })
    }

    @Test fun aJoinCanBeMovedAndClicksBack() {
        start(three())
        val was = a.trims
        val g = grip("Join 1, cut the screenshot above")
        Shots.drag(g, 20f, 20f, 20f, 100f, 20f, 220f); lay()
        assertTrue("Less is hidden", a.trims[0].bottom < was[0].bottom); assertTrue(says("One join may not fit")); Shots.screen(a, "join-off")
        val by = (was[0].bottom - a.trims[0].bottom)
        grip("Join 1, cut the screenshot below").let { v -> val k = 200f / by; Shots.drag(v, 20f, 200f, 20f, 200f - (by * k) - 6) }; lay()
        assertTrue("It hides the same more below, and clicks in", says("All joins fit"))
        assertEquals(by, a.trims[1].top - was[1].top)
        Shots.tap(a, "No cuts"); lay(); assertTrue(says("2 joins may not fit")); assertTrue(a.trims.all { it == Trim() })
        Shots.tap(a, "Find joins"); lay(); assertEquals(was, a.trims)
        // It comes back the way it was left.
        Shots.tap(a, "No cuts"); val state = Bundle(); c.pause().stop().saveInstanceState(state).destroy()
        start(Library.all, state); assertTrue(a.trims.all { it == Trim() })
    }

    @Test fun takesThemInAnyDirectionAndLetsTheOrderBeChanged() {
        val (one, two, three) = three()
        fun again(m: Media, taken: Long) = m.copy(taken = taken)
        start(listOf(again(three, 1), again(two, 2), again(one, 3)))
        assertTrue("Taken from the bottom up", says("All joins fit"))
        Shots.tap(a, "Order"); val d = ShadowDialog.getLatestDialog().window!!.decorView
        Shots.save(Shots.of(d, 1080, 900), "join-order")
        val cell = Shots.find(d) { it.contentDescription == "Screenshot 1" }!!
        assertNotNull(cell)
        (cell.parent as Shuffle).let { s -> Shuffle::class.java.getDeclaredField("moved").apply { isAccessible = true }.get(s).let { @Suppress("UNCHECKED_CAST") (it as (Int, Int) -> Unit)(0, 2) } }
        assertEquals("Screenshot 3", cell.contentDescription)
        var v: View? = Shots.find(d) { (it as? TextView)?.text == "Use this order" }; while (v != null && !v.hasOnClickListeners()) v = v.parent as? View; v!!.performClick()
        ready(); lay(); assertTrue(says("may not fit"))
    }

    @Test fun photosWithoutAnythingInCommonAreJoinedByHand() {
        start(listOf(shelf.add(1, "IMG_1.jpg", Shelf.photo(900, 700, 1)), shelf.add(2, "IMG_2.jpg", Shelf.photo(1080, 1400, 7).also { Canvas(it).drawColor(0x66225588) }), shelf.add(3, "IMG_3.jpg", Shots.sample(1080, 600))))
        assertTrue(says("may not fit")); assertEquals(List(3) { Trim() }, a.trims)
        Shots.drag(grip("Join 1, cut the screenshot below"), 20f, 90f, 20f, 40f); lay()
        assertTrue(a.trims[1].top > 0); assertTrue("The user decides", says("One join"))
        Shots.screen(a, "join-photos")
    }
}
