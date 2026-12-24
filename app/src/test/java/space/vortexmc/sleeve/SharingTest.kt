package space.vortexmc.sleeve

import android.app.Activity
import android.app.Application
import android.app.Dialog
import android.content.ComponentName
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ActivityInfo
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.ProviderInfo
import android.content.res.AssetFileDescriptor
import android.database.Cursor
import android.database.MatrixCursor
import android.graphics.Bitmap
import android.graphics.Bitmap.CompressFormat
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorSpace
import android.graphics.Paint
import android.graphics.Rect
import android.net.Uri
import android.os.Bundle
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.util.LruCache
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.core.content.FileProvider
import androidx.exifinterface.media.ExifInterface
import androidx.recyclerview.widget.RecyclerView
import androidx.test.core.app.ApplicationProvider
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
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
import java.io.FileNotFoundException
import java.time.Duration
import kotlin.math.abs
import kotlin.random.Random

/** Stands in for the phone's storage, with a real file behind every photo. */
class Shelf(private val folder: File) : ContentProvider() {
    val files = HashMap<Long, File>()
    val names = HashMap<Long, ContentValues>()
    override fun onCreate() = true
    private fun open(uri: Uri, mode: String) = ParcelFileDescriptor.open(files[uri.lastPathSegment!!.toLong()], ParcelFileDescriptor.parseMode(mode))
    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor = open(uri, mode)
    /** Robolectric can only decode streams, which is what Android falls back to after this. */
    override fun openTypedAssetFile(uri: Uri, type: String, o: Bundle?) = if (type == "image/*") throw FileNotFoundException() else AssetFileDescriptor(open(uri, "r"), 0, -1)
    override fun getType(uri: Uri): String? = null
    override fun insert(uri: Uri, v: ContentValues?): Uri {
        val id = 1000L + names.size
        names[id] = v!!; files[id] = File(folder, v.getAsString("_display_name"))
        return Uri.withAppendedPath(uri, "$id")
    }
    override fun update(uri: Uri, v: ContentValues?, s: String?, a: Array<String>?): Int { names[uri.lastPathSegment!!.toLong()]?.putAll(v); return 1 }
    override fun delete(uri: Uri, s: String?, a: Array<String>?): Int { files.remove(uri.lastPathSegment!!.toLong())?.delete(); return 1 }
    override fun query(uri: Uri, cols: Array<String>?, s: String?, a: Array<String>?, o: String?): Cursor {
        val c = MatrixCursor(cols)
        val id = uri.lastPathSegment?.toLongOrNull() ?: return c
        c.addRow(cols!!.map { if (it == "_size") files[id]!!.length() else names[id]?.get(it) })
        return c
    }

    fun add(id: Long, name: String, b: Bitmap?, format: CompressFormat = CompressFormat.JPEG, place: Boolean = false, turned: Boolean = false): Media {
        val f = File(folder, "$id-$name"); files[id] = f
        if (b != null) f.outputStream().use { b.compress(format, 96, it) }
        if (place || turned) ExifInterface(f).apply { if (place) setLatLong(48.8583, 2.2945); if (turned) setAttribute(ExifInterface.TAG_ORIENTATION, "6"); saveAttributes() }
        val video = name.endsWith("mp4")
        val w = b?.width ?: 0; val h = b?.height ?: 0
        return Media(id, video, name, 1, "Camera", "DCIM/Camera/", "external_primary", if (video) "video/mp4" else if (format == CompressFormat.PNG) "image/png" else "image/jpeg",
            1_760_000_000_000 + id * 60_000, 1_760_000_000_000, f.length(), if (turned) h else w, if (turned) w else h, 0, false)
    }

