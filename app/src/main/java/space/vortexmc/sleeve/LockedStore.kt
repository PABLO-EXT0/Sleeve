package space.vortexmc.sleeve

import android.Manifest
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import android.provider.MediaStore.MediaColumns
import android.util.Log
import android.util.Size
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.nio.ByteBuffer

/** Thrown by a progress callback when the user, or locking, stops the work. */
class Stopped : Exception()

/**
 * A photo or video in the locked album. [media] is how it is shown, with a number of its own. [from] is the number it had in the gallery and [volume] the storage it was on.
 * [arriving] means that the original may still be there, and [out] is the copy that is being put back into the gallery.
 */
data class Entry(val file: String, val media: Media, val from: Long, val volume: String, val sha: String, val arriving: Boolean, val out: String? = null) {
    val original: Uri get() = media.copy(id = from, volume = volume).uri

    fun json(): JSONObject = JSONObject().put("file", file).put("from", from).put("volume", volume).put("sha", sha).put("arriving", arriving).put("out", out).apply {
        media.run {
            put("video", video).put("name", name).put("bucketId", bucketId).put("bucket", bucket).put("path", path).put("mime", mime).put("taken", taken).put("modified", modified)
            put("size", size).put("width", width).put("height", height).put("duration", duration).put("favorite", favorite)
        }
    }

    companion object {
        fun of(file: String, m: Media) = Entry(file, m.copy(id = number(file), volume = Media.LOCKED, expires = 0), m.id, m.volume, "", true)
        /** Below -1, so it never meets a number from the gallery. */
        private fun number(file: String) = -2 - (ByteBuffer.wrap(file.unhex()).long ushr 2)

        fun of(o: JSONObject): Entry = o.getString("file").let { file ->
            Entry(file, Media(
                number(file), o.getBoolean("video"), o.getString("name"), o.getLong("bucketId"), o.getString("bucket"), o.getString("path"), Media.LOCKED, o.getString("mime"),
                o.getLong("taken"), o.getLong("modified"), o.getLong("size"), o.getInt("width"), o.getInt("height"), o.getLong("duration"), o.getBoolean("favorite"),
            ), o.getLong("from"), o.getString("volume"), o.getString("sha"), o.getBoolean("arriving"), if (o.has("out")) o.getString("out") else null)
        }
    }
}

/** What the locked album needs from the phone's gallery. */
interface Gallery {
    class Source(val stream: InputStream, val length: Long)
    class Stat(val size: Long, val modified: Long, val pending: Boolean)
    class Place(val uri: String, val path: String)

    /** Every byte as it is on the storage, with the location. */
    fun read(uri: String): Source
    /** Null if there is no such file, or only one in the trash. */
    fun stat(uri: String): Stat?
    fun thumb(m: Media): ByteArray?
    /** Makes a file that nobody else sees until it is published. */
    fun create(e: Entry): Place
    fun write(uri: String, from: InputStream, tick: (Int) -> Unit): String
    fun publish(uri: String, e: Entry)
    fun remove(uri: String)
    /** Recipes of the editor and written notes that belong to these photos. A note says so with "note", and has the same number twice. */
    fun recipes(ids: Set<Long>): List<JSONObject>
    fun dropRecipes(some: List<JSONObject>)
    fun giveRecipes(some: List<JSONObject>)
}

/**
 * The files of the locked album. The one rule: a photo is only removed from one side once it is certain that the other side has every byte of it.
 * Whatever was going on when the app was closed is settled by [load] and [settle] at the next unlock.
 */
class LockedStore(private val dir: File, private val root: Root, private val gallery: Gallery) {
    private val items = File(dir, "items")
    private val previews = File(dir, "previews")
    private val index = File(dir, "index")
    private val older = File(dir, "index.old")
    @Volatile var entries: List<Entry> = emptyList(); private set
    private var recipes: List<JSONObject> = emptyList()
    private var round = 0L
    /** Tests stop the app here. */
    internal var step: (String) -> Unit = {}

    // The index. It can be put together again from the headers, because every file knows what it is.

