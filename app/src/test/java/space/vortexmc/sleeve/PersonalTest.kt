package space.vortexmc.sleeve

import android.Manifest
import android.app.Activity
import android.app.Application
import android.app.Dialog
import android.content.Context
import android.content.Intent
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Rect
import android.os.Looper
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import androidx.core.graphics.ColorUtils
import androidx.test.core.app.ApplicationProvider
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
import java.time.LocalDate
import java.time.ZoneId
import kotlin.random.Random

/** Card colours, album covers and the buttons under a photo. */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w411dp-h891dp-420dpi")
class PersonalTest {
    private val app get() = ApplicationProvider.getApplicationContext<Application>()
    private val real = Thumbs.make
    private val open = ArrayList<ActivityController<*>>()
    /** Other tests have pictures in memory under low numbers. */
    private var next = 700_001L

    private fun day(ago: Long, n: Int, bucket: String = "Camera") = List(n) {
        val at = LocalDate.now().minusDays(ago).atTime(20, 0).minusMinutes(it.toLong()).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
        val id = next++
        Media(id, id % 7 == 3L, "IMG_$id.jpg", bucket.hashCode().toLong(), bucket, "Pictures/$bucket/", "external_primary", if (id % 7 == 3L) "video/mp4" else "image/jpeg", at, at, 2_345_678, 3000, 4000, 74_000, false)
    }
    private val items = day(0, 3) + day(1, 9) + day(2, 5, "Garden") + day(3, 4) + day(8, 3, "Pets") + day(20, 30, "Pets") + day(60, 5, "Food")

    @Before fun setUp() {
        library(emptyList()); library(items)
        val store = DeckTest.Store().also { it.items = items }
        ShadowContentResolver.registerProviderInternal("media", store)
        shadowOf(app).grantPermissions(Manifest.permission.READ_MEDIA_IMAGES, Manifest.permission.READ_MEDIA_VIDEO)
        ViewerActivity.lastSeen = null
        Shots.sample(10, 10)
        Thumbs.make = { _, m, px -> Shots.sample(px, px).also { Canvas(it).drawColor(Color.HSVToColor(110, floatArrayOf(m.id * 47 % 360f, 0.7f, 0.9f))) } }
        app.getSharedPreferences("prefs", Context.MODE_PRIVATE).edit().clear().commit()
        Deck.load()
    }
    @After fun tearDown() { Thumbs.make = real; open.forEach { it.close() }; Deck.change(Deck.original); RuntimeEnvironment.setFontScale(1f) }

    private fun library(list: List<Media>) {
        fun set(f: String, v: Any) = Library::class.java.getDeclaredField(f).apply { isAccessible = true }.set(Library, v)
        set("all", list); set("albums", list.groupBy { it.bucketId }.map { Album(it.key, it.value) }); set("loaded", true)
    }

