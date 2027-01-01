package space.vortexmc.sleeve

import android.widget.EditText
import android.Manifest
import android.app.Activity
import android.app.Application
import android.content.ContentProvider
import android.content.ContentResolver
import android.content.ContentValues
import android.database.Cursor
import android.database.MatrixCursor
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Rect
import android.net.Uri
import android.os.Bundle
import android.os.CancellationSignal
import android.os.Looper
import android.os.SystemClock
import android.provider.MediaStore
import android.view.MotionEvent
import androidx.test.core.app.ApplicationProvider
import java.time.Duration
import java.time.LocalDate
import java.time.ZoneId
import java.util.concurrent.CountDownLatch
import kotlin.math.abs
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowDialog
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowContentResolver

@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w411dp-h891dp-420dpi")
class DeckTest {
    private val real = Thumbs.make
    private var next = 1L

    private fun day(ago: Long, n: Int, bucket: String = "Camera") = List(n) {
        val at = LocalDate.now().minusDays(ago).atTime(20, 0).minusMinutes(it.toLong()).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
        val id = next++
        Media(id, false, "IMG_$id.jpg", bucket.hashCode().toLong(), bucket, "Pictures/$bucket/", "external_primary", "image/jpeg", at, at, 2_345_678, 3000, 4000, 74_000, id % 5 == 2L)
    }

    /** Stands in for the phone's media store. */
    open class Store : ContentProvider() {
        var items: List<Media> = emptyList()
        override fun onCreate() = true
        override fun query(uri: Uri, cols: Array<String>?, args: Bundle?, cancel: CancellationSignal?): Cursor {
            val c = MatrixCursor(cols)
            val from = if (args!!.containsKey(MediaStore.QUERY_ARG_MATCH_TRASHED)) emptyList() else items
            for (m in from.take(args.getInt(ContentResolver.QUERY_ARG_LIMIT, Int.MAX_VALUE))) c.addRow(arrayOf<Any>(
                m.id, if (m.video) 3 else 1, m.name, m.bucketId, m.bucket, m.path, m.volume, m.mime, m.taken, m.modified / 1000, m.size, m.width, m.height, m.duration, if (m.favorite) 1 else 0, 0L, 0))
            return c
        }
        override fun query(uri: Uri, p: Array<String>?, s: String?, a: Array<String>?, o: String?): Cursor? = null
        override fun getType(uri: Uri): String? = null
        override fun insert(uri: Uri, v: ContentValues?): Uri? = null
        override fun delete(uri: Uri, s: String?, a: Array<String>?) = 0
        override fun update(uri: Uri, v: ContentValues?, s: String?, a: Array<String>?) = 0
    }
    private val store = Store()

    private fun fill(items: List<Media>) {
        store.items = items
        ShadowContentResolver.registerProviderInternal("media", store)
    }

    @Before fun setUp() {
        for (f in listOf("all", "trash", "albums")) Library::class.java.getDeclaredField(f).apply { isAccessible = true }.set(Library, emptyList<Any>())
        Library::class.java.getDeclaredField("loaded").apply { isAccessible = true }.set(Library, false)
        shadowOf(ApplicationProvider.getApplicationContext<Application>()).grantPermissions(Manifest.permission.READ_MEDIA_IMAGES, Manifest.permission.READ_MEDIA_VIDEO)
        Shots.sample(10, 10) // Robolectric's native code has to be woken on this thread first.
        Thumbs.make = { _, m, px -> Bitmap.createBitmap(px, px, Bitmap.Config.ARGB_8888).also { it.eraseColor(color(m.id)) } }
    }
    private val open = ArrayList<ActivityController<*>>()
    private fun <T : Activity> open(c: Class<T>): T = Robolectric.buildActivity(c).also { open += it }.setup().get()
    @After fun tearDown() { Prefs.columns = 3; Thumbs.make = real; open.forEach { it.close() } }

    private val days = day(0, 1) + day(1, 7) + day(2, 2) + day(3, 4, "A really long album name that goes on and on") + day(8, 3) + day(20, 200, "Pets") + day(60, 5, "Food") + day(400, 9)

    private fun main(items: List<Media> = days): MainActivity {
        fill(items)
        return open(MainActivity::class.java).also { lay(it) }
    }
    private fun lay(a: Activity) { Shots.of(a.window.decorView, 1080, 2340); Shots.settle(8) }
    private fun grid(a: Activity) = Shots.find(a.window.decorView) { it is MediaGrid && it.isShown } as MediaGrid

