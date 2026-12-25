package space.vortexmc.sleeve

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapRegionDecoder
import android.graphics.ImageDecoder
import android.graphics.Point
import android.graphics.Rect
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import android.view.WindowManager.LayoutParams.FLAG_SECURE
import androidx.annotation.OptIn
import androidx.core.content.FileProvider
import androidx.exifinterface.media.ExifInterface
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSpec
import com.davemorrissey.labs.subscaleview.decoder.ImageRegionDecoder
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.io.InputStream
import java.nio.ByteBuffer
import java.util.concurrent.Executors

/** The locked album while the app is running. It is open only between the right PIN and the moment the app leaves the screen. */
object Locked {
    const val KEY = "locked"
    enum class Answer { OPEN, WRONG, WAIT, BROKEN }

    private lateinit var app: Context
    private val main = Handler(Looper.getMainLooper())
    /** One thing at a time, in order. */
    val worker = Executors.newSingleThreadExecutor()
    private val home get() = File(app.filesDir, "locked")
    /** Where an album is kept that stays after reinstalling. */
    internal var away: File? = null
    /** Android's "All files access", without which a new install can't see the files of the old one. */
    internal var allowed: () -> Boolean = { try { Environment.isExternalStorageManager() } catch (e: Exception) { false } }
    lateinit var place: LockedPlace; private set
    private val dir get() = place.dir
    /** The app's folder on the shared storage. */
    @Suppress("DEPRECATION")
    internal var media: () -> File? = { app.externalMediaDirs.firstOrNull() }
    /** Where the middles of big videos lie: in a folder Android deletes with the app, or beside a kept album. Only with "All files access". */
    private fun bodies(): List<File> {
        val own = media()?.let { File(it, "locked") }
        val beside = File(place.away, "bodies")
        return if (kept) listOf(beside) + listOfNotNull(own) else if (own == null) emptyList() else listOf(own, beside)
    }
    private fun newStore(r: Root) = LockedStore(dir, r, gallery, bodies())
    /** Copies made for sharing, readable by the app they were given to. */
    private val leaving get() = File(app.cacheDir, "leaving")
    internal var phone: PhoneKeys = RealKeys
    internal lateinit var gallery: Gallery
    val keys get() = LockedKeys(dir, phone, home)
    private lateinit var tries: Tries

    private var root: Root? = null
    @Volatile var store: LockedStore? = null; private set
    /** The same from the moment [worker] has read it, a little before the screens get it. */
    @Volatile private var read: LockedStore? = null
    @Volatile private var known: Map<Long, Entry> = emptyMap()
    @Volatile var items: List<Media> = emptyList(); private set
    val open get() = store != null

    /** What the album's screen is narrowed to. Forgotten when the album locks. */
    enum class Only(val label: String, val fits: (Media) -> Boolean) {
        ALL("All", { true }), FAVORITES("Favorites", { it.favorite }), PHOTOS("Photos", { !it.video }),
        VIDEOS("Videos", { it.video }), SCREENSHOTS("Screenshots", { it.screenshot }),
        LARGE("Large", { it.size >= 10_000_000 }),
        /** Needs to know about albums, so [shown] answers it. */
        NO_ALBUM("No album", { true })
    }

    /** The orders the album can be shown in. [dated] ones are cut into days. */
    enum class Order(val label: String, val dated: Boolean = false) {
        NEWEST("Newest first", true), OLDEST("Oldest first", true), ADDED("Last locked first"), NAME("Name"),
        LARGEST("Largest first"), SMALLEST("Smallest first"), LONGEST("Longest videos first"), SHORTEST("Shortest videos first")
    }
    /** Kept for next time: it says nothing about what is inside. */
    var order: Order
        get() = Order.entries.firstOrNull { it.name == Prefs.lockedOrder } ?: Order.NEWEST
        set(v) { Prefs.lockedOrder = v.name }
    var only = Only.ALL
    var album: String? = null
    val albums get() = store?.albums ?: emptyList()
    /** The items that fit what is chosen, in the chosen order. */
    fun shown(): List<Media> = sorted(items.filter { only.fits(it) && (album == null || known[it.id]?.album == album) && (only != Only.NO_ALBUM || known[it.id]?.album == null) })

