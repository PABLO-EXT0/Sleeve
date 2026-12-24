package space.vortexmc.sleeve

import android.app.Activity
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import android.os.Looper
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import java.io.File

/** Helpers for tests that draw real pixels on the computer, without a phone. */
object Shots {
    /** A picture with sky, ground, shapes and fine detail, so turns, crops and colour changes are easy to see. */
    fun sample(w: Int = 1200, h: Int = 1600): Bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).also { b ->
        val c = Canvas(b); val p = Paint(Paint.ANTI_ALIAS_FLAG)
        p.shader = LinearGradient(0f, 0f, 0f, h * 0.6f, 0xFF3A7BD5.toInt(), 0xFFF6D9A8.toInt(), Shader.TileMode.CLAMP)
        c.drawRect(0f, 0f, w.toFloat(), h * 0.6f, p); p.shader = null
        p.color = 0xFF2F6B3A.toInt(); c.drawRect(0f, h * 0.6f, w.toFloat(), h.toFloat(), p)
        p.color = 0xFFE9B08C.toInt(); c.drawCircle(w * 0.35f, h * 0.45f, w * 0.14f, p)
        p.color = 0xFFC23B2E.toInt(); c.drawRect(w * 0.25f, h * 0.55f, w * 0.45f, h * 0.85f, p)
        for (i in 0..15) { p.color = Color.rgb(i * 17, i * 17, i * 17); c.drawRect(w * i / 16f, h * 0.93f, w * (i + 1) / 16f, h.toFloat(), p) }
        p.color = Color.WHITE; p.textSize = w / 14f; c.drawText("AB 1234", w * 0.55f, h * 0.75f, p)
    }

    /** Writes build/shots/[name].png. */
    fun save(b: Bitmap, name: String) {
        val f = File(System.getProperty("shots") ?: "build/shots", "$name.png")
        f.parentFile!!.mkdirs()
        f.outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    /** Lays a view out at [w] by [h] pixels and returns what it draws. */
    fun of(v: View, w: Int = v.width, h: Int = v.height): Bitmap {
        if (v.width != w || v.height != h || v.isLayoutRequested) {
            v.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY))
            v.layout(0, 0, w, h)
        }
        return Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).also { v.draw(Canvas(it)) }
    }

    /** Runs what is waiting on the main thread, and gives background work a moment to finish. */
    fun settle(times: Int = 6) = repeat(times) { Thread.sleep(40); shadowOf(Looper.getMainLooper()).idle() }

    /** A finger going along x, y, x, y and so on, in the view's pixels. */
    fun drag(v: View, vararg at: Float) {
        val t = SystemClock.uptimeMillis()
        fun send(a: Int, i: Int) = MotionEvent.obtain(t, t + i * 16L, a, at[i], at[i + 1], 0).let { v.dispatchTouchEvent(it); it.recycle() }
        send(MotionEvent.ACTION_DOWN, 0)
        for (i in 2 until at.size step 2) send(MotionEvent.ACTION_MOVE, i)
        send(MotionEvent.ACTION_UP, at.size - 2)
    }

    /** The editor on a sample photo, on the tab with this [label]. */
    fun editor(label: String = "Crop", photo: Bitmap = sample()): EditorActivity {
        val m = Media(7, false, "sample.jpg", 1, "Camera", "DCIM/Camera/", "external_primary", "image/jpeg", 1_700_000_000_000, 1_700_000_000_000, 3_000_000, photo.width, photo.height, 0, false)
        Library::class.java.getDeclaredField("all").apply { isAccessible = true }.set(null, listOf(m))
        val a = Robolectric.buildActivity(EditorActivity::class.java, Intent().putExtra("id", 7L)).setup().get()
        settle(3)
        a.findViewById<ViewGroup>(android.R.id.content).let { r -> r.findViewWithTag<View>("notice")?.let(r::removeView) } // The sample has no file behind it.
        a.view.show(photo)
        a.window.decorView.let { of(it, 1080, 2340) }
        tap(a, label)
        settle()
        return a
    }

    /** Presses the button that has this label or description. */
    fun tap(a: Activity, label: String) {
        val v = find(a.window.decorView) { it.isShown && it.hasOnClickListeners() && (it.contentDescription?.toString() == label || (it as? TextView)?.text?.toString() == label) }
        (v ?: error("No button called $label")).performClick()
        settle(2)
    }

    fun find(v: View, match: (View) -> Boolean): View? {
        if (match(v)) return v
        if (v is ViewGroup) for (i in 0 until v.childCount) find(v.getChildAt(i), match)?.let { return it }
        return null
    }

    /** The whole screen, as in a screenshot. */
    fun screen(a: Activity, name: String) { settle(8); save(of(a.window.decorView, 1080, 2340), name) }
}