    private fun color(id: Long) = Color.rgb(90, (id * 37 % 200).toInt() + 40, (id * 83 % 190).toInt() + 60)

    /** Every photo answers a tap where it is drawn, whatever its card is doing. */
    @Test fun tapsLandOnThePhotoThatIsDrawnThere() {
        val a = main()
        val g = grid(a)
        var opened = -1L
        g.onOpen = { opened = it.id }
        var seen = 0
        for (y in listOf(0, 250, 700, 1400, 2500, 5000, 9000, 1000000)) {
            g.to(y); lay(a); Shots.of(g); Shots.settle(8)
            val picture = Shots.of(g)
            val nodes = g.accessibilityNodeProvider!!
            for (i in g.rows.items.indices) {
                val box = Rect()
                @Suppress("DEPRECATION") nodes.createAccessibilityNodeInfo(i)!!.getBoundsInParent(box)
                if (box.width() < 50 || box.centerY() !in g.pin until g.height - g.foot || nodes.createAccessibilityNodeInfo(i)!!.contentDescription.isEmpty()) continue
                opened = -1
                Shots.drag(g, box.exactCenterX(), box.exactCenterY()); Shots.settle(1)
                if (opened != g.rows.items[i].id) continue // Another card covers it.
                if (picture.getPixel(box.centerX(), box.centerY()) == a.colors.empty) continue
                // The shadow of the next card may darken it.
                val is0 = picture.getPixel(box.centerX(), box.centerY()); val want = color(opened)
                val k = (is0 and 0xFF) / (want and 0xFF).toFloat()
                assertTrue("photo $opened at $y", k in 0.55f..1.02f && abs((want shr 8 and 0xFF) * k - (is0 shr 8 and 0xFF)) < 5)
                seen++
            }
        }
        assertTrue("only $seen", seen > 60)
    }

    @Test fun screenshotsAreInPhotosAndVideosHaveTheirOwnTab() {
        val mixed = (day(0, 4) + day(1, 3, "Screenshots")).map { it.copy(video = false) } + day(2, 2).map { it.copy(video = true, mime = "video/mp4") }
        val a = main(mixed)
        assertEquals(7, grid(a).rows.items.size)
        assertEquals(3, grid(a).rows.items.count { it.screenshot })
        assertTrue(grid(a).rows.items.none { it.video })
        Shots.tap(a, "Videos"); lay(a); Shots.screen(a, "tab-videos")
        assertEquals(2, grid(a).rows.items.size)
        assertTrue(grid(a).rows.items.all { it.video })
        Shots.tap(a, "Albums"); lay(a); Shots.screen(a, "tab-albums")
        // Choosing for a new album shows videos too, and closing it puts them away again.
        Shots.tap(a, "New album")
        val ask = ShadowDialog.getLatestDialog() as android.app.AlertDialog
        (Shots.find(ask.window!!.decorView) { it is android.widget.EditText } as android.widget.EditText).setText("Trip")
        ask.getButton(android.app.AlertDialog.BUTTON_POSITIVE).performClick(); lay(a)
        assertEquals(9, grid(a).rows.items.size)
        Shots.tap(a, "Stop selecting"); lay(a)
        assertEquals(7, grid(a).rows.items.size)
        Shots.screen(a, "tab-photos")
    }

