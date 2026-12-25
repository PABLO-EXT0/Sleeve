package space.vortexmc.sleeve

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.graphics.Outline
import android.graphics.RectF
import android.provider.MediaStore
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.View
import android.view.ViewOutlineProvider
import android.view.animation.DecelerateInterpolator
import android.view.animation.OvershootInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.Space
import android.widget.TextView
import androidx.core.view.ViewCompat
import kotlin.math.abs

/** An album in the tray, kept by its folder. One that is [fresh] doesn't exist until its first photo arrives. */
data class Slot(val volume: String, val path: String, val fresh: Boolean = false) {
    val name get() = path.trimEnd('/').substringAfterLast('/')
    val album get() = Library.albums.firstOrNull { it.volume == volume && it.path.equals(path, true) }
    fun holds(m: Media) = m.volume == volume && m.path.equals(path, true)
    override fun toString() = (if (fresh) "+" else "") + "$volume:$path"

    companion object {
        const val MOST = 4

        fun of(s: String): Slot? {
            val (volume, path) = s.removePrefix("+").split(':', limit = 2).takeIf { it.size == 2 } ?: return null
            return Slot(volume, path, s.startsWith("+"))
        }

        /** The chosen albums that are there, or are still to be made. */
        fun live(): List<Slot> {
            val all = Prefs.tray
            if (!Library.loaded) return all
            val now = all.map { if (it.fresh && it.album != null) it.copy(fresh = false) else it }
            if (now != all) Prefs.tray = now
            return now.filter { it.fresh || it.album != null }
        }

        fun renamed(from: String, to: String) { Prefs.tray = Prefs.tray.map { if (it.path == from) it.copy(path = to) else it } }
    }
}

/** A photo with round corners. */
@SuppressLint("ViewConstructor", "AppCompatCustomView")
class Cover(s: Screen, radius: Int) : ImageView(s), Thumbs.Target {
    override var wanted: Thumbs.Key? = null
    init {
        scaleType = ScaleType.CENTER_CROP
        clipToOutline = true
        outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(v: View, o: Outline) = o.setRoundRect(0, 0, v.width, v.height, dp(radius).toFloat())
        }
    }
    override fun show(b: Bitmap, instant: Boolean) = setImageBitmap(b)
    fun load(a: Album?, px: Int) {
        val m = a?.run { val own = Prefs.cover(id); items.firstOrNull { it.id == own } ?: items[0] }
        if (m != null) return Thumbs.load(context, m, px, this)
        wanted = null; setImageDrawable(null)
    }
}

/** The albums a photo can be dropped on in the viewer, as a hand of cards at the bottom of the screen. */
@SuppressLint("ViewConstructor")
class Tray(private val v: ViewerActivity) : LinearLayout(v) {
    private class Seat(val slot: Slot, val card: View, val cover: Cover)

    private val seats = ArrayList<Seat>()
    private val hand = LinearLayout(v).apply { clipChildren = false; gravity = Gravity.CENTER_HORIZONTAL }
    private val lid = v.row(
        v.text("Move to", 34f, font = Fonts.gothic).apply { ViewCompat.setAccessibilityHeading(this, true) },
        Space(v), v.iconButton(R.drawable.ic_edit, "Change albums") { change() }.apply { background = v.ripple(v.colors.raised) },
    ).apply { getChildAt(1).layoutParams = LayoutParams(0, 1, 1f); getChildAt(2).layoutParams = LayoutParams(dp(44), dp(44)) }
    private var tall = dp(148)
    private var room = 0
    private var shown: Any? = null

    var up = false; private set
    /** The album under the finger, or -1. */
    var aimed = -1; private set
    val empty get() = seats.isEmpty()
    /** Where the cards begin on the screen. */
    val edge get() = (top + hand.top).toFloat()
    val high get() = dp(54) + tall + paddingBottom

    init {
        orientation = VERTICAL; clipChildren = false; clipToPadding = false
        setOnClickListener { v.filing.back() }; importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        visibility = INVISIBLE
        addView(lid, LayoutParams(-1, dp(48)).apply { bottomMargin = dp(6) })
        addView(hand, LayoutParams(-1, tall))
    }

