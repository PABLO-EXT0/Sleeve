package space.vortexmc.sleeve

import android.annotation.SuppressLint
import android.app.ActivityManager
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.os.Bundle
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.graphics.drawable.toDrawable
import androidx.core.view.ViewCompat
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** Screenshots of something long, put together as one picture. */
class JoinActivity : MakeScreen() {
    /** [small] is for the screen, and [lines] for finding out where the next one goes on. [height] is in the common width. */
    private class Shot(val m: Media) { var small: Bitmap? = null; var lines: Lines? = null; var height = 0 }

    private val shots = ArrayList<Shot>()
    private var width = 0
    var trims: List<Trim> = emptyList(); private set
    private var found: List<Trim> = emptyList()
    var met: List<Meeting?> = emptyList(); private set
    /** Joins that nobody but the user could judge, and did. */
    private val settled = HashSet<Int>()
    private lateinit var roll: Roll
    private lateinit var scroll: ScrollView
    private lateinit var words: TextView
    private var ready = false
    /** Goes up when the order changes, so older work is dropped. */
    private var round = 0

    override val changed get() = ready && (trims != found || moved)
    private var moved = false
    override val able get() = ready
    private val heights get() = shots.map { it.height }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setUp()
        val ids = (savedInstanceState ?: intent.extras)?.getLongArray("ids") ?: return finish()
        val all = Library.all.associateBy { it.id }
        ids.forEach { id -> all[id]?.let { shots += Shot(it) } }
        if (shots.size !in 2..Join.MOST) return finish()
        moved = savedInstanceState?.getBoolean("moved") == true
        roll = Roll()
        scroll = ScrollView(this).apply { addView(roll); isVerticalScrollBarEnabled = false }
        words = hint("Looking for the places that fit")
        frame("Join", emptyList(), scroll)
        show(-1, column(words, buttons(
            tool(R.drawable.ic_find, "Find joins") { if (ready) { settled.clear(); set(found); if (met.all { it == null }) notice("No matching parts found") } },
            tool(R.drawable.ic_revert, "No cuts") { if (ready) { settled.clear(); set(List(shots.size) { Trim() }) } },
            tool(R.drawable.ic_sort, "Order") { if (ready) order() },
        ).apply { setPadding(0, 0, 0, dp(10)) }))
        @Suppress("DEPRECATION", "UNCHECKED_CAST")
        read(savedInstanceState?.getSerializable("trims") as? ArrayList<Trim>, savedInstanceState?.getIntArray("settled"))
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putLongArray("ids", LongArray(shots.size) { shots[it].m.id }); outState.putBoolean("moved", moved)
        if (ready) { outState.putSerializable("trims", ArrayList(trims)); outState.putIntArray("settled", settled.toIntArray()) }
    }

    /** Reads every screenshot once, at the width that most of them have. */
    private fun read(kept: List<Trim>?, judged: IntArray?) {
        val list = shots.toList()
        Making.pool.execute {
            val wide = list.map { it.m.width }.filter { it > 0 }.groupingBy { it }.eachCount().maxWithOrNull(compareBy({ it.value }, { it.key }))?.key ?: 1080
            var bad: Media? = null
            for (s in list) {
                if (isDestroyed) return@execute
                val b = try { full(s.m, wide) } catch (e: Exception) { null } catch (e: OutOfMemoryError) { null }
                if (b == null) { bad = s.m; break }
                s.height = b.height; s.lines = Lines.of(b)
                val k = min(1f, SEEN / b.width.toFloat())
                s.small = Bitmap.createScaledBitmap(b, (b.width * k).roundToInt(), max(1, (b.height * k).roundToInt()), true)
                if (s.small !== b) b.recycle()
            }
            var order = list
            var all = if (bad != null) emptyList() else meet(order)
            // Whoever scrolls up takes the last part first.
            if (bad == null && kept == null && all.all { it == null }) meet(list.reversed()).let { back -> if (back.any { it != null }) { order = list.reversed(); all = back } }
            runOnUiThread {
                if (isDestroyed) return@runOnUiThread
                if (bad != null) { words.text = "${bad.name} can't be opened. Go back and choose the others."; return@runOnUiThread }
                shots.clear(); shots.addAll(order)
                width = wide
                judged?.let { settled.addAll(it.toList()) }
                begin(all, kept)
            }
        }
    }

    private fun meet(l: List<Shot>) = l.zipWithNext { a, b -> if (isDestroyed) null else Join.meet(a.lines!!, b.lines!!) }

    private fun begin(all: List<Meeting?>, kept: List<Trim>?) {
        met = all; found = Join.trims(heights, met)
        ready = true
        roll.build()
        set(kept?.takeIf { it.size == shots.size } ?: found)
        ready()
        // Straight to what needs a look.
        val first = (0 until shots.size - 1).firstOrNull { !fits(it) }
        if (first != null) scroll.post { scroll.scrollTo(0, (roll.lineAt(first) - scroll.height / 2).toInt()) }
    }

    private fun full(m: Media, wide: Int): Bitmap = Shrink.read(this, m.uri, still = true) { w, _ -> min(1f, wide / w.toFloat()) }!!.let { b ->
        if (b.width == wide) b else Bitmap.createScaledBitmap(b, wide, max(1, (b.height * (wide / b.width.toFloat())).roundToInt()), true).also { if (it !== b) b.recycle() }
    }

    private fun fits(i: Int) = if (met[i] == null) i in settled else Join.off(i, heights, trims, met) == 0

    private fun set(t: List<Trim>) {
        trims = t
        val bad = (0 until shots.size - 1).count { !fits(it) }
        words.text = when (bad) { 0 -> "All joins fit"; 1 -> "One join may not fit. Drag the tabs beside the red line until it does."; else -> "$bad joins may not fit. Drag the tabs beside the red lines until they do." }
        roll.requestLayout(); roll.invalidate(); roll.dress()
    }

    /** Moves one side of join [i] to [to] pixels hidden, and lets it click into the place that fits. */
    private fun cut(i: Int, above: Boolean, to: Int, near: Int) {
        val n = if (above) i else i + 1
        val t = trims[n]
        var v = to.coerceIn(0, heights[n] - (if (above) t.top else t.bottom) - LEFT)
        fun with(v: Int) = trims.toMutableList().also { it[n] = if (above) t.copy(bottom = v) else t.copy(top = v) }
        Join.off(i, heights, with(v), met)?.let { off ->
            val right = if (above) v + off else v + off
            if (abs(off) <= near && right in 0..heights[n] - LEFT) { v = right; if ((if (above) t.bottom else t.top) != v) roll.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK) }
        }
        if (met[i] == null) settled += i
        set(with(v))
    }

    private fun order() {
        val sheet = Sheet(this, "Order")
        val now = shots.toMutableList()
        sheet.list.addView(text("Hold and drag to move one", 14f, colors.softInk).apply { setPadding(dp(24), 0, dp(24), dp(10)) })
        lateinit var cells: Shuffle
        cells = Shuffle(this, 4, dp(150), dp(8)) { from, to ->
            now.add(to, now.removeAt(from))
            val v = cells.getChildAt(from); cells.removeViewAt(from); cells.addView(v, to)
            for (i in 0 until cells.childCount) number(cells.getChildAt(i), i)
        }.apply { setPadding(dp(20), 0, dp(20), 0) }
        for ((i, s) in now.withIndex()) cells.addView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; isFocusable = true
            addView(ImageView(context).apply { setImageDrawable(s.small!!.toDrawable(resources)); scaleType = ImageView.ScaleType.CENTER_CROP }, LinearLayout.LayoutParams(-1, 0, 1f))
            addView(text("", 13f, colors.ink, Fonts.bold).apply { gravity = android.view.Gravity.CENTER }, LinearLayout.LayoutParams(-1, dp(26)))
            for ((label, by) in listOf("Move earlier" to -1, "Move later" to 1)) ViewCompat.addAccessibilityAction(this, label) { v, _ ->
                val at = cells.indexOfChild(v); val to = at + by
                if (to in 0 until cells.childCount) { now.add(to, now.removeAt(at)); cells.removeViewAt(at); cells.addView(v, to); for (k in 0 until cells.childCount) number(cells.getChildAt(k), k) }
                true
            }
            number(this, i)
        })
        sheet.list.addView(cells)
        sheet.item("Use this order", R.drawable.ic_check) { if (now != shots) use(now) }
        sheet.show()
    }

    private fun number(v: View, i: Int) { ((v as ViewGroup).getChildAt(1) as TextView).text = "${i + 1}"; v.contentDescription = "Screenshot ${i + 1}" }

    private fun use(now: List<Shot>) {
        ready = false; moved = true; ready()
        words.text = "Looking for the places that fit"
        Making.pool.execute {
            val all = meet(now)
            runOnUiThread { if (!isDestroyed) { shots.clear(); shots.addAll(now); settled.clear(); begin(all, null) } }
        }
    }

    override fun open(tab: Int) {}

    override fun save() {
        busy = true
        val list = shots.map { it.m }; val t = trims; val h = heights; val w = width
        var stopped = false
        val wait = Waiting(this, "Joining", list.size) { stopped = true; busy = false }
        val png = list.any { it.mime == "image/png" }
        val home = list[0].path.takeIf { Actions.allowed(it) } ?: "Pictures/Joined/"
        Making.pool.execute {
            val tall = Join.tall(h, t)
            // The whole picture has to be in memory once. Very long ones get a little smaller, so no phone runs out of it.
            val memory = ActivityManager.MemoryInfo().also { getSystemService(ActivityManager::class.java).getMemoryInfo(it) }.totalMem
            val room = max(12_000_000L, memory / 60)
            val k = min(1f, min(kotlin.math.sqrt(room / (w.toDouble() * tall)).toFloat(), LONGEST / tall.toFloat()))
            val uri = try {
                val out = Bitmap.createBitmap((w * k).roundToInt(), max(1, (tall * k).roundToInt()), Bitmap.Config.ARGB_8888)
                try {
                    var last: Bitmap? = null
                    try { Join.draw(Canvas(out), w, h, t, k) { i -> last?.recycle(); last = null; if (stopped) throw Stopped(); wait.at(i.toFloat()); full(list[i], w).also { last = it } } } finally { last?.recycle() }
                    out.setHasAlpha(false)
                    Making.file(this, false, home, Making.name("Joined", if (png) "png" else "jpg"), if (png) "image/png" else "image/jpeg") { _, to ->
                        to().use { check(out.compress(if (png) Bitmap.CompressFormat.PNG else Bitmap.CompressFormat.JPEG, 95, it)) }
                        if (stopped) throw Stopped()
                    }
                } finally { out.recycle() }
            } catch (e: Exception) { null } catch (e: OutOfMemoryError) { null }
            runOnUiThread {
                wait.done {
                    busy = false
                    if (uri == null) notice("Couldn't save. Your joins are still here, so you can try again.")
                    else made(uri, if (png) "image/png" else "image/jpeg", if (k < 0.99f) "Joined and saved, a little smaller because it is so long" else "Joined and saved. The screenshots are still there.")
                }
            }
        }
    }

    /** The long picture, with two tabs beside every join. The upper one hides more or less of what is above the line, the lower one of what is below. */
    @SuppressLint("ViewConstructor")
    inner class Roll : ViewGroup(this) {
        private val p = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
        private val from = Rect()
        private val to = RectF()
        private val side = dp(14)
        private val grip = dp(48)
        init { setWillNotDraw(false) }

        /** Screen pixels for each pixel of the common width. */
        val scale get() = if (this@JoinActivity.width == 0) 1f else min(dp(440), width - 2 * side - grip) / this@JoinActivity.width.toFloat()
        private val left get() = max(side.toFloat(), (width - grip - this@JoinActivity.width * scale) / 2)

        fun lineAt(i: Int): Float { var y = 0; for (k in 0..i) y += heights[k] - trims[k].top - trims[k].bottom; return paddingTop + y * scale }

        fun build() {
            removeAllViews()
            setPadding(0, dp(10), 0, dp(24))
            for (i in 0 until shots.size - 1) for (above in listOf(true, false)) addView(Grip(i, above))
        }
        fun dress() { for (i in 0 until childCount) (getChildAt(i) as Grip).dress() }

        override fun onMeasure(w: Int, h: Int) {
            setMeasuredDimension(MeasureSpec.getSize(w), 0)
            for (i in 0 until childCount) getChildAt(i).measure(MeasureSpec.makeMeasureSpec(grip, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(dp(46), MeasureSpec.EXACTLY))
            val wide = min(dp(440), MeasureSpec.getSize(w) - 2 * side - grip)
            setMeasuredDimension(MeasureSpec.getSize(w), if (!ready) 0 else paddingTop + paddingBottom + (Join.tall(heights, trims) * (wide / this@JoinActivity.width.toFloat())).roundToInt())
        }

        override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
            if (!ready) return
            val x = (left + this@JoinActivity.width * scale).toInt() + dp(4)
            for (i in 0 until childCount) (getChildAt(i) as Grip).let { g ->
                val y = lineAt(g.join).toInt() + if (g.above) -dp(2) - g.measuredHeight else dp(2)
                g.layout(x, y, x + g.measuredWidth, y + g.measuredHeight)
            }
        }

        override fun onDraw(c: Canvas) {
            if (!ready) return
            val k = scale; val x = left
            var y = paddingTop.toFloat()
            c.getClipBounds(from); val seenTop = from.top; val seenBottom = from.bottom
            for (i in shots.indices) {
                val s = shots[i]; val t = trims[i]; val n = s.height - t.top - t.bottom
                val b = s.small!!; val q = b.width / this@JoinActivity.width.toFloat()
                to.set(x, y, x + this@JoinActivity.width * k, y + n * k)
                if (to.bottom >= seenTop && to.top <= seenBottom) {
                    from.set(0, (t.top * q).roundToInt(), b.width, min(b.height, ((t.top + n) * q).roundToInt()))
                    p.style = Paint.Style.FILL; c.drawBitmap(b, from, to, p)
                }
                y = to.bottom
            }
            p.style = Paint.Style.STROKE; p.strokeWidth = dp(2).toFloat()
            p.pathEffect = DashPathEffect(floatArrayOf(dp(7).toFloat(), dp(5).toFloat()), 0f)
            for (i in 0 until shots.size - 1) { p.color = if (fits(i)) colors.mark else RED; val at = lineAt(i); c.drawLine(max(0f, x - dp(10)), at, x + this@JoinActivity.width * k + dp(6), at, p) }
            p.pathEffect = null; p.style = Paint.Style.FILL
        }

        @SuppressLint("ViewConstructor")
        inner class Grip(val join: Int, val above: Boolean) : ImageView(this@JoinActivity) {
            private var y0 = 0f
            private var was = 0
            init {
                setImageResource(R.drawable.ic_updown); scaleType = ScaleType.CENTER; imageTintList = android.content.res.ColorStateList.valueOf(colors.onMark)
                contentDescription = "Join ${join + 1}, cut the screenshot ${if (above) "above" else "below"}"; isFocusable = true
                for ((label, by) in listOf("Hide more" to 1, "Hide less" to -1)) ViewCompat.addAccessibilityAction(this, label) { _, _ -> cut(join, above, value() + by * dp(8), 0); true }
                dress()
            }
            private fun value() = if (above) trims[join].bottom else trims[join + 1].top
            fun dress() {
                val big = dp(22).toFloat(); val small = dp(6).toFloat()
                background = shape(if (trims.isNotEmpty() && fits(join)) colors.mark else RED, 0).apply { cornerRadii = if (above) floatArrayOf(big, big, big, big, small, small, small, small) else floatArrayOf(small, small, small, small, big, big, big, big) }
            }
            /** The finger's place on the screen, because the tab itself moves. */
            @SuppressLint("ClickableViewAccessibility")
            override fun onTouchEvent(e: MotionEvent): Boolean {
                if (busy || !ready) return false
                when (e.actionMasked) {
                    MotionEvent.ACTION_DOWN -> { y0 = e.rawY; was = value(); scroll.requestDisallowInterceptTouchEvent(true) }
                    MotionEvent.ACTION_MOVE -> cut(join, above, was - ((e.rawY - y0) / scale).roundToInt(), (dp(5) / scale).roundToInt())
                }
                return true
            }
        }
    }

    companion object {
        /** How wide the screenshots are on the screen, at most. */
        private const val SEEN = 720
        /** So much of every screenshot always stays. */
        private const val LEFT = 40
        /** JPEG can't hold more than 65535 lines, and many apps give up long before that. */
        private const val LONGEST = 60_000
        private val RED = 0xFFFF7A5C.toInt()

        fun fits(l: List<Media>) = l.size in 2..Join.MOST && l.none { it.video }
        fun open(s: Screen, l: List<Media>) = s.startActivity(Intent(s, JoinActivity::class.java).putExtra("ids", l.sortedWith(compareBy({ it.taken }, { it.id })).map { it.id }.toLongArray()))
    }
}
