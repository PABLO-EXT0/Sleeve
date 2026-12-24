package space.vortexmc.sleeve

import android.app.ActivityManager
import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.provider.MediaStore.MediaColumns
import android.util.Log
import androidx.exifinterface.media.ExifInterface
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.concurrent.Executors
import kotlin.math.sqrt

/**
 * Saved recipes. An edited photo is a new file next to its original, which is never written to. The recipe is remembered, so
 * the edit can be opened and changed again, copied to other photos, or dropped.
 */
object Edits {
    class Open(val original: Media, val edit: Edit)

    /** Names and sizes are kept too, because Android can give an old number to a new file. */
    private class Record(val id: Long, val name: String, val from: Long, val fromName: String, val fromSize: Long, val edit: Edit) {
        fun json(): JSONObject = JSONObject().put("id", id).put("name", name).put("from", from).put("fromName", fromName).put("fromSize", fromSize).put("edit", edit.json())
    }

    private lateinit var file: File
    private val records: HashMap<Long, Record> by lazy(::read)
    private val worker = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())

    fun init(c: Context) { file = File(c.filesDir, "edits.json") }

    private fun of(o: JSONObject) = Record(o.getLong("id"), o.getString("name"), o.getLong("from"), o.getString("fromName"), o.getLong("fromSize"), Edit.of(o.getJSONObject("edit")))

    private fun read() = HashMap<Long, Record>().apply {
        try {
            if (file.exists()) JSONArray(file.readText()).let { a ->
                for (i in 0 until a.length()) a.getJSONObject(i).let { o ->
                    of(o).let { put(it.id, it) }
                }
            }
        } catch (e: Exception) { Log.w("Sleeve", "Reading saved edits failed", e) }
    }

    private fun remember(r: Record) = synchronized(records) {
        records[r.id] = r
        write()
    }

    private fun write() {
        val fresh = File(file.path + ".new")
        fresh.writeText(JSONArray().also { a -> records.values.forEach { a.put(it.json()) } }.toString())
        fresh.renameTo(file)
    }

    // The locked album takes the recipes of its photos with it and brings them back.

    /** Recipes made from or for one of these photos. */
    fun about(ids: Set<Long>): List<JSONObject> = synchronized(records) { records.values.filter { it.id in ids || it.from in ids }.map { it.json() } }
    fun give(some: List<JSONObject>) = synchronized(records) { some.map(::of).forEach { records[it.id] = it }; write() }
    fun drop(some: List<JSONObject>) = synchronized(records) {
        val gone = some.map(::of).filter { o -> records[o.id]?.let { it.name == o.name && it.from == o.from } == true }
        if (gone.isNotEmpty()) { gone.forEach { records.remove(it.id) }; write() }
    }

    private fun record(m: Media): Record? = synchronized(records) { records[m.id] }?.takeIf { it.name == m.name }
    private fun original(r: Record): Media? = Library.all.firstOrNull { it.id == r.from && (it.name == r.fromName || it.size == r.fromSize) }

    /** What the editor should open for photo [id]: the photo itself, or for one edited here, its original with the recipe. */
    fun begin(id: Long): Open? = Library.all.firstOrNull { it.id == id }?.let(::begin)
    private fun begin(m: Media): Open {
        val r = record(m)
        return r?.let(::original)?.let { Open(it, r.edit) } ?: Open(m, Edit())
    }

    /** True for a photo this app edited whose original is still there. */
    fun edited(m: Media): Boolean = record(m)?.let(::original) != null

    // Saving

    /** Saves the recipe as a picture and reports its id. Photo [opened] is updated if it is an edited copy, otherwise a copy is made. */
    fun save(s: Screen, original: Media, opened: Long, e: Edit, done: (Long?) -> Unit) = worker.execute {
        val copy = if (opened == original.id) null else Library.all.firstOrNull { it.id == opened }
        val made = if (copy != null && e.untouched) { if (bin(s, copy, true)) original.id else null } else make(s, original, copy, e)
        main.post { Library.refreshSoon(); done(made) }
    }

    private fun make(s: Screen, m: Media, copy: Media?, e: Edit): Long? {
        val app = s.applicationContext
        // Everything is finished in a private file first, so a full or slow storage can't leave half a photo behind.
        val temp = File.createTempFile("edit", null, app.cacheDir)
        return try {
            val png = m.mime == "image/png"
            render(app, m, e, png, temp)
            details(app, m, temp)
            val id = copy?.takeIf { it.mime == if (png) "image/png" else "image/jpeg" }?.takeIf { update(s, it, temp) }?.id ?: insert(s, m, png, temp)
            val name = app.contentResolver.query(copyUri(m, id), arrayOf(MediaColumns.DISPLAY_NAME), null, null, null)!!.use { it.moveToFirst(); it.getString(0) }
            remember(Record(id, name, m.id, m.name, m.size, e))
            id
        } catch (x: Exception) { Log.w("Sleeve", "Saving failed", x); null } catch (x: OutOfMemoryError) { Log.w("Sleeve", "Saving ran out of memory"); null
        } finally { temp.delete() }
    }

    private fun copyUri(m: Media, id: Long) = m.copy(id = id, volume = "external").uri

    private fun render(c: Context, m: Media, e: Edit, png: Boolean, to: File) {
        // Two copies of the picture are in memory at once, 4 bytes for each pixel. This keeps them under a tenth of the phone's memory.
        val memory = ActivityManager.MemoryInfo().also { c.getSystemService(ActivityManager::class.java).getMemoryInfo(it) }.totalMem
        val room = maxOf(12_000_000L, memory / 80)
        val shape = if (m.width > 0 && m.height > 0) m.width.toDouble() / m.height else 1.0
        val long = sqrt(room * maxOf(shape, 1 / shape)).toInt()
        val src = decode(c, m.uri, long) ?: decode(c, m.uri, 4000) ?: error("Can't read ${m.mime}")
        val out = Render.photo(src, e, true)
        to.outputStream().buffered(1 shl 16).use { check(out.compress(if (png) Bitmap.CompressFormat.PNG else Bitmap.CompressFormat.JPEG, 95, it)) }
        out.recycle()
    }

    private fun insert(s: Screen, m: Media, png: Boolean, from: File): Long {
        val resolver = s.applicationContext.contentResolver
        val home = m.path.startsWith("DCIM/") || m.path.startsWith("Pictures/")
        fun row(volume: String) = resolver.insert(MediaStore.Images.Media.getContentUri(volume), ContentValues().apply {
            put(MediaColumns.DISPLAY_NAME, m.name.substringBeforeLast('.') + "_edit." + if (png) "png" else "jpg")
            put(MediaColumns.MIME_TYPE, if (png) "image/png" else "image/jpeg")
            put(MediaColumns.RELATIVE_PATH, if (home) m.path else "Pictures/Edited/")
            put(MediaColumns.IS_PENDING, 1); put(MediaColumns.DATE_TAKEN, m.taken)
        })
        val uri = (try { if (home) row(m.volume) else null } catch (e: Exception) { null }) ?: row(MediaStore.VOLUME_EXTERNAL_PRIMARY) ?: error("No place for the copy")
        try {
            resolver.openOutputStream(uri, "w")!!.use { o -> from.inputStream().use { it.copyTo(o, 1 shl 17) } }
            s.actions.finish(uri, m.modified)
        } catch (e: Exception) { resolver.delete(uri, null, null); throw e }
        return uri.lastPathSegment!!.toLong()
    }

    /** False if the copy no longer belongs to this app, for example after installing it again. */
    private fun update(s: Screen, copy: Media, from: File): Boolean = try {
        val resolver = s.applicationContext.contentResolver
        resolver.openOutputStream(copy.uri, "wt")!!.use { o -> from.inputStream().use { it.copyTo(o, 1 shl 17) } }
        s.actions.finish(copy.uri, copy.modified + 1000) // A new date, so no old thumbnail is shown.
        true
    } catch (e: SecurityException) { false }

    /** Keeps the date, camera and [place] of the original. */
    fun details(c: Context, m: Media, to: File, place: Boolean = true) = try {
        val resolver = c.contentResolver
        val from = try { MediaStore.setRequireOriginal(m.uri).also { resolver.openInputStream(it)!!.close() } } catch (e: Exception) { m.uri }
        val old = resolver.openInputStream(from)!!.use { ExifInterface(it) }
        ExifInterface(to).apply {
            TAGS.forEach { t -> if (place || !t.startsWith("GPS")) old.getAttribute(t)?.let { setAttribute(t, it) } }
            if (old.getAttribute(ExifInterface.TAG_DATETIME_ORIGINAL) == null) setAttribute(ExifInterface.TAG_DATETIME_ORIGINAL, SimpleDateFormat("yyyy:MM:dd HH:mm:ss", Locale.US).format(m.taken))
            saveAttributes()
        }
    } catch (e: Exception) { Log.w("Sleeve", "Couldn't copy photo details", e) }

    // Going back

    /** Android lets an app put its own files in the trash without asking. */
    private fun bin(s: Screen, m: Media, on: Boolean) = try {
        s.applicationContext.contentResolver.update(m.uri, ContentValues().apply { put(MediaColumns.IS_TRASHED, if (on) 1 else 0) },
            android.os.Bundle().apply { putInt(MediaStore.QUERY_ARG_MATCH_TRASHED, MediaStore.MATCH_INCLUDE) }) == 1
    } catch (e: Exception) { false }

    /** Moves the edited copy to the trash. Its original is next to it. */
    fun revert(s: Screen, m: Media) = worker.execute {
        val ok = bin(s, m, true)
        main.post {
            if (!ok) return@post s.actions.trash(listOf(m))
            Library.refreshSoon()
            if (!s.isDestroyed) s.notice("Edit removed, this is the original", "Undo") { worker.execute { bin(s, m, false); main.post { Library.refreshSoon() } } }
        }
    }

    // Colours for other photos

    val hasLook get() = Prefs.look != null

    /** Remembers the colours of an edited photo, for [paste]. */
    fun copyLook(s: Screen, m: Media) {
        val look = record(m)?.edit?.look ?: Look()
        if (look == Look()) return s.notice("This photo has no color changes to copy")
        Prefs.look = look.json().toString()
        s.notice("Colors copied. Now select photos and tap Paste colors.")
    }

    /** Puts the remembered colours on these photos. Crops and drawings are never copied, and what the photos already have is kept. */
    fun paste(s: Screen, items: List<Media>, done: () -> Unit = {}) {
        val look = try { Look.of(JSONObject(Prefs.look ?: return)) } catch (e: Exception) { return }
        done()
        var stop = false
        var ok = 0
        for ((i, m) in items.withIndex()) worker.execute {
            if (stop) return@execute
            main.post { if (!s.isDestroyed && !stop) s.notice(if (items.size == 1) "Adding colors" else "Adding colors, ${i + 1} of ${items.size}", if (items.size == 1) null else "Stop") { stop = true } }
            val open = begin(m)
            if (make(s, open.original, m.takeIf { open.original.id != m.id }, open.edit.copy(look = look)) != null) ok++
            main.post { Library.refreshSoon() }
        }
        worker.execute {
            main.post {
                if (!s.isDestroyed) s.notice(if (ok == items.size || stop) "Added colors to ${Actions.count(ok)}. The originals are still there." else "Added colors to $ok of ${items.size}. The others couldn't be changed.")
            }
        }
    }

    fun decode(c: Context, uri: Uri, max: Int): Bitmap? = try {
        ImageDecoder.decodeBitmap(ImageDecoder.createSource(c.contentResolver, uri)) { d, i, _ ->
            d.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            val big = maxOf(i.size.width, i.size.height)
            if (big > max) d.setTargetSize(maxOf(1, (i.size.width.toLong() * max / big).toInt()), maxOf(1, (i.size.height.toLong() * max / big).toInt()))
        }
    } catch (e: Exception) { null } catch (e: OutOfMemoryError) { null }

    private val TAGS = arrayOf(
        ExifInterface.TAG_DATETIME_ORIGINAL, ExifInterface.TAG_OFFSET_TIME_ORIGINAL, ExifInterface.TAG_SUBSEC_TIME_ORIGINAL, ExifInterface.TAG_DATETIME,
        ExifInterface.TAG_MAKE, ExifInterface.TAG_MODEL, ExifInterface.TAG_F_NUMBER, ExifInterface.TAG_EXPOSURE_TIME,
        ExifInterface.TAG_PHOTOGRAPHIC_SENSITIVITY, ExifInterface.TAG_FOCAL_LENGTH,
        ExifInterface.TAG_GPS_LATITUDE, ExifInterface.TAG_GPS_LATITUDE_REF, ExifInterface.TAG_GPS_LONGITUDE, ExifInterface.TAG_GPS_LONGITUDE_REF,
    )
}