    private fun <T : Activity> open(c: Class<T>, i: Intent = Intent()): T = Robolectric.buildActivity(c, i).also { open += it }.setup().get()
    private fun save(key: String, v: String) = app.getSharedPreferences("prefs", Context.MODE_PRIVATE).edit().putString(key, v).commit()
    private fun sheet(): Dialog = ShadowDialog.getLatestDialog()
    private fun press(d: Dialog, label: String) {
        val v = Shots.find(d.window!!.decorView) { it.hasOnClickListeners() && (it.contentDescription == label || Shots.find(it) { t -> (t as? android.widget.TextView)?.text == label } != null) }
        (v ?: error("No $label in the sheet")).performClick(); Shots.settle(2)
    }
    private fun shot(a: Activity, name: String) {
        val m = a.resources.displayMetrics
        val d = ShadowDialog.getLatestDialog()?.takeIf { it.isShowing }
        Shots.settle(8)
        val b = Shots.of(a.window.decorView, m.widthPixels, m.heightPixels)
        if (d != null) {
            val v = d.window!!.decorView
            v.measure(View.MeasureSpec.makeMeasureSpec(b.width, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(b.height, View.MeasureSpec.AT_MOST))
            v.layout(0, 0, v.measuredWidth, v.measuredHeight)
            Canvas(b).run { drawColor(0x99000000.toInt()); translate(0f, (b.height - v.height).toFloat()); v.draw(this) }
        }
        Shots.save(b, "personal-$name")
    }

    /** Large text needs 3 to 1. The count on a card is smaller, so this asks for the 4.5 of normal text. */
    @Test fun textStandsOutOnAnyColor() {
        val dice = Random(4)
        for (c in List(20_000) { dice.nextInt() or (0xFF shl 24) } + (0..255).map { Color.rgb(it, it, it) } + Deck.sets.flatMap { it.second }) {
            val (back, ink) = Deck.dress(c)
            assertTrue(Integer.toHexString(c), ColorUtils.calculateContrast(ink, back) >= 4.5)
        }
    }

    @Test fun setsAreGoodToStartFrom() {
        for ((name, set) in Deck.sets) {
            assertEquals(5, set.distinct().size)
            for (i in set.indices) {
                assertTrue(name, ColorUtils.calculateContrast(set[i], 0xFF161210.toInt()) > 1.8)
                val lab = listOf(set[i], set[(i + 1) % 5]).map { c -> DoubleArray(3).also { ColorUtils.colorToLAB(c, it) } }
                assertTrue("$name $i", ColorUtils.distanceEuclidean(lab[0], lab[1]) > 30)
            }
        }
    }

    @Test fun colorsAreKeptAndDamageIsRepaired() {
        val own = listOf(0xFF000000.toInt(), 0xFF123456.toInt(), 0xFFABCDEF.toInt())
        Deck.change(own)
        assertEquals(own, Prefs.cards); assertEquals(own, Deck.cards.map { it.first })
        for (bad in listOf("", " ", "FF0000", "zz yy xx", "-1 -2 -3", "1FFFFFF 2FFFFFF", "null")) { save("cards", bad); assertEquals(bad, Deck.original, Prefs.cards) }
        save("cards", "FF0000 oops 00FF00"); assertEquals(listOf(Color.RED, Color.GREEN), Prefs.cards)
        save("cards", List(20) { "FF0000" }.joinToString(" ")); assertEquals(Deck.MOST, Prefs.cards.size)
        Deck.change(Deck.original); assertFalse(app.getSharedPreferences("prefs", 0).contains("cards"))
        assertNull(Prefs.card(5)); Prefs.card(5, -1); assertEquals(-1, Prefs.card(5)); Prefs.card(5, null); assertNull(Prefs.card(5))
    }

    @Test fun barSkipsWhatItDoesNotKnowAndFillsInOnVideos() {
        val photo = items.first { !it.video }; val video = items.first { it.video }
        fun bar(m: Media, most: Int = 5) = Acts.bar(m, most).map { it.key }
        assertEquals(listOf("share", "favorite", "edit", "delete"), bar(photo))
        assertEquals("A video can be edited too", listOf("share", "favorite", "edit", "delete"), bar(video))
        Prefs.bar = listOf("edit", "gone", "share", "share", "wallpaper", "move", "delete", "rename")
        assertEquals(listOf("edit", "share", "wallpaper", "move", "delete"), bar(photo))
        assertEquals("Nothing twice", listOf("edit", "share", "details", "move", "delete"), bar(video))
        assertEquals(4, bar(photo, 4).size)
        save("bar", "what is this"); assertEquals(Prefs.BAR, bar(photo))
        Prefs.bar = emptyList(); assertEquals(emptyList<String>(), bar(photo)); assertEquals(emptyList<String>(), bar(video))
    }

    /** Holds the finger down first, then drags. */
    private fun carry(v: View, from: View, to: View) {
        val t = SystemClock.uptimeMillis()
        fun send(what: Int, ms: Long, x: Float, y: Float) = MotionEvent.obtain(t, t + ms, what, x, y, 0).let { v.dispatchTouchEvent(it); it.recycle() }
        val x0 = from.left + from.width / 2f; val y0 = from.top + from.height / 2f
        val x1 = to.left + to.width / 2f; val y1 = to.top + to.height / 2f
        send(MotionEvent.ACTION_DOWN, 0, x0, y0)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(700))
        for (i in 1..8) send(MotionEvent.ACTION_MOVE, 700L + i * 16, x0 + (x1 - x0) * i / 8, y0 + (y1 - y0) * i / 8)
        send(MotionEvent.ACTION_UP, 900, x1, y1)
        Shots.settle(8)
    }

