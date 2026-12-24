package space.vortexmc.sleeve

import android.app.Activity
import android.app.PendingIntent
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.provider.MediaStore.MediaColumns
import android.provider.Settings
import android.util.Log
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts.StartIntentSenderForResult
import androidx.exifinterface.media.ExifInterface
import java.io.File
import java.io.IOException
import java.util.concurrent.Executors

/**
 * Everything that changes files. Android asks the user to confirm each change to files other apps made, unless
 * "Media management" is turned on for this app.
 */
class Actions(private val s: Screen) {
    private var pending: ((Boolean) -> Unit)? = null
    private val launcher = s.registerForActivityResult(StartIntentSenderForResult()) { r ->
        pending.also { pending = null }?.invoke(r.resultCode == Activity.RESULT_OK)
    }
    private val resolver get() = s.applicationContext.contentResolver

    /** Android limits how many files one request can hold, so big selections go through in parts. */
    private fun request(uris: List<Uri>, make: (List<Uri>) -> PendingIntent, refused: () -> Unit = {}, always: () -> Unit = {}, done: (List<Uri>) -> Unit) {
        val parts = uris.chunked(1000)
        val granted = ArrayList<Uri>()
        fun next(i: Int) {
            fun end() { if (granted.isNotEmpty()) done(granted) else refused(); always() }
            if (i == parts.size) return end()
            pending = { ok -> if (ok) { granted += parts[i]; next(i + 1) } else end() }
            try {
                launcher.launch(IntentSenderRequest.Builder(make(parts[i]).intentSender).build())
            } catch (e: Exception) {
                Log.w("Sleeve", "Request failed", e)
                pending = null
                s.notice("Android refused this change")
                Library.refreshSoon()
                refused(); always()
            }
        }
        next(0)
    }

    fun write(items: List<Media>, refused: () -> Unit = {}, then: (List<Media>) -> Unit) =
        request(items.map { it.uri }, { MediaStore.createWriteRequest(resolver, it) }, refused) { ok ->
            val set = ok.toSet(); then(items.filter { it.uri in set })
        }

    fun trash(items: List<Media>, done: () -> Unit = {}) = trash(items, { "Moved ${count(it)} to trash" }, done)

    /** [say] makes the notice from how many there were. */
    fun trash(items: List<Media>, say: (Int) -> String, done: () -> Unit) =
        request(items.map { it.uri }, { MediaStore.createTrashRequest(resolver, it, true) }) { ok ->
            Library.refreshSoon(); done()
            if (s.isFinishing) unsaid = { it.actions.trashed(ok, say(ok.size)) } else trashed(ok, say(ok.size))
        }

    /** Tells that these are in the trash now, and offers to take them out again. */
    fun trashed(uris: List<Uri>, message: String) = s.notice(message, "Undo") {
        request(uris, { MediaStore.createTrashRequest(resolver, it, false) }) { Library.refreshSoon() }
    }

    fun restore(items: List<Media>, done: () -> Unit = {}) =
        request(items.map { it.uri }, { MediaStore.createTrashRequest(resolver, it, false) }) { ok ->
            Library.refreshSoon(); done(); s.notice("Restored ${count(ok.size)}")
        }

    fun erase(items: List<Media>, done: () -> Unit = {}) = s.ask(
        "Delete ${count(items.size)} for good?", "This frees ${bytes(items.sumOf { it.size })} and can't be undone.", "Delete"
    ) {
        request(items.map { it.uri }, { MediaStore.createDeleteRequest(resolver, it) }) { ok ->
            Library.refreshSoon(); done(); s.notice("Deleted ${count(ok.size)}")
        }
    }

    /** Asks Android to delete the originals of photos that were locked, not to trash them. [then] is called whatever the answer was. */
    fun remove(items: List<Media>, then: () -> Unit) = request(items.map { it.uri }, { MediaStore.createDeleteRequest(resolver, it) }, always = then) {}

