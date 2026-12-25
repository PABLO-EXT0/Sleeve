package space.vortexmc.sleeve

import android.content.Context
import android.util.AtomicFile
import android.util.Log
import android.util.LongSparseArray
import androidx.core.util.forEach
import androidx.core.util.valueIterator
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.Normalizer
import java.util.Locale
import java.util.concurrent.Executors

/**
 * Notes people write on photos. They are kept in one file, which is part of Android's app backup. Names and sizes are kept too: Android can
 * give an old number to a new file, and a photo gets a new number when it is moved by another app or restored on a new phone.
 */
object Notes {
    const val LONGEST = 500
    /** How long a note waits for its photo after the photo has gone, from the trash too. */
    const val PATIENCE = 90 * 86_400_000L

    /** [gone] is when the photo was first missed, or 0. */
    private data class Note(val id: Long, val name: String, val size: Long, val path: String, val volume: String, val text: String, val gone: Long = 0) {
        val plain by lazy(LazyThreadSafetyMode.PUBLICATION) { plain(text) }
        fun fits(m: Media) = m.id == id && alike(m)
        /** A rename keeps the size, and an edit keeps the name. */
        fun alike(m: Media) = m.name == name || m.size == size && size > 0
        fun on(m: Media) = if (id == m.id && name == m.name && size == m.size && path == m.path && volume == m.volume && gone == 0L) this
            else Note(m.id, m.name, m.size, m.path, m.volume, text)
        fun json(): JSONObject = JSONObject().put("id", id).put("name", name).put("size", size).put("path", path).put("volume", volume).put("text", text).put("gone", gone)
    }

    /** Never changed once made, so the grid can look things up while something is written. [lost] are notes whose photo can't be found right now. */
    private class Book(val by: LongSparseArray<Note>, val lost: List<Note>)

    private lateinit var file: AtomicFile
    @Volatile private var kept: Book? = null
    private val book get() = kept ?: synchronized(this) { kept ?: read().also { kept = it } }
    private val worker = Executors.newSingleThreadExecutor()

    fun init(c: Context) { file = AtomicFile(File(c.filesDir, "notes.json")); kept = null; worker.execute { book } }

    private fun read(): Book {
        val by = LongSparseArray<Note>(); val lost = ArrayList<Note>()
        try {
            if (file.baseFile.exists()) JSONArray(String(file.readFully())).let { a ->
                for (i in 0 until a.length()) a.getJSONObject(i).let { o ->
                    val n = note(o)
                    if (by.indexOfKey(n.id) < 0) by.put(n.id, n) else lost += n
                }
            }
        } catch (e: Exception) {
            Log.w("Sleeve", "Reading notes failed", e)
            // Set aside, so the next note doesn't write over what may still be saved.
            file.baseFile.renameTo(File(file.baseFile.path + ".bad"))
        }
        return Book(by, lost)
    }

    private fun note(o: JSONObject) = Note(o.getLong("id"), o.getString("name"), o.getLong("size"), o.getString("path"), o.getString("volume"), o.getString("text"), o.optLong("gone"))

    private fun keep(by: LongSparseArray<Note>, lost: List<Note>) {
        val b = Book(by, lost)
        kept = b
        worker.execute {
            val a = JSONArray()
            b.by.forEach { _, n -> a.put(n.json()) }
            b.lost.forEach { a.put(it.json()) }
            var o: java.io.FileOutputStream? = null
            try { o = file.startWrite(); o.write(a.toString().toByteArray()); file.finishWrite(o) }
            catch (e: Exception) { Log.w("Sleeve", "Saving notes failed", e); file.failWrite(o) }
        }
    }

    /** Waits until everything written so far is in the file. */
    internal fun flush() { worker.submit {}.get() }

    private fun of(m: Media): Note? = book.by.let { if (it.size() == 0) null else it[m.id]?.takeIf { n -> n.fits(m) } }
    fun has(m: Media) = of(m) != null
    fun text(m: Media): String? = of(m)?.text
    /** The note as search sees it. */
    fun words(m: Media): String? = of(m)?.plain

