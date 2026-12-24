package space.vortexmc.sleeve

import android.content.ContentResolver
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.ImageDecoder
import android.graphics.Paint
import android.graphics.Rect
import android.os.CancellationSignal
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.util.Log
import android.util.LruCache
import android.util.Size
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.util.concurrent.LinkedBlockingDeque
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

/**
 * Square grid thumbnails. They are cut to the exact cell size and uploaded to the GPU off the main thread, so drawing one
 * while scrolling costs next to nothing. The newest request is served first, because that is what is on screen.
 */
object Thumbs {
    interface Target { var wanted: Key?; fun show(b: Bitmap, instant: Boolean) }
    data class Key(val id: Long, val modified: Long, val px: Int)

    private val main = Handler(Looper.getMainLooper())
    private val cache = object : LruCache<Key, Bitmap>((Runtime.getRuntime().maxMemory() / 3 / 1024).toInt().coerceIn(48_000, 160_000)) {
        override fun sizeOf(key: Key, value: Bitmap) = value.width * value.height * 4 / 1024 + 1
    }
    private val sizes = LinkedHashSet<Int>()

    private class Newest : LinkedBlockingDeque<Runnable>() {
        override fun offer(e: Runnable) = offerFirst(e)
    }
    private val threads = Runtime.getRuntime().availableProcessors().coerceIn(2, 6).let { n ->
        ThreadPoolExecutor(n, n, 5, TimeUnit.SECONDS, Newest()) { r ->
            Thread({ Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND + Process.THREAD_PRIORITY_MORE_FAVORABLE); r.run() }, "thumb")
        }.apply { allowCoreThreadTimeOut(true) }
    }

    fun peek(m: Media): Bitmap? = sizes.sortedDescending().firstNotNullOfOrNull { cache.get(Key(m.id, m.modified, it)) }

    fun load(c: Context, m: Media, px: Int, target: Target) {
        val key = Key(m.id, m.modified, px)
        if (target.wanted == key) return
        target.wanted = key
        sizes += px
        cache.get(key)?.let { target.show(it, true); return }
        // While the right size loads, any other size that is still around stands in for it.
        peek(m)?.let { target.show(it, true) }
        val resolver = c.applicationContext.contentResolver
        threads.execute {
            if (target.wanted != key) return@execute
            val b = cache.get(key) ?: make(resolver, m, px) ?: return@execute
            cache.put(key, b)
            if (m.locked && !Locked.open) cache.remove(key)
            main.post { if (target.wanted == key) target.show(b, false) }
        }
    }

    /** Tests put their own pictures here. */
    internal var make: (ContentResolver, Media, Int) -> Bitmap? = ::cut

    private fun cut(resolver: ContentResolver, m: Media, px: Int): Bitmap? = try {
        val src = if (m.locked) Locked.picture(m, px)!! else resolver.loadThumbnail(m.uri, Size(px, px), CancellationSignal())
        val side = minOf(src.width, src.height)
        val cut = Rect((src.width - side) / 2, (src.height - side) / 2, (src.width + side) / 2, (src.height + side) / 2)
        val out = Bitmap.createBitmap(px, px, Bitmap.Config.ARGB_8888)
        Canvas(out).drawBitmap(src, cut, Rect(0, 0, px, px), Paint(Paint.FILTER_BITMAP_FLAG))
        src.recycle()
        out.copy(Bitmap.Config.HARDWARE, false)?.also { out.recycle() } ?: out
    } catch (e: Exception) { null } catch (e: OutOfMemoryError) { cache.trimToSize(cache.maxSize() / 2); null }

    // The first screenful is kept in a file, so the next start shows it before Android has been asked for anything.

    private fun file(c: Context) = File(c.noBackupFilesDir, "thumbs")
    private var kept: List<Key> = emptyList()

    fun keep(c: Context, keys: List<Key>) {
        val have = keys.mapNotNull { k -> cache.get(k)?.let { k to it } }
        if (have.isEmpty() || have.map { it.first } == kept) return
        kept = have.map { it.first }
        val f = file(c.applicationContext)
        threads.execute {
            try {
                val bytes = ByteArrayOutputStream()
                DataOutputStream(bytes).run {
                    writeInt(have.size)
                    for ((k, b) in have) {
                        val one = ByteArrayOutputStream()
                        b.copy(Bitmap.Config.ARGB_8888, false).compress(Bitmap.CompressFormat.JPEG, 88, one)
                        writeLong(k.id); writeLong(k.modified); writeInt(k.px); writeInt(one.size()); one.writeTo(this)
                    }
                }
                val fresh = File(f.path + ".new")
                fresh.writeBytes(bytes.toByteArray()); fresh.renameTo(f)
            } catch (e: Exception) { Log.w("Sleeve", "Keeping thumbnails failed", e) }
        }
    }

    fun warm(c: Context) = threads.execute {
        try {
            val b = ByteBuffer.wrap(file(c).readBytes())
            repeat(b.int) {
                val key = Key(b.long, b.long, b.int)
                val size = b.int
                val one = b.slice().apply { limit(size) }
                b.position(b.position() + size)
                threads.execute { try { cache.put(key, ImageDecoder.decodeBitmap(ImageDecoder.createSource(one))) } catch (e: Exception) { /* It loads the normal way. */ } }
            }
        } catch (e: Exception) { /* Nothing kept, or cut short. Thumbnails load the normal way. */ }
    }

    fun drop(gone: (Long) -> Boolean) = cache.snapshot().keys.forEach { if (gone(it.id)) cache.remove(it) }
    fun drop(c: Context, ids: Set<Long>) { drop(ids::contains); if (kept.isEmpty() || kept.any { it.id in ids }) { kept = emptyList(); file(c).delete() } }
    fun forget(c: Context) { file(c).delete(); cache.evictAll() }
}