    /** [list] comes newest first, and stays so among equals. */
    private fun sorted(list: List<Media>): List<Media> = when (order) {
        Order.NEWEST -> list
        Order.OLDEST -> list.asReversed()
        // Those locked before the time was noted follow, the latest in the index first.
        Order.ADDED -> (store?.entries.orEmpty().withIndex().associate { it.value.media.id to (it.value.added to it.index) }).let { at ->
            list.sortedWith(compareByDescending<Media> { at[it.id]?.first ?: 0 }.thenByDescending { at[it.id]?.second ?: 0 })
        }
        Order.NAME -> Sort.NAME.apply(list)
        Order.LARGEST -> Sort.LARGEST.apply(list)
        Order.SMALLEST -> list.sortedBy { it.size }
        // Photos have no length, so they come after the videos either way.
        Order.LONGEST -> list.sortedWith(compareBy<Media> { !it.video }.thenByDescending { it.duration })
        Order.SHORTEST -> list.sortedWith(compareBy<Media> { !it.video }.thenBy { it.duration })
    }

    /** Changes hearts or albums, and then shows it. */
    fun edit(change: (LockedStore) -> Unit, then: (Boolean) -> Unit = {}) = worker.execute {
        val s = store ?: return@execute
        val ok = try { change(s); true } catch (e: Exception) { warn("Saving a change failed", e); false }
        main.post { refresh(); then(ok) }
    }
    val ready get() = place.at() != LockedPlace.At.HOME || keys.exist
    /** True if the album stays when Sleeve is removed. */
    val kept get() = place.at() != LockedPlace.At.HOME

    fun init(c: Context) {
        app = c
        gallery = PhoneGallery(c)
        prepare()
        worker.execute {
            // Left over from work that was cut off. A big video takes a lot of room.
            File(dir, "items").listFiles { f -> f.name.endsWith(".tmp") }?.forEach { it.delete() }
            sweep()
        }
    }

    internal fun prepare() {
        place = LockedPlace(home, away ?: File(Environment.getExternalStorageDirectory(), LockedPlace.FOLDER), allowed)
        home.mkdirs()
        asked = File(home, "protect")
        tries = Tries(File(home, "tries"), SystemClock::elapsedRealtime) { Settings.Global.getInt(app.contentResolver, Settings.Global.BOOT_COUNT, 0) }
    }

    /** Android's question about deleting originals is still open somewhere. Until it is answered, the locked copies of them have to stay. */
    @Volatile var asking = false

    // Opening

    fun wait() = tries.wait()

    fun setUp(pin: CharArray, words: Boolean, then: (Answer) -> Unit) = worker.execute {
        val r = try { keys.create(pin, words) } catch (e: Exception) { warn("Setting up failed", e); null } finally { pin.fill('\u0000') }
        if (r == null) main.post { then(Answer.BROKEN) } else enter(r, then)
    }

    private fun check(pin: CharArray): Pair<Answer, Root?> {
        if (tries.wait() > 0) return Answer.WAIT to null
        return try {
            tries.count()
            val r = keys.open(pin)
            if (r != null) { tries.clear(); keys.forgetRequest(); Answer.OPEN to r } else (if (tries.wait() > 0) Answer.WAIT else Answer.WRONG) to null
        } catch (e: Exception) { warn("Checking the PIN failed", e); tries.undo(); Answer.BROKEN to null } finally { pin.fill('\u0000') }
    }

    fun unlock(pin: CharArray, then: (Answer) -> Unit) = worker.execute {
        val (a, r) = check(pin)
        if (r == null) main.post { then(a) } else enter(r, then)
    }

    /** Makes sure that whoever wants to change something here knows the PIN. */
    fun confirm(pin: CharArray, then: (Answer) -> Unit) = worker.execute { val (a, r) = check(pin); r?.wipe(); main.post { then(a) } }

