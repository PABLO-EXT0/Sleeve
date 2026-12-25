package space.vortexmc.sleeve

import android.Manifest
import android.app.Activity
import android.app.Application
import android.app.PendingIntent
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Intent
import android.content.pm.ProviderInfo
import android.database.Cursor
import android.graphics.Bitmap
import android.net.Uri
import android.os.Bundle
import android.os.Looper
import android.view.View
import android.view.WindowManager.LayoutParams.FLAG_SECURE
import android.widget.EditText
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import org.junit.After
import org.junit.Assert.assertArrayEquals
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
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowContentResolver
import org.robolectric.shadows.ShadowDialog
import java.io.ByteArrayOutputStream
import java.io.File
import java.time.Duration

/** The locked album as a user sees it, with stand-ins for the phone's gallery and secure hardware. */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w411dp-h891dp-420dpi")
class LockedScreenTest {
    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val gallery = TestGallery()
    private val open = ArrayList<ActivityController<*>>()
    private lateinit var c: ActivityController<LockedActivity>
    private lateinit var a: Activity
    private var allowed = false
    private val away get() = File(app.cacheDir, "shared/Documents/Sleeve locked album")

    /** Answers when Android is asked for its question about deleting. */
    class Question : ContentProvider() {
        override fun onCreate() = true
        override fun call(method: String, arg: String?, extras: Bundle?) = Bundle().apply { putParcelable("result", PendingIntent.getActivity(context, 0, Intent("delete"), PendingIntent.FLAG_IMMUTABLE)) }
        override fun query(uri: Uri, p: Array<String>?, s: String?, a: Array<String>?, o: String?): Cursor? = null
        override fun getType(uri: Uri): String? = null
        override fun insert(uri: Uri, v: ContentValues?): Uri? = null
        override fun delete(uri: Uri, s: String?, a: Array<String>?) = 0
        override fun update(uri: Uri, v: ContentValues?, s: String?, a: Array<String>?) = 0
    }

    @Before fun setUp() {
        ShadowContentResolver.registerProviderInternal("media", Question().apply { attachInfo(app, ProviderInfo().apply { authority = "media" }) })
        LockedKeys.LEAST = 1000; LockedKeys.COST = 1 shl 4; LockedKeys.owner = null
        File(app.filesDir, "locked").deleteRecursively()
        away.deleteRecursively()
        File(app.cacheDir, "media").deleteRecursively()
        Locked.away = away; Locked.allowed = { allowed }; Locked.media = { File(app.cacheDir, "media") }
        Locked.phone = TestPhone(); Locked.gallery = gallery; Locked.prepare()
        shadowOf(app).grantPermissions(Manifest.permission.ACCESS_MEDIA_LOCATION)
        for ((k, v) in listOf("all" to emptyList<Any>(), "loaded" to true)) Library::class.java.getDeclaredField(k).apply { isAccessible = true }.set(Library, v)
        Shots.sample(10, 10)
    }
    @After fun tearDown() { LockedKeys.owner = null; open.forEach { it.close() }; Locked.lock() }

    private fun jpeg(w: Int, h: Int) = ByteArrayOutputStream().also { Shots.sample(w, h).compress(Bitmap.CompressFormat.JPEG, 90, it) }.toByteArray()

