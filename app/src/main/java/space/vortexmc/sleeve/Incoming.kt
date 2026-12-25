package space.vortexmc.sleeve

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Parcelable
import android.provider.MediaStore
import android.provider.MediaStore.MediaColumns
import android.provider.OpenableColumns
import androidx.core.content.IntentCompat
import androidx.exifinterface.media.ExifInterface
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** A photo or video that another app handed over and that is not in the gallery. [size] is below 0 if the sender didn't say. */
class Incoming(val uri: Uri, val name: String, val mime: String, val size: Long) {
    val video get() = mime.startsWith("video/")

    private fun open(c: Context): InputStream = c.contentResolver.openInputStream(uri) ?: throw IOException("Can't open it")

    /** Saves a copy to the gallery, in the album [ALBUM]. Returns its address. */
    fun save(c: Context, tick: (Int) -> Unit): Uri {
        val r = c.contentResolver
        val into = if (video) MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY) else MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        val to = r.insert(into, ContentValues().apply {
            put(MediaColumns.DISPLAY_NAME, name); put(MediaColumns.MIME_TYPE, mime); put(MediaColumns.RELATIVE_PATH, PATH); put(MediaColumns.IS_PENDING, 1)
        }) ?: throw IOException("Can't make a file")
        try {
            var written = 0L
            open(c).use { from ->
                (r.openOutputStream(to) ?: throw IOException("Can't write")).use { out ->
                    val b = ByteArray(1 shl 16)
                    while (true) { val n = from.read(b); if (n < 0) break; out.write(b, 0, n); written += n; tick(n) }
                }
            }
            if (size >= 0 && written != size) throw IOException("Only a part arrived")
            r.update(to, ContentValues().apply { put(MediaColumns.IS_PENDING, 0) }, null, null)
            return to
        } catch (x: Exception) {
            try { r.delete(to, null, null) } catch (y: Exception) { /* Android removes unfinished files after a while. */ }
            throw x
        }
    }

    /** Takes it straight into the locked album, so it is never in the gallery. */
    fun into(c: Context, store: LockedStore, tick: (Int) -> Unit): Entry {
        var width = 0; var height = 0; var duration = 0L; var taken = 0L; var picture: Bitmap? = null
        // What can't be read about it is left out. The file itself still goes in.
        try {
            if (video) MediaMetadataRetriever().use { m ->
                m.setDataSource(c, uri)
                fun number(k: Int) = m.extractMetadata(k)?.toLongOrNull() ?: 0
                val side = number(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION) % 180 != 0L
                val w = number(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH).toInt(); val h = number(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT).toInt()
                width = if (side) h else w; height = if (side) w else h
                duration = number(MediaMetadataRetriever.METADATA_KEY_DURATION)
                taken = date(m.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DATE), "yyyyMMdd'T'HHmmss", TimeZone.getTimeZone("UTC"))
                picture = m.getFrameAtTime(0)
            } else {
                picture = ImageDecoder.decodeBitmap(ImageDecoder.createSource(c.contentResolver, uri)) { d, i, _ ->
                    d.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                    width = i.size.width; height = i.size.height
                    val k = min(1f, SMALL.toFloat() / max(width, height))
                    d.setTargetSize(max(1, (width * k).roundToInt()), max(1, (height * k).roundToInt()))
                }
                taken = open(c).use { date(ExifInterface(it).getAttribute(ExifInterface.TAG_DATETIME_ORIGINAL), "yyyy:MM:dd HH:mm:ss", TimeZone.getDefault()) }
            }
        } catch (e: Exception) { Locked.warn("Looking at a file failed", e) } catch (e: OutOfMemoryError) { picture = null }
        val thumb = picture?.let { full ->
            val k = min(1f, SMALL.toFloat() / max(full.width, full.height))
            val b = if (k < 1f) Bitmap.createScaledBitmap(full, max(1, (full.width * k).roundToInt()), max(1, (full.height * k).roundToInt()), true) else full
            ByteArrayOutputStream().also { b.compress(Bitmap.CompressFormat.JPEG, 86, it) }.toByteArray()
        }
        val now = System.currentTimeMillis()
        val m = Media(
            0, video, name, PATH.lowercase().hashCode().toLong(), ALBUM, PATH, MediaStore.VOLUME_EXTERNAL_PRIMARY, mime,
            if (taken > 0) taken else now, now, size, width, height, duration, false,
        )
        return store.take(m, size, { open(c) }, thumb, tick)
    }

    private fun date(s: String?, pattern: String, zone: TimeZone): Long = try {
        SimpleDateFormat(pattern, Locale.US).apply { timeZone = zone }.parse(s!!)!!.time.coerceAtLeast(0)
    } catch (e: Exception) { 0 }

    companion object {
        const val ALBUM = "Received"
        const val PATH = "Pictures/$ALBUM/"
        private const val SMALL = 1024
        /** As many as one handover can sensibly be. */
        private const val MOST = 1000

        /** The addresses in a share. Only other apps' content: never a file path, and never Sleeve's own files. */
        fun uris(c: Context, i: Intent): List<Uri> {
            val extra = if (i.action != Intent.ACTION_SEND) IntentCompat.getParcelableArrayListExtra(i, Intent.EXTRA_STREAM, Parcelable::class.java) else null
            val list = extra ?: listOfNotNull(IntentCompat.getParcelableExtra(i, Intent.EXTRA_STREAM, Parcelable::class.java))
            val all = list.filterIsInstance<Uri>().ifEmpty { i.clipData?.let { d -> List(d.itemCount) { d.getItemAt(it).uri }.filterNotNull() } ?: emptyList() }
            return all.filter {
                val from = it.authority.orEmpty()
                it.scheme == "content" && from.isNotEmpty() && '@' !in from && from != c.packageName && !from.startsWith("${c.packageName}.")
            }.distinct().take(MOST)
        }

        /** What is behind an address, or null if it is no photo or video, or can't be read. */
        fun of(c: Context, uri: Uri): Incoming? = try {
            val mime = c.contentResolver.getType(uri).orEmpty().lowercase()
            if (!mime.startsWith("image/") && !mime.startsWith("video/")) null else {
                var name: String? = null; var size = -1L
                c.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { q ->
                    if (q.moveToFirst()) {
                        val n = q.getColumnIndex(OpenableColumns.DISPLAY_NAME); val s = q.getColumnIndex(OpenableColumns.SIZE)
                        if (n >= 0) name = q.getString(n)
                        if (s >= 0 && !q.isNull(s)) size = q.getLong(s)
                    }
                }
                Incoming(uri, clean(name.orEmpty()) ?: if (mime.startsWith("video/")) "Video" else "Photo", mime, size)
            }
        } catch (e: Exception) { Locked.warn("Reading what was sent failed", e); null }
    }
}
