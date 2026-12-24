package space.vortexmc.sleeve

import android.app.Activity
import android.app.AppOpsManager
import android.app.PendingIntent
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.ProviderInfo
import android.graphics.Bitmap
import android.graphics.RectF
import android.net.Uri
import android.os.Bundle
import android.os.Looper
import android.os.SystemClock
import android.util.LruCache
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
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
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowContentResolver
import org.robolectric.shadows.ShadowDialog
import java.time.Duration

/** Swiping a photo up into an album, on a 390 by 844 phone. */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w390dp-h844dp-xxhdpi")
class TrayTest {
    private val now = System.currentTimeMillis() / 1000 * 1000
    private lateinit var a: ViewerActivity
    private val d get() = a.density
    private val stage get() = a.pager.parent as View
    private val real = Thumbs.make

    /** Notes what is asked of the media store, and does the moving. */
    class Store : DeckTest.Store() {
        val asked = ArrayList<String>()
        val moves = ArrayList<Pair<Uri, ContentValues>>()
        override fun call(authority: String, method: String, arg: String?, extras: Bundle?) = Bundle().apply {
            asked += method
            putParcelable("result", PendingIntent.getActivity(ApplicationProvider.getApplicationContext<Context>(), 0, Intent("ask"), PendingIntent.FLAG_IMMUTABLE))
        }
        override fun update(uri: Uri, v: ContentValues?, s: String?, a: Array<String>?): Int {
            moves += uri to v!!
            items = items.map { if (it.uri == uri) v.getAsString("relative_path").let { p -> it.copy(path = p, bucket = p.trimEnd('/').substringAfterLast('/'), bucketId = bucket(p)) } else it }
            return 1
        }
    }
    private val store = Store().apply { attachInfo(ApplicationProvider.getApplicationContext(), ProviderInfo().apply { authority = "media" }) }

    @Before fun setUp() {
        Shots.sample(10, 10)
        ShadowContentResolver.registerProviderInternal("media", store)
        Thumbs.make = { _, m, px -> Bitmap.createScaledBitmap(Shots.sample(600, 600), px, px, true) }
    }
    @After fun tearDown() { Thumbs.make = real }

    private fun library(list: List<Media>) {
        store.items = list
        fun set(f: String, x: Any) = Library::class.java.getDeclaredField(f).apply { isAccessible = true }.set(null, x)
        set("all", list); set("albums", list.groupBy { it.bucketId }.map { Album(it.key, it.value) }); set("loaded", true)
    }

    private fun media(id: Long, bucket: String, w: Int, h: Int, path: String = "Pictures/$bucket/") =
        Media(id, false, "IMG_$id.jpg", bucket(path), bucket, path, "external_primary", "image/jpeg", now - id * 86_400_000L, now, 3_000_000, w, h, 0, false)

    @Suppress("UNCHECKED_CAST")
    private val photos by lazy {
        List(6) { i ->
            val b = if (i % 2 == 0) Shots.sample(900, 1200) else Shots.sample(1200, 800)
            media(i + 1L, "Camera", b.width, b.height, "DCIM/Camera/").also {
                (Previews.javaClass.getDeclaredField("cache").apply { isAccessible = true }.get(Previews) as LruCache<Thumbs.Key, Bitmap>).put(Thumbs.Key(it.id, now, 1024), b)
            }
        }
    }
    private val others by lazy { listOf("Food", "Paper and receipts", "Pets", "Travel").mapIndexed { i, n -> media(100L + i, n, 100, 100) } }

    private fun open(at: Int = 2, source: String = "photos", tray: List<Slot> = others.map { Slot(it.volume, it.path) }) {
        library(photos + others)
        Prefs.tray = tray
        ViewerActivity.items = Library.source(source)
        ViewerActivity.home = { ViewerActivity.Spot(RectF(100f, 900f, 400f, 1200f), 40f) }
        a = Robolectric.buildActivity(ViewerActivity::class.java, Intent().putExtra("source", source).putExtra("id", photos[at].id)).setup().get()
        pass(1500); Shots.of(a.window.decorView, 1170, 2532); pass(300)
    }

