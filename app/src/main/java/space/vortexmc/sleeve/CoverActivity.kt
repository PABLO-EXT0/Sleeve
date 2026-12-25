package space.vortexmc.sleeve

import android.content.Intent
import android.os.Bundle
import android.view.Gravity
import android.widget.LinearLayout
import android.widget.Space

/** An album in which one tap makes a photo its cover. */
class CoverActivity : GridScreen() {
    override lateinit var pages: List<Tab>
    private lateinit var grid: MediaGrid
    private var album = 0L
    private val refresh: () -> Unit = { fill() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setUp()
        album = intent.getLongExtra("album", 0)
        if (!mayRead()) return finish()
        Library.start()
        grid = MediaGrid(this).apply { choosing = true; onOpen = { choose(it.id) } }
        current = grid
        val own = Library.source("album:$album").any { it.id == Prefs.cover(album) }
        if (own) grid.picked += Prefs.cover(album)
        pages = listOf(Tab(this, grid, LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            val line = row(knob(R.drawable.ic_back, "Back") { onBackPressedDispatcher.onBackPressed() }, Space(context))
            line.setPadding(dp(14), dp(8), dp(14), 0)
            line.getChildAt(1).layoutParams = LinearLayout.LayoutParams(0, 1, 1f)
            if (own) line.addView(text("Automatic cover", 15f, colors.ink, Fonts.bold).apply {
                gravity = Gravity.CENTER; setPadding(dp(20), 0, dp(20), 0); background = ripple(colors.panel, 24); isFocusable = true
                setOnClickListener { choose(-1) }
            }, LinearLayout.LayoutParams(-2, dp(48)))
            addView(line, LinearLayout.LayoutParams(-1, -2))
            addView(Headline(this@CoverActivity, "Choose a cover"), LinearLayout.LayoutParams(-1, dp(82)).apply { marginEnd = dp(18); bottomMargin = dp(4) })
        }))
        frame()
        Library.listen(refresh)
        fill()
    }

    private fun fill() {
        val key = "album:$album"
        val items = Library.source(key)
        if (items.isEmpty() && Library.loaded) return finish()
        grid.show(items) { Library.sections(key, it) }
    }

    private fun choose(id: Long) {
        if (isFinishing) return
        Prefs.cover(album, id)
        Library.changed()
        done?.invoke()
        finish()
    }

    override fun onDestroy() { Library.ignore(refresh); if (isFinishing) done = null; super.onDestroy() }

    companion object { /** Told when the cover has changed. */ var done: (() -> Unit)? = null }
}

fun Screen.changeCover(a: Album) {
    CoverActivity.done = { notice("Cover of ${a.name} changed") }
    startActivity(Intent(this, CoverActivity::class.java).putExtra("album", a.id))
}
