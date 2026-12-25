package space.vortexmc.sleeve

import android.annotation.SuppressLint
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.text.LineBreaker
import android.text.format.DateFormat
import android.text.format.DateUtils
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.widget.Button
import android.widget.ImageView
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/** Photos on a stack of cards, one card for every day. Pinch to resize, hold and drag to select. */
@SuppressLint("ViewConstructor")
class MediaGrid(s: Screen) : Stack(s) {
    /** Gets the photo and where it is in this view, so it can open from there. */
    var onOpen: (Media) -> Unit = {}
    var onPicked: () -> Unit = {}
    var emptyText = ""; set(v) { field = v; note.text = v }
    override val note = s.text("", 30f, s.colors.soft, Fonts.gothic).apply {
        gravity = Gravity.CENTER; setPadding(dp(40), 0, dp(40), 0); setLineSpacing(0f, 1.1f); visibility = GONE
        breakStrategy = LineBreaker.BREAK_STRATEGY_BALANCED
    }
    var columns = Prefs.columns; private set
    var rows = Rows(emptyList(), emptyList()); private set
    val picked = LinkedHashSet<Long>()
    var picking = false; private set
    /** Keeps selection mode on with nothing selected, while photos are being chosen for a new album. */
    private var sticky = false
    /** For picking just one photo: a long press is the same as a tap. */
    var choosing = false

    private var sections: (Int) -> Sections = { Sections.DAY }
    private val pics = Pics(this)
    private val pad = 12 * d
    private val space = 5 * d
    private val title = 76 * d * scale
    private var span = columns
    private var cell = 1f
    private var days = true

    // Layout. A card's first photo is twice as big when the day has at least four.

    /** [columns] is what a phone held upright shows. Wider screens get more, so photos keep their size. */
    private fun fit() {
        if (width == 0) return
        val short = resources.configuration.smallestScreenWidthDp.coerceIn(320, 480) * d
        span = maxOf(columns, (columns * width / short).toInt())
        cell = (cardWidth - 2 * pad - space * (span - 1)) / span
        days = sections(columns) == Sections.DAY
        arrange(rows.cards.size)
    }

    override fun resized(wider: Boolean) {
        if (wider) fit()
        sought?.let { sought = null; post { scrollTo(it) } }
    }
    override fun keyOf(i: Int) = rows.cards[i].key

    private fun big(i: Int) = days && rows.cards[i].count >= 4
    private fun top(i: Int) = if (rows.cards[i].name == null) pad else title
    private fun lines(i: Int) = row(i, rows.cards[i].count - 1) + 1
    override fun heightOf(i: Int) = (top(i) + maxOf(lines(i), if (big(i)) 2 else 1) * (cell + space) - space + pad).toInt()

    private fun row(i: Int, k: Int): Int {
        if (!big(i)) return k / span
        val beside = 2 * (span - 2)
        return if (k == 0) 0 else if (k <= beside) (k - 1) / (span - 2) else 2 + (k - 1 - beside) / span
    }

    /** Which photo of card [i] is in this row and column, even if the card ends before it. */
    private fun index(i: Int, row: Int, col: Int): Int = when {
        !big(i) -> row * span + col
        row < 2 -> if (col < 2) 0 else 1 + row * (span - 2) + col - 2
        else -> 1 + 2 * (span - 2) + (row - 2) * span + col
    }

    private val box = RectF()
    private fun cell(i: Int, k: Int, to: RectF) {
        val large = k == 0 && big(i)
        val r = row(i, k)
        val col = if (large) 0 else if (r < 2 && big(i)) 2 + (k - 1) % (span - 2) else k - index(i, r, 0)
        val size = if (large) cell * 2 + space else cell
        val x = pad + col * (cell + space)
        val y = top(i) + r * (cell + space)
        to.set(x, y, x + size, y + size)
        if (rtl) to.offsetTo(cardWidth - x - size, y)
    }

    /** The photo nearest to a point on card [i]. */
    private fun near(i: Int, x: Float, y: Float): Int {
        val across = if (rtl) cardWidth - x else x
        val r = ((y - top(i) + space / 2) / (cell + space)).toInt().coerceAtLeast(0)
        val col = ((across - pad + space / 2) / (cell + space)).toInt().coerceIn(0, span - 1)
        return index(i, r, col).coerceIn(0, rows.cards[i].count - 1)
    }

    // What is shown

