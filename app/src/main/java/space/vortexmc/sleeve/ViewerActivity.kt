package space.vortexmc.sleeve

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.app.Activity
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.RectF
import android.graphics.drawable.ColorDrawable
import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
import android.text.TextUtils
import android.text.format.DateUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.animation.PathInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts.StartActivityForResult
import androidx.core.graphics.ColorUtils
import androidx.core.view.ViewCompat
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat.AccessibilityActionCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat.Type
import androidx.core.view.WindowInsetsControllerCompat
import androidx.core.view.doOnPreDraw
import androidx.lifecycle.Lifecycle
import androidx.recyclerview.widget.RecyclerView
import androidx.viewpager2.widget.ViewPager2
import kotlin.math.abs

/**
 * Photos and videos one at a time, as a deck of cards. Swiping throws the card away, pulling down puts it back in the grid, pulling up
 * puts it in an album. Focus is the same photo alone on black.
 */
@SuppressLint("NotifyDataSetChanged", "SetTextI18n")
class ViewerActivity : Screen() {
    lateinit var pager: ViewPager2; private set
    lateinit var playback: Playback; private set
    lateinit var filing: Filing; private set
    /** 0 for a card, 1 for Focus, and in between on the way. */
    var focus = 0f; private set
    /** The photo is on its way back to the grid. */
    var leaving = false; private set
    /** False when the phone is set to remove animations. */
    val lively get() = ValueAnimator.areAnimatorsEnabled()

    private lateinit var root: Stage
    private lateinit var head: LinearLayout
    private lateinit var back: View
    private lateinit var words: View
    private lateinit var info: View
    private lateinit var date: TextView
    private lateinit var place: TextView
    private lateinit var focusButton: LinearLayout
    private lateinit var strip: Strip
    private lateinit var note: LinearLayout
    private lateinit var tools: LinearLayout