    private fun pass(ms: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))
    private fun shot(name: String, w: Int = 1170, h: Int = 2532) = Shots.save(Shots.of(a.window.decorView, w, h), "tray-$name")

    private var began = 0L
    private fun touch(action: Int, x: Float, y: Float) {
        val t = SystemClock.uptimeMillis()
        if (action == MotionEvent.ACTION_DOWN) began = t
        MotionEvent.obtain(began, t, action, x * d, y * d, 0).let { stage.dispatchTouchEvent(it); it.recycle() }
        pass(16)
    }
    private fun go(x0: Float, y0: Float, x1: Float, y1: Float) { for (i in 1..10) touch(MotionEvent.ACTION_MOVE, x0 + (x1 - x0) * i / 10, y0 + (y1 - y0) * i / 10) }
    private fun lift() { touch(MotionEvent.ACTION_DOWN, 200f, 560f); go(200f, 560f, 200f, 430f); pass(500) }
    /** Up, over to album [i], and wait there. */
    private fun over(i: Int) { lift(); val x = seat(i); go(200f, 430f, x, 740f); pass(300) }
    private fun seat(i: Int) = 14 + 84.5f / 2 + i * 92.5f
    private fun flick() { touch(MotionEvent.ACTION_DOWN, 200f, 560f); go(200f, 560f, 200f, 310f); touch(MotionEvent.ACTION_UP, 200f, 310f); pass(600) }
    private fun tap(x: Float, y: Float) { touch(MotionEvent.ACTION_DOWN, x, y); touch(MotionEvent.ACTION_UP, x, y) }

    /** Answers Android's question. */
    private fun answer(ok: Boolean) {
        val r = shadowOf(a).lastIntentSenderRequest!!
        a.activityResultRegistry.dispatchResult(r.requestCode, if (ok) Activity.RESULT_OK else Activity.RESULT_CANCELED, null)
    }
    private fun moved(uri: Uri, path: String) = store.moves.any { (u, v) -> u == uri && v.getAsString("relative_path") == path }
    private fun says() = (Shots.find(a.window.decorView) { it.tag == "notice" } as? ViewGroup)?.let { (it.getChildAt(0) as TextView).text.toString() }
    private fun atRest() { assertFalse(a.filing.on); assertEquals(1f, a.pager.scaleX); assertEquals(0f, a.pager.translationY); assertEquals(1f, a.pager.alpha); assertEquals(1f, a.others) }

    @Test fun droppingOnAnAlbumMovesItAndUndoBringsItBack() {
        open(source = "photos")
        val m = a.now()!!
        lift(); shot("lifted")
        go(200f, 430f, seat(1), 740f); pass(300)
        assertEquals(1, a.filing.tray.aimed)
        shot("over")
        touch(MotionEvent.ACTION_UP, seat(1), 740f); pass(300)
        assertEquals(listOf("create_write_request"), store.asked); assertTrue(store.moves.isEmpty())
        shot("asking")
        answer(true); pass(120); shot("landing"); pass(400); Shots.settle(3)
        assertTrue(moved(m.uri, "Pictures/Paper and receipts/"))
        assertEquals("Moved to Paper and receipts", says())
        pass(500); shot("next")
        atRest(); assertEquals(photos[3], a.now()); assertEquals("Full size", stage.width.toFloat(), a.page()!!.run { seen.width() * scaleX }, 2f)
        Shots.tap(a, "Undo"); Shots.settle(3); pass(500)
        assertTrue(moved(m.uri, "DCIM/Camera/")); assertEquals(m.name, store.moves.last().second.getAsString("_display_name"))
        assertEquals(m.id, a.now()!!.id); assertEquals("No second question", 1, store.asked.size)
    }

    @Test fun thePhotoReturnsWhenItIsNotAllowedOrLetGoElsewhere() {
        open()
        val m = a.now()
        over(0); touch(MotionEvent.ACTION_UP, seat(0), 740f); pass(300)
        answer(false); pass(600)
        atRest(); assertEquals(m, a.now()); assertTrue(store.moves.isEmpty()); assertFalse(a.filing.tray.up)
        lift(); touch(MotionEvent.ACTION_UP, 200f, 430f); pass(600)
        atRest(); assertEquals(1, store.asked.size); assertEquals(View.VISIBLE, Shots.find(a.window.decorView) { it is Strip }!!.visibility)
        assertNull(ShadowDialog.getLatestDialog())
    }

    @Test fun aQuickSwipeLeavesTheTrayOpen() {
        open()
        flick()
        assertTrue(a.filing.open); shot("open")
        tap(200f, 300f); pass(600)
        atRest()
        flick(); touch(MotionEvent.ACTION_DOWN, 200f, 300f); go(200f, 300f, seat(3), 740f); pass(300)
        assertEquals("Taken up again", 3, a.filing.tray.aimed)
        touch(MotionEvent.ACTION_CANCEL, seat(3), 740f); pass(600); atRest()
        flick(); a.onBackPressedDispatcher.onBackPressed(); pass(600); atRest(); assertFalse(a.isFinishing)
        flick(); tap(seat(2), 740f); pass(300)
        assertEquals(1, store.asked.size); answer(true); pass(600); Shots.settle(3)
        assertTrue(moved(photos[2].uri, "Pictures/Pets/")); assertEquals(photos[3], a.now())
    }

    @Test fun gapsAndEdgesOfTheTray() {
        open()
        flick()
        val t = a.filing.tray
        fun at(x: Float, y: Float) = t.at(x * d, y * d)
        for (i in 0..3) for (dx in listOf(-40f, 0f, 40f)) for (y in listOf(690f, 760f, 840f)) assertEquals("$i $dx $y", i, at(seat(i) + dx, y))
        assertEquals(-1, at(200f, 600f)); assertEquals(0, at(4f, 740f)); assertEquals(3, at(387f, 740f))
        // Fewer albums stay in the middle.
        Prefs.tray = Prefs.tray.take(2); a.filing.back(); pass(600); flick()
        assertEquals(-1, at(20f, 740f)); assertEquals(0, at(130f, 740f)); assertEquals(1, at(260f, 740f)); assertEquals(-1, at(370f, 740f))
        shot("two")
    }

    @Test fun theTrayFollowsTheAlbums() {
        val new = Slot("external_primary", "Pictures/Plants/", true)
        open(tray = listOf(Slot("external_primary", "Pictures/Gone/"), Slot("external_primary", "Pictures/Food/"), new))
        assertEquals(listOf("Food", "Plants"), Slot.live().map { it.name })
        library(photos + others + media(200, "Plants", 10, 10))
        assertFalse(Slot.live()[1].fresh)
        library(photos + others)
        assertEquals("It was there and went away", listOf("Food"), Slot.live().map { it.name })
        assertEquals(new, Slot.of(new.toString()))
        Slot.renamed("Pictures/Food/", "Pictures/Meals/")
        assertTrue(Prefs.tray.any { it.path == "Pictures/Meals/" })
    }

    @Test fun theFirstTimeAsksForAlbums() {
        open(tray = emptyList())
        lift(); touch(MotionEvent.ACTION_UP, 200f, 430f); pass(600)
        assertTrue(a.filing.open); shot("first")
        tap(200f, 780f); Shots.settle(3)
        val v = ShadowDialog.getLatestDialog().window!!.decorView
        fun row(name: String) = Shots.find(v) { it.contentDescription == name && it.hasOnClickListeners() }!!
        assertNull("Not where Android allows it", Shots.find(v) { it.contentDescription == "Download" })
        row("Pets").performClick(); row("Food").performClick()
        Shots.settle(2); Shots.save(Shots.of(v.findViewById(android.R.id.content), 1170, 1500), "tray-pick")
        ShadowDialog.getLatestDialog().dismiss(); pass(600)
        assertEquals(listOf("Pets", "Food"), Slot.live().map { it.name })
        assertTrue(a.filing.open); assertFalse(a.filing.tray.empty)
        assertNotNull(Shots.find(a.window.decorView) { it.isShown && it.contentDescription == "Pets" })
        shot("picked")
    }

    @Test fun aNoteIsShownUnderThePhoto() {
        open()
        Notes.write(photos[2], "Lunch with everyone, the place by the river. Ask for the table in the garden, and book a week ahead because it fills up.")
        pass(800); shot("note")
        val note = Shots.find(a.window.decorView) { it.isShown && it.contentDescription?.startsWith("Note: Lunch") == true }!!
        assertTrue(a.page()!!.seen.bottom < note.top)
        Notes.write(photos[2], ""); pass(600)
        assertFalse(note.isShown)
    }

    @Test fun filingAWholeAlbum() {
        open(at = 4, source = "album:${bucket("DCIM/Camera/")}")
        shadowOf(a.getSystemService(AppOpsManager::class.java)).setMode("android:manage_media", a.applicationInfo.uid, a.packageName, AppOpsManager.MODE_ERRORED)
        fun file() { over(0); touch(MotionEvent.ACTION_UP, seat(0), 740f); pass(300); answer(true); pass(500); Shots.settle(8); pass(1000) }
        file(); atRest(); assertEquals(photos[5], a.now()); assertEquals(5, Library.source("album:${bucket("DCIM/Camera/")}").size)
        file(); atRest(); assertEquals("The last one gives way to the one before", photos[3], a.now())
        assertEquals("Full size", 1f, a.page()!!.scaleX, 0.001f)
        // The third time Android asked, there is a way to stop that.
        assertNull(ShadowDialog.getLatestDialog())
        file(); assertNotNull(ShadowDialog.getLatestDialog())
        ShadowDialog.getLatestDialog().dismiss()
        repeat(3) { assertFalse(a.isFinishing); file() }
        assertTrue("Nothing left", a.isFinishing)
    }

    @Test @Config(qualifiers = "w844dp-h390dp-land-xxhdpi") fun onItsSide() {
        library(photos + others)
        open(); Shots.of(a.window.decorView, 2532, 1170); pass(300)
        touch(MotionEvent.ACTION_DOWN, 300f, 330f); go(300f, 330f, 300f, 100f); touch(MotionEvent.ACTION_UP, 300f, 100f); pass(600)
        assertTrue(a.filing.open); shot("wide", 2532, 1170)
        a.filing.back(); pass(600); atRest()
        Notes.write(photos[2], "Lunch with everyone, the place by the river. Ask for the table in the garden, and book a week ahead because it fills up.")
        pass(800); shot("note-wide", 2532, 1170)
    }

    private companion object { fun bucket(path: String) = path.lowercase().hashCode().toLong() }
}
