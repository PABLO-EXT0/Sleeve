package space.vortexmc.sleeve

import android.Manifest
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Environment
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
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Thrown by a progress callback when the user, or locking, stops the work. */
class Stopped : Exception()

/**
 * A photo or video in the locked album. [media] is how it is shown, with a number of its own. [from] is the number it had in the gallery and [volume] the storage it was on.
 * [arriving] means that the original may still be there, and [out] is the copy that is being put back into the gallery.
 */
data class Entry(val file: String, val media: Media, val from: Long, val volume: String, val sha: String, val arriving: Boolean, val out: String? = null, val was: String? = null,
    /** The lightly protected file that this fully encrypted one takes the place of. */
    val over: String? = null,
    /** The album inside the locked one that it was put into. */
    val album: String? = null,
    /** When it was locked, or 0 for those locked before this was noted. */
    val added: Long = 0) {
    /** A big video that was moved, not copied: [was] is where its file lay, and only its two ends are encrypted. */
    val cut get() = was != null
    val original: Uri get() = media.copy(id = from, volume = volume).uri

    /** With the heart and the album of [old], whose place this fully encrypted one takes. */
    fun carrying(old: Entry) = copy(album = old.album, added = old.added, media = media.copy(favorite = old.media.favorite))

    fun json(): JSONObject = JSONObject().put("file", file).put("from", from).put("volume", volume).put("sha", sha).put("arriving", arriving).put("out", out).put("was", was).put("over", over).put("album", album).put("added", added).apply {
        media.run {
            put("video", video).put("name", name).put("bucketId", bucketId).put("bucket", bucket).put("path", path).put("mime", mime).put("taken", taken).put("modified", modified)
            put("size", size).put("width", width).put("height", height).put("duration", duration).put("favorite", favorite)
        }
    }

    companion object {
        fun of(file: String, m: Media) = Entry(file, m.copy(id = number(file), volume = Media.LOCKED, expires = 0), m.id, m.volume, "", true, added = System.currentTimeMillis())
        /** Below -1, so it never meets a number from the gallery. */
        private fun number(file: String) = -2 - (ByteBuffer.wrap(file.unhex()).long ushr 2)

        fun of(o: JSONObject): Entry = o.getString("file").let { file ->
            Entry(file, Media(
                number(file), o.getBoolean("video"), o.getString("name"), o.getLong("bucketId"), o.getString("bucket"), o.getString("path"), Media.LOCKED, o.getString("mime"),
                o.getLong("taken"), o.getLong("modified"), o.optLong("whole", o.getLong("size")), o.getInt("width"), o.getInt("height"), o.getLong("duration"), o.getBoolean("favorite"),
            ), o.getLong("from"), o.getString("volume"), o.getString("sha"), o.getBoolean("arriving"), if (o.has("out")) o.getString("out") else null, if (o.has("was")) o.getString("was") else null, if (o.has("over")) o.getString("over") else null, if (o.has("album")) o.getString("album") else null, o.optLong("added"))
        }
    }
}

/** An album inside the locked one. Its name is only ever written in the encrypted index. */
data class LockedAlbum(val id: String, val name: String)

/** What the locked album needs from the phone's gallery. */
interface Gallery {
    class Source(val stream: InputStream, val length: Long)
    class Stat(val size: Long, val modified: Long, val pending: Boolean)
    class Place(val uri: String, val path: String)