    private fun start(i: Intent = Intent()) {
        c = Robolectric.buildActivity(LockedActivity::class.java, i).also { open += it }
        a = c.setup().get()
        lay()
    }
    private fun lay() { Shots.of(a.window.decorView, 1080, 2340); calm() }
    private fun calm() { repeat(3) { Locked.worker.submit {}.get(); shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(400)) }; Shots.settle(2) }
    private fun shot(name: String) = Shots.screen(a, "locked-$name")
    private fun type(pin: String, ok: Boolean = true) { pin.forEach { Shots.tap(a, "$it") }; if (ok) { Shots.tap(a, "OK"); calm() } }
    private fun says(t: String) = Shots.find(a.window.decorView) { it.isShown && (it as? TextView)?.text?.contains(t) == true } != null
    private fun sheet(name: String? = null, tap: String? = null) {
        val d = ShadowDialog.getLatestDialog()
        assertTrue(d.isShowing && d.window!!.attributes.flags and FLAG_SECURE != 0)
        val v = d.window!!.decorView
        if (name != null) Shots.save(Shots.of(v, 1080, 1000), "locked-$name")
        if (tap != null) { var t: View? = Shots.find(v) { (it as? TextView)?.text?.toString() == tap }; while (t != null && !t.hasOnClickListeners()) t = t.parent as? View; t!!.performClick(); calm() }
    }
    private fun answer(code: Int) { (a as LockedActivity).activityResultRegistry.dispatchResult(shadowOf(a).lastIntentSenderRequest.requestCode, code, null); calm() }
    private fun away() { c.pause().stop(); calm() }
    private fun back() { c.restart().start().resume(); calm() }

    private fun setUpAlbum() {
        start(); shot("explain")
        Shots.tap(a, "Choose a PIN"); type("12345", false); shot("choose"); type("6"); shot("repeat")
        type("123457"); shot("different"); assertTrue(says("different"))
        type("123456"); type("123456")
        assertTrue(Locked.open)
    }

    @Test fun fromTheFirstTimeToMovingOutAgain() {
        setUpAlbum(); shot("empty")
        assertTrue(a.window.attributes.flags and FLAG_SECURE != 0)

        val m = (1L..5L).map { i -> jpeg(if (i % 2 == 0L) 900 else 1200, 1200).let { gallery.picture = it; gallery.put(i, it) } }
        Locked.store!!.run { arrive(m.map { add(it) {} }); m.forEach { gallery.items.remove(it.uri.toString()) }; settle(false) }
        Locked.refresh(); lay(); shot("grid")
        assertEquals(5, Library.source(Locked.KEY).size)
        assertTrue(Library.source("photos").isEmpty() && Library.source("search:IMG").isEmpty())

        Shots.tap(a, "Options"); sheet("options"); ShadowDialog.getLatestDialog().dismiss()
        val grid = Shots.find(a.window.decorView) { it is MediaGrid } as MediaGrid
        grid.pick(Locked.items.take(2).map { it.id }, true); calm(); shot("select")
        Shots.tap(a, "Delete"); sheet("delete")

        // Leaving while a question is up: it goes away, and so does everything behind the gate.
        away()
        assertFalse("still open", Locked.open); assertFalse("question", ShadowDialog.getLatestDialog().isShowing); assertTrue(grid.rows.items.isEmpty())
        assertNull(Thumbs.peek(m[0].copy(id = -5)))
        back(); shot("enter")
        type("000000"); shot("wrong"); assertFalse(Locked.open)
        Shots.tap(a, "Forgot your PIN?"); sheet("forgot"); ShadowDialog.getLatestDialog().dismiss()
        type("123456"); assertTrue(Locked.open); lay()
        assertEquals(5, grid.rows.items.size)

        grid.pick(Locked.items.take(2).map { it.id }, true); calm()
        Shots.tap(a, "Move out"); calm(); shot("out")
        assertEquals(2, gallery.items.size); assertEquals(3, Locked.items.size); assertEquals(3, grid.rows.items.size)
        a.finish(); assertFalse(Locked.open)
    }

    @Test fun closingTheAlbumAsksForNothing() {
        setUpAlbum()
        a.finish(); calm()
        assertFalse(Locked.open)
        assertFalse(says("Enter your PIN"))
    }

    /** The system's back gesture can close the screen without finish() being called first. */
    @Test fun leavingTheAppStillAsksOnTheWayBack() {
        setUpAlbum()
        away(); back()
        assertFalse(Locked.open)
        assertTrue(says("Enter your PIN"))
    }

    @Test fun itStaysAfterReinstalling() {
        setUpAlbum()
        val bytes = jpeg(1200, 900)
        val m = gallery.put(1, bytes)
        Locked.store!!.run { arrive(listOf(add(m) {})); gallery.items.clear(); settle(false) }
        Locked.refresh(); lay()
        Shots.tap(a, "Options"); sheet("options-keep", tap = "Keep after reinstalling"); sheet("keep-explain", tap = "Keep them")
        // Android's settings. Leaving for them locks the album.
        assertEquals("package:${app.packageName}", shadowOf(a).nextStartedActivity.dataString)
        away(); allowed = true; back()
        assertFalse(Locked.open)
        type("123456"); assertTrue(Locked.open); lay()
        sheet("keep-again", tap = "Keep them"); shot("keep-pin"); type("123456")
        repeat(10) { calm() }
        assertTrue(Locked.kept); assertTrue(Locked.open); assertEquals(1, Locked.items.size)
        assertEquals(1, File(away, "items").list()!!.size)
        shot("kept")
        Shots.tap(a, "Options"); sheet("options-kept"); ShadowDialog.getLatestDialog().dismiss()

        // Removed and installed again: nothing inside the app, no phone key, no access yet.
        a.finish(); calm(); c.close()
        File(app.filesDir, "locked").deleteRecursively()
        allowed = false; Locked.phone = TestPhone(); Locked.prepare()
        start(); shot("new-install")
        Shots.tap(a, "I had a locked album before")
        assertNotNull(shadowOf(a).nextStartedActivity)
        away(); allowed = true; back()
        shot("found"); type("123456")
        assertTrue(Locked.open); assertEquals(1, Locked.items.size)
        assertArrayEquals(bytes, Locked.store!!.run { open(entries[0]).use { it.all() } })

        // And back inside the app.
        lay(); Shots.tap(a, "Options"); sheet(tap = "Stays after reinstalling"); sheet("kept-info", tap = "Keep inside Sleeve again")
        repeat(10) { calm() }
        assertFalse(Locked.kept); assertFalse(away.exists()); assertEquals(1, Locked.items.size)
    }

    @Test fun theOwnerHelpsWithAForgottenPin() {
        val owner = TestOwner()
        setUpAlbum(); a.finish(); calm(); c.close()
        // An album from before there was help gets it the next time it is opened.
        LockedKeys.owner = Owner(owner.public)
        start(); Shots.tap(a, "Forgot your PIN?"); sheet("forgot-early"); ShadowDialog.getLatestDialog().dismiss()
        type("123456"); shot("help-added"); assertTrue(says("can now help"))
        Shots.tap(a, "More"); sheet("help"); ShadowDialog.getLatestDialog().dismiss()
        away(); back()
        repeat(5) { type("999999") }; assertTrue(says("Try again in 0:"))

        Shots.tap(a, "Forgot your PIN?"); sheet(tap = "Ask on GitHub")
        repeat(20) { if (shadowOf(a).peekNextStartedActivity() == null) Shots.settle(1) }
        assertEquals(Owner.PAGE, shadowOf(a).nextStartedActivity.dataString)
        val copied = app.getSystemService(android.content.ClipboardManager::class.java).primaryClip!!.getItemAt(0).text.toString()
        assertTrue(copied.contains(Owner.START))
        Shots.tap(a, "Forgot your PIN?"); sheet("forgot-help", tap = "Send a request")
        val sent = shadowOf(a).nextStartedActivity.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)!!.getStringExtra(Intent.EXTRA_TEXT)!!
        away(); back()
        Shots.tap(a, "Forgot your PIN?"); sheet(tap = "Enter the code"); shot("code")
        fun code(t: String) { (Shots.find(a.window.decorView) { it is EditText && it.isShown } as EditText).setText(t); shot("code-typed"); Shots.tap(a, "OK"); calm() }
        code(TestOwner().answer(sent)); shot("code-wrong"); assertTrue(says("doesn't fit")); assertFalse(Locked.open)
        // Backing out leads to the PIN, and its wait is still there.
        Shots.tap(a, "Back"); calm(); assertTrue(says("Try again in"))
        Shots.tap(a, "Forgot your PIN?"); sheet(tap = "Enter the code")
        code(owner.answer(sent)); assertTrue(says("Choose a PIN")); assertFalse("Not before there is a new PIN", Locked.open)
        type("2468"); type("2468"); assertTrue(Locked.open)
        away(); back(); type("123456"); assertFalse(Locked.open); type("2468"); assertTrue(Locked.open)
        Shots.tap(a, "Options"); sheet("options-help", tap = "If you forget your PIN"); assertTrue(ShadowDialog.getLatestDialog().isShowing)
    }

    @Test fun theFirstTimeSaysThatTheOwnerCanHelp() {
        LockedKeys.owner = Owner(TestOwner().public)
        start(); shot("explain-help"); assertTrue(says("the owner of this app can help")); assertFalse(says("or you forget the PIN"))
        Shots.save(Shots.of(a.window.decorView, 1080, 1700), "locked-explain-help-short")
    }

    @Test fun waitsAfterFiveWrongPins() {
        setUpAlbum(); away(); back()
        repeat(5) { type("999999") }
        shot("wait"); assertTrue(says("Try again in 0:"))
        type("123456"); assertFalse(Locked.open)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(31)); calm()
        type("123456"); assertTrue(Locked.open)
        // Changing it needs the old one first.
        Shots.tap(a, "Options"); sheet(tap = "Change PIN"); shot("change"); type("123456")
        Shots.tap(a, "Use a password"); calm(); shot("password")
        Shots.tap(a, "Back"); assertFalse(says("Choose a password"))
    }

    @Test fun movesInFromAnotherScreen() {
        setUpAlbum(); a.finish(); calm(); c.close()
        val bytes = jpeg(1200, 900)
        val m = gallery.put(1, bytes)
        var told = 0
        val from = Robolectric.buildActivity(EditorActivity::class.java, Intent().putExtra("id", 1L)).also { open += it }.setup().get()
        LockedActivity.intake = LockedActivity.Intake(from, listOf(m)) { told++ }
        start(Intent().putExtra("intake", true)); shot("bring")
        assertTrue(says("to move this here"))
        type("123456")
        // Android's question. This time the answer is no.
        answer(Activity.RESULT_CANCELED)
        assertTrue(a.isFinishing); assertEquals(0, told); assertEquals(1, gallery.items.size)
        assertEquals(0, File(app.filesDir, "locked/items").list()!!.size)
        c.close()
        LockedActivity.intake = LockedActivity.Intake(from, listOf(m)) { told++ }
        start(Intent().putExtra("intake", true)); type("123456")
        answer(Activity.RESULT_OK)
        // One question is all: the original went as soon as its copy was there.
        assertEquals(1, told); assertFalse(Locked.open); assertTrue(gallery.items.isEmpty()); assertNotNull(File(app.filesDir, "locked/items").list()!!.single())
    }

    @Test fun asksAboutDeletingWhenAndroidWontLetTheOriginalGo() {
        setUpAlbum(); a.finish(); calm(); c.close()
        val m = gallery.put(1, jpeg(1200, 900))
        gallery.guarded = true
        var told = 0
        val from = Robolectric.buildActivity(EditorActivity::class.java, Intent().putExtra("id", 1L)).also { open += it }.setup().get()
        LockedActivity.intake = LockedActivity.Intake(from, listOf(m)) { told++ }
        start(Intent().putExtra("intake", true)); type("123456")
        answer(Activity.RESULT_OK)
        assertFalse(a.isFinishing); assertEquals(1, gallery.items.size)
        gallery.items.clear() // Android deletes it.
        answer(Activity.RESULT_OK)
        assertEquals(1, told); assertNotNull(File(app.filesDir, "locked/items").list()!!.single())
    }

    @Test fun whatAnotherAppSendsMovesInAfterThePin() {
        setUpAlbum(); a.finish(); calm(); c.close()
        ShadowContentResolver.registerProviderInternal("other.app.files", HandoverTest.Sender().apply { attachInfo(app, ProviderInfo().apply { authority = "other.app.files" }) })
        File(app.cacheDir, "sent-a.jpg").writeBytes(jpeg(900, 600))
        val from = Robolectric.buildActivity(ButtonsActivity::class.java).also { open += it }.setup().get()
        var said: String? = null
        val sent = Incoming.of(app, Uri.parse("content://other.app.files/a.jpg"))!!
        LockedActivity.intake = LockedActivity.Intake(from, emptyList(), listOf(sent), { said = it }) {}
        start(Intent(app, LockedActivity::class.java).putExtra("intake", true)); shot("received-pin")
        type("123456"); repeat(5) { calm() }
        assertEquals("Moved to Locked. The app that sent it may still have its own copy.", said)
        assertTrue(a.isFinishing)
        assertEquals(1, File(app.filesDir, "locked/items").list()!!.size)
    }

    /** Backing out at the PIN tells the sender's side too. */
    @Test fun backingOutAtThePinSaysNothingMoved() {
        setUpAlbum(); a.finish(); calm(); c.close()
        val from = Robolectric.buildActivity(ButtonsActivity::class.java).also { open += it }.setup().get()
        var said: String? = null
        LockedActivity.intake = LockedActivity.Intake(from, emptyList(), listOf(Incoming(Uri.parse("content://other.app.files/a.jpg"), "a.jpg", "image/jpeg", 5)), { said = it }) {}
        start(Intent(app, LockedActivity::class.java).putExtra("intake", true))
        a.finish(); calm()
        assertEquals("Nothing was moved.", said)
    }

    @Test fun asksForAllFilesAccessBeforeLockingABigVideo() {
        setUpAlbum(); a.finish(); calm(); c.close()
        val m = gallery.put(1, ByteArray(10), "VID_1.mp4", true).copy(size = 500_000_000)
        val from = Robolectric.buildActivity(EditorActivity::class.java, Intent().putExtra("id", 1L)).also { open += it }.setup().get()
        from.lock(listOf(m)) {}
        shadowOf(Looper.getMainLooper()).idle()
        val v = ShadowDialog.getLatestDialog().window!!.decorView
        Shots.save(Shots.of(v, 1080, 1100), "locked-instant")
        assertNull(shadowOf(app).nextStartedActivity)
    }

    @Test fun stoppingPartWayLeavesEachOneInTheGalleryOrInLocked() {
        setUpAlbum(); a.finish(); calm(); c.close()
        val m = (1L..3L).map { gallery.put(it, jpeg(1200, 900)) }
        val from = Robolectric.buildActivity(EditorActivity::class.java, Intent().putExtra("id", 1L)).also { open += it }.setup().get()
        // Stop is pressed while the third one is being copied.
        gallery.reading = { uri -> if (uri == m[2].uri.toString()) Locked.job!!.stop = true }
        LockedActivity.intake = LockedActivity.Intake(from, m) {}
        start(Intent().putExtra("intake", true)); type("123456")
        answer(Activity.RESULT_OK)
        val kept = File(app.filesDir, "locked/items").list()!!.size
        assertEquals(3, gallery.items.size + kept)
        assertTrue(File(app.filesDir, "locked/previews").list()!!.size <= kept)
    }

    @Test fun aLightVideoIsMarkedAndCanBeFullyProtected() {
        setUpAlbum()
        val source = File(app.cacheDir, "VID_1.mp4").apply { java.io.RandomAccessFile(this, "rw").use { it.setLength(LockedStore.BIG + 1000) } }
        val m = gallery.put(1, ByteArray(10), "VID_1.mp4", true).copy(size = source.length())
        gallery.files[m.uri.toString()] = source
        Locked.worker.submit { assertNotNull(Locked.store!!.move(m) {}) }.get()
        Locked.refresh(); lay(); calm()
        assertTrue(says("light protection")); shot("light")
    }

    @Test fun fullProtectionGoesOnAfterTheAlbumLocks() {
        setUpAlbum()
        val source = File(app.cacheDir, "VID_1.mp4").apply { java.io.RandomAccessFile(this, "rw").use { it.setLength(LockedStore.BIG + 1000) } }
        val m = gallery.put(1, ByteArray(10), "VID_1.mp4", true).copy(size = source.length())
        gallery.files[m.uri.toString()] = source
        Locked.worker.submit { assertNotNull(Locked.store!!.move(m) {}) }.get()
        Locked.refresh(); lay(); calm()
        var kept = false
        val before = Locked.keepRunning
        Locked.keepRunning = { kept = true }
        // Holds the work back until the screen has been left.
        val gate = java.util.concurrent.CountDownLatch(1)
        Locked.shield.execute { gate.await() }
        var said: String? = null
        Locked.protect { }
        Locked.finished = { said = it }
        assertTrue(kept); assertTrue(Locked.protectAsked)
        c.pause().stop(); assertFalse(Locked.open)
        gate.countDown()
        Locked.shield.submit {}.get(); calm()
        Locked.keepRunning = before; Locked.finished = {}
        assertEquals("Videos are fully protected now", said)
        assertNull(Locked.protecting); assertFalse(Locked.protectAsked)
        c.restart().start().resume(); calm(); type("123456")
        assertEquals(1, Locked.items.size); assertFalse(Locked.items[0].light)
    }

    @Test fun theViewerShowsLockedPhotosAndClosesWithThem() {
        setUpAlbum()
        val m = (1L..3L).map { i -> jpeg(1200, 900).let { gallery.picture = it; gallery.put(i, it) } }
        Locked.store!!.run { arrive(m.map { add(it) {} }); gallery.items.clear(); settle(false) }
        Locked.refresh(); lay()
        ViewerActivity.items = Locked.items
        val v = Robolectric.buildActivity(ViewerActivity::class.java, Intent().putExtra("source", Locked.KEY).putExtra("id", Locked.items[1].id)).also { open += it }
        val viewer = v.setup().get()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(1500)); Shots.of(viewer.window.decorView, 1080, 2340); calm()
        Shots.screen(viewer, "locked-viewer")
        assertTrue(viewer.window.attributes.flags and FLAG_SECURE != 0)
        c.pause().stop(); assertTrue("The viewer is still in front", Locked.open)
        v.pause().stop(); assertFalse(Locked.open); assertTrue(viewer.isFinishing)
        // Nobody gets in from the side.
        val side = Robolectric.buildActivity(ViewerActivity::class.java, Intent().putExtra("source", Locked.KEY)).create().get()
        assertTrue(side.isFinishing)
    }

    @Test fun heartsFiltersAndAlbums() {
        setUpAlbum()
        val m = listOf("Beach trip.mp4", "Cake.jpg", "beach.jpg").mapIndexed { i, n -> jpeg(1200, 900).let { gallery.picture = it; gallery.put(i + 1L, it, n, video = n.endsWith("mp4")) } }
        Locked.store!!.run { arrive(m.map { add(it) {} }); gallery.items.clear(); settle(false) }
        Locked.refresh(); lay()
        val grid = Shots.find(a.window.decorView) { it is MediaGrid } as MediaGrid
        fun names() = grid.rows.items.map { it.name }.toSet()
        fun chip(label: String) = Shots.find(a.window.decorView) { it.isShown && (it as? TextView)?.text?.toString() == label } as TextView
        fun press(label: String) { chip(label).performClick(); lay() }
        fun pick(vararg wanted: String) { grid.pick(grid.rows.items.filter { it.name in wanted }.map { it.id }, true); lay() }

        pick("Cake.jpg"); shot("picking")
        Shots.tap(a, "Favorite"); lay()
        assertTrue(Locked.items.single { it.name == "Cake.jpg" }.favorite)
        press("Favorites"); assertEquals(setOf("Cake.jpg"), names())
        press("Videos"); assertEquals(setOf("Beach trip.mp4"), names())
        press("All"); assertEquals(3, names().size)

        press("+ New album")
        val d = ShadowDialog.getLatestDialog() as android.app.AlertDialog
        assertTrue(d.window!!.attributes.flags and FLAG_SECURE != 0)
        (Shots.find(d.window!!.decorView) { it is EditText } as EditText).setText("Summer")
        d.getButton(android.app.AlertDialog.BUTTON_POSITIVE).performClick(); lay()
        assertTrue(names().isEmpty()); shot("album-empty")
        press("All")
        pick("Beach trip.mp4", "beach.jpg")
        Shots.tap(a, "Album"); sheet("album-sheet", tap = "Summer"); lay()
        press("Summer"); assertEquals(setOf("Beach trip.mp4", "beach.jpg"), names()); shot("album")
        press("Photos"); assertEquals(setOf("beach.jpg"), names())
        // The viewer swipes through what is shown, not everything.
        assertEquals(listOf("beach.jpg"), Library.source(Locked.KEY).map { it.name })
        (a as LockedActivity).onBackPressedDispatcher.onBackPressed(); lay()
        assertEquals(3, names().size); assertTrue(Locked.open)
        shot("chips")

        press("Summer"); press("Summer  \u22ef")
        sheet("album-options", tap = "Delete album"); lay()
        assertTrue(Locked.albums.isEmpty()); assertEquals(3, names().size)

        press("Favorites"); away(); back(); type("123456")
        assertEquals(3, names().size)
    }

    @Test fun sortsAndFiltersLocked() {
        setUpAlbum()
        val m = listOf("b.jpg", "c.mp4", "a.mp4").mapIndexed { i, n -> jpeg(1200, 900).let { gallery.picture = it; gallery.put(i + 1L, it, n, video = n.endsWith("mp4")) } }
        Locked.store!!.run { arrive(m.map { add(it) {} }); gallery.items.clear(); settle(false) }
        Locked.refresh(); lay()
        val grid = Shots.find(a.window.decorView) { it is MediaGrid } as MediaGrid
        fun names() = grid.rows.items.map { it.name }
        fun chip(label: String) = Shots.find(a.window.decorView) { it.isShown && (it as? TextView)?.text?.toString() == label }
        try {
            assertNull("No albums yet", chip("No album"))
            val newest = names()
            Shots.tap(a, "Sort"); lay(); sheet("sort", tap = "Name"); lay()
            assertEquals(listOf("a.mp4", "b.jpg", "c.mp4"), names())
            assertEquals(Sections.NONE, Library.sections(Locked.KEY, 3))
            // The viewer swipes in the same order.
            assertEquals(names(), Library.source(Locked.KEY).map { it.name })
            Locked.order = Locked.Order.OLDEST
            assertEquals(newest.reversed(), Locked.shown().map { it.name })
            Locked.order = Locked.Order.ADDED
            assertEquals(Locked.store!!.entries.sortedByDescending { it.added }.first().added, Locked.store!!.entries.first { it.media.name == Locked.shown()[0].name }.added)
            assertTrue(Locked.store!!.entries.all { it.added > 0 })
            for (o in listOf(Locked.Order.LONGEST, Locked.Order.SHORTEST)) { Locked.order = o; assertEquals("b.jpg", Locked.shown().last().name) }
            Locked.order = Locked.Order.NAME

            var summer: String? = null
            Locked.edit({ s -> summer = s.newAlbum("Summer"); s.put(s.entries.filter { it.media.name == "b.jpg" }.map { it.file }.toSet(), summer) }); lay()
            chip("No album")!!.performClick(); lay()
            assertEquals(listOf("a.mp4", "c.mp4"), names()); shot("no-album")
            Locked.edit({ it.dropAlbum(summer!!) }); lay()
            assertEquals(3, names().size); assertEquals(Locked.Only.ALL, Locked.only)
        } finally { Locked.order = Locked.Order.NEWEST }
    }

    @Test fun findsLockedVideosByName() {
        setUpAlbum()
        val m = listOf("Beach trip.mp4", "Cake.mp4", "beach.jpg").mapIndexed { i, n -> jpeg(1200, 900).let { gallery.picture = it; gallery.put(i + 1L, it, n, video = n.endsWith("mp4")) } }
        Locked.store!!.run { arrive(m.map { add(it) {} }); gallery.items.clear(); settle(false) }
        Locked.refresh(); lay()
        val grid = Shots.find(a.window.decorView) { it is MediaGrid } as MediaGrid
        fun field() = Shots.find(a.window.decorView) { it is EditText && it.isShown } as EditText?
        fun names() = grid.rows.items.map { it.name }.toSet()
        // Nothing of it can be found from outside.
        assertTrue(Library.source(Library.FIND_VIDEOS).isEmpty())
        Shots.tap(a, "Search videos"); calm()
        assertEquals(setOf("Beach trip.mp4", "Cake.mp4"), names())
        field()!!.setText("bea"); lay(); shot("search")
        assertEquals(setOf("Beach trip.mp4"), names())
        field()!!.setText("zzz"); lay()
        assertTrue(names().isEmpty())
        (a as LockedActivity).onBackPressedDispatcher.onBackPressed(); calm()
        assertNull(field()); assertEquals(3, names().size); assertTrue(Locked.open)
        // Leaving forgets what was typed.
        Shots.tap(a, "Search videos"); field()!!.setText("cake"); calm()
        away(); back()
        type("123456")
        assertNull(field()); assertEquals(3, names().size)
    }

    @Test @Config(qualifiers = "w891dp-h411dp-land-420dpi") fun onItsSide() {
        start(); Shots.save(Shots.of(a.window.decorView, 2340, 1080), "locked-explain-side")
        Shots.tap(a, "Choose a PIN"); type("12", false); Shots.save(Shots.of(a.window.decorView, 2340, 1080), "locked-choose-side")
    }

    @Test @Config(qualifiers = "w320dp-h568dp-xhdpi") fun smallPhone() {
        start(); Shots.save(Shots.of(a.window.decorView, 640, 1136), "locked-explain-small")
        Shots.tap(a, "Choose a PIN"); type("12", false); Shots.save(Shots.of(a.window.decorView, 640, 1136), "locked-choose-small")
    }
}
