package space.vortexmc.sleeve

import android.content.res.ColorStateList
import android.graphics.Paint
import android.os.Bundle
import android.util.TypedValue
import android.view.HapticFeedbackConstants
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView

/** Chooses the buttons under a photo. The bar at the top looks just like the real one. */
class ButtonsActivity : PreviewScreen() {
    private lateinit var bar: Shuffle
    private lateinit var restore: View
    private val marks = HashMap<String, ImageView>()
    private var keys: List<String>
        get() = Acts.chosen(buttonRoom).map { it.key }
        set(v) { Prefs.bar = v; fill() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setUp()
        bar = object : Shuffle(this, 0, dp(58), 0, { from, to -> move(from, to) }) {
            override fun onMeasure(w: Int, h: Int) {
                fitLabels(this, (MeasureSpec.getSize(w) - paddingLeft - paddingRight) / childCount)
                super.onMeasure(w, h)
            }
        }.apply { fixed = 1; background = shape(colors.panel, 28); setPadding(dp(6), dp(6), dp(6), dp(6)) }
        bar.layoutParams = LinearLayout.LayoutParams(-1, -2).apply { setMargins(dp(12), dp(4), dp(12), 0) }
        frame("Buttons", bar, hint("Hold a button to move it"))
        for (a in Acts.all) if (alone(a)) body.addView(line(a))
        restore = restore("Back to the original buttons") { keys = Prefs.BAR }
        body.addView(restore)
        fill()
    }

    private fun line(a: Act) = row(
        ImageView(this).apply { setImageResource(a.icon); imageTintList = ColorStateList.valueOf(colors.text) },
        LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(text(a.label, 16f))
            limit(a)?.let { addView(text(it, 13f, colors.soft).apply { setPadding(0, dp(4), 0, 0) }) }
        },
        ImageView(this).also { marks[a.key] = it },
    ).apply {
        getChildAt(0).layoutParams = LinearLayout.LayoutParams(dp(24), dp(24)).apply { marginEnd = dp(16) }
        getChildAt(1).layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
        getChildAt(2).layoutParams = LinearLayout.LayoutParams(dp(28), dp(28))
        minimumHeight = dp(56); setPadding(dp(18), dp(8), dp(18), dp(8))
        background = ripple(null, 0); isFocusable = true
        setOnClickListener { flip(a) }
    }

    private fun flip(a: Act) {
        val now = keys
        if (a.key !in now && now.size >= buttonRoom) {
            bar.performHapticFeedback(HapticFeedbackConstants.REJECT)
            return notice("The bar is full. Take a button off first.")
        }
        bar.performHapticFeedback(HapticFeedbackConstants.CONFIRM)
        if (a.key in now) { keys = now - a.key; return }
        keys = now + a.key
        bar.getChildAt(now.size).apply { scaleX = 0.6f; scaleY = 0.6f; alpha = 0f; animate().scaleX(1f).scaleY(1f).alpha(1f).setDuration(180) }
    }

    private fun move(from: Int, to: Int) { keys = keys.toMutableList().apply { add(to, removeAt(from)) } }

    /** The same as dragging, for those who can't. */
    private fun options(a: Act) {
        val i = keys.indexOf(a.key)
        val sheet = Sheet(this, a.label)
        if (i > 0) sheet.item("Move earlier", R.drawable.ic_earlier) { move(i, i - 1) }
        if (i < keys.size - 1) sheet.item("Move later", R.drawable.ic_forward) { move(i, i + 1) }
        sheet.item("Take off the bar", R.drawable.ic_close) { flip(a) }
        sheet.show()
    }

    private fun fill() {
        val now = Acts.chosen(buttonRoom)
        bar.removeAllViews()
        for (a in now) bar.addView(tool(a.icon, a.short, colors.ink) { options(a) }.apply { background = ripple(null, 22); contentDescription = a.label })
        bar.addView(tool(R.drawable.ic_menu, "More", colors.ink) {}.apply { isClickable = false; isFocusable = false })
        for ((key, mark) in marks) {
            val on = now.any { it.key == key }
            mark.setImageResource(if (on) R.drawable.ic_check else R.drawable.ic_plus)
            mark.imageTintList = ColorStateList.valueOf(if (on) colors.onMark else colors.soft)
            mark.background = if (on) mark.shape(colors.mark, 14) else null
            mark.setPadding(dp(4), dp(4), dp(4), dp(4))
            (mark.parent as View).stateDescription = if (on) "On the bar" else "Not on the bar"
        }
        restore.visibility = if (Prefs.bar == Prefs.BAR) View.GONE else View.VISIBLE
    }

    private fun fits(a: Act, n: Int, video: Boolean) = a.on(List(n) {
        Media(-1L - it, video, "", 0, "", "", "", if (video) "video/mp4" else "image/jpeg", 0, 0, 0, 0, 0, 0, false)
    })

    /** Actions that need several photos have no place under a single one. */
    private fun alone(a: Act) = fits(a, 1, false) || fits(a, 1, true) || !fits(a, 2, false) && !fits(a, 2, true)

    private fun limit(a: Act) = when {
        fits(a, 1, false) -> if (fits(a, 1, true)) null else "Photos only"
        fits(a, 1, true) -> "Videos only"
        else -> "Shows up when it can be used"
    }
}

/** How many buttons fit beside More. Narrow phones and big letters have room for one less. */
val Screen.buttonRoom get() = if (resources.configuration.run { smallestScreenWidthDp / fontScale } < 340) 4 else 5

private val ruler = Paint()

/** Gives the names on a bar one size at which they fit into buttons of [room] pixels. A name that is far too long is cut instead. */
fun fitLabels(bar: ViewGroup, room: Int) {
    val names = List(bar.childCount) { (bar.getChildAt(it) as ViewGroup).getChildAt(1) as TextView }
    val full = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 12f, bar.resources.displayMetrics)
    val least = bar.dp(21) / 2f
    ruler.typeface = Fonts.sans; ruler.textSize = full
    val size = names.map { full * (room - bar.dp(2)) / ruler.measureText(it.text.toString()).coerceAtLeast(1f) }.filter { it >= least }.minOrNull()?.coerceAtMost(full) ?: least
    for (n in names) if (n.textSize != size) n.setTextSize(TypedValue.COMPLEX_UNIT_PX, size)
}