    fun load() {
        items.mkdirs(); previews.mkdirs()
        val best = listOf(index, File("${index.path}.new"), older).mapNotNull(::parse).maxByOrNull { it.getLong("round") }
        val have = items.list()!!.toSet()
        val known = best?.getJSONArray("entries")?.let { a -> List(a.length()) { Entry.of(a.getJSONObject(it)) } } ?: emptyList()
        round = best?.getLong("round") ?: 0
        recipes = best?.getJSONArray("recipes")?.objects() ?: emptyList()
        val names = known.mapTo(HashSet()) { it.file }
        for (f in have) if (f.endsWith(".tmp")) File(items, f).delete()
        val found = have.filter { it !in names && !it.endsWith(".tmp") }.mapNotNull { f ->
            // A file that can't be read is left alone. It may be all there is.
            try { Sealed(File(items, f), root).use { Entry.of(it.head) } } catch (e: Exception) { Log.w("Sleeve", "Unreadable file: ${e.javaClass.simpleName}"); null }
        }
        entries = known.filter { it.file in have } + found
        // It was moved out completely, and only the note about it is missing.
        known.filter { it.file !in have && it.out != null }.forEach { giveBack(it, it.out!!) }
        if (recipes.isNotEmpty()) gallery.dropRecipes(recipes)
        val now = entries.mapTo(HashSet()) { twin(it.file).hex() }
        previews.list()!!.filter { it.substringBefore('.') !in now }.forEach { File(previews, it).delete() }
        if (entries != known) save()
    }

    private fun parse(f: File): JSONObject? = try { JSONObject(String(root.use { unbox(hmac(it, INDEX), f.readBytes(), INDEX) })) } catch (e: Exception) { null }
    private fun JSONArray.objects() = List(length()) { getJSONObject(it) }

    private fun save() {
        val o = JSONObject().put("round", ++round).put("entries", JSONArray(entries.map { it.json() })).put("recipes", JSONArray(recipes))
        // At every moment the newest complete one is in one of the three files.
        val fresh = File("${index.path}.new")
        FileOutputStream(fresh).use { f -> f.write(root.use { box(hmac(it, INDEX), o.toString().toByteArray(), INDEX) }); f.fd.sync() }
        if (parse(index) != null) index.moveTo(older)
        fresh.moveTo(index)
    }

    private fun change(e: Entry, to: Entry?) { entries = entries.mapNotNull { if (it.file == e.file) to else it } }
    private fun file(e: Entry) = File(items, e.file)
    /** Previews have a name of their own, because the name decides the key. */
    private fun twin(file: String) = file.unhex().also { it[0] = (it[0].toInt() xor 1).toByte() }
    private fun small(e: Entry) = File(previews, twin(e.file).hex())
    private fun wipe(e: Entry) { file(e).delete(); small(e).delete() }

    // Moving in

    /** Encrypts a copy and checks it. The original isn't touched. */
    fun add(m: Media, tick: (Int) -> Unit): Entry {
        val id = random(16)
        val e = Entry.of(id.hex(), m)
        val temp = File(items, "${e.file}.tmp")
        try {
            val from = gallery.read(m.uri.toString())
            val sha = from.stream.use { Sealed.write(temp, id, root, e.json(), it, tick) }.hex()
            step("sealed")
            val size = Sealed(temp, root).use { s ->
                if (s.size != from.length || s.stream().drain(tick) != sha) throw IOException("The copy differs")
                s.size
            }
            step("checked")
            try {
                gallery.thumb(m)?.let { b -> Sealed.write(small(e), twin(e.file), root, JSONObject(), b.inputStream()) }
            } catch (x: Exception) { small(e).delete() }
            step("preview")
            temp.moveTo(file(e))
            step("named")
            return e.copy(sha = sha, media = e.media.copy(size = size))
        } catch (x: Exception) { temp.delete(); wipe(e); throw x }
    }

    /**
     * Takes these out of the gallery, so the room they take is free again before the next ones are copied. Only for what [add] made.
     * Returns the ones whose original is still there, which wait for Android to be asked. If the index can't be written, nothing is removed.
     */
    fun moveIn(made: List<Entry>): List<Entry> {
        if (made.isEmpty()) return made
        try { arrive(made) } catch (x: Exception) { try { destroy(made) } catch (y: Exception) { /* The files are gone, only the index is behind. */ }; throw x }
        val gone = made.filter { e ->
            val uri = e.original.toString()
            try { gallery.remove(uri) } catch (x: Exception) { /* Android wants to ask first. */ }
            step("removed")
            try { gallery.stat(uri) == null } catch (x: Exception) { false }
        }
        gone.forEach { change(it, it.copy(arriving = false)) }
        // Written with the next save. Until then a restart finds the originals missing and comes to the same.
        keepNotes(gone.mapTo(HashSet()) { it.from })
        return made - gone.toSet()
    }

