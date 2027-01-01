package space.vortexmc.sleeve

import android.Manifest
import android.app.Application
import android.content.ContentResolver
import android.content.ContentUris
import android.content.Context
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.database.ContentObserver
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.provider.MediaStore.Files.FileColumns
import android.util.Log
import java.io.File
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.Executors

class App : Application() {
    override fun onCreate() {
        super.onCreate()
        Prefs.init(this)
        Deck.load()
        Library.init(this)
        Edits.init(this)
        Sharing.tidy(this)
        Later.init(this)
        Notes.init(this)
        Locked.init(this)
        Thumbs.warm(this)
    }
}

/** Whether this app may read photos: [all] of them, or at least some that were picked. */
fun Context.mayRead(all: Boolean = false): Boolean {
    fun has(p: String) = checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED
    if (Build.VERSION.SDK_INT < 33) return has(Manifest.permission.READ_EXTERNAL_STORAGE)
    return has(Manifest.permission.READ_MEDIA_IMAGES) && has(Manifest.permission.READ_MEDIA_VIDEO) ||
        !all && Build.VERSION.SDK_INT >= 34 && has(Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED)
}

object Prefs {
    private lateinit var p: SharedPreferences
    fun init(c: Context) { p = c.getSharedPreferences("prefs", Context.MODE_PRIVATE) }

    /** The copied colours, as JSON. */
    var look: String?
        get() = p.getString("look", null)
        set(v) = p.edit().putString("look", v).apply()
    /** Keys of the actions on the bar under a photo. */
    var bar: List<String>
        get() = p.getString("bar", null)?.split(' ') ?: BAR
        set(v) = p.edit().putString("bar", v.joinToString(" ").takeIf { v != BAR }).apply()
    val BAR = listOf("share", "favorite", "edit", "delete")
    /** The card colours. What can't be read is left out, and the original ones step in when too few are left. */
    var cards: List<Int>
        get() = p.getString("cards", null)?.split(' ')?.mapNotNull { c -> c.toIntOrNull(16)?.takeIf { it in 0..0xFFFFFF }?.or(0xFF shl 24) }
            ?.take(Deck.MOST)?.takeIf { it.size >= Deck.LEAST } ?: Deck.original
        set(v) = p.edit().putString("cards", v.joinToString(" ") { String.format(Locale.ROOT, "%06X", it and 0xFFFFFF) }.takeIf { v != Deck.original }).apply()
    var columns: Int
        get() = p.getInt("columns", 3).let { n -> MediaGrid.STEPS.minBy { kotlin.math.abs(it - n) } }
        set(v) = p.edit().putInt("columns", v).apply()
    /** When Sleeve last looked for an update. */
    var looked: Long
        get() = p.getLong("looked", 0)
        set(v) = p.edit().putLong("looked", v).apply()
    var albumSort: String
        get() = p.getString("albumSort", "recent")!!
        set(v) = p.edit().putString("albumSort", v).apply()

    /** Whether shared copies leave out where they were taken. */
    var hidePlace: Boolean
        get() = p.getBoolean("hidePlace", false)
        set(v) = p.edit().putBoolean("hidePlace", v).apply()
    /** The app for one-tap send, and its name. */
    var sendTo: Pair<String, String>?
        get() = p.getString("sendTo", null)?.let { it to p.getString("sendName", "")!! }
        set(v) = p.edit().putString("sendTo", v?.first).putString("sendName", v?.second).apply()
    /** Page size and margin for PDFs. */
    var paper: Paper
        get() = Paper.entries.getOrNull(p.getInt("paper", -1)) ?: if (Locale.getDefault().country in setOf("US", "CA", "MX")) Paper.LETTER else Paper.A4
        set(v) = p.edit().putInt("paper", v.ordinal).apply()
    var margin: Boolean
        get() = p.getBoolean("margin", true)
        set(v) = p.edit().putBoolean("margin", v).apply()
    /** The albums in the viewer's tray, as [Slot] writes them. */
    var tray: List<Slot>
        get() = p.getString("tray", null)?.lines()?.mapNotNull(Slot::of) ?: emptyList()
        set(v) = p.edit().putString("tray", v.joinToString("\n")).apply()
    /** How many photos were put into albums while Android asked each time. */
    var filed: Int
        get() = p.getInt("filed", 0)
        set(v) = p.edit().putInt("filed", v).apply()

