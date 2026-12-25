package space.vortexmc.sleeve

import android.content.Intent
import android.content.pm.ActivityInfo
import android.graphics.Bitmap
import android.graphics.RectF
import android.os.Looper
import android.os.SystemClock
import android.util.LruCache
import android.view.MotionEvent
import android.view.View
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.Duration

/** Fingers on the viewer, on a 390 by 844 phone. */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w390dp-h844dp-xxhdpi")
class ViewerTest {
    private val now = System.currentTimeMillis()
    private lateinit var a: ViewerActivity
    private var asked = 0
    private val d get() = a.density
    private val stage get() = a.pager.parent as View

    private fun library(list: List<Media>) {
        Library::class.java.getDeclaredField("all").apply { isAccessible = true }.set(null, list)
        Library::class.java.getDeclaredField("loaded").apply { isAccessible = true }.set(null, true)
    }

    @Suppress("UNCHECKED_CAST")
    private fun photos(video: Int = -1) = List(8) { i ->
        val b = if (i % 2 == 0) Shots.sample(900, 1200) else Shots.sample(1200, 800)
        Media(i + 1L, i == video, "IMG_$i.jpg", 1, "Camera", "DCIM/Camera/", "external_primary", if (i == video) "video/mp4" else "image/jpeg",
            now - i * 86_400_000L, now, 3_000_000, b.width, b.height, if (i == video) 83_000 else 0, false).also {
            (Previews.javaClass.getDeclaredField("cache").apply { isAccessible = true }.get(Previews) as LruCache<Thumbs.Key, Bitmap>).put(Thumbs.Key(it.id, now, 1024), b)
        }
    }

    private fun open(list: List<Media>, at: Int) {
        library(list)
        ViewerActivity.items = list
        ViewerActivity.home = { asked++; ViewerActivity.Spot(RectF(100f, 900f, 400f, 1200f), 40f) }
        a = Robolectric.buildActivity(ViewerActivity::class.java, Intent().putExtra("source", "photos").putExtra("id", list[at].id)).setup().get()
        pass(1500)
    }