    fun arrange(w: Int, h: Int, l: Int, r: Int, b: Int) {
        val side = maxOf(dp(14), (w - l - r - dp(560)) / 2)
        setPadding(l + side, 0, r + side, b + dp(14))
        val t = if (h < dp(480)) dp(104) else dp(148)
        if (room == w - l - r - 2 * side && t == tall) return
        tall = t; room = w - l - r - 2 * side
        hand.layoutParams.height = tall
        shown = null
        if (up) fill()
    }

    fun change() = v.pickTray { if (up) { fill(); v.filing.refresh() } }

    /** Makes the cards, unless they are still right. */
    fun fill() {
        val slots = Slot.live()
        val now = slots.map { it to it.album?.run { Prefs.cover(id) to items[0].id } }
        if (now != shown) {
            shown = now
            seats.clear(); hand.removeAllViews()
            if (slots.isEmpty()) hand.addView(invitation(), LayoutParams(-1, minOf(tall, dp(116)), 0f).apply { gravity = Gravity.BOTTOM })
            val wide = minOf(dp(132), (room - dp(8) * (slots.size - 1)) / maxOf(slots.size, 1))
            slots.forEachIndexed { i, slot -> hand.addView(card(i, slot, wide), LayoutParams(wide, tall).apply { if (i > 0) marginStart = dp(8) }) }
            (lid.getChildAt(0) as TextView).text = if (slots.isEmpty()) "" else "Move to"
            lid.getChildAt(2).visibility = if (slots.isEmpty()) GONE else VISIBLE
        }
        val m = v.now()
        for (s in seats) {
            val here = m != null && s.slot.holds(m)
            s.card.alpha = if (here) 0.4f else 1f
            s.card.contentDescription = s.slot.name + if (here) ", already here" else ""
        }
    }

    private fun card(i: Int, slot: Slot, wide: Int): View {
        val (back, ink) = Deck.cards[i]
        val cover = Cover(v, 14).apply { setBackgroundColor(ink and 0xFFFFFF or 0x24000000) }
        val album = slot.album
        cover.load(album, minOf(wide, dp(132)))
        val frame = FrameLayout(v).apply {
            addView(cover, FrameLayout.LayoutParams(-1, -1))
            if (album == null) addView(ImageView(v).apply { setImageResource(R.drawable.ic_plus); setColorFilter(ink) }, FrameLayout.LayoutParams(dp(24), dp(24), Gravity.CENTER))
        }
        return LinearLayout(v).apply {
            orientation = VERTICAL
            background = v.ripple(back, 20)
            addView(v.text(slot.name, 22f, ink, Fonts.gothic).apply {
                gravity = Gravity.CENTER; maxLines = 1; ellipsize = TextUtils.TruncateAt.END; setPadding(dp(6), dp(2), dp(6), 0)
                setAutoSizeTextTypeUniformWithConfiguration(15, 22, 1, TypedValue.COMPLEX_UNIT_SP)
            }, LayoutParams(-1, dp(36)))
            addView(frame, LayoutParams(-1, 0, 1f).apply { setMargins(dp(6), 0, dp(6), dp(6)) })
            isFocusable = true
            setOnClickListener { v.filing.choose(i) }
            setOnLongClickListener { change(); true }
            seats += Seat(slot, this, cover)
        }
    }

    private fun invitation() = LinearLayout(v).apply {
        val (back, ink) = Deck.cards[4]
        gravity = Gravity.CENTER_VERTICAL
        background = v.ripple(back, 26)
        setPaddingRelative(dp(20), 0, dp(20), 0)
        addView(ImageView(v).apply { setImageResource(R.drawable.ic_albums); setColorFilter(ink) }, LayoutParams(dp(30), dp(30)).apply { marginEnd = dp(18) })
        addView(LinearLayout(v).apply {
            orientation = VERTICAL
            addView(v.text("Pick albums", 32f, ink, Fonts.gothic))
            addView(v.text("Choose up to four. Then swipe a photo up and drop it on one.", 14f, ink).apply { setPadding(0, dp(4), 0, 0); setLineSpacing(0f, 1.15f) })
        }, LayoutParams(0, -2, 1f))
        isFocusable = true
        setOnClickListener { change() }
    }