    fun sort(source: String) = Sort.entries.firstOrNull { it.name == p.getString("sort:$source", null) } ?: Sort.NEWEST
    fun sort(source: String, s: Sort) = p.edit().putString("sort:$source", s.name).apply()
    /** The order inside the locked album, as [Locked.Order] names it. */
    var lockedOrder: String?
        get() = p.getString("sort:${Locked.KEY}", null)
        set(v) = p.edit().putString("sort:${Locked.KEY}", v).apply()

    /** Sets of album ids: "pinned", "hidden", and "quiet" for albums kept out of Photos. */
    fun has(set: String, album: Long) = album.toString() in p.getStringSet(set, emptySet())!!
    fun ids(set: String): Set<Long> = p.getStringSet(set, emptySet())!!.mapTo(HashSet()) { it.toLong() }
    fun toggle(set: String, album: Long) {
        val now = p.getStringSet(set, emptySet())!!.toMutableSet()
        if (!now.add(album.toString())) now.remove(album.toString())
        p.edit().putStringSet(set, now).apply()
    }

    fun cover(album: Long) = p.getLong("cover:$album", -1)
    fun cover(album: Long, media: Long) = p.edit().putLong("cover:$album", media).apply()

    /** The colour of one album's card, or null when it takes its turn like the others. */
    fun card(album: Long): Int? = if (p.contains("card:$album")) p.getInt("card:$album", 0) else null
    fun card(album: Long, color: Int?) = p.edit().run { if (color == null) remove("card:$album") else putInt("card:$album", color) }.apply()
}

/** Everything the phone's media store knows about, newest first, kept up to date while the app is open. */
object Library {
    private lateinit var resolver: ContentResolver
    private val main = Handler(Looper.getMainLooper())
    val io = Executors.newSingleThreadExecutor()
    private val listeners = CopyOnWriteArraySet<() -> Unit>()
    private var watching = false
    private lateinit var app: Context
    private val newest get() = File(app.noBackupFilesDir, "newest")

    @Volatile var all: List<Media> = emptyList(); private set
    @Volatile var trash: List<Media> = emptyList(); private set
    @Volatile var albums: List<Album> = emptyList(); private set
    /** False while only the newest items are known, from the last time or from a first quick look. */
    @Volatile var loaded = false; private set
    /** How many photos there were last time, to show until they have been counted again. */
    var known = 0; private set

    fun init(c: Context) { app = c; resolver = c.contentResolver }

    fun listen(l: () -> Unit) { listeners += l }
    fun ignore(l: () -> Unit) { listeners -= l }
    fun changed() = main.post { listeners.forEach { it() } }

    private val reload = Runnable { load() }

    fun start() {
        if (all.isEmpty() && !loaded) Snapshot.read(newest)?.let { s ->
            known = s.total
            albums = group(s.items)
            all = s.items
        }
        if (!watching) {
            watching = true
            resolver.registerContentObserver(MediaStore.Files.getContentUri("external"), true, object : ContentObserver(main) {
                override fun onChange(self: Boolean, uri: Uri?) = refreshSoon()
            })
        }
        load()
    }

    /** Leaves nothing behind once the app may no longer see any photos. */
    fun forget() = io.execute { Snapshot.forget(newest); Thumbs.forget(app) }

    /** Clears what was kept about photos that are being locked. The snapshot is written again from what is left. */
    fun drop(ids: Set<Long>) = io.execute { Snapshot.forget(newest); Thumbs.drop(app, ids); Previews.drop(ids) }

    fun refreshSoon() {
        main.removeCallbacks(reload)
        main.postDelayed(reload, 250)
    }

