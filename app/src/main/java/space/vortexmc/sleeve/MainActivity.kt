package space.vortexmc.sleeve

import android.Manifest
import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.app.ActivityOptions
import android.content.Intent
import android.graphics.Canvas
import android.graphics.Insets
import android.graphics.Paint
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import android.provider.Settings
import android.text.InputType
import android.text.TextPaint
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.view.animation.OvershootInterpolator
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.Space
import android.widget.TextView
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts.RequestMultiplePermissions
import androidx.core.view.ViewCompat
import androidx.core.widget.doAfterTextChanged
import java.util.Locale

/** Screen titles, in letters as big as fit, with a count beside them. */
@SuppressLint("ViewConstructor")
class Headline(private val s: Screen, title: String) : View(s) {
    var title = title; set(v) { if (field != v) { field = v; words() } }
    var count = -1; set(v) { if (field != v) { field = v; words() } }
    private val scale = resources.configuration.fontScale.coerceIn(1f, 1.3f)
    private val big = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Fonts.gothic; color = s.colors.text }
    private val small = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Fonts.sans; color = s.colors.soft; textSize = dp(15) * scale }

    init { ViewCompat.setAccessibilityHeading(this, true); isScreenReaderFocusable = true; words() }

    private fun number() = if (count < 0) "" else String.format(Locale.getDefault(), "%,d", count)
    private fun words() { contentDescription = if (count < 0) title else "$title, ${number()}"; invalidate() }

    override fun onDraw(c: Canvas) {
        val side = dp(18).toFloat()
        val n = number()
        val beside = if (n.isEmpty()) 0f else small.measureText(n) + dp(10)
        val room = width - side - beside
        val full = dp(70) * scale
        big.textSize = full
        big.textSize = (full * room / big.measureText(title)).coerceIn(dp(38).toFloat(), full)
        val t = if (big.measureText(title) <= room) title else TextUtils.ellipsize(title, big, room, TextUtils.TruncateAt.END).toString()
        val w = big.measureText(t)
        // Capitals are centred by their height, so a smaller title stays level with the buttons.
        val base = height / 2f + big.textSize * 0.36f
        val rtl = layoutDirection == LAYOUT_DIRECTION_RTL
        c.drawText(t, if (rtl) width - side - w else side, base, big)
        c.drawText(n, if (rtl) width - side - w - beside else side + w + dp(10), base, small)
    }
}

/** A screen with cards of photos, and a floating bar that holds actions while photos are selected. */
abstract class GridScreen : Screen() {
    protected lateinit var root: FrameLayout
    private lateinit var dock: FrameLayout
    private lateinit var picker: LinearLayout
    private lateinit var pickTitle: TextView
    private lateinit var tools: LinearLayout
    protected var current: MediaGrid? = null
    /** Set while photos are being chosen for an album that doesn't exist yet. */
    protected var newAlbum: String? = null
    private var pickingShown = false
    private var toolsFor = ""

