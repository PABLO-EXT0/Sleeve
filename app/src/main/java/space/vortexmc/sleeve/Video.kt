package space.vortexmc.sleeve

import android.content.Context
import android.graphics.Canvas
import android.graphics.Rect
import android.graphics.RectF
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.util.Log
import java.io.Serializable
import java.util.Locale
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt

/** A part of the original that is kept, in milliseconds of the original. */
data class Piece(val from: Long, val to: Long) : Serializable { val length get() = to - from }

/** Words over the video. [x] and [y] are the middle, as parts of the whole picture before the crop. The times are those of the new video. */
data class Caption(val text: String, val x: Float, val y: Float, val from: Long, val to: Long) : Serializable

/** Starts at [start] in the song, and begins there again when the song is over before the video is. */
data class Music(val uri: String, val name: String, val length: Long, val volume: Float = 0.7f, val start: Long = 0) : Serializable {
    val span get() = max(1, length - start)
}

/** What becomes of a video: a recipe, as [Edit] is for a photo. */
data class Film(
    val pieces: List<Piece>, val shape: Shape = Shape(), val music: Music? = null, val mute: Boolean = false,
    val caption: Caption? = null, val small: Boolean = false,
) : Serializable {
    val total get() = pieces.sumOf { it.length }
    val cropped get() = shape.left > 0 || shape.top > 0 || shape.right < 1 || shape.bottom < 1
    /** Empty words don't count. */
    val words get() = caption?.takeIf { it.text.isNotBlank() }

    /** Which piece is on at [t], and where that is in the original. */
    fun at(t: Long): Pair<Int, Long> {
        var left = t.coerceIn(0, total)
        for ((i, p) in pieces.withIndex()) { if (left < p.length || i == pieces.lastIndex) return i to p.from + min(left, p.length); left -= p.length }
        return 0 to 0
    }
    fun begin(i: Int) = pieces.take(i).sumOf { it.length }

    /** Null if one of the two would be too short. */
    fun split(t: Long): Film? {
        val (i, at) = at(t); val p = pieces[i]
        if (at - p.from < SHORT || p.to - at < SHORT) return null
        return copy(pieces = pieces.take(i) + Piece(p.from, at) + Piece(at, p.to) + pieces.drop(i + 1))
    }
    fun without(i: Int) = copy(pieces = pieces.filterIndexed { k, _ -> k != i }).tidy()

    /** Moves one end of a piece to [to] in the original, as far as its neighbors and the ends of the video allow. */
    fun pull(i: Int, first: Boolean, to: Long, whole: Long): Film {
        val p = pieces[i]
        val now = if (first) p.copy(from = to.coerceIn(min(p.from, if (i > 0) pieces[i - 1].to else 0), max(p.from, p.to - SHORT)))
        else p.copy(to = to.coerceIn(min(p.to, p.from + SHORT), max(p.to, if (i < pieces.lastIndex) pieces[i + 1].from else whole)))
        return copy(pieces = pieces.toMutableList().also { it[i] = now }).tidy()
    }

    /** The words stay inside the new length. */
    private fun tidy(): Film {
        val c = caption ?: return this
        val to = min(c.to, total); val from = min(c.from, max(0, to - SHORT))
        return if (from == c.from && to == c.to) this else copy(caption = c.copy(from = from, to = max(to, min(total, from + SHORT))))
    }

    companion object {
        /** No piece gets shorter than this. */
        const val SHORT = 500L
        fun time(ms: Long): String = (ms.coerceAtLeast(0) / 100).let { String.format(Locale.US, "%d:%02d.%d", it / 600, it / 10 % 60, it % 10) }
    }
}

