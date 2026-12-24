package space.vortexmc.sleeve

import android.annotation.SuppressLint
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.text.TextPaint
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.ImageView
import android.widget.LinearLayout
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat
import java.util.Locale

/** Every folder on the phone as a big card with its name and newest photos. */
@SuppressLint("ViewConstructor")
class AlbumsView(s: Screen) : Stack(s) {
    private class Link(val key: String, val label: String, val icon: Int, val detail: String)

    /** Shortcuts to collections. They sit above the cards. */
    val links = LinearLayout(s).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(10), 0, dp(10), dp(12)) }
    var count = 0; private set
    private var albums: List<Album> = emptyList()
    /** What each card may show, starting with the cover that was chosen for it. */
    private var covers: List<List<Media>> = emptyList()
    /** The colours of albums that have their own. */
    private var dresses: List<Pair<Int, Int>?> = emptyList()
    private var pinned: Set<Long> = emptySet()
    private var showHidden = false
    private val pics = Pics(this)
    private val title = 78 * d * scale
    private val tall = 172 * d
    private val box = RectF()
    private val name = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Fonts.gothic }
    private val number = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Fonts.bold; textSize = 15 * d * scale }
    private val tack = s.getDrawable(R.drawable.ic_pin)!!.mutate()

    fun fill() {
        pinned = Prefs.ids("pinned")
        val hidden = Prefs.ids("hidden")
        val (gone, visible) = Library.albums.partition { it.id in hidden }
        if (gone.isEmpty()) showHidden = false
        fun n(key: String) = say(Library.source(key).size)
        links(listOfNotNull(
            Link("favorites", "Favorites", R.drawable.ic_heart, n("favorites")),
            Link("videos", "Videos", R.drawable.ic_video, n("videos")),
            Link("large", "Large files", R.drawable.ic_large, n("large")),
            Link("copies", "Duplicates", R.drawable.ic_copy, "Find"),
            Link("clean", "Clean up", R.drawable.ic_clean, "Swipe"),
            Link("trash", "Trash", R.drawable.ic_trash, say(Library.trash.size)),
            Link(Locked.KEY, "Locked", R.drawable.ic_lock, if (Locked.ready) "Private" else "Set up"),
            if (gone.isEmpty()) null else Link("hidden", if (showHidden) "Go back" else "Hidden", R.drawable.ic_hide, if (showHidden) "All albums" else say(gone.size)),
        ))
        val order: Comparator<Album> = when (Prefs.albumSort) {
            "name" -> compareBy(String.CASE_INSENSITIVE_ORDER) { it.name }
            "count" -> compareByDescending { it.items.size }
            "size" -> compareByDescending { it.bytes }
            else -> compareByDescending { it.items[0].taken }
        }
        remember()
        albums = (if (showHidden) gone else visible).sortedWith(compareBy<Album> { it.id !in pinned }.then(order))
        covers = albums.map { a ->
            val own = Prefs.cover(a.id).let { id -> if (id < 0) null else a.items.firstOrNull { it.id == id } }
            (listOfNotNull(own) + a.items.take(8)).distinctBy { it.id }
        }
        dresses = albums.map { a -> Prefs.card(a.id)?.let(Deck::dress) }
        count = albums.size
        if (width > 0) { arrange(count); startGlide() }
        changed()
    }

    private fun say(n: Int) = String.format(Locale.getDefault(), "%,d", n)

    private var linked: List<String> = emptyList()
    private fun links(all: List<Link>) {
        val now = all.map { it.label + it.detail }
        if (now == linked) return
        linked = now
        links.removeAllViews()
        // Big letters need wider buttons.
        for (line in all.chunked(if (resources.configuration.fontScale > 1.15f) 2 else 3)) links.addView(LinearLayout(s).apply {
            for (l in line) addView(link(l), LinearLayout.LayoutParams(0, dp(60), 1f).apply { setMargins(dp(3), dp(3), dp(3), dp(3)) })
        })
    }

    private fun link(l: Link) = LinearLayout(s).apply {
        gravity = Gravity.CENTER_VERTICAL
        background = s.ripple(s.colors.raised, 20)
        setPaddingRelative(dp(13), 0, dp(6), 0)
        isFocusable = true
        contentDescription = "${l.label}, ${l.detail}"
        addView(ImageView(s).apply { setImageResource(l.icon); imageTintList = ColorStateList.valueOf(s.colors.mark) }, LinearLayout.LayoutParams(dp(22), dp(22)))
        addView(LinearLayout(s).apply {
            orientation = LinearLayout.VERTICAL
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            addView(s.text(l.label, 14f, font = Fonts.bold).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.END })
            addView(s.text(l.detail, 12f, s.colors.soft).apply { maxLines = 1; setPadding(0, dp(3), 0, 0) })
        }, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = dp(9) })
        setOnClickListener {
            when (l.key) {
                "hidden" -> { showHidden = !showHidden; fill(); to(0) }
                "clean" -> Places.choose(s)
                Locked.KEY -> LockedActivity.open(s)
                else -> open(l.key)
            }
        }
    }

    fun sortMenu() {
        val sheet = Sheet(s, "Sort albums")
        listOf("recent" to "Newest photo", "name" to "Name", "count" to "Most photos", "size" to "Most storage").forEach { (key, label) ->
            sheet.item(label, on = Prefs.albumSort == key) { Prefs.albumSort = key; fill() }
        }
        sheet.show()
    }

    private fun open(key: String) = s.startActivity(Intent(s, GridActivity::class.java).putExtra("source", key))

    // Cards

    override fun heightOf(i: Int) = (title + tall).toInt()
    override fun keyOf(i: Int) = albums[i].id
    override fun dressOf(i: Int) = dresses[i] ?: super.dressOf(i)
    override fun resized(wider: Boolean) { if (wider) arrange(albums.size) }
    override fun hit(card: Int, x: Float, y: Float) = card
    override fun visit(card: Int, see: (Int) -> Unit) = see(card)
    override fun cardOf(id: Int) = id
    override fun local(id: Int, out: RectF) = out.set(0f, 0f, cardWidth, heights[id].toFloat())
    override fun tap(id: Int): Boolean { open("album:${albums[id].id}"); return true }
    override fun hold(id: Int): Boolean { s.albumMenu(albums[id]); return false }
    override fun describe(id: Int, node: AccessibilityNodeInfoCompat) {
        val a = albums[id]
        node.className = Button::class.java.name
        node.contentDescription = "${a.name}, ${Actions.count(a.items.size)}" + if (a.id in pinned) ", pinned" else ""
        node.isClickable = true; node.isLongClickable = true
        node.addAction(AccessibilityNodeInfoCompat.ACTION_CLICK); node.addAction(AccessibilityNodeInfoCompat.ACTION_LONG_CLICK)
    }

    override fun beforeDraw() = pics.begin()
    override fun afterDraw() = pics.end()

    override fun drawCard(c: Canvas, i: Int, lo: Float, hi: Float, ink: Int) {
        val a = albums[i]
        val w = cardWidth
        if (pressed == i) c.scale(0.985f, 0.985f, w / 2, heights[i] / 2f)
        val mid = title / 2 + d
        val end = 20 * d
        number.color = ink
        val label = if (Prefs.albumSort == "size") bytes(a.bytes) else say(a.items.size)
        var used = number.measureText(label)
        c.drawText(label, if (rtl) end else w - end - used, mid - (number.ascent() + number.descent()) / 2, number)
        if (a.id in pinned) {
            val size = 20 * d
            val x = if (rtl) end + used + 8 * d else w - end - used - 8 * d - size
            tack.setTint(ink); tack.setBounds(x.toInt(), (mid - size / 2).toInt(), (x + size).toInt(), (mid + size / 2).toInt()); tack.draw(c)
            used += size + 8 * d
        }
        name.color = ink
        val room = w - 3 * end - used
        fitted(name, a.name, 50 * d * scale, room)
        val text = if (name.measureText(a.name) <= room) a.name else TextUtils.ellipsize(a.name, name, room, TextUtils.TruncateAt.END).toString()
        c.drawText(text, if (rtl) w - end - name.measureText(text) else end, mid - (name.ascent() + name.descent()) / 2, name)
        if (hi < title) return
        // Two photos on a phone, more on a wide screen, and a single wide one when there is only one.
        val n = (w / (190 * d)).toInt().coerceAtLeast(2).coerceAtMost(covers[i].size)
        val gap = 8 * d; val pad = 14 * d
        val wide = (w - 2 * pad - gap * (n - 1)) / n
        val high = heights[i] - title - pad
        for (k in 0 until n) {
            val at = if (rtl) n - 1 - k else k
            c.save(); c.translate(pad + at * (wide + gap), title)
            pics.get(covers[i][k], maxOf(wide, high).toInt()).draw(c, wide, high, 18 * d, ink and 0xFFFFFF or 0x24000000)
            c.restore()
        }
    }
}
