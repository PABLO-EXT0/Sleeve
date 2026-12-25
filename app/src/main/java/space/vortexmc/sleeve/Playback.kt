package space.vortexmc.sleeve

import android.annotation.SuppressLint
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.content.res.ColorStateList
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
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

/**
 * Turns a video's sound [on] or off. A silent video doesn't ask Android for the sound, so another app's music
 * plays on. [needed] is for a muted video that still makes a sound some other way.
 */
@OptIn(UnstableApi::class)
internal fun ExoPlayer.sound(on: Boolean, needed: Boolean = on) {
    volume = if (on) 1f else 0f
    setAudioAttributes(AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MOVIE).build(), needed)
}

/** Plays the video on one page at a time, and owns the bar that controls it. */
@SuppressLint("SetTextI18n")
@OptIn(UnstableApi::class)
class Playback(private val v: ViewerActivity) {
    private var player: ExoPlayer? = null
    private var page: Page? = null
    private var muted = false
    private var speed = 1f
    /** The video covers the whole screen, instead of showing all of itself. */
    var filled = false; private set
    private var turned = false

    private val playButton = v.iconButton(R.drawable.ic_play, "Play", v.colors.ink) { toggle() }
    private val muteButton = v.iconButton(R.drawable.ic_sound, "Mute", v.colors.ink) { muted = !muted; player?.sound(!muted); show() }
    private val speedButton = v.text("1x", 14f, v.colors.ink, Fonts.bold).apply {
        gravity = Gravity.CENTER; minWidth = dp(48); minHeight = dp(48); background = v.ripple(null); contentDescription = "Speed"; isFocusable = true
        setOnClickListener {
            speed = STEPS[(STEPS.indexOf(speed) + 1) % STEPS.size]
            player?.setPlaybackSpeed(speed); show()
        }
    }
    private val time = v.text("", 13f, v.colors.ink, Fonts.bold)
    private val backButton = v.iconButton(R.drawable.ic_back10, "Back 10 seconds", v.colors.ink) { skip(false) }
    private val aheadButton = v.iconButton(R.drawable.ic_forward10, "Ahead 10 seconds", v.colors.ink) { skip(true) }
    private val turnButton = v.iconButton(R.drawable.ic_turn, "Turn the screen", v.colors.ink) { turn() }
    private val fillButton = v.iconButton(R.drawable.ic_fill, "Fill the screen", v.colors.ink) { filled = !filled; show(); v.placeAll() }
    private val seek = SeekBar(v).apply {
        max = 1000
        progressTintList = ColorStateList.valueOf(v.colors.ink)
        progressBackgroundTintList = ColorStateList.valueOf(v.colors.softInk)
        thumbTintList = progressTintList
        contentDescription = "Position in the video"
        setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            private var wasPlaying = false
            override fun onProgressChanged(b: SeekBar, x: Int, user: Boolean) { if (user) loaded()?.let { jump(it, length(it) * x / 1000) } }
            override fun onStartTrackingTouch(b: SeekBar) {
                val fresh = !holds()
                // A video that hasn't started yet starts from where the finger lets go.
                loaded()?.let { wasPlaying = fresh || it.isPlaying; it.pause(); it.setSeekParameters(SeekParameters.CLOSEST_SYNC) }
            }
            override fun onStopTrackingTouch(b: SeekBar) { player?.let { it.setSeekParameters(SeekParameters.EXACT); if (wasPlaying) it.play() } }
        })
    }
    val bar = LinearLayout(v).apply {
        gravity = Gravity.CENTER_VERTICAL
        background = shape(v.colors.panel, 28)
        setPadding(dp(4), dp(4), dp(4), dp(4))
    }
    private var laid: Boolean? = null

    /** Two lines on an upright phone: the position above, the buttons below. One line on a phone on its side. */
    fun arrange(wide: Boolean) {
        if (laid == wide) return
        laid = wide
        for (x in listOf(backButton, playButton, aheadButton, seek, time, muteButton, speedButton, turnButton, fillButton)) (x.parent as? ViewGroup)?.removeView(x)
        bar.removeAllViews()
        bar.orientation = if (wide) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL
        val high = bar.dp(48)
        fun LinearLayout.button(x: View) = addView(x, if (wide) LinearLayout.LayoutParams(high, high) else LinearLayout.LayoutParams(0, high, 1f))
        fun LinearLayout.position() {
            addView(seek, LinearLayout.LayoutParams(0, bar.dp(40), 1f))
            addView(time, LinearLayout.LayoutParams(-2, -2).apply { marginEnd = bar.dp(12) })
        }
        fun line() = LinearLayout(v).apply { gravity = Gravity.CENTER_VERTICAL }
        val buttons = if (wide) bar else line()
        if (!wide) bar.addView(line().apply { position() }, LinearLayout.LayoutParams(-1, bar.dp(40)))
        buttons.button(backButton); buttons.button(playButton); buttons.button(aheadButton)
        if (wide) bar.position()
        buttons.button(muteButton); buttons.button(speedButton); buttons.button(turnButton); buttons.button(fillButton)
        if (!wide) bar.addView(buttons, LinearLayout.LayoutParams(-1, high))
    }

    /** Ten seconds on or back. A video that hasn't started yet starts from there. */
    private fun skip(ahead: Boolean) {
        val p = v.page() ?: return
        if (!holds()) play(p)
        player?.let { jump(it, it.currentPosition + if (ahead) STEP else -STEP) }
    }

    /** True if the player has the video in front. It has none after a swipe, until that video is started. */
    private fun holds() = player != null && page === v.page()

    /** The player with the video in front, which is loaded and left paused if it wasn't started yet. */
    private fun loaded(): ExoPlayer? {
        if (!holds()) v.page()?.let { play(it, start = false) }
        return player
    }

    /** The library knows how long a video is before the player has read it. */
    private fun length(x: ExoPlayer) = x.duration.takeIf { it > 0 } ?: v.now()?.duration ?: 0

    private fun jump(x: ExoPlayer, to: Long) {
        val end = length(x)
        x.seekTo(if (end > 0) to.coerceIn(0, end) else to.coerceAtLeast(0))
        clockText()
    }

    /** Lays the screen on its side or upright again, whatever the phone's own rotation lock says. */
    private fun turn() {
        val wide = v.resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        v.requestedOrientation = if (wide) ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT else ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        turned = true
    }

    /** Gives the screen back to the phone's own rotation. True if the video had turned it. */
    fun unturn(): Boolean {
        if (!turned) return false
        turned = false
        v.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        return true
    }

    fun toggle() {
        val p = v.page() ?: return
        val x = player
        if (x == null || page !== p) play(p)
        else if (x.isPlaying) x.pause()
        else { if (x.playbackState == Player.STATE_ENDED) x.seekTo(0); x.play() }
    }

    fun play(p: Page, start: Boolean = true) {
        val m = p.media ?: return
        stop()
        page = p
        player = ExoPlayer.Builder(v).setSeekBackIncrementMs(STEP).setSeekForwardIncrementMs(STEP)
            .apply { if (m.locked) setMediaSourceFactory(DefaultMediaSourceFactory { LockedSource() }) }.build().apply {
            setHandleAudioBecomingNoisy(true)
            setVideoTextureView(p.surface())
            sound(!muted)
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
            prepare(); playWhenReady = start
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
    fun keepOnly(m: Media?) {
        if (player != null && page?.media?.id != m?.id) stop()
        if (m?.video != true) unturn()
    }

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
        fillButton.setImageResource(if (filled) R.drawable.ic_fit else R.drawable.ic_fill)
        fillButton.contentDescription = if (filled) "Show the whole video" else "Fill the screen"
        speedButton.text = if (speed == speed.toInt().toFloat()) "${speed.toInt()}x" else "${speed}x"
        clockText()
        page?.showPlay(!on)
    }

    private companion object {
        val STEPS = listOf(1f, 1.5f, 2f, 0.5f)
        const val STEP = 10_000L
    }
}