    private fun pass(ms: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))
    private fun shot(name: String, w: Int = 1170, h: Int = 2532) = Shots.save(Shots.of(a.window.decorView, w, h), "viewer-$name")

    private var began = 0L
    /** Points are x, y, x, y in dp. */
    private fun touch(action: Int, vararg at: Float) {
        val t = SystemClock.uptimeMillis()
        if (action == MotionEvent.ACTION_DOWN) began = t
        val n = at.size / 2
        val ids = Array(n) { i -> MotionEvent.PointerProperties().apply { id = i } }
        val spots = Array(n) { i -> MotionEvent.PointerCoords().apply { x = at[i * 2] * d; y = at[i * 2 + 1] * d; pressure = 1f } }
        MotionEvent.obtain(began, t, action, n, ids, spots, 0, 0, 1f, 1f, 0, 0, 0, 0).let { stage.dispatchTouchEvent(it); it.recycle() }
        pass(16)
    }
    private fun drag(x0: Float, y0: Float, x1: Float, y1: Float, lift: Boolean = true) {
        touch(MotionEvent.ACTION_DOWN, x0, y0)
        for (i in 1..10) touch(MotionEvent.ACTION_MOVE, x0 + (x1 - x0) * i / 10, y0 + (y1 - y0) * i / 10)
        if (lift) { touch(MotionEvent.ACTION_UP, x1, y1); pass(1000) }
    }
    private fun tap(x: Float, y: Float) { touch(MotionEvent.ACTION_DOWN, x, y); touch(MotionEvent.ACTION_UP, x, y) }

    @Test fun swipesBothWays() {
        open(photos(), 2)
        shot("card")
        drag(300f, 400f, 150f, 400f, false); shot("next")
        touch(MotionEvent.ACTION_UP, 150f, 400f); pass(1000)
        assertEquals(3, a.pager.currentItem)
        shot("landscape")
        drag(100f, 400f, 250f, 400f)
        assertEquals(2, a.pager.currentItem)
        drag(300f, 725f, 218f, 725f) // Two photos along the strip.
        assertTrue("${a.pager.currentItem}", a.pager.currentItem >= 4)
    }

    @Test fun zoomsWithTheScreenToItself() {
        open(photos(), 2)
        val card = RectF(a.page()!!.seen)
        assertEquals("The whole width", 0f, card.left, 1f); assertEquals(0f, a.page()!!.round)
        touch(MotionEvent.ACTION_DOWN, 180f, 400f)
        touch(MotionEvent.ACTION_POINTER_DOWN or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT), 180f, 400f, 220f, 400f)
        for (i in 1..10) touch(MotionEvent.ACTION_MOVE, 180f - i * 10, 400f, 220f + i * 10, 400f)
        touch(MotionEvent.ACTION_POINTER_UP or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT), 80f, 400f, 320f, 400f)
        touch(MotionEvent.ACTION_UP, 80f, 400f); pass(1000)
        val p = a.page()!!
        assertTrue(p.zoomed); assertEquals(0f, p.round); assertTrue(p.seen.left < 0 && p.seen.right > stage.width)
        shot("zoom")
        drag(100f, 300f, 200f, 500f)
        assertEquals("A pan stays on the photo", 2, a.pager.currentItem)
        tap(200f, 300f); pass(60); tap(200f, 300f); pass(1000)
        assertEquals(card, p.seen)
    }

    @Test fun pullingLeavesFocusFirst() {
        open(photos(), 2)
        tap(200f, 400f); pass(1000)
        assertEquals(1f, a.focus); assertEquals(0f, a.page()!!.seen.left, 1f)
        shot("focus")
        drag(200f, 300f, 220f, 520f)
        assertEquals(0f, a.focus); assertFalse(a.isFinishing); assertFalse(a.page()!!.flying)
        val before = asked
        drag(200f, 300f, 220f, 330f)
        assertFalse("Too short a pull", a.isFinishing)
        drag(200f, 300f, 220f, 520f)
        assertTrue(a.isFinishing); assertTrue(asked > before)
        assertEquals(RectF(100f, 900f, 400f, 1200f), a.page()!!.seen)
    }

    @Test fun goesToTheNextWhenOneIsDeleted() {
        val list = photos()
        open(list, 3)
        library(list - list[3]); Library.changed(); pass(1000)
        assertEquals(list[4], a.now()); assertEquals(1f, a.page()!!.alpha); assertEquals(0f, a.page()!!.translationY)
        library(list.take(1)); Library.changed(); pass(1000)
        assertEquals(list[0], a.now())
        library(emptyList()); Library.changed(); pass(1000)
        assertTrue(a.isFinishing)
    }

    private fun button(label: String) = Shots.find(a.window.decorView) { it.contentDescription == label && it.hasOnClickListeners() }!!

    @Test fun aTapHidesTheBarsAndAnotherBringsThemBack() {
        open(photos(), 2)
        val rest = RectF(a.page()!!.seen)
        assertTrue("Under the top bar", rest.top >= button("Back").height)
        assertEquals(View.VISIBLE, button("Back").visibility)
        tap(200f, 400f); pass(1000)
        assertEquals(1f, a.focus); assertEquals(View.INVISIBLE, button("Back").visibility)
        assertEquals("In the middle of the screen", stage.height / 2f, a.page()!!.seen.centerY(), 2f)
        shot("focus-tap")
        tap(200f, 400f); pass(1000)
        assertEquals(0f, a.focus); assertEquals(View.VISIBLE, button("Back").visibility); assertEquals(rest, a.page()!!.seen)
    }

    @Test fun theVideoButtons() {
        open(photos(video = 3), 3)
        for (label in listOf("Back 10 seconds", "Ahead 10 seconds", "Turn the screen", "Fill the screen")) assertTrue(label, button(label).isShown)
        assertTrue(a.page()!!.seen.bottom < a.playback.bar.top)
        button("Turn the screen").performClick(); pass(100)
        assertEquals(ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE, a.requestedOrientation)
        button("Fill the screen").performClick(); pass(500)
        assertTrue(a.playback.filled)
        shot("video-fill-on")
        drag(100f, 300f, 300f, 300f)
        assertEquals("A photo gives the rotation back", ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED, a.requestedOrientation)
    }

    private val player get() = Playback::class.java.getDeclaredField("player").apply { isAccessible = true }.get(a.playback) as androidx.media3.exoplayer.ExoPlayer?

    /** Swiped to, a video isn't started, and skipping or dragging the bar used to fall back to 0. */
    @Test fun aVideoSwipedToCanBeSkippedAndDragged() {
        open(photos(video = 3), 2)
        drag(300f, 400f, 100f, 400f)
        assertEquals(3, a.pager.currentItem); assertNull(player)
        button("Ahead 10 seconds").performClick()
        assertEquals(10_000L, player!!.currentPosition); assertTrue(player!!.playWhenReady)

        // And landed on by scrubbing the strip of small pictures.
        drag(100f, 400f, 300f, 400f); drag(100f, 400f, 300f, 400f)
        assertEquals(1, a.pager.currentItem)
        val strip = Shots.find(a.window.decorView) { it is Strip }!!
        val y = (strip.top + strip.height / 2) / d
        drag(300f, y, 208f, y, false); pass(500); touch(MotionEvent.ACTION_MOVE, 208f, y); touch(MotionEvent.ACTION_UP, 208f, y); pass(1000)
        assertEquals(3, a.pager.currentItem); assertNull(player)
        val bar = Shots.find(a.window.decorView) { it.contentDescription == "Position in the video" }!!
        fun finger(action: Int, x: Float) = MotionEvent.obtain(0, 0, action, x, bar.height / 2f, 0).let { bar.dispatchTouchEvent(it); it.recycle() }
        finger(MotionEvent.ACTION_DOWN, bar.width / 2f); finger(MotionEvent.ACTION_MOVE, bar.width * 0.75f)
        val at = player!!.currentPosition
        assertTrue("$at of 83000", at in 50_000L..75_000L); assertFalse("Waits for the finger", player!!.playWhenReady)
        finger(MotionEvent.ACTION_UP, bar.width * 0.75f)
        assertTrue(player!!.playWhenReady)
    }

    @Test fun turnsWithThePhone() {
        open(photos(video = 3), 3)
        shot("video")
        shot("wide", 2532, 1170); pass(500); shot("wide", 2532, 1170)
        assertTrue(a.page()!!.seen.bottom < a.playback.bar.top); assertTrue(a.page()!!.seen.height() > 200 * d)
    }
}
