package space.vortexmc.sleeve

import android.annotation.SuppressLint
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.util.TypedValue
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import androidx.core.graphics.ColorUtils
import androidx.core.view.ViewCompat

/** Changes the colours of the cards, one by one or as a set. */
class CardsActivity : PreviewScreen() {
    private lateinit var deck: MiniDeck
    private lateinit var chips: Shuffle
    private lateinit var restore: View
    private val tiles = ArrayList<View>()
    private val now get() = Deck.cards.map { it.first }
    private val refresh: () -> Unit = { deck.fill() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setUp()
        deck = MiniDeck(this)
        // Tall phones have more room for the preview, short ones for what is below it.
        val high = (resources.configuration.screenHeightDp * 0.31f).toInt().coerceIn(200, 300)
        deck.layoutParams = LinearLayout.LayoutParams(-1, if (wide) 0 else dp(high), if (wide) 1f else 0f)
        frame("Card colors", deck)
        chips = Shuffle(this, 4, dp(56), dp(8)) { from, to -> move(from, to) }
        body.addView(chips, LinearLayout.LayoutParams(-1, -2).apply { setMargins(dp(14), dp(18), dp(14), 0) })
        body.addView(hint("Hold a color to move it"))
        body.addView(text("Ready made", 34f, font = Fonts.gothic).apply { setPadding(dp(18), dp(10), dp(18), dp(8)); ViewCompat.setAccessibilityHeading(this, true) })
        for (pair in Deck.sets.chunked(2)) body.addView(LinearLayout(this).apply {
            setPadding(dp(10), 0, dp(10), 0)
            for ((name, colors) in pair) addView(tile(name, colors).also(tiles::add), LinearLayout.LayoutParams(0, -2, 1f).apply { setMargins(dp(4), dp(4), dp(4), dp(4)) })
        })
        restore = restore("Back to the original colors") { replace(Deck.original) }
        body.addView(restore, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })
        fill()
        Library.start()
        Library.listen(refresh)
        deck.fill()
    }

    override fun onDestroy() { Library.ignore(refresh); super.onDestroy() }

    private fun tile(name: String, set: List<Int>) = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(10), dp(12), dp(10), dp(12))
        addView(Fan(this@CardsActivity, set), LinearLayout.LayoutParams(-1, dp(50)))
        addView(text(name, 14f, font = Fonts.bold).apply { setPadding(0, dp(9), 0, 0) })
        contentDescription = name; isFocusable = true
        setOnClickListener { replace(set) }
    }

    /** Colours that someone put together by hand can be brought back. */
    private fun replace(set: List<Int>) {
        val old = now
        if (old == set) return
        change(set)
        if (Deck.sets.none { it.second == old }) notice("Your colors were replaced", "Undo") { change(old) }
    }

    private fun change(to: List<Int>) { chips.performHapticFeedback(HapticFeedbackConstants.CONFIRM); Deck.change(to); fill() }
    private fun set(i: Int, color: Int) = change(now.toMutableList().also { it[i] = color })
    private fun move(from: Int, to: Int) = change(now.toMutableList().apply { add(to, removeAt(from)) })

    private fun fill() {
        val colors = now
        chips.removeAllViews()
        for ((i, dress) in Deck.cards.withIndex()) chips.addView(text("${i + 1}", 1f, dress.second, Fonts.gothic).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_DIP, 28f)
            gravity = Gravity.CENTER; isFocusable = true; contentDescription = "Card ${i + 1}, ${hex(dress.first)}"
            background = ripple(dress.first, 18).also { edge(it.getDrawable(0) as GradientDrawable, dress.first) }
            setOnClickListener { options(i) }
        })
        val more = colors.size < Deck.MOST
        if (more) chips.addView(iconButton(R.drawable.ic_plus, "Add a color") {
            anyColor(Swatches.COLORS.drop(2).firstOrNull { it !in colors } ?: Color.RED) { change(now + it) }
        }.apply { background = ripple(this@CardsActivity.colors.raised, 18) })
        chips.fixed = if (more) 1 else 0
        tiles.forEachIndexed { i, t ->
            val on = Deck.sets[i].second == colors
            t.isSelected = on
            t.background = ripple(this.colors.raised, 22).also { if (on) (it.getDrawable(0) as GradientDrawable).setStroke(dp(3), this.colors.mark) }
        }
        restore.visibility = if (colors == Deck.original) View.GONE else View.VISIBLE
        deck.invalidate()
    }

    private fun options(i: Int) {
        val sheet = Sheet(this, "Card ${i + 1}")
        sheet.list.addView(Dots(this, now[i]) { set(i, it) })
        sheet.item("Any color", R.drawable.ic_color) { anyColor(now[i]) { set(i, it) } }
        if (i > 0) sheet.item("Move earlier", R.drawable.ic_earlier) { move(i, i - 1) }
        if (i < now.size - 1) sheet.item("Move later", R.drawable.ic_forward) { move(i, i + 1) }
        if (now.size > Deck.LEAST) sheet.item("Remove", R.drawable.ic_trash) { change(now.filterIndexed { k, _ -> k != i }) }
        sheet.show()
    }
}

