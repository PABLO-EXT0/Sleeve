package space.vortexmc.sleeve

import android.annotation.SuppressLint
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Rect
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Bundle
import android.text.Editable
import android.text.InputFilter
import android.text.InputType
import android.text.TextUtils
import android.text.TextWatcher
import android.view.Gravity
import android.view.TextureView
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import java.io.File
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** Cuts, crops and compresses one video, and puts music and words on it. The result is always a new video. */
@SuppressLint("SetTextI18n")
@OptIn(UnstableApi::class)
class VideoActivity : MakeScreen(), Reel.Listener, Over.Listener {
    private lateinit var media: Media
    var source: Source? = null; private set
    var film = Film(listOf(Piece(0, 1))); private set
    private var first = film
    private val past = ArrayList<Film>()
    /** How it was before the change that is going on. */
    private var before: Film? = null
    private var tab = 0
    var chosen = 0; private set
    var time = 0L; private set
    private var save: VideoSave? = null
    private var stopped = false

    private lateinit var stage: Stage
    private lateinit var over: Over
    private lateinit var reel: Reel
    private lateinit var span: Span
    private lateinit var track: TextView
    private lateinit var clock: TextView
    private lateinit var playButton: ImageView
    private lateinit var undoButton: View
    private var tip: TextView? = null
    private var cards: List<Pair<View, TextView>> = emptyList()
    private var shapes: Choices? = null

    override val changed get() = source != null && film.plain() != first
    override val able get() = changed
    /** Choosing a shape that leaves everything in place is no change, and neither are empty words. */
    private fun Film.plain() = copy(shape = shape.copy(ratio = 0f), caption = words)

