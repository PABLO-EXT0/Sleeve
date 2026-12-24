package space.vortexmc.sleeve

import android.annotation.SuppressLint
import android.content.res.ColorStateList
import android.view.Gravity
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.SeekBar
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.SeekParameters
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory

/** Plays the video on one page at a time, and owns the bar that controls it. */
@SuppressLint("SetTextI18n")
@OptIn(UnstableApi::class)
class Playback(private val v: ViewerActivity) {
    private var player: ExoPlayer? = null
    private var page: Page? = null
    private var muted = false
    private var speed = 1f

    private val playButton = v.iconButton(R.drawable.ic_play, "Play", v.colors.ink) { toggle() }
    private val muteButton = v.iconButton(R.drawable.ic_sound, "Mute", v.colors.ink) { muted = !muted; player?.volume = if (muted) 0f else 1f; show() }
    private val speedButton = v.text("1x", 14f, v.colors.ink, Fonts.bold).apply {
        gravity = Gravity.CENTER; minWidth = dp(48); minHeight = dp(48); background = v.ripple(null); contentDescription = "Speed"; isFocusable = true
        setOnClickListener {
            speed = STEPS[(STEPS.indexOf(speed) + 1) % STEPS.size]
            player?.setPlaybackSpeed(speed); show()
        }
    }
    private val time = v.text("", 13f, v.colors.ink, Fonts.bold)
    private val seek = SeekBar(v).apply {
        max = 1000
        progressTintList = ColorStateList.valueOf(v.colors.ink)
        progressBackgroundTintList = ColorStateList.valueOf(v.colors.softInk)
        thumbTintList = progressTintList
        contentDescription = "Position in the video"
        setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            private var wasPlaying = false
            override fun onProgressChanged(b: SeekBar, x: Int, user: Boolean) { if (user) player?.let { it.seekTo(it.duration.coerceAtLeast(0) * x / 1000); clockText() } }
            override fun onStartTrackingTouch(b: SeekBar) { player?.let { wasPlaying = it.isPlaying; it.pause(); it.setSeekParameters(SeekParameters.CLOSEST_SYNC) } }
            override fun onStopTrackingTouch(b: SeekBar) { player?.let { it.setSeekParameters(SeekParameters.EXACT); if (wasPlaying) it.play() } }
        })
    }
    val bar = v.row(playButton, seek, time, muteButton, speedButton).apply {
        background = shape(v.colors.cream, 28)
        setPadding(dp(4), dp(4), dp(4), dp(4))
        (seek.layoutParams as LinearLayout.LayoutParams).apply { width = 0; weight = 1f }
    }

    fun toggle() {
        val p = v.page() ?: return
        val x = player
        if (x == null || page !== p) play(p)
        else if (x.isPlaying) x.pause()
        else { if (x.playbackState == Player.STATE_ENDED) x.seekTo(0); x.play() }
    }

    fun play(p: Page) {
        val m = p.media ?: return
        stop()
        page = p
        player = ExoPlayer.Builder(v).setSeekBackIncrementMs(10_000).setSeekForwardIncrementMs(10_000)
            .apply { if (m.locked) setMediaSourceFactory(DefaultMediaSourceFactory { LockedSource() }) }.build().apply {
            setAudioAttributes(AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MOVIE).build(), true)
            setHandleAudioBecomingNoisy(true)
            setVideoTextureView(p.surface())
            volume = if (muted) 0f else 1f
            setPlaybackSpeed(speed)
            addListener(object : Player.Listener {
                override fun onRenderedFirstFrame() = p.videoReady()
                override fun onVideoSizeChanged(s: VideoSize) { if (s.width > 0 && s.height > 0) p.shape(s.width * s.pixelWidthHeightRatio / s.height) }
                override fun onIsPlayingChanged(on: Boolean) {
                    if (on) v.window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) else v.window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                    show()
                }
                override fun onPlayerError(e: PlaybackException) { v.notice("This phone can't play this video"); stop() }
            })
            setMediaItem(MediaItem.fromUri(v.uri(m)))
            prepare(); play()
        }
        bar.post(ticker)
    }

    fun pause() { player?.pause() }

    fun stop() {
        bar.removeCallbacks(ticker)
        player?.release(); player = null
        page?.videoGone(); page = null
        v.window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        show()
    }

    /** Stops the video unless it is this one. */
    fun keepOnly(m: Media?) { if (player != null && page?.media?.id != m?.id) stop() }

    /** A double tap at [x], from 0 to 1 across the screen: back, play or pause, or ahead. */
    fun doubleTap(x: Float) {
        val p = player ?: return toggle()
        if (x < 1 / 3f) p.seekBack() else if (x > 2 / 3f) p.seekForward() else toggle()
        clockText()
    }

    private val ticker = object : Runnable {
        override fun run() { clockText(); if (player != null) bar.postDelayed(this, 200) }
    }

    private fun clockText() {
        val p = player
        val total = p?.duration?.takeIf { it > 0 } ?: v.now()?.duration ?: 0
        val at = p?.currentPosition ?: 0
        time.text = "${clock(at)} / ${clock(total)}"
        if (!seek.isPressed) seek.progress = if (total > 0) (at * 1000 / total).toInt() else 0
    }

    fun show() {
        val on = player?.isPlaying == true
        playButton.setImageResource(if (on) R.drawable.ic_pause else R.drawable.ic_play)
        playButton.contentDescription = if (on) "Pause" else "Play"
        muteButton.setImageResource(if (muted) R.drawable.ic_mute else R.drawable.ic_sound)
        muteButton.contentDescription = if (muted) "Unmute" else "Mute"
        speedButton.text = if (speed == speed.toInt().toFloat()) "${speed.toInt()}x" else "${speed}x"
        clockText()
        page?.showPlay(!on)
    }

    private companion object { val STEPS = listOf(1f, 1.5f, 2f, 0.5f) }
}