/** Gives one album's card a colour of its own. */
fun Screen.cardColor(a: Album) {
    fun set(c: Int?) { Prefs.card(a.id, c); Library.changed() }
    val sheet = Sheet(this, "Card color")
    sheet.list.addView(Dots(this, Prefs.card(a.id)) { set(it) })
    sheet.item("Any color", R.drawable.ic_color) { anyColor(Prefs.card(a.id) ?: Deck.cards[0].first) { set(it) } }
    sheet.item("Automatic", R.drawable.ic_revert) { set(null) }
    sheet.show()
}

private fun hex(c: Int) = String.format("#%06X", c and 0xFFFFFF)

/** Colours that hardly differ from the ground get a thin line around them. */
private fun Screen.edge(d: GradientDrawable, color: Int) { if (ColorUtils.calculateContrast(color, colors.back) < 1.3) d.setStroke(dp(1), colors.soft) }

/** Colours to tap, for a cream sheet. The sheet stays open, so a few can be tried. */
@SuppressLint("ViewConstructor")
private class Dots(s: Screen, chosen: Int?, pick: (Int) -> Unit) : LinearLayout(s) {
    init {
        orientation = VERTICAL
        setPadding(dp(18), 0, dp(18), dp(8))
        val all = ArrayList<ImageView>()
        fun mark(c: Int?) = all.forEach { v ->
            v.isSelected = v.tag == c
            v.setImageResource(if (v.isSelected) R.drawable.ic_check else 0)
        }
        val colors = (Deck.original + Swatches.COLORS + listOfNotNull(chosen)).distinct()
        val across = (minOf(resources.displayMetrics.widthPixels, dp(560)) - dp(36)) / dp(54)
        for (line in colors.chunked(across)) addView(LinearLayout(s).apply {
            for (c in line) addView(ImageView(s).apply {
                tag = c; all += this
                scaleType = ImageView.ScaleType.CENTER
                imageTintList = ColorStateList.valueOf(Deck.dress(c).second)
                contentDescription = "Color ${hex(c)}"; isFocusable = true
                background = s.ripple(c, 18).also { if (ColorUtils.calculateContrast(c, s.colors.cream) < 1.3) (it.getDrawable(0) as GradientDrawable).setStroke(dp(1), s.colors.softInk) }
                setOnClickListener { mark(c); pick(c) }
            }, LayoutParams(0, dp(46), 1f).apply { setMargins(dp(3), dp(3), dp(3), dp(3)) })
            repeat(across - line.size) { addView(View(s), LayoutParams(0, 1, 1f).apply { setMargins(dp(3), 0, dp(3), 0) }) }
        })
        mark(chosen)
    }
}