    fun show(items: List<Media>, sections: (Int) -> Sections) {
        this.sections = sections
        val next = Rows.of(items, sections(columns), copyKey = Library::copyKey, dates = dates)
        note.visibility = if (items.isEmpty() && Library.loaded) VISIBLE else GONE
        if (next.sameAs(rows)) return invalidate() // Notes may have changed.
        val old = rows
        val hold = if (scroll > 0) anchor() else null
        remember()
        // Cards keep their colour when a new day appears above them.
        if (old.cards.isNotEmpty() && next.cards.isNotEmpty()) {
            val at = next.cards.take(60).indexOfFirst { it.key == old.cards[0].key }
            if (at >= 0) shift = Math.floorMod(shift - at, Deck.LAP)
            else old.cards.take(60).indexOfFirst { it.key == next.cards[0].key }.let { if (it > 0) shift = (shift + it) % Deck.LAP }
        }
        rows = next
        if (picked.isNotEmpty()) {
            val now = items.mapTo(HashSet()) { it.id }
            if (picked.retainAll(now)) onPicked()
        }
        full.clear()
        fit()
        if (hold != null) {
            // If the photo that marked the place is gone, the next one that is still there takes over.
            val at = items.withIndex().associate { it.value.id to it.index }
            val keep = (hold.first until old.items.size).firstNotNullOfOrNull { at[old.items[it].id] }
            if (keep != null) to((level(keep) - hold.second).toInt())
        }
        if (old.items.isNotEmpty()) startGlide()
        sought?.let { sought = null; scrollTo(it) }
        changed()
    }

    override fun remember() { super.remember(); pics.each { it.fromX = it.x; it.fromY = it.y; it.fromSize = it.size } }
    override fun startGlide() { super.startGlide(); pics.each { it.fromY += scroll } }

    /** How far down photo [i] is from the start of the list, header included. */
    private fun level(i: Int): Float { val c = rows.cardOf(i); cell(c, i - rows.cards[c].start, box); return head + tops[c] + box.top }

    /** A photo in view and how far below the top it would be if cards never stopped. */
    private fun anchor(): Pair<Int, Float>? {
        if (rows.items.isEmpty() || last < first) return null
        val i = hitAt(width / 2f, pin + title + cell / 2).takeIf { it in rows.items.indices } ?: rows.cards[last].start
        return i to level(i) - scroll
    }

    private var sought: Long? = null

    /** Brings a photo into view if it isn't there already. */
    fun scrollTo(id: Long) {
        val i = rows.items.indexOfFirst { it.id == id }
        if (i < 0 || height == 0) { sought = id; return }
        if (bounds(i, box) && box.top >= pin && box.bottom <= height - foot && hitAt(box.centerX(), box.centerY()) == i) return
        val c = rows.cardOf(i)
        val card = head + tops[c] - pin
        val room = height - foot - pin
        to(if (heights[c] <= room) card else (level(i) - pin - (room - cell) / 2).toInt().coerceIn(card, card + heights[c] - room))
    }

    private fun resize(to: Int, x: Float, y: Float) {
        val i = cardAt(x, y).let { if (it < 0) -1 else rows.cards[it].start + near(it, spotX, spotY) }
        val was = if (i >= 0 && bounds(i, box)) box.top else 0f
        remember()
        columns = to
        Prefs.columns = to
        recut()
        if (i >= 0 && scroll > 0) to((level(i) - was).toInt())
        startGlide()
        performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
        changed()
    }

    private fun recut() {
        rows = Rows.of(rows.items, sections(columns), copyKey = Library::copyKey, dates = dates)
        full.clear()
        fit()
    }

    /** Another grid may have changed the photo size since this one was last seen. */
    fun matchColumns() {
        if (columns == Prefs.columns) return
        columns = Prefs.columns
        recut(); invalidate()
    }

    override fun pinched(factor: Float, x: Float, y: Float): Float {
        val at = STEPS.indexOf(columns)
        if (factor > 1.28f && at > 0) { resize(STEPS[at - 1], x, y); return factor * 0.72f }
        if (factor < 0.78f && at < STEPS.size - 1) { resize(STEPS[at + 1], x, y); return factor * 1.3f }
        return factor
    }

    /** The photos a fresh start shows first, at the sizes it needs them. */
    fun opening(): List<Thumbs.Key> {
        val out = ArrayList<Thumbs.Key>()
        if (height == 0) return out
        for ((i, m) in rows.items.withIndex()) {
            if (i > 40 || level(i) > height) break
            out += Thumbs.Key(m.id, m.modified, box.width().toInt())
        }
        return out
    }

