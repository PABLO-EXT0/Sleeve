package space.vortexmc.sleeve

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.pm.ActivityInfo
import android.graphics.Canvas
import android.graphics.Paint
import android.os.SystemClock
import android.view.Gravity
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.LinearLayout
import android.widget.Switch
import android.widget.TextView
import androidx.core.graphics.ColorUtils
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner

/**
 * A sheet with a bar that fills up, for work that takes a while. It only comes up when the work isn't done right away, and closing it
 * stops the work.
 */
class Waiting(private val s: Screen, title: String, private val total: Int, private val stop: () -> Unit) : DefaultLifecycleObserver {
    private val sheet = Sheet(s, title)
    private val bar = Bar()
    private val words = s.text("", 14f, s.colors.softInk)
    private val began = SystemClock.uptimeMillis()
    private var over = false
    private val open = Runnable { if (!over) { sheet.show(); sheet.dialog.setOnCancelListener { end(); stop() } } }

    init {
        // Turning the phone would start the screen again and lose the work.
        s.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_LOCKED
        sheet.list.addView(bar, LinearLayout.LayoutParams(-1, s.dp(12)).apply { setMargins(s.dp(24), s.dp(10), s.dp(24), 0) })
        sheet.list.addView(s.row(words, s.button("Stop") { sheet.dialog.cancel() }).apply {
            (words.layoutParams as LinearLayout.LayoutParams).apply { width = 0; weight = 1f }
            setPadding(s.dp(24), s.dp(16), s.dp(24), s.dp(6))
        })
        sheet.dialog.setCanceledOnTouchOutside(false)
        say(0f)
        s.window.decorView.postDelayed(open, 400)
        s.lifecycle.addObserver(this)
    }

    /** May be called on any thread. */
    fun at(n: Float) { s.window.decorView.post { if (!over) say(n) } }

    private fun say(n: Float) {
        bar.part = n / total
        words.text = if (total > 1) "${minOf(n.toInt() + 1, total)} of $total" else if (n > 0) "${(n * 100).toInt()}%" else ""
    }

    private fun end() {
        over = true
        s.window.decorView.removeCallbacks(open)
        s.lifecycle.removeObserver(this)
        s.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        if (sheet.dialog.isShowing) sheet.dialog.dismiss()
    }

    /** Goes on with [then] once the screen is in front, because apps in the background can't open anything. */
    fun done(then: () -> Unit) {
        if (over) return
        end()
        if (s.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) return then()
        s.lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onStart(owner: LifecycleOwner) { owner.lifecycle.removeObserver(this); then() }
        })
    }

    override fun onDestroy(owner: LifecycleOwner) { end(); stop() }

    private inner class Bar : View(s) {
        private val p = Paint(Paint.ANTI_ALIAS_FLAG)
        var part = 0f; set(v) { field = v; invalidate() }
        override fun onDraw(c: Canvas) {
            val r = height / 2f
            p.color = ColorUtils.setAlphaComponent(s.colors.ink, 30)
            c.drawRoundRect(0f, 0f, width.toFloat(), height.toFloat(), r, r, p)
            p.color = s.colors.ink
            c.drawRoundRect(0f, 0f, maxOf(height.toFloat(), width * part), height.toFloat(), r, r, p)
        }
    }
}

/** A line with a switch, for cream sheets. */
@SuppressLint("ViewConstructor")
class Flip(private val s: Screen, label: String, detail: String? = null, on: Boolean, private val flip: (Boolean) -> Unit) : LinearLayout(s) {
    var on = on; private set
    private var way = if (on) 1f else 0f
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)

    init {
        gravity = Gravity.CENTER_VERTICAL
        minimumHeight = dp(52)
        setPadding(dp(24), dp(8), dp(24), dp(8))
        background = s.ripple(null, 0)
        isFocusable = true
        addView(LinearLayout(s).apply {
            orientation = VERTICAL
            addView(s.text(label, 16f, s.colors.ink))
            if (detail != null) addView(s.text(detail, 13f, s.colors.softInk).apply { setPadding(0, dp(4), 0, 0) })
        }, LayoutParams(0, -2, 1f))
        addView(object : View(s) {
            override fun onDraw(c: Canvas) {
                val r = height / 2f
                p.color = ColorUtils.blendARGB(ColorUtils.setAlphaComponent(s.colors.softInk, 90), s.colors.ink, way)
                c.drawRoundRect(0f, 0f, width.toFloat(), height.toFloat(), r, r, p)
                p.color = ColorUtils.blendARGB(s.colors.cream, s.colors.mark, way)
                c.drawCircle(r + (width - 2 * r) * way, r, r - dp(4), p)
            }
        }, LayoutParams(dp(52), dp(30)).apply { marginStart = dp(16) })
        setOnClickListener {
            this.on = !this.on
            ValueAnimator.ofFloat(way, if (this.on) 1f else 0f).setDuration(140).apply { addUpdateListener { way = it.animatedValue as Float; getChildAt(1).invalidate() }; start() }
            flip(this.on)
        }
    }

    override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(info)
        info.className = Switch::class.java.name; info.isCheckable = true
        @Suppress("DEPRECATION") info.setChecked(on)
    }
}

/** The Share smaller sheet: sizes with what they come to, which is found out by trying. */
fun smaller(s: Screen, items: List<Media>) {
    val sheet = Sheet(s, "Share smaller")
    val parcel = Parcel(s.applicationContext, items)
    val now = items.sumOf { it.size }
    var hide = Prefs.hidePlace
    var chosen = false
    fun line(label: String, detail: String?, size: Shrink?): TextView {
        val sum = s.text("", 16f, s.colors.ink, Fonts.bold)
        sheet.item(label, null, detail) { chosen = true; Sharing.send(s, items, size, hide, parcel) }
        (sheet.list.getChildAt(sheet.list.childCount - 1) as LinearLayout).addView(sum, LinearLayout.LayoutParams(-2, -2).apply { marginStart = s.dp(12) })
        return sum
    }
    sheet.list.addView(s.text("${Actions.count(items.size)}, ${bytes(now)} now", 15f, s.colors.softInk).apply { setPadding(s.dp(24), 0, s.dp(24), s.dp(8)) })
    fun pixels(m: Media, k: Float) = if (items.size > 1 || m.width < 1) null else "${Math.round(m.width * k)} x ${Math.round(m.height * k)}"
    for (size in Shrink.entries) {
        val sum = line(size.label, items[0].let { pixels(it, if (it.width < 1) 1f else size.scale(it.width, it.height)) }, size)
        sum.text = "\u2026"; sum.contentDescription = "Working out the size"
        parcel.estimate(size) { sum.contentDescription = null; sum.text = if (it >= now) "No smaller" else "About ${bytes(it)}" }
    }
    line("Original size", pixels(items[0], 1f), null).text = bytes(now)
    sheet.list.addView(View(s).apply { setBackgroundColor(ColorUtils.setAlphaComponent(s.colors.ink, 30)) }, LinearLayout.LayoutParams(-1, s.dp(1)).apply { setMargins(s.dp(24), s.dp(8), s.dp(24), s.dp(8)) })
    sheet.list.addView(Flip(s, "Remove location", null, hide) { hide = it })
    sheet.show()
    // The listener is told after the tap on a size has been handled.
    sheet.dialog.setOnDismissListener { if (!chosen) parcel.stop() }
}
