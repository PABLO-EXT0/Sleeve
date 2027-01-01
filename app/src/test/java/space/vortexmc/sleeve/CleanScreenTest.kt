package space.vortexmc.sleeve

import android.Manifest
import android.app.Activity
import android.app.AppOpsManager
import android.app.Application
import android.app.Dialog
import android.content.Intent
import android.graphics.Bitmap
import android.os.Looper
import android.util.LruCache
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
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowContentResolver
import org.robolectric.shadows.ShadowDialog
import java.time.Duration

/** Cleaning up, comparing and deleting later, on the real screens. */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w411dp-h891dp-420dpi")
class CleanScreenTest {
    private val real = Thumbs.make
    private val store = DeckTest.Store()
    private val now = System.currentTimeMillis()
    private val open = ArrayList<ActivityController<*>>()
    private val day = 86_400_000L

    private fun photo(id: Long, ago: Long, bucket: String = "Camera", video: Boolean = false) = Media(
        id, video, "IMG_$id.jpg", bucket.hashCode().toLong(), bucket, "Pictures/$bucket/", "external_primary", if (video) "video/mp4" else "image/jpeg",
        now - ago * day - id * 1000, now / 1000 * 1000, if (video) 48_000_000 else 1_000_000 + id * 300_000, if (id % 3 == 0L) 1200 else 900, if (id % 3 == 0L) 800 else 1200, if (video) 83_000 else 0, id == 2L)

    private val photos = List(12) { photo(it + 1L, it / 5L, video = it == 3) } + List(9) { photo(it + 30L, it / 4L, "Screenshots") } + List(30) { photo(it + 50L, 40L + 33 * it) }

    @Suppress("UNCHECKED_CAST")
    @Before fun setUp() {
        for (f in listOf("all", "trash", "albums")) Library::class.java.getDeclaredField(f).apply { isAccessible = true }.set(Library, emptyList<Any>())
        Library::class.java.getDeclaredField("loaded").apply { isAccessible = true }.set(Library, false)
        shadowOf(ApplicationProvider.getApplicationContext<Application>()).grantPermissions(Manifest.permission.READ_MEDIA_IMAGES, Manifest.permission.READ_MEDIA_VIDEO)
        val up = Shots.sample(900, 1200); val flat = Shots.sample(1200, 800)
        Thumbs.make = { _, m, px -> Bitmap.createScaledBitmap(if (m.width > m.height) flat else up, px, px, true) }
        val cache = Previews.javaClass.getDeclaredField("cache").apply { isAccessible = true }.get(Previews) as LruCache<Thumbs.Key, Bitmap>
        for (m in photos.take(7)) cache.put(Thumbs.Key(m.id, m.modified, 1024), if (m.width > m.height) flat else up)
        val c = ApplicationProvider.getApplicationContext<Application>()
        shadowOf(c.getSystemService(AppOpsManager::class.java)).setMode("android:manage_media", android.os.Process.myUid(), c.packageName, AppOpsManager.MODE_ERRORED)
        store.items = photos
        ShadowContentResolver.registerProviderInternal("media", store)
    }
    @After fun tearDown() { Thumbs.make = real; open.forEach { it.close() } }