    fun slot(i: Int) = seats[i].slot

    fun rise() {
        if (up) return
        up = true; aimed = -1
        fill()
        visibility = VISIBLE
        lid.animate().cancel(); lid.alpha = 0f; lid.animate().alpha(1f).setDuration(200).setStartDelay(60)
        for (i in 0 until hand.childCount) hand.getChildAt(i).run {
            animate().cancel()
            scaleX = 1f; scaleY = 1f; translationY = (high + dp(20)).toFloat()
            animate().translationY(0f).setDuration(340).setStartDelay(35L * i).setInterpolator(OvershootInterpolator(0.9f))
        }
        performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
    }

    fun sink(after: Long = 0) {
        if (!up) return
        up = false; aimed = -1
        lid.animate().alpha(0f).setDuration(120).setStartDelay(after)
        for (i in 0 until hand.childCount) hand.getChildAt(i).animate().translationY((high + dp(20)).toFloat()).scaleX(1f).scaleY(1f)
            .setDuration(200).setStartDelay(after + 20L * i).setInterpolator(DecelerateInterpolator())
        postDelayed({ if (!up) visibility = INVISIBLE }, after + 300)
    }

    /** Everything from the title down, whatever is drawn there. */
    fun covers(y: Float) = up && y >= top

    /** Which album is at a point of the screen. A thumb gets a bit more than the card. */
    fun at(x: Float, y: Float): Int {
        if (y < edge - dp(8) || seats.isEmpty()) return -1
        val i = seats.indices.minBy { abs(middle(it) - x) }
        return if (abs(middle(i) - x) <= seats[i].card.width / 2 + dp(12)) i else -1
    }
    private fun middle(i: Int) = left + hand.left + seats[i].card.run { this.left + width / 2f }

    fun aim(i: Int) {
        if (i == aimed) return
        aimed = i
        seats.forEachIndexed { k, s ->
            val on = k == i
            s.card.animate().scaleX(if (on) 1.1f else 1f).scaleY(if (on) 1.1f else 1f).translationY(if (on) -dp(10).toFloat() else 0f).setDuration(140).setStartDelay(0).setInterpolator(DecelerateInterpolator())
        }
        if (i >= 0) performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
    }

    /** Where the picture on card [i] is, in the screen. */
    fun spot(i: Int): RectF {
        val c = seats[i].cover; val at = IntArray(2)
        val card = seats[i].card
        at[0] = left + hand.left + card.left; at[1] = top + hand.top + card.top
        val frame = c.parent as View
        return RectF(0f, 0f, c.width.toFloat(), c.height.toFloat()).apply { offset(at[0] + frame.left.toFloat(), at[1] + frame.top.toFloat() - dp(10)) }
    }

    /** The photo has landed on card [i] and is its picture now. */
    fun take(i: Int, m: Media) {
        val s = seats[i]
        (s.cover.parent as FrameLayout).run { if (childCount > 1) removeViewAt(1) }
        Thumbs.load(context, m, dp(132).coerceAtMost(s.card.width), s.cover)
        s.card.animate().scaleX(1.18f).scaleY(1.18f).setDuration(90).setStartDelay(0).withEndAction { s.card.animate().scaleX(1f).scaleY(1f).translationY(0f).setDuration(180).setStartDelay(0) }
        shown = null
    }
}