    fun favorite(items: List<Media>, on: Boolean = !items.all { it.favorite }, done: () -> Unit = {}) =
        request(items.map { it.uri }, { MediaStore.createFavoriteRequest(resolver, it, on) }) { Library.refreshSoon(); done() }

    fun share(items: List<Media>) = Sharing.send(s, items)

    // Moving and copying

    /** Asks where to, then moves or copies there. */
    fun choose(items: List<Media>, move: Boolean, done: () -> Unit = {}) {
        val sheet = Sheet(s, if (move) "Move ${count(items.size)}" else "Copy ${count(items.size)}")
        sheet.item("New album", R.drawable.ic_plus) {
            s.askName("New album", "", if (move) "Move" else "Copy") { put(items, "Pictures/$it/", MediaStore.VOLUME_EXTERNAL_PRIMARY, move, done) }
        }
        val from = items.mapTo(HashSet()) { it.bucketId }
        val pinned = Prefs.ids("pinned")
        Library.albums.filter { allowed(it.path) && !(from.size == 1 && it.id in from) }
            .sortedWith(compareBy<Album> { it.id !in pinned }.thenByDescending { it.items[0].taken })
            .forEach { a -> sheet.item(a.name, R.drawable.ic_albums, a.path.trimEnd('/')) { put(items, a.path, a.volume, move, done) } }
        sheet.show()
    }

    /** The camera and the screenshot tool would just make their folder again, so those keep their names. */
    fun canRename(a: Album) = allowed(a.path) && a.path != "DCIM/Camera/" && !a.items[0].screenshot

    fun renameAlbum(a: Album) = s.askName("Rename album", a.name, "Rename") { name ->
        val parent = a.path.trimEnd('/').substringBeforeLast('/')
        if (name != a.name) send(a.items, "$parent/$name/", a.volume, true, { Slot.renamed(a.path, "$parent/$name/") }, undone = { Slot.renamed("$parent/$name/", a.path) })
    }

    fun put(items: List<Media>, path: String, volume: String, move: Boolean, done: () -> Unit) = send(items, path, volume, move, done)

    /**
     * [done] runs once Android allows it, or [refused] if it doesn't. [ended] tells how many it worked for, and [undone] that the user
     * has taken a move back.
     */
    fun send(
        items: List<Media>, path: String, volume: String, move: Boolean, done: () -> Unit,
        refused: () -> Unit = {}, ended: (Int) -> Unit = {}, undone: () -> Unit = {},
    ) {
        val work = { list: List<Media> ->
            done()
            // Most moves are over before this could be read.
            val slow = Runnable { if (!s.isDestroyed) s.notice(if (move) "Moving ${count(list.size)}" else "Copying ${count(list.size)}") }
            main.postDelayed(slow, 400)
            worker.execute {
                val made = ArrayList<Pair<Media, Uri>>()
                for (m in list) (if (move) moveOne(m, path, volume, list.size == 1) else copyOne(m, path, volume))?.let { made += m to it }
                val name = path.trimEnd('/').substringAfterLast('/')
                main.post {
                    main.removeCallbacks(slow)
                    Library.refreshSoon()
                    ended(made.size)
                    if (s.isDestroyed) return@post
                    val verb = if (move) "Moved" else "Copied"
                    val said = when {
                        made.size == list.size -> if (made.size == 1) "$verb to $name" else "$verb ${count(made.size)} to $name"
                        list.size == 1 -> if (move) "Couldn't move it to $name" else "Couldn't copy it to $name"
                        else -> "$verb ${made.size} of ${list.size} to $name. The rest stayed where they were."
                    }
                    if (move && made.isNotEmpty() && made.all { (m, at) -> at != m.uri || allowed(m.path) }) s.notice(said, "Undo") { takeBack(made, undone) }
                    else s.notice(said)
                }
            }
            Unit
        }
        if (move) write(items, refused, work) else work(items)
    }

