package space.vortexmc.sleeve

import android.content.Intent
import android.net.Uri
import android.provider.MediaStore
import android.text.format.DateUtils
import android.widget.LinearLayout
import androidx.exifinterface.media.ExifInterface
import java.util.Locale

/** A sheet with everything known about this photo or video. */
fun Screen.showDetails(m: Media, uri: Uri) = Previews.slow.execute {
    var camera: String? = null; var settings: String? = null; var spot: DoubleArray? = null
    if (!m.video) try {
        val original = try { if (m.id >= 0) MediaStore.setRequireOriginal(uri).also { contentResolver.openInputStream(it)!!.close() } else uri } catch (e: Exception) { uri }
        (if (m.locked) Locked.stream(m) else contentResolver.openInputStream(original)!!).use { i ->
            val x = ExifInterface(i)
            val make = x.getAttribute(ExifInterface.TAG_MAKE)?.trim() ?: ""
            val model = x.getAttribute(ExifInterface.TAG_MODEL)?.trim() ?: ""
            camera = (if (model.startsWith(make, true)) model else "$make $model").trim().ifEmpty { null }
            val f = x.getAttributeDouble(ExifInterface.TAG_F_NUMBER, 0.0)
            val e = x.getAttributeDouble(ExifInterface.TAG_EXPOSURE_TIME, 0.0)
            val iso = x.getAttributeInt(ExifInterface.TAG_PHOTOGRAPHIC_SENSITIVITY, 0)
            val mm = x.getAttributeDouble(ExifInterface.TAG_FOCAL_LENGTH, 0.0)
            settings = listOfNotNull(
                if (f > 0) String.format(Locale.US, "f/%.1f", f) else null,
                if (e > 0) (if (e < 0.5) "1/${Math.round(1 / e)} s" else String.format(Locale.US, "%.1f s", e)) else null,
                if (iso > 0) "ISO $iso" else null, if (mm > 0) String.format(Locale.US, "%.1f mm", mm) else null,
            ).joinToString("  ").ifEmpty { null }
            spot = x.latLong
        }
    } catch (e: Exception) { /* No camera details to show. */ }
    runOnUiThread {
        if (isDestroyed) return@runOnUiThread
        val s = Sheet(this, m.name)
        fun line(label: String, value: String?) {
            if (value.isNullOrEmpty()) return
            s.list.addView(LinearLayout(this).apply {
                setPadding(dp(24), dp(9), dp(24), dp(9))
                addView(text(label, 14f, colors.softInk), LinearLayout.LayoutParams(dp(104), -2))
                addView(text(value, 15f, colors.ink).apply { setTextIsSelectable(true) }, LinearLayout.LayoutParams(0, -2, 1f))
            })
        }
        line("Note", Notes.text(m))
        if (m.taken > 0) line("Date", DateUtils.formatDateTime(this, m.taken, DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_TIME or DateUtils.FORMAT_SHOW_YEAR or DateUtils.FORMAT_SHOW_WEEKDAY))
        if (m.video) line("Length", clock(m.duration))
        if (m.width > 0) line("Dimensions", "${m.width} x ${m.height}" + if (m.video) "" else String.format(Locale.US, "  (%.1f MP)", m.width.toLong() * m.height / 1e6))
        if (m.size > 0) line("Size", bytes(m.size))
        line("Type", m.mime.substringAfter('/').uppercase())
        line("Camera", camera)
        line("Settings", settings)
        line("Folder", m.path.trimEnd('/'))
        Later.due(m)?.let { line("Delete later", "On " + DateUtils.formatDateTime(this, it, DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_TIME)) }
        spot?.let { (a, b) ->
            val at = String.format(Locale.US, "%.5f, %.5f", a, b)
            s.item("Show on a map", R.drawable.ic_pin, at) { actions.open(Intent(Intent.ACTION_VIEW, Uri.parse("geo:$a,$b?q=$a,$b"))) }
        }
        s.show()
    }
}