    /** Where the file itself is, if it can be moved directly. */
    fun file(m: Media): File? = null
    /** Tells the phone about a file that was put back, and returns its address. */
    fun found(f: File, m: Media): String? = null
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
class LockedStore(
    private val dir: File, private val root: Root, private val gallery: Gallery,
    /** Where the middles of big videos lie. The first one is where they belong now. */
    private val bodies: List<File> = emptyList(),
    private val big: Long = BIG, private val ends: Long = ENDS,
) {
    private val items = File(dir, "items")
    private val previews = File(dir, "previews")
    private val index = File(dir, "index")
    private val older = File(dir, "index.old")
    @Volatile var entries: List<Entry> = emptyList(); private set
    private var recipes: List<JSONObject> = emptyList()
    @Volatile var albums: List<LockedAlbum> = emptyList(); private set
    private var round = 0L
    /** Tests stop the app here. */
    internal var step: (String) -> Unit = {}

    // The index. It can be put together again from the headers, because every file knows what it is.

    fun load() {
        items.mkdirs(); previews.mkdirs()
        gather()
        val best = listOf(index, File("${index.path}.new"), older).mapNotNull(::parse).maxByOrNull { it.getLong("round") }
        val have = items.list()!!.toSet()
        val known = best?.getJSONArray("entries")?.let { a -> List(a.length()) { Entry.of(a.getJSONObject(it)) } } ?: emptyList()
        round = best?.getLong("round") ?: 0
        recipes = best?.getJSONArray("recipes")?.objects() ?: emptyList()
        val names = known.mapTo(HashSet()) { it.file }
        // Full protection may be writing one right now.
        for (f in have) if (f.endsWith(".tmp") && f.removeSuffix(".tmp") !in making) File(items, f).delete()
        albums = best?.optJSONArray("albums")?.objects()?.map { LockedAlbum(it.getString("id"), it.getString("name")) } ?: emptyList()
        val unlisted = have.filter { it !in names && !it.endsWith(".tmp") }.mapNotNull { f ->
            // A file that can't be read is left alone. It may be all there is.
            try { Sealed(File(items, f), root).use { Entry.of(it.head) } } catch (e: Exception) { Log.w("Sleeve", "Unreadable file: ${e.javaClass.simpleName}"); null }
        }
        // Full protection that finished while the album was locked only knows what was true when it started.
        val found = unlisted.map { n -> known.firstOrNull { it.file == n.over }?.let(n::carrying) ?: n }
        entries = known.filter { it.file in have } + found
        replaced(names)
        // It was moved out completely, and only the note about it is missing. Unless a fully encrypted one took its place.
        val taken = found.mapNotNullTo(HashSet()) { it.over }
        known.filter { it.file !in have && it.file !in taken && it.out?.startsWith(FILE) == false }.forEach { giveBack(it, it.out!!) }
        if (recipes.isNotEmpty()) gallery.dropRecipes(recipes)
        val now = (entries.map { it.file } + making).mapTo(HashSet()) { twin(it).hex() }
        previews.list()!!.filter { it.substringBefore('.') !in now }.forEach { File(previews, it).delete() }
        if (entries != known) save()
    }

    /** Keeping the album or taking it back changes where the middles belong. Moving them is instant. */
    private fun gather() {
        val home = bodies.firstOrNull() ?: return
        for (other in bodies.drop(1)) {
            val there = other.listFiles()?.filter { it.name != NOMEDIA } ?: continue
            if (there.isNotEmpty() && hidden(home)) there.forEach { it.renameTo(File(home, it.name)) }
            if (other.list()?.all { it == NOMEDIA } == true) { File(other, NOMEDIA).delete(); other.delete(); other.parentFile?.delete() }
        }
    }

    /** A folder that galleries don't look into. */
    private fun hidden(d: File) = (d.isDirectory || d.mkdirs()) && File(d, NOMEDIA).run { exists() || try { createNewFile() } catch (e: IOException) { false } }

    private fun body(e: Entry) = bodies.map { File(it, e.file) }.firstOrNull { it.exists() }

    /**
     * A video that was fully encrypted while the album was locked, or whose encrypting was cut off. Exactly one of the two stays.
     * A file only gets its name once every byte of it was checked.
     */
    private fun replaced(noted: Set<String>) {
        for (n in entries.filter { it.over != null }) {
            val old = n.over!!
            if (n.file in noted) {
                // The new one counts. What is left of the old one goes.
                val there = entries.firstOrNull { it.file == old }
                if (there != null) { wipe(there); change(there, null) } else bodies.forEach { File(it, old).delete() }
            } else {
                // Never noted: it goes, as long as the old one is whole. If that one was already being removed, it is what is left of it that goes.
                val there = entries.firstOrNull { it.file == old } ?: continue
                if (body(there)?.length() == there.media.size) { wipe(n); change(n, null) } else { wipe(there); change(there, null) }
            }
        }
    }

    private fun parse(f: File): JSONObject? = try { JSONObject(String(root.use { unbox(hmac(it, INDEX), f.readBytes(), INDEX) })) } catch (e: Exception) { null }
    private fun JSONArray.objects() = List(length()) { getJSONObject(it) }

    private fun save() {
        val o = JSONObject().put("round", ++round).put("entries", JSONArray(entries.map { it.json() })).put("recipes", JSONArray(recipes))
            .put("albums", JSONArray(albums.map { JSONObject().put("id", it.id).put("name", it.name) }))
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
    private fun wipe(e: Entry) { body(e)?.delete(); file(e).delete(); small(e).delete() }

    // Hearts and albums. They live in the index only, which is encrypted like the rest.

    /** [files] also finds what full protection has replaced since they were looked at. */
    private fun mark(files: Set<String>, to: (Entry) -> Entry) {
        entries = entries.map { if (it.file in files || it.over in files) to(it) else it }
        save()
    }
    fun like(files: Set<String>, on: Boolean) = mark(files) { it.copy(media = it.media.copy(favorite = on)) }
    /** Into [album], or out of any with null. */
    fun put(files: Set<String>, album: String?) = mark(files) { it.copy(album = album) }
    fun newAlbum(name: String): String = random(8).hex().also { albums = albums + LockedAlbum(it, name); save() }
    fun renameAlbum(id: String, name: String) { albums = albums.map { if (it.id == id) it.copy(name = name) else it }; save() }
    /** What was in it stays locked, only not in an album any more. */
    fun dropAlbum(id: String) {
        albums = albums.filter { it.id != id }
        entries = entries.map { if (it.album == id) it.copy(album = null) else it }
        save()
    }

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
     * Encrypts and checks a file that another app handed over and that was never in the gallery. There is no original to remove:
     * what the sender keeps is its own business. [length] is what the sender said, or below 0.
     */
    fun take(m: Media, length: Long, from: () -> InputStream, thumb: ByteArray?, tick: (Int) -> Unit): Entry {
        val id = random(16)
        // Its own number stands for the gallery one, so it never meets a photo that is there.
        val e = Entry.of(id.hex(), m).let { it.copy(from = it.media.id, arriving = false) }
        val temp = File(items, "${e.file}.tmp")
        try {
            val sha = from().use { Sealed.write(temp, id, root, e.json(), it, tick) }.hex()
            step("sealed")
            val size = Sealed(temp, root).use { s ->
                if (length >= 0 && s.size != length || s.stream().drain(tick) != sha) throw IOException("The copy differs")
                s.size
            }
            try {
                thumb?.let { b -> Sealed.write(small(e), twin(e.file), root, JSONObject(), b.inputStream()) }
            } catch (x: Exception) { small(e).delete() }
            temp.moveTo(file(e))
            step("named")
            val there = e.copy(sha = sha, media = e.media.copy(size = size))
            arrive(listOf(there))
            return there
        } catch (x: Exception) { temp.delete(); try { destroy(listOf(e)) } catch (y: Exception) { /* Only the index is behind. */ }; throw x }
    }

    /** True if this one is moved, not copied, so it needs no room. */
    fun instant(m: Media) = m.video && m.size > big && bodies.isNotEmpty() && gallery.file(m) != null

    /** Why the last [move] returned null. */
    var why = ""
        private set

    /**
     * Moves a video in without copying it. Its two ends are encrypted and checked first, then the file is moved away, and only
     * then are its ends blanked. So at every moment either the video is as it was, or what is needed to put it back is safe.
     * Returns null, with nothing changed, if the phone doesn't let the file be moved.
     */
    fun move(m: Media, tick: (Int) -> Unit): Entry? {
        fun no(reason: String): Entry? { why = reason; return null }
        if (bodies.isEmpty()) return no("there's no hidden folder for it")
        val source = gallery.file(m) ?: return no("Android didn't say where the file is")
        val length = source.length()
        val cut = endsFor(length, ends)
        if (length <= big || length <= 2 * cut) return null
        if (!hidden(bodies[0])) return no("the hidden folder couldn't be made")
        val id = random(16)
        var e = Entry.of(id.hex(), m).let { it.copy(was = source.path, media = it.media.copy(size = length)) }
        val temp = File(items, "${e.file}.tmp")
        try {
            val head = e.json().put("head", cut).put("tail", cut).put("whole", length)
            val sha = Ends(source, cut, cut).use { from -> Sealed.write(temp, id, root, head, from, tick) }.hex()
            step("sealed")
            if (Sealed(temp, root).use { it.ends().drain(tick) } != sha) throw IOException("The copy differs")
            try {
                gallery.thumb(m)?.let { b -> Sealed.write(small(e), twin(e.file), root, JSONObject(), b.inputStream()) }
            } catch (x: Exception) { small(e).delete() }
            temp.moveTo(file(e))
            step("named")
            e = e.copy(sha = sha)
            arrive(listOf(e))
        } catch (x: Exception) { temp.delete(); try { destroy(listOf(e)) } catch (y: Exception) { /* Only the index is behind. */ }; throw x }
        val body = File(bodies[0], e.file)
        try { Files.move(source.toPath(), body.toPath(), StandardCopyOption.ATOMIC_MOVE) } catch (x: IOException) {
            destroy(listOf(e))
            // The name of the error says enough, and its message would hold the file's name.
            return no("Android wouldn't move the file (${x.javaClass.simpleName})")
        }
        step("moved")
        blank(body, cut, cut)
        step("blanked")
        val there = e.copy(arriving = false)
        change(e, there)
        // Written with the next save, so many in a row don't each pay for two.
        keepNotes(setOf(e.from))
        return there
    }

    /** Overwrites both ends, so the file in the hidden folder can't simply be played. What was there is in the locked file. */
    private fun blank(body: File, head: Long, tail: Long) = RandomAccessFile(body, "rw").use { f ->
        val zeros = ByteArray(1 shl 16)
        for ((from, length) in listOf(0L to head, f.length() - tail to tail)) {
            f.seek(from)
            var left = length
            while (left > 0) { val n = minOf(left, zeros.size.toLong()).toInt(); f.write(zeros, 0, n); left -= n }
        }
        f.fd.sync()
    }

    /** How much of each end of this one is encrypted, as its own file says. */
    private fun cutOf(e: Entry) = Sealed(file(e), root).use { it.first to it.final }

    private fun blank(e: Entry, body: File) = cutOf(e).let { (head, tail) -> blank(body, head, tail) }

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
            if (e.cut && (e.out == null || e.out.startsWith(FILE))) {
                val body = body(e)
                if (body != null) {
                    // It is in the album. Whatever was being done with it, its ends are blanked again.
                    blank(e, body)
                    if (e.arriving) kept += e.from
                    change(e, e.copy(arriving = false, out = null))
                } else if (e.out != null) {
                    val back = File(e.out.removePrefix(FILE))
                    if (back.length() == e.media.size) finish(e, back)
                } else if (e.arriving && File(e.was!!).length() == e.media.size) { wipe(e); change(e, null); stayed++ }
                // Otherwise neither is there. What is left of it is kept.
            } else if (e.out != null) {
                val there = gallery.stat(e.out)
                if (there?.pending == true) gallery.remove(e.out)
                if (there?.pending == false && (if (e.cut) there.size == e.media.size else same(e, e.out, tick))) { giveBack(e, e.out); wipe(e); change(e, null) } else change(e, e.copy(out = null))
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
        if (e.cut && putBack(e, tick)) return e.media.path
        val place = gallery.create(e)
        try {
            step("created")
            change(e, e.copy(out = place.uri)); save()
            step("announced")
            val wrote = open(e).use { gallery.write(place.uri, it.stream(), tick) }
            // For a moved video the stored hash is only about its ends, which are checked while being read.
            if (!e.cut && e.sha.isNotEmpty() && wrote != e.sha) throw IOException("The locked file is damaged")
            step("written")
            if (gallery.read(place.uri).stream.use { it.drain(tick) } != wrote) throw IOException("The copy differs")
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

    /** Instantly, the other way round: the ends are written back into the file, and it is moved to its folder. False if it has to be copied. */
    private fun putBack(e: Entry, tick: (Int) -> Unit): Boolean {
        val body = body(e) ?: return false
        val old = File(e.was!!)
        val folder = old.parentFile!!
        if (!folder.isDirectory && !folder.mkdirs()) return false
        val back = generateSequence(0) { it + 1 }.map { if (it == 0) old else File(folder, "${old.nameWithoutExtension} ($it).${old.extension}") }.first { !it.exists() }
        val (head, tail) = cutOf(e)
        change(e, e.copy(out = FILE + back.path)); save()
        step("announced")
        try {
            val whole = body.length()
            RandomAccessFile(body, "rw").use { f ->
                Sealed(file(e), root).use { s ->
                    var written = 0L
                    s.ends().drain(tick) { b, n ->
                        val first = minOf(n.toLong(), maxOf(0, head - written)).toInt()
                        if (first > 0) { f.seek(written); f.write(b, 0, first) }
                        if (n > first) { f.seek(whole - tail + written + first - head); f.write(b, first, n - first) }
                        written += n
                    }
                }
                f.fd.sync()
            }
            step("written")
            if (Ends(body, head, tail).use { it.drain(tick) } != e.sha) throw IOException("The copy differs")
            if (!body.renameTo(back)) { blank(body, head, tail); change(e, e.copy(out = null)); return false }
        } catch (x: Exception) {
            try { blank(body, head, tail) } catch (y: Exception) { /* Done at the next unlock. */ }
            change(e, e.copy(out = null))
            throw x
        }
        step("published")
        finish(e, back)
        return true
    }

    private fun finish(e: Entry, back: File) {
        back.setLastModified(e.media.modified)
        gallery.found(back, e.media)?.let { giveBack(e, it) }
        step("noted")
        wipe(e)
        change(e, null)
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

    fun open(e: Entry) = Sealed(file(e), root, bodies)

    // Full protection, later

    /** Those of which only the start and the end are encrypted. */
    fun light() = entries.filter { it.cut && !it.arriving && it.out == null }

    /** One video to be fully encrypted: the name the new file will have, and the keys of just these two. */
    class Plan(val old: Entry, val id: ByteArray, val keys: Handful) { val name get() = id.hex() }

    /** To be called while the album is open. */
    fun plan(e: Entry): Plan = random(16).let { id -> Plan(e, id, Handful(root, listOf(e.file.unhex(), twin(e.file), id, twin(id.hex())))) }

    /**
     * Encrypts all of a moved video into a new file beside the old one, and checks it. Nothing that exists is touched, so this
     * may run while the album is being looked at, or while it is locked. [adopt] or [discard] what it returns.
     */
    fun fortify(p: Plan, tick: (Int) -> Unit): Entry {
        val e = p.old
        val new = Entry.of(p.name, e.media).let { e.copy(file = p.name, media = it.media.copy(id = it.media.id, size = e.media.size, light = false), was = null, over = e.file) }
        val temp = File(items, "${new.file}.tmp")
        making += new.file
        try {
            val sha = Sealed(file(e), p.keys, bodies).use { s -> Sealed.write(temp, p.id, p.keys, new.json(), s.stream(), tick) }.hex()
            step("sealed")
            if (Sealed(temp, p.keys).use { it.stream().drain(tick) } != sha) throw IOException("The copy differs")
            try {
                Sealed(small(e), p.keys).use { it.all() }.let { b -> Sealed.write(small(new), twin(new.file), p.keys, JSONObject(), b.inputStream()) }
            } catch (x: Exception) { small(new).delete() }
            return new.copy(sha = sha)
        } catch (x: Exception) { discard(new); throw x }
    }

    fun discard(new: Entry) { File(items, "${new.file}.tmp").delete(); small(new).delete(); making -= new.file }

    /** Puts the fully encrypted one in the place of [old], unless that has been moved out or deleted in the meantime. */
    fun adopt(old: Entry, new: Entry) {
        val now = entries.firstOrNull { it.file == old.file && it.out == null } ?: return discard(new)
        File(items, "${new.file}.tmp").moveTo(file(new))
        making -= new.file
        step("named")
        entries = entries.map { if (it.file == old.file) new.carrying(now) else it }
        // Locking in this very moment takes the key of the list away. The new file says itself what it is.
        try { save() } catch (e: Exception) { Log.w("Sleeve", "The list will be written later: ${e.javaClass.simpleName}") }
        step("noted")
        wipe(old)
    }

    /**
     * The same while the album is locked. The list can't be written then, so only the files change places, and the next unlock
     * finds the new one by what it says about itself. Returns false if [old] is gone.
     */
    fun replaceUnlisted(old: Entry, new: Entry): Boolean {
        if (!file(old).exists()) { discard(new); return false }
        File(items, "${new.file}.tmp").moveTo(file(new))
        making -= new.file
        step("named")
        wipe(old)
        return true
    }
    fun preview(e: Entry): ByteArray? = try { Sealed(small(e), root).use { it.all() } } catch (x: Exception) { null }

    companion object {
        private val INDEX = "index".toByteArray()
        private const val FILE = "file:"
        private const val NOMEDIA = ".nomedia"
        /** New files of full protection that are not in place yet. Reading the album leaves them alone. */
        private val making: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()
        /** Videos over [BIG] are moved. Smaller ones are quick to encrypt whole. */
        const val BIG = 8_000_000L
        const val ENDS = 16_000_000L
        /** A 64th of the video at each end, from 1 MB up to [most]. That covers what a player needs to make sense of it. */
        fun endsFor(length: Long, most: Long = ENDS) = (length / 64).coerceIn(minOf(1_000_000L, most), most)
    }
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

    override fun file(m: Media): File? = try {
        // Whether it may be moved is found out by moving it.
        if (!Environment.isExternalStorageManager()) null else r.query(m.uri, arrayOf(MediaColumns.DATA), null, null, null)?.use { q -> if (q.moveToFirst()) q.getString(0)?.let(::File)?.takeIf { it.isFile } else null }
    } catch (e: Exception) { null }

    override fun found(f: File, m: Media): String? {
        val done = CountDownLatch(1)
        var uri: Uri? = null
        MediaScannerConnection.scanFile(c, arrayOf(f.path), arrayOf(m.mime)) { _, u -> uri = u; done.countDown() }
        done.await(10, TimeUnit.SECONDS)
        val id = ContentUris.parseId(uri ?: return null)
        val back = m.copy(id = id, volume = MediaStore.VOLUME_EXTERNAL_PRIMARY).uri
        if (m.favorite) try { r.update(back, ContentValues().apply { put(MediaColumns.IS_FAVORITE, 1) }, null, null) } catch (e: Exception) { Log.i("Sleeve", "Couldn't keep the heart") }
        return back.toString()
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

/** The first [head] and the last [tail] bytes of a file, one after the other. */
private class Ends(file: File, private val head: Long, tail: Long) : InputStream() {
    private val f = RandomAccessFile(file, "r")
    private val skip = f.length() - head - tail
    private val length = head + tail
    private var at = 0L
    override fun read(): Int { val one = ByteArray(1); return if (read(one, 0, 1) < 0) -1 else one[0].toInt() and 0xFF }
    override fun read(b: ByteArray, off: Int, len: Int): Int {
        if (len == 0) return 0
        if (at >= length) return -1
        f.seek(if (at < head) at else at + skip)
        val n = f.read(b, off, minOf(len.toLong(), (if (at < head) head else length) - at).toInt())
        if (n < 0) throw IOException("Cut short")
        at += n
        return n
    }
    override fun close() = f.close()
}
