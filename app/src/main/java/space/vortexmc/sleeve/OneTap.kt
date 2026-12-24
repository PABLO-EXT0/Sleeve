package space.vortexmc.sleeve

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.drawable.Drawable
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView

/** Sends straight to the user's favorite app. The first tap asks which one that is. */
object OneTap : Act("send", "One-tap send", R.drawable.ic_send, run = { s, l, _ -> OneTap.send(s, l) }) {
    override val label get() = Prefs.sendTo?.second ?: "One-tap send"
    override val detail get() = if (Prefs.sendTo == null) "Choose your favorite app" else "One-tap send"

    private var face: Pair<String, Drawable>? = null

    /** The button shows the app's own icon, and holding it changes the app. */
    override fun dress(s: Screen, button: View) {
        button as ViewGroup
        val icon = button.getChildAt(0) as ImageView
        (button.getChildAt(1) as TextView).text = Prefs.sendTo?.second ?: "Send"
        button.contentDescription = Prefs.sendTo?.let { "Send to ${it.second}" } ?: label
        Prefs.sendTo?.first?.let { app ->
            if (face?.first != app) face = try { app to s.packageManager.getActivityIcon(ComponentName.unflattenFromString(app)!!) } catch (e: PackageManager.NameNotFoundException) { null }
            face?.let { icon.imageTintList = null; icon.setImageDrawable(it.second.constantState?.newDrawable(s.resources) ?: it.second) }
        }
        button.setOnLongClickListener { choose(s) { dress(s, button); s.notice("This button now sends to $label") }; true }
    }

    private fun apps(c: Context, i: Intent) = c.packageManager.queryIntentActivities(i, PackageManager.MATCH_DEFAULT_ONLY).map { it.activityInfo }.filter { it.exported && it.packageName != c.packageName }

    fun choose(s: Screen, then: () -> Unit = {}) = Previews.slow.execute {
        val pm = s.packageManager
        class App(val info: ActivityInfo, val name: String, val owner: String, val icon: Drawable)
        val all = listOf("image/*", "video/*").flatMap { apps(s, Intent(Intent.ACTION_SEND).setType(it)) }.distinctBy { it.packageName to it.name }
            .map { App(it, it.loadLabel(pm).toString(), it.applicationInfo.loadLabel(pm).toString(), it.loadIcon(pm)) }.sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.owner })
        s.runOnUiThread {
            if (s.isDestroyed) return@runOnUiThread
            if (all.isEmpty()) return@runOnUiThread s.notice("No app on this phone takes photos")
            val sheet = Sheet(s, "Send to")
            for (a in all) {
                val app = ComponentName(a.info.packageName, a.info.name).flattenToString()
                sheet.item(a.name, icon, if (a.name == a.owner) null else a.owner, Prefs.sendTo?.first == app) {
                    // Choosing an app says it will be used, so its button goes where one tap reaches it.
                    if (Prefs.sendTo == null && key !in Prefs.bar) Prefs.bar += key
                    Prefs.sendTo = app to a.name; then()
                }
                val row = sheet.list.getChildAt(sheet.list.childCount - 1) as ViewGroup
                (row.getChildAt(0) as ImageView).apply {
                    imageTintList = null as ColorStateList?; setImageDrawable(a.icon)
                    layoutParams = LinearLayout.LayoutParams(s.dp(36), s.dp(36)).apply { marginEnd = s.dp(16) }
                }
            }
            sheet.show()
        }
    }

    private fun send(s: Screen, items: List<Media>) {
        val (app, name) = Prefs.sendTo ?: return choose(s) { send(s, items) }
        val to = ComponentName.unflattenFromString(app)!!
        // Apps can have one screen for a single photo and another for several.
        fun fit(i: Intent) = apps(s, Intent(i).setPackage(to.packageName)).let { l -> l.firstOrNull { it.name == to.className } ?: l.firstOrNull() }
        try { s.packageManager.getApplicationInfo(to.packageName, 0) }
        catch (e: PackageManager.NameNotFoundException) { return s.notice("$name isn't on this phone any more", "Choose") { choose(s) { send(s, items) } } }
        if (fit(Sharing.intent(s, items.map { it.uri }, items.map { it.mime })) == null)
            return s.notice("$name can't take ${if (items.size == 1) "this" else "all of these"}", "Share") { s.actions.share(items) }
        Sharing.send(s, items) { i -> s.startActivity((fit(i) ?: error("Nothing takes ${i.type}")).let { i.setClassName(it.packageName, it.name) }) }
    }
}
