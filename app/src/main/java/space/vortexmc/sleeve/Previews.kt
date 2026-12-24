package space.vortexmc.sleeve

import android.content.Context
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.net.Uri
import android.util.LruCache
import android.util.Size
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.LinkedBlockingDeque
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

/** Whole photos and video frames at about the size of a phone screen. They stand in until the full photo is read, and are made ahead for the neighbors. */
object Previews {
    private val cache = object : LruCache<Thumbs.Key, Bitmap>((Runtime.getRuntime().maxMemory() / 6 / 1024).toInt().coerceIn(16_000, 48_000)) {
        override fun sizeOf(key: Thumbs.Key, value: Bitmap) = value.width * value.height * 4 / 1024 + 1
    }
    private val newest = object : LinkedBlockingDeque<Runnable>() { override fun offer(e: Runnable) = offerFirst(e) }
    private val threads = ThreadPoolExecutor(3, 3, 5, TimeUnit.SECONDS, newest).apply { allowCoreThreadTimeOut(true) }
    /** For slower reading, such as moving pictures and camera details, so it never holds up a preview. */
    val slow = Executors.newFixedThreadPool(2)

    private fun key(m: Media) = Thumbs.Key(m.id, m.modified, SIDE)
    fun peek(m: Media): Bitmap? = if (m.id == -1L) null else cache.get(key(m))

    /** [done] runs on the thread that made the preview. */
    fun load(c: Context, m: Media, uri: Uri, done: (Bitmap?) -> Unit = {}): Future<*> = threads.submit {
        val b = peek(m) ?: make(c.applicationContext, m, uri)
        if (b != null && m.id != -1L) cache.put(key(m), b)
        if (m.locked && !Locked.open) cache.remove(key(m))
        done(b)
    }

    private fun make(c: Context, m: Media, uri: Uri): Bitmap? = try {
        val b = if (m.locked) Locked.picture(m, SIDE) else if (m.id >= 0) c.contentResolver.loadThumbnail(uri, Size(SIDE, SIDE), null)
        else if (m.video) null
        else ImageDecoder.decodeBitmap(ImageDecoder.createSource(c.contentResolver, uri)) { d, i, _ -> d.setTargetSampleSize(maxOf(1, maxOf(i.size.width, i.size.height) / SIDE)) }
        // Already on the GPU, so the first frame that shows it isn't a slow one.
        b?.let { it.copy(Bitmap.Config.HARDWARE, false) ?: it }
    } catch (e: Exception) { null } catch (e: OutOfMemoryError) { cache.evictAll(); null }

    fun drop(ids: Set<Long>) = drop(ids::contains)
    fun drop(gone: (Long) -> Boolean) = cache.snapshot().keys.forEach { if (gone(it.id)) cache.remove(it) }

    private const val SIDE = 1024
}