    private val leavePicking = object : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() = leave()
    }

    private fun leave() { newAlbum = null; current?.stopPicking(); left() }
    /** Choosing was closed with the cross or the back button. */
    protected open fun left() {}

    /** The bar that normally sits at the bottom, if this screen has one. */
    protected open val nav: View? = null
    protected open val source: String get() = "photos"
    protected abstract val pages: List<Tab>

    protected fun frame() {
        root = FrameLayout(this)
        pages.forEach { root.addView(it, FrameLayout.LayoutParams(-1, -1)) }
        pickTitle = text("", 16f, colors.ink, Fonts.bold).apply {
            setPaddingRelative(dp(14), 0, dp(4), 0); maxLines = 1; ellipsize = TextUtils.TruncateAt.END; accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        tools = LinearLayout(this)
        picker = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            addView(row(
                pickTitle,
                text("Select all", 14f, colors.ink, Fonts.bold).apply {
                    gravity = Gravity.CENTER; setPadding(dp(14), 0, dp(14), 0); minHeight = dp(44); background = ripple(null, 22)
                    setOnClickListener { current?.pickAll() }
                },
                iconButton(R.drawable.ic_close, "Stop selecting", colors.ink) { leave() },
            ))
            (pickTitle.layoutParams as LinearLayout.LayoutParams).apply { width = 0; weight = 1f }
            addView(tools)
        }
        dock = FrameLayout(this).apply {
            tag = "dock"
            background = shape(colors.panel, 30)
            elevation = dp(8).toFloat()
            setPadding(dp(6), dp(6), dp(6), dp(6))
            isClickable = true
            nav?.let { addView(it) }
            addView(picker)
            if (nav == null) visibility = View.GONE
        }
        root.addView(dock, FrameLayout.LayoutParams(minOf(resources.displayMetrics.widthPixels - dp(24), dp(480)), -2, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL))
        root.insets { l, t, r, b ->
            edges = Insets.of(l, t, r, b)
            (dock.layoutParams as FrameLayout.LayoutParams).let { if (it.bottomMargin != b + dp(10)) { it.bottomMargin = b + dp(10); dock.requestLayout() } }
            fit()
        }
        setContentView(root)
        onBackPressedDispatcher.addCallback(this, leavePicking)
    }

    private var edges = Insets.NONE
    private fun fit() {
        val foot = edges.bottom + dp(if (nav == null) 20 else 90)
        pages.forEach { it.fit(edges.left, edges.top, edges.right, foot, if (pickingShown) edges.bottom + dp(144) else foot) }
    }

    /** What was typed to find videos by name, for the viewer to stay with what was found. */
    protected open val finding: String? get() = null

    /** A field to type in, with a button that empties it. */
    protected fun searchPill(hint: String, start: String, typed: (String) -> Unit): Pair<View, EditText> {
        val f = EditText(this).apply {
            this.hint = hint
            setText(start)
            setTextColor(colors.ink); setHintTextColor(colors.softInk); typeface = Fonts.sans; textSize = 16f
            background = null; isSingleLine = true; setPaddingRelative(dp(20), 0, 0, 0)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            imeOptions = EditorInfo.IME_ACTION_SEARCH or EditorInfo.IME_FLAG_NO_EXTRACT_UI
            doAfterTextChanged { typed(it.toString()) }
            setOnEditorActionListener { _, _, _ -> hideKeyboard(this); true }
        }
        val pill = row(f, iconButton(R.drawable.ic_close, "Clear", colors.ink) { f.setText("") }).apply {
            background = shape(colors.panel, 25)
            f.layoutParams = LinearLayout.LayoutParams(0, dp(50), 1f)
        }
        return pill to f
    }

    protected fun hideKeyboard(f: View) {
        getSystemService(InputMethodManager::class.java).hideSoftInputFromWindow(f.windowToken, 0)
        f.clearFocus()
    }

    protected fun attach(g: MediaGrid, source: () -> String) {
        g.onPicked = { if (g === current) showPicking() }
        g.onOpen = { open(g, it, source()) }
    }

    private fun open(g: MediaGrid, m: Media, source: String) {
        ViewerActivity.items = g.rows.items
        ViewerActivity.lastSeen = null
        ViewerActivity.home = { current?.spot(it) }
        startActivity(
            Intent(this, ViewerActivity::class.java).putExtra("source", source).putExtra("id", m.id).putExtra("find", finding),
            ActivityOptions.makeCustomAnimation(this, 0, 0).toBundle(),
        )
    }

    private fun showPicking() {
        val g = current
        val on = g?.picking == true
        leavePicking.isEnabled = on
        if (on) {
            val items = g!!.pickedItems()
            pickTitle.text = when {
                newAlbum != null && items.isEmpty() -> "Choose photos for $newAlbum"
                items.isEmpty() -> "Select photos"
                else -> String.format(Locale.getDefault(), "%,d selected, %s", items.size, bytes(items.sumOf { it.size }))
            }
            fillTools(g)
        }
        if (on == pickingShown) return
        pickingShown = on
        nav?.visibility = if (on) View.GONE else View.VISIBLE
        picker.visibility = if (on) View.VISIBLE else View.GONE
        if (nav == null) dock.visibility = picker.visibility
        if (on) { dock.alpha = 0f; dock.translationY = dp(16).toFloat(); dock.animate().alpha(1f).translationY(0f).setDuration(180) }
        fit()
    }

    private fun fillTools(g: MediaGrid) {
        // Screenshots are among the photos, so "Delete later" gets its button when only they are chosen.
        val second = if (g.pickedItems().let { it.isNotEmpty() && it.all(Media::screenshot) }) "later" else "favorite"
        val key = "$source $newAlbum $second"
        if (key == toolsFor) return
        toolsFor = key
        tools.removeAllViews()
        val stop = { g.stopPicking() }
        fun add(icon: Int, label: String, tap: (List<Media>) -> Unit) = tools.addView(tool(icon, label, colors.ink) {
            val items = g.pickedItems()
            if (items.isEmpty()) notice("Select at least one photo first") else tap(items)
        }, LinearLayout.LayoutParams(0, dp(58), 1f))
        val album = newAlbum
        if (album != null) {
            val target = { items: List<Media>, move: Boolean ->
                actions.put(items, "Pictures/$album/", MediaStore.VOLUME_EXTERNAL_PRIMARY, move) { newAlbum = null; stop() }
            }
            add(R.drawable.ic_move, "Move to album") { target(it, true) }
            add(R.drawable.ic_copy, "Copy to album") { target(it, false) }
        } else if (source == "trash") {
            add(R.drawable.ic_restore, "Restore") { actions.restore(it, stop) }
            add(R.drawable.ic_trash, "Delete for good") { actions.erase(it, stop) }
        } else if (source == Locked.KEY) {
            add(R.drawable.ic_heart, "Favorite") { likeLocked(it, stop) }
            add(R.drawable.ic_unlock, "Move out") { release(it, stop) }
            add(R.drawable.ic_share, "Share") { shareLocked(it) }
            add(R.drawable.ic_albums, "Album") { albumLocked(it, stop) }
            add(R.drawable.ic_trash, "Delete") { eraseLocked(it, stop) }
        } else {
            fun act(key: String) = Acts[key]!!.let { a -> add(a.icon, a.label) { a.run(this, it, stop) } }
            act("share"); act(second)
            add(R.drawable.ic_albums, "Album") { items ->
                Sheet(this, Actions.count(items.size))
                    .item("Move to album", R.drawable.ic_move) { actions.choose(items, true, stop) }
                    .item("Copy to album", R.drawable.ic_copy) { actions.choose(items, false, stop) }
                    .show()
            }
            act("delete")
            add(R.drawable.ic_menu, "More") { Acts.more(this, Actions.count(it.size), it, setOf("share", second, "move", "copy", "delete"), stop) }
        }
    }

    /** A round cream button for the top of the screen. */
    protected fun knob(icon: Int, label: String, tap: () -> Unit) = iconButton(icon, label, colors.ink) { tap() }.apply { background = ripple(colors.panel, 24) }

    /** The title with buttons beside it. */
    protected fun heading(title: View, vararg buttons: View) = row(title, *buttons).apply {
        title.layoutParams = LinearLayout.LayoutParams(0, dp(82), 1f)
        buttons.forEach { (it.layoutParams as LinearLayout.LayoutParams).marginStart = dp(8) }
        setPaddingRelative(0, 0, dp(14), 0)
    }

    override fun onResume() {
        super.onResume()
        ViewerActivity.lastSeen?.let { current?.scrollTo(it) }
        ViewerActivity.lastSeen = null
        current?.matchColumns()
        current?.invalidate()
        Later.tend(this)
    }
}