    companion object {
        /** With some noise, like a real photo, so it doesn't compress to nothing. */
        fun photo(w: Int, h: Int, seed: Int = 1): Bitmap = Shots.sample(w, h).also { b ->
            val r = Random(seed); val row = IntArray(w)
            for (y in 0 until h) {
                b.getPixels(row, 0, w, 0, y, w, 1)
                for (x in row.indices) { val n = r.nextInt(-9, 10); val c = row[x]; row[x] = Color.rgb((Color.red(c) + n).coerceIn(0, 255), (Color.green(c) + n).coerceIn(0, 255), (Color.blue(c) + n).coerceIn(0, 255)) }
                b.setPixels(row, 0, w, 0, y, w, 1)
            }
        }

        fun chat(): Bitmap = Bitmap.createBitmap(1440, 3120, Bitmap.Config.ARGB_8888).also { b ->
            val c = Canvas(b); val p = Paint(Paint.ANTI_ALIAS_FLAG); c.drawColor(Color.WHITE)
            for (i in 0 until 30) {
                p.color = if (i % 3 == 0) 0xFFDCF8C6.toInt() else 0xFFEEEEEE.toInt(); c.drawRoundRect(40f + i % 3 * 200, 20f + i * 100, 1000f + i % 3 * 200, 108f + i * 100, 30f, 30f, p)
                p.color = 0xFF222222.toInt(); p.textSize = 42f; c.drawText("Message number $i says something short", 70f + i % 3 * 200, 78f + i * 100, p)
            }
        }
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w411dp-h891dp-420dpi")
class SharingTest {
    private val app = ApplicationProvider.getApplicationContext<Application>()
    private lateinit var shelf: Shelf

    @Before fun setUp() {
        Shots.sample(10, 10) // Robolectric's native code has to be woken on this thread first.
        shelf = Shelf(File(app.cacheDir, "shelf").apply { deleteRecursively(); mkdirs() })
        shelf.attachInfo(app, ProviderInfo().apply { authority = "media" })
        ShadowContentResolver.registerProviderInternal("media", shelf)
        // It remembers the folders of the test before this one.
        (FileProvider::class.java.getDeclaredField("sCache").apply { isAccessible = true }.get(null) as MutableMap<*, *>).clear()
        Prefs.hidePlace = false; Prefs.sendTo = null
    }
    @After fun tearDown() { Prefs.hidePlace = false; Prefs.sendTo = null }

    private fun <T> wait(what: String, get: () -> T?): T { repeat(500) { Shots.settle(1); get()?.let { return it } }; error("Nothing came: $what") }
    private fun fill(items: List<Media>, size: Shrink?, hide: Boolean): List<Ready> { var out: List<Ready>? = null; Parcel(app, items).fill(size, hide, {}) { out = it }; return wait("copies") { out } }
    private fun bytes(r: Ready) = app.contentResolver.openInputStream(r.uri)!!.use { it.readBytes() }
    private fun exif(b: ByteArray) = ExifInterface(b.inputStream())

    @Test fun guessesTheSizeAndSendsThat() {
        val photos = (1L..9L).map { shelf.add(it, "IMG_$it.jpg", Shelf.photo(if (it % 2 == 0L) 2400 else 2000, 1800, it.toInt())) } + shelf.add(20, "Clip.mp4", Shots.sample(64, 64))
        for (s in Shrink.entries) {
            var guess: Long? = null
            Parcel(app, photos).estimate(s) { guess = it }
            wait("estimate") { guess }
            val sent = fill(photos, s, false)
            val real = sent.sumOf { bytes(it).size.toLong() }
            println("$s: guessed $guess, sent $real, now ${photos.sumOf { it.size }}")
            assertTrue("$guess and $real", abs(guess!! - real) < real * 0.1 && real < photos.sumOf { it.size })
            sent.zip(photos).forEach { (r, m) -> assertTrue(bytes(r).size <= m.size) }
            assertEquals(photos.last().uri, sent.last().uri)
        }
    }

    @Test fun keepsWhatMattersAndNeverGrows() {
        val turned = shelf.add(1, "Turned.jpg", Shelf.photo(2400, 1600), place = true, turned = true)
        val tiny = shelf.add(2, "Tiny.jpg", Shots.sample(200, 300)).let { m -> shelf.files[2]!!.outputStream().use { Shots.sample(200, 300).compress(CompressFormat.JPEG, 60, it) }; m.copy(size = shelf.files[2]!!.length()) }
        val shot = shelf.add(3, "Screenshot.png", Shelf.chat(), CompressFormat.PNG)
        val wide = Bitmap.createBitmap(3000, 2000, Bitmap.Config.ARGB_8888, false, ColorSpace.get(ColorSpace.Named.DISPLAY_P3)).also { Canvas(it).drawBitmap(Shelf.photo(3000, 2000), 0f, 0f, null) }
        val p3 = shelf.add(4, "Wide.jpg", wide)
        val (a, b, c, d) = fill(listOf(turned, tiny, shot, p3), Shrink.SMALL, false)
        BitmapFactory.decodeByteArray(bytes(a), 0, bytes(a).size).let { assertEquals(1080, it.width); assertEquals(1620, it.height); Shots.save(it, "share-turned") }
        assertEquals("Upright already", 0, exif(bytes(a)).rotationDegrees); assertNotNull(exif(bytes(a)).latLong)
        assertTrue(a.uri.path!!.endsWith("Turned.jpg"))
        assertEquals(tiny.uri, b.uri)
        val small = bytes(c); println("Screenshot ${shot.size} to ${small.size}, ${c.mime}")
        BitmapFactory.decodeByteArray(small, 0, small.size).let { assertEquals(1080, it.width); Shots.save(it, "share-screenshot") }
        assertEquals("Display P3", BitmapFactory.decodeByteArray(bytes(d), 0, bytes(d).size).colorSpace!!.name)
        assertNull(exif(bytes(fill(listOf(turned), Shrink.SMALL, true)[0])).latLong)
    }

    @Test fun placeIsOnlyCopiedAwayWhenThereIsOne() {
        val with = shelf.add(1, "With.jpg", Shots.sample(400, 300), place = true)
        val without = shelf.add(2, "Without.png", Shots.sample(400, 300), CompressFormat.PNG)
        shelf.files[3] = File(app.cacheDir, "v.mp4").apply { writeBytes(SharingTest::class.java.getResource("/place/camera.mp4")!!.readBytes()) }
        val video = with.copy(id = 3, video = true, name = "v.mp4", mime = "video/mp4")
        val odd = shelf.add(4, "Odd.mp4", Shots.sample(64, 64)) // Not really a video, so nobody can tell.
            .also { shelf.files[4]!!.writeText("webm or something like it, for all we know") }
        val sent = fill(listOf(with, without, video, odd), null, true)
        assertNotEquals(with.uri, sent[0].uri); assertNull(exif(bytes(sent[0])).latLong); assertNotNull(app.contentResolver.openInputStream(with.uri)!!.use { ExifInterface(it).latLong })
        assertEquals(without.uri, sent[1].uri)
        assertTrue(!String(bytes(sent[2])).contains("+48.8583")); assertEquals("video/mp4", sent[2].mime)
        assertEquals(odd.uri, sent[3].uri); assertEquals(listOf(false, false, false, true), sent.map { it.placed })
    }

    // Screens

    private fun main(): MainActivity = Robolectric.buildActivity(MainActivity::class.java).setup().get().also { Shots.of(it.window.decorView, 1080, 2340); Shots.settle() }
    private fun sheet(name: String): Dialog = wait(name) { ShadowDialog.getLatestDialog()?.takeIf { it.isShowing } }.also { d -> shot(d, name) }
    private fun shot(d: Dialog, name: String) {
        Shots.settle(4)
        val v = d.window!!.decorView
        v.measure(View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(2340, View.MeasureSpec.AT_MOST))
        Shots.save(Shots.of(v, 1080, v.measuredHeight), name)
    }
    private fun press(d: Dialog, label: String) {
        val v = Shots.find(d.window!!.decorView) { it.hasOnClickListeners() && Shots.find(it) { x -> (x as? TextView)?.text?.toString() == label } != null }
        (v ?: error("No $label")).performClick(); Shots.settle(3)
    }
    private fun started() = wait("app") { shadowOf(app).nextStartedActivity }

    @Test fun shareSmallerSheet() {
        val a = main()
        val photos = (1L..3L).map { shelf.add(it, "IMG_$it.jpg", Shelf.photo(3000, 2250, it.toInt()), place = true) }
        smaller(a, photos.take(1)); sheet("share-smaller-working"); Shots.settle(60)
        val d = sheet("share-smaller")
        assertNotNull(Shots.find(d.window!!.decorView) { (it as? TextView)?.text?.startsWith("About") == true })
        press(d, "Remove location"); Shots.settle(8); shot(d, "share-smaller-on")
        press(d, "Small, for chats")
        val sent = started().getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)!!
        val uri = sent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)!!
        app.contentResolver.openInputStream(uri)!!.use { val x = ExifInterface(it); assertNull(x.latLong); assertEquals(1600, x.getAttributeInt(ExifInterface.TAG_IMAGE_WIDTH, 0).let { w -> if (w == 0) 1600 else w }) }
        assertEquals("image/jpeg", sent.type); assertEquals(uri, sent.clipData!!.getItemAt(0).uri)
        smaller(a, photos); Shots.settle(80); sheet("share-smaller-many").dismiss()
        val w = Waiting(a, "Getting 20 ready", 20) {}; w.at(6.4f); shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(1)); sheet("share-waiting"); w.done {}
        Prefs.hidePlace = true; Prefs.sendTo = "a/b" to "Messages"; a.settings(); sheet("share-settings").dismiss()
    }

    @Test fun oneTapGoesStraightToTheApp() {
        val a = main()
        val photo = shelf.add(1, "IMG_1.jpg", Shots.sample(400, 300)); val clip = shelf.add(2, "Clip.mp4", Shots.sample(64, 64))
        val pm = shadowOf(app.packageManager)
        fun install(pkg: String, name: String, vararg types: String) = ComponentName(pkg, "$pkg.Share").also { c ->
            val who = ApplicationInfo().apply { packageName = pkg; nonLocalizedLabel = name; flags = ApplicationInfo.FLAG_INSTALLED }
            pm.installPackage(PackageInfo().apply { packageName = pkg; applicationInfo = who })
            pm.addOrUpdateActivity(ActivityInfo().apply { packageName = pkg; this.name = c.className; exported = true; applicationInfo = who })
            for (what in listOf(Intent.ACTION_SEND, Intent.ACTION_SEND_MULTIPLE)) pm.addIntentFilterForActivity(c, IntentFilter(what).apply { addCategory(Intent.CATEGORY_DEFAULT); types.forEach(::addDataType) })
            pm.addActivityIcon(c, a.getDrawable(R.mipmap.icon)!!)
        }
        val chat = install("chat", "Chat", "image/*"); install("mail", "Mail for work and home", "image/*", "video/*")
        assertEquals("One-tap send", OneTap.label)
        Acts["send"]!!.run(a, listOf(photo)) {}
        press(sheet("share-apps"), "Chat")
        started().let { assertEquals(chat, it.component); assertEquals(Intent.ACTION_SEND, it.action); assertEquals(photo.uri, it.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)) }
        assertEquals("Chat", OneTap.label)
        Acts["send"]!!.run(a, listOf(photo, photo)) {}
        assertEquals(Intent.ACTION_SEND_MULTIPLE, started().action)
        Acts["send"]!!.run(a, listOf(clip)) {}; Shots.settle()
        assertNull(shadowOf(app).nextStartedActivity)
        Shots.screen(a, "share-cant")
        assertNotNull(Shots.find(a.window.decorView) { (it as? TextView)?.text == "Chat can't take this" })
        pm.removePackage("chat")
        Acts["send"]!!.run(a, listOf(photo)) {}; Shots.settle()
        assertNotNull(Shots.find(a.window.decorView) { (it as? TextView)?.text == "Chat isn't on this phone any more" })
        Acts.more(a, "1 item", listOf(photo), emptySet()); sheet("share-more")
    }

    @Test fun pdfScreen() {
        val photos = List(7) { shelf.add(it + 1L, "IMG_$it.jpg", if (it % 3 == 1) Shots.sample(800, 600) else Shots.sample(600, 800)) } + shelf.add(9, "Shot.png", Shelf.chat(), CompressFormat.PNG)
        Library::class.java.getDeclaredField("all").apply { isAccessible = true }.set(null, photos)
        val a = main()
        PdfActivity.open(a, photos.reversed() + shelf.add(10, "Clip.mp4", Shots.sample(64, 64)))
        val go = started()
        assertEquals("Oldest first, without videos", photos.map { it.id }, go.getLongArrayExtra("ids")!!.toList())
        val p = Robolectric.buildActivity(PdfActivity::class.java, go).setup().get()
        @Suppress("UNCHECKED_CAST") val small = PdfActivity::class.java.getDeclaredField("small").apply { isAccessible = true }.get(p) as LruCache<Long, Bitmap>
        photos.forEach { m -> small.put(m.id, BitmapFactory.decodeFile(shelf.files[m.id]!!.path).let { Bitmap.createScaledBitmap(it, it.width / 3, it.height / 3, true) }) }
        (Shots.find(p.window.decorView) { it is RecyclerView } as RecyclerView).adapter!!.notifyDataSetChanged()
        fun look(name: String) { Shots.of(p.window.decorView, 1080, 2340); Shots.settle(12); Shots.screen(p, name) }
        look("pdf")
        val list = Shots.find(p.window.decorView) { it is RecyclerView } as RecyclerView
        val t = SystemClock.uptimeMillis()
        fun touch(what: Int, ms: Long, x: Float, y: Float) = list.dispatchTouchEvent(MotionEvent.obtain(t, t + ms, what, x, y, 0))
        fun middle(i: Int) = list.findViewHolderForAdapterPosition(i)!!.itemView.let { it.x + it.width / 2 to it.y + it.height / 2 }
        val (x0, y0) = middle(0); val (x1, y1) = middle(4)
        touch(MotionEvent.ACTION_DOWN, 0, x0, y0); shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(800))
        for (i in 1..8) { touch(MotionEvent.ACTION_MOVE, 800L + i * 16, x0 + (x1 - x0) * i / 8, y0 + (y1 - y0) * i / 8); Shots.settle(1); Shots.of(p.window.decorView, 1080, 2340) }
        Shots.save(Shots.of(p.window.decorView, 1080, 2340), "pdf-drag")
        touch(MotionEvent.ACTION_UP, 1000, x1, y1); shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(1))
        val order = (PdfActivity::class.java.getDeclaredField("pages").apply { isAccessible = true }.get(p) as List<*>).map { (it as Media).id }
        assertEquals("Dragged to the fifth place", listOf(2L, 3L, 4L, 5L, 1L, 6L, 7L, 9L), order)
        Shots.tap(p, "Fit to photo"); look("pdf-fit")
        Shots.tap(p, "Letter"); Shots.tap(p, "Save PDF")
        val d = sheet("pdf-saved")
        val file = shelf.files[1000]!!
        assertEquals("Documents/", shelf.names[1000]!!.getAsString("relative_path")); assertEquals(0, shelf.names[1000]!!.getAsInteger("is_pending"))
        PdfTest.check(file, 8)
        file.copyTo(File(System.getProperty("shots"), "pdf-letter.pdf"), true)
        val images = Regex("/Width (\\d+)").findAll(file.readText(Charsets.ISO_8859_1)).map { it.groupValues[1].toInt() }.toList()
        assertEquals(order.map { id -> photos.first { it.id == id }.width }, images)
        press(d, "Share"); assertEquals("application/pdf", started().getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)!!.type)
    }

    @Test @Config(qualifiers = "w891dp-h411dp-land-420dpi") fun pdfOnItsSide() {
        val photos = List(5) { shelf.add(it + 1L, "IMG_$it.jpg", Shots.sample(600, 800)) }
        Library::class.java.getDeclaredField("all").apply { isAccessible = true }.set(null, photos)
        val p = Robolectric.buildActivity(PdfActivity::class.java, Intent().putExtra("ids", LongArray(5) { it + 1L })).setup().get()
        Shots.of(p.window.decorView, 2340, 1080); Shots.settle(); Shots.save(Shots.of(p.window.decorView, 2340, 1080), "pdf-wide")
        val save = Shots.find(p.window.decorView) { (it as? TextView)?.text == "Save PDF" }!!
        assertTrue(Rect().also(save::getGlobalVisibleRect).bottom <= 1080 && save.height > 100)
    }

    @Test fun viewerButton() {
        val m = shelf.add(1, "IMG_1.jpg", Shots.sample(900, 1200))
        for ((k, v) in listOf("all" to listOf(m), "loaded" to true)) Library::class.java.getDeclaredField(k).apply { isAccessible = true }.set(null, v)
        val old = Prefs.bar; Prefs.bar = listOf("send", "favorite", "edit", "delete"); Prefs.sendTo = "${app.packageName}/space.vortexmc.sleeve.MainActivity" to "Messages"
        try {
            ViewerActivity.items = listOf(m)
            val a = Robolectric.buildActivity(ViewerActivity::class.java, Intent().putExtra("source", "photos").putExtra("id", 1L)).setup().get()
            Shots.settle(20); Shots.screen(a, "share-viewer")
            assertNotNull(Shots.find(a.window.decorView) { it.contentDescription == "Send to Messages" && it.isLongClickable })
        } finally { Prefs.bar = old }
    }
}