    fun unlock(c: javax.crypto.Cipher, then: (Answer) -> Unit) = worker.execute {
        val r = try { keys.openWith(c).also { tries.clear() } } catch (e: Exception) { warn("Unlocking by fingerprint failed", e); null }
        if (r == null) main.post { then(Answer.BROKEN) } else enter(r, then)
    }

    /** What to send to the owner, or null if it couldn't be made. */
    fun request(then: (String?) -> Unit) = worker.execute {
        val t = try { keys.request() } catch (e: Exception) { warn("Making a request failed", e); null }
        main.post { then(t) }
    }

    /** Checks the owner's answer. The album opens only once there is a new PIN. */
    fun answer(code: String, then: (Answer) -> Unit) = worker.execute {
        val a = try { keys.openWith(code)?.let { it.wipe(); Answer.OPEN } ?: Answer.WRONG } catch (e: Exception) { warn("Checking the owner's code failed", e); Answer.BROKEN }
        main.post { then(a) }
    }

    /** Opens the album with the owner's answer and sets a new PIN, which uses the answer up. */
    fun renew(code: String, pin: CharArray, words: Boolean, then: (Answer) -> Unit) = worker.execute {
        val r = try { keys.openWith(code)?.also { try { keys.change(it, pin, words) } catch (e: Exception) { it.wipe(); throw e }; tries.clear() } }
            catch (e: Exception) { warn("Setting a new PIN failed", e); null } finally { pin.fill('\u0000') }
        if (r == null) main.post { then(Answer.BROKEN) } else enter(r, then)
    }

    /** True once, when the owner's help was added to an album that didn't have it. */
    var newHelp = false
        get() = field.also { field = false }
        private set

    /** Runs [change] on the keys while the album is open. */
    fun change(change: (LockedKeys, Root) -> Unit, then: (Boolean) -> Unit) {
        val r = root ?: return
        worker.execute {
            val ok = try { change(keys, r); true } catch (e: Exception) { warn("Changing the keys failed", e); false }
            main.post { then(ok) }
        }
    }

    private fun enter(r: Root, then: (Answer) -> Unit) {
        val s = newStore(r)
        val ok = try { s.load(); true } catch (e: Exception) { warn("Opening the album failed", e); false }
        if (ok) try { tidyPlace(r) } catch (e: Exception) { warn("Tidying up failed", e) }
        if (ok) try { s.settle(true, asking) } catch (e: Exception) { warn("Finishing earlier work failed", e) }
        if (ok) read = s
        val help = ok && try { keys.addHelp(r) } catch (e: Exception) { warn("Adding the owner's help failed", e); false }
        sweep()
        main.post {
            if (help) newHelp = true
            if (!ok || front == 0) { r.wipe(); read = null; return@post then(Answer.BROKEN) }
            root = r; store = s
            refresh(); Library.refreshSoon()
            then(Answer.OPEN)
        }
    }

    // Keeping it after reinstalling

    /** Clears what a move left behind. An album inside the app never keeps the wrap that works without the phone. */
    private fun tidyPlace(r: Root) {
        place.settle()
        if (!kept && keys.free) keys.tieToPhone(r)
    }

    enum class Keep { READY, WRONG, WAIT, BROKEN, OTHER }

    /** The first step: checks the PIN, and lets the keys work without this phone. */
    fun prepareKeep(pin: CharArray, then: (Keep) -> Unit) = worker.execute {
        val copy = pin.copyOf()
        val (a, r) = check(pin)
        val result = try {
            when {
                r == null -> if (a == Answer.WAIT) Keep.WAIT else if (a == Answer.WRONG) Keep.WRONG else Keep.BROKEN
                place.other(keys.albumOf(r)) -> Keep.OTHER
                else -> { keys.freeFromPhone(r, copy); Keep.READY }
            }
        } catch (e: Exception) { warn("Preparing to keep failed", e); Keep.BROKEN } finally { copy.fill('\u0000'); r?.wipe() }
        main.post { then(result) }
    }