    private fun <T : Activity> start(c: Class<T>, i: Intent = Intent()): T {
        val a = Robolectric.buildActivity(c, i).also { open += it }.setup().get()
        Shots.of(a.window.decorView, 1080, 2340); pass(400)
        return a
    }
    private fun pass(ms: Long) { Shots.settle(3); shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms)) }
    private fun clean(place: String = "album:${"Camera".hashCode()}") = start(CleanActivity::class.java, Intent().putExtra("place", place))
    private fun session(a: CleanActivity) = CleanActivity::class.java.getDeclaredField("session").apply { isAccessible = true }.get(a) as Cleanup
    private fun pile(a: Activity) = Shots.find(a.window.decorView) { it is Swipes } as Swipes
    private fun words(a: Activity, part: String) = Shots.find(a.window.decorView) { it.isShown && (it as? TextView)?.text?.contains(part) == true }

    private fun sheet(name: String? = null): View {
        val v = (ShadowDialog.getLatestDialog() as Dialog).window!!.decorView
        val b = Shots.of(v, 1080, 1500)
        if (name != null) Shots.save(b, name)
        return v
    }
    private fun choose(label: String) {
        var v = Shots.find(sheet()) { (it as? TextView)?.text?.toString() == label } ?: error("No $label")
        while (!v.hasOnClickListeners()) v = v.parent as View
        v.performClick(); pass(500)
    }

    @Test fun swipesThenLooksThenLeaves() {
        val a = clean()
        Shots.screen(a, "clean-card")
        val p = pile(a)
        val w = p.width.toFloat(); val y = p.height * 0.6f
        val send = { x0: Float, x1: Float, name: String? ->
            val t = android.os.SystemClock.uptimeMillis()
            fun touch(what: Int, x: Float, ms: Long) = p.dispatchTouchEvent(android.view.MotionEvent.obtain(t, t + ms, what, x, y, 0))
            touch(android.view.MotionEvent.ACTION_DOWN, x0, 0)
            for (i in 1..10) touch(android.view.MotionEvent.ACTION_MOVE, x0 + (x1 - x0) * i / 10, i * 30L)
            if (name != null) Shots.save(Shots.of(a.window.decorView, 1080, 2340), name)
            touch(android.view.MotionEvent.ACTION_UP, x1, 700); pass(600)
        }
        send(w * 0.7f, w * 0.55f, "clean-short"); assertEquals("Not far enough", 0, session(a).decided)
        send(w * 0.8f, w * 0.25f, "clean-delete"); send(w * 0.2f, w * 0.75f, "clean-keep")
        assertEquals(listOf(1L), session(a).tossed.map { it.id }); assertEquals(2, session(a).decided)
        Shots.tap(a, "Undo"); Shots.tap(a, "Undo"); pass(400)
        assertEquals(1L, session(a).card(0)!!.id)
        repeat(3) { Shots.tap(a, "Delete") }; pass(500)
        Shots.screen(a, "clean-video")
        repeat(4) { Shots.tap(a, "Keep") }; Shots.tap(a, "Delete"); pass(500)
        a.onBackPressedDispatcher.onBackPressed(); pass(300)
        sheet("clean-leave")
        choose("Delete"); Shots.screen(a, "clean-look")
        val g = Shots.find(a.window.decorView) { it is MediaGrid } as MediaGrid
        assertEquals(setOf(1L, 2L, 3L, 8L), g.picked)
        g.pick(listOf(2L), false); pass(200); Shots.screen(a, "clean-look-less")
        assertEquals(listOf(1L, 3L, 8L), session(a).tossed.map { it.id }); assertNotNull(words(a, "Move 3 photos to trash"))
        a.onBackPressedDispatcher.onBackPressed(); pass(300)
        a.onBackPressedDispatcher.onBackPressed(); choose("Finish later")
        assertTrue(a.isFinishing)
        val b = clean()
        Shots.screen(b, "clean-again")
        assertEquals(listOf(1L, 3L, 8L), session(b).tossed.map { it.id }); assertEquals(9L, session(b).card(0)!!.id); assertEquals(5, session(b).skipped)
    }

    @Test fun endsWithTheLastLook() {
        val a = clean("album:${"Screenshots".hashCode()}")
        repeat(8) { Shots.tap(a, "Keep") }; Shots.tap(a, "Delete"); pass(600)
        assertNotNull(words(a, "1 screenshot to delete") ?: words(a, "Move 1 screenshot to trash"))
        a.onBackPressedDispatcher.onBackPressed(); pass(300); Shots.screen(a, "clean-end")
        Shots.tap(a, "Undo"); Shots.tap(a, "Keep"); pass(600); Shots.screen(a, "clean-end-kept")
        a.onBackPressedDispatcher.onBackPressed(); assertTrue(a.isFinishing)
        val b = clean("album:${"Screenshots".hashCode()}")
        assertEquals(0, session(b).left)
        Shots.tap(b, "Start over"); assertEquals(9, session(b).left)
    }

    @Test fun asksWhatToGoThrough() {
        val a = start(MainActivity::class.java)
        Shots.tap(a, "Albums"); Shots.screen(a, "clean-albums")
        Shots.tap(a, "Clean up, Swipe"); pass(300)
        sheet("clean-places")
        choose("Older months"); sheet("clean-older")
    }

    @Test fun worksOnItsSide() {
        RuntimeEnvironment.setQualifiers("w891dp-h411dp-land-420dpi")
        val a = clean(); repeat(2) { Shots.tap(a, "Delete") }; pass(500)
        Shots.save(Shots.of(a.window.decorView, 2340, 1080), "clean-wide")
        val c = start(CompareActivity::class.java, Intent().putExtra("ids", longArrayOf(1, 3)))
        Shots.of(c.window.decorView, 2340, 1080); pass(300)
        Shots.save(Shots.of(c.window.decorView, 2340, 1080), "compare-wide")
    }

    @Test fun comparesTwo() {
        val a = start(CompareActivity::class.java, Intent().putExtra("ids", longArrayOf(1, 3)))
        Shots.screen(a, "compare")
        val panes = ArrayList<Pane>()
        fun look(v: View) { if (v is Pane) panes += v; if (v is ViewGroup) for (i in 0 until v.childCount) look(v.getChildAt(i)) }
        look(a.window.decorView)
        val (one, two) = panes
        fun twice(p: Pane, x: Float, y: Float) { Shots.drag(p, x, y); shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(80)); Shots.drag(p, x, y); pass(500) }
        twice(one, one.width * 0.6f, one.height * 0.4f)
        Shots.screen(a, "compare-zoom")
        @Suppress("UNCHECKED_CAST") val sights = CompareActivity::class.java.getDeclaredField("sights").apply { isAccessible = true }.get(a) as Array<Sight>
        assertTrue(sights[0].zoom > 2); assertEquals(sights[0], sights[1])
        Shots.tap(a, "Zoom both together, on")
        val was = sights[0]
        Shots.drag(two, 500f, 300f, 400f, 280f, 300f, 260f); pass(900)
        assertEquals(was, sights[0]); assertTrue(sights[1] != was)
        Shots.screen(a, "compare-apart")
        Shots.tap(a, "Zoom both together, off"); assertEquals(sights[1], sights[0])
    }

    @Test fun marksScreenshots() {
        val a = start(MainActivity::class.java)
        val g = Shots.find(a.window.decorView) { it is MediaGrid && it.isShown } as MediaGrid
        val some = g.rows.items.filter { it.screenshot }.take(3)
        g.pick(some.map { it.id }, true); pass(300)
        Shots.screen(a, "later-bar")
        Shots.tap(a, "Delete later"); sheet("later-sheet"); choose("In 7 days")
        assertFalse(g.picking)
        assertEquals("7", Later.left(some[0]))
        val ask = ShadowDialog.getLatestDialog() as android.app.AlertDialog
        Shots.save(Shots.of(ask.window!!.decorView, 1000, 700), "later-ask"); ask.dismiss()
        Shots.screen(a, "later-grid")
        a.deleteLater(some.take(1)) {}; sheet("later-again"); choose("Keep it")
        assertNull(Later.left(some[0])); assertEquals("7", Later.left(some[1]))
        // A new file with the same id, and one that is gone.
        store.items = photos.filter { it != some[2] }.map { if (it == some[1]) it.copy(name = "other.png") else it }
        Library.refreshSoon(); pass(600); pass(300)
        assertNull(Later.due(some[1])); assertNull(Later.due(some[2]))
    }

    @Test fun saysWhatIsDueOnceADay() {
        val c = ApplicationProvider.getApplicationContext<Application>()
        val late = photos.filter { it.screenshot }.take(3)
        c.getSharedPreferences("later", 0).edit().apply { late.forEach { putString("${it.id}", Due(it.id, it.name, it.size, it.uri.toString(), now - 8 * day, now - day).write()) } }.commit()
        Later.init(c)
        val a = start(MainActivity::class.java)
        assertNotNull(words(a, "3 screenshots are due")); Shots.screen(a, "later-due")
        val b = start(MainActivity::class.java)
        assertNull(words(b, "are due")); assertNotNull(Later.due(late[0]))
        Later.keep(late.map { it.id })
    }

    @Test fun tellsWhatTheJobDid() {
        val c = ApplicationProvider.getApplicationContext<Application>()
        c.getSharedPreferences("later", 0).edit().putStringSet("binned", setOf(photos[0].uri.toString())).commit()
        val a = start(MainActivity::class.java)
        assertNotNull(words(a, "1 item was due and went to the trash")); assertNotNull(words(a, "Undo"))
        assertNull(words(start(MainActivity::class.java), "was due"))
    }
}
