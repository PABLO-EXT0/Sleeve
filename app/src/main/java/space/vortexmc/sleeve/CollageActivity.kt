package space.vortexmc.sleeve

import android.annotation.SuppressLint
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.os.Bundle
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.view.ViewConfiguration
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/** Several photos in one picture. */
class CollageActivity : MakeScreen() {
    private val items = ArrayList<Media>()
    private val photos = HashMap<Int, Bitmap>()
    private val sizes = HashMap<Int, Pair<Int, Int>>()
    var collage = Collage(Spot(0), emptyList()); private set
    private var first = collage
    private var tab = 0
    /** Which one was chosen. Lines that were moved since don't make it another one. */
    private var layout = 0
    var chosen = -1; private set
    var swapping = false; private set
    private lateinit var table: Table
    private lateinit var zoom: Slide

    override val changed get() = collage != first
    override val able get() = items.isNotEmpty() && sizes.size == items.size

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setUp()
        val ids = (savedInstanceState ?: intent.extras)?.getLongArray("ids") ?: return finish()
        val all = Library.all.associateBy { it.id }
        ids.forEach { id -> all[id]?.let(items::add) }
        if (items.size !in 2..Collages.MOST) return finish()
        first = Collage(Collages.layouts(items.size)[0], List(items.size) { Shown() })
        @Suppress("DEPRECATION")
        collage = (savedInstanceState?.getSerializable("collage") as? Collage)?.takeIf { it.shown.size == items.size } ?: first
        layout = savedInstanceState?.getInt("layout") ?: 0
        table = Table()
        frame("Collage", listOf(Page(R.drawable.ic_layout, "Layout"), Page(R.drawable.ic_shape, "Shape"), Page(R.drawable.ic_frame, "Border")), table)
        open(0)
        items.indices.forEach(::load)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putLongArray("ids", LongArray(items.size) { items[it].id }); outState.putSerializable("collage", collage); outState.putInt("layout", layout)
    }

    private fun load(i: Int) {
        val m = items[i]
        photos.remove(i); sizes.remove(i); ready()
        Previews.slow.execute {
            if (isDestroyed) return@execute
            var size = 1 to 1
            val b = try { Shrink.read(this, m.uri, still = true) { w, h -> size = w to h; min(1f, SEEN.toFloat() / max(w, h)) } } catch (e: Exception) { null } catch (e: OutOfMemoryError) { null }
            b?.setHasMipMap(true)
            runOnUiThread {
                // It may have been swapped or replaced in the meantime.
                val at = items.indexOf(m)
                if (isDestroyed || at < 0) return@runOnUiThread
                if (b == null) notice("${m.name} can't be opened. Tap its place and choose Replace.") else { photos[at] = b; sizes[at] = size }
                table.invalidate(); ready()
            }
        }
    }

    private fun set(c: Collage) { collage = c; table.invalidate() }

    // The choices

    override fun open(tab: Int) { this.tab = tab; chosen = -1; swapping = false; side() }
    override fun back(): Boolean { if (chosen < 0) return false; open(tab); return true }

    private fun side() {
        table.invalidate()
        if (chosen >= 0) return show(-1, photo())
        show(tab, when (tab) {
            0 -> column(layouts(), hint("Drag the yellow lines to change sizes. Tap a photo to change it."))
            1 -> column(Choices(this, SHAPES.map { it.first }) { set(collage.copy(shape = SHAPES[it].second)) }.apply { chosen = SHAPES.indexOfFirst { abs(it.second - collage.shape) < 0.01f } }, hint("The shape of the whole picture"))
            else -> column(
                Slide(this, "Border", 0f, 0.08f, first.gap, { Math.round(it / 0.08f * 100).toString() }) { v, _ -> set(collage.copy(gap = v)) }.apply { value = collage.gap },
                Slide(this, "Corners", 0f, 0.15f, 0f, { Math.round(it / 0.15f * 100).toString() }) { v, _ -> set(collage.copy(round = v)) }.apply { value = collage.round },
                Swatches(this) { set(collage.copy(color = it)) }.apply { chosen = collage.color },
            )
        })
    }

    private fun layouts(): View {
        val line = LinearLayout(this).apply { setPadding(dp(11), dp(4), dp(11), dp(4)) }
        Collages.layouts(items.size).forEachIndexed { i, p ->
            line.addView(Sketch(p, "Layout ${i + 1}").apply { setOnClickListener { layout = i; set(collage.copy(part = p)); for (k in 0 until line.childCount) line.getChildAt(k).run { isSelected = k == i; invalidate() } } },
                LinearLayout.LayoutParams(dp(56), dp(66)).apply { setMargins(dp(3), 0, dp(3), 0) })
        }
        line.getChildAt(layout).isSelected = true
        return HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; addView(line) }
    }

    private inner class Sketch(private val part: Part, name: String) : View(this) {
        private val p = Paint(Paint.ANTI_ALIAS_FLAG)
        init { contentDescription = name; isFocusable = true }
        override fun onDraw(c: Canvas) {
            background = null
            val r = dp(12).toFloat()
            p.color = if (isSelected) colors.mark else colors.raised
            c.drawRoundRect(0f, 0f, width.toFloat(), height.toFloat(), r, r, p)
            p.color = if (isSelected) colors.onMark else colors.soft
            val side = dp(6).toFloat()
            c.translate(side, side)
            for (s in Collages.places(Collage(part, emptyList(), gap = 0.05f), width - 2 * side, height - 2 * side)) c.drawRoundRect(s.at, dp(2).toFloat(), dp(2).toFloat(), p)
        }
    }

    private fun photo(): View {
        zoom = Slide(this, "Zoom", 1f, 4f, 1f, { String.format("%.1fx", it) }) { v, _ -> change { copy(zoom = v) } }.apply { value = collage.shown[chosen].zoom }
        return column(
            hint(if (swapping) "Tap the photo to swap with" else "Drag to move the photo, pinch to zoom"), zoom,
            buttons(
                tool(R.drawable.ic_swap, "Swap", if (swapping) colors.mark else colors.text) { swapping = !swapping; side() },
                tool(R.drawable.ic_rotate, "Rotate") { change { turned() } },
                tool(R.drawable.ic_flip, "Mirror") { change { mirrored() } },
                tool(R.drawable.ic_photos, "Replace") { replace(chosen) },
            ),
        )
    }

    private fun change(how: Shown.() -> Shown) { if (chosen >= 0) set(collage.show(chosen, collage.shown[chosen].how())) }

    private fun replace(i: Int) = PickActivity.open(this) { m ->
        if (isDestroyed) return@open
        val at = items.indexOf(m)
        if (at == i) return@open
        if (at >= 0) return@open swap(at, i)
        items[i] = m
        set(collage.show(i, Shown())); load(i); side()
    }

    /** The photos change places, each with its own zoom and turns. */
    private fun swap(a: Int, b: Int) {
        items[a] = items[b].also { items[b] = items[a] }
        fun <T> HashMap<Int, T>.swap() { val x = remove(a); val y = remove(b); if (y != null) put(a, y); if (x != null) put(b, x) }
        photos.swap(); sizes.swap()
        set(collage.copy(shown = collage.shown.toMutableList().also { it[a] = collage.shown[b]; it[b] = collage.shown[a] }))
        side()
    }

    private fun tap(i: Int) {
        if (swapping && chosen >= 0 && i != chosen) { val from = chosen; chosen = i; swapping = false; return swap(from, i) }
        chosen = if (i == chosen) -1 else i; swapping = false
        side()
    }

    override fun save() {
        busy = true
        val c = collage; val uris = items.map { it.uri }; val s = items.indices.map { sizes[it]!! }
        var stopped = false
        val wait = Waiting(this, "Making the collage", items.size) { stopped = true; busy = false }
        Making.pool.execute {
            val b = Collages.make(this, c, uris, s) { wait.at(it.toFloat()); !stopped }
            val uri = b?.let { Making.file(this, false, "Pictures/Collages/", Making.name("Collage", "jpg"), "image/jpeg") { _, out -> out().use { o -> check(b.compress(Bitmap.CompressFormat.JPEG, 95, o)) }; if (stopped) throw Stopped() } }
            b?.recycle()
            runOnUiThread {
                wait.done {
                    busy = false
                    if (uri == null) notice("Couldn't save. Your collage is still here, so you can try again.") else made(uri, "image/jpeg", "Collage saved in the album Collages")
                }
            }
        }
    }

    /** The collage itself. Everything on it can be dragged. */
    @SuppressLint("ViewConstructor")
    inner class Table : View(this) {
        private val p = Paint(Paint.ANTI_ALIAS_FLAG)
        val sheet = RectF()
        private val lines = ArrayList<Collages.Line>()
        private var line: Collages.Line? = null
        private var held = -1
        private var downX = 0f; private var downY = 0f; private var lastX = 0f; private var lastY = 0f
        private var moved = false
        private val slop = ViewConfiguration.get(context).scaledTouchSlop
        private val pinch = ScaleGestureDetector(context, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScaleBegin(d: ScaleGestureDetector): Boolean { moved = true; return held >= 0 && line == null }
            override fun onScale(d: ScaleGestureDetector): Boolean {
                val s = collage.shown[held]
                set(collage.show(held, s.copy(zoom = (s.zoom * d.scaleFactor).coerceIn(1f, 4f))))
                if (held == chosen) zoom.value = collage.shown[held].zoom
                return true
            }
        }).apply { isQuickScaleEnabled = false } // Otherwise a tap and then a drag would zoom.

        init { contentDescription = "Collage of ${items.size} photos" }

        fun places() = Collages.places(collage, sheet.width(), sheet.height())

        override fun onDraw(c: Canvas) {
            val side = dp(14).toFloat(); val w = width - 2 * side; val h = height - dp(16)
            if (w <= 0 || h <= 0) return
            val k = min(w, h * collage.shape)
            sheet.set(0f, 0f, k.toInt().toFloat(), (k / collage.shape).toInt().toFloat()); sheet.offset(((width - sheet.width()) / 2).toInt().toFloat(), ((height - sheet.height()) / 2).toInt().toFloat())
            c.save(); c.translate(sheet.left, sheet.top)
            Collages.draw(c, sheet.width(), sheet.height(), collage) { i, _ -> photos[i] }
            lines.clear()
            val at = Collages.places(collage, sheet.width(), sheet.height()) { lines += it }
            if (chosen >= 0) {
                val r = RectF(at.first { it.photo == chosen }.at); val t = dp(3).toFloat(); r.inset(t / 2, t / 2)
                p.style = Paint.Style.STROKE; p.strokeWidth = t; p.color = colors.mark; c.drawRect(r, p); p.style = Paint.Style.FILL
            }
            for (l in lines) grip(l).let { g ->
                val r = dp(4).toFloat()
                p.color = 0x991A1206.toInt(); g.inset(-dp(2).toFloat(), -dp(2).toFloat()); c.drawRoundRect(g, r + dp(2), r + dp(2), p)
                p.color = colors.mark; g.inset(dp(2).toFloat(), dp(2).toFloat()); c.drawRoundRect(g, r, r, p)
            }
            c.restore()
        }

        private fun grip(l: Collages.Line): RectF {
            val thick = dp(6) / 2f; val r = l.across
            val x = if (l.cut.down) r.centerX() else r.left + r.width() * l.cut.at
            val y = if (l.cut.down) r.top + r.height() * l.cut.at else r.centerY()
            val long = min(dp(44).toFloat(), (if (l.cut.down) r.width() else r.height()) / 2) / 2
            return if (l.cut.down) RectF(x - long, y - thick, x + long, y + thick) else RectF(x - thick, y - long, x + thick, y + long)
        }

        /** The nearest line, if its handle is close enough for a finger. */
        private fun lineAt(x: Float, y: Float) = lines.map { l -> l to grip(l).let { hypot(max(0f, max(it.left - x, x - it.right)), max(0f, max(it.top - y, y - it.bottom))) } }.filter { it.second < dp(18) }.minByOrNull { it.second }?.first

        @SuppressLint("ClickableViewAccessibility")
        override fun onTouchEvent(e: MotionEvent): Boolean {
            if (busy) return false
            val x = e.x - sheet.left; val y = e.y - sheet.top
            if (e.actionMasked == MotionEvent.ACTION_DOWN) {
                downX = e.x; downY = e.y; lastX = e.x; lastY = e.y; moved = false
                line = lineAt(x, y)
                held = if (line != null) -1 else places().firstOrNull { it.at.contains(x, y) }?.photo ?: -1
                if (line != null) performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
            }
            pinch.onTouchEvent(e)
            when (e.actionMasked) {
                MotionEvent.ACTION_MOVE -> {
                    if (!moved && hypot(e.x - downX, e.y - downY) > slop) { moved = true; lastX = e.x; lastY = e.y }
                    val l = line
                    if (l != null) {
                        val r = l.across
                        val to = if (l.cut.down) l.cut.at + (e.y - downY) / r.height() else l.cut.at + (e.x - downX) / r.width()
                        set(collage.move(l.path, to.coerceIn(0.12f, 0.88f)))
                    } else if (moved && held >= 0 && e.pointerCount == 1 && !pinch.isInProgress) pan(e.x - lastX, e.y - lastY)
                    lastX = e.x; lastY = e.y
                }
                // The finger that stays may be another one than before.
                MotionEvent.ACTION_POINTER_DOWN, MotionEvent.ACTION_POINTER_UP -> { moved = true; val stay = if (e.actionMasked == MotionEvent.ACTION_POINTER_UP && e.actionIndex == 0) 1 else 0; lastX = e.getX(stay); lastY = e.getY(stay) }
                MotionEvent.ACTION_UP -> { if (!moved && line == null) { if (held >= 0) { performClick(); tap(held) } else if (chosen >= 0) open(tab) }; line = null; held = -1 }
                MotionEvent.ACTION_CANCEL -> { line = null; held = -1 }
            }
            return true
        }

        private fun pan(dx: Float, dy: Float) {
            val (w, h) = photos[held]?.let { it.width to it.height } ?: return
            val s = collage.shown[held]; val over = FloatArray(2)
            Collages.lay(w, h, s, places().first { it.photo == held }.at, over)
            set(collage.show(held, s.copy(x = if (over[0] > 1) (s.x - dx / over[0]).coerceIn(0f, 1f) else s.x, y = if (over[1] > 1) (s.y - dy / over[1]).coerceIn(0f, 1f) else s.y)))
        }
    }

    companion object {
        /** The longer side of the photos on the screen. */
        private const val SEEN = 1280
        private val SHAPES = listOf("1:1" to 1f, "3:4" to 3 / 4f, "4:3" to 4 / 3f, "9:16" to 9 / 16f, "16:9" to 16 / 9f)

        fun fits(l: List<Media>) = l.size in 2..Collages.MOST && l.none { it.video }
        /** Oldest first, the order in which things usually happened. */
        fun open(s: Screen, l: List<Media>) = s.startActivity(Intent(s, CollageActivity::class.java).putExtra("ids", l.sortedWith(compareBy({ it.taken }, { it.id })).map { it.id }.toLongArray()))
    }
}