/** An empty stack of cards, for the welcome screen. */
@SuppressLint("ViewConstructor")
private class Pile(s: Screen) : View(s) {
    /** From 0, all on one pile, to 1. */
    private var fan = 1f
    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (ValueAnimator.areAnimatorsEnabled()) ValueAnimator.ofFloat(0f, 1f).setDuration(700).apply { interpolator = OvershootInterpolator(1.2f); addUpdateListener { fan = it.animatedValue as Float; invalidate() }; start() }
    }
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { setShadowLayer(dp(16).toFloat(), 0f, 0f, 0x59000000) }
    override fun onDraw(c: Canvas) {
        val side = dp(10).toFloat(); val round = dp(32).toFloat()
        for (i in 0 until 5) {
            c.save()
            val k = fan
            c.translate(0f, height * (0.02f + 0.17f * i * k + 0.3f * (1 - k))); c.rotate((if (i % 2 == 0) -1.6f else 1.6f) * i * k, width / 2f, 0f)
            paint.color = Deck.cards[i % Deck.cards.size].first
            c.drawRoundRect(side, 0f, width - side, height * 0.27f, round, round, paint)
            c.restore()
        }
    }
}

class MainActivity : GridScreen() {
    companion object {
        /** The one that is on screen. */
        var front: MainActivity? = null; private set
    }
    /** Waits until the photos are up, so that it is never in their way. */
    private val look = Runnable { lookQuietly() }
    private lateinit var photos: MediaGrid
    private lateinit var videos: MediaGrid
    private lateinit var albums: AlbumsView
    private lateinit var titles: List<Headline>
    var tab = 0; private set
    private var ready = false
    override lateinit var pages: List<Tab>
    override lateinit var nav: LinearLayout
    override val source get() = if (tab == 1) "videos" else "photos"
    private val refresh: () -> Unit = { fill() }
    private val request = registerForActivityResult(RequestMultiplePermissions()) { if (mayRead()) build() else blocked = true }
    private var blocked = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        tab = savedInstanceState?.getInt("tab") ?: 0
        setUp()
        if (mayRead()) build() else { Library.forget(); welcome() }
    }

    override fun onSaveInstanceState(outState: Bundle) { super.onSaveInstanceState(outState); outState.putInt("tab", tab) }

    private fun askAccess() {
        if (blocked && !shouldShowRequestPermissionRationale(if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_IMAGES else Manifest.permission.READ_EXTERNAL_STORAGE)) {
            startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
            return
        }
        request.launch(when {
            Build.VERSION.SDK_INT >= 34 -> arrayOf(Manifest.permission.READ_MEDIA_IMAGES, Manifest.permission.READ_MEDIA_VIDEO, Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED, Manifest.permission.ACCESS_MEDIA_LOCATION)
            Build.VERSION.SDK_INT >= 33 -> arrayOf(Manifest.permission.READ_MEDIA_IMAGES, Manifest.permission.READ_MEDIA_VIDEO, Manifest.permission.ACCESS_MEDIA_LOCATION)
            else -> arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE, Manifest.permission.ACCESS_MEDIA_LOCATION)
        })
    }

    private fun welcome() {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(Pile(this@MainActivity), LinearLayout.LayoutParams(-1, 0, 1f))
            addView(text("Sleeve", 96f, font = Fonts.gothic).apply { ViewCompat.setAccessibilityHeading(this, true); setPadding(dp(24), dp(36), dp(24), 0) })
            addView(text("Your photos and videos, straight from this phone. Sleeve only goes online to update itself, so nothing leaves it unless you share it.", 17f, colors.soft).apply {
                setPadding(dp(24), dp(10), dp(24), dp(28)); setLineSpacing(0f, 1.3f)
            })
            addView(button("Show my photos") { askAccess() }.apply {
                textSize = 17f; background = ripple(colors.mark, 30); minHeight = dp(60)
            }, LinearLayout.LayoutParams(-1, -2).apply { setMargins(dp(14), 0, dp(14), dp(14)) })
            insets { l, t, r, b -> setPadding(l, t, r, b) }
        }
        setContentView(FrameLayout(this).apply { addView(box, FrameLayout.LayoutParams(-1, -1)) })
    }

    private fun build() {
        if (ready) return
        ready = true
        Library.start()
        photos = MediaGrid(this).apply { emptyText = "No photos here yet" }
        videos = MediaGrid(this).apply { emptyText = "Your videos will show up here" }
        attach(photos) { "photos" }
        attach(videos) { "videos" }
        albums = AlbumsView(this)
        titles = listOf("Photos", "Videos", "Albums").map { Headline(this, it) }
        pages = listOf(photos, videos, albums).mapIndexed { i, stack ->
            Tab(this, stack, LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                val search = knob(R.drawable.ic_search, "Search") { startActivity(Intent(this@MainActivity, GridActivity::class.java).putExtra("source", "search:")) }
                val menu = knob(R.drawable.ic_menu, "Settings") { settings() }
                val find = knob(R.drawable.ic_find_video, "Search videos") { startActivity(Intent(this@MainActivity, GridActivity::class.java).putExtra("source", Library.FIND_VIDEOS)) }
                val buttons = when (i) {
                    0 -> arrayOf(search, menu)
                    1 -> arrayOf(find, search, menu)
                    else -> arrayOf(knob(R.drawable.ic_plus, "New album") { create() }, find, search, menu)
                }
                addView(heading(titles[i], *buttons),
                    LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(if (i == 2) 0 else 6) })
                if (i == 2) addView(albums.links)
            })
        }
        nav = LinearLayout(this)
        frame()
        val start = tab; tab = -1
        show(start)
        Library.listen(refresh)
        if (!mayRead(all = true)) notice("Only the photos you picked are shown", "Allow all") { askAccess() }
    }

    private fun show(t: Int) {
        if (t == tab) return pages[t].stack.toTop()
        current?.stopPicking()
        // When the app opens, the photos are just there.
        val moved = tab >= 0
        val to = if (t > tab) 1 else -1
        tab = t
        pages.forEachIndexed { i, p -> p.visibility = if (i == t) View.VISIBLE else View.GONE }
        current = pages[t].stack as? MediaGrid
        current?.matchColumns()
        nav.removeAllViews()
        listOf(R.drawable.ic_photos to "Photos", R.drawable.ic_video to "Videos", R.drawable.ic_albums to "Albums").forEachIndexed { i, (icon, label) ->
            nav.addView(tool(icon, label, if (i == t) colors.onPicked else colors.ink) { show(i) }.apply {
                isSelected = i == t
                background = if (i == t) shape(colors.picked, 24) else ripple(null, 24)
                if (moved && i == t) popIcon()
            }, LinearLayout.LayoutParams(0, dp(54), 1f))
        }
        fill()
        if (moved) {
            pages[t].stack.deal()
            titles[t].apply { translationX = dp(36).toFloat() * to; animate().translationX(0f).setDuration(320).setInterpolator(android.view.animation.DecelerateInterpolator(2f)) }
        }
    }

    private fun create() = askName("New album", "", "Choose photos") {
        newAlbum = it
        show(0)
        photos.startPicking()
    }

    /** Only the tab in front is kept up to date. The others catch up when they are opened. */
    fun fill() {
        when (tab) {
            // A new album can take videos too, and they can't be reached from here while choosing.
            0 -> photos.show(Library.source(if (newAlbum != null) Library.EVERYTHING else "photos")) { Library.sections("photos", it) }
            1 -> videos.show(Library.source("videos")) { Library.sections("videos", it) }
            else -> albums.fill()
        }
        titles[tab].count = when {
            !Library.loaded -> if (tab == 0 && Library.known > 0) Library.known else -1
            tab == 2 -> albums.count
            else -> current!!.rows.items.size
        }
        Later.tend(this)
    }

    fun sortAlbums() = albums.sortMenu()

    fun sortVideos() = sortMenu("videos") { fill(); videos.to(0) }

    override fun left() = fill()

    override fun onResume() {
        super.onResume()
        if (!ready && mayRead()) build() else if (ready) { fill(); Library.refreshSoon() }
        front = this
        window.decorView.removeCallbacks(look)
        if (ready) window.decorView.postDelayed(look, 4000)
    }

    override fun onPause() {
        super.onPause()
        if (front === this) front = null
        window.decorView.removeCallbacks(look)
    }

    override fun onStop() {
        super.onStop()
        if (ready && Library.loaded) Thumbs.keep(this, photos.opening())
    }

    override fun onDestroy() { Library.ignore(refresh); super.onDestroy() }
}