    private fun load() = io.execute {
        try {
            // The first screenful is shown before the whole library has been read.
            if (!loaded && all.isEmpty()) publish(query(limit = 200), trash, false)
            publish(query(), query(trashed = true), true)
            if (app.mayRead(all = true)) Notes.check(all, trash, MediaStore.getExternalVolumeNames(app))
            // Quiet albums and screenshots may fill the newest items, so what Photos shows is kept as well.
            val photos = source("photos")
            Snapshot.write(newest, Snapshot(photos.size, (photos.take(250) + all.take(100)).distinctBy { it.id }.sortedWith(order)))
        } catch (e: Exception) {
            Log.w("Sleeve", "Reading the media store failed", e)
        }
    }

    private fun publish(items: List<Media>, bin: List<Media>, complete: Boolean) {
        if (complete && loaded && items == all && bin == trash) return
        albums = group(items)
        all = items
        trash = bin
        if (complete) loaded = true
        changed()
    }

    private fun group(items: List<Media>) = items.groupBy { it.bucketId }.map { Album(it.key, it.value) }
    private val order = compareByDescending<Media> { it.taken }.thenByDescending { it.id }

    /** The photo or video behind a media store address, or null if this app can't see one there. Not for the main thread. */
    fun find(uri: Uri): Media? = try {
        query(volume = uri.pathSegments[0], id = ContentUris.parseId(uri)).firstOrNull()
    } catch (e: Exception) { null }

    private fun query(limit: Int = 0, trashed: Boolean = false, volume: String = "external", id: Long? = null): List<Media> {
        val args = Bundle().apply {
            putString(ContentResolver.QUERY_ARG_SQL_SELECTION, "${FileColumns.MEDIA_TYPE} IN (${FileColumns.MEDIA_TYPE_IMAGE},${FileColumns.MEDIA_TYPE_VIDEO})" + if (id == null) "" else " AND _id = $id")
            putString(ContentResolver.QUERY_ARG_SQL_SORT_ORDER, "datetaken DESC, date_modified DESC")
            if (limit > 0) putInt(ContentResolver.QUERY_ARG_LIMIT, limit)
            if (trashed) putInt(MediaStore.QUERY_ARG_MATCH_TRASHED, MediaStore.MATCH_ONLY)
        }
        val cols = arrayOf(
            "_id", FileColumns.MEDIA_TYPE, "_display_name", "bucket_id", "bucket_display_name", "relative_path", "volume_name",
            "mime_type", "datetaken", "date_modified", "_size", "width", "height", "duration", "is_favorite", "date_expires", "orientation",
        )
        val out = ArrayList<Media>()
        val shared = HashMap<String, String>()
        resolver.query(MediaStore.Files.getContentUri(volume), cols, args, null)?.use { c ->
            fun text(i: Int) = (c.getString(i) ?: "").let { shared.getOrPut(it) { it } }
            while (c.moveToNext()) {
                val modified = c.getLong(9) * 1000
                // Sizes are as stored. Photos held upright are often stored on their side.
                val onSide = c.getInt(16) % 180 != 0
                out += Media(
                    c.getLong(0), c.getInt(1) == FileColumns.MEDIA_TYPE_VIDEO, c.getString(2) ?: "", c.getLong(3), text(4), text(5), text(6),
                    text(7), if (c.isNull(8)) modified else c.getLong(8), modified, c.getLong(10), c.getInt(if (onSide) 12 else 11), c.getInt(if (onSide) 11 else 12), c.getLong(13),
                    c.getInt(14) == 1, c.getLong(15) * 1000,
                )
            }
        }
        out.sortWith(order)
        return out
    }

    // Sources: the lists that a grid or the viewer can show.

    /** The start of the key for videos found by name. What was typed follows. */
    const val FIND_VIDEOS = "findvideo:"
    /** Photos and videos together, for choosing what goes into a new album. */
    const val EVERYTHING = "everything"