/** What there is to know about a video file. [width] and [height] are as it is seen, upright. */
class Source(
    val width: Int, val height: Int, val length: Long, val size: Long, val mime: String, val bitrate: Long, val fps: Float,
    val sound: Boolean, val soundRate: Long, val hdr: Boolean, val channels: Int = 2,
) {
    /** Bits for each dot of each frame. Below a certain amount, less can be seen. */
    private val dense get() = bitrate / (width.toDouble() * height * fps.coerceIn(10f, 60f))
    val canShrink get() = dense > if (mime == MediaFormat.MIMETYPE_VIDEO_AVC) 0.045 else 0.03

    /** The part that is kept. All of it is even, because encoders want that. */
    fun crop(s: Shape): Rect {
        fun even(v: Float, most: Int) = (v * most / 2).roundToInt() * 2
        val l = even(s.left, width); val t = even(s.top, height)
        return Rect(l, t, max(l + 2, min(even(s.right, width), width / 2 * 2)), max(t + 2, min(even(s.bottom, height), height / 2 * 2)))
    }

    /** Whether the picture has to be made again. If not, it is copied as it is and loses nothing. */
    fun redo(f: Film) = f.small || f.cropped || f.words != null || f.pieces != listOf(Piece(0, length))
    /** As people know it, such as 1080p. */
    fun name(f: Film) = "${if (f.cropped) crop(f.shape).let { min(it.width(), it.height()) } else min(width, height)}p"
    fun rate(f: Film): Long {
        val part = if (f.cropped) crop(f.shape).let { it.width().toDouble() * it.height() / (width.toDouble() * height) } else 1.0
        // A smaller picture needs a little more for each of its dots.
        return (bitrate * part.pow(0.8) * if (f.small) SMALLER else 1.0).toLong()
    }
    fun bytes(f: Film): Long {
        if (!redo(f) && f.music == null && !f.mute) return size
        val voice = if (f.music != null) max(soundRate, 128_000) else if (f.mute || !sound) 0 else soundRate
        return (rate(f) + voice) * f.total / 8000
    }

    companion object {
        private const val SMALLER = 0.6

        /** Null if it can't be read or has no picture. */
        fun read(c: Context, uri: Uri): Source? {
            val meta = MediaMetadataRetriever(); val tracks = MediaExtractor()
            try {
                meta.setDataSource(c, uri); tracks.setDataSource(c, uri, null)
                val all = (0 until tracks.trackCount).map(tracks::getTrackFormat)
                fun kind(k: String) = all.firstOrNull { it.getString(MediaFormat.KEY_MIME)?.startsWith(k) == true }
                val picture = kind("video/") ?: return null; val voice = kind("audio/")
                fun word(key: Int) = meta.extractMetadata(key)?.toLongOrNull()
                val w = (word(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH) ?: picture.number(MediaFormat.KEY_WIDTH) ?: 0).toInt()
                val h = (word(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT) ?: picture.number(MediaFormat.KEY_HEIGHT) ?: 0).toInt()
                val side = (word(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION) ?: 0) % 180 != 0L
                val length = word(MediaMetadataRetriever.METADATA_KEY_DURATION) ?: 0
                if (w < 16 || h < 16 || length < 2 * Film.SHORT) return null
                val size = c.contentResolver.openFileDescriptor(uri, "r")!!.use { it.statSize }
                val soundRate = if (voice == null) 0 else voice.number(MediaFormat.KEY_BIT_RATE)?.takeIf { it > 0 } ?: 128_000
                val color = picture.number(MediaFormat.KEY_COLOR_TRANSFER)?.toInt()
                val fps = picture.number(MediaFormat.KEY_FRAME_RATE)?.toFloat()?.takeIf { it > 0 }
                    ?: word(MediaMetadataRetriever.METADATA_KEY_VIDEO_FRAME_COUNT)?.let { it * 1000f / length }?.takeIf { it > 0 } ?: 30f
                return Source(
                    if (side) h else w, if (side) w else h, length, size, picture.getString(MediaFormat.KEY_MIME)!!,
                    max(100_000, picture.number(MediaFormat.KEY_BIT_RATE)?.takeIf { it > 0 } ?: (size * 8000 / length - soundRate)), fps,
                    voice != null, soundRate, color == MediaFormat.COLOR_TRANSFER_ST2084 || color == MediaFormat.COLOR_TRANSFER_HLG,
                    voice?.number(MediaFormat.KEY_CHANNEL_COUNT)?.toInt() ?: 2,
                )
            } catch (e: Exception) { Log.w("Sleeve", "Can't read this video", e); return null } finally { meta.release(); tracks.release() }
        }

        /** Some files hold these as a fraction. */
        private fun MediaFormat.number(key: String): Long? = if (!containsKey(key)) null else getNumber(key)?.toLong()

        /** The name and length of a song, or null if it can't be used. */
        fun song(c: Context, uri: Uri): Music? {
            val meta = MediaMetadataRetriever()
            return try {
                meta.setDataSource(c, uri)
                val length = meta.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)!!.toLong()
                check(meta.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_AUDIO) == "yes" && length >= 1000)
                val name = c.contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null }
                Music(uri.toString(), name ?: "Your music", length)
            } catch (e: Exception) { Log.w("Sleeve", "Can't use this song", e); null } finally { meta.release() }
        }
    }
}

/** Draws the words. The preview, the saved video and a saved frame all come through here, so they can't differ. */
class Lettering(private val s: Source, shape: Shape, val text: String) {
    private val crop = RectF(shape.left * s.width, shape.top * s.height, shape.right * s.width, shape.bottom * s.height)
    private val size = min(crop.width() * 0.067f, crop.height() * 0.12f)
    private val paint = TextPaint(TextPaint.ANTI_ALIAS_FLAG).apply { color = -1; typeface = Fonts.bold; textSize = size; setShadowLayer(size * 0.2f, 0f, size * 0.04f, 0xA0000000.toInt()) }
    private val lines = (crop.width() * 0.92f).toInt().coerceAtLeast(1).let { most ->
        val one = Layout.getDesiredWidth(text, paint).toInt() + 1
        StaticLayout.Builder.obtain(text, 0, text.length, paint, min(one, most)).setAlignment(Layout.Alignment.ALIGN_CENTER).setIncludePad(false).build()
    }
    private val room = size * 0.35f
    /** In dots of the original, with room for the shadow. */
    val width = lines.width + 2 * room
    val height = lines.height + 2 * room

    /** The nearest place where all of it can be seen. */
    fun place(x: Float, y: Float): Pair<Float, Float> {
        fun fit(v: Float, half: Float, a: Float, b: Float) = if (b - a <= 2 * half) (a + b) / 2 else v.coerceIn(a + half, b - half)
        return fit(x * s.width, width / 2 - room, crop.left, crop.right) / s.width to fit(y * s.height, height / 2 - room, crop.top, crop.bottom) / s.height
    }

    /** Onto a canvas that is as big as [width] and [height]. */
    fun draw(c: Canvas) { c.save(); c.translate(room, room); lines.draw(c); c.restore() }
    /** Onto a whole picture that is as big as the original. */
    fun draw(c: Canvas, at: Caption) { c.save(); c.translate(at.x * s.width - width / 2, at.y * s.height - height / 2); draw(c); c.restore() }
}
