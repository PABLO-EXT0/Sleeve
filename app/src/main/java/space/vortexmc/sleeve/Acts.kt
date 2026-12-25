package space.vortexmc.sleeve

import android.content.Intent
import android.graphics.drawable.Drawable
import android.view.View

/**
 * Something that can be done with photos. The bar under a photo, the bar while selecting and their More sheets are all made
 * from this one list. [on] tells if it fits these items, and [run] calls its last argument once they need no selection any more.
 */
open class Act(
    val key: String, open val label: String, val icon: Int, val on: (List<Media>) -> Boolean = { true },
    open val detail: String? = null, short: String? = null, val run: (Screen, List<Media>, () -> Unit) -> Unit,
) {
    private val brief = short
    /** For the bar under a photo. */
    val short get() = brief ?: label
    /** Last touches on the button of this action in a bar. */
    open fun dress(s: Screen, button: View) {}
    /** A picture in its own colours that stands for this action, instead of [icon]. */
    open fun face(s: Screen): Drawable? = null
}

object Acts {
    private fun one(fits: (Media) -> Boolean = { true }) = { l: List<Media> -> l.size == 1 && fits(l[0]) }
    private val photos = { l: List<Media> -> l.any { !it.video } }

    /** In the order the More sheet shows them. */
    val all = listOf(
        Act("share", "Share", R.drawable.ic_share) { s, l, _ -> s.actions.share(l) },
        OneTap,
        Act("smaller", "Share smaller", R.drawable.ic_resize, photos, short = "Smaller") { s, l, _ -> smaller(s, l) },
        Act("vidsize", "Shrink in VidSize", R.drawable.ic_fit, { l -> l.all { it.video && !it.locked } }, short = "VidSize") { s, l, done -> VidSize.open(s, l); done() },
        SendWithBoxcar,
        Act("favorite", "Favorite", R.drawable.ic_heart) { s, l, done -> s.actions.favorite(l, done = done) },
        Act("edit", "Edit", R.drawable.ic_edit, one()) { s, l, _ -> s.edit(l[0]) },
        Act("delete", "Delete", R.drawable.ic_trash) { s, l, done -> s.actions.trash(l, done) },
        Act("later", "Delete later", R.drawable.ic_later, short = "Later") { s, l, done -> s.deleteLater(l, done) },
        Act("move", "Move", R.drawable.ic_move) { s, l, done -> s.actions.choose(l, true, done) },
        Act("copy", "Copy", R.drawable.ic_copy) { s, l, done -> s.actions.choose(l, false, done) },
        Act("lock", "Move to Locked", R.drawable.ic_lock, short = "Lock") { s, l, done -> s.lock(l, done) },
        Act("compare", "Compare", R.drawable.ic_compare, { it.size == 2 && it.none(Media::video) }) { s, l, done -> CompareActivity.open(s, l); done() },
        Act("collage", "Collage", R.drawable.ic_layout, CollageActivity::fits) { s, l, done -> CollageActivity.open(s, l); done() },
        Act("join", "Join into one long picture", R.drawable.ic_join, JoinActivity::fits, short = "Join") { s, l, done -> JoinActivity.open(s, l); done() },
        Act("lookcopy", "Copy colors", R.drawable.ic_filter, one(Edits::edited), short = "Colors") { s, l, _ -> Edits.copyLook(s, l[0]) },
        Act("lookpaste", "Paste colors", R.drawable.ic_paste, { Edits.hasLook && photos(it) }, short = "Paste") { s, l, done -> Edits.paste(s, l.filter { !it.video }, done) },
        Act("original", "Back to original", R.drawable.ic_revert, one(Edits::edited), short = "Original") { s, l, _ -> Edits.revert(s, l[0]) },
        Act("rotate", "Rotate", R.drawable.ic_rotate, one { it.canRotate }) { s, l, _ -> s.actions.rotate(l[0]) {} },
        Act("rename", "Rename", R.drawable.ic_text, one()) { s, l, _ -> s.actions.rename(l[0]) },
        Act("note", "Note", R.drawable.ic_note, one()) { s, l, done -> s.writeNote(l[0], done) },
        Act("cover", "Use as album cover", R.drawable.ic_albums, one(), short = "Cover") { s, l, done ->
            Prefs.cover(l[0].bucketId, l[0].id); done(); s.notice("Cover of ${l[0].bucket} changed"); Library.changed()
        },
        Act("pdf", "Make a PDF", R.drawable.ic_pdf, photos, short = "PDF") { s, l, _ -> PdfActivity.open(s, l) },
        Act("wallpaper", "Set as wallpaper", R.drawable.ic_photos, one { !it.video }, short = "Wallpaper") { s, l, _ -> s.actions.setAs(l[0]) },
        Act("editwith", "Edit in another app", R.drawable.ic_crop, one { !it.video }, short = "Edit with") { s, l, _ -> s.actions.editWith(l[0]) },
        Act("openwith", "Open with another app", R.drawable.ic_share, one(), short = "Open with") { s, l, _ -> s.actions.openWith(l[0]) },
        Act("details", "Details", R.drawable.ic_info, one()) { s, l, _ -> s.showDetails(l[0], l[0].uri) },
    )

    operator fun get(key: String) = all.firstOrNull { it.key == key }

    /** The buttons the user chose, as many as there is room for. An empty bar is a choice too, but one with only unknown buttons isn't. */
    fun chosen(most: Int): List<Act> {
        val known = Prefs.bar.mapNotNull(::get).distinct().take(most)
        return if (known.isEmpty() && Prefs.bar.any { it.isNotEmpty() }) Prefs.BAR.mapNotNull(::get) else known
    }

    /** The buttons under a photo. More always follows them. One that doesn't fit this photo makes way for one that does. */
    fun bar(m: Media, most: Int): List<Act> {
        val one = listOf(m)
        val own = chosen(most)
        val spare = listOf("move", "details", "copy").mapNotNull(::get).filter { it !in own && it.on(one) }.iterator()
        return own.mapNotNull { if (it.on(one)) it else if (spare.hasNext()) spare.next() else null }
    }

    /** Everything that fits [items] and isn't in [shown] already. */
    fun more(s: Screen, title: String, items: List<Media>, shown: Collection<String>, done: () -> Unit = {}) {
        val sheet = Sheet(s, title)
        for (a in all) if (a.key !in shown && a.on(items)) {
            sheet.item(a.label, a.icon, a.detail) { a.run(s, items, done) }
            a.face(s)?.let(sheet::picture)
        }
        if (s is ViewerActivity) sheet.item("Change buttons", R.drawable.ic_buttons) { s.startActivity(Intent(s, ButtonsActivity::class.java)) }
        sheet.show()
    }
}

/** The viewer has its own way in, because it follows the edited photo when the editor closes. */
fun Screen.edit(m: Media) =
    if (m.video) VideoActivity.open(this, m)
    else if (this is ViewerActivity) openEditor(m) else startActivity(Intent(this, EditorActivity::class.java).putExtra("id", m.id))