    @Test fun holdAndDragSelectsARun() {
        val a = main(day(0, 30))
        val g = grid(a)
        val at = (3..9).map { val b = Rect(); @Suppress("DEPRECATION") g.accessibilityNodeProvider!!.createAccessibilityNodeInfo(it)!!.getBoundsInParent(b); b }
        val t = SystemClock.uptimeMillis()
        fun send(what: Int, b: Rect, ms: Long) = g.dispatchTouchEvent(MotionEvent.obtain(t, t + ms, what, b.exactCenterX(), b.exactCenterY(), 0))
        send(MotionEvent.ACTION_DOWN, at[0], 0)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(700))
        assertEquals(1, g.picked.size)
        send(MotionEvent.ACTION_MOVE, at[6], 720); assertEquals(7, g.picked.size)
        send(MotionEvent.ACTION_MOVE, at[2], 740); assertEquals(3, g.picked.size)
        send(MotionEvent.ACTION_UP, at[2], 760)
        assertEquals(g.rows.items.subList(3, 6).map { it.id }.toSet(), g.picked)
        // Photos that go away leave the selection too.
        g.show(g.rows.items.drop(4)) { Sections.DAY }
        assertEquals(2, g.picked.size)
    }

    @Test fun theVideoSearchNarrowsAsItIsTyped() {
        val items = day(0, 6).mapIndexed { i, m -> if (i < 3) m.copy(video = true, mime = "video/mp4", name = listOf("Beach trip.mp4", "Cake.mp4", "Beach ball.mp4")[i]) else m }
        val a = main(items)
        Shots.screen(a, "videos-button")
        Shots.tap(a, "Albums"); lay(a); Shots.screen(a, "videos-button-albums"); Shots.tap(a, "Videos"); lay(a)
        Shots.tap(a, "Search videos")
        val next = shadowOf(a).nextStartedActivity
        assertEquals(Library.FIND_VIDEOS, next.getStringExtra("source"))
        val s = Robolectric.buildActivity(GridActivity::class.java, next).also { open += it }.setup().get()
        lay(s)
        assertEquals(3, grid(s).rows.items.size)
        (Shots.find(s.window.decorView) { it is EditText } as EditText).setText("bea"); lay(s)
        Shots.screen(s, "videos-search")
        assertEquals(listOf("Beach trip.mp4", "Beach ball.mp4"), grid(s).rows.items.map { it.name })
    }

    @Test fun startsWithThePhotosFromLastTimeAndThenCatchesUp() {
        main(day(0, 5) + day(1, 400)); Shots.settle()
        for (f in listOf("all", "albums")) Library::class.java.getDeclaredField(f).apply { isAccessible = true }.set(Library, emptyList<Any>())
        Library::class.java.getDeclaredField("loaded").apply { isAccessible = true }.set(Library, false)
        store.items = store.items.drop(1)
        val wait = CountDownLatch(1)
        Library.io.execute { wait.await() }
        val a = open(MainActivity::class.java)
        val g = Shots.find(a.window.decorView) { it is MediaGrid } as MediaGrid
        assertEquals(250, g.rows.items.size); assertEquals(405, Library.known)
        wait.countDown()
        Shots.settle()
        assertEquals(404, g.rows.items.size)
    }

    @Test fun pinchChangesTheSizeAndKeepsThePhotoUnderTheFingers() {
        val a = main()
        val g = grid(a)
        g.to(8000); Shots.of(g)
        fun box(i: Int) = Rect().also { @Suppress("DEPRECATION") g.accessibilityNodeProvider!!.createAccessibilityNodeInfo(i)!!.getBoundsInParent(it) }
        val under = g.rows.items.indices.first { box(it).contains(540, 1100) }
        val was = box(under).top
        val t = SystemClock.uptimeMillis()
        fun send(what: Int, apart: Float, ms: Long) {
            val at = listOf(-apart, apart).map { MotionEvent.PointerCoords().apply { x = 540f + it; y = 1100f; pressure = 1f; size = 1f } }.toTypedArray()
            val who = Array(2) { MotionEvent.PointerProperties().apply { id = it } }
            g.dispatchTouchEvent(MotionEvent.obtain(t, t + ms, what, if (what == MotionEvent.ACTION_DOWN) 1 else 2, who, at, 0, 0, 1f, 1f, 0, 0, 0, 0))
        }
        assertEquals(3, g.columns)
        send(MotionEvent.ACTION_DOWN, 400f, 0)
        send(MotionEvent.ACTION_POINTER_DOWN or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT), 400f, 10)
        for (i in 1..14) send(MotionEvent.ACTION_MOVE, 400f - i * 15, 10L + i * 16)
        send(MotionEvent.ACTION_POINTER_UP or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT), 190f, 300)
        send(MotionEvent.ACTION_UP, 190f, 310)
        Shots.settle(12)
        assertEquals(4, g.columns)
        assertTrue("$was to ${box(under)}", abs(was - box(under).top) < 20 && !g.picking)
    }

    @Test fun draggingTheHeadingScrollsToo() {
        val a = main()
        val g = grid(a)
        Shots.drag(a.window.decorView, 120f, 150f, 120f, 120f, 120f, 60f, 120f, 20f)
        assertTrue("${g.scroll}", g.scroll in 50..200)
    }
}