    /**
     * Moves the album's files out of the app, or back in. To be called on [worker]. Returns a freshly read store if the album
     * is still open, and whether the move happened.
     */
    fun relocate(keep: Boolean, tick: (Int) -> Unit): Pair<LockedStore?, Boolean> {
        val r = root ?: return null to false
        // It reads the files that are about to move.
        stopProtecting()
        val moved = try {
            check(keep || keys.boundHere) { "Enter the PIN again first" }
            place.move(keep, tick)
            if (!keep) try { keys.tieToPhone(r) } catch (e: Exception) { warn("Tying to the phone failed", e) }
            true
        } catch (e: Exception) {
            warn("Moving the album failed", e)
            if (keep && !kept) try { place.purge(); keys.tieToPhone(r) } catch (x: Exception) { warn("Cleaning up failed", x) }
            false
        }
        val s = try { newStore(r).apply { load() } } catch (e: Exception) { warn("Reading the album failed", e); null }
        return s to moved
    }

    /** When keeping doesn't start after all. */
    fun unprepare() {
        val r = root ?: return
        worker.execute { try { if (!kept) keys.tieToPhone(r) } catch (e: Exception) { warn("Tying to the phone failed", e) } }
    }

    /** After [relocate], on the main thread. */
    fun replace(s: LockedStore?) {
        if (!open) return
        if (s == null) return lock()
        store = s
        refresh()
    }

    fun refresh() {
        val s = store ?: return
        known = s.entries.associateBy { it.media.id }
        items = known.values.map { it.media.copy(light = it.cut) }.sortedWith(compareByDescending<Media> { it.taken }.thenByDescending { it.id })
        Library.changed()
    }

    // Locking

    private var front = 0
    private val onLock = ArrayList<() -> Unit>()
    /**
     * Videos being fully encrypted, one after the other. [of] is how many there are. It goes on when the album locks and when
     * Sleeve is closed, with the keys of just these videos, which are kept in memory and nowhere else.
     */
    class Protecting(val of: Int) {
        val job = Job(); @Volatile var at = 1; @Volatile var size = 1L
        /** The screen that wants to hear how it went. */
        var ended: (String?) -> Unit = {}
        /** How far the current one is. Every byte is written and then checked. */
        val percent get() = (job.past * 50 / size).coerceIn(0, 100).toInt()
    }
    @Volatile var protecting: Protecting? = null; private set
    val shield = Executors.newSingleThreadExecutor()

    /** Left behind from the press of the button until the work is done or stopped, so that an interruption is made up for. */
    private lateinit var asked: File
    val protectAsked get() = asked.exists()
    /** Keeps the app running while the work goes on. See [ProtectService]. */
    internal var keepRunning: () -> Unit = { ProtectService.start(app) }

    /** How much free room the next one needs. */
    fun needed() = (store?.light()?.minOfOrNull { it.media.size } ?: 0) + SPARE

    /** [ended] gets what to say about it, or null if it was stopped. */
    fun protect(ended: (String?) -> Unit) {
        val s = store ?: return
        val todo = s.light()
        if (protecting != null) return
        if (todo.isEmpty()) { asked.delete(); return }
        val plans = todo.map(s::plan)
        val p = Protecting(todo.size).also { protecting = it; it.ended = ended }
        try { asked.createNewFile() } catch (e: IOException) { warn("Noting the wish failed", e) }
        keepRunning()
        shield.execute {
            var done = 0
            var full = false
            for ((i, plan) in plans.withIndex()) {
                val e = plan.old
                try {
                    if (p.job.stop) continue
                    if (free() < e.media.size + SPARE) { full = true; continue }
                    p.at = i + 1; p.size = e.media.size; p.job.past = 0
                    val new = s.fortify(plan) { n -> if (p.job.stop) throw Stopped(); p.job.past += n }
                    // On the worker, so it can't meet a move or a delete half way.
                    worker.submit {
                        // Just after unlocking, the list is read already and must not be left behind.
                        val now = store ?: read
                        when {
                            p.job.stop -> s.discard(new)
                            now == null -> if (s.replaceUnlisted(e, new)) done++
                            now.entries.any { it.file == e.file && it.out == null } -> { now.adopt(e, new); done++ }
                            else -> s.discard(new)
                        }
                    }.get()
                    main.post { refresh() }
                } catch (x: Stopped) { /* The others only have their keys to be wiped. */ } catch (x: Exception) { warn("Protecting failed", x) }
                finally { plan.keys.wipe() }
            }
            main.post {
                protecting = null
                // Cut off by the system or by moving the album, it carries on at the next unlock.
                if (!p.job.stop) asked.delete()
                val said = when {
                    p.job.stop -> null
                    full -> "Not enough free space for all videos. The others still have light protection."
                    done < todo.size -> "Some videos couldn't be protected. They still have light protection."
                    else -> "Videos are fully protected now"
                }
                p.ended(said)
                finished(said)
            }
        }
    }