    @Test fun cardColorsScreen() {
        val a = open(CardsActivity::class.java)
        shot(a, "colors")
        val chips = Shots.find(a.window.decorView) { it is Shuffle } as Shuffle
        carry(chips, chips.getChildAt(0), chips.getChildAt(4))
        assertEquals(Deck.original.drop(1) + Deck.original[0], Prefs.cards)
        Shots.of(a.window.decorView, 1080, 2340)
        carry(chips, chips.getChildAt(1), chips.getChildAt(5)) // The plus stays last.
        assertEquals(6, chips.childCount); assertEquals("Add a color", chips.getChildAt(5).contentDescription)
        chips.getChildAt(1).performClick(); Shots.settle(2)
        press(sheet(), "Color #000000"); assertEquals(Color.BLACK, Prefs.cards[1])
        shot(a, "colors-sheet")
        press(sheet(), "Move earlier"); assertEquals(Color.BLACK, Prefs.cards[0])
        val own = Prefs.cards
        Shots.tap(a, "Sea"); assertEquals(Deck.sets[3].second, Prefs.cards)
        shot(a, "colors-undo")
        Shots.tap(a, "Undo"); assertEquals(own, Prefs.cards)
        repeat(3) { Shots.tap(a, "Add a color"); if (it == 0) shot(a, "colors-any"); press(sheet(), "Use this color") }
        assertEquals(8, Prefs.cards.size); assertEquals(8, chips.childCount)
        shot(a, "colors-eight")
        while (Prefs.cards.size > 2) { chips.getChildAt(0).performClick(); Shots.settle(1); press(sheet(), "Remove") }
        shot(a, "colors-two")
        chips.getChildAt(0).performClick()
        assertNull(Shots.find(sheet().window!!.decorView) { (it as? android.widget.TextView)?.text == "Remove" })
        sheet().dismiss()
        Shots.tap(a, "Forest"); shot(a, "colors-forest")
    }

    @Test @Config(qualifiers = "w320dp-h568dp-xhdpi") fun narrow() { small("narrow") }
    @Test fun bigLetters() { RuntimeEnvironment.setFontScale(1.8f); small("big") }
    @Test @Config(qualifiers = "w891dp-h411dp-land-420dpi") fun onItsSide() { small("side") }

    private fun small(name: String) {
        var a: Activity = open(CardsActivity::class.java); shot(a, "$name-colors")
        (Shots.find(a.window.decorView) { it is Shuffle } as Shuffle).getChildAt(1).performClick(); shot(a, "$name-sheet"); sheet().dismiss()
        Prefs.bar = listOf("wallpaper", "favorite", "original", "openwith", "delete")
        a = open(ButtonsActivity::class.java); shot(a, "$name-buttons")
        a = open(CoverActivity::class.java, Intent().putExtra("album", items[0].bucketId)); shot(a, "$name-cover")
        a = open(ViewerActivity::class.java, Intent().putExtra("source", "photos").putExtra("id", items[4].id)); Shots.settle(20); shot(a, "$name-viewer")
    }