    /** An empty [text] removes the note. */
    fun write(m: Media, text: String) {
        val t = text.trim().take(LONGEST)
        synchronized(this) {
            if (t == (text(m) ?: "")) return
            val by = book.by.clone()
            // A note under this number may belong to a photo that had it before.
            val other = by[m.id]?.takeIf { !it.fits(m) }
            if (t.isEmpty()) by.remove(m.id) else by.put(m.id, Note(m.id, m.name, m.size, m.path, m.volume, t))
            keep(by, book.lost + listOfNotNull(other))
        }
        Library.changed()
    }

    /** Moving to another storage makes a new file, and the note goes with it. */
    fun hand(from: Long, to: Long) = synchronized(this) {
        val n = book.by[from] ?: return@synchronized
        keep(book.by.clone().apply { remove(from); put(to, n.copy(id = to, gone = 0)) }, book.lost)
    }

    // The locked album takes the notes of its photos with it and brings them back.

    /** Notes on these photos, also if the photos were just found to be gone. */
    fun about(ids: Set<Long>): List<JSONObject> = book.let { b -> b.by.valueIterator().asSequence() + b.lost }.filter { it.id in ids }.map { it.json() }.toList()

    fun give(some: List<JSONObject>) = synchronized(this) {
        if (some.isEmpty()) return
        val by = book.by.clone()
        some.map { note(it).copy(gone = 0) }.forEach { by.put(it.id, it) }
        keep(by, book.lost)
    }

    fun drop(some: List<JSONObject>) = synchronized(this) {
        val gone = some.mapTo(HashSet()) { it.getLong("id") to it.getString("text") }
        val by = LongSparseArray<Note>()
        book.by.forEach { id, n -> if (id to n.text !in gone) by.put(id, n) }
        val lost = book.lost.filter { it.id to it.text !in gone }
        if (by.size() != book.by.size() || lost.size != book.lost.size) keep(by, lost)
    }

    /** Follows photos that were renamed, moved or given a new number, and drops notes whose photos have been gone for long. */
    fun check(all: List<Media>, trash: List<Media>, mounted: Set<String>, now: Long = System.currentTimeMillis()) {
        val b = book
        if (b.by.size() == 0 && b.lost.isEmpty()) return
        val here = ArrayList<Media>()
        val named = HashMap<String, ArrayList<Media>>()
        for (n in b.by.valueIterator().asSequence() + b.lost) named[n.name] = ArrayList()
        for (list in listOf(all, trash)) for (m in list) { if (b.by.indexOfKey(m.id) >= 0) here += m; named[m.name]?.add(m) }
        val moved = synchronized(this) {
            if (book !== b) return check(all, trash, mounted, now)
            val by = LongSparseArray<Note>()
            for (m in here) b.by[m.id]?.takeIf { it.fits(m) }?.let { by.put(m.id, it.on(m)) }
            val lost = ArrayList<Note>()
            for (n in b.by.valueIterator().asSequence().filter { by.indexOfKey(it.id) < 0 }.toList() + b.lost) {
                val m = named[n.name]!!.filter { it.size == n.size && by.indexOfKey(it.id) < 0 }.let { l -> l.firstOrNull { it.path == n.path } ?: l.firstOrNull() }
                if (m != null) by.put(m.id, n.on(m))
                else if (n.volume !in mounted) lost += n
                else if (n.gone == 0L) lost += n.copy(gone = now)
                else if (now - n.gone < PATIENCE) lost += n
            }
            val same = lost == b.lost && by.size() == b.by.size() && (0 until by.size()).all { by.valueAt(it) == b.by[by.keyAt(it)] }
            if (!same) keep(by, lost)
            !same
        }
        if (moved) Library.changed()
    }

    private val marks = Regex("[\\p{M}\u0640]+")

    /** Lower case, without accents or Arabic vowel signs, and with one spelling for letters that are often swapped. */
    fun plain(s: String): String {
        val low = s.lowercase(Locale.ROOT)
        if (low.all { it.code < 128 }) return low
        val t = StringBuilder(marks.replace(Normalizer.normalize(low, Normalizer.Form.NFKD), ""))
        for (i in t.indices) t[i] = when (val c = t[i]) {
            'ٱ' -> 'ا'; 'ى', 'ی' -> 'ي'; 'ة' -> 'ه'; 'ک' -> 'ك'
            else -> if (c.code > 127 && c.isDigit()) '0' + Character.digit(c, 10) else c
        }
        return t.toString()
    }
}
