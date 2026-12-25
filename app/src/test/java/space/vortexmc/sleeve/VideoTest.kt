package space.vortexmc.sleeve

import android.app.AlertDialog
import android.app.Application
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.ProviderInfo
import android.content.pm.ResolveInfo
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Bundle
import android.widget.EditText
import android.widget.TextView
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
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowContentResolver
import org.robolectric.shadows.ShadowDialog
import org.robolectric.shadows.ShadowMediaExtractor
import org.robolectric.shadows.ShadowMediaMetadataRetriever
import org.robolectric.shadows.util.DataSource
import java.io.File

/** What the phone's own encoders make of it can't be tested here. This is about the screen and the sums. */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w411dp-h891dp-420dpi")
class VideoTest {
    private val app = ApplicationProvider.getApplicationContext<Application>()
    private lateinit var shelf: Shelf
    private lateinit var c: ActivityController<VideoActivity>
    private lateinit var a: VideoActivity
    private val reel get() = Shots.find(a.window.decorView) { it is Reel }!! as Reel
    private val over get() = Shots.find(a.window.decorView) { it is Over }!! as Over
    private val span get() = Shots.find(a.window.decorView) { it is Span }!! as Span

    @Before fun setUp() {
        Fonts.init(app)
        shelf = Shelf(File(app.cacheDir, "shelf").apply { deleteRecursively(); mkdirs() })
        shelf.attachInfo(app, ProviderInfo().apply { authority = "media" })
        ShadowContentResolver.registerProviderInternal("media", shelf)
        Actions.unsaid = null
    }
    @After fun tearDown() { if (::c.isInitialized) c.close(); Actions.unsaid = null }

    private fun video(w: Int = 1920, h: Int = 1080, turned: Int = 0, sound: Boolean = true, bits: Int = 16_000_000): Media {
        val m = shelf.add(5, "VID_5.mp4", Shots.sample(64, 64)).copy(duration = 12_000)
        val at = DataSource.toDataSource(app, m.uri)
        for ((k, v) in mapOf(
            MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH to w, MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT to h,
            MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION to turned, MediaMetadataRetriever.METADATA_KEY_DURATION to 12_000,
        )) ShadowMediaMetadataRetriever.addMetadata(at, k, "$v")
        val up = if (turned % 180 != 0) h to w else w to h
        val picture = Shots.sample(up.first, up.second)
        ShadowMediaMetadataRetriever.addFrame(at, 0, picture)
        for (i in 0..12_000) ShadowMediaMetadataRetriever.addFrame(at, i * 1000L, picture)
        val k = app.dp(64) / minOf(w, h).toFloat()
        val tiny = Bitmap.createScaledBitmap(picture, (up.first * k).toInt(), (up.second * k).toInt(), true)
        for (i in 0 until 24) ShadowMediaMetadataRetriever.addScaledFrame(at, 12_000_000L * (2 * i + 1) / 48, tiny.width, tiny.height, tiny)
        ShadowMediaExtractor.addTrack(at, MediaFormat.createVideoFormat("video/avc", w, h).apply { setInteger(MediaFormat.KEY_BIT_RATE, bits); setInteger(MediaFormat.KEY_FRAME_RATE, 30) }, ByteArray(8))
        if (sound) ShadowMediaExtractor.addTrack(at, MediaFormat.createAudioFormat("audio/mp4a-latm", 48000, 2).apply { setInteger(MediaFormat.KEY_BIT_RATE, 192_000) }, ByteArray(8))
        return m
    }
    private fun start(m: Media, state: Bundle? = null) {
        Library::class.java.getDeclaredField("all").apply { isAccessible = true }.set(null, listOf(m))
        c = Robolectric.buildActivity(VideoActivity::class.java, Intent().putExtra("id", m.id))
        a = (if (state == null) c.setup() else c.setup(state)).get()
        repeat(100) { if (a.source == null) Shots.settle(1) }
        look()
    }
    private fun look() = Shots.of(a.window.decorView, 1080, 2340)
    private fun save() = Shots.find(a.window.decorView) { (it as? TextView)?.text == "Save" }!!

    private val ten = Film(listOf(Piece(0, 10_000)))