    /** Told once, when the work ends by itself or is stopped. */
    internal var finished: (String?) -> Unit = {}

    /** [forGood] is the user's own Stop. Otherwise it carries on at the next unlock. */
    fun stopProtecting(forGood: Boolean = false) {
        if (forGood) asked.delete()
        protecting?.job?.stop = true
    }

    /** Work that is going on. Locking stops it. */
    internal var job: Job? = null

    /** For every screen that shows locked things: nothing of it in screenshots or recent apps, and once none of them is in sight, the album locks. */
    fun guard(s: Screen, locked: () -> Unit) {
        s.window.addFlags(FLAG_SECURE)
        onLock += locked
        s.lifecycle.addObserver(LifecycleEventObserver { _, e ->
            when (e) {
                Lifecycle.Event.ON_START -> front++
                Lifecycle.Event.ON_STOP -> { front--; if (front == 0 && !s.isChangingConfigurations) lock() }
                Lifecycle.Event.ON_DESTROY -> onLock -= locked
                else -> {}
            }
        })
    }

    fun lock() {
        job?.stop = true
        val r = root ?: return
        root = null; store = null; read = null; known = emptyMap(); items = emptyList(); only = Only.ALL; album = null
        r.wipe()
        Thumbs.drop { it < -1 }; Previews.drop { it < -1 }
        onLock.toList().forEach { it() }
    }

    class Job { @Volatile var stop = false; @Volatile var past = 0L }

    // Reading

    fun entry(m: Media) = known[m.id]
    private fun open(m: Media): Sealed { val s = store; val e = known[m.id]; if (s == null || e == null) throw IOException("Locked"); return s.open(e) }
    fun open(id: Long): Sealed = open(known[id]?.media ?: throw IOException("Locked"))
    fun stream(m: Media): InputStream = open(m).stream().buffered(1 shl 16)
    fun source(m: Media): ImageDecoder.Source = ImageDecoder.createSource(ByteBuffer.wrap(open(m).use { it.all() }))
    fun turn(m: Media) = try { stream(m).use { ExifInterface(it).rotationDegrees } } catch (e: Exception) { 0 }

    /** A picture with sides of at least [px] if there is that much, from the small copy that is kept beside the photo. */
    fun picture(m: Media, px: Int): Bitmap? {
        val small = known[m.id]?.let { store?.preview(it) }
        if (small != null) return ImageDecoder.decodeBitmap(ImageDecoder.createSource(ByteBuffer.wrap(small))) { d, i, _ ->
            d.allocator = ImageDecoder.ALLOCATOR_SOFTWARE; d.setTargetSampleSize(maxOf(1, minOf(i.size.width, i.size.height) / px))
        }
        if (!m.video) return decode(m, maxOf(px, 1024))
        return open(m).use { f ->
            MediaMetadataRetriever().run { try { setDataSource(f.source()); getScaledFrameAtTime(-1, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, 1024, 1024) } catch (e: Exception) { null } finally { release() } }
        }
    }