    @Test fun buttonsScreen() {
        val a = open(ButtonsActivity::class.java)
        shot(a, "buttons")
        val bar = Shots.find(a.window.decorView) { it is Shuffle } as Shuffle
        carry(bar, bar.getChildAt(0), bar.getChildAt(4)) // Not past More.
        assertEquals(listOf("favorite", "edit", "delete", "share"), Prefs.bar)
        fun row(label: String) = Shots.find(a.window.decorView) { it.hasOnClickListeners() && it.stateDescription != null && Shots.find(it) { t -> (t as? android.widget.TextView)?.text == label } != null }!!
        row("Set as wallpaper").performClick(); assertEquals(5, Prefs.bar.size)
        row("Move").performClick(); assertEquals("Full", 5, Prefs.bar.size)
        shot(a, "buttons-full")
        row("Edit").performClick(); assertEquals(listOf("favorite", "delete", "share", "wallpaper"), Prefs.bar)
        Shots.settle(2); Shots.of(a.window.decorView, 1080, 2340)
        bar.getChildAt(1).performClick(); shot(a, "buttons-sheet"); press(sheet(), "Move later")
        assertEquals(listOf("favorite", "share", "delete", "wallpaper"), Prefs.bar)
        // The viewer picks it up when it comes back.
        val v = open(ViewerActivity::class.java, Intent().putExtra("source", "photos").putExtra("id", items[4].id))
        open.last().pause(); Prefs.bar = listOf("rename"); open.last().resume()
        assertTrue(Shots.find(v.window.decorView) { it.contentDescription == "Rename" } != null)
        Prefs.bar = Prefs.BAR
    }

    @Test fun coversAndAlbumColors() {
        val a = open(MainActivity::class.java)
        Shots.of(a.window.decorView, 1080, 2340); Shots.tap(a, "Albums"); Shots.settle()
        val album = Library.albums.first { it.name == "Pets" }
        a.albumMenu(album); shot(a, "album-menu"); press(sheet(), "Change cover")
        assertEquals(CoverActivity::class.java.name, shadowOf(a).nextStartedActivity.component!!.className)
        val pick = album.items[7]
        var c = open(CoverActivity::class.java, Intent().putExtra("album", album.id))
        var g = Shots.find(c.window.decorView) { it is MediaGrid } as MediaGrid
        assertNull(Shots.find(c.window.decorView) { (it as? android.widget.TextView)?.text == "Automatic cover" })
        g.onOpen(pick)
        assertTrue(c.isFinishing); assertEquals(pick.id, Prefs.cover(album.id))
        val albums = Shots.find(a.window.decorView) { it is AlbumsView } as AlbumsView
        Shots.settle(3); albums.to(1400); shot(a, "album-cover")
        c = open(CoverActivity::class.java, Intent().putExtra("album", album.id))
        shot(c, "cover")
        // Holding a photo picks it too, instead of starting a selection.
        g = Shots.find(c.window.decorView) { it is MediaGrid } as MediaGrid
        val box = Rect(); @Suppress("DEPRECATION") g.accessibilityNodeProvider!!.createAccessibilityNodeInfo(1)!!.getBoundsInParent(box)
        val t = SystemClock.uptimeMillis()
        g.dispatchTouchEvent(MotionEvent.obtain(t, t, MotionEvent.ACTION_DOWN, box.exactCenterX(), box.exactCenterY(), 0))
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(700))
        assertFalse(g.picking); assertEquals(album.items[1].id, Prefs.cover(album.id))
        c = open(CoverActivity::class.java, Intent().putExtra("album", album.id)); Shots.of(c.window.decorView, 1080, 2340)
        Shots.tap(c, "Automatic cover"); assertEquals(-1L, Prefs.cover(album.id))
        // A cover that was deleted is just not there any more.
        Prefs.cover(album.id, 999_999); Library.changed(); shot(a, "album-gone")
        Prefs.cover(album.id, -1)
        a.albumMenu(album); press(sheet(), "Card color"); press(sheet(), "Color #8E4FD0"); shot(a, "album-color-sheet")
        assertEquals(0xFF8E4FD0.toInt(), Prefs.card(album.id)); sheet().dismiss()
        shot(a, "album-color")
        a.settings(); shot(a, "settings"); sheet().dismiss()
        Shots.tap(a, "Photos"); Deck.change(Deck.sets[1].second)
        shot(a, "photos-sunset")
    }
}