    @Test fun cutting() {
        assertEquals(0 to 4000L, ten.at(4000))
        assertNull("Too close to the end", ten.split(300)); assertNull(ten.split(9_700))
        val f = ten.split(4000)!!.split(6000)!!
        assertEquals(listOf(Piece(0, 4000), Piece(4000, 6000), Piece(6000, 10_000)), f.pieces)
        val g = f.without(1)
        assertEquals(8000, g.total); assertEquals(1 to 6500L, g.at(4500)); assertEquals(1 to 10_000L, g.at(99_999))
        // An end can go out again, but not into the piece beside it.
        assertEquals(Piece(4000, 10_000), g.pull(1, true, 100, 10_000).pieces[1])
        assertEquals(Piece(0, 6000), g.pull(0, false, 9000, 10_000).pieces[0])
        assertEquals("Never too short", Piece(9500, 10_000), g.pull(1, true, 9_990, 10_000).pieces[1])
        assertEquals("Nor beyond the video", Piece(6000, 10_000), g.pull(1, false, 12_000, 10_000).pieces[1])
        // The words stay inside what is left.
        val w = f.copy(caption = Caption("Hi", 0.5f, 0.5f, 7000, 10_000))
        assertEquals(7000L to 8000L, w.without(1).caption!!.let { it.from to it.to })
        assertEquals(1500L to 2000L, w.without(0).without(1).caption!!.let { it.from to it.to })
        assertEquals("1:02.3", Film.time(62_340))
    }

    @Test fun sizesAndWhatIsMadeAgain() {
        val s = Source(1920, 1080, 10_000, 20_000_000, "video/avc", 16_000_000, 30f, true, 128_000, false)
        assertFalse(s.redo(ten)); assertEquals(20_000_000, s.bytes(ten))
        assertFalse("Only the sound changes", s.redo(ten.copy(mute = true)))
        assertTrue(s.redo(ten.copy(small = true)))
        assertTrue(s.bytes(ten.copy(small = true)) in 11_000_000..13_000_000)
        assertFalse("Empty words", s.redo(ten.copy(caption = Caption(" ", 0f, 0f, 0, 1000))))
        val r = s.crop(Shape(left = 0.1003f, right = 0.90013f, top = 0.2222f, bottom = 0.7777f))
        assertTrue(listOf(r.left, r.top, r.width(), r.height()).all { it % 2 == 0 })
        val odd = Source(1279, 719, 10_000, 1, "video/avc", 1, 30f, false, 0, false).crop(Shape(left = 0.5f))
        assertTrue(odd.right <= 1279 && odd.bottom <= 719 && odd.width() % 2 == 0 && odd.height() % 2 == 0)
        assertTrue(s.canShrink); assertFalse(Source(1920, 1080, 10_000, 1, "video/avc", 1_500_000, 30f, true, 0, false).canShrink)
    }

    @Test fun wordsStayInThePicture() {
        val s = Source(1920, 1080, 10_000, 1, "video/avc", 1, 30f, false, 0, false)
        for (shape in listOf(Shape(), Shape(left = 0.3f, right = 0.6f))) for (text in listOf("Hi", "A much longer line of words that needs more than one row.")) {
            val l = Lettering(s, shape, text)
            for ((x, y) in listOf(0f to 0f, 1f to 1f, 0.5f to 0.5f)) {
                val (px, py) = l.place(x, y)
                val b = Bitmap.createBitmap(1920, 1080, Bitmap.Config.ARGB_8888).also { l.draw(Canvas(it), Caption(text, px, py, 0, 1)) }
                val r = s.crop(shape); var inside = 0
                for (i in 0 until 1920 step 2) for (j in 0 until 1080 step 2) if (b.getPixel(i, j) == Color.WHITE) { assertTrue("$text at $i, $j", r.contains(i, j)); inside++ }
                assertTrue(inside > 50)
            }
        }
    }