    /** Where a photo is in the window. Scrolls to it if needed. */
    fun spot(id: Long): ViewerActivity.Spot? {
        scrollTo(id)
        val i = rows.items.indexOfFirst { it.id == id }
        if (i < 0 || !bounds(i, box)) return null
        val at = IntArray(2).also(::getLocationInWindow)
        val w = box.width()
        return ViewerActivity.Spot(RectF(box).apply { offset(at[0].toFloat(), at[1].toFloat()) }, if (w > cell * 1.4f) 22 * d else minOf(16 * d, w / 5.5f))
    }

    // Selecting

    fun pick(ids: Collection<Long>, on: Boolean) {
        if (on) picked += ids else picked -= ids.toSet()
        picking = sticky || picked.isNotEmpty()
        marked()
    }

    fun startPicking() { sticky = true; picking = true; marked() }
    fun stopPicking() { picked.clear(); picking = false; sticky = false; marked() }
    fun pickAll() = pick(rows.items.map { it.id }, true)
    fun pickedItems() = rows.items.filter { it.id in picked }

    private fun marked() { full.clear(); onPicked(); changed() }

    private val full = HashMap<Int, Boolean>()
    /** True when all photos on card [i] are selected. */
    private fun whole(i: Int) = full.getOrPut(i) { rows.cards[i].let { c -> (c.start until c.start + c.count).all { rows.items[it].id in picked } } }

    private fun flip(i: Int) = rows.cards[i].let { c -> pick(rows.items.subList(c.start, c.start + c.count).map { it.id }, !whole(i)) }

    private var dragFrom = 0
    private var before: Set<Long> = emptySet()

    override fun hold(id: Int): Boolean {
        if (choosing) { tap(id); return false }
        val card = id - rows.items.size
        if (card >= 0) { flip(card); return false }
        before = HashSet(picked)
        dragFrom = id
        pick(listOf(rows.items[id].id), true)
        return true
    }

    override fun dragged(x: Float, y: Float) {
        val i = cardAt(x.coerceIn(side + 1, width - side - 1), y.coerceIn(pin + 1f, height - 1f))
        if (i < 0) return
        val to = rows.cards[i].start + near(i, spotX, spotY)
        val next = HashSet(before)
        for (k in minOf(dragFrom, to)..minOf(maxOf(dragFrom, to), rows.items.size - 1)) next += rows.items[k].id
        if (next == picked) return
        picked.clear(); picked += next
        marked()
    }

    // Pressing. A photo's number is its place in the list. Headings come after all the photos.

    override fun hit(card: Int, x: Float, y: Float): Int {
        val c = rows.cards[card]
        if (y < top(card)) return if (c.name == null) -1 else rows.items.size + card
        val k = near(card, x, y)
        cell(card, k, box)
        return if (box.contains(x, y)) c.start + k else -1
    }

    override fun visit(card: Int, see: (Int) -> Unit) {
        val c = rows.cards[card]
        if (c.name != null) see(rows.items.size + card)
        for (i in maxOf(c.start, seenFrom)..minOf(c.start + c.count - 1, seenTo)) see(i)
    }

    override fun cardOf(id: Int) = if (id >= rows.items.size) id - rows.items.size else rows.cardOf(id)
    override fun local(id: Int, out: RectF) {
        val i = cardOf(id)
        if (id >= rows.items.size) out.set(0f, 0f, cardWidth, title) else cell(i, id - rows.cards[i].start, out)
    }

    override fun tap(id: Int): Boolean {
        if (id >= rows.items.size) { if (picking) flip(id - rows.items.size); return picking }
        val m = rows.items[id]
        if (picking) pick(listOf(m.id), m.id !in picked)
        else onOpen(m)
        return true
    }

    override fun describe(id: Int, node: AccessibilityNodeInfoCompat) {
        node.addAction(AccessibilityNodeInfoCompat.ACTION_CLICK); node.isClickable = true
        if (id >= rows.items.size) {
            val c = rows.cards[id - rows.items.size]
            node.isHeading = true
            node.contentDescription = "${c.name}, ${c.detail}" + if (picking) (if (whole(id - rows.items.size)) ", clear" else ", select all") else ""
            return
        }
        val m = rows.items[id]
        node.className = if (picking) Button::class.java.name else ImageView::class.java.name
        node.isSelected = m.id in picked
        node.addAction(AccessibilityNodeInfoCompat.ACTION_LONG_CLICK); node.isLongClickable = true
        val date = DateUtils.formatDateTime(context, m.taken, DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_TIME or DateUtils.FORMAT_SHOW_YEAR)
        node.contentDescription = (if (m.video) "Video, ${clock(m.duration)}, " else "Photo, ") + date + (if (m.favorite) ", favorite" else "") + (if (m.light) ", light protection" else "") + (if (Later.due(m) != null) ", will be deleted later" else "") + if (Notes.has(m)) ", has a note" else ""
    }

