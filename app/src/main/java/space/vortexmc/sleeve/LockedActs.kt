package space.vortexmc.sleeve

import android.annotation.SuppressLint
import android.content.Intent
import android.content.res.ColorStateList
import android.net.Uri
import android.provider.Settings
import android.os.Handler
import android.os.Looper
import android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
import android.widget.LinearLayout
import android.widget.ProgressBar
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner

// What can be done with locked photos, from the album and from the viewer.

/** Asks for the PIN, or sets the album up first, and then moves these in. */
fun Screen.lock(items: List<Media>, done: () -> Unit) = lockIn(items, done = done)

/**
 * The same for what another app sends. [fresh] are files that are not in the gallery.
 * With [ended], it is told how it went instead of a notice, and hears of a question that was waved away as well.
 */
fun Screen.lockIn(items: List<Media>, fresh: List<Incoming> = emptyList(), ended: ((String?) -> Unit)? = null, done: () -> Unit = {}) {
    fun go() {
        LockedActivity.intake = LockedActivity.Intake(this, items, fresh, ended, done)
        LockedActivity.open(this, true)
    }
    // Big videos can be moved instead of copied, which Android only lets an app do with "All files access".
    // It is asked here, because leaving for Android's settings would lock the album.
    if (Locked.allowed() || items.none { it.video && it.size > LockedStore.BIG }) return go()
    Sheet(this, "Lock videos instantly?").apply {
        list.addView(text("With \"All files access\", a video is moved instead of copied: it takes seconds and no extra space. Only its start and end are encrypted, so someone who copies the file off this phone could repair and watch most of it.", 17f, colors.ink).apply { setPadding(dp(24), dp(6), dp(24), dp(16)); setLineSpacing(0f, 1.3f) })
        item("Turn it on", R.drawable.ic_lock) {
            afterSettings { if (Locked.allowed()) go() else ended?.invoke(null) }
            val to = Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:$packageName"))
            try { startActivity(to) } catch (e: Exception) { notice("Open Android's settings, find \"All files access\" and turn it on for Sleeve"); ended?.invoke(null) }
        }
        item("Encrypt all of it", R.drawable.ic_hide, "Slower, and needs as much free space as the biggest video") { go() }
        if (ended != null) dialog.setOnCancelListener { ended(null) }
    }.show()
}

/** Runs [then] once, when this screen is back in front after having left it. */
private fun Screen.afterSettings(then: () -> Unit) = lifecycle.addObserver(object : LifecycleEventObserver {
    private var left = false
    override fun onStateChanged(source: LifecycleOwner, event: Lifecycle.Event) {
        if (event == Lifecycle.Event.ON_PAUSE) left = true
        if (event == Lifecycle.Event.ON_RESUME && left) { lifecycle.removeObserver(this); then() }
    }
})

private val main = Handler(Looper.getMainLooper())

/** Runs [task] away from the main thread, with a sheet that shows how far it is if it takes a moment. [total] is in bytes, or 0 if it can't be told and must not be stopped.
 * With two [passes] over every byte, say writing and then checking, the sizes shown are still those of the files.
 */
@SuppressLint("SetTextI18n")
fun <T> Screen.work(title: String, total: Long, task: (LockedStore, (Int) -> Unit) -> T, passes: Int = 1, done: (T) -> Unit) {
    val store = Locked.store ?: return
    if (Locked.job != null) return
    val job = Locked.Job().also { Locked.job = it }
    val sheet = Sheet(this, title).hold()
    val bar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
        max = 1000; isIndeterminate = total == 0L; indeterminateTintList = ColorStateList.valueOf(colors.ink)
        progressTintList = ColorStateList.valueOf(colors.ink); progressBackgroundTintList = ColorStateList.valueOf(colors.softInk)
    }
    val label = text("Keep the app open until this is done.", 14f, colors.softInk).apply { setPadding(dp(24), dp(6), dp(24), dp(12)) }
    sheet.list.addView(bar, LinearLayout.LayoutParams(-1, -2).apply { setMargins(dp(24), dp(4), dp(24), dp(4)) })
    sheet.list.addView(label)
    if (total > 0) sheet.item("Stop", R.drawable.ic_close) { job.stop = true }
    val show = Runnable { if (Locked.open && !isFinishing) sheet.show() }
    val watch = object : Runnable {
        override fun run() {
            if (total > 0) { bar.progress = (job.past * 1000 / total).toInt(); label.text = "${bytes(job.past.coerceAtMost(total) / passes)} of ${bytes(total / passes)}. Keep the app open." }
            main.postDelayed(this, 150)
        }
    }
    window.addFlags(FLAG_KEEP_SCREEN_ON)
    main.postDelayed(show, 300); watch.run()
    Locked.worker.execute {
        val got = task(store) { n -> if (job.stop) throw Stopped(); job.past += n }
        main.post {
            main.removeCallbacks(show); main.removeCallbacks(watch)
            window.clearFlags(FLAG_KEEP_SCREEN_ON)
            Locked.job = null
            sheet.close()
            if (!isDestroyed) done(got)
        }
    }
}