    private val songs = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> if (uri != null) song(uri) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setUp()
        val id = (savedInstanceState ?: intent.extras)?.getLong("id") ?: return finish()
        media = Library.all.firstOrNull { it.id == id && it.video } ?: return finish()
        stage = Stage()
        over = stage.over
        playButton = iconButton(R.drawable.ic_play, "Play") { toggle() }
        clock = text("", 15f, font = Fonts.bold).apply { fontFeatureSettings = "tnum" }
        reel = Reel(this, this)
        track = text("", 13f, colors.onMark, Fonts.bold).apply {
            background = shape(TEAL, 9); gravity = Gravity.CENTER_VERTICAL; setPadding(dp(12), 0, dp(12), 0); maxLines = 1; ellipsize = TextUtils.TruncateAt.MIDDLE
            layoutParams = LinearLayout.LayoutParams(-1, dp(32)).apply { setMargins(dp(26), dp(6), dp(26), dp(6)) }
        }
        span = Span(this) { a, b, done -> film.caption?.let { change(film.copy(caption = it.copy(from = a, to = b)), done) } }
        frame(
            "Video", listOf(Page(R.drawable.ic_trim, "Cut"), Page(R.drawable.ic_crop, "Crop"), Page(R.drawable.ic_music, "Music"), Page(R.drawable.ic_text, "Text"), Page(R.drawable.ic_smaller, "Compress")),
            stage, column(row(playButton, clock).apply { setPadding(dp(14), 0, dp(14), 0); layoutParams = LinearLayout.LayoutParams(-1, -2) }, reel, LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; addView(track); addView(span) }),
        )
        undoButton = iconButton(R.drawable.ic_undo, "Undo") { undo() }
        head.addView(undoButton, 2)
        @Suppress("DEPRECATION", "UNCHECKED_CAST")
        savedInstanceState?.let { b ->
            (b.getSerializable("film") as? Film)?.let { film = it; restored = true }
            (b.getSerializable("past") as? ArrayList<Film>)?.let(past::addAll)
            tab = b.getInt("tab"); time = b.getLong("time")
        }
        open(tab)
        Previews.slow.execute { if (!isDestroyed) Source.read(this, media.uri).let { s -> runOnUiThread { if (!isDestroyed) begin(s) } } }
    }

    private var restored = false

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        if (!::media.isInitialized) return
        outState.putLong("id", media.id); outState.putInt("tab", tab); outState.putLong("time", time)
        if (source != null) { outState.putSerializable("film", film); outState.putSerializable("past", ArrayList(past.takeLast(30))) }
    }

    private fun begin(s: Source?) {
        if (s == null) { stage.say("This phone can't open this video"); return }
        source = s
        first = Film(listOf(Piece(0, s.length)))
        if (!restored) film = first
        reel.whole = s.length; over.source = s
        reel.pictures = arrayOfNulls(PICTURES)
        load()
        open(tab)
        stage.requestLayout()
        pictures(s)
    }

    private fun pictures(s: Source) = Previews.slow.execute {
        val meta = MediaMetadataRetriever()
        try {
            meta.setDataSource(this, media.uri)
            val k = min(1f, dp(64) / min(s.width, s.height).toFloat())
            for (i in 0 until PICTURES) {
                if (isDestroyed) break
                val b = meta.getScaledFrameAtTime(s.length * 1000 * (2 * i + 1) / (2 * PICTURES), MediaMetadataRetriever.OPTION_CLOSEST_SYNC, max(1, (s.width * k).toInt()), max(1, (s.height * k).toInt())) ?: continue
                runOnUiThread { reel.pictures = reel.pictures.copyOf().also { it[i] = b }; if (i == 0) stage.poster(b) }
            }
        } catch (e: Exception) { android.util.Log.i("Sleeve", "No small pictures: ${e.message}") } finally { meta.release() }
    }

    // Changes

    private fun change(f: Film, done: Boolean) {
        if (before == null) before = film
        film = f
        if (done) commit()
        sync()
    }
    private fun commit() { before?.let { if (it != film) past += it }; before = null }

    private fun undo() {
        commit()
        if (past.isEmpty() || busy) return
        film = past.removeAt(past.lastIndex)
        load(); open(tab)
    }

    /** Shows [film] everywhere. */
    private fun sync() {
        chosen = chosen.coerceIn(0, film.pieces.lastIndex); time = time.coerceIn(0, film.total)
        reel.film = film; reel.chosen = if (tab == 0 && source != null) chosen else -1
        over.film = film; over.cropping = tab == 1 && source != null
        span.visibility = if (tab == 3 && film.caption != null) View.VISIBLE else View.GONE
        film.caption?.let { span.total = film.total; span.from = it.from; span.to = it.to }
        track.visibility = if (tab == 2 && film.music != null) View.VISIBLE else View.GONE
        film.music?.let { track.text = "${it.name}, from ${Film.time(it.start)}" }
        undoButton.on(past.isNotEmpty() || before.let { it != null && it != film })
        main?.volume = if (film.mute) 0f else 1f
        song?.volume = film.music?.volume ?: 0f
        if (cards.isNotEmpty()) sizes()
        shapes?.let { v ->
            val on = CropTool.PRESETS.indexOfFirst { abs(it.second - film.shape.ratio) < 0.001f }
            if (on != v.chosen) { v.chosen = on; (v.getChildAt(0) as ViewGroup).getChildAt(on)?.let { it.post { it.requestRectangleOnScreen(Rect(-it.dp(24), 0, it.width + it.dp(24), it.height)) } } }
        }
        stage.fit(); ready(); tick()
    }

    private fun tick() {
        reel.time = time; over.time = time
        clock.text = "${Film.time(time)} / ${Film.time(film.total)}"
        val on = main?.playWhenReady == true && main?.playbackState != Player.STATE_ENDED
        playButton.setImageResource(if (on) R.drawable.ic_pause else R.drawable.ic_play); playButton.contentDescription = if (on) "Pause" else "Play"
    }

    // Playing

    private var main: ExoPlayer? = null
    private var song: ExoPlayer? = null
    private var songIs: Pair<String, Long>? = null
    /** What the player has: the pieces one after the other, or the whole video while an end is pulled. */
    private var loaded: List<Piece>? = null

    private fun player(): ExoPlayer = main ?: ExoPlayer.Builder(this).build().also { p ->
        main = p
        p.setAudioAttributes(AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MOVIE).build(), true)
        p.setHandleAudioBecomingNoisy(true)
        p.setVideoTextureView(stage.picture)
        p.volume = if (film.mute) 0f else 1f
        p.addListener(object : Player.Listener {
            override fun onRenderedFirstFrame() { stage.picture.alpha = 1f }
            override fun onIsPlayingChanged(on: Boolean) {
                if (on) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) else if (!busy) window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                music(on); stage.removeCallbacks(ticker); if (on) stage.post(ticker) else tick()
            }
            override fun onPlaybackStateChanged(state: Int) { if (state == Player.STATE_ENDED && loaded == film.pieces) { time = film.total; p.pause(); tick() } }
            override fun onPlayerError(e: PlaybackException) { loaded = null; notice("This phone can't play this video") }
        })
    }

    private fun show(pieces: List<Piece>, i: Int, at: Long) {
        val s = source ?: return
        val p = player()
        if (loaded != pieces) { loaded = pieces; p.setMediaItems(pieces.map { VideoSave.item(media.uri, it, s.length) }, i, at); p.prepare() } else p.seekTo(i, at)
    }
    /** Goes to [time]. */
    private fun load() { if (busy) return; val (i, at) = film.at(time); show(film.pieces, i, at - film.pieces[i].from) }

    private fun toggle() {
        val p = main ?: return
        if (busy || source == null) return
        if (p.playWhenReady && p.playbackState != Player.STATE_ENDED) return p.pause()
        play()
    }
    private fun play() {
        val p = main ?: return
        if (time >= film.total - 50) time = 0
        load(); p.play(); tick()
    }

    private val ticker = object : Runnable {
        override fun run() {
            val p = main ?: return
            if (!p.isPlaying) return
            if (loaded == film.pieces) time = (film.begin(p.currentMediaItemIndex) + p.currentPosition).coerceIn(0, film.total)
            tick(); follow()
            stage.postOnAnimation(this)
        }
    }

    /** The song is a player of its own that goes along with the video. */
    private fun music(on: Boolean) {
        val m = film.music
        if (m == null || !on) { song?.pause(); return }
        val p = song ?: ExoPlayer.Builder(this).build().also { song = it; it.repeatMode = Player.REPEAT_MODE_ONE }
        p.volume = m.volume
        if (songIs != m.uri to m.start) { songIs = m.uri to m.start; p.setMediaItem(VideoSave.item(m)); p.prepare() }
        p.seekTo(time % m.span); p.play()
    }
    private fun follow() {
        val m = film.music ?: return; val p = song ?: return
        if (!p.isPlaying) return
        val off = abs(p.currentPosition - time % m.span)
        if (off > 200 && off < m.span - 200) p.seekTo(time % m.span)
    }

    private fun release() { main?.release(); song?.release(); main = null; song = null; songIs = null; loaded = null }

    override fun onStop() { super.onStop(); main?.pause() }
    override fun onDestroy() {
        super.onDestroy()
        save?.cancel(); save = null; release()
    }

    // The strip

    override fun seek(t: Long, done: Boolean) {
        val p = main ?: return
        if (busy) return
        p.pause(); time = t
        p.setScrubbingModeEnabled(!done)
        load(); tick()
    }

    override fun pull(i: Int, first: Boolean, to: Long, done: Boolean) {
        val s = source ?: return
        if (busy) return
        main?.pause()
        change(film.pull(i, first, to, s.length), done)
        val p = film.pieces[i]
        time = film.begin(i) + if (first) 0 else p.length
        main?.setScrubbingModeEnabled(!done)
        // The last picture of a piece is the one before its end.
        if (done) load() else show(listOf(Piece(0, s.length)), 0, if (first) p.from else p.to - 1)
        tick()
    }

    override fun pick(i: Int) { chosen = i; sync() }
    override fun held(yes: Boolean, step: Float) { if (tab == 0) tip?.text = if (yes && step > 40) "Slide your finger up for smaller steps" else CUT }

    // The picture

    override fun crop(shape: Shape, done: Boolean) = change(settled(film.copy(shape = shape)), done)
    override fun words(x: Float, y: Float, done: Boolean) { film.caption?.let { change(film.copy(caption = it.copy(x = x, y = y)), done) } }
    override fun tapped() { if (currentFocus is EditText) hideKeyboard() else toggle() }

    /** Words always stay where they can be seen. */
    private fun settled(f: Film): Film {
        val w = f.words ?: return f; val s = source ?: return f
        val (x, y) = Lettering(s, f.shape, w.text).place(w.x, w.y)
        return f.copy(caption = w.copy(x = x, y = y))
    }

    // The choices

    override fun open(tab: Int) {
        hideKeyboard(); commit()
        this.tab = tab; cards = emptyList(); tip = null; shapes = null
        show(tab, if (source == null) hint(" ") else when (tab) { 0 -> cut(); 1 -> crop(); 2 -> music(); 3 -> words(); else -> compress() })
        sync()
    }

    private fun cut() = column(hint(CUT).also { tip = it }, buttons(
        tool(R.drawable.ic_split, "Split here") {
            val f = film.split(time)
            if (f == null) notice("Move the white line further from the end first") else { chosen = film.at(time).first + 1; change(f, true); load() }
        },
        tool(R.drawable.ic_trash, "Delete part") {
            if (film.pieces.size < 2) notice("This is the only part. Split it first.")
            else { main?.pause(); val i = chosen; time = film.begin(i); change(film.without(i), true); load() }
        },
        tool(R.drawable.ic_frame, "Save frame") { still() },
    ))

    private fun crop() = column(Choices(this, CropTool.PRESETS.map { it.first }) { i ->
        val m = over.math ?: return@Choices
        val r = CropTool.PRESETS[i].second
        // Starts from the whole picture, so going through the shapes never makes it smaller and smaller.
        change(settled(film.copy(shape = m.place(Shape(), m.box(Shape()), r))), true)
    }.also { shapes = it }, hint("Drag the corners, or the picture itself"))

    private fun music(): View {
        val quiet = tool(if (film.mute) R.drawable.ic_mute else R.drawable.ic_sound, if (film.mute) "Sound is off" else "Mute video") { change(film.copy(mute = !film.mute), true); open(2) }
            .on(source!!.sound)
        val m = film.music ?: return column(hint(if (source!!.sound) "The music plays along with the sound of the video" else "This video has no sound of its own"), buttons(
            tool(R.drawable.ic_plus, "Choose music") { try { songs.launch(arrayOf("audio/*", "application/ogg")) } catch (e: Exception) { notice("No app can open music on this phone") } }, quiet,
        ))
        return column(
            Slide(this, "Volume", 0f, 1f, 0.7f) { v, done -> film.music?.let { change(film.copy(music = it.copy(volume = v)), done) } }.apply { value = m.volume },
            Slide(this, "Start at", 0f, max(1L, m.length - 1000) / 1000f, 0f, { Film.time((it * 1000).toLong()) }) { v, done ->
                film.music?.let { change(film.copy(music = it.copy(start = (v * 10).toLong() * 100)), done) }
                // The only way to tell is to hear it.
                if (done) { main?.pause(); play() }
            }.apply { value = m.start / 1000f },
            buttons(quiet, tool(R.drawable.ic_trash, "Remove music") { change(film.copy(music = null), true); music(false); open(2) }),
        )
    }

    private fun song(uri: Uri) {
        // Without this, the song would be gone once Android has closed the app in between.
        try { contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) } catch (e: Exception) { /* Not every app offers it. */ }
        Previews.slow.execute {
            val m = Source.song(this, uri)
            runOnUiThread {
                if (isDestroyed) return@runOnUiThread
                if (m == null) notice("This song can't be used. Try another file.") else { change(film.copy(music = m), true); open(2) }
            }
        }
    }

    private fun words(): View {
        val c = film.caption ?: return column(hint("Words that show for as long as you like"), buttons(tool(R.drawable.ic_plus, "Add text") {
            val from = min(time, max(0, film.total - 3000))
            change(film.copy(caption = Caption("", film.shape.run { (left + right) / 2 }, film.shape.run { top + (bottom - top) * 0.25f }, from, min(film.total, from + 3000))), true)
            main?.pause(); time = max(time, from).coerceAtMost(max(from, min(film.total, from + 3000) - 1)); load(); open(3)
            field?.let { it.requestFocus(); it.post { getSystemService(InputMethodManager::class.java).showSoftInput(it, 0) } }
        }))
        val f = EditText(this).apply {
            setText(c.text); setSelection(c.text.length); hint = "Write something"; contentDescription = "Text"
            typeface = Fonts.sans; textSize = 17f; setTextColor(this@VideoActivity.colors.text); setHintTextColor(this@VideoActivity.colors.soft)
            background = shape(this@VideoActivity.colors.raised, 16); setPadding(dp(16), dp(13), dp(16), dp(13))
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES; imeOptions = EditorInfo.IME_ACTION_DONE or EditorInfo.IME_FLAG_NO_EXTRACT_UI
            filters = arrayOf(InputFilter.LengthFilter(60)); isSingleLine = true
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply { setMargins(dp(26), dp(6), dp(26), dp(6)) }
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun afterTextChanged(e: Editable) { film.caption?.let { change(settled(film.copy(caption = it.copy(text = e.toString()))), false) } }
            })
            setOnFocusChangeListener { _, on -> if (!on) { commit(); sync() } }
            setOnEditorActionListener { _, _, _ -> hideKeyboard(); true }
        }
        field = f
        return column(f, hint("Drag the text on the video. The pink bar is when it shows."), buttons(tool(R.drawable.ic_trash, "Remove text") { hideKeyboard(); change(film.copy(caption = null), true); open(3) }))
    }
    private var field: EditText? = null

    private fun hideKeyboard() { currentFocus?.let { if (it is EditText) { getSystemService(InputMethodManager::class.java).hideSoftInputFromWindow(it.windowToken, 0); it.clearFocus() } } }

    private fun compress(): View {
        val s = source!!
        fun card(title: String, small: Boolean): Pair<View, TextView> {
            val detail = text("", 13f)
            return LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL; setPadding(dp(16), dp(14), dp(16), dp(14)); isFocusable = true
                addView(text(title, 15f, font = Fonts.bold)); addView(detail.apply { setPadding(0, dp(6), 0, 0) })
                layoutParams = LinearLayout.LayoutParams(0, -2, 1f).apply { setMargins(dp(5), dp(4), dp(5), dp(4)) }
                setOnClickListener { if (small && !s.canShrink) notice("This video is so small already that it would look bad") else change(film.copy(small = small), true) }
            } to detail
        }
        cards = listOf(card("As it is", false), card("Slightly smaller", true))
        return column(
            buttons(cards[0].first, cards[1].first).apply { setPadding(dp(13), 0, dp(13), 0) },
            text("Compress more in VidSize", 14f, font = Fonts.bold).apply {
                gravity = Gravity.CENTER; background = ripple(this@VideoActivity.colors.raised, 22); isFocusable = true
                layoutParams = LinearLayout.LayoutParams(-1, dp(46)).apply { setMargins(dp(18), dp(6), dp(18), dp(10)) }
                setOnClickListener { main?.pause(); VidSize.open(this@VideoActivity, listOf(media)) }
            },
        )
    }

    private fun sizes() {
        val s = source ?: return
        for ((i, c) in cards.withIndex()) {
            val small = i == 1; val f = film.copy(small = small); val on = film.small == small
            val about = if (small || s.redo(f) || f.music != null || f.mute) "about " else ""
            c.second.text = if (small && !s.canShrink) "Already small" else "${s.name(f)}, $about${bytes(s.bytes(f))}"
            c.first.background = ripple(if (on) colors.mark else colors.raised, 16); c.first.isSelected = on
            c.first.alpha = if (small && !s.canShrink) 0.5f else 1f
            for (k in 0..1) ((c.first as ViewGroup).getChildAt(k) as TextView).setTextColor(if (on) colors.onMark else if (k == 0) colors.text else colors.soft)
        }
    }

    // Saving

    /** What is on the screen now, as a photo. */
    private fun still() {
        val s = source ?: return
        if (busy) return
        main?.pause(); busy = true
        val f = film; val t = min(time, film.total - 1); val at = f.at(t).second
        val home = media.path.takeIf { Actions.allowed(it) } ?: "Pictures/Frames/"
        Making.pool.execute {
            val meta = MediaMetadataRetriever()
            val uri = try {
                meta.setDataSource(this, media.uri)
                // The sound can go on a little longer than the picture.
                val b = listOf(at, at - 100, at - 1000).firstNotNullOf { meta.getFrameAtTime(max(0, it) * 1000, MediaMetadataRetriever.OPTION_CLOSEST) }
                val r = s.crop(f.shape)
                val out = Bitmap.createBitmap(if (f.cropped) r.width() else s.width, if (f.cropped) r.height() else s.height, Bitmap.Config.ARGB_8888)
                Canvas(out).apply {
                    if (f.cropped) translate(-r.left.toFloat(), -r.top.toFloat())
                    drawBitmap(b, Matrix().apply { setScale(s.width / b.width.toFloat(), s.height / b.height.toFloat()) }, android.graphics.Paint(android.graphics.Paint.FILTER_BITMAP_FLAG))
                    f.words?.let { w -> if (t in w.from until w.to) Lettering(s, f.shape, w.text).draw(this, w) }
                }
                Making.file(this, false, home, Making.name("Frame", "jpg"), "image/jpeg") { _, to -> to().use { check(out.compress(Bitmap.CompressFormat.JPEG, 95, it)) } }
            } catch (e: Exception) { null } catch (e: OutOfMemoryError) { null } finally { meta.release() }
            runOnUiThread {
                if (isDestroyed) return@runOnUiThread
                busy = false; Library.refreshSoon()
                if (uri == null) notice("Couldn't save this frame") else notice("This frame was saved as a photo", "Share") { Sharing.hand(this, listOf(Ready(uri, "image/jpeg"))) }
            }
        }
    }

    override fun save() {
        val s = source ?: return
        hideKeyboard(); commit()
        val f = film.plain().copy(shape = film.shape)
        val temp = File(cacheDir, "video-new.mp4").apply { delete() }
        // It is made in one place and then copied to where it belongs, so there has to be room for two.
        val need = s.bytes(f) * 2 + 50_000_000
        if (cacheDir.usableSpace < need) return notice("There isn't enough space. This needs about ${bytes(need)}.")
        busy = true; stopped = false
        time = min(time, film.total)
        // Many phones can only work on a few videos at once.
        release(); tick()
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val wait = Waiting(this, "Saving. Keep the app open.", 1) { stopped = true; save?.cancel(); save = null; again() }
        save = VideoSave(this, media.uri, s, f, temp, { wait.at(it * 0.97f) }) { ok, dimmed ->
            save = null
            if (!ok) return@VideoSave wait.done { again(); notice(if (s.hdr) "This phone couldn't save this HDR video" else "Couldn't save. Your changes are still here, so you can try again.") }
            val home = media.path.takeIf { Actions.allowed(it) || it.startsWith("Movies/") } ?: "Movies/Edited/"
            Making.pool.execute {
                val uri = Making.file(this, true, home, Making.name("Video", "mp4"), "video/mp4") { _, to ->
                    temp.inputStream().use { i -> to().use { o -> val b = ByteArray(1 shl 17); while (true) { val n = i.read(b); if (n < 0) break; if (stopped) throw Stopped(); o.write(b, 0, n) } } }
                }
                temp.delete()
                runOnUiThread {
                    if (isDestroyed || stopped) return@runOnUiThread
                    wait.done {
                        if (uri == null) { again(); notice("Couldn't save. Your changes are still here, so you can try again.") }
                        else { busy = false; made(uri, "video/mp4", if (dimmed) "Saved as a new video, without HDR. The original stays." else "Saved as a new video. The original stays.") }
                    }
                }
            }
        }.also { it.start() }
    }

    private fun again() { busy = false; window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON); load(); sync() }

    /** The picture in the middle, as big as it fits, and [over] on all of it. */
    inner class Stage : ViewGroup(this) {
        val picture = TextureView(this@VideoActivity).apply { alpha = 0f }
        val over = Over(this@VideoActivity, this@VideoActivity)
        private val poster = ImageView(this@VideoActivity).apply { scaleType = ImageView.ScaleType.FIT_XY }
        private val words = text("", 15f, colors.soft).apply { gravity = Gravity.CENTER }
        init { addView(poster); addView(picture); addView(over); addView(words) }

        private var seen = Shape()
        fun fit() { if (seen != if (tab == 1) Shape() else film.shape) requestLayout() }
        fun poster(b: Bitmap) = poster.setImageBitmap(b)
        fun say(t: String) { words.text = t }

        override fun onMeasure(w: Int, h: Int) {
            setMeasuredDimension(MeasureSpec.getSize(w), MeasureSpec.getSize(h))
            place()
            fun exactly(v: Int) = MeasureSpec.makeMeasureSpec(v, MeasureSpec.EXACTLY)
            for (v in listOf(poster, picture)) v.measure(exactly(over.frame.width().toInt()), exactly(over.frame.height().toInt()))
            for (v in listOf(over, words)) v.measure(exactly(measuredWidth), exactly(measuredHeight))
        }
        private fun place() {
            val s = source; val side = dp(14); val wide = max(1, measuredWidth - 2 * side); val high = max(1, measuredHeight - 2 * dp(10))
            val a = if (s == null) 1f else s.width / s.height.toFloat()
            // The part that is kept fills the space, except while it is being chosen.
            seen = if (tab == 1) Shape() else film.shape
            val pw = seen.right - seen.left; val ph = seen.bottom - seen.top
            val w = min(wide / pw, high * a / ph).toInt(); val h = (w / a).toInt()
            val x = (measuredWidth / 2f - w * (seen.left + pw / 2)).toInt(); val y = (measuredHeight / 2f - h * (seen.top + ph / 2)).toInt()
            over.frame.set(x.toFloat(), y.toFloat(), (x + w).toFloat(), (y + h).toFloat())
        }
        override fun onLayout(c: Boolean, l: Int, t: Int, r: Int, b: Int) {
            over.frame.let { f -> for (v in listOf(poster, picture)) v.layout(f.left.toInt(), f.top.toInt(), f.right.toInt(), f.bottom.toInt()) }
            over.layout(0, 0, r - l, b - t); words.layout(0, 0, r - l, b - t); over.invalidate()
        }
    }

    companion object {
        private const val PICTURES = 24
        private const val CUT = "Pull the yellow ends to trim. To cut out the middle, split twice and delete the part between."
        private val TEAL = 0xFF5FB3BD.toInt()
        fun open(s: Screen, m: Media) = s.startActivity(Intent(s, VideoActivity::class.java).putExtra("id", m.id))
    }
}

