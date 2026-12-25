package space.vortexmc.sleeve

import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
import kotlin.concurrent.thread

/** Photos and videos sent by another app. A sheet over that app asks where they go. */
class ReceiveActivity : Screen() {
    override val onBlack = true
    private val main = Handler(Looper.getMainLooper())
    /** How moving into Locked went, to be said when this screen is in front again. */
    private var said: String? = null
    private var front = false
    @Volatile private var stop = false

    /** [there] are in the gallery already, [fresh] are not. [other] can't be taken. */
    private class Found(val there: List<Media>, val fresh: List<Incoming>, val other: Int)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setUp()
        val uris = Incoming.uris(this, intent)
        val locked = intent.action == ADD_LOCKED
        // Made again by Android: what was chosen is under way or done, and asking again could do it twice.
        if (savedInstanceState != null) return finish()
        if (mayRead()) Library.start()
        // A thread of its own: another app that is slow to answer must not hold up the gallery.
        thread {
            val there = ArrayList<Media>()
            val fresh = ArrayList<Incoming>()
            for (u in uris) {
                val own = if (u.authority == MediaStore.AUTHORITY) Library.find(u) else null
                if (own != null) there += own else Incoming.of(applicationContext, u)?.let(fresh::add)
            }
            val found = Found(there.distinctBy { it.id }, fresh, uris.size - there.size - fresh.size)
            main.post {
                if (isDestroyed) return@post
                if (found.there.isEmpty() && found.fresh.isEmpty()) end("Nothing to take", "Sleeve takes photos and videos. Nothing that was sent could be read as one.")
                else if (locked) toLocked(found) else choose(found)
            }
        }
    }

    private fun name(f: Found): String {
        val videos = f.there.count { it.video } + f.fresh.count { it.video }
        val all = f.there.size + f.fresh.size
        val what = if (videos == all) "video" else if (videos == 0) "photo" else "item"
        return "$all $what${if (all == 1) "" else "s"}"
    }

    private fun choose(f: Found) {
        val one = f.there.size + f.fresh.size == 1
        val sheet = Sheet(this, name(f))
        if (f.other > 0) sheet.note(if (f.other == 1) "1 other file can't be taken" else "${f.other} other files can't be taken")
        sheet.item("Move to Locked", R.drawable.ic_lock, if (f.there.isEmpty()) "${if (one) "It" else "They"} won't show in the gallery" else null) { toLocked(f) }
        if (f.fresh.isEmpty()) sheet.item("Keep in the gallery", R.drawable.ic_photos, "${if (one) "It is" else "They are"} there already") { finish() }
        else sheet.item("Save to gallery", R.drawable.ic_photos, "In the album ${Incoming.ALBUM}") { save(f) }
        sheet.dialog.setOnCancelListener { finish() }
        sheet.show()
    }

    private fun toLocked(f: Found) {
        lockIn(f.there, f.fresh, { message ->
            // Null when a question was waved away, so there is nothing to tell.
            if (message == null) finish() else { said = message; if (front) tell() }
        })
    }

    private fun tell() { said?.let { said = null; end("Locked", it) } }

    override fun onResume() { super.onResume(); front = true; tell() }
    override fun onPause() { front = false; super.onPause() }

    private fun save(f: Found) {
        val list = f.fresh
        val need = list.sumOf { maxOf(it.size, 0) } + SPARE
        if (Locked.free() < need) return end("Not enough free space", "Saving needs ${bytes(need)} free. Nothing was saved.")
        val wait = Sheet(this, "Saving").hold()
        wait.note("Keep this open until it is done.")
        wait.item("Stop", R.drawable.ic_close) { stop = true }
        wait.show()
        window.addFlags(FLAG_KEEP_SCREEN_ON)
        val c = applicationContext
        Previews.slow.execute {
            var saved = 0
            for (i in list) {
                try { i.save(c) { if (stop) throw Stopped() }; saved++ }
                catch (e: Stopped) { break } catch (e: Exception) { Locked.warn("Saving a sent file failed", e) }
            }
            main.post {
                Library.refreshSoon()
                if (isDestroyed) return@post
                window.clearFlags(FLAG_KEEP_SCREEN_ON)
                wait.close()
                end(
                    if (saved == list.size) "Saved" else "Saved $saved of ${list.size}",
                    if (saved == list.size) "In the album ${Incoming.ALBUM}." else if (stop) "The rest was not saved." else "The rest couldn't be read or written. Send it again.",
                )
            }
        }
    }

    /** The last word, with a way into the gallery. */
    private fun end(title: String, message: String) {
        if (isFinishing) return
        val sheet = Sheet(this, title)
        sheet.note(message)
        sheet.item("Done", R.drawable.ic_check) { finish() }
        sheet.item("Open Sleeve", R.drawable.ic_photos) { startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); finish() }
        sheet.dialog.setOnCancelListener { finish() }
        sheet.show()
    }

    override fun onDestroy() {
        stop = stop || isFinishing
        closeDialog()
        super.onDestroy()
    }

    companion object { const val ADD_LOCKED = "space.vortexmc.sleeve.action.ADD_LOCKED" }
}