    @Test fun theWholeScreen() {
        start(video())
        assertFalse("Nothing to save yet", save().isEnabled); assertEquals(1080, a.source!!.height)
        Shots.settle(30); Shots.screen(a, "video-cut")

        // Two cuts and the middle taken out.
        val y = reel.height / 2f; val side = reel.dp(26).toFloat(); val wide = reel.width - 2 * side
        fun tap(part: Float) { Shots.drag(reel, side + wide * part, y, side + wide * part, y); Shots.settle(1); look() }
        tap(0.25f); assertEquals(3000f, a.time.toFloat(), 60f); Shots.tap(a, "Split here"); look()
        tap(0.5f); Shots.tap(a, "Split here"); look()
        assertEquals(3, a.film.pieces.size); tap(0.4f); assertEquals(1, a.chosen); Shots.screen(a, "video-pieces")
        Shots.tap(a, "Delete part"); look()
        assertEquals(9000f, a.film.total.toFloat(), 150f); assertTrue(save().isEnabled)

        // The end pulled inwards by a third, then all of it taken back.
        a.pick(1); look()
        val end = reel.width - reel.dp(16).toFloat()
        Shots.drag(reel, end, y, end - 20, y, end - 20 - wide / 3, y)
        assertEquals(6000f, a.film.total.toFloat(), 200f); look(); Shots.screen(a, "video-trimmed")
        val cut = a.film
        repeat(4) { Shots.tap(a, "Undo") }
        assertEquals(listOf(Piece(0, 12_000)), a.film.pieces); assertFalse(save().isEnabled)
        assertTrue(cut != a.film)

        // Crop: a shape, then a corner.
        Shots.tap(a, "Crop"); Shots.tap(a, "9:16"); look(); Shots.screen(a, "video-crop")
        a.source!!.crop(a.film.shape).let { assertEquals(9 / 16f, it.width() / it.height().toFloat(), 0.01f); assertEquals(1080, it.height()) }
        val f = over.frame; val s = a.film.shape
        Shots.drag(over, f.left + s.right * f.width(), f.bottom, f.left + s.right * f.width() - 40, f.bottom - 70, f.left + s.right * f.width() - 60, f.bottom - 110)
        assertTrue(a.film.shape.bottom < 0.9f); assertEquals(9 / 16f, a.source!!.crop(a.film.shape).let { it.width() / it.height().toFloat() }, 0.02f)

        // Words: written, moved, and shown for longer.
        Shots.tap(a, "Text"); Shots.tap(a, "Add text")
        (Shots.find(a.window.decorView) { it is EditText } as EditText).setText("At the lake"); look()
        assertEquals("At the lake", a.film.caption!!.text)
        val was = a.film.caption!!; val g = over.frame
        Shots.drag(over, g.left + was.x * g.width(), g.top + was.y * g.height(), g.left + was.x * g.width(), g.top + (was.y + 0.1f) * g.height(), g.left + was.x * g.width(), g.top + (was.y + 0.2f) * g.height())
        assertTrue(a.film.caption!!.y > was.y + 0.1f)
        val b = span.dp(26) + (span.width - 2f * span.dp(26)) * was.to / a.film.total
        Shots.drag(span, b - 5, 40f, b + 95, 40f); assertTrue(a.film.caption!!.to > was.to + 500); look(); Shots.screen(a, "video-text")

        Shots.tap(a, "Compress"); look(); Shots.screen(a, "video-compress")
        Shots.tap(a, "Music"); Shots.tap(a, "Mute video"); assertTrue(a.film.mute); look(); Shots.screen(a, "video-music")
        a.onBackPressedDispatcher.onBackPressed(); assertFalse("Asks first", a.isFinishing)
    }

    @Test fun musicFromAFile() {
        start(video(turned = 90))
        assertEquals(1080 to 1920, a.source!!.let { it.width to it.height })
        val song = Uri.parse("content://media/external/audio/9")
        val at = DataSource.toDataSource(app, song)
        ShadowMediaMetadataRetriever.addMetadata(at, MediaMetadataRetriever.METADATA_KEY_DURATION, "180000"); ShadowMediaMetadataRetriever.addMetadata(at, MediaMetadataRetriever.METADATA_KEY_HAS_AUDIO, "yes")
        Shots.tap(a, "Music"); Shots.tap(a, "Choose music")
        val ask = shadowOf(a).nextStartedActivityForResult
        assertEquals(Intent.ACTION_OPEN_DOCUMENT, ask.intent.action)
        shadowOf(a).receiveResult(ask.intent, android.app.Activity.RESULT_OK, Intent().setData(song))
        repeat(50) { if (a.film.music == null) Shots.settle(1) }
        assertEquals(180_000L, a.film.music!!.length)
        look(); Shots.screen(a, "video-song")
        Shots.tap(a, "Remove music"); assertNull(a.film.music)
        Shots.tap(a, "Undo"); assertEquals(song.toString(), a.film.music!!.uri)
    }