/** One album, one collection, the trash, or search results. */
class GridActivity : GridScreen() {
    private lateinit var grid: MediaGrid
    private lateinit var key: String
    private lateinit var headline: Headline
    override lateinit var pages: List<Tab>
    override val source get() = key
    private val refresh: () -> Unit = { fill() }
    private var field: EditText? = null
    private var extras: View? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setUp()
        key = savedInstanceState?.getString("source") ?: intent.getStringExtra("source") ?: return finish()
        if (!mayRead()) return finish()
        Library.start()
        grid = MediaGrid(this)
        current = grid
        attach(grid) { key }
        headline = Headline(this, Library.title(key))
        val search = key.startsWith("search:") || key.startsWith(Library.FIND_VIDEOS)
        pages = listOf(Tab(this, grid, if (search) searchBar() else bar(), search))
        grid.emptyText = when (key) {
            "trash" -> "Deleted photos stay here for 30 days before Android removes them"
            "favorites" -> "Open a photo and tap the heart to keep it here"
            "copies" -> "Looking for duplicates"
            "large" -> "No files over 10 MB"
            else -> "Nothing here"
        }
        frame()
        Library.listen(refresh)
        fill()
        if (savedInstanceState == null && !search) grid.deal()
        if (key == "copies") findCopies()
    }

    override fun onSaveInstanceState(outState: Bundle) { super.onSaveInstanceState(outState); outState.putString("source", key) }

    private fun back() = knob(R.drawable.ic_back, "Back") { onBackPressedDispatcher.onBackPressed() }

    private fun bar() = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        val buttons = ArrayList<View>()
        if (key == "trash") buttons += knob(R.drawable.ic_trash, "Empty trash") {
            if (Library.trash.isNotEmpty()) actions.erase(Library.trash) else notice("The trash is empty")
        }
        if (key == "copies") buttons += text("Select extras", 15f, colors.ink, Fonts.bold).apply {
            extras = this
            gravity = Gravity.CENTER; setPadding(dp(20), 0, dp(20), 0); background = ripple(colors.panel, 24)
            layoutParams = LinearLayout.LayoutParams(-2, dp(48))
            setOnClickListener { grid.pick(Library.spares().map { it.id }, true) }
        }
        if (key.startsWith("album:")) buttons += knob(R.drawable.ic_sort, "Sort") { sortMenu(key) { fill(); grid.to(0) } }
        if (key.startsWith("album:")) buttons += knob(R.drawable.ic_menu, "Album options") {
            Library.albums.firstOrNull { "album:${it.id}" == key }?.let { albumMenu(it) }
        }
        val line = heading(Space(context), *buttons.toTypedArray())
        line.addView(back(), 0)
        line.setPadding(dp(14), dp(8), dp(14), 0)
        line.getChildAt(1).layoutParams = LinearLayout.LayoutParams(0, 1, 1f)
        addView(line, LinearLayout.LayoutParams(-1, -2))
        addView(headline, LinearLayout.LayoutParams(-1, dp(82)).apply { marginEnd = dp(18); bottomMargin = dp(4) })
    }

    private fun searchBar(): View {
        val start = if (key.startsWith(Library.FIND_VIDEOS)) Library.FIND_VIDEOS else "search:"
        val (pill, f) = searchPill(if (start == "search:") "Name, album, video, march 2025" else "Video name", key.removePrefix(start)) {
            key = start + it; fill(); grid.to(0)
        }
        field = f
        grid.onScroll = { if (grid.held && f.hasFocus()) hideKeyboard(f) }
        f.requestFocus()
        window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE)
        return LinearLayout(this).apply {
            addView(row(back(), pill).apply {
                setPadding(dp(14), dp(8), dp(14), dp(10))
                pill.layoutParams = LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = dp(8) }
            }, LinearLayout.LayoutParams(-1, -2))
        }
    }

    private fun findCopies() = Library.findCopies({ i, n ->
        grid.emptyText = "Looking for duplicates\nChecked $i of $n possible matches"; fill()
    }) { grid.emptyText = "No duplicates found"; fill() }

    private fun fill() {
        if (key.startsWith("search:")) grid.emptyText = if (key.length > 7) "Nothing matches \"${key.substring(7)}\"" else ""
        if (key.startsWith(Library.FIND_VIDEOS)) key.removePrefix(Library.FIND_VIDEOS).let { grid.emptyText = if (it.isBlank()) "No videos here yet" else "No video name has \"$it\"" }
        val items = Library.source(key)
        if (key.startsWith("album:") && items.isEmpty() && Library.loaded && Library.albums.none { "album:${it.id}" == key }) return finish()
        grid.show(items) { Library.sections(key, it) }
        extras?.visibility = if (items.isEmpty()) View.GONE else View.VISIBLE
        headline.title = Library.title(key); headline.count = if (Library.loaded) items.size else -1
    }

    override fun onDestroy() { Library.ignore(refresh); super.onDestroy() }
}

