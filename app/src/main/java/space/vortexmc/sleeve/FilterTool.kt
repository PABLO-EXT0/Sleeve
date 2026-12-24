package space.vortexmc.sleeve

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Shader
import android.text.TextPaint
import android.text.TextUtils
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.View
import android.widget.Button
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView
import java.util.concurrent.Executors

class FilterTool(ed: EditorActivity) : Tool(ed, R.drawable.ic_filter, "Filters") {
    private lateinit var strip: HorizontalScrollView
    private lateinit var line: LinearLayout
    private lateinit var slide: Slide
    private lateinit var saveButton: TextView
    private val look get() = ed.edit.look
    private val chosenOwn get() = Filters.own.firstOrNull { it.id == look.own }

    override fun panel(): View {
        Filters.load(ed)
        slide = Slide(ed, "Strength", 0f, 1f, 1f) { v, done ->
            val own = chosenOwn
            val l = own?.look?.scaled(v)?.copy(own = own.id, amount = v) ?: look.copy(strength = v)
            ed.edit.copy(look = l).let { if (done) ed.commit(it) else ed.preview(it) }
        }
        saveButton = ed.text("Save filter", 14f, font = Fonts.bold).apply {
            gravity = Gravity.CENTER; setPadding(dp(16), 0, dp(16), 0); isFocusable = true
            background = ed.ripple(ed.colors.raised, 22)
            setOnClickListener { save() }
        }
        val top = ed.row(slide, saveButton)
        slide.layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
        saveButton.layoutParams = LinearLayout.LayoutParams(-2, ed.dp(44)).apply { marginEnd = ed.dp(16) }
        line = LinearLayout(ed).apply { setPadding(dp(13), 0, dp(13), 0) }
        strip = HorizontalScrollView(ed).apply { isHorizontalScrollBarEnabled = false; addView(line) }
        return LinearLayout(ed).apply {
            orientation = LinearLayout.VERTICAL
            addView(top, LinearLayout.LayoutParams(-1, dp(58)))
            addView(strip, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })
        }
    }

    override fun opened() { fill(); line.post { reveal() } }

    override fun sync() {
        val own = chosenOwn
        val chosen = if (own != null) own.id else Filters.of(look.filter)?.id ?: ""
        tiles { it.isSelected = it.id == chosen; it.invalidate() }
        slide.visibility = if (chosen.isEmpty()) View.INVISIBLE else View.VISIBLE
        slide.value = if (own != null) look.amount else look.strength
        saveButton.visibility = if (own != null) View.GONE else if (look != Look()) View.VISIBLE else View.INVISIBLE
        thumbs()
    }

    private fun tiles(what: (Tile) -> Unit) { for (i in 0 until line.childCount) what(line.getChildAt(i) as Tile) }

    private fun fill() {
        val old = HashMap<String, Tile>()
        tiles { old[it.id] = it }
        line.removeAllViews()
        fun add(id: String, name: String, own: OwnFilter? = null) =
            line.addView((old[id] ?: Tile(id)).also { it.name = name; it.own = own }, LinearLayout.LayoutParams(ed.dp(74), ed.dp(104)))
        add("", "None")
        for (f in Filters.own) add(f.id, f.name, f)
        for (f in Filters.all) add(f.id, f.name)
    }

    private fun reveal() = tiles { if (it.isSelected) strip.smoothScrollTo(it.left - (strip.width - it.width) / 2, 0) }

    private fun choose(t: Tile) {
        if (t.isSelected) return
        t.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
        ed.commit(ed.edit.copy(look = t.gives()))
        sync(); reveal()
    }

    private fun save() = ed.askName("Save filter", "", "Save") { name ->
        val f = Filters.add(name, look)
        // The picture stays the same, so this isn't a step to undo.
        ed.preview(ed.edit.copy(look = f.look.copy(own = f.id)))
        fill(); sync(); line.post { reveal() }
    }

    private fun options(f: OwnFilter) = Sheet(ed, f.name)
        .item("Rename", R.drawable.ic_edit) { ed.askName("Rename filter", f.name, "Rename") { Filters.rename(f.id, it); fill(); sync() } }
        .item("Delete", R.drawable.ic_trash) { ed.ask("Delete ${f.name}?", "Photos you used it on stay as they are.", "Delete") { Filters.delete(f.id); fill(); sync() } }
        .show()

    // The small pictures

    private var shown: Any? = null
    @Volatile private var latest = 0

    /** Every tile shows what tapping it would give, made in the background from a small copy of the cropped photo. */
    private fun thumbs() {
        val photo = ed.view.photo ?: return
        val todo = ArrayList<Pair<Tile, Look>>()
        tiles { todo += it to it.gives().copy(vignette = 0f, sharpness = 0f) }
        val shape = ed.edit.shape
        val key = Triple(photo, shape, todo.map { it.second })
        if (key == shown) return
        shown = key
        val turn = ++latest
        val w = ed.dp(WIDTH); val h = ed.dp(HEIGHT)
        worker.execute {
            if (turn != latest) return@execute
            val pw = shape.outWidth(photo.width, photo.height); val ph = shape.outHeight(photo.width, photo.height)
            val k = maxOf(w / pw, h / ph)
            // Halfway first, so that shrinking a detailed photo this much doesn't turn it into dots.
            val half = Bitmap.createBitmap(w * 3, h * 3, Bitmap.Config.ARGB_8888, true, Tones.space(photo))
            Canvas(half).apply { translate((w - pw * k) * 1.5f, (h - ph * k) * 1.5f); scale(k * 3, k * 3); Render.draw(this, photo, Edit(shape), frame = false) }
            val small = Bitmap.createScaledBitmap(half, w, h, true)
            for ((tile, l) in todo) {
                if (turn != latest) return@execute
                val b = Tones.apply(small, l, photo)
                tile.post { if (turn == latest) tile.picture = b }
            }
        }
    }

    @SuppressLint("ViewConstructor")
    private inner class Tile(val id: String) : View(ed) {
        var own: OwnFilter? = null
            set(v) {
                field = v
                if (v != null) setOnLongClickListener { options(v); true }
            }
        var name = ""; set(v) { field = v; contentDescription = v; short = null; invalidate() }
        var picture: Bitmap? = null
            set(b) {
                field = b
                photo.shader = b?.let { BitmapShader(it, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP).apply { setLocalMatrix(Matrix().apply { setTranslate(side, edge) }) } }
                invalidate()
            }
        private val edge = dp(4).toFloat()
        private val side = dp((74 - WIDTH) / 2).toFloat()
        private val photo = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = dp(3).toFloat(); color = ed.colors.mark }
        private val badge = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = ed.colors.mark }
        private val words = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 12.5f * resources.displayMetrics.scaledDensity; typeface = Fonts.bold; textAlign = Paint.Align.CENTER }
        private var short: CharSequence? = null
        private val star = ed.getDrawable(R.drawable.ic_star)!!.mutate().apply { setTint(ed.colors.onMark) }

        init { isFocusable = true; setOnClickListener { choose(this) } }

        fun gives(): Look {
            own?.let { return it.look.copy(own = it.id) }
            // A saved filter sets the sliders too, so leaving it takes them back out.
            return (if (chosenOwn != null) Look() else look.copy(own = "", amount = 1f)).copy(filter = id, strength = 1f)
        }

        override fun getAccessibilityClassName(): CharSequence = Button::class.java.name

        override fun onDraw(c: Canvas) {
            val r = side + dp(WIDTH); val b = edge + dp(HEIGHT); val round = dp(14).toFloat()
            if (picture == null) photo.color = ed.colors.empty
            c.drawRoundRect(side, edge, r, b, round, round, photo)
            if (isSelected) dp(2).let { c.drawRoundRect(side - it, edge - it, r + it, b + it, round + it, round + it, ring) }
            if (own != null) {
                val x = r - dp(12); val y = edge + dp(12); val s = dp(6)
                c.drawCircle(x, y, dp(9).toFloat(), badge)
                star.setBounds((x - s).toInt(), (y - s).toInt(), (x + s).toInt(), (y + s).toInt()); star.draw(c)
            }
            val t = short ?: TextUtils.ellipsize(name, words, width - dp(6).toFloat(), TextUtils.TruncateAt.END).also { short = it }
            words.color = if (isSelected) ed.colors.mark else ed.colors.soft
            c.drawText(t, 0, t.length, width / 2f, b + dp(18), words)
        }
    }

    private companion object {
        /** The small picture in dp. */
        const val WIDTH = 64
        const val HEIGHT = 76
        val worker = Executors.newSingleThreadExecutor()
    }
}
