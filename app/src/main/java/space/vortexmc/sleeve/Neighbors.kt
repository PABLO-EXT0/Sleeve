package space.vortexmc.sleeve

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.drawable.Drawable
import android.net.Uri
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView

// The owner's other apps. Files go to them as plain Android shares, aimed at their package.

/** One of them. [takes] tells whether it can be sent this, and says what to do if it can't. */
class Neighbor(val app: String, private val name: String, val page: String, private val about: String) {
    fun takes(s: Screen, send: Intent, what: String): Boolean {
        if (Intent(send).setPackage(app).resolveActivity(s.packageManager) != null) return true
        val there = s.packageManager.getLaunchIntentForPackage(app)
        // One from before it could be sent files.
        if (there != null) s.ask("Update $name first", "This $name can't take $what from Sleeve yet. Open it to update it, then try again.", "Open $name") { go(s, there) }
        else s.ask("$name isn't installed", "$name is the app that $about. Install it, then try again.", "Get $name") { go(s, Intent(Intent.ACTION_VIEW, Uri.parse(page))) }
        return false
    }

    /** Its icon, if it is on this phone. */
    fun face(c: Context): Drawable? = try { c.packageManager.getApplicationIcon(app) } catch (e: PackageManager.NameNotFoundException) { null }

    /** Where it takes [send], if it does. */
    fun door(c: Context, send: Intent): Intent? = Intent(send).setPackage(app).resolveActivity(c.packageManager)?.let { Intent(send).setClassName(app, it.className) }

    private fun go(s: Screen, i: Intent) { try { s.startActivity(i) } catch (e: Exception) { s.notice("No app can open this") } }
}

/** Makes videos smaller. It gets the videos to read, and saves what it makes as new files. */
object VidSize {
    const val APP = "com.vidsize.app"
    const val PAGE = "https://vortexmc.space/vidsize/"
    private val it = Neighbor(APP, "VidSize", PAGE, "makes videos smaller")

    fun open(s: Screen, items: List<Media>) {
        // Locked videos never get here, and must never leave if they do.
        val videos = items.filter { it.video && !it.locked }
        if (videos.isEmpty()) return
        val send = Sharing.intent(s, videos.map { it.uri }, videos.map { it.mime })
        if (!it.takes(s, send, "videos")) return
        try { s.startActivity(send.setPackage(APP)) } catch (e: RuntimeException) {
            s.notice(if (videos.size > 1) "That's too many to send at once. Try fewer." else "Couldn't send this to VidSize")
        }
    }
}

/** Its button shows Boxcar's own icon once Boxcar is on the phone. */
object SendWithBoxcar : Act("boxcar", "Send with Boxcar", R.drawable.ic_send, { l -> l.none { it.locked } }, short = "Boxcar", run = { s, l, done -> Boxcar.open(s, l); done() }) {
    override fun face(s: Screen) = Boxcar.it.face(s)
    override fun dress(s: Screen, button: View) {
        val own = face(s) ?: return
        ((button as ViewGroup).getChildAt(0) as ImageView).apply { imageTintList = null; setImageDrawable(own) }
    }
}

/** Sends files to the owner's other devices. */
object Boxcar {
    const val APP = "com.boxcar.app"
    const val PAGE = "https://vortexmc.space/boxcar/"
    val it = Neighbor(APP, "Boxcar", PAGE, "sends files to your other devices")

    fun open(s: Screen, items: List<Media>) {
        // Locked ones leave only through Share inside Locked, which asks first.
        val files = items.filter { !it.locked }
        if (files.isEmpty()) return
        // Asked before any copy is made. Copies are only made to leave out the location, as with Share.
        if (!it.takes(s, Sharing.intent(s, files.map { it.uri }, files.map { it.mime }), "files")) return
        Sharing.send(s, files) { i -> s.startActivity(i.setPackage(APP)) }
    }
}