    fun decode(m: Media, max: Int): Bitmap? = try {
        ImageDecoder.decodeBitmap(source(m)) { d, i, _ ->
            d.allocator = ImageDecoder.ALLOCATOR_SOFTWARE; d.setTargetSampleSize(maxOf(1, (maxOf(i.size.width, i.size.height) + max - 1) / max))
        }
    } catch (e: Exception) { null } catch (e: OutOfMemoryError) { null }

    // Sharing

    /** Decrypts a copy for another app, and says if it may still show its place although the user doesn't want that. It is deleted after an hour, or at the first chance after that. */
    fun export(e: Entry, tick: (Int) -> Unit): Ready {
        val f = File(leaving, "${random(8).hex()}/${File(e.media.name).name}")
        f.parentFile!!.mkdirs()
        try {
            if (f.outputStream().use { o -> store!!.open(e).use { s -> s.stream().drain(tick) { b, n -> o.write(b, 0, n) } } } != e.sha && !e.cut) throw IOException("The locked file is damaged")
        } catch (x: Exception) { f.parentFile!!.deleteRecursively(); throw x }
        main.postDelayed({ worker.execute(::sweep) }, HOUR + 60_000)
        val placed = Prefs.hidePlace && !try { RandomAccessFile(f, "rw").use { Place.wipe(it.channel) } } catch (x: Exception) { false }
        return Ready(FileProvider.getUriForFile(app, "${app.packageName}.locked", f), e.media.mime, placed)
    }

    private fun sweep() { leaving.listFiles()?.forEach { if (System.currentTimeMillis() - it.lastModified() !in 0..HOUR) it.deleteRecursively() } }

    fun free() = dir.usableSpace

    /** Without the message, because it can hold a file's name. */
    fun warn(what: String, e: Exception) = Log.w("Sleeve", "$what: ${e.javaClass.simpleName}")

    private const val HOUR = 3_600_000L
}

/** Hands shared copies to other apps. */
class LockedCopies : FileProvider()

/** Lets the player read a locked video from any place without decrypting the rest. */
@OptIn(UnstableApi::class)
class LockedSource : BaseDataSource(false) {
    private var f: Sealed? = null
    private var uri: Uri? = null
    private var at = 0L
    private var left = 0L

    override fun open(d: DataSpec): Long {
        transferInitializing(d)
        val s = Locked.open(d.uri.schemeSpecificPart.toLong())
        f = s; uri = d.uri; at = d.position
        left = if (d.length == C.LENGTH_UNSET.toLong()) s.size - at else d.length
        if (left < 0) throw IOException("Past the end")
        transferStarted(d)
        return left
    }

    override fun read(b: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        if (left == 0L) return C.RESULT_END_OF_INPUT
        val n = f!!.read(at, b, offset, minOf(length.toLong(), left).toInt())
        if (n < 0) return C.RESULT_END_OF_INPUT
        at += n; left -= n
        bytesTransferred(n)
        return n
    }

    override fun getUri() = uri
    override fun close() { uri = null; f?.let { it.close(); f = null; transferEnded() } }
}

/** The tiles of a big locked photo. */
class LockedRegions(private val m: Media) : ImageRegionDecoder {
    private var d: BitmapRegionDecoder? = null
    @Suppress("DEPRECATION")
    override fun init(c: Context, uri: Uri): Point = Locked.stream(m).use { BitmapRegionDecoder.newInstance(it, false)!!.also { r -> d = r } }.let { Point(it.width, it.height) }
    @Synchronized override fun decodeRegion(r: Rect, sample: Int): Bitmap =
        d?.decodeRegion(r, BitmapFactory.Options().apply { inSampleSize = sample }) ?: throw IllegalStateException("Closed")
    @Synchronized override fun isReady() = d?.isRecycled == false
    @Synchronized override fun recycle() { d?.recycle(); d = null }
}

/** A locked photo that is small enough to be read in one piece. */
class LockedWhole(private val m: Media) : com.davemorrissey.labs.subscaleview.decoder.ImageDecoder {
    override fun decode(c: Context, uri: Uri): Bitmap = Locked.stream(m).use { BitmapFactory.decodeStream(it) } ?: throw IOException("Can't read it")
}
