package space.vortexmc.sleeve

import android.animation.ValueAnimator
import android.graphics.Bitmap
import android.os.Looper
import android.widget.FrameLayout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowChoreographer
import java.time.Duration

/** Movements may never keep someone from what they asked for. */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w411dp-h891dp-420dpi")
class MotionTest {
    class Empty : Screen() { override fun onCreate(b: android.os.Bundle?) { super.onCreate(b); setUp(); setContentView(FrameLayout(this)) } }

    private val items = List(40) { i -> Media(i + 1L, false, "IMG_$i.jpg", 1, "Camera", "DCIM/Camera/", "external_primary", "image/jpeg", 1_760_000_000_000 - i / 5 * 86_400_000L, 0, 1_000_000, 900, 1200, 0, false) }

    @Test fun cardsSlideInAndCanBeTouchedAtOnce() {
        ShadowChoreographer.setPaused(true); ShadowChoreographer.setFrameDelay(Duration.ofMillis(16))
        val s = Robolectric.buildActivity(Empty::class.java).setup().get()
        val opened = ArrayList<Media>()
        val g = MediaGrid(s).apply { onOpen = { opened += it } }
        s.setContentView(g); g.show(items) { Sections.DAY }
        val rest = Shots.of(g, 1080, 2340); val at = g.spot(1)!!.at
        g.deal()
        val first = Shots.of(g); Shots.save(first, "motion-deal")
        assertFalse("They come from below", first.sameAs(rest))
        Shots.drag(g, at.centerX(), at.centerY(), at.centerX(), at.centerY()); shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(50))
        assertEquals(listOf(1L), opened.map { it.id })
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(1))
        assertTrue("And end where they belong", Shots.of(g, 1080, 2340).sameAs(rest))
    }

    @Test fun nothingMovesWhenAnimationsAreOff() {
        val s = Robolectric.buildActivity(Empty::class.java).setup().get()
        val g = MediaGrid(s); s.setContentView(g); g.show(items) { Sections.DAY }
        ValueAnimator::class.java.getDeclaredMethod("setDurationScale", Float::class.java).invoke(null, 0f)
        try { val rest = Shots.of(g, 1080, 2340); g.deal(); assertTrue(Shots.of(g).sameAs(rest)) }
        finally { ValueAnimator::class.java.getDeclaredMethod("setDurationScale", Float::class.java).invoke(null, 1f) }
    }
}
