package space.vortexmc.sleeve

import android.widget.TextView
import android.view.Gravity
import android.Manifest
import android.annotation.SuppressLint
import android.content.ClipData
import android.content.ClipboardManager
import android.widget.Toast
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.content.res.Configuration
import android.hardware.biometrics.BiometricManager
import android.hardware.biometrics.BiometricManager.Authenticators.BIOMETRIC_STRONG
import android.hardware.biometrics.BiometricPrompt
import android.net.Uri
import android.os.Bundle
import android.os.CancellationSignal
import android.provider.Settings
import android.view.HapticFeedbackConstants
import android.view.KeyEvent
import android.view.View
import android.text.TextUtils
import android.widget.HorizontalScrollView
import android.widget.EditText
import android.widget.FrameLayout
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.LinearLayout
import android.widget.Space
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts.RequestPermission
import androidx.lifecycle.Lifecycle
import java.util.Locale
import javax.crypto.Cipher

/** The locked album: first the gate, and behind it a grid like any other. Photos on their way in go through here too. */
class LockedActivity : GridScreen() {
    /** Photos another screen wants to move in. It gets [done] when they are gone from there. */
    class Intake(val from: Screen, val items: List<Media>, val fresh: List<Incoming> = emptyList(), val ended: ((String?) -> Unit)? = null, val done: () -> Unit) {
        val size get() = items.size + fresh.size
    }

