package space.vortexmc.sleeve

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.net.Uri
import android.os.Bundle
import android.provider.MediaStore
import android.provider.MediaStore.MediaColumns
import android.util.Log
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.Space
import android.widget.TextView
import androidx.activity.OnBackPressedCallback
import androidx.core.view.ViewCompat
import java.io.OutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors
import space.vortexmc.sleeve.Motion.rise

/**
 * A screen that makes something new from photos or videos: what it will look like on top, below it the choices for one tab, and the tabs
 * in a bar. On a phone on its side the choices are beside the picture.
 */
abstract class MakeScreen : Screen() {
    protected class Page(val icon: Int, val label: String)
    protected lateinit var headline: TextView; private set
    protected lateinit var saveButton: TextView; private set
    protected lateinit var head: LinearLayout; private set
    private lateinit var tabs: LinearLayout
    private lateinit var holder: FrameLayout
    private lateinit var root: LinearLayout
    private lateinit var left: LinearLayout
    private lateinit var right: LinearLayout
    private var edges = IntArray(4)
    private var list = emptyList<Page>()
    protected var busy = false
        set(v) { field = v; ready() }
    /** Something would be lost by leaving. */
    protected abstract val changed: Boolean
    protected open val able get() = true

    protected fun frame(title: String, pages: List<Page>, area: View, vararg below: View) {
        list = pages
        headline = text(title, 40f, font = Fonts.gothic).apply { setPadding(dp(8), 0, dp(8), 0); maxLines = 1; gravity = Gravity.CENTER_VERTICAL; ViewCompat.setAccessibilityHeading(this, true) }
        saveButton = button("Save") { if (!busy && able) save() }
        head = row(iconButton(R.drawable.ic_close, "Close") { leave() }, headline, saveButton).apply {
            headline.layoutParams = LinearLayout.LayoutParams(0, dp(64), 1f)
        }
        holder = FrameLayout(this)
        tabs = LinearLayout(this).apply {
            background = shape(colors.panel, 30); setPadding(dp(5), dp(5), dp(5), dp(5))
            visibility = if (pages.isEmpty()) View.GONE else View.VISIBLE
        }
        left = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; addView(head); addView(area, LinearLayout.LayoutParams(-1, 0, 1f)) }
        right = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.BOTTOM
            below.forEach { addView(it, LinearLayout.LayoutParams(-1, -2)) }
            addView(holder, LinearLayout.LayoutParams(-1, -2))
            addView(tabs, LinearLayout.LayoutParams(-1, -2).apply { setMargins(dp(10), dp(8), dp(10), dp(10)) })
        }
        root = LinearLayout(this).apply {
            setBackgroundColor(colors.back); addView(this@MakeScreen.left); addView(this@MakeScreen.right)
            insets { l, t, r, b -> edges = intArrayOf(l, t, r, b); arrange() }
        }
        setContentView(FrameLayout(this).apply { addView(root) })
        arrange(); ready()
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) { override fun handleOnBackPressed() { if (!back()) leave() } })
    }

    private fun arrange() {
        val (l, t, r, b) = edges
        val wide = resources.configuration.let { it.orientation == Configuration.ORIENTATION_LANDSCAPE && it.screenHeightDp < 480 }
        root.orientation = if (wide) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL
        root.setPadding(l, t, r, b)
        head.setPadding(dp(6), 0, dp(12), 0)
        left.layoutParams = if (wide) LinearLayout.LayoutParams(0, -1, 1f) else LinearLayout.LayoutParams(-1, 0, 1f)
        right.layoutParams = if (wide) LinearLayout.LayoutParams(dp(360), -1) else LinearLayout.LayoutParams(-1, -2)
    }

    override fun onConfigurationChanged(newConfig: Configuration) { super.onConfigurationChanged(newConfig); if (::root.isInitialized) arrange() }

    private var shown: Int? = null

    /** Marks a tab, or none of them, and shows what belongs to it. */
    protected fun show(chosen: Int, panel: View) {
        holder.removeAllViews()
        (panel.parent as? FrameLayout)?.removeView(panel)
        holder.addView(panel, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM))
        val moved = shown != null && shown != chosen
        shown = chosen
        if (moved) panel.rise()
        tabs.removeAllViews()
        list.forEachIndexed { i, x ->
            tabs.addView(tool(x.icon, x.label, if (i == chosen) colors.onPicked else colors.ink) { it.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP); open(i) }.apply {
                isSelected = i == chosen
                if (i == chosen) { background = shape(colors.picked, 24); if (moved) popIcon() }
                layoutParams = LinearLayout.LayoutParams(0, dp(56), 1f)
            })
        }
    }

    protected fun column(vararg v: View) = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; v.forEach { addView(it, it.layoutParams ?: LinearLayout.LayoutParams(-1, -2)) } }
    protected fun hint(t: String) = text(t, 13f, colors.soft).apply { gravity = Gravity.CENTER; setPadding(dp(18), dp(6), dp(18), dp(8)); layoutParams = LinearLayout.LayoutParams(-1, -2) }
    protected fun buttons(vararg v: View) = row(*v).apply { layoutParams = LinearLayout.LayoutParams(-1, -2) }
    protected fun View.on(yes: Boolean) = apply { isEnabled = yes; alpha = if (yes) 1f else 0.35f }

    protected fun ready() { if (::saveButton.isInitialized) { saveButton.on(able && !busy); saveButton.text = if (busy) "Saving" else "Save" } }

    protected abstract fun open(tab: Int)
    protected abstract fun save()
    /** True if there was something to close first. */
    protected open fun back() = false

    private fun leave() {
        if (busy) return
        if (!changed) finish() else ask("Leave without saving?", "What you made here will be lost. Your photos and videos stay as they are.", "Leave") { finish() }
    }

    /** Closes this screen, and tells on the one before it what became of the new file. */
    protected fun made(uri: Uri, mime: String, message: String) {
        Library.refreshSoon()
        Actions.unsaid = { s -> s.notice(message, "Share") { Sharing.hand(s, listOf(Ready(uri, mime, false))) } }
        finish()
    }
}

