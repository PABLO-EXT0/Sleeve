package space.vortexmc.sleeve

import android.content.ClipData
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.util.Log
import androidx.core.content.FileProvider
import java.io.File
import java.io.FileInputStream
import java.io.RandomAccessFile
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

/** Hands the copies made for sharing to the chosen app. */
class Copies : FileProvider()

/** Something ready to be sent. [placed] if it may still show where it was taken, although it shouldn't. */
class Ready(val uri: Uri, val mime: String, val placed: Boolean = false)

/** One send. Whatever has to be changed is changed in copies, which get a folder of their own. */
class Parcel(private val c: Context, val items: List<Media>) {
    private val folder = File(Sharing.folder(c), "${System.currentTimeMillis()}-${next.incrementAndGet()}")
    private class Copy(val file: File?)
    private val copies = ConcurrentHashMap<Pair<Media, Shrink>, Copy>()
    @Volatile var stopped = false; private set
    private val busy = AtomicInteger()

    private fun place(m: Media, size: String) = File(folder, "${items.indexOf(m)}$size")
    private fun copy(m: Media, s: Shrink) = copies.computeIfAbsent(m to s) { Copy(s.copy(c, m, place(m, s.name))) }.file

    /** Deletes the copies that were made. Only for a parcel that never went out. */
    fun stop() { stopped = true; if (busy.get() == 0) Sharing.pool.execute { folder.deleteRecursively() } }

    private fun work(job: () -> Unit) {
        busy.incrementAndGet()
        Sharing.pool.execute {
            try { if (!stopped) job() } finally { if (busy.decrementAndGet() == 0 && stopped) folder.deleteRecursively() }
        }
    }

    /**
     * About how many bytes all items have at this size. Some of them are really made smaller to find out, and those copies are used if the
     * size is chosen. Videos count as they are.
     */
    fun estimate(s: Shrink, done: (Long) -> Unit) = work {
        var sum = 0L
        for ((png, group) in items.groupBy { if (it.video || it.mime == "image/gif") null else it.mime == "image/png" }) {
            if (png == null) { sum += group.sumOf { it.size }; continue }
            val tried = if (group.size <= SAMPLES) group else group.sortedBy { it.size }.let { l -> List(SAMPLES) { l[(it * 2 + 1) * l.size / (SAMPLES * 2)] } }
            val sizes = tried.associateWith { if (stopped) return@work; copy(it, s)?.length() ?: it.size }
            val each = sizes.values.sum().toDouble() / tried.sumOf { pixels(it, s) }
            sum += group.sumOf { sizes[it] ?: minOf(it.size, (each * pixels(it, s)).toLong()) }
        }
        if (!stopped) main.post { done(sum) }
    }

    private fun pixels(m: Media, s: Shrink) = if (m.width < 1 || m.height < 1) 1.0 else s.scale(m.width, m.height).toDouble().let { it * it * m.width * m.height }

    /** Makes everything ready on two threads. [at] gets the number of finished items, with a part for the one being copied, and is called on any thread. */
    fun fill(s: Shrink?, hide: Boolean, at: (Float) -> Unit, done: (List<Ready>) -> Unit) {
        val out = arrayOfNulls<Ready>(items.size)
        val made = AtomicInteger()
        items.forEachIndexed { i, m ->
            work {
                out[i] = try { ready(m, s, hide) { at(made.get() + it) } } catch (e: Exception) { Log.w("Sleeve", "Not ready", e); Ready(m.uri, m.mime, hide) }
                val n = made.incrementAndGet()
                at(n.toFloat())
                if (n == items.size) main.post { if (!stopped) done(out.map { it!! }) }
            }
        }
    }

    private fun ready(m: Media, s: Shrink?, hide: Boolean, at: (Float) -> Unit): Ready {
        s?.let { copy(m, it) }?.let { f ->
            Edits.details(c, m, f, !hide)
            if (f.length() < m.size && (!hide || wipe(f))) return Ready(share(f), if (f.extension == "png") "image/png" else "image/jpeg")
        }
        return if (hide) hidden(m, at) else Ready(m.uri, m.mime)
    }

    private fun wipe(f: File) = try { RandomAccessFile(f, "rw").use { Place.wipe(it.channel) } } catch (e: Exception) { false }

    /** The original if it has no place, otherwise a copy without it. */
    private fun hidden(m: Media, at: (Float) -> Unit): Ready {
        val f = File(place(m, "").apply { mkdirs() }, m.name)
        try {
            // Without this permission Android blanks the place for this app, but the one that gets the photo may be allowed to see it.
            val whole = try { MediaStore.setRequireOriginal(m.uri).also { c.contentResolver.openFileDescriptor(it, "r")!!.close() } } catch (e: Exception) { null }
            c.contentResolver.openFileDescriptor(whole ?: m.uri, "r")!!.use { p ->
                FileInputStream(p.fileDescriptor).use { from ->
                    val seen = Place.look(from.channel)
                    if (whole != null && seen == Place.Seen.NONE) return Ready(m.uri, m.mime)
                    if (m.video && seen == Place.Seen.UNSURE) return Ready(m.uri, m.mime, true)
                    val size = from.channel.size()
                    f.outputStream().channel.use { to ->
                        var n = 0L
                        while (n < size) {
                            if (stopped) return Ready(m.uri, m.mime)
                            val got = from.channel.transferTo(n, minOf(size - n, 8L shl 20), to)
                            check(got > 0)
                            n += got; at(n.toFloat() / size * 0.99f)
                        }
                    }
                }
            }
            if (wipe(f)) return Ready(share(f), m.mime)
        } catch (e: Exception) { Log.w("Sleeve", "Copying for sharing failed", e) }
        f.delete()
        return (if (m.video) null else redrawn(m)) ?: Ready(m.uri, m.mime, true)
    }