    /** The editor's notes hold names, so they move in too. */
    private fun keepNotes(ids: Set<Long>) {
        val notes = gallery.recipes(ids)
        if (notes.isEmpty()) return
        recipes = (recipes + notes).distinctBy { it.getLong("id") to it.has("note") }
        save(); step("kept")
        gallery.dropRecipes(notes)
    }

    /** To be called before the originals are removed or Android is asked to do it. */
    fun arrive(made: List<Entry>) { entries = entries + made; save(); step("noted") }

    /**
     * Finds out for everything unfinished which side has it now. With [full] every byte is compared, not only size and date.
     * While Android is still [asking] about originals, their copies are left alone: the answer could be yes after all. Returns how many photos stayed in the gallery.
     */
    fun settle(full: Boolean, asking: Boolean = false, tick: (Int) -> Unit = {}): Int {
        val open = entries.filter { it.out != null || it.arriving && !asking }
        if (open.isEmpty()) return 0
        var stayed = 0
        val kept = HashSet<Long>()
        for (e in open) try {
            if (e.out != null) {
                val there = gallery.stat(e.out)
                if (there?.pending == true) gallery.remove(e.out)
                if (there?.pending == false && same(e, e.out, tick)) { giveBack(e, e.out); wipe(e); change(e, null) } else change(e, e.copy(out = null))
            } else {
                val there = gallery.stat(e.original.toString())
                val quick = !full && there != null && there.size == e.media.size && there.modified == e.media.modified
                if (quick || there != null && same(e, e.original.toString(), tick)) { wipe(e); change(e, null); stayed++ }
                else { kept += e.from; change(e, e.copy(arriving = false)) }
            }
            step("settling")
        } catch (x: Stopped) { throw x } catch (x: Exception) { /* The storage it was on is out of reach. Both sides stay as they are until next time. */ }
        keepNotes(kept)
        save(); step("settled")
        return stayed
    }

    private fun same(e: Entry, uri: String, tick: (Int) -> Unit) = try { gallery.read(uri).stream.use { it.drain(tick) } == e.sha } catch (x: Stopped) { throw x } catch (x: Exception) { false }

    // Moving out

    /** Writes the photo back into the gallery and removes the locked one once the new one has been checked. Returns the folder it went to. */
    fun release(e: Entry, tick: (Int) -> Unit): String {
        val place = gallery.create(e)
        try {
            step("created")
            change(e, e.copy(out = place.uri)); save()
            step("announced")
            if (Sealed(file(e), root).use { gallery.write(place.uri, it.stream(), tick) } != e.sha) throw IOException("The locked file is damaged")
            step("written")
            if (gallery.read(place.uri).stream.use { it.drain(tick) } != e.sha) throw IOException("The copy differs")
            step("compared")
            gallery.publish(place.uri, e)
            if (gallery.stat(place.uri)?.pending != false) throw IOException("The copy isn't there")
        } catch (x: Exception) {
            try { gallery.remove(place.uri) } catch (y: Exception) { /* Android removes unfinished files by itself after a while. */ }
            change(e, e.copy(out = null))
            throw x
        }
        step("published")
        giveBack(e, place.uri)
        step("noted")
        wipe(e)
        step("wiped")
        change(e, null)
        return place.path
    }

    /** The photo has a new number now, which the editor's notes have to follow. They stay here as long as they are about a locked photo. */
    private fun giveBack(e: Entry, uri: String) {
        val id = ContentUris.parseId(Uri.parse(uri))
        for (o in recipes) for (k in listOf("id", "from")) if (o.getLong(k) == e.from) o.put(k, id)
        val locked = entries.filter { it.file != e.file }.mapTo(HashSet()) { it.from }
        val (keep, give) = recipes.partition { it.getLong("id") in locked || it.getLong("from") in locked }
        if (give.isNotEmpty()) gallery.giveRecipes(give)
        recipes = keep
    }

    /** Deletes them for good. The files go first: an entry without a file is dropped when loading, but a file without an entry would come back. */
    fun destroy(some: List<Entry>) {
        some.forEach(::wipe)
        step("wiped")
        val files = some.mapTo(HashSet()) { it.file }
        entries = entries.filter { it.file !in files }
        val ids = some.mapTo(HashSet()) { it.from }
        recipes = recipes.filter { it.getLong("id") !in ids && it.getLong("from") !in ids }
        save()
    }