/** New files that aren't a copy of one photo. */
object Making {
    val pool = Executors.newSingleThreadExecutor()

    /** Nobody sees the file before all of it is there. Null if it didn't work, and then nothing is left behind. */
    fun file(c: Context, video: Boolean, folder: String, name: String, mime: String, write: (Uri, () -> OutputStream) -> Unit): Uri? {
        val resolver = c.applicationContext.contentResolver
        val now = System.currentTimeMillis()
        var uri: Uri? = null
        return try {
            val into = if (video) MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY) else MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
            uri = resolver.insert(into, ContentValues().apply {
                put(MediaColumns.DISPLAY_NAME, name); put(MediaColumns.MIME_TYPE, mime); put(MediaColumns.RELATIVE_PATH, folder)
                put(MediaColumns.IS_PENDING, 1); put(MediaColumns.DATE_TAKEN, now)
            })!!
            write(uri) { resolver.openOutputStream(uri, "w")!!.buffered(1 shl 17) }
            Actions.publish(c.applicationContext, uri, now)
            uri
        } catch (e: Throwable) {
            if (e !is Exception && e !is OutOfMemoryError) throw e
            Log.w("Sleeve", "Making a file failed", e)
            uri?.let { try { resolver.delete(it, null, null) } catch (x: Exception) { /* Android clears it away after a week. */ } }
            null
        }
    }

    fun name(what: String, end: String) = "${what}_${SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())}.$end"
}

/** All photos, to pick one with a tap. */
class PickActivity : GridScreen() {
    override lateinit var pages: List<Tab>
    private lateinit var grid: MediaGrid
    private val refresh: () -> Unit = { fill() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setUp()
        if (!mayRead() || done == null) return finish()
        Library.start()
        grid = MediaGrid(this).apply { choosing = true; onOpen = { m -> if (!isFinishing) { done?.invoke(m); finish() } } }
        current = grid
        pages = listOf(Tab(this, grid, LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(row(knob(R.drawable.ic_back, "Back") { onBackPressedDispatcher.onBackPressed() }, Space(context)).apply { setPadding(dp(14), dp(8), dp(14), 0) }, LinearLayout.LayoutParams(-1, -2))
            addView(Headline(this@PickActivity, "Choose a photo"), LinearLayout.LayoutParams(-1, dp(82)).apply { marginEnd = dp(18); bottomMargin = dp(4) })
        }))
        frame()
        Library.listen(refresh)
        fill()
    }

    private fun fill() = grid.show(Prefs.ids("hidden").let { h -> Library.all.filter { !it.video && it.bucketId !in h } }) { Library.sections("photos", it) }
    override fun onDestroy() { Library.ignore(refresh); if (isFinishing) done = null; super.onDestroy() }

    companion object {
        private var done: ((Media) -> Unit)? = null
        fun open(s: Screen, then: (Media) -> Unit) { done = then; s.startActivity(Intent(s, PickActivity::class.java)) }
    }
}