    private lateinit var grid: MediaGrid
    private lateinit var headline: Headline
    private lateinit var gate: Gate
    override lateinit var pages: List<Tab>
    override val source get() = Locked.KEY
    private var coming: Intake? = null
    /** What is typed in the video search, or null while there is no search. */
    override var finding: String? = null
        private set(v) { field = v; searching.isEnabled = v != null }
    private val searching = object : OnBackPressedCallback(false) { override fun handleOnBackPressed() = endSearch() }
    private lateinit var topRow: View
    private lateinit var searchRow: View
    private lateinit var searchField: EditText
    private val refresh: () -> Unit = { fill() }
    /** One step back inside the gate. */
    private var step: (() -> Unit)? = null
        set(v) { field = v; stepping.isEnabled = v != null }
    private val stepping = object : OnBackPressedCallback(false) { override fun handleOnBackPressed() { step?.invoke() } }
    private val allow = registerForActivityResult(RequestPermission()) { if (Locked.open) bring() }
    /** The progress is shown as a notification. The work goes on without one if the answer is no. */
    private val allowNotice = registerForActivityResult(RequestPermission()) { if (Locked.open) startProtecting() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setUp()
        coming = intake.also { intake = null }
        if (intent.hasExtra("intake") && coming == null) return finish()
        Locked.guard(this, ::locked)
        if (mayRead()) Library.start()
        grid = MediaGrid(this).apply { emptyText = "Nothing here yet\nSelect photos anywhere and choose Move to Locked" }
        current = grid
        attach(grid) { source }
        headline = Headline(this, "Locked")
        pages = listOf(Tab(this, grid, LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            topRow = heading(Space(context), knob(R.drawable.ic_find_video, "Search videos") { startSearch() }, knob(R.drawable.ic_sort, "Sort") { sortMenu() }, knob(R.drawable.ic_menu, "Options") { options() }).apply {
                addView(knob(R.drawable.ic_back, "Back") { onBackPressedDispatcher.onBackPressed() }, 0)
                setPadding(dp(14), dp(8), dp(14), 0)
                getChildAt(1).layoutParams = LinearLayout.LayoutParams(0, 1, 1f)
            }
            addView(topRow, LinearLayout.LayoutParams(-1, -2))
            searchRow = searchBar()
            addView(searchRow, LinearLayout.LayoutParams(-1, -2))
            addView(headline, LinearLayout.LayoutParams(-1, dp(82)).apply { marginEnd = dp(18); bottomMargin = dp(4) })
            addView(chipBars(), LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(4) })
            addView(shieldBar(), LinearLayout.LayoutParams(-1, -2).apply { marginStart = dp(14); marginEnd = dp(14); bottomMargin = dp(8) })
        }))
        onBackPressedDispatcher.addCallback(this, narrowed)
        // Before frame(), so that "back" stops selecting first and closes the search after that.
        onBackPressedDispatcher.addCallback(this, searching)
        frame()
        gate = Gate(this) { onBackPressedDispatcher.onBackPressed() }.apply { elevation = dp(20).toFloat() }
        root.addView(gate, FrameLayout.LayoutParams(-1, -1))
        onBackPressedDispatcher.addCallback(this, stepping)
        Library.listen(refresh)
        if (Locked.open) opened() else { close(); if (Locked.ready) enter() else introduce() }
    }

    private fun searchBar(): View {
        val (pill, f) = searchPill("Video name", "") { if (finding != null) { finding = it; fill(); grid.to(0) } }
        // A name from in here isn't for the keyboard to remember.
        f.imeOptions = f.imeOptions or EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
        f.isSaveEnabled = false
        f.importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO
        searchField = f
        return row(knob(R.drawable.ic_back, "Close search") { endSearch() }, pill).apply {
            setPadding(dp(14), dp(8), dp(14), dp(10))
            pill.layoutParams = LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = dp(8) }
            visibility = View.GONE
        }
    }

    private fun startSearch() {
        grid.stopPicking()
        finding = ""
        narrowed.isEnabled = false
        topRow.visibility = View.GONE; headline.visibility = View.GONE; searchRow.visibility = View.VISIBLE
        fill(); grid.to(0)
        searchField.requestFocus()
        searchField.post { getSystemService(InputMethodManager::class.java).showSoftInput(searchField, 0) }
    }

    private fun endSearch(refill: Boolean = true) {
        if (finding == null) return
        finding = null
        searchField.setText("")
        hideKeyboard(searchField)
        searchRow.visibility = View.GONE; topRow.visibility = View.VISIBLE; headline.visibility = View.VISIBLE
        if (refill) { fill(); grid.to(0) }
    }

    private fun close() { gate.visibility = View.VISIBLE; pages[0].visibility = View.INVISIBLE }

    /** The app left the screen. What is behind the gate is cleared, not only covered. */
    private fun locked() {
        closeDialog()
        grid.stopPicking()
        endSearch(refill = false)
        grid.show(emptyList()) { Sections.DAY }
        headline.count = -1; headline.title = "Locked"
        chips.visibility = View.GONE; filters.removeAllViews(); albumChips.removeAllViews(); chipsFor = null
        narrowed.isEnabled = false
        val moving = coming != null
        if (moving) coming?.ended?.invoke("Moving stopped because you left the app. Open Locked to see what is there.")
        coming = null
        close()
        // On the way out nothing is asked: a finger is only wanted when the album is opened.
        if (isFinishing) return gate.rest("Locked", "")
        enter(if (moving) "Moving stopped because you left the app. Enter your ${name()} to see what is here." else null)
    }

    private fun opened() {
        step = null
        gate.performHapticFeedback(HapticFeedbackConstants.CONFIRM)
        if (coming != null) return bring()
        pages[0].visibility = View.VISIBLE
        gate.visibility = View.GONE
        gate.rest("", "")
        fill()
        resumeProtecting()
        when {
            wantKeep -> { wantKeep = false; if (!Locked.kept) explainKeep() }
            Locked.newHelp -> notice("If you forget your ${name()}, the owner of this app can now help", "More") { explainHelp() }
            !Locked.kept && !Locked.place.offered() -> notice("Removing Sleeve would delete these", "Keep them") { explainKeep() }
        }
    }

    // Filters and albums

    private lateinit var chips: LinearLayout
    private lateinit var filters: LinearLayout
    private lateinit var albumChips: LinearLayout
    /** What the chips were last made from. */
    private var chipsFor: Any? = null
    /** "Back" shows everything again before it leaves. */
    private val narrowed = object : OnBackPressedCallback(false) { override fun handleOnBackPressed() = narrow(Locked.Only.ALL, null) }

    private fun chipBars(): View {
        fun line(into: LinearLayout) = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false; clipToPadding = false
            setPadding(dp(14), 0, dp(14), 0)
            addView(into)
        }
        filters = LinearLayout(this); albumChips = LinearLayout(this)
        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; visibility = View.GONE
            addView(line(filters)); addView(line(albumChips))
        }.also { chips = it }
    }

    private fun chip(label: String, on: Boolean, tap: () -> Unit) = text(label, 14f, if (on) colors.onPicked else colors.ink, Fonts.bold).apply {
        gravity = Gravity.CENTER; minHeight = dp(40); setPadding(dp(16), 0, dp(16), 0); isSingleLine = true
        maxWidth = dp(220); ellipsize = TextUtils.TruncateAt.END
        background = ripple(if (on) colors.picked else colors.panel, 20); isFocusable = true; isSelected = on
        setOnClickListener { tap() }
        layoutParams = LinearLayout.LayoutParams(-2, dp(40)).apply { marginEnd = dp(8); topMargin = dp(4); bottomMargin = dp(4) }
    }

    private fun showChips() {
        val albums = Locked.albums
        chips.visibility = if (Locked.items.isEmpty() && albums.isEmpty()) View.GONE else View.VISIBLE
        val now = Triple(Locked.only, Locked.album, albums)
        if (now == chipsFor) return
        chipsFor = now
        filters.removeAllViews(); albumChips.removeAllViews()
        // Without albums, "No album" would be the same as "All".
        for (o in Locked.Only.entries.filter { it != Locked.Only.NO_ALBUM || albums.isNotEmpty() }) filters.addView(chip(o.label, o == Locked.only && (o != Locked.Only.ALL || Locked.album == null)) {
            // "All" is the way out of an album too. The others look inside it.
            narrow(o, if (o == Locked.Only.ALL || o == Locked.Only.NO_ALBUM) null else Locked.album)
        })
        for (a in albums) {
            val on = a.id == Locked.album
            albumChips.addView(chip(if (on) "${a.name}  \u22ef" else a.name, on) { if (on) albumOptions(a) else narrow(Locked.Only.ALL, a.id) }.apply {
                contentDescription = if (on) "Album ${a.name}, options" else "Album ${a.name}"
                setOnLongClickListener { albumOptions(a); true }
            })
        }
        albumChips.addView(chip("+ New album", false) {
            askName("New album", "", "Make") { name ->
                var id: String? = null
                Locked.edit({ id = it.newAlbum(name) }) { ok -> if (ok) narrow(Locked.Only.ALL, id) else notice("That couldn't be saved. Try again.") }
            }
        })
    }

    private fun narrow(only: Locked.Only, album: String?) {
        grid.stopPicking()
        Locked.only = only; Locked.album = album
        fill(); grid.to(0)
    }

    private fun sortMenu() {
        val s = Sheet(this, "Sort")
        Locked.Order.entries.forEach { o -> s.item(o.label, on = Locked.order == o) { Locked.order = o; grid.stopPicking(); fill(); grid.to(0) } }
        s.show()
    }

    private fun albumOptions(a: LockedAlbum) = Sheet(this, a.name).apply {
        item("Rename", R.drawable.ic_text) { askName("Rename album", a.name, "Rename") { name -> Locked.edit({ it.renameAlbum(a.id, name) }) } }
        item("Delete album", R.drawable.ic_trash, "What is in it stays in Locked") { Locked.edit({ it.dropAlbum(a.id) }) }
    }.show()

    // Full protection for what was locked instantly

    private lateinit var shieldText: TextView
    private lateinit var shieldButton: TextView
    private lateinit var shieldRow: View

    private fun shieldBar(): View {
        shieldText = text("", 13f, colors.ink).apply { setPadding(0, dp(10), dp(8), dp(10)) }
        shieldButton = text("", 14f, colors.onPicked, Fonts.bold).apply {
            gravity = Gravity.CENTER; minHeight = dp(48); setPadding(dp(16), 0, dp(16), 0); background = ripple(colors.picked, 20); isFocusable = true
            setOnClickListener { if (Locked.protecting != null) Locked.stopProtecting(true) else protect() }
        }
        return row(shieldText, shieldButton).apply {
            background = shape(colors.panel, 24); setPadding(dp(18), dp(4), dp(6), dp(4)); visibility = View.GONE
        }.also { shieldText.layoutParams = LinearLayout.LayoutParams(0, -2, 1f); shieldRow = it }
    }

    private fun protect() {
        if (Locked.free() < Locked.needed()) return notice("Not enough free space. This needs ${bytes(Locked.needed())} free.")
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) allowNotice.launch(Manifest.permission.POST_NOTIFICATIONS)
        else startProtecting()
    }

    private fun startProtecting() {
        Locked.protect(::protected)
        showShield()
        if (Locked.protecting != null) notice("You can leave Sleeve. It carries on by itself.")
    }

    private fun protected(said: String?) {
        if (isDestroyed || !Locked.open) return
        showShield()
        if (said != null) notice(said)
    }

    /** After opening: the screen follows work that is going on, and work that was cut off starts again. */
    private fun resumeProtecting() {
        val p = Locked.protecting
        if (p != null) p.ended = ::protected
        else if (Locked.protectAsked && Locked.free() >= Locked.needed()) Locked.protect(::protected)
        showShield()
    }

    private val watchShield = Runnable { showShield() }

    @SuppressLint("SetTextI18n")
    private fun showShield() {
        shieldRow.removeCallbacks(watchShield)
        val p = Locked.protecting
        val light = Locked.items.filter { it.light }
        shieldRow.visibility = if (Locked.open && (p != null || light.isNotEmpty())) View.VISIBLE else View.GONE
        if (p != null) {
            shieldText.text = "Protecting ${p.at} of ${p.of}, ${p.percent}%. You can leave."
            shieldButton.text = "Stop"
            shieldRow.postDelayed(watchShield, 300)
        } else if (light.isNotEmpty()) {
            shieldText.text = "${if (light.size == 1) "1 video has" else "${light.size} videos have"} light protection. Full needs up to ${bytes(light.maxOf { it.size })} free."
            shieldButton.text = "Increase protection"
        }
    }

    // Staying after reinstalling

    private var wantKeep = false
    /** Sent to Android's settings to find an album from before. */
    private var seeking = false

    private fun askAccess() {
        val to = Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:$packageName"))
        try { startActivity(to) } catch (e: Exception) { notice("Open Android's settings, find \"All files access\" and turn it on for Sleeve") }
    }

    /** "I had a locked album before", on a new install. */
    private fun seek() {
        if (!Locked.allowed()) { seeking = true; return askAccess() }
        seeking = false
        if (Locked.ready) enter() else notice("No locked album was found in ${LockedPlace.FOLDER}")
    }

    private fun explainKeep() = Sheet(this, "Keep after reinstalling").apply {
        say("Removing Sleeve normally deletes the locked photos. With this on, they stay on the phone in ${LockedPlace.FOLDER}, still encrypted. After installing again, open Locked, tap \"I had a locked album before\" and enter your ${name()}.")
        say("The cost: whoever copies that folder can try ${name()}s on a computer. A 6-digit PIN can be guessed that way in hours or days. A password of a few random words is far safer. A file manager can also delete the folder, and the photos with it.")
        if (Locked.keys.helped) say("A code from the owner of this app would open a copy of the folder too, on any phone.")
        if (!Locked.allowed()) say("Android will ask you to turn on \"All files access\" for Sleeve.")
        item("Keep them", R.drawable.ic_lock) { keep() }
        if (!Locked.keys.words) item("Choose a password first", R.drawable.ic_edit, "Safer than a PIN") { change() }
    }.show()

    private fun keep() {
        if (!Locked.allowed()) { wantKeep = true; return askAccess() }
        val back = { step = null; pages[0].visibility = View.VISIBLE; gate.visibility = View.GONE }
        close()
        step = back
        val words = Locked.keys.words
        gate.ask("Locked", "Enter your ${name()} to keep these.", words, emptyList()) { pin ->
            if (!LockedKeys.longEnough(pin.size, words)) {
                pin.fill('\u0000'); back()
                return@ask notice(if (words) "Change to a password of 8 characters or more first" else "Change to a PIN of 6 digits or more first", "Change") { change() }
            }
            gate.enable(false); gate.say("Checking")
            Locked.prepareKeep(pin) { r ->
                if (isDestroyed || !Locked.open) return@prepareKeep
                when (r) {
                    Locked.Keep.READY -> { back(); relocate(true) }
                    Locked.Keep.WRONG -> { gate.enable(true); gate.fail("That's not it. Try again.") }
                    Locked.Keep.WAIT -> { back(); notice("Too many wrong tries. Try again later.") }
                    Locked.Keep.OTHER -> { back(); notice("There is another locked album from before on this phone. See Options.") }
                    Locked.Keep.BROKEN -> { back(); notice("That didn't work. Nothing was moved.") }
                }
            }
        }
    }

    private fun relocate(keep: Boolean) {
        val need = Locked.place.size(keep)
        if (keep && Locked.place.free() < need + SPARE) return run { Locked.unprepare() }.also { notice("Not enough free space. This needs ${bytes(need + SPARE)} for a moment.") }
        work(if (keep) "Keeping your album" else "Moving back into Sleeve", need, { _, tick -> Locked.relocate(keep, tick) }) { (store, moved) ->
            Locked.replace(store)
            if (Locked.open) notice(when {
                !moved -> "That didn't finish. Your photos are where they were."
                keep -> "These now stay if Sleeve is removed"
                else -> "Removing Sleeve deletes these again"
            })
        }
    }

    private fun explainKept() = Sheet(this, "Stays after reinstalling").apply {
        say("The encrypted files are in ${LockedPlace.FOLDER}. Don't delete that folder: the photos are only there.")
        item("Keep inside Sleeve again", R.drawable.ic_hide, "Safer, but removing Sleeve deletes them") { relocate(false) }
    }.show()

    private fun openOlder() {
        if (Locked.items.isNotEmpty()) return notice("Move these photos out first. Then the older album can be opened.")
        ask("Open the album from before?", "This empty one is replaced by it. Enter the older album's PIN or password.", "Open") {
            Locked.stopProtecting(true)
            Locked.lock()
            Locked.worker.execute {
                try { Locked.place.dropHome() } catch (e: Exception) { Locked.warn("Making way for the older album failed", e) }
                runOnUiThread { if (!isDestroyed) enter() }
            }
        }
    }

    private fun fill() {
        if (!Locked.open || coming != null) return
        val asked = finding
        if (Locked.albums.none { it.id == Locked.album }) Locked.album = null
        if (Locked.only == Locked.Only.NO_ALBUM && Locked.albums.isEmpty()) Locked.only = Locked.Only.ALL
        val album = Locked.albums.firstOrNull { it.id == Locked.album }
        val list = Locked.shown()
        val all = Locked.only == Locked.Only.ALL && album == null
        grid.emptyText = when {
            asked != null && !all -> if (asked.isBlank()) "No videos here\nClose the search and tap All to see everything" else "No video here has \"$asked\"\nTap All to search everything"
            asked != null -> if (asked.isBlank()) "No videos in here" else "No video name has \"$asked\""
            Locked.items.isEmpty() && album == null -> "Nothing here yet\nSelect photos anywhere and choose Move to Locked"
            album != null && Locked.only == Locked.Only.ALL -> "Nothing in this album yet\nTap All, select photos and choose Album"
            else -> "Nothing here fits\nTap All to see everything"
        }
        grid.show(if (asked == null) list else Search.videos(asked, list)) { Library.sections(source, it) }
        headline.title = album?.name ?: "Locked"
        headline.count = list.size
        narrowed.isEnabled = !all && asked == null
        showChips()
        showShield()
    }

    // Finishing comes first, so that locking knows the screen is leaving.
    override fun finish() {
        // Left with files still waiting, say on the back arrow at the PIN.
        coming?.ended?.invoke(STAYED_PUT)
        coming = null
        super.finish(); Locked.lock()
    }

    override fun onDestroy() {
        // The question lies on top of this screen and goes with it.
        if (isFinishing) Locked.asking = false
        Library.ignore(refresh); super.onDestroy()
    }

    override fun onConfigurationChanged(c: Configuration) {
        super.onConfigurationChanged(c)
        if (!::gate.isInitialized) return
        gate.arrange()
        root.findViewWithTag<View>("dock").run { layoutParams = layoutParams.apply { width = minOf(resources.displayMetrics.widthPixels - dp(24), dp(480)) } }
    }

    override fun onKeyDown(code: Int, e: KeyEvent) = ::gate.isInitialized && gate.isShown && gate.key(code) || super.onKeyDown(code, e)

    // The first time

    private fun introduce() {
        step = null
        gate.explain("Locked", listOf(
            R.drawable.ic_hide to "Photos you move here leave the gallery. Other apps can't see them.",
            R.drawable.ic_lock to "They are kept only inside this app on this phone, not in any backup. You can choose later to keep them after reinstalling.",
        ) + (if (LockedKeys.owner == null) listOf(R.drawable.ic_trash to "If this app is deleted with its data, or you forget the PIN, they are gone. Nobody can bring them back.")
        else listOf(
            R.drawable.ic_trash to "If this app is deleted with its data, they are gone. Nobody can bring them back.",
            R.drawable.ic_unlock to "If you forget the PIN, the owner of this app can help you unlock the album. They can't see your photos.",
        )), "Choose a PIN", listOf("I had a locked album before" to ::seek)) { choose(false, ::introduce, ::create) }
    }

    private fun create(pin: CharArray, letters: Boolean) {
        step = null
        gate.enable(false); gate.say("Setting up")
        Locked.setUp(pin, letters) { a ->
            if (isDestroyed) return@setUp
            if (a == Locked.Answer.OPEN) opened() else { introduce(); notice("Setting up didn't work. Nothing was changed.") }
        }
    }

    /** Twice, so a slip can't lock anyone out. */
    private fun choose(letters: Boolean, back: () -> Unit, error: String? = null, then: (CharArray, Boolean) -> Unit) {
        step = back
        gate.ask(if (letters) "Choose a password" else "Choose a PIN", if (letters) "At least 4 characters. Longer is safer." else "At least 4 digits. 6 or more is safer.", letters,
            listOf((if (letters) "Use a PIN" else "Use a password") to { choose(!letters, back, null, then) })) { first ->
            if (Locked.kept && !LockedKeys.longEnough(first.size, letters)) {
                first.fill('\u0000')
                return@ask choose(letters, back, "This album stays after reinstalling, so use at least ${if (letters) "8 characters" else "6 digits"}.", then)
            }
            step = { first.fill('\u0000'); choose(letters, back, null, then) }
            gate.ask("Type it again", if (LockedKeys.owner == null) "Make sure you'll remember it. It can't be reset." else "Make sure you'll remember it.", letters, emptyList()) { again ->
                val same = first.contentEquals(again)
                first.fill('\u0000')
                if (same) then(again, letters) else { again.fill('\u0000'); choose(letters, back, "Those were different. Start again.", then) }
            }
        }
        if (error != null) gate.fail(error)
    }

    private fun choose(letters: Boolean, back: () -> Unit, then: (CharArray, Boolean) -> Unit) = choose(letters, back, null, then)

    // Every other time

    private fun name() = if (Locked.keys.words) "password" else "PIN"

    private fun enter(message: String? = null) {
        step = null
        when (Locked.place.at()) {
            LockedPlace.At.BLOCKED -> return gate.explain("Locked", listOf(
                R.drawable.ic_lock to "Your locked photos are in ${LockedPlace.FOLDER}. Sleeve needs \"All files access\" to open them.",
            ), "Allow access") { askAccess() }
            LockedPlace.At.GONE -> return gate.explain("Locked", listOf(
                R.drawable.ic_trash to "The folder ${LockedPlace.FOLDER} is gone, and the locked photos were in it. If you moved it, put it back and open Locked again.",
            ), "Start a new album") { Locked.stopProtecting(true); Locked.place.forget(); introduce() }
            else -> {}
        }
        prove(message ?: if (coming != null) "Enter your ${name()} to move ${if (coming!!.size == 1) "this" else "these ${coming!!.size}"} here." else "Enter your ${name()}.", Locked.keys.touch, Locked::unlock) { opened() }
        offer = Locked.keys.touch
        if (lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) offerTouch()
    }

    /** Asking for a finger right away only works while this screen is in front. */
    private var offer = false
    private fun offerTouch() { if (offer) { offer = false; touch() } }
    override fun onResume() {
        super.onResume()
        offerTouch()
        if (Locked.open || !::gate.isInitialized) return
        if (seeking && Locked.allowed()) seek()
        else if (blocked && Locked.place.at() != LockedPlace.At.BLOCKED) enter()
        blocked = Locked.place.at() == LockedPlace.At.BLOCKED
    }
    private var blocked = false

    /** Asks for the PIN until it is right. */
    private fun prove(text: String, touch: Boolean, check: (CharArray, (Locked.Answer) -> Unit) -> Unit, then: () -> Unit) {
        val forgot = "Forgot your ${name()}?" to ::forgot
        gate.ask("Locked", text, Locked.keys.words, if (touch) listOf(forgot, "Use fingerprint or face" to ::touch) else listOf(forgot)) { pin ->
            gate.enable(false); gate.say("Checking")
            check(pin) { a ->
                if (isDestroyed) return@check
                when (a) {
                    Locked.Answer.OPEN -> then()
                    Locked.Answer.WRONG -> { gate.enable(true); gate.fail("That's not it. Try again.") }
                    Locked.Answer.WAIT -> { gate.fail(""); hold(text) }
                    Locked.Answer.BROKEN -> { gate.enable(true); gate.fail("The phone's key storage didn't answer. Your photos are still here. Restart the phone and try again.") }
                }
            }
        }
        if (Locked.wait() > 0) hold(text)
    }

    // Forgotten

    private fun Sheet.say(t: String) = list.addView(text(t, 17f, colors.ink).apply { setPadding(dp(24), dp(6), dp(24), dp(16)); setLineSpacing(0f, 1.3f) })

    private fun forgot() {
        if (!Locked.keys.helped) return Sheet(this).apply {
            say("Only your ${name()} opens this album. Take your time. Wrong tries never delete anything.")
            startOver()
        }.show()
        Sheet(this, "Forgot your ${name()}?").apply {
            say("The owner of this app can help. Send them a request, and they send you a code that works once, only on this phone. They can't see your photos.")
            item("Send a request", R.drawable.ic_send) { request() }
            item("Ask on GitHub", R.drawable.ic_note, "Copies the request, to paste in an issue for ${Owner.PAGE.substringAfterLast("/")}") { askOnGitHub() }
            item("Enter the code", R.drawable.ic_unlock, "When you have an answer") { redeem() }
            startOver()
        }.show()
    }

    /** A kept album comes back with every install, so there has to be a way past it. */
    private fun Sheet.startOver() {
        if (Locked.place.at() != LockedPlace.At.AWAY) return
        item("Start a new album", R.drawable.ic_plus, "The old one stays on the phone, still locked") {
            ask("Start a new album?", "The old folder is renamed with \"(old)\" at the end. Nothing is deleted, and it stays locked.", "Start") {
                try { Locked.stopProtecting(true); Locked.place.setAside(); introduce() } catch (e: Exception) { Locked.warn("Setting the old album aside failed", e); notice("That didn't work. Nothing was changed.") }
            }
        }
    }

    /** The request and the code are safe in a public place: the code can only be read by the phone that asked. */
    private fun contact() = try { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(Owner.PAGE))) } catch (e: Exception) { notice("You can find them at ${Owner.PAGE.substringAfter("//")}") }

    private fun askOnGitHub() = Locked.request { t ->
        if (isDestroyed) return@request
        if (t == null) return@request notice("The request couldn't be made. Restart the phone and try again.")
        getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("Sleeve", words(t)))
        Toast.makeText(this, "Your request is copied. Paste it in an issue.", Toast.LENGTH_LONG).show()
        contact()
    }

    /** The same, for someone who hasn't forgotten anything. */
    private fun explainHelp() = Sheet(this, "If you forget your ${name()}").apply {
        say("The owner of this app can help you unlock this album. Tap \"Forgot your ${name()}?\" where you enter it, and send them a request. They send you a code that works once, only on this phone. They can't see your photos.")
        say(if (Locked.kept) "This album stays when Sleeve is removed. The owner can still help afterwards." else "If the app is deleted with its data, nobody can bring the photos back.")
        item("Find the owner on GitHub", R.drawable.ic_note, Owner.PAGE.substringAfter("//")) { contact() }
    }.show()

    private fun words(request: String) = "I forgot the ${name()} of my locked album in Sleeve. Please help me unlock it.\n\n$request"

    private fun request() = Locked.request { t ->
        if (isDestroyed) return@request
        if (t == null) return@request notice("The request couldn't be made. Restart the phone and try again.")
        startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, words(t)), "Send to the owner of Sleeve"))
    }

    private fun redeem() {
        // A wait after wrong tries is about the PIN. It goes on when the user comes back to that.
        gate.removeCallbacks(count)
        step = { enter() }
        gate.ask("Unlock code", "Type or paste the code from the owner of the app.", true, listOf("Send a request" to ::request), code = true) { typed ->
            val code = String(typed)
            gate.enable(false); gate.say("Checking")
            Locked.answer(code) { a ->
                if (isDestroyed) return@answer
                gate.enable(true)
                when (a) {
                    Locked.Answer.OPEN -> choose(Locked.keys.words, { enter() }) { pin, letters ->
                        step = null
                        gate.enable(false); gate.say("Opening")
                        Locked.renew(code, pin, letters) { r -> if (!isDestroyed) { if (r == Locked.Answer.OPEN) opened() else enter("That didn't work. Your photos are still here. Enter your new ${name()}, or the code again.") } }
                    }
                    Locked.Answer.BROKEN -> gate.fail("The phone's key storage didn't answer. Your photos are still here. Restart the phone and try again.")
                    else -> gate.fail("That code doesn't fit the last request from this phone. Check it, or send a new request.")
                }
            }
        }
    }

    private val count = object : Runnable {
        var text = ""
        override fun run() {
            val ms = Locked.wait()
            if (isDestroyed || !gate.isShown) return
            if (ms <= 0) { gate.enable(true); gate.say(text) } else {
                val s = (ms + 999) / 1000
                gate.enable(false)
                gate.say("Too many wrong tries. Try again in " + String.format(Locale.US, "%d:%02d", s / 60, s % 60))
                gate.postDelayed(this, 500)
            }
        }
    }
    private fun hold(text: String) { count.text = text; gate.removeCallbacks(count); count.run() }

    // Fingerprint or face

    private fun prompt(title: String, no: String, cipher: Cipher, then: (Cipher) -> Unit) =
        BiometricPrompt.Builder(this).setTitle(title).setAllowedAuthenticators(BIOMETRIC_STRONG).setNegativeButton(no, mainExecutor) { _, _ -> }.build()
            .authenticate(BiometricPrompt.CryptoObject(cipher), CancellationSignal(), mainExecutor, object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(r: BiometricPrompt.AuthenticationResult) { r.cryptoObject?.cipher?.let(then) }
            })

    private fun touch() {
        val c = try { Locked.keys.touchCipher() } catch (e: Exception) {
            // Android throws this key away when fingerprints or faces are added.
            Locked.warn("The fingerprint key can't be used", e)
            return gate.fail("Fingerprints or faces on this phone have changed. Enter your ${name()}, then turn this on again.")
        }
        prompt("Unlock Locked", "Use ${name()}", c) { Locked.unlock(it) { a -> if (a == Locked.Answer.OPEN) opened() else if (!isDestroyed) gate.fail("That didn't work. Enter your ${name()}.") } }
    }

    @SuppressLint("SwitchIntDef")
    private fun options() {
        val s = Sheet(this, "Locked")
        s.item("Change ${name()}", R.drawable.ic_edit) { change() }
        val has = getSystemService(BiometricManager::class.java).canAuthenticate(BIOMETRIC_STRONG)
        if (has != BiometricManager.BIOMETRIC_ERROR_NO_HARDWARE) s.item(
            "Unlock with fingerprint or face", R.drawable.ic_unlock,
            if (has == BiometricManager.BIOMETRIC_ERROR_NONE_ENROLLED) "Add one in the phone's settings first" else "Your ${name()} keeps working. Anyone whose finger or face opens this phone can open this album too.",
            Locked.keys.touch,
        ) {
            if (Locked.keys.touch) Locked.change({ k, _ -> k.dropTouch() }) { ok -> notice(if (ok) "Only your ${name()} unlocks this now" else "That didn't work") }
            else try {
                prompt("Turn on unlocking", "Cancel", Locked.keys.newTouchCipher()) { c -> Locked.change({ k, r -> k.addTouch(r, c) }) { ok -> notice(if (ok) "Turned on" else "That didn't work") } }
            } catch (e: Exception) { Locked.warn("Making the fingerprint key failed", e); notice("Add a fingerprint or face in the phone's settings first") }
        }
        if (Locked.kept) s.item("Stays after reinstalling", R.drawable.ic_info) { explainKept() }
        else s.item("Keep after reinstalling", R.drawable.ic_info, "The locked photos stay if Sleeve is removed") { explainKeep() }
        if (!Locked.kept && Locked.allowed() && Locked.place.other(Locked.keys.album)) s.item("Open the album from before", R.drawable.ic_albums) { openOlder() }
        if (Locked.keys.helped) s.item("If you forget your ${name()}", R.drawable.ic_info) { explainHelp() }
        s.show()
    }

    private fun change() {
        val back = { step = null; pages[0].visibility = View.VISIBLE; gate.visibility = View.GONE }
        close()
        step = back
        prove("Enter your ${name()} first.", false, Locked::confirm) {
            choose(Locked.keys.words, back) { pin, letters ->
                step = null
                gate.enable(false); gate.say("Changing it")
                Locked.change({ k, r -> try { k.change(r, pin, letters) } finally { pin.fill('\u0000') } }) { ok ->
                    if (isDestroyed || !Locked.open) return@change
                    back(); notice(if (ok) "Your ${name()} was changed" else "That didn't work. The old one still counts.")
                }
            }
        }
    }

    // Moving in

    /** [moved] are gone from the gallery. [waiting] are copied, but Android has to be asked about their originals. */
    private class Made(val moved: List<Entry>, val waiting: List<Entry>, val note: String?, val how: String?)

    private fun bring() {
        val c = coming ?: return
        gate.rest("Locked", "Moving in. Keep the app open until this is done.")
        val list = c.items.distinctBy { it.id }
        if (list.isNotEmpty() && !PhoneGallery(this).whole) {
            if (asked) return leave("Allow access to photo locations first. Without it a photo would lose its location.")
            asked = true
            return allow.launch(Manifest.permission.ACCESS_MEDIA_LOCATION)
        }
        if (list.isEmpty() && c.fresh.isEmpty()) return leave(STAYED)
        // One at a time only needs room for the file that is being moved.
        val least = (list.map { room(it) } + c.fresh.map { maxOf(it.size, 0) }).min() + SPARE
        if (Locked.free() < least) return leave("Not enough free space. Moving needs ${bytes(least)} free.")
        // Files that are not in the gallery have no originals to ask about.
        if (list.isEmpty()) return moveIn(list, c.size, c.fresh)
        // Asked once, before the work, so each original can go as soon as its copy has been checked.
        actions.write(list, refused = { if (Locked.open && coming != null) leave(STAYED) }) { allowed ->
            // If the album locked behind the question, nothing has happened yet.
            if (Locked.open && coming != null) moveIn(allowed, list.size + c.fresh.size, c.fresh)
        }
    }
    private var asked = false
    /** What the screen expects, without asking the gallery about every file. */
    private fun quick(m: Media) = Locked.allowed() && m.video && m.size > LockedStore.BIG

    private fun room(m: Media) = if (quick(m)) 0 else m.size

    private fun moveIn(list: List<Media>, wanted: Int, fresh: List<Incoming>) {
        val context = applicationContext
        val total = list.sumOf { if (quick(it)) 2 * LockedStore.endsFor(it.size) else it.size } + fresh.sumOf { maxOf(it.size, 0) }
        work("Moving to Locked", total * 2, passes = 2, task = { store, tick ->
            val moved = ArrayList<Entry>()
            val waiting = ArrayList<Entry>()
            val batch = ArrayList<Entry>()
            var full = 0L
            var instantly = 0
            var copied = 0
            var why = ""
            fun flush() {
                val left = store.moveIn(batch)
                waiting += left; moved += batch - left.toSet()
                batch.clear()
            }
            try {
                for (m in list) {
                    if (store.instant(m)) {
                        try { val e = store.move(m, tick); if (e != null) { moved += e; instantly++; continue } }
                        catch (e: Stopped) { throw e } catch (e: Exception) { Locked.warn("Moving a video failed", e); continue }
                        if (store.why.isNotEmpty()) { copied++; why = store.why }
                    } else if (m.video && m.size > LockedStore.BIG) {
                        copied++; why = if (Locked.allowed()) "Android didn't say where the file is" else "\"All files access\" is off"
                    }
                    // Removing what is copied already may make the room.
                    if (Locked.free() < m.size + SPARE) flush()
                    if (Locked.free() < m.size + SPARE) { full = maxOf(full, m.size + SPARE); continue }
                    try { batch += store.add(m, tick) } catch (e: Stopped) { throw e } catch (e: Exception) { Locked.warn("Moving in failed", e) }
                    // Small files go a few at a time, so the index isn't written for every one.
                    if (batch.sumOf { it.media.size } >= BATCH || batch.size >= 20) flush()
                }
                flush()
                for (f in fresh) {
                    if (Locked.free() < f.size + SPARE) { full = maxOf(full, f.size + SPARE); continue }
                    try { moved += f.into(context, store, tick) } catch (e: Stopped) { throw e } catch (e: Exception) { Locked.warn("Taking a file in failed", e) }
                }
            } catch (e: Exception) {
                // Stopped, or locked in the meantime. Copies that were never noted have their originals, and can go.
                Locked.warn("Moving in stopped", e)
                try { store.destroy(batch.filter { b -> store.entries.none { it.file == b.file } }) } catch (x: Exception) { /* Only the index is behind, and that is made up for at the next unlock. */ }
                // The others are only given up once their original is seen to be there.
                try { store.settle(false) } catch (x: Exception) { /* Locked. The next unlock does it. */ }
                waiting.clear()
            }
            try { store.tidy() } catch (e: Exception) { /* Worked out at the next unlock. */ }
            Made(moved, waiting, if (full > 0) "Not enough free space. The biggest one left needs ${bytes(full)} free." else null,
                when {
                    copied > 0 -> "${if (copied == 1) "1 video" else "$copied videos"} had to be copied: $why"
                    instantly > 0 -> "$instantly moved instantly"
                    else -> null
                })
        }) { made ->
            Library.drop(made.moved.mapTo(HashSet()) { it.from }); Library.refreshSoon()
            when {
                !Locked.open || coming == null -> {}
                made.waiting.isEmpty() -> finished(made.moved.size, wanted, made.note, made.how)
                else -> {
                    val from = made.waiting.mapTo(HashSet()) { it.from }
                    Locked.asking = true
                    actions.remove(list.filter { it.id in from }) { Locked.asking = false; finishMoving(made, wanted) }
                }
            }
        }
    }

    private fun finishMoving(made: Made, wanted: Int) {
        // If the album locked behind Android's question, the next unlock finds out what the answer was.
        if (!Locked.open || coming == null) return
        work("Finishing", 0, { store, _ -> try { store.settle(false) } catch (e: Exception) { Locked.warn("Finishing failed", e); made.waiting.size } }) { stayed ->
            Library.drop(made.waiting.mapTo(HashSet()) { it.from }); Library.refreshSoon()
            finished(made.moved.size + made.waiting.size - stayed, wanted, made.note, made.how)
        }
    }

    private fun finished(moved: Int, wanted: Int, note: String?, how: String?) {
        if (moved > 0) coming?.done?.invoke()
        val said = when {
            // Sleeve can't delete what belongs to the app that sent it.
            moved == wanted && coming?.fresh?.isNotEmpty() == true -> "Moved to Locked. The app that sent ${if (wanted == 1) "it" else "them"} may still have its own copy."
            moved == wanted -> "Moved to Locked"
            note != null -> note
            // They came from another app, so they may never have been in the gallery.
            coming?.fresh?.isNotEmpty() == true -> if (moved > 0) "Moved $moved of $wanted to Locked. Send the others again." else STAYED_PUT
            moved > 0 -> "Some were moved to Locked. The others are still in the gallery."
            else -> STAYED
        }
        // Says whether videos were moved or copied, and why, so a slow lock can be told apart.
        leave(if (how == null) said else "${said.trimEnd('.')}. $how")
    }

    /** Back to where the photos came from, with a word on how it went. */
    private fun leave(message: String) {
        val to = coming?.from
        val ended = coming?.ended
        coming = null
        finish()
        if (ended != null) return ended(message)
        to?.window?.decorView?.postDelayed({ if (!to.isDestroyed && !to.isFinishing) to.notice(message) }, 350)
    }

    companion object {
        /** There is only ever one of these. Starting it again also closes a question from Android that was left open above the old one. */
        fun open(from: Screen, intake: Boolean = false) =
            from.startActivity(Intent(from, LockedActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP).apply { if (intake) putExtra("intake", true) })

        var intake: Intake? = null
        /** How much is copied before its originals are removed. */
        private const val BATCH = 200_000_000L
        private const val STAYED = "Nothing was moved. Everything is still in the gallery."
        private const val STAYED_PUT = "Nothing was moved."
    }
}