    /** Writes down what [moveIn] and [release] changed. */
    fun tidy() = save()

    // Looking

    fun open(e: Entry) = Sealed(file(e), root)
    fun preview(e: Entry): ByteArray? = try { Sealed(small(e), root).use { it.all() } } catch (x: Exception) { null }

    private companion object { val INDEX = "index".toByteArray() }
}

class PhoneGallery(private val c: Context) : Gallery {
    private val r = c.contentResolver

    /** Without this permission Android blanks the location, and the locked copy would lose it. */
    val whole get() = c.checkSelfPermission(Manifest.permission.ACCESS_MEDIA_LOCATION) == PackageManager.PERMISSION_GRANTED

    override fun read(uri: String): Gallery.Source {
        val f = r.openFileDescriptor(MediaStore.setRequireOriginal(Uri.parse(uri)), "r") ?: throw IOException("Can't open it")
        return Gallery.Source(ParcelFileDescriptor.AutoCloseInputStream(f), f.statSize)
    }

    override fun stat(uri: String): Gallery.Stat? =
        r.query(Uri.parse(uri), arrayOf(MediaColumns.SIZE, MediaColumns.DATE_MODIFIED, MediaColumns.IS_PENDING, MediaColumns.IS_TRASHED), null, null, null)?.use { q ->
            if (q.moveToFirst() && q.getInt(3) == 0) Gallery.Stat(q.getLong(0), q.getLong(1) * 1000, q.getInt(2) == 1) else null
        }

    override fun thumb(m: Media): ByteArray {
        val b = r.loadThumbnail(m.uri, Size(1024, 1024), null)
        return ByteArrayOutputStream().also { b.compress(Bitmap.CompressFormat.JPEG, 86, it); b.recycle() }.toByteArray()
    }

    override fun create(e: Entry): Gallery.Place {
        val m = e.media
        fun main(volume: String) = if (m.video) MediaStore.Video.Media.getContentUri(volume) else MediaStore.Images.Media.getContentUri(volume)
        // Android keeps some folders closed to apps, and a memory card may be gone.
        val tries = listOf(
            { main(e.volume) to m.path }, { MediaStore.Files.getContentUri(e.volume) to m.path },
            { main(MediaStore.VOLUME_EXTERNAL_PRIMARY) to "Pictures/${clean(m.bucket) ?: "Unlocked"}/" },
        )
        for (t in tries) try {
            val (into, path) = t()
            val uri = r.insert(into, ContentValues().apply {
                put(MediaColumns.DISPLAY_NAME, m.name); put(MediaColumns.MIME_TYPE, m.mime); put(MediaColumns.RELATIVE_PATH, path)
                put(MediaColumns.IS_PENDING, 1); put(MediaColumns.DATE_TAKEN, m.taken); if (m.favorite) put(MediaColumns.IS_FAVORITE, 1)
            }) ?: continue
            // Always the same kind of address, so it can be looked at the same way later.
            return Gallery.Place(ContentUris.withAppendedId(main(if (into == main(MediaStore.VOLUME_EXTERNAL_PRIMARY)) MediaStore.VOLUME_EXTERNAL_PRIMARY else e.volume), ContentUris.parseId(uri)).toString(), path)
        } catch (x: Exception) { /* On to the next place. */ }
        throw IOException("No place for it")
    }

    override fun write(uri: String, from: InputStream, tick: (Int) -> Unit): String =
        r.openFileDescriptor(Uri.parse(uri), "w")!!.use { f ->
            FileOutputStream(f.fileDescriptor).let { o -> from.drain(tick) { b, n -> o.write(b, 0, n) }.also { f.fileDescriptor.sync() } }
        }

    override fun publish(uri: String, e: Entry) = Actions.publish(c, Uri.parse(uri), e.media.modified)
    override fun remove(uri: String) { r.delete(Uri.parse(uri), null, null) }
    override fun recipes(ids: Set<Long>) =
        Edits.about(ids) + Notes.about(ids).map { it.put("note", true).put("from", it.getLong("id")) }
    override fun dropRecipes(some: List<JSONObject>) = some.partition { it.has("note") }.let { (notes, recipes) -> Notes.drop(notes); Edits.drop(recipes) }
    override fun giveRecipes(some: List<JSONObject>) = some.partition { it.has("note") }.let { (notes, recipes) -> Notes.give(notes); Edits.give(recipes) }
}