    private val months = DateTimeFormatter.ofPattern(DateFormat.getBestDateTimePattern(Locale.getDefault(), "MMMMyyyy"))
    override fun where(): String? {
        if (sections(columns).let { it != Sections.DAY && it != Sections.MONTH }) return null
        val card = cardAt(width / 2f, pin + 1f).takeIf { it >= 0 } ?: first
        return months.format(Instant.ofEpochMilli(rows.items[rows.cards[card].start].taken).atZone(ZoneId.systemDefault()))
    }

    // Drawing

    private var seenFrom = 0
    private var seenTo = -1
    private var ahead = 0
    private var now = 0L

    override fun beforeDraw() {
        now = System.nanoTime()
        pics.begin()
        // The next few rows are asked for early. They come before what is visible, because the newest request is served first.
        val way = if (scroll >= ahead) 1 else -1
        ahead = scroll
        if (seenTo >= seenFrom) for (k in 1..span * 2) rows.items.getOrNull(if (way > 0) seenTo + k else seenFrom - k)?.let { pics.get(it, cell.toInt()).size = 0f }
        seenFrom = Int.MAX_VALUE; seenTo = -1
    }

    override fun afterDraw() = pics.end()

    override fun drawCard(c: Canvas, i: Int, lo: Float, hi: Float, ink: Int) {
        val card = rows.cards[i]
        val empty = ink and 0xFFFFFF or 0x24000000
        if (lo < title && card.name != null) heading(c, i, card, ink)
        val a = ((lo - top(i)) / (cell + space)).toInt().coerceAtLeast(0)
        val b = ((hi - top(i)) / (cell + space)).toInt()
        if (hi < top(i)) return
        val start = if (a < 2) 0 else index(i, a, 0)
        val end = minOf(card.count - 1, index(i, b, span - 1))
        val slide = flat(i) + scroll
        for (k in start..end) {
            cell(i, k, box)
            photo(c, rows.items[card.start + k], card.start + k, slide, empty)
        }
        if (start <= end) { seenFrom = minOf(seenFrom, card.start + start); seenTo = maxOf(seenTo, card.start + end) }
    }

    private fun heading(c: Canvas, i: Int, card: Card, ink: Int) {
        small.color = ink; small.textSize = 15 * d * scale
        val label = if (picking) (if (whole(i)) "Clear" else "Select") else card.detail
        val w = small.measureText(label)
        val mid = title / 2 + d
        val end = 20 * d
        val base = mid - (small.ascent() + small.descent()) / 2
        if (picking) {
            fill.color = ink and 0xFFFFFF or 0x24000000
            val l = if (rtl) 12 * d else cardWidth - 12 * d - w - 28 * d
            c.drawRoundRect(l, mid - 18 * d * scale, l + w + 28 * d, mid + 18 * d * scale, 18 * d * scale, 18 * d * scale, fill)
            c.drawText(label, l + 14 * d, base, small)
        } else c.drawText(label, if (rtl) end else cardWidth - end - w, base, small)
        large.color = ink
        val name = card.name!!
        fitted(large, name, 50 * d * scale, cardWidth - 3 * end - w - if (picking) 20 * d else 0f)
        c.drawText(name, if (rtl) cardWidth - end - large.measureText(name) else end, mid - (large.ascent() + large.descent()) / 2, large)
    }