private fun Screen.sortMenu(key: String, sorted: () -> Unit) {
    val s = Sheet(this, "Sort")
    Sort.entries.forEach { o -> s.item(o.label, on = Prefs.sort(key) == o) { Prefs.sort(key, o); sorted() } }
    s.show()
}

fun Screen.albumMenu(a: Album) {
    val s = Sheet(this, a.name)
    fun flip(set: String) { Prefs.toggle(set, a.id); Library.changed() }
    val pinned = Prefs.has("pinned", a.id)
    val hidden = Prefs.has("hidden", a.id)
    s.item(if (pinned) "Unpin" else "Pin to top", R.drawable.ic_pin) { flip("pinned") }
    if (actions.canRename(a)) s.item("Rename", R.drawable.ic_edit) { actions.renameAlbum(a) }
    s.item("Change cover", R.drawable.ic_albums) { changeCover(a) }
    s.item("Card color", R.drawable.ic_color) { cardColor(a) }
    if (!hidden) Prefs.has("quiet", a.id).let { quiet ->
        s.item(if (quiet) "Show in Photos and Videos" else "Keep out of Photos and Videos", R.drawable.ic_photos, if (quiet) null else "It stays in Albums") { flip("quiet") }
    }
    s.item(if (hidden) "Unhide album" else "Hide album", R.drawable.ic_hide, if (hidden) null else "Hides it in this app only. Find it under Hidden in Albums.") { flip("hidden") }
    s.item("Clean up", R.drawable.ic_clean, "Swipe through it to delete or keep") { cleanUp("album:${a.id}") }
    s.item("Delete album", R.drawable.ic_trash, "${Actions.count(a.items.size)}, ${bytes(a.bytes)}") {
        ask("Delete ${a.name}?", "All ${Actions.count(a.items.size)} go to the trash, where you can still restore them.", "Delete") { actions.trash(a.items) }
    }
    s.show()
}