    /** Usually Android still allows changes to files that were just moved. If not, it asks again. */
    private fun takeBack(moved: List<Pair<Media, Uri>>, undone: () -> Unit, asked: Boolean = false) {
        worker.execute {
            val left = moved.filterNot { (m, at) -> backOne(m, at) }
            main.post {
                Library.refreshSoon()
                if (left.size < moved.size) undone()
                if (left.isEmpty() || s.isDestroyed) return@post
                if (asked) s.notice("Couldn't move ${count(left.size)} back")
                else write(left.map { it.first }) { ok -> takeBack(left.filter { it.first in ok }, undone, true) }
            }
        }
    }

    private fun backOne(m: Media, at: Uri): Boolean = try {
        if (at == m.uri) resolver.update(m.uri, ContentValues().apply { put(MediaColumns.RELATIVE_PATH, m.path); put(MediaColumns.DISPLAY_NAME, m.name) }, null, null) == 1
        else if (resolver.update(m.uri, ContentValues().apply { put(MediaColumns.IS_TRASHED, 0) }, Bundle().apply { putInt(MediaStore.QUERY_ARG_MATCH_TRASHED, MediaStore.MATCH_INCLUDE) }) == 1) {
            Notes.hand(ContentUris.parseId(at), m.id)
            resolver.delete(at, null, null)
            true
        } else false
    } catch (e: Exception) { Log.i("Sleeve", "Moving back failed: ${e.message}"); false }

    /**
     * Returns the moved file, which is a new one if it had to be copied. Android can't move a file back into a folder that isn't
     * [allowed], so [careful] copies it from there, and going back only takes the original out of the trash.
     */
    private fun moveOne(m: Media, path: String, volume: String, careful: Boolean): Uri? {
        if (m.path == path && m.volume == volume) return m.uri
        if (m.volume == volume && (!careful || allowed(m.path) || m.size > 200_000_000)) try {
            if (resolver.update(m.uri, ContentValues().apply { put(MediaColumns.RELATIVE_PATH, path) }, null, null) == 1) return m.uri
        } catch (e: Exception) { Log.i("Sleeve", "Direct move failed, copying instead: ${e.message}") }
        // The original only goes to the trash once the copy is complete.
        val copy = copyOne(m, path, volume) ?: return null
        return try {
            check(resolver.update(m.uri, ContentValues().apply { put(MediaColumns.IS_TRASHED, 1) }, null, null) == 1)
            Notes.hand(m.id, ContentUris.parseId(copy))
            if (m.favorite) try { resolver.update(copy, ContentValues().apply { put(MediaColumns.IS_FAVORITE, 1) }, null, null) } catch (e: Exception) { Log.i("Sleeve", "Couldn't keep the heart: ${e.message}") }
            copy
        } catch (e: Exception) { resolver.delete(copy, null, null); null }
    }

    private fun copyOne(m: Media, path: String, volume: String): Uri? {
        val into = if (m.video) MediaStore.Video.Media.getContentUri(volume) else MediaStore.Images.Media.getContentUri(volume)
        var made: Uri? = null
        return try {
            made = resolver.insert(into, ContentValues().apply {
                put(MediaColumns.DISPLAY_NAME, m.name); put(MediaColumns.MIME_TYPE, m.mime)
                put(MediaColumns.RELATIVE_PATH, path); put(MediaColumns.IS_PENDING, 1); put(MediaColumns.DATE_TAKEN, m.taken)
            })!!
            val copied = resolver.openInputStream(original(m))!!.use { i -> resolver.openOutputStream(made, "w")!!.use { i.copyTo(it, 1 shl 17) } }
            if (copied != m.size && m.size > 0) throw IOException("Copied $copied of ${m.size} bytes")
            finish(made, m.modified)
            made
        } catch (e: Exception) {
            Log.w("Sleeve", "Copy failed", e)
            made?.let { resolver.delete(it, null, null) }
            null
        }
    }

    /** Without this, Android hands out photos with their location blanked, and a copy would lose it. */
    private fun original(m: Media) = if (m.video) m.uri else try {
        MediaStore.setRequireOriginal(m.uri).also { resolver.openFileDescriptor(it, "r")!!.close() }
    } catch (e: Exception) { m.uri }

    fun finish(uri: Uri, modified: Long) = publish(s.applicationContext, uri, modified)