    private var list: List<Media> = emptyList()
    private var source: String? = null
    private var wanted = -1L
    /** A photo the editor just made, to go to as soon as the library has it. */
    private var made = -1L
    private var tile: ((Long) -> Spot?)? = null
    private var focused = false
    private var shown = true
    private var before = true
    private var zoomed = false
    private var dropping = false
    private var ground = 0f; set(x) { field = x; paint() }
    /** How visible the other cards are. */
    var others = 1f; set(x) { if (field != x) { field = x; poseAll() } }
    private val adapter = Adapter()
    private val refresh: () -> Unit = { update() }
    private val sharpen = Runnable { if (pager.scrollState == ViewPager2.SCROLL_STATE_IDLE && !strip.busy && !leaving) { pages().forEach { it.sharpen() }; ahead() } }
    private val editor = registerForActivityResult(StartActivityForResult()) { r ->
        if (r.resultCode == Activity.RESULT_OK) { made = lastSeen ?: -1; if (list.any { it.id == made }) goTo(made) }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setUp()
        window.decorView.setBackgroundColor(Color.TRANSPARENT)
        source = intent.getStringExtra("source")
        if (source == Locked.KEY) { if (!Locked.open) return finish(); Locked.guard(this, ::finish) }
        tile = home.also { home = null }
        root = Stage(this)
        pager = ViewPager2(this).apply { adapter = this@ViewerActivity.adapter; offscreenPageLimit = 1 }
        pager.getChildAt(0).defaultFocusHighlightEnabled = false
        pager.setPageTransformer { page, pos -> pose(page as Page, pos) }
        root.addView(pager, FrameLayout.LayoutParams(-1, -1))
        playback = Playback(this)
        filing = Filing(this)
        bars()
        setContentView(root)

        val start: Int
        if (source == null) {
            // Only files on this phone: an address on the internet would make the player fetch it.
            list = listOf(outside(intent.data?.takeIf { it.scheme == "content" || it.scheme == "file" } ?: return finish()))
            start = 0
        } else {
            val id = savedInstanceState?.getLong("id") ?: intent.getLongExtra("id", -1)
            list = items ?: Library.source(source!!)
            items = null
            start = list.indexOfFirst { it.id == id }
            if (start < 0 && Library.loaded) return finish()
            wanted = id
            Library.listen(refresh)
            if (!Library.loaded) Library.start()
        }
        adapter.notifyDataSetChanged()
        strip.list = list; strip.at = start.toFloat()
        if (start > 0) pager.setCurrentItem(start, false)
        pager.registerOnPageChangeCallback(object : ViewPager2.OnPageChangeCallback() {
            override fun onPageScrolled(p: Int, offset: Float, px: Int) { if (!strip.busy) strip.at = p + offset }
            override fun onPageSelected(p: Int) { playback.keepOnly(now()); describe() }
            override fun onPageScrollStateChanged(state: Int) {
                if (state == ViewPager2.SCROLL_STATE_DRAGGING) { others = 1f; made = -1 }
                if (state == ViewPager2.SCROLL_STATE_IDLE) { pages().forEach { if (it.media != now()) it.rest() }; calm() }
            }
        })
        describe()
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                val p = page()
                if (filing.on) { if (!filing.busy) filing.back() }
                else if (p?.zoomed == true) p.zoomTo(1f) else if (focused) focus(false) else leave()
            }
        })
        if (savedInstanceState == null && start >= 0) root.doOnPreDraw { arrive() } else ground = 1f
    }

    override fun onSaveInstanceState(outState: Bundle) { super.onSaveInstanceState(outState); now()?.let { outState.putLong("id", it.id) } }

    /** A photo or video that another app asked to open. */
    private fun outside(uri: Uri): Media {
        val mime = contentResolver.getType(uri) ?: intent.type ?: "image/*"
        var name = uri.lastPathSegment ?: ""
        var size = 0L
        try {
            contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { c ->
                if (c.moveToFirst()) { name = c.getString(0) ?: name; size = c.getLong(1) }
            }
        } catch (e: Exception) { /* The name is only a label. */ }
        return Media(-1, mime.startsWith("video"), name, 0, "", "", "", mime, 0, 0, size, 0, 0, 0, false)
    }

    /** True for photos on this phone, which can be put into albums. */
    val files get() = source != null && source != "trash" && source != Locked.KEY
    fun uri(m: Media): Uri = if (m.id == -1L) intent.data!! else m.uri
    fun now(): Media? = list.getOrNull(pager.currentItem)
    private val cards get() = pager.getChildAt(0) as RecyclerView
    fun page(): Page? = cards.findViewHolderForAdapterPosition(pager.currentItem)?.itemView as? Page
    private fun pages(): List<Page> = cards.let { r -> List(r.childCount) { r.getChildAt(it) as Page } }

    // Which photo

    fun update() {
        if (leaving || dropping || filing.on || source == null) return
        val next = Library.source(source!!)
        if (next == list) return now().let { if (it != null) fillNote(it) }
        val at = pager.currentItem
        val keep = if (next.any { it.id == made }) made else now()?.id ?: wanted
        val to = next.indexOfFirst { it.id == keep }
        val p = page()
        if (next.isEmpty() && !Library.loaded) return
        if (to < 0 && p != null && list.isNotEmpty() && lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) {
            // It was deleted or moved. Its card drops away while the next one comes up.
            dropping = true
            playback.stop()
            val by = if (at < list.size - 1) 1 else -1
            val other = pages().firstOrNull { it.media == list.getOrNull(at + by) }
            run(260, { dropping = false; p.alpha = 1f; replace(at) }) { t ->
                p.translationY = t * dp(140); p.scaleX = 1 - t * 0.6f; p.scaleY = p.scaleX; p.alpha = 1 - t
                other?.let { pose(it, by * (1 - t)) }
            }
        } else replace(if (to < 0) at else to, next)
    }

    private fun replace(to: Int, next: List<Media> = Library.source(source!!)) {
        if (next.isEmpty()) return finish()
        list = next
        adapter.notifyDataSetChanged()
        pager.setCurrentItem(to.coerceAtMost(next.size - 1), false)
        strip.list = next; strip.at = pager.currentItem.toFloat()
        // Without this, the page that slides in after a delete keeps the gap it had as a neighbor.
        pager.post { pager.requestTransform() }
        if (now()?.id == made) made = -1
        playback.keepOnly(now())
        describe()
    }

    private fun goTo(id: Long) { made = -1; pager.setCurrentItem(list.indexOfFirst { it.id == id }, false); pager.post { pager.requestTransform() } }

    /** Photo [id] is back where it was, or will be as soon as the library knows. */
    fun goBackTo(id: Long) { made = id; if (list.any { it.id == id }) goTo(id) }

    /** The photo in front went into an album. The last one gives way to the one before it, but only if the album is what this screen shows. */
    fun turnPast() {
        val at = pager.currentItem
        pager.setCurrentItem(if (at < list.size - 1) at + 1 else if (at > 0 && source!!.startsWith("album:")) at - 1 else at, false)
        pager.post { pager.requestTransform() }
    }

    /** The strip is being dragged past this photo. */
    fun scrub(to: Int) = pager.setCurrentItem(to, false)
    fun turnTo(to: Int) = pager.setCurrentItem(to, lively)
    fun flick(right: Boolean) = turnTo((pager.currentItem + if (right == (pager.layoutDirection == View.LAYOUT_DIRECTION_RTL)) 1 else -1).coerceIn(list.indices))

    /** Once nothing has moved for a moment, the photos on and next to the screen are read in full. */
    fun calm() { root.removeCallbacks(sharpen); root.postDelayed(sharpen, 80) }

    /** One more photo each way is made ready, so swiping quickly doesn't run into empty cards. */
    private fun ahead() {
        for (d in intArrayOf(-2, 2)) list.getOrNull(pager.currentItem + d)?.let { if (it.id != -1L && Previews.peek(it) == null) Previews.load(this, it, it.uri) }
    }

    // How the cards lie

    private fun pose(p: Page, at: Float) {
        p.pos = at
        val w = root.width.toFloat()
        if (w == 0f) return
        val side = if (pager.layoutDirection == View.LAYOUT_DIRECTION_RTL) -1 else 1
        val flat = if (lively) focus else 1f
        var x = 0f; var y = 0f; var k = 1f; var turn = 0f; var dim = 0f
        if (at <= 0) { x = at * w * 0.25f; turn = at * 16 } else {
            // The next card waits behind this one and peeks out below it.
            val q = minOf(at, 1f)
            val front = cards.findViewHolderForAdapterPosition(cards.getChildAdapterPosition(p) - 1)?.itemView as? Page
            area((front ?: p).media, room)
            val h = minOf(p.box.height(), room.height())
            val foot = maxOf(room.centerY() + h / 2, front?.box?.bottom ?: 0f) + dp(12)
            val small = 0.92f * h / p.box.height().coerceAtLeast(1f)
            x = -at * w; k = 1 - (1 - small) * q
            y = q * (foot - p.box.centerY() - p.box.height() * small / 2)
            dim = 0.45f * q
        }
        p.pivotX = p.box.centerX(); p.pivotY = p.box.centerY()
        p.translationX = side * (x + (at * dp(24) - x) * flat)
        p.translationY = y * (1 - flat)
        p.scaleX = 1 + (k - 1) * (1 - flat); p.scaleY = p.scaleX
        p.rotation = side * turn * (1 - flat)
        p.translationZ = -at
        p.dim = dim * (1 - flat)
        // The one after the next only comes up once the next leaves its place.
        p.alpha = (if (p.media == now()) 1f else others) * mix((2 - at).coerceIn(0f, 1f), 1f, flat)
    }

    private fun poseAll() = pages().forEach { pose(it, it.pos) }
    fun placeAll() = pages().forEach { it.place(); pose(it, it.pos) }

    private var top = 0f
    private var low = 0f
    private var left = 0f
    private var right = 0f
    private var underControls = 0f
    private var underNote = 0f
    private val room = RectF()
    private var edge = IntArray(4)

    /** Where a card may lie. Videos leave room for their controls, and photos with a note for that. */
    fun area(m: Media?, out: RectF) = out.set(left, top, right, low - (if (m?.video == true) underControls else 0f) - if (m != null && Notes.has(m)) underNote else 0f)

    /** Places the bars. A phone on its side has the buttons at the right and the strip at the top, so the photo keeps the height. */
    fun arrange(w: Int, h: Int) {
        val (l, t, r, b) = edge
        val wide = w > h && h < dp(480)
        fun View.at(gravity: Int, width: Int, height: Int, l: Int = 0, t: Int = 0, r: Int = 0, b: Int = 0) =
            (layoutParams as FrameLayout.LayoutParams).let { it.gravity = gravity; it.width = width; it.height = height; it.setMargins(l, t, r, b) }
        val foot = b + if (b == 0) dp(16) else dp(6)
        val has = tools.childCount > 0
        val column = if (wide && has) dp(if (source == "trash") 108 else 74) + dp(12) else 0
        head.at(Gravity.TOP or Gravity.LEFT, w - l - r - column - dp(28), dp(48), l + dp(14), t + dp(10))
        (words.layoutParams as LinearLayout.LayoutParams).let { it.width = if (wide) dp(210) else 0; it.weight = if (wide) 0f else 1f }
        // Notices appear right above the dock, which only works while it lies at the bottom.
        tools.tag = if (wide) null else "dock"
        tools.orientation = if (wide) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
        for (i in 0 until tools.childCount) (tools.getChildAt(i).layoutParams as LinearLayout.LayoutParams).let {
            it.width = if (wide) -1 else 0; it.height = if (wide) 0 else dp(58); it.weight = 1f
        }
        fitLabels(tools, if (wide) column - dp(24) else (w - l - r - dp(36)) / maxOf(1, tools.childCount))
        left = l + dp(14).toFloat(); right = w - r - dp(14f) - column
        if (wide) {
            tools.at(Gravity.RIGHT or Gravity.CENTER_VERTICAL, column - dp(12), minOf(dp(58) * tools.childCount + dp(12), h - t - b - dp(16)), 0, t, r + dp(12), b)
            strip.at(Gravity.TOP or Gravity.LEFT, w - l - r - column - dp(14 + 44 + 12 + 210 + 12 + 112 + 14), dp(56), l + dp(14 + 44 + 12 + 210 + 12), t + dp(6))
            playback.bar.at(Gravity.BOTTOM or Gravity.LEFT, w - l - r - column - dp(28), dp(56), l + dp(14), 0, 0, b + dp(10))
            top = t + dp(68f); low = h - b - dp(14f)
        } else {
            tools.at(Gravity.BOTTOM, -1, dp(70), l + dp(12), 0, r + dp(12), foot)
            val under = foot + if (has) dp(78) else 0
            strip.at(Gravity.BOTTOM, -1, dp(56), l, 0, r, under)
            val controls = under + if (strip.visibility == View.GONE) 0 else dp(64)
            playback.bar.at(Gravity.BOTTOM, -1, dp(56), l + dp(12), 0, r + dp(12), controls)
            top = maxOf(dp(84f), t + dp(66f)); low = h - controls - dp(14f)
        }
        underControls = dp(64f)
        // Two lines, or one on a phone on its side.
        words(note).maxLines = if (wide) 1 else 2
        underNote = dp(26f) + (if (wide) 18 else 36) * resources.displayMetrics.scaledDensity
        note.at(Gravity.BOTTOM or Gravity.LEFT, -2, -2, left.toInt(), 0, w - right.toInt(), h - low.toInt() - dp(if (wide) 4 else 12))
        filing.arrange(w, h, l, t, r, b)
    }

    private fun dp(x: Float) = x * density

    // The bars

    private fun bars() {
        date = text("", 17f, font = Fonts.bold).apply { isSingleLine = true; ellipsize = TextUtils.TruncateAt.END }
        place = text("", 14f, colors.soft).apply { isSingleLine = true; ellipsize = TextUtils.TruncateAt.END; setPadding(0, dp(4), 0, 0) }
        words = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_VERTICAL
            addView(date); addView(place)
            setOnClickListener { details() }
            ViewCompat.replaceAccessibilityAction(this, AccessibilityActionCompat.ACTION_CLICK, "Show details", null)
        }
        back = iconButton(R.drawable.ic_back, "Back") { leave() }.apply { background = ripple(colors.raised) }
        info = iconButton(R.drawable.ic_info, "Details") { details() }.apply { visibility = if (source == null) View.VISIBLE else View.GONE }
        focusButton = row(ImageView(this).apply { setImageResource(R.drawable.ic_focus); imageTintList = ColorStateList.valueOf(colors.ink) }, text("Focus", 15f, colors.ink, Fonts.bold)).apply {
            getChildAt(0).layoutParams = LinearLayout.LayoutParams(dp(20), dp(20)).apply { marginEnd = dp(7) }
            background = ripple(colors.cream)
            setPadding(dp(14), 0, dp(16), 0)
            contentDescription = "Focus"; isFocusable = true
            setOnClickListener { focus(!focused) }
        }
        val gap = View(this)
        head = row(back, words, gap, info, focusButton).apply {
            back.layoutParams = LinearLayout.LayoutParams(dp(44), dp(44))
            words.layoutParams = LinearLayout.LayoutParams(0, -1, 1f).apply { marginStart = dp(12); marginEnd = dp(8) }
            gap.layoutParams = LinearLayout.LayoutParams(0, 1, 0.001f)
            focusButton.layoutParams = LinearLayout.LayoutParams(-2, dp(44))
        }
        strip = Strip(this).apply { if (source == null) visibility = View.GONE }
        note = row(ImageView(this).apply { setImageResource(R.drawable.ic_note); imageTintList = ColorStateList.valueOf(colors.mark) }, text("", 14f).apply { ellipsize = TextUtils.TruncateAt.END }).apply {
            getChildAt(0).layoutParams = LinearLayout.LayoutParams(dp(20), dp(20)).apply { marginEnd = dp(10) }
            background = ripple(colors.raised, 20); minimumHeight = dp(44)
            setPadding(dp(14), dp(8), dp(16), dp(8))
            setOnClickListener { now()?.let { writeNote(it) } }
        }
        tools = LinearLayout(this).apply { background = shape(colors.cream, 28); setPadding(dp(6), dp(6), dp(6), dp(6)) }
        fun add(icon: Int, label: String, tap: (Media) -> Unit) =
            tool(icon, label, colors.ink) { now()?.let(tap) }.apply { background = ripple(null, 22) }.also(tools::addView)
        when (source) {
            null -> tools.visibility = View.GONE
            "trash" -> {
                add(R.drawable.ic_restore, "Restore") { actions.restore(listOf(it)) }
                add(R.drawable.ic_info, "Details") { details() }
                add(R.drawable.ic_trash, "Delete for good") { actions.erase(listOf(it)) }
            }
            Locked.KEY -> {
                add(R.drawable.ic_unlock, "Move out") { release(listOf(it)) }
                add(R.drawable.ic_share, "Share") { shareLocked(listOf(it)) }
                add(R.drawable.ic_info, "Details") { details() }
                add(R.drawable.ic_trash, "Delete") { eraseLocked(listOf(it)) }
            }
            else -> {}
        }
        for (x in listOf(head, strip, playback.bar, note, tools)) root.addView(x, FrameLayout.LayoutParams(-1, -2))
        for (x in panels) { x.alpha = 0f; if (x.visibility == View.VISIBLE) x.visibility = View.INVISIBLE }
        root.addView(filing.tray, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM))
        // Full screen hides the system bars, but nothing should jump when it does.
        ViewCompat.setOnApplyWindowInsetsListener(root) { _, i ->
            val s = i.getInsetsIgnoringVisibility(Type.systemBars() or Type.displayCutout())
            edge = intArrayOf(s.left, s.top, s.right, s.bottom)
            root.requestLayout()
            i
        }
    }

    /** Everything that comes and goes, apart from what this screen never shows. */
    private val panels get() = listOf(back, words, info, focusButton, strip, playback.bar, note, tools).filter { it.visibility != View.GONE }

    private fun wants(x: View) = !leaving && !filing.on && shown && (x === focusButton || !focused) && (x !== playback.bar || now()?.video == true) &&
        (x !== note || now()?.let(Notes::has) == true)

    fun showBars() {
        for (x in panels) {
            val on = wants(x)
            x.animate().cancel()
            if (on) x.visibility = View.VISIBLE
            x.animate().alpha(if (on) 1f else 0f).setDuration(160).withEndAction { if (!wants(x)) x.visibility = View.INVISIBLE }
        }
        WindowCompat.getInsetsController(window, root).apply {
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            if (leaving || shown && !focused) show(Type.systemBars()) else hide(Type.systemBars())
        }
    }

    fun onBars(x: Float, y: Float): Boolean {
        fun hit(p: View): Boolean {
            if (p.visibility != View.VISIBLE) return false
            var l = p.left; var t = p.top
            if (p.parent === head) { l += head.left; t += head.top }
            return x >= l && x < l + p.width && y >= t && y < t + p.height
        }
        return panels.any { wants(it) && hit(it) }
    }

    fun tap() { shown = !shown; showBars() }

    fun doubleTap(x: Float, y: Float) { if (now()?.video == true) playback.doubleTap(x / root.width) else page()?.doubleTap(x, y) }

    /** Zooming in clears the screen, and zooming out brings back what was there. */
    fun zoomMoved(p: Page) {
        if (p.flying || leaving) return
        if (p.zoom > 1f || zoomed) others = 1 - p.alone
        if (p.zoomed == zoomed) return
        zoomed = p.zoomed
        if (zoomed) { before = shown; shown = false } else shown = before
        showBars()
    }

    private fun moment(m: Media): String {
        val time = DateUtils.formatDateTime(this, m.taken, DateUtils.FORMAT_SHOW_TIME)
        return when {
            m.taken == 0L -> m.name
            DateUtils.isToday(m.taken) -> "Today, $time"
            DateUtils.isToday(m.taken + DateUtils.DAY_IN_MILLIS) -> "Yesterday, $time"
            // The weekday only fits when there is no year.
            else -> DateUtils.formatDateTime(this, m.taken, DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_ABBREV_ALL or
                if (abs(System.currentTimeMillis() - m.taken) < 180 * DateUtils.DAY_IN_MILLIS) DateUtils.FORMAT_SHOW_WEEKDAY or DateUtils.FORMAT_NO_YEAR else 0) + ", $time"
        }
    }

    /** What a screen reader says for a card. */
    fun spoken(m: Media) = (if (m.video) "Video, ${clock(m.duration)}, " else "Photo, ") + moment(m) + if (m.favorite) ", favorite" else ""

    private fun describe() {
        val m = now() ?: return
        // The editor leaves the new photo's id here while this screen waits behind it.
        if (lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) lastSeen = m.id
        date.text = moment(m)
        val kind = if (m.expires > 0) "Removed " + DateUtils.getRelativeTimeSpanString(m.expires, System.currentTimeMillis(), DateUtils.DAY_IN_MILLIS).toString().replaceFirstChar { it.lowercase() } else m.bucket
        place.text = listOfNotNull(kind.ifEmpty { null }, if (source == null) null else "${pager.currentItem + 1} of ${list.size}").joinToString(", ")
        place.visibility = if (place.text.isEmpty()) View.GONE else View.VISIBLE
        fillTools(m)
        fillNote(m)
        pages().forEach { it.awake(it.media == m) }
        playback.show()
        page()?.let(::zoomMoved)
        if (ground == 1f) showBars()
    }

    private fun words(x: LinearLayout) = x.getChildAt(1) as TextView

    private fun fillNote(m: Media) {
        val t = Notes.text(m)
        note.translationY = if (m.video) -underControls else 0f
        val was = note.contentDescription
        note.contentDescription = t?.let { "Note: $it" }
        if (was == note.contentDescription) return
        // The old words stay until the note has faded out.
        if (t != null) words(note).text = t
        placeAll()
        if (ground == 1f) showBars()
    }

    override fun onResume() { super.onResume(); now()?.let { lastSeen = it.id; fillTools(it) } }

    private var toolsFor: Any? = null
    private var hearted: Pair<Long, Boolean>? = null

    /** The chosen buttons that fit this photo. */
    private fun fillTools(m: Media) {
        if (!files) return
        val bar = Acts.bar(m, buttonRoom)
        val key = bar.map { it.key to it.short } to m.favorite
        if (key == toolsFor) return
        toolsFor = key
        // Only when the heart was just given, not when moving on to a photo that has one.
        val loved = m.favorite && hearted == m.id to false
        hearted = m.id to m.favorite
        tools.removeAllViews()
        fun add(icon: Int, label: String, spoken: String = label, tap: (Media) -> Unit) =
            tool(icon, label, colors.ink) { now()?.let(tap) }.apply { background = ripple(null, 22); contentDescription = spoken }.also(tools::addView)
        for (a in bar) if (a.key == "favorite") add(if (m.favorite) R.drawable.ic_heart_on else a.icon, a.label, if (m.favorite) "Remove from favorites" else a.label) { a.run(this, listOf(it)) {} }.also { if (loved) it.popIcon(0.3f) }
        else a.dress(this, add(a.icon, a.short, a.label) { a.run(this, listOf(it)) {} })
        add(R.drawable.ic_menu, "More") { x -> Acts.more(this, x.name, listOf(x), bar.map { it.key }) }
    }

    fun openEditor(m: Media) = editor.launch(Intent(this, EditorActivity::class.java).putExtra("id", m.id))

    fun details() { now()?.let { showDetails(it, uri(it)) } }

    // Moving between the grid, a card and Focus

    /** [step] gets 0 to 1. [done] is skipped if the animation is cancelled. */
    fun run(ms: Long, done: () -> Unit = {}, step: (Float) -> Unit): ValueAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
        duration = ms; interpolator = EASE
        addUpdateListener { step(it.animatedValue as Float) }
        addListener(object : AnimatorListenerAdapter() {
            private var stopped = false
            override fun onAnimationCancel(a: Animator) { stopped = true }
            override fun onAnimationEnd(a: Animator) { if (!stopped) done() }
        })
        start()
    }

    private fun paint(a: Float = ground) =
        root.setBackgroundColor(ColorUtils.setAlphaComponent(ColorUtils.blendARGB(colors.back, Color.BLACK, focus), (a * 255).toInt()))

    private fun arrive() {
        val p = page()
        if (p == null) { ground = 1f; return showBars() }
        val from = tile?.invoke(p.media!!.id)
        others = 0f
        if (from == null) { pager.alpha = 0f; pager.animate().alpha(1f).setDuration(180) }
        ground = 0f
        p.fly(from?.at ?: shrunk(p.box), from?.round ?: dp(ROUND.toFloat()), null, 0f, 320, { ground = it }) {
            run(160) { if (!p.zoomed) others = it }
            if (p.media?.video == true && p.media == now()) playback.play(p)
            calm()
        }
        showBars()
    }

    private fun shrunk(r: RectF) = RectF(r).apply { inset(r.width() * 0.08f, r.height() * 0.08f) }

    private fun focus(on: Boolean) {
        if (focused == on || leaving) return
        focused = on; shown = true
        val p = page()
        zoomed = false
        if (p?.zoomed == true) p.zoomTo(1f)
        val from = focus
        val to = if (on) 1f else 0f
        (focusButton.getChildAt(0) as ImageView).setImageResource(if (on) R.drawable.ic_close else R.drawable.ic_focus)
        (focusButton.getChildAt(1) as TextView).text = if (on) "Exit" else "Focus"
        focusButton.contentDescription = if (on) "Exit" else "Focus"
        run(320) { focus = from + (to - from) * it; paint(); placeAll() }
        showBars()
    }

    /** The card follows the finger and gets smaller, and the grid appears behind it. */
    fun pull(x: Float, y: Float, dx: Float, dy: Float) {
        val f = (dy / root.height).coerceIn(0f, 1f)
        if (f > 0 && others == 1f && !focused) now()?.let { tile?.invoke(it.id) }
        pager.pivotX = x; pager.pivotY = y
        pager.translationX = if (dy > 0) dx else 0f
        pager.translationY = if (dy > 0) dy else dy * 0.15f
        pager.scaleX = 1 - f.coerceAtMost(0.6f) * 0.8f; pager.scaleY = pager.scaleX
        others = (1 - f * 10).coerceIn(0f, 1f)
        if (!focused) paint(1 - (f * 2.4f).coerceAtMost(1f))
        for (v in panels) if (wants(v)) v.alpha = (1 - f * 7).coerceIn(0f, 1f)
    }

    /** Not pulled far enough. */
    fun settle() {
        val x = pager.translationX; val y = pager.translationY; val k = pager.scaleX; val o = others
        val a = Color.alpha((root.background as ColorDrawable).color) / 255f
        run(220) {
            pager.translationX = x * (1 - it); pager.translationY = y * (1 - it); pager.scaleX = k + (1 - k) * it; pager.scaleY = pager.scaleX
            others = o + (1 - o) * it; paint(a + (1 - a) * it)
        }
        showBars()
    }

    /** Pulled down far enough: out of Focus, or back to the grid. */
    fun letGo(p: Page) {
        if (!focused) return leave()
        val from = p.dragged(pager); val round = p.round
        straighten()
        others = 1f
        focus(false)
        p.fly(from, round, null, 0f, 320) { calm() }
    }

    private fun straighten() { pager.translationX = 0f; pager.translationY = 0f; pager.scaleX = 1f; pager.scaleY = 1f }

    fun leave() {
        if (leaving) return
        val p = page()
        val m = p?.media ?: return finish()
        if (p.zoomed) return p.zoomTo(1f) { leave() }
        leaving = true
        playback.pause()
        others = 0f
        showBars()
        val spot = tile?.invoke(m.id)
        // If the grid had to scroll, it needs a moment to lay out its thumbnails.
        if (spot != null || tile == null) land(p, spot) else root.postOnAnimation { root.postOnAnimation { land(p, tile?.invoke(m.id)) } }
    }

    private fun land(p: Page, spot: Spot?) {
        val from = p.dragged(pager)
        val a = Color.alpha((root.background as ColorDrawable).color) / 255f
        straighten()
        if (spot == null) pager.animate().alpha(0f).setDuration(200) else lastSeen = null
        p.fly(from, p.round, spot?.at ?: shrunk(from), spot?.round ?: p.round, if (spot == null) 220 else 300, { ground = a * (1 - it) }) { finish() }
    }

    override fun onStop() { super.onStop(); if (::playback.isInitialized) playback.pause() }

    override fun onDestroy() {
        Library.ignore(refresh)
        if (::root.isInitialized) { root.removeCallbacks(sharpen); playback.stop() }
        super.onDestroy()
    }

    @Suppress("DEPRECATION")
    override fun finish() {
        super.finish()
        overridePendingTransition(0, 0)
    }

    private inner class Adapter : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
        init { setHasStableIds(true) }
        override fun getItemId(p: Int) = list[p].id
        override fun getItemCount() = list.size
        override fun onCreateViewHolder(parent: ViewGroup, type: Int) = object : RecyclerView.ViewHolder(Page(this@ViewerActivity)) {}
        override fun onBindViewHolder(h: RecyclerView.ViewHolder, p: Int) = (h.itemView as Page).bind(list[p])
        override fun onViewRecycled(h: RecyclerView.ViewHolder) = (h.itemView as Page).clear()
    }

    /** Where a thumbnail is in the window, and how round its corners are, in pixels. */
    class Spot(val at: RectF, val round: Float)

    companion object {
        /** Handed over in memory, because a whole library doesn't fit in an Intent. */
        var items: List<Media>? = null
        /** The last photo looked at, so the grid can scroll to it. */
        var lastSeen: Long? = null
        /**
         * Set by the grid before it opens this screen. Gives the place of a photo's thumbnail in the window, for flying out of it and back into it.
         * If the photo isn't on screen, the grid scrolls to it and answers null, and is asked again after its next layout.
         */
        var home: ((Long) -> Spot?)? = null
        /** Corners of a card, in dp. */
        const val ROUND = 28
        private val EASE = PathInterpolator(0.2f, 0.8f, 0.2f, 1f)
    }
}