    /** Draws photo [i] into [box]. [slide] is how far down its card is. */
    private fun photo(c: Canvas, m: Media, i: Int, slide: Float, empty: Int) {
        val size = box.width()
        val p = pics.get(m, size.toInt())
        var x = box.left; var y = box.top; var w = size
        if (glide > 0 && p.fromSize > 0) {
            x += (p.fromX - x) * glide; y += (p.fromY - slide - y) * glide; w += (p.fromSize - w) * glide
        }
        p.x = x; p.y = y + slide - scroll; p.size = w
        val r = if (w > cell * 1.4f) 22 * d else minOf(16 * d, w / 5.5f)
        val on = p.pick(m.id in picked, now)
        c.save()
        c.translate(x, y)
        if (on > 0) {
            fill.color = s.colors.deep; fill.alpha = (on * 255).toInt()
            c.drawRoundRect(0f, 0f, w, w, r, r, fill)
        }
        val k = (1 - minOf(0.16f, 20 * d / w) * on) * if (pressed == i) 0.97f else 1f
        c.save()
        c.scale(k, k, w / 2, w / 2)
        p.draw(c, w, w, r, empty)
        val tiny = w < 64 * d
        if (m.video && !tiny) {
            small.color = -1; small.textSize = 12 * d
            val t = small.measureText(p.length)
            c.drawRoundRect(w - t - 19 * d, w - 26 * d, w - 6 * d, w - 6 * d, 10 * d, 10 * d, shade)
            c.drawText(p.length, w - t - 12.5f * d, w - 11.7f * d, small)
        }
        if (m.favorite && !tiny) {
            c.save(); c.translate(6 * d, w - 23 * d); c.scale(d * 0.7f, d * 0.7f)
            c.drawPath(heart, heartEdge); c.drawPath(heart, heartFill); c.restore()
        }
        if (!tiny) Later.left(m)?.let { left ->
            small.color = -1; small.textSize = 12 * d
            val t = small.measureText(left)
            c.drawRoundRect(6 * d, 6 * d, t + 33 * d, 26 * d, 10 * d, 10 * d, shade)
            line.color = -1; line.strokeWidth = 1.6f * d
            c.drawCircle(17 * d, 16 * d, 5.4f * d, line)
            c.drawLine(17 * d, 16 * d, 17 * d, 12.8f * d, line); c.drawLine(17 * d, 16 * d, 19.2f * d, 17 * d, line)
            c.drawText(left, 26 * d, 20.3f * d, small)
        }
        if (m.light && !tiny) {
            small.color = -1; small.textSize = 12 * d
            val t = small.measureText("Light")
            c.drawRoundRect(w - t - 18 * d, 6 * d, w - 6 * d, 26 * d, 10 * d, 10 * d, shade)
            c.drawText("Light", w - t - 12 * d, 20.3f * d, small)
        }
        if (!tiny && Notes.has(m)) {
            c.save(); c.translate((if (m.favorite) 25 else 6) * d, w - 23 * d); c.scale(d * 0.7f, d * 0.7f)
            line.color = s.colors.deep; line.strokeWidth = 2f
            c.drawPath(sheet, heartEdge); c.drawPath(sheet, heartFill); c.drawPath(written, line); c.restore()
        }
        c.restore()
        if (picking || on > 0) {
            val dot = (if (tiny) 8 else 12) * d
            val mid = w - dot - (if (tiny) 3 else 7) * d
            val high = w - mid
            if (on > 0) {
                fill.color = s.colors.mark; fill.alpha = (on * 255).toInt()
                c.drawCircle(mid, high, dot, fill)
                val q = dot / 10
                line.color = s.colors.onMark; line.strokeWidth = 2.4f * q
                c.drawLine(mid - 4.2f * q, high + 0.4f * q, mid - 1.2f * q, high + 3.4f * q, line)
                c.drawLine(mid - 1.2f * q, high + 3.4f * q, mid + 4.5f * q, high - 3.2f * q, line)
            } else if (!tiny) {
                c.drawCircle(mid, high, dot, shade)
                line.color = -1; line.strokeWidth = 2 * d
                c.drawCircle(mid, high, dot - d, line)
            }
        }
        c.restore()
    }

    companion object {
        val STEPS = intArrayOf(2, 3, 4, 6)
        val dates by lazy {
            fun best(p: String) = DateFormat.getBestDateTimePattern(Locale.getDefault(), p)
            Dates(best("MMMMd"), best("MMMMdyyyy"), best("LLLL"), best("LLLLyyyy"))
        }
        private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
        private val shade = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x99000000.toInt() }
        private val small = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Fonts.bold }
        private val large = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Fonts.gothic }
        private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND }
        private val heart = Path().apply {
            moveTo(12f, 20f); cubicTo(3f, 14f, 3f, 6f, 8f, 5f); cubicTo(10f, 4.7f, 11.3f, 6f, 12f, 7.4f)
            cubicTo(12.7f, 6f, 14f, 4.7f, 16f, 5f); cubicTo(21f, 6f, 21f, 14f, 12f, 20f); close()
        }
        /** The mark for a note, a small page with a folded corner. */
        private val sheet = Path().apply { moveTo(6f, 4f); lineTo(18.5f, 4f); lineTo(18.5f, 15f); lineTo(13.5f, 20f); lineTo(6f, 20f); quadTo(4f, 20f, 4f, 18f); lineTo(4f, 6f); quadTo(4f, 4f, 6f, 4f); close() }
        private val written = Path().apply { moveTo(7.5f, 9f); lineTo(15f, 9f); moveTo(7.5f, 13.5f); lineTo(12f, 13.5f) }
        private val heartFill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = -1 }
        private val heartEdge = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x99000000.toInt(); style = Paint.Style.STROKE; strokeWidth = 3.5f }
    }
}