    fun rename(m: Media) {
        val dot = m.name.lastIndexOf('.').takeIf { it > 0 } ?: m.name.length
        s.askName("Rename", m.name.substring(0, dot), "Rename") { name ->
            write(listOf(m)) {
                worker.execute {
                    val ok = try {
                        resolver.update(m.uri, ContentValues().apply { put(MediaColumns.DISPLAY_NAME, name + m.name.substring(dot)) }, null, null) == 1
                    } catch (e: Exception) { false }
                    main.post { Library.refreshSoon(); if (!ok) s.notice("Couldn't rename it. That name may already be taken.") }
                }
            }
        }
    }

    /** Turns the photo by changing its orientation tag, so no quality is lost. */
    fun rotate(m: Media, done: () -> Unit) = write(listOf(m)) {
        worker.execute {
            val ok = try {
                resolver.openFileDescriptor(m.uri, "rw")!!.use { f ->
                    ExifInterface(f.fileDescriptor).apply {
                        // rotate() does nothing to a photo that has no orientation yet.
                        if (getAttributeInt(ExifInterface.TAG_ORIENTATION, 0) == ExifInterface.ORIENTATION_UNDEFINED) resetOrientation()
                        rotate(90); saveAttributes()
                    }
                }
                File(dataPath(m.uri)!!).let { f ->
                    f.setLastModified(maxOf(m.modified + 1000, 1000))
                    MediaScannerConnection.scanFile(s.applicationContext, arrayOf(f.path), null) { _, _ -> Library.refreshSoon() }
                }
                true
            } catch (e: Exception) { Log.w("Sleeve", "Rotate failed", e); false }
            main.post { Library.refreshSoon(); if (ok) done() else s.notice("Couldn't rotate this photo") }
        }
    }

    private fun dataPath(uri: Uri) = resolver.query(uri, arrayOf(MediaColumns.DATA), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null }

    fun setAs(m: Media) = open(Intent(Intent.ACTION_ATTACH_DATA).setDataAndType(m.uri, m.mime).putExtra("mimeType", m.mime))
    fun openWith(m: Media) = open(Intent(Intent.ACTION_VIEW).setDataAndType(m.uri, m.mime))
    fun editWith(m: Media) = open(Intent(Intent.ACTION_EDIT).setDataAndType(m.uri, m.mime).addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION))

    fun open(i: Intent) {
        try { s.startActivity(Intent.createChooser(i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), null)) }
        catch (e: Exception) { s.notice("No app can open this") }
    }

    val silent get() = Build.VERSION.SDK_INT >= 31 && MediaStore.canManageMedia(s)
    fun askForSilence() {
        if (Build.VERSION.SDK_INT < 31) return
        try { s.startActivity(Intent(Settings.ACTION_REQUEST_MANAGE_MEDIA, Uri.parse("package:${s.packageName}"))) }
        catch (e: Exception) { s.notice("This phone doesn't offer that setting") }
    }

    companion object {
        /** A notice from a screen that closed itself, for the next one to show. */
        var unsaid: ((Screen) -> Unit)? = null
        private val worker = Executors.newSingleThreadExecutor()
        private val main = Handler(Looper.getMainLooper())
        /** Android only lets apps put photos and videos inside these folders. */
        fun allowed(path: String) = path.startsWith("DCIM/") || path.startsWith("Pictures/")

        /** Publishes a new file and gives it the original's date, so it lands in the right place on the timeline. */
        fun publish(c: Context, uri: Uri, modified: Long) {
            val resolver = c.contentResolver
            resolver.update(uri, ContentValues().apply { put(MediaColumns.IS_PENDING, 0) }, null, null)
            resolver.query(uri, arrayOf(MediaColumns.DATA), null, null, null)?.use { q ->
                if (q.moveToFirst()) q.getString(0)?.let { File(it).setLastModified(modified); MediaScannerConnection.scanFile(c, arrayOf(it), null, null) }
            }
        }

        fun count(n: Int) = if (n == 1) "1 item" else "$n items"
    }
}