/** Chooses the albums for the tray. Every tap counts at once, and [done] runs when the sheet closes. */
fun Screen.pickTray(done: () -> Unit = {}) {
    val picked = ArrayList(Slot.live())
    val sheet = Sheet(this)
    val rows = ArrayList<Pair<Slot, View>>()
    val count = text("", 14f, colors.softInk)
    fun show() {
        count.text = "${picked.size} of ${Slot.MOST} picked"
        for ((slot, r) in rows) {
            val n = picked.indexOf(slot)
            r.isSelected = n >= 0
            r.alpha = if (n < 0 && picked.size == Slot.MOST) 0.4f else 1f
            (r.findViewWithTag<TextView>("number")).run {
                text = if (n < 0) "" else "${n + 1}"
                background = if (n < 0) shape(colors.ink and 0xFFFFFF or 0x1F000000, 14) else shape(colors.picked, 14)
            }
        }
    }
    fun flip(slot: Slot) {
        if (!picked.remove(slot)) { if (picked.size == Slot.MOST) return; picked += slot }
        Prefs.tray = picked
        show()
    }
    sheet.list.addView(row(LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        addView(text("Pick albums", 34f, colors.ink, Fonts.gothic).apply { ViewCompat.setAccessibilityHeading(this, true) })
        addView(count.apply { setPadding(0, dp(4), 0, 0); accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE })
    }, button("Done") { sheet.dialog.dismiss() }.apply { setPadding(dp(24), 0, dp(24), 0) }).apply {
        getChildAt(0).layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
        getChildAt(1).layoutParams = LinearLayout.LayoutParams(-2, dp(48))
        setPadding(dp(24), 0, dp(18), dp(10))
    })
    fun add(slot: Slot, at: Int = -1) {
        val album = slot.album
        val cover = Cover(this, 12).apply { background = shape(colors.ink and 0xFFFFFF or 0x1F000000, 12); load(album, dp(48)) }
        val r = row(cover, LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(text(slot.name, 16f, colors.ink).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.END })
            addView(text(if (album == null) "Made when its first photo arrives" else Actions.count(album.items.size), 13f, colors.softInk).apply { setPadding(0, dp(4), 0, 0) })
        }, text("", 14f, colors.onPicked, Fonts.bold).apply { tag = "number"; gravity = Gravity.CENTER }).apply {
            getChildAt(0).layoutParams = LinearLayout.LayoutParams(dp(48), dp(48)).apply { marginEnd = dp(16) }
            getChildAt(1).layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
            getChildAt(2).layoutParams = LinearLayout.LayoutParams(dp(28), dp(28)).apply { marginStart = dp(12) }
            setPadding(dp(24), dp(6), dp(24), dp(6)); background = ripple(null, 0); isFocusable = true
            contentDescription = slot.name
            setOnClickListener { flip(slot) }
        }
        rows += slot to r
        sheet.list.addView(r, at)
    }
    sheet.list.addView(row(
        ImageView(this).apply { setImageResource(R.drawable.ic_plus); setColorFilter(colors.ink); scaleType = ImageView.ScaleType.CENTER; background = shape(colors.ink and 0xFFFFFF or 0x1F000000, 12) },
        text("New album", 16f, colors.ink),
    ).apply {
        getChildAt(0).layoutParams = LinearLayout.LayoutParams(dp(48), dp(48)).apply { marginEnd = dp(16) }
        setPadding(dp(24), dp(6), dp(24), dp(6)); background = ripple(null, 0); isFocusable = true; contentDescription = "New album"
        val first = sheet.list.childCount + 1
        setOnClickListener {
            if (picked.size == Slot.MOST) count.text = "That's four. Tap one to take it out first."
            else askName("New album", "", "Add") { name ->
                val slot = Slot(MediaStore.VOLUME_EXTERNAL_PRIMARY, "Pictures/$name/", true)
                // It may exist already, perhaps written another way.
                val same = rows.firstOrNull { it.first.volume == slot.volume && it.first.path.equals(slot.path, true) }?.first ?: slot.also { add(it, first) }
                if (same !in picked) flip(same)
            }
        }
    })
    val hidden = Prefs.ids("hidden"); val pinned = Prefs.ids("pinned")
    val others = Library.albums.filter { Actions.allowed(it.path) && it.id !in hidden }
        .sortedWith(compareBy<Album> { it.id !in pinned }.thenByDescending { it.items[0].taken }).map { Slot(it.volume, it.path) }
    for (slot in picked + others.filter { o -> picked.none { it.volume == o.volume && it.path.equals(o.path, true) } }) add(slot)
    show()
    sheet.dialog.setOnDismissListener { done() }
    sheet.show()
}
