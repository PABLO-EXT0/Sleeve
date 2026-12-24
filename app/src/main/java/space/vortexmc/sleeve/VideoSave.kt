package space.vortexmc.sleeve

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.Effect
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.OverlaySettings
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.ChannelMixingAudioProcessor
import androidx.media3.common.audio.ChannelMixingMatrix
import androidx.media3.common.audio.GainProcessor
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.BitmapOverlay
import androidx.media3.effect.Crop
import androidx.media3.effect.OverlayEffect
import androidx.media3.effect.StaticOverlaySettings
import androidx.media3.transformer.AudioEncoderSettings
import androidx.media3.transformer.Composition
import androidx.media3.transformer.DefaultEncoderFactory
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.EditedMediaItemSequence
import androidx.media3.transformer.Effects
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.ProgressHolder
import androidx.media3.transformer.Transformer
import androidx.media3.transformer.VideoEncoderSettings
import java.io.File
import kotlin.math.max

/**
 * Makes the file for a [Film]. Everything here happens on the main thread, and [done] is called once, unless [cancel] came first.
 * It gets false if the phone couldn't do it, and whether the bright colors of an HDR video had to go.
 */
@OptIn(UnstableApi::class)
class VideoSave(
    private val c: Context, private val from: Uri, private val s: Source, private val film: Film, private val to: File,
    private val progress: (Float) -> Unit, private val done: (ok: Boolean, dimmed: Boolean) -> Unit,
) {
    private val main = Handler(Looper.getMainLooper())
    private var job: Transformer? = null
    private val poll = object : Runnable {
        private val at = ProgressHolder()
        override fun run() {
            if (job?.getProgress(at) == Transformer.PROGRESS_STATE_AVAILABLE) progress(at.progress / 100f)
            main.postDelayed(this, 250)
        }
    }

    fun start() = go(0)

    /**
     * Phones can be bad at the newer kinds of video. After the first [round] the result is one that every phone can make, and there
     * are two ways to get from HDR to that.
     */
    private fun go(round: Int) {
        val plain = round > 0
        to.delete()
        val listener = object : Transformer.Listener {
            override fun onCompleted(composition: Composition, r: ExportResult) = end(true, s.hdr && r.colorInfo?.let { it.colorTransfer != C.COLOR_TRANSFER_HLG && it.colorTransfer != C.COLOR_TRANSFER_ST2084 } == true)
            override fun onError(composition: Composition, r: ExportResult, e: ExportException) {
                Log.w("Sleeve", "Making the video failed: ${e.errorCodeName}", e)
                if (round < (if (s.hdr) 2 else 1) && e.errorCode in 3000..5999) { main.removeCallbacks(poll); go(round + 1) } else end(false, false)
            }
        }
        try {
            job = transformer(plain).addListener(listener).build().also { it.start(composition(round), to.path) }
            main.post(poll)
        } catch (e: Exception) { Log.w("Sleeve", "Making the video failed", e); end(false, false) }
    }

    private fun end(ok: Boolean, dimmed: Boolean) {
        main.removeCallbacks(poll); job = null
        if (!ok) to.delete()
        done(ok, dimmed)
    }

    fun cancel() { main.removeCallbacks(poll); job?.cancel(); job = null; to.delete() }

    private fun transformer(plain: Boolean) = Transformer.Builder(c).apply {
        // Slow phones may take a while to get to a cut in the middle of a big video.
        setMaxDelayBetweenMuxerSamplesMs(120_000)
        // The one kind of sound that plays everywhere. Without another change, the sound is copied as it is.
        if (film.music != null || film.pieces.size > 1) setAudioMimeType(MimeTypes.AUDIO_AAC)
        if (!s.redo(film) && !plain) return@apply
        // A bitrate of our own makes sure that the picture is made again, because a copied one can only be cut at certain places.
        val video = VideoEncoderSettings.Builder().setBitrate(s.rate(film).coerceIn(100_000, 200_000_000).toInt()).build()
        setEncoderFactory(DefaultEncoderFactory.Builder(c).setRequestedVideoEncoderSettings(video).apply {
            if (film.music != null || film.pieces.size > 1) setRequestedAudioEncoderSettings(AudioEncoderSettings.Builder().setBitrate(s.soundRate.coerceIn(128_000, 256_000).toInt()).build())
        }.build())
        setVideoMimeType(if (s.mime == MimeTypes.VIDEO_H265 && !plain) MimeTypes.VIDEO_H265 else MimeTypes.VIDEO_H264)
    }

    private fun composition(round: Int): Composition {
        val sound = s.sound && !film.mute
        val picture = EditedMediaItemSequence.Builder(if (sound) setOf(C.TRACK_TYPE_VIDEO, C.TRACK_TYPE_AUDIO) else setOf(C.TRACK_TYPE_VIDEO))
            .addItems(film.pieces.map { EditedMediaItem.Builder(item(from, it, s.length)).setRemoveAudio(!sound).setEffects(Effects(if (sound) stereo() else emptyList(), emptyList())).build() }).build()
        val song = film.music?.let { m ->
            val quieter = GainProcessor(object : GainProcessor.GainProvider {
                override fun getGainFactorAtSamplePosition(p: Long, rate: Int) = m.volume
                override fun isUnityUntil(p: Long, rate: Int) = if (m.volume == 1f) C.TIME_END_OF_SOURCE else C.TIME_UNSET
            })
            EditedMediaItemSequence.Builder(setOf(C.TRACK_TYPE_AUDIO)).setIsLooping(true)
                .addItem(EditedMediaItem.Builder(item(m)).setRemoveVideo(true).setEffects(Effects(listOf(quieter), emptyList())).build()).build()
        }
        val redo = s.redo(film) || round > 0
        return Composition.Builder(listOfNotNull(picture, song)).apply {
            setEffects(Effects(emptyList(), effects()))
            if (!redo) setTransmuxVideo(true)
            // Words can't be put on HDR.
            else if (s.hdr && (round > 0 || film.words != null))
                setHdrMode(if (round < 2) Composition.HDR_MODE_TONE_MAP_HDR_TO_SDR_USING_OPEN_GL else Composition.HDR_MODE_TONE_MAP_HDR_TO_SDR_USING_MEDIACODEC)
        }.build()
    }

    /** Surround sound can't be mixed with music, and few phones can make it. So it becomes stereo once it has to be made again. */
    private fun stereo(): List<AudioProcessor> {
        if (s.channels <= 2 || film.music == null && film.pieces.size == 1) return emptyList()
        // Front left and right, center, low, back left and right.
        val parts = if (s.channels == 6) floatArrayOf(1f, 0f, 0f, 1f, 0.7f, 0.7f, 0.5f, 0.5f, 0.7f, 0f, 0f, 0.7f)
        else FloatArray(s.channels * 2) { i -> if (i / 2 < 2) (if (i / 2 == i % 2) 1f else 0f) else 0.5f }
        return listOf(ChannelMixingAudioProcessor().apply { putChannelMixingMatrix(ChannelMixingMatrix(s.channels, 2, FloatArray(parts.size) { parts[it] * 0.55f })) })
    }

    private fun effects(): List<Effect> = buildList {
        film.words?.let { w ->
            val letters = Lettering(s, film.shape, w.text)
            val b = Bitmap.createBitmap(letters.width.toInt() + 1, letters.height.toInt() + 1, Bitmap.Config.ARGB_8888).also { letters.draw(Canvas(it)) }
            fun at(alpha: Float) = StaticOverlaySettings.Builder().setBackgroundFrameAnchor((w.x * 2 - 1).coerceIn(-1f, 1f), (1 - w.y * 2).coerceIn(-1f, 1f)).setAlphaScale(alpha).build()
            val shown = at(1f); val hidden = at(0f)
            add(OverlayEffect(listOf(object : BitmapOverlay() {
                override fun getBitmap(us: Long) = b
                override fun getOverlaySettings(us: Long): OverlaySettings = if (us / 1000 in w.from until w.to || us / 1000 >= w.to && w.to >= film.total) shown else hidden
            })))
        }
        if (film.cropped) s.crop(film.shape).let { r ->
            add(Crop(r.left * 2f / s.width - 1, r.right * 2f / s.width - 1, 1 - r.bottom * 2f / s.height, 1 - r.top * 2f / s.height))
        }
    }

    companion object {
        /** A piece of a video that is [whole] long. The ends of the file stay open, because its length isn't always exact. */
        fun item(uri: Uri, p: Piece, whole: Long): MediaItem = MediaItem.Builder().setUri(uri).setClippingConfiguration(
            MediaItem.ClippingConfiguration.Builder().setStartPositionMs(p.from).apply { if (p.to < whole) setEndPositionMs(p.to) }.build()
        ).build()
        fun item(m: Music): MediaItem = item(Uri.parse(m.uri), Piece(m.start, max(m.start + 1, m.length)), m.length)
    }
}
