package space.vortexmc.sleeve

import android.app.Application
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ProviderInfo
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import android.view.View
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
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
import java.io.File
import java.time.Duration

/** Files that come from other apps. */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w411dp-h891dp-420dpi")
class HandoverTest {
    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val gallery = TestGallery()

    /** Another app's files. The last part of an address is the file's name. */
    class Sender : ContentProvider() {
        override fun onCreate() = true
        override fun getType(uri: Uri) = when (uri.lastPathSegment!!.substringAfterLast('.')) { "jpg", "1" -> "image/jpeg"; "mp4" -> "video/mp4"; else -> "text/plain" }
        override fun query(uri: Uri, p: Array<String>?, s: String?, a: Array<String>?, o: String?): Cursor =
            MatrixCursor(arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE)).apply { addRow(arrayOf<Any>(uri.lastPathSegment!!, file(uri).length())) }
        override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor = ParcelFileDescriptor.open(file(uri), ParcelFileDescriptor.MODE_READ_ONLY)
        private fun file(uri: Uri) = File(context!!.cacheDir, "sent-${uri.lastPathSegment}").apply { createNewFile() }
        override fun insert(uri: Uri, v: ContentValues?): Uri? = null
        override fun delete(uri: Uri, s: String?, a: Array<String>?) = 0
        override fun update(uri: Uri, v: ContentValues?, s: String?, a: Array<String>?) = 0
    }

    private val bytes = ByteArray(200_000) { (it * 7).toByte() }
    private fun sent(name: String): Uri {
        File(app.cacheDir, "sent-$name").writeBytes(bytes)
        return Uri.parse("content://other.app.files/$name")
    }

    @Before fun setUp() {
        ShadowContentResolver.registerProviderInternal("other.app.files", Sender().apply { attachInfo(app, ProviderInfo().apply { authority = "other.app.files" }) })
        LockedKeys.LEAST = 1000; LockedKeys.COST = 1 shl 4; LockedKeys.owner = null
        File(app.filesDir, "locked").deleteRecursively()
        File(app.cacheDir, "media").deleteRecursively()
        Locked.away = File(app.cacheDir, "shared/Documents/Sleeve locked album"); Locked.allowed = { false }; Locked.media = { File(app.cacheDir, "media") }
        Locked.phone = TestPhone(); Locked.gallery = gallery; Locked.prepare()
    }
    @After fun tearDown() { Locked.lock() }

    private fun calm() = repeat(4) { Library.io.submit {}.get(); Locked.worker.submit {}.get(); shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(400)) }
    private fun many(vararg names: String) = Intent(Intent.ACTION_SEND_MULTIPLE).setType("*/*").putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList(names.map(::sent)))
    private fun texts(): List<String> {
        val found = ArrayList<String>()
        Shots.find(ShadowDialog.getLatestDialog().window!!.decorView) { (it as? TextView)?.text?.let { t -> found += t.toString() }; false }
        return found
    }
    private fun tap(label: String) {
        var v: View? = Shots.find(ShadowDialog.getLatestDialog().window!!.decorView) { (it as? TextView)?.text?.toString() == label }
        while (v != null && !v.hasOnClickListeners()) v = v.parent as? View
        v!!.performClick(); calm()
    }

    @Test fun onlyOtherAppsContentIsTaken() {
        val good = Uri.parse("content://other.app.files/a.jpg")
        val bad = listOf("file:///sdcard/a.jpg", "content://${app.packageName}.locked/a", "content://${app.packageName}.copies/a", "content://10@media/external/images/media/1", "https://example.com/a.jpg").map(Uri::parse)
        val i = Intent(Intent.ACTION_SEND_MULTIPLE).putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList(bad + good + good))
        assertEquals(listOf(good), Incoming.uris(app, i))
        assertEquals(listOf(good), Incoming.uris(app, Intent(Intent.ACTION_SEND).putExtra(Intent.EXTRA_STREAM, good)))
        assertTrue(Incoming.uris(app, Intent(Intent.ACTION_SEND).putExtra(Intent.EXTRA_STREAM, "a string")).isEmpty())
        assertNull(Incoming.of(app, sent("notes.txt")))
    }

    @Test fun aSharedFileIsAskedAbout() {
        val c = Robolectric.buildActivity(ReceiveActivity::class.java, many("a.jpg", "b.mp4", "c.txt")).setup()
        calm()
        val d = ShadowDialog.getLatestDialog()
        Shots.save(Shots.of(d.window!!.decorView, 1080, 900), "receive-choose")
        assertTrue(texts().containsAll(listOf("2 items", "1 other file can't be taken", "Move to Locked", "Save to gallery", "In the album Received")))
        d.cancel(); calm()
        assertTrue(c.get().isFinishing)
    }

    @Test fun nothingUsableSaysSo() {
        Robolectric.buildActivity(ReceiveActivity::class.java, many("c.txt")).setup()
        calm()
        assertTrue("Nothing to take" in texts())
    }

    @Test fun aFileGoesStraightIntoLockedAndNeverIntoTheGallery() {
        val dir = File(app.cacheDir, "album").apply { deleteRecursively() }
        val key = random(32)
        fun open() = LockedStore(dir, Root(key.clone()), gallery).apply { load() }
        val store = open()
        val e = Incoming.of(app, sent("a.jpg"))!!.into(app, store) {}
        assertTrue(gallery.items.isEmpty())
        assertEquals("a.jpg", e.media.name); assertEquals(Incoming.PATH, e.media.path); assertEquals(bytes.size.toLong(), e.media.size)
        assertArrayEquals(bytes, store.open(e).use { it.all() })
        // Still there the next time, and settling finds nothing to do.
        val again = open()
        assertEquals(0, again.settle(true))
        assertEquals(listOf("a.jpg"), again.entries.map { it.media.name })
    }

    @Test fun addLockedAsksForThePinFirst() {
        val c = Robolectric.buildActivity(ReceiveActivity::class.java, many("a.jpg").setAction(ReceiveActivity.ADD_LOCKED)).setup()
        calm()
        val next = shadowOf(c.get()).nextStartedActivity
        assertEquals(LockedActivity::class.java.name, next.component!!.className)
        assertEquals(1, LockedActivity.intake!!.fresh.size)
        assertTrue(LockedActivity.intake!!.items.isEmpty())
        LockedActivity.intake = null
    }

    @Test fun boxcarIsOfferedWhenItIsMissingAndSentToWhenItIsThere() {
        val a = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        // A locked photo stands in: it has an address Robolectric doesn't try to look up.
        val m = gallery.put(1, bytes).copy(volume = "external_primary")
        ShadowContentResolver.registerProviderInternal("media", Sender().apply { attachInfo(app, ProviderInfo().apply { authority = "media" }) })
        Boxcar.open(a, listOf(m))
        val asked = ShadowDialog.getLatestDialog()
        assertTrue(asked.isShowing)
        asked.dismiss()
        val filter = IntentFilter(Intent.ACTION_SEND).apply { addCategory(Intent.CATEGORY_DEFAULT); addDataType("*/*") }
        val name = android.content.ComponentName(Boxcar.APP, "${Boxcar.APP}.MainActivity")
        shadowOf(app.packageManager).run { addActivityIfNotPresent(name); addIntentFilterForActivity(name, filter) }
        while (shadowOf(a).nextStartedActivity != null) {}
        Boxcar.open(a, listOf(m))
        calm()
        val out = shadowOf(a).nextStartedActivity
        assertNotNull(out)
        assertEquals(Boxcar.APP, out.`package`); assertEquals(Intent.ACTION_SEND, out.action)
        assertTrue(out.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION != 0)
        // In Android's share menu it comes first, and only once.
        val menu = Sharing.chooser(a, Sharing.intent(a, listOf(m.uri), listOf(m.mime)))
        assertEquals(Boxcar.APP, (menu.getParcelableArrayExtra(Intent.EXTRA_INITIAL_INTENTS)!!.single() as Intent).component!!.packageName)
        assertTrue(menu.getParcelableArrayExtra(Intent.EXTRA_EXCLUDE_COMPONENTS)!!.any { (it as android.content.ComponentName).packageName == Boxcar.APP })
    }
}