/** A few cards side by side, each a little askew. */
@SuppressLint("ViewConstructor")
private class Fan(s: Screen, private val set: List<Int>) : View(s) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    override fun onDraw(c: Canvas) {
        val step = minOf(dp(28).toFloat(), width / (set.size + 0.6f)); val w = step * 1.35f
        val left = (width - step * (set.size - 1) - w) / 2
        set.forEachIndexed { i, color ->
            c.save()
            c.rotate(if (i % 2 == 0) -5f else 5f, left + i * step + w / 2, height / 2f)
            paint.color = color
            c.drawRoundRect(left + i * step, dp(3).toFloat(), left + i * step + w, height - dp(3).toFloat(), dp(9).toFloat(), dp(9).toFloat(), paint)
            c.restore()
        }
    }
}

/** The newest days as small cards, one for every colour. */
@SuppressLint("ViewConstructor")
private class MiniDeck(s: Screen) : View(s) {
    private var rows = Rows(emptyList(), emptyList())
    private val pics = Pics(this)
    private val d = s.density
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val name = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Fonts.gothic }
    private val small = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Fonts.bold; textSize = 11 * d }

    init { contentDescription = "Preview" }

    fun fill() {
        rows = Rows.of(Library.source("photos").take(1000), Sections.DAY, dates = MediaGrid.dates)
        invalidate()
    }

    override fun onDraw(c: Canvas) {
        val n = Deck.cards.size
        val gap = 9 * d
        val w = (width - 28 * d - gap) / 2
        val first = (n + 1) / 2
        pics.begin()
        for (i in 0 until n) {
            val inColumn = if (i < first) first else n - first
            val row = if (i < first) i else i - first
            val h = (height - 4 * d - gap * (inColumn - 1)) / inColumn
            c.save()
            c.translate(14 * d + (if (i < first) 0f else w + gap), 2 * d + row * (h + gap))
            c.rotate(if (i % 2 == 0) -1f else 1f, w / 2, h / 2)
            card(c, i, w, h)
            c.restore()
        }
        pics.end()
    }

    private fun card(c: Canvas, i: Int, w: Float, h: Float) {
        val (back, ink) = Deck.cards[i]
        paint.color = back
        c.drawRoundRect(0f, 0f, w, h, 18 * d, 18 * d, paint)
        if (rows.cards.isEmpty()) return
        val day = rows.cards[i % rows.cards.size]
        val end = 12 * d; val title = 34 * d
        small.color = ink; name.color = ink
        val used = small.measureText(day.detail)
        c.drawText(day.detail, w - end - used, title / 2 - (small.ascent() + small.descent()) / 2, small)
        val words = day.name!!
        name.textSize = 24 * d
        name.textSize *= minOf(1f, (w - 3 * end - used) / name.measureText(words))
        c.drawText(words, end, title / 2 - (name.ascent() + name.descent()) / 2, name)
        // Photos are as big as they can be with all of the day in sight. Longer days look like a real card, with a big one first if there is room.
        val pad = 8 * d; val space = 4 * d
        val room = h - title - pad
        fun cell(across: Int) = (w - 2 * pad - (across - 1) * space) / across
        fun lines(across: Int) = ((room + space) / (cell(across) + space)).toInt()
        val across = (1..ACROSS).firstOrNull { it * lines(it) >= day.count } ?: ACROSS
        val cell = cell(across)
        val lines = lines(across)
        val big = across == ACROSS && lines >= 2 && day.count >= 4
        val high = if (lines == 0) room else cell
        val empty = ink and 0xFFFFFF or 0x24000000
        var k = 0
        for (r in 0 until maxOf(1, lines)) for (col in 0 until across) {
            if (k >= day.count) return
            if (big && r < 2 && col < 2 && r + col > 0) continue
            val size = if (big && k == 0) cell * 2 + space else cell
            c.save()
            c.translate(pad + col * (cell + space), title + r * (cell + space))
            // One size for all, because the same photo may be on two cards.
            pics.get(rows.items[day.start + k++], (w / 2).toInt()).draw(c, size, if (size > cell) size else high, 7 * d, empty)
            c.restore()
        }
    }

    private companion object { const val ACROSS = 4 }
}
