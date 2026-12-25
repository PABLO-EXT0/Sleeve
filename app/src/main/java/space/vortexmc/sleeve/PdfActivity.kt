package space.vortexmc.sleeve

import android.annotation.SuppressLint
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.net.Uri
import android.os.Bundle
import android.provider.MediaStore
import android.provider.MediaStore.MediaColumns
import android.text.InputType
import android.text.format.DateFormat
import android.util.Log
import android.util.LruCache
import android.util.Size
import android.view.HapticFeedbackConstants
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.LinearLayout
import androidx.core.view.ViewCompat
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat.AccessibilityActionCompat
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.RecyclerView
import java.io.ByteArrayOutputStream
import java.util.Date

/** Photos as the pages of a PDF. The pages look here the way they will in the file, and are dragged into order. */
@SuppressLint("SetTextI18n", "NotifyDataSetChanged")
class PdfActivity : Screen() {
    private val pages = ArrayList<Media>()
    private var paper = Prefs.paper
    private var margin = Prefs.margin
    private lateinit var grid: RecyclerView
    private lateinit var name: EditText
    private lateinit var root: LinearLayout
    private lateinit var main: View
    private lateinit var dock: View
    private var edges = IntArray(4)

    private val small = object : LruCache<Long, Bitmap>(32_000) { override fun sizeOf(key: Long, value: Bitmap) = value.width * value.height * 4 / 1024 + 1 }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setUp()
        val ids = (savedInstanceState ?: intent.extras)?.getLongArray("ids") ?: return finish()
        val all = Library.all.associateBy { it.id }
        ids.forEach { id -> all[id]?.let(pages::add) }
        if (pages.isEmpty()) return finish()
        layout()
    }

    override fun onSaveInstanceState(outState: Bundle) { super.onSaveInstanceState(outState); outState.putLongArray("ids", LongArray(pages.size) { pages[it].id }) }

    private fun layout() {
        val back = iconButton(R.drawable.ic_back, "Back", colors.ink) { finish() }.apply { background = ripple(colors.panel, 24) }
        val turn = iconButton(R.drawable.ic_sort, "Turn the order around", colors.ink) { pages.reverse(); grid.adapter!!.notifyDataSetChanged(); grid.scrollToPosition(0) }.apply {
            background = ripple(colors.panel, 24); visibility = if (pages.size > 1) View.VISIBLE else View.GONE
        }
        val headline = Headline(this, "Make a PDF").apply { count = pages.size }
        grid = RecyclerView(this).apply {
            layoutManager = GridLayoutManager(context, 3)
            adapter = Leaves()
            clipToPadding = false
            setPadding(dp(8), 0, dp(8), dp(12))
        }
        if (pages.size > 1) sorter.attachToRecyclerView(grid)
        main = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(row(back, headline, turn).apply {
                headline.layoutParams = LinearLayout.LayoutParams(0, dp(82), 1f)
                setPadding(dp(14), 0, dp(14), 0)
            })
            if (pages.size > 1) addView(text("Hold and drag a page to move it", 14f, colors.soft).apply { setPadding(dp(18), 0, dp(18), dp(10)) })
            addView(grid, LinearLayout.LayoutParams(-1, 0, 1f))
        }
        name = EditText(this).apply {
            setText("Photos ${DateFormat.format("yyyy-MM-dd", Date())}")
            setTextColor(colors.ink); typeface = Fonts.sans; textSize = 16f; background = null; isSingleLine = true
            setPadding(dp(18), 0, 0, 0); setSelectAllOnFocus(true); contentDescription = "File name"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            imeOptions = EditorInfo.IME_ACTION_DONE
        }
        val field = row(name, text(".pdf", 16f, colors.softInk).apply { setPadding(dp(4), 0, dp(18), 0) }).apply {
            name.layoutParams = LinearLayout.LayoutParams(0, dp(50), 1f)
            background = shape(colors.picked, 20)
        }
        val sizes = Choices(this, Paper.entries.map { it.label }) { paper = Paper.entries[it]; Prefs.paper = paper; redraw() }.apply { chosen = paper.ordinal }
        dock = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = shape(colors.panel, 30)
            setPadding(0, dp(14), 0, dp(14))
            addView(field, LinearLayout.LayoutParams(-1, -2).apply { setMargins(dp(14), 0, dp(14), dp(8)) })
            addView(sizes)
            addView(Flip(this@PdfActivity, "Small margin", null, margin) { margin = it; Prefs.margin = it; redraw() })
            addView(button("Save PDF") { save() }.apply { textSize = 17f }, LinearLayout.LayoutParams(-1, dp(52)).apply { setMargins(dp(14), dp(6), dp(14), 0) })
        }
        root = LinearLayout(this).apply { addView(main); addView(dock); isFocusableInTouchMode = true }
        root.insets { l, t, r, b -> edges = intArrayOf(l, t, r, b); arrange() }
        setContentView(root)
        arrange()
    }

    /** On a phone that lies on its side, the choices go beside the pages. */
    private fun arrange() {
        val (l, t, r, b) = edges
        val wide = resources.configuration.let { it.orientation == Configuration.ORIENTATION_LANDSCAPE && it.screenHeightDp < 480 }
        root.orientation = if (wide) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL
        root.setPadding(l, t, r, b)
        main.layoutParams = if (wide) LinearLayout.LayoutParams(0, -1, 1f) else LinearLayout.LayoutParams(-1, 0, 1f)
        dock.layoutParams = LinearLayout.LayoutParams(if (wide) dp(330) else -1, -2).apply { setMargins(dp(12), dp(if (wide) 12 else 0), dp(12), dp(10)) }
        (grid.layoutManager as GridLayoutManager).spanCount = if (wide) 4 else 3
    }

    override fun onConfigurationChanged(newConfig: Configuration) { super.onConfigurationChanged(newConfig); if (::root.isInitialized) arrange() }

    private fun redraw() { for (i in 0 until grid.childCount) grid.getChildAt(i).invalidate() }

    // The pages

    private val sorter = ItemTouchHelper(object : ItemTouchHelper.SimpleCallback(ItemTouchHelper.UP or ItemTouchHelper.DOWN or ItemTouchHelper.START or ItemTouchHelper.END, 0) {
        override fun onMove(r: RecyclerView, from: RecyclerView.ViewHolder, to: RecyclerView.ViewHolder): Boolean {
            move(from.bindingAdapterPosition, to.bindingAdapterPosition)
            r.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
            return true
        }
        /** The page under the middle of the dragged one makes room. By default it would have to be dragged past it. */
        override fun chooseDropTarget(h: RecyclerView.ViewHolder, targets: List<RecyclerView.ViewHolder>, x: Int, y: Int): RecyclerView.ViewHolder? {
            val cx = x + h.itemView.width / 2; val cy = y + h.itemView.height / 2
            return targets.firstOrNull { cx in it.itemView.left..it.itemView.right && cy in it.itemView.top..it.itemView.bottom }
        }
        override fun onSwiped(h: RecyclerView.ViewHolder, direction: Int) {}
        override fun onSelectedChanged(h: RecyclerView.ViewHolder?, state: Int) {
            super.onSelectedChanged(h, state)
            if (h != null) { h.itemView.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS); h.itemView.animate().scaleX(1.12f).scaleY(1.12f).setDuration(120) }
        }
        override fun clearView(r: RecyclerView, h: RecyclerView.ViewHolder) { super.clearView(r, h); h.itemView.animate().scaleX(1f).scaleY(1f).setDuration(120) }
    })

    private fun move(from: Int, to: Int) {
        if (from !in pages.indices || to !in pages.indices) return
        pages.add(to, pages.removeAt(from))
        grid.adapter!!.notifyItemMoved(from, to)
        // The numbers between the two places have changed.
        for (i in 0 until grid.childCount) (grid.getChildAt(i) as Leaf).number = grid.getChildViewHolder(grid.getChildAt(i)).bindingAdapterPosition + 1
    }

    private inner class Leaf : View(this) {
        private val p = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        private val at = RectF()
        var media: Media? = null
        var bitmap: Bitmap? = null; set(v) { field = v; invalidate() }
        var number = 0; set(v) { if (field != v) { field = v; contentDescription = "Page $v"; invalidate() } }

        init {
            isFocusable = true
            for ((label, by) in listOf("Move earlier" to -1, "Move later" to 1)) ViewCompat.addAccessibilityAction(this, label) { _, _ -> move(number - 1, number - 1 + by); true }
        }

        override fun onMeasure(w: Int, h: Int) = MeasureSpec.getSize(w).let { setMeasuredDimension(it, (it * 1.36f).toInt() + dp(8)) }

        override fun onDraw(c: Canvas) {
            val m = media ?: return
            val b = bitmap
            val page = paper.page(maxOf(1, b?.width ?: m.width), maxOf(1, b?.height ?: m.height), margin)
            val side = dp(8).toFloat(); val foot = dp(28).toFloat()
            val k = minOf((width - 2 * side) / page.w, (height - side - foot) / page.h)
            c.save()
            c.translate((width - page.w * k) / 2, side + (height - side - foot - page.h * k) / 2)
            p.color = 0xFFFFFFFF.toInt()
            c.drawRect(0f, 0f, page.w * k, page.h * k, p)
            at.set(page.photo.left * k, page.photo.top * k, page.photo.right * k, page.photo.bottom * k)
            if (b != null) c.drawBitmap(b, null, at, p) else { p.color = colors.empty; c.drawRect(at, p) }
            c.restore()
            p.color = colors.text; p.typeface = Fonts.bold; p.textSize = 13 * resources.displayMetrics.scaledDensity; p.textAlign = Paint.Align.CENTER
            c.drawText(number.toString(), width / 2f, height - dp(9).toFloat(), p)
        }
    }

    private inner class Leaves : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
        override fun getItemCount() = pages.size
        override fun onCreateViewHolder(parent: ViewGroup, type: Int) = object : RecyclerView.ViewHolder(Leaf().apply { layoutParams = RecyclerView.LayoutParams(-1, -2) }) {}
        override fun onBindViewHolder(h: RecyclerView.ViewHolder, i: Int) {
            val v = h.itemView as Leaf; val m = pages[i]
            v.number = i + 1; v.media = m; v.bitmap = small[m.id]
            if (v.bitmap == null) Previews.slow.execute {
                if (v.media != m || isDestroyed) return@execute
                val b = try { contentResolver.loadThumbnail(m.uri, Size(384, 384), null) } catch (e: Exception) { null } ?: return@execute
                small.put(m.id, b)
                runOnUiThread { if (v.media == m) v.bitmap = b }
            }
        }
    }

    // Saving

    private fun save() {
        name.clearFocus()
        val title = clean(name.text.toString().removeSuffix(".pdf")) ?: "Photos"
        val list = pages.toList(); val paper = paper; val margin = margin
        var stopped = false
        val wait = Waiting(this, "Making the PDF", list.size) { stopped = true }
        Sharing.pool.execute {
            var made: Uri? = null
            var lost = 0
            try {
                made = place(title)
                contentResolver.openOutputStream(made, "w")!!.buffered(1 shl 16).use { out ->
                    val pdf = Pdf(out, title)
                    for ((i, m) in list.withIndex()) {
                        if (stopped) break
                        if (!add(this, pdf, m, paper, margin)) lost++
                        wait.at(i + 1f)
                    }
                    if (pdf.pages == 0) error("No page")
                    pdf.end()
                }
                contentResolver.update(made, ContentValues().apply { put(MediaColumns.IS_PENDING, 0) }, null, null)
            } catch (e: Exception) { Log.w("Sleeve", "Making the PDF failed", e); lost = -1 } catch (e: OutOfMemoryError) { lost = -1 }
            if (stopped || lost < 0) made?.let { contentResolver.delete(it, null, null) }
            val uri = made
            runOnUiThread { wait.done { if (lost < 0 || uri == null) notice("Couldn't make the PDF. Check if there is enough free space.") else saved(uri, title, lost) } }
        }
    }

    /** Documents if this phone allows it, otherwise Downloads. Neither needs a permission. */
    private fun place(title: String): Uri {
        fun row(into: Uri, folder: String) = contentResolver.insert(into, ContentValues().apply {
            put(MediaColumns.DISPLAY_NAME, "$title.pdf"); put(MediaColumns.MIME_TYPE, "application/pdf")
            put(MediaColumns.RELATIVE_PATH, folder); put(MediaColumns.IS_PENDING, 1)
        })
        return (try { row(MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), "Documents/") } catch (e: Exception) { null })
            ?: row(MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), "Download/") ?: error("No place for the PDF")
    }

    private fun saved(uri: Uri, title: String, lost: Int) {
        // Android adds a number if there already was one with this name.
        var file = "$title.pdf"; var folder = "Documents"; var size = 0L
        contentResolver.query(uri, arrayOf(MediaColumns.DISPLAY_NAME, MediaColumns.RELATIVE_PATH, MediaColumns.SIZE), null, null, null)?.use {
            if (it.moveToFirst()) { file = it.getString(0) ?: file; folder = it.getString(1)?.trimEnd('/') ?: folder; size = it.getLong(2) }
        }
        val sheet = Sheet(this, "PDF saved")
        sheet.list.addView(text("$file\n$folder${if (size > 0) ", ${bytes(size)}" else ""}" + if (lost > 0) "\n${if (lost == 1) "1 photo" else "$lost photos"} couldn't be read and ${if (lost == 1) "is" else "are"} missing" else "", 15f, colors.softInk).apply {
            setPadding(dp(24), 0, dp(24), dp(10)); setLineSpacing(0f, 1.3f)
        })
        sheet.item("Open", R.drawable.ic_pdf) { actions.open(Intent(Intent.ACTION_VIEW).setDataAndType(uri, "application/pdf")) }
        sheet.item("Share", R.drawable.ic_share) { startActivity(Intent.createChooser(Sharing.intent(this, listOf(uri), listOf("application/pdf")), null)) }
        sheet.item("Done", R.drawable.ic_check) {}
        sheet.show()
        sheet.dialog.setOnDismissListener { finish() }
    }

    companion object {
        /** Oldest first, the order in which things usually happened. */
        fun open(s: Screen, items: List<Media>) = s.startActivity(Intent(s, PdfActivity::class.java)
            .putExtra("ids", items.filter { !it.video }.sortedWith(compareBy({ it.taken }, { it.id })).map { it.id }.toLongArray()))

        /** False if the photo can't be read. Photos are saved at about 200 dots per inch, and screenshots with all their pixels. */
        fun add(c: Context, pdf: Pdf, m: Media, paper: Paper, margin: Boolean): Boolean {
            val png = m.mime == "image/png"
            var b = try { Shrink.read(c, m.uri, still = true) { w, h -> if (png) Shrink.scale(w, h, 2800, 1440) else Shrink.scale(w, h, 2300, 1080) } }
            catch (e: Exception) { null } catch (e: OutOfMemoryError) { null } ?: return false
            if (b.hasAlpha()) {
                val solid = Bitmap.createBitmap(b.width, b.height, Bitmap.Config.ARGB_8888)
                Canvas(solid).apply { drawColor(-1); drawBitmap(b, 0f, 0f, null) }
                b.recycle(); b = solid
            }
            val out = ByteArrayOutputStream(1 shl 20)
            check(b.compress(Bitmap.CompressFormat.JPEG, if (png) 90 else 84, out))
            pdf.add(out.toByteArray(), b.width, b.height, paper.page(b.width, b.height, margin))
            b.recycle()
            return true
        }
    }
}