    @Test fun comesBackAfterAndroidClosedIt() {
        val m = video(sound = false); start(m)
        a.change(3000); Shots.tap(a, "Crop"); Shots.tap(a, "1:1")
        val film = a.film; val out = Bundle(); c.saveInstanceState(out); c.pause().stop().destroy()
        start(m, out)
        assertEquals(film, a.film); Shots.tap(a, "Undo"); Shots.tap(a, "Undo"); assertEquals(1, a.film.pieces.size)
        Shots.tap(a, "Music"); assertFalse("It has no sound", Shots.find(a.window.decorView) { it.contentDescription == "Mute video" }!!.isEnabled)
    }
    private fun VideoActivity.change(t: Long) { seek(t, true); Shots.tap(this, "Split here"); assertEquals(2, film.pieces.size) }

    @Test fun savesWhatIsSeenAsAPhoto() {
        start(video())
        Shots.tap(a, "Crop"); Shots.tap(a, "1:1"); Shots.tap(a, "Cut"); a.seek(2000, true)
        Shots.tap(a, "Save frame")
        repeat(100) { if (shelf.names.isEmpty()) Shots.settle(1) }
        val (id, row) = shelf.names.entries.single(); Shots.settle(5)
        assertEquals("DCIM/Camera/", row.getAsString("relative_path"))
        val made = android.graphics.BitmapFactory.decodeFile(shelf.files[id]!!.path)
        assertEquals(1080 to 1080, made.width to made.height)
    }

    @Test fun notAVideo() {
        val m = shelf.add(8, "VID_8.mp4", Shots.sample(64, 64)).copy(duration = 5000)
        Library::class.java.getDeclaredField("all").apply { isAccessible = true }.set(null, listOf(m))
        c = Robolectric.buildActivity(VideoActivity::class.java, Intent().putExtra("id", 8L)); a = c.setup().get()
        Shots.settle(8); look()
        assertTrue(Shots.find(a.window.decorView) { (it as? TextView)?.text == "This phone can't open this video" } != null); assertFalse(save().isEnabled)
    }

    @Test fun vidSizeOrItsPage() {
        val m = video(); start(m)
        Shots.tap(a, "Compress"); Shots.tap(a, "Compress more in VidSize")
        // Not installed: said in plain words, and nothing opens until asked.
        assertNull(shadowOf(a).nextStartedActivity)
        val asked = ShadowDialog.getLatestDialog() as AlertDialog
        assertEquals("Get VidSize", asked.getButton(AlertDialog.BUTTON_POSITIVE).text.toString())
        asked.getButton(AlertDialog.BUTTON_POSITIVE).performClick(); Shots.settle(2)
        shadowOf(a).nextStartedActivity.let { assertEquals(VidSize.PAGE, it.dataString); assertEquals(Intent.ACTION_VIEW, it.action) }
    }

    @Test fun severalVideosGoToVidSizeAndLockedOnesStay() {
        val m = video(); start(m)
        shadowOf(a.packageManager).addResolveInfoForIntent(
            Intent(Intent.ACTION_SEND_MULTIPLE).setPackage(VidSize.APP).setType("video/*"),
            ResolveInfo().apply { activityInfo = ActivityInfo().apply { packageName = VidSize.APP; name = "${VidSize.APP}.MainActivity" } },
        )
        val hidden = m.copy(id = 99, volume = Media.LOCKED)
        assertFalse(Acts["vidsize"]!!.on(listOf(m, hidden)))
        VidSize.open(a, listOf(m, m.copy(id = 9), hidden))
        val sent = shadowOf(a).nextStartedActivity
        assertEquals(Intent.ACTION_SEND_MULTIPLE, sent.action); assertEquals(VidSize.APP, sent.`package`)
        assertEquals(listOf(m.uri, m.copy(id = 9).uri), sent.getParcelableArrayListExtra(Intent.EXTRA_STREAM, Uri::class.java))
        assertTrue(sent.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION != 0)
    }
}
