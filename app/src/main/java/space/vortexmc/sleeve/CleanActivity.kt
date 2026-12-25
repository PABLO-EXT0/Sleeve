package space.vortexmc.sleeve

import android.annotation.SuppressLint
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Insets
import android.os.Bundle
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.OnBackPressedCallback
import androidx.core.view.ViewCompat
import java.util.Locale

fun Screen.cleanUp(place: String) = startActivity(Intent(this, CleanActivity::class.java).putExtra("place", place))

/** Goes through the photos of one place as a pile of cards. Nothing happens to them until the last look at what will go. */
class CleanActivity : Screen() {
    private lateinit var place: String
    private var session: Cleanup? = null

    private lateinit var root: FrameLayout
    private lateinit var deck: FrameLayout
    private lateinit var body: LinearLayout
    private lateinit var pile: Swipes
    private lateinit var dock: LinearLayout
    private lateinit var title: TextView
    private lateinit var count: TextView
    private lateinit var total: TextView
    private lateinit var end: LinearLayout
    private lateinit var undo: View

    private lateinit var look: Tab
    private lateinit var grid: MediaGrid
    private lateinit var lookTitle: Headline
    private lateinit var lookText: TextView
    private lateinit var lookBar: LinearLayout
    private lateinit var go: TextView
    private var looking = false
    private var beside = false
    /** What the last look started with. Photos taken out stay in view, so they can be put back. */
    private var shown: List<Media> = emptyList()
    private var edges = Insets.NONE
    private val refresh: () -> Unit = { update() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setUp()
        place = intent.getStringExtra("place") ?: return finish()
        if (!mayRead()) return finish()
        root = FrameLayout(this)
        buildDeck(); buildLook()
        setContentView(root)
        root.insets { l, t, r, b ->
            edges = Insets.of(l, t, r, b)
            deck.setPadding(l, t, r, b + dp(10))
            look.fit(l, t, r, b + dp(100), b + dp(100))
            (lookBar.layoutParams as FrameLayout.LayoutParams).bottomMargin = b + dp(10)
            lookBar.requestLayout()
        }
        turn(resources.configuration)
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() = if (looking) look(false) else leave()
        })
        Library.listen(refresh)
        if (Library.loaded) begin() else Library.start()
    }

    private fun begin() {
        val c = Cleanup(Places.items(place), Progress.read(this, place))
        session = c
        title.text = Places.title(place, c.card(0) ?: Places.items(place).firstOrNull())
        pile.session = c
        show()
        if (c.skipped > 0 && c.left > 0) root.post {
            notice(String.format(Locale.getDefault(), "Skipping %,d you kept before", c.skipped), "Start over", ::startOver)
        }
    }

    private fun startOver() { session?.startOver(); pile.session = session; show() }

    private fun update() {
        if (!Library.loaded) return
        val c = session ?: return begin()
        val now = Library.all.mapTo(HashSet()) { it.id }
        c.drop { it.id !in now }
        if (looking) {
            val here = shown.filter { it.id in now }
            if (here.isEmpty()) look(false) else if (here.size < shown.size) { shown = here; grid.show(here) { Sections.NONE } }
        }
        pile.refresh(); show()
    }

    // The cards

    private fun buildDeck() {
        title = text("", 34f, font = Fonts.gothic).apply { isSingleLine = true; ellipsize = TextUtils.TruncateAt.END; ViewCompat.setAccessibilityHeading(this, true) }
        count = text("", 13f, colors.soft).apply { setPadding(0, dp(1), 0, 0) }
        total = text("", 15f, colors.ink, Fonts.bold).apply {
            gravity = Gravity.CENTER_VERTICAL; background = ripple(colors.panel, 24)
            setPaddingRelative(dp(14), 0, dp(18), 0); compoundDrawablePadding = dp(7)
            setCompoundDrawablesRelativeWithIntrinsicBounds(getDrawable(R.drawable.ic_trash)!!.mutate().apply { setTint(colors.ink) }, null, null, null)
            setOnClickListener { look(true) }
        }
        val head = row(
            iconButton(R.drawable.ic_back, "Back", colors.ink) { onBackPressedDispatcher.onBackPressed() }.apply { background = ripple(colors.panel, 24) },
            LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; addView(title); addView(count) }, total,
        ).apply {
            setPadding(dp(14), dp(8), dp(14), dp(8))
            getChildAt(1).layoutParams = LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = dp(12); marginEnd = dp(8) }
            total.layoutParams = LinearLayout.LayoutParams(-2, dp(48))
        }
        pile = Swipes(this).apply { onDecided = { show(); if (session?.left == 0 && !busy && session!!.tossed.isNotEmpty()) look(true) }; onOpen = ::open }
        end = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER; setPadding(dp(32), 0, dp(32), 0) }
        fun big(icon: Int, label: String, back: Int, tap: () -> Unit) = tool(icon, label, colors.light) { tap() }.apply {
            background = ripple(back, 24); (getChildAt(1) as TextView).apply { textSize = 14f; typeface = Fonts.bold }
        }
        undo = tool(R.drawable.ic_undo, "Undo", colors.ink) { pile.undo() }.apply { background = ripple(null, 24) }
        dock = LinearLayout(this).apply {
            background = shape(colors.panel, 30); setPadding(dp(6), dp(6), dp(6), dp(6))
            addView(big(R.drawable.ic_trash, "Delete", colors.bin) { pile.decide(true) })
            addView(undo)
            addView(big(R.drawable.ic_check, "Keep", colors.keep) { pile.decide(false) })
        }
        // Cards fly over the edges of the pile.
        body = LinearLayout(this).apply { clipChildren = false }
        body.addView(FrameLayout(this).apply { clipChildren = false; addView(pile, FrameLayout.LayoutParams(-1, -1)); addView(end, FrameLayout.LayoutParams(-1, -1)) })
        body.addView(dock)
        deck = FrameLayout(this).apply { clipChildren = false; clipToPadding = false; addView(head, FrameLayout.LayoutParams(-1, -2)); addView(body, FrameLayout.LayoutParams(-1, -1)) }
        root.addView(deck, FrameLayout.LayoutParams(-1, -1))
    }

    /** On a phone lying on its side the buttons are beside the cards, and the cards lie between the title and the last look. */
    private fun turn(c: Configuration) {
        val wide = c.orientation == Configuration.ORIENTATION_LANDSCAPE && c.screenHeightDp < 480
        body.orientation = if (wide) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL
        body.getChildAt(0).layoutParams = if (wide) LinearLayout.LayoutParams(0, -1, 1f) else LinearLayout.LayoutParams(-1, 0, 1f)
        beside = wide
        (body.layoutParams as FrameLayout.LayoutParams).topMargin = if (wide) 0 else (dp(70) * c.fontScale.coerceIn(1f, 1.4f)).toInt()
        title.maxWidth = if (wide) dp(112) else Int.MAX_VALUE; count.maxWidth = title.maxWidth
        dock.orientation = body.orientation xor 1
        dock.layoutParams = (if (wide) LinearLayout.LayoutParams(dp(112), -1) else LinearLayout.LayoutParams(minOf(dp(c.screenWidthDp - 24), dp(480)), dp(76)).apply { gravity = Gravity.CENTER_HORIZONTAL })
            .apply { setMargins(0, dp(if (wide) 66 else 2), if (wide) dp(14) else 0, 0) }
        for (i in 0 until 3) dock.getChildAt(i).layoutParams = if (wide) LinearLayout.LayoutParams(-1, 0, 1f) else LinearLayout.LayoutParams(0, -1, if (i == 1) 0.8f else 1.2f)
        (lookBar.layoutParams as FrameLayout.LayoutParams).width = minOf(dp(c.screenWidthDp - 24), dp(480))
    }

    override fun onConfigurationChanged(newConfig: Configuration) { super.onConfigurationChanged(newConfig); turn(newConfig); show() }

    private fun show() {
        val c = session ?: return
        val gone = c.tossed
        count.text = (if (c.left == 0) "Nothing left" else String.format(Locale.getDefault(), "%,d left", c.left)) + if (gone.isEmpty()) "" else ", frees ${bytes(gone.sumOf { it.size })}"
        total.visibility = if (gone.isEmpty()) View.GONE else View.VISIBLE
        total.text = String.format(Locale.getDefault(), "%,d", gone.size)
        total.contentDescription = "${named(gone)} to delete, have a last look"
        undo.isEnabled = c.decided > 0; undo.alpha = if (c.decided > 0) 1f else 0.35f
        for (i in intArrayOf(0, 2)) dock.getChildAt(i).let { it.isEnabled = c.left > 0; it.alpha = if (c.left > 0) 1f else 0.35f }
        // Notices go above the dock, which only works while it lies at the bottom.
        dock.tag = if (looking || beside) null else "dock"
        val over = c.left == 0 && !pile.busy
        end.visibility = if (over) View.VISIBLE else View.GONE
        if (over) end(c, gone)
    }

    /** What is there instead of cards once all of them have been decided. */
    private fun end(c: Cleanup, gone: List<Media>) {
        end.removeAllViews()
        val kept = c.skipped + c.decided - gone.size
        fun add(v: View, above: Int) = end.addView(v, LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(above) })
        add(text("All done here", 56f, font = Fonts.gothic).apply { gravity = Gravity.CENTER }, 0)
        add(text(if (kept == 0) "There is nothing left to look at" else String.format(Locale.getDefault(), "You kept %,d", kept), 16f, colors.soft).apply { gravity = Gravity.CENTER }, 8)
        if (gone.isNotEmpty()) add(button("Look at ${named(gone)} to delete") { look(true) }, 24)
        if (kept > 0) add(text("Start over", 15f, colors.text, Fonts.bold).apply {
            gravity = Gravity.CENTER; minHeight = dp(48); setPadding(dp(24), 0, dp(24), 0); background = ripple(null, 24); setOnClickListener { startOver() }
        }, if (gone.isEmpty()) 16 else 6)
    }

    private fun open(m: Media) {
        ViewerActivity.home = { pile.spot() }
        startActivity(Intent(this, ViewerActivity::class.java).setAction(Intent.ACTION_VIEW).setDataAndType(m.uri, m.mime))
    }

    override fun onResume() { super.onResume(); ViewerActivity.lastSeen = null }

    // The last look

    private fun buildLook() {
        grid = MediaGrid(this)
        grid.onPicked = { if (looking) picked() }
        lookTitle = Headline(this, "")
        lookText = text("", 15f, colors.soft).apply { setPadding(dp(18), 0, dp(18), dp(14)); setLineSpacing(0f, 1.2f) }
        look = Tab(this, grid, LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(iconButton(R.drawable.ic_back, "Back", colors.ink) { look(false) }.apply { background = ripple(colors.panel, 24) },
                LinearLayout.LayoutParams(dp(48), dp(48)).apply { setMargins(dp(14), dp(8), dp(14), 0) })
            addView(lookTitle, LinearLayout.LayoutParams(-1, dp(82)).apply { marginEnd = dp(18) })
            addView(lookText)
        })
        go = button("") { bin() }.apply { background = ripple(colors.bin, 24); setTextColor(colors.light); setPadding(dp(8), 0, dp(8), 0) }
        lookBar = LinearLayout(this).apply {
            background = shape(colors.panel, 30); elevation = dp(8).toFloat(); setPadding(dp(6), dp(6), dp(6), dp(6)); isClickable = true
            addView(go, LinearLayout.LayoutParams(-1, dp(56)))
        }
        root.addView(look, FrameLayout.LayoutParams(-1, -1))
        root.addView(lookBar, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL))
        look.visibility = View.GONE; lookBar.visibility = View.GONE
    }

    private fun look(on: Boolean) {
        val c = session ?: return
        if (on) {
            shown = c.tossed
            // The grid reports every step of this, so nobody listens until all of them are picked.
            looking = false
            grid.stopPicking()
            grid.show(shown) { Sections.NONE }
            grid.startPicking(); grid.pickAll(); grid.to(0)
            picked()
        } else leaving = false
        looking = on
        lookBar.tag = if (on) "dock" else null
        val now = if (on) look else deck
        deck.visibility = if (on) View.GONE else View.VISIBLE
        look.visibility = if (on) View.VISIBLE else View.GONE; lookBar.visibility = look.visibility
        now.alpha = 0f; now.animate().alpha(1f).setDuration(180)
        show()
    }

    private fun picked() {
        val c = session ?: return
        c.recheck(shown, grid.picked)
        val gone = c.tossed
        lookTitle.title = if (gone.isEmpty()) "Nothing to delete" else "${named(gone)} to delete"
        lookText.text = (if (gone.isEmpty()) "" else "Frees ${bytes(gone.sumOf { it.size })} once the trash is emptied.\n") + "Tap a photo to keep it."
        go.text = if (gone.isEmpty()) "Go back" else "Move ${named(gone)} to trash"
    }

    private fun bin() {
        val c = session ?: return
        val gone = c.tossed
        if (gone.isEmpty()) return look(false)
        actions.trash(gone) {
            val ids = gone.mapTo(HashSet()) { it.id }
            c.drop { it.id in ids }
            if (c.left == 0 || leaving) finish() else { look(false); pile.refresh() }
        }
    }

    // Leaving

    private var leaving = false

    private fun leave() {
        val c = session ?: return finish()
        val gone = c.tossed
        if (gone.isEmpty()) return finish()
        Sheet(this, "${named(gone)} to delete")
            .item("Delete", R.drawable.ic_trash, "${bytes(gone.sumOf { it.size })}. You can have a last look first.") { leaving = true; look(true) }
            .item("Finish later", R.drawable.ic_later, "Your choices are still here next time") { finish() }
            .item("Leave without deleting", R.drawable.ic_close, "Only what you kept is remembered") { val ids = gone.mapTo(HashSet()) { it.id }; c.drop { it.id in ids }; finish() }
            .show()
    }

    /** Everything decided so far is kept in a file, so nothing is lost if Android closes the app. */
    override fun onStop() { super.onStop(); save() }
    override fun finish() { super.finish(); save() }
    private fun save() { session?.let { Progress.write(this, place, it.progress()) } }

    override fun onDestroy() { Library.ignore(refresh); super.onDestroy() }
}