private fun tell(s: Screen, message: String) { if (!s.isFinishing && !s.isDestroyed) s.notice(message) }

private fun files(items: List<Media>) = items.mapNotNull { Locked.entry(it)?.file }.toSet()
private const val UNSAVED = "That couldn't be saved. Try again."

/** Gives the heart, or takes it back when all of them have it already. */
fun Screen.likeLocked(items: List<Media>, done: () -> Unit = {}) {
    val list = files(items)
    val on = !items.all { Locked.entry(it)?.media?.favorite == true }
    Locked.edit({ it.like(list, on) }) { ok -> if (ok) done() else tell(this, UNSAVED) }
}

/** Puts these into an album inside Locked, or takes them out. */
fun Screen.albumLocked(items: List<Media>, done: () -> Unit = {}) {
    val list = files(items)
    val inNow = items.mapTo(HashSet()) { Locked.entry(it)?.album }
    fun after(said: String): (Boolean) -> Unit = { ok -> if (ok) { done(); tell(this, said) } else tell(this, UNSAVED) }
    val sheet = Sheet(this, "Album")
    sheet.item("New album", R.drawable.ic_plus) {
        askName("New album", "", "Add") { name -> Locked.edit({ it.put(list, it.newAlbum(name)) }, after("Added to $name")) }
    }
    for (a in Locked.albums) sheet.item(a.name, R.drawable.ic_albums, on = inNow == setOf(a.id)) { Locked.edit({ it.put(list, a.id) }, after("Added to ${a.name}")) }
    if (inNow.any { id -> Locked.albums.any { it.id == id } }) sheet.item("Take out of album", R.drawable.ic_close, "It stays in Locked") {
        Locked.edit({ it.put(list, null) }, after("Taken out of the album"))
    }
    sheet.show()
}

/** Moves photos back to the folders they came from. */
fun Screen.release(items: List<Media>, done: () -> Unit = {}) {
    val list = items.mapNotNull(Locked::entry)
    class Out(var ok: Int = 0, val places: HashSet<String> = HashSet(), var full: Boolean = false)
    work("Moving out", list.sumOf { it.media.size } * 2, passes = 2, task = { store, tick ->
        val out = Out()
        try {
            for (e in list) try {
                if (!e.cut && Locked.free() < e.media.size + SPARE) { out.full = true; continue }
                val path = store.release(e, tick)
                out.ok++
                if (path != e.media.path) out.places += path
            } catch (x: Stopped) { throw x } catch (x: Exception) { Locked.warn("Moving out failed", x) }
        } catch (x: Stopped) { /* What is out is out, the rest stays. */ }
        try { store.tidy() } catch (x: Exception) { /* Locked in the meantime. It is worked out at the next unlock. */ }
        out
    }) { out ->
        Locked.refresh(); Library.refreshSoon()
        if (out.ok > 0) done()
        val rest = if (out.ok == 1) "It's back in the gallery" else "${Actions.count(out.ok)} are back in the gallery"
        tell(this, when {
            out.full -> "Not enough free space to move everything out. What's left is still locked."
            out.ok < list.size -> "Moved ${out.ok} of ${list.size} out. The rest is still locked."
            out.places.isNotEmpty() -> "$rest, in ${out.places.first().trimEnd('/')}. Apps can't write to the old folder."
            else -> rest
        })
    }
}

fun Screen.shareLocked(items: List<Media>) = ask(
    if (items.size == 1) "Share a copy?" else "Share ${items.size} copies?",
    "The app you choose gets a copy that is no longer locked. The original stays here.", "Share",
) {
    val list = items.mapNotNull(Locked::entry)
    work("Getting ready", list.sumOf { it.media.size }, { _, tick ->
        try { list.map { Locked.export(it, tick) } } catch (x: Exception) { if (x is Stopped) emptyList() else null }
    }) { copies ->
        if (copies == null) tell(this, "Couldn't make a copy to share. There may not be enough free space.")
        else if (copies.isNotEmpty()) Sharing.hand(this, copies)
    }
}

fun Screen.eraseLocked(items: List<Media>, done: () -> Unit = {}) = ask(
    "Delete ${Actions.count(items.size)} for good?", (if (items.size == 1) "It exists only here" else "They exist only here") + " and won't go to the trash. This can't be undone.", "Delete",
) {
    val list = items.mapNotNull(Locked::entry)
    work("Deleting", 0, { store, _ -> try { store.destroy(list) } catch (x: Exception) { Locked.warn("Deleting failed", x) } }) {
        Locked.refresh(); done(); tell(this, "Deleted ${Actions.count(list.size)}")
    }
}

/** Never fill the phone to the last byte. */
const val SPARE = 100_000_000L