/** The owner's own app for making videos smaller. It gets the videos to read, and saves what it makes as new files. */
object VidSize {
    const val APP = "com.vidsize.app"
    const val PAGE = "https://vortexmc.space/vidsize/"

    fun open(s: Screen, items: List<Media>) {
        // Locked videos never get here, and must never leave if they do.
        val videos = items.filter { it.video && !it.locked }
        if (videos.isEmpty()) return
        val send = Sharing.intent(s, videos.map { it.uri }, videos.map { it.mime }).setPackage(APP)
        val app = s.packageManager.getLaunchIntentForPackage(APP)
        when {
            send.resolveActivity(s.packageManager) != null -> try { s.startActivity(send) } catch (e: RuntimeException) {
                s.notice(if (videos.size > 1) "That's too many to send at once. Try fewer." else "Couldn't send this to VidSize")
            }
            // A VidSize from before it could be sent videos.
            app != null -> s.ask("Update VidSize first", "This VidSize can't take videos from Sleeve yet. Open it to update it, then try again.", "Open VidSize") { go(s, app) }
            else -> s.ask("VidSize isn't installed", "VidSize is the app that makes videos smaller. Install it, then try again.", "Get VidSize") { go(s, Intent(Intent.ACTION_VIEW, Uri.parse(PAGE))) }
        }
    }
    private fun go(s: Screen, i: Intent) { try { s.startActivity(i) } catch (e: Exception) { s.notice("No app can open this") } }
}