    fun source(key: String): List<Media> {
        val hidden = Prefs.ids("hidden")
        val seen = if (hidden.isEmpty()) all else all.filter { it.bucketId !in hidden }
        return when {
            key == "photos" || key == "videos" || key == EVERYTHING -> {
                val quiet = Prefs.ids("quiet")
                val kept = seen.filter { it.bucketId !in quiet }
                when (key) {
                    "photos" -> kept.filter { !it.video }
                    "videos" -> Prefs.sort(key).apply(kept.filter { it.video })
                    else -> kept
                }
            }
            key == "screens" -> seen.filter { it.screenshot }
            key == "favorites" -> seen.filter { it.favorite }
            key == "large" -> seen.filter { it.size >= 10_000_000 }.sortedByDescending { it.size }
            key == "copies" -> liveCopies()
            key == "trash" -> trash
            key == Locked.KEY -> Locked.shown()
            key.startsWith("album:") -> {
                val id = key.substring(6).toLong()
                Prefs.sort(key).apply(albums.firstOrNull { it.id == id }?.items ?: emptyList())
            }
            key.startsWith(FIND_VIDEOS) -> Search.videos(key.removePrefix(FIND_VIDEOS), seen)
            key.startsWith("search:") -> Search.run(key.substring(7), seen, note = Notes::words)
            else -> emptyList()
        }
    }

    fun sections(key: String, columns: Int): Sections = when {
        key == "copies" -> Sections.COPIES
        key == "large" || key == "trash" -> Sections.NONE
        key == Locked.KEY && !Locked.order.dated -> Sections.NONE
        Prefs.sort(key).let { it == Sort.NAME || it == Sort.LARGEST } -> Sections.NONE
        columns >= 6 -> Sections.MONTH
        else -> Sections.DAY
    }

    fun title(key: String): String = when {
        key == "favorites" -> "Favorites"
        key == "videos" -> "Videos"
        key == "large" -> "Large files"
        key == "copies" -> "Duplicates"
        key == "trash" -> "Trash"
        key == "screens" -> "Screenshots"
        key == Locked.KEY -> "Locked"
        key.startsWith("album:") -> albums.firstOrNull { "album:${it.id}" == key }?.name ?: "Album"
        else -> "Photos"
    }

    // Duplicates are files with exactly the same bytes, so nothing is ever guessed.

    @Volatile private var copies: List<Media> = emptyList()
    private val hashes = ConcurrentHashMap<Pair<Long, Long>, String>()
    private val hasher = Executors.newSingleThreadExecutor()

    fun findCopies(progress: (Int, Int) -> Unit, done: () -> Unit) = hasher.execute {
        val hidden = Prefs.ids("hidden")
        val suspects = all.filter { it.size > 0 && it.bucketId !in hidden }.groupBy { it.size }.values.filter { it.size > 1 }.flatten()
        val groups = LinkedHashMap<String, MutableList<Media>>()
        suspects.forEachIndexed { i, m ->
            if (i % 10 == 0) main.post { progress(i, suspects.size) }
            val h = hashes[m.id to m.modified] ?: hash(m.uri)?.also { hashes[m.id to m.modified] = it }
            if (h != null) groups.getOrPut(h) { ArrayList() } += m
        }
        copies = groups.values.filter { it.size > 1 }.sortedByDescending { it[0].size * (it.size - 1) }
            .flatMap { g -> g.sortedBy { it.taken * 1000 + it.id % 1000 } }
        main.post(done)
    }

    fun copyKey(m: Media): String = hashes[m.id to m.modified] ?: "${m.id}"

    /** Drops files that were deleted or edited since the search, and groups left with one file. */
    private fun liveCopies(): List<Media> {
        val now = all.associateBy { it.id }
        return copies.mapNotNull { old -> now[old.id]?.takeIf { it.modified == old.modified && it.size == old.size } }
            .groupBy(::copyKey).values.filter { it.size > 1 }.flatten()
    }

    /** The spare copies: everything except the oldest file of each group. */
    fun spares(): List<Media> {
        val kept = HashSet<String>()
        return liveCopies().filter { !kept.add(copyKey(it)) }
    }

    private fun hash(uri: Uri): String? = try {
        val d = MessageDigest.getInstance("SHA-256")
        resolver.openInputStream(uri)!!.use { s ->
            val buf = ByteArray(1 shl 16)
            while (true) { val n = s.read(buf); if (n < 0) break; d.update(buf, 0, n) }
        }
        d.digest().joinToString("") { "%02x".format(it) }
    } catch (e: Exception) { null }
}