    /** For photos in formats this app can't clean: a JPEG of the same size, which starts without any details. */
    private fun redrawn(m: Media): Ready? = try {
        val f = File(place(m, ""), m.name.substringBeforeLast('.') + ".jpg")
        Shrink.read(c, m.uri)?.let { b ->
            f.outputStream().buffered(1 shl 16).use { check(b.compress(Bitmap.CompressFormat.JPEG, 95, it)) }
            b.recycle()
            Edits.details(c, m, f, false)
            if (wipe(f)) Ready(share(f), "image/jpeg") else null
        }
    } catch (e: Exception) { null } catch (e: OutOfMemoryError) { null }

    private fun share(f: File) = FileProvider.getUriForFile(c, "${c.packageName}.copies", f)

    private companion object {
        const val SAMPLES = 5
        val next = AtomicInteger()
        val main = Handler(Looper.getMainLooper())
    }
}

object Sharing {
    val pool = Executors.newFixedThreadPool(2)
    fun folder(c: Context) = File(c.cacheDir, "share")

    /** Old copies go after a day, because an app may still be sending them until then. */
    fun tidy(c: Context) = pool.execute {
        folder(c).listFiles()?.forEach { if (System.currentTimeMillis() - it.lastModified() > 86_400_000) it.deleteRecursively() }
    }

    /** Sends [items] through [out], which is Android's share menu unless something else is given. Copies are only made if they have to be. */
    fun send(
        s: Screen, items: List<Media>, size: Shrink? = null, hide: Boolean = Prefs.hidePlace, parcel: Parcel = Parcel(s.applicationContext, items),
        out: (Intent) -> Unit = { s.startActivity(chooser(s, it)) },
    ) {
        if (size == null && !hide) return hand(s, items.map { Ready(it.uri, it.mime) }, out)
        tidy(s.applicationContext)
        val wait = Waiting(s, if (items.size == 1) "Getting it ready" else "Getting ${items.size} ready", items.size) { parcel.stop() }
        parcel.fill(size, hide, wait::at) { l ->
            wait.done { hand(s, l, out) }
        }
    }

    /** Gives what is ready to [out], after asking if some of it still has a location that should have gone. */
    fun hand(s: Screen, l: List<Ready>, out: (Intent) -> Unit = { s.startActivity(chooser(s, it)) }) {
        fun go() {
            try { out(intent(s, l.map { it.uri }, l.map { it.mime })) }
            catch (e: RuntimeException) { s.notice(if (l.size > 1) "That's too many to share at once. Try fewer." else "Couldn't share this") }
        }
        val left = l.count { it.placed }
        if (left == 0) go() else s.ask(
            if (l.size == 1) "The location is still in there" else "The location is still in $left of ${l.size}",
            "Sleeve can't remove it from ${if (left == 1) "this file" else "these files"}, so whoever gets ${if (left == 1) "it" else "them"} may see where ${if (left == 1) "it was" else "they were"} taken.",
            "Send anyway",
        ) { go() }
    }

    /** Android's share menu, without Sleeve itself in it, and with Boxcar first if it is here and takes these. */
    fun chooser(c: Context, send: Intent): Intent {
        val boxcar = Boxcar.it.door(c, send)
        return Intent.createChooser(send, null).apply {
            // Once is enough for Boxcar, so it is left out further down.
            putExtra(Intent.EXTRA_EXCLUDE_COMPONENTS, listOfNotNull(ComponentName(c, ReceiveActivity::class.java), boxcar?.component).toTypedArray())
            if (boxcar != null) putExtra(Intent.EXTRA_INITIAL_INTENTS, arrayOf(boxcar))
        }
    }

    fun intent(c: Context, uris: List<Uri>, mimes: List<String>): Intent {
        val one = uris.size == 1
        return (if (one) Intent(Intent.ACTION_SEND).putExtra(Intent.EXTRA_STREAM, uris[0]) else Intent(Intent.ACTION_SEND_MULTIPLE).putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList(uris))).apply {
            type = when { one -> mimes[0]; mimes.all { it.startsWith("video/") } -> "video/*"; mimes.all { it.startsWith("image/") } -> "image/*"; else -> "*/*" }
            clipData = ClipData.newUri(c.contentResolver, "Photos", uris[0]).apply { uris.drop(1).forEach { addItem(ClipData.Item(it)) } }
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    }
}
