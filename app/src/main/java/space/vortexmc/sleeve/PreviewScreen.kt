package space.vortexmc.sleeve

import android.annotation.SuppressLint
import android.content.Context
import android.content.res.ColorStateList
import android.view.GestureDetector
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView

/** A screen of choices below a preview that stays in sight. On a phone on its side they are next to each other. */
abstract class PreviewScreen : Screen() {
    protected lateinit var body: LinearLayout; private set
    protected val wide get() = resources.configuration.run { screenWidthDp > screenHeightDp && screenHeightDp < 480 }

    protected fun frame(title: String, vararg preview: View) {
        body = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val top = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(row(
                iconButton(R.drawable.ic_back, "Back", colors.ink) { onBackPressedDispatcher.onBackPressed() }.apply { background = ripple(colors.panel) },
                Headline(this@PreviewScreen, title),
            ).apply {
                setPaddingRelative(dp(14), 0, dp(14), 0)
                getChildAt(1).layoutParams = LinearLayout.LayoutParams(0, dp(if (wide) 64 else 82), 1f)
            }, LinearLayout.LayoutParams(-1, -2))
            preview.forEach(::addView)
        }
        val list = ScrollView(this).apply { addView(body); clipToPadding = false }
        val root = LinearLayout(this).apply {
            orientation = if (wide) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL
            addView(top, if (wide) LinearLayout.LayoutParams(0, -1, 1f) else LinearLayout.LayoutParams(-1, -2))
            addView(list, if (wide) LinearLayout.LayoutParams(0, -1, 1f) else LinearLayout.LayoutParams(-1, 0, 1f))
            insets { l, t, r, b ->
                setPadding(l, t, r, 0)
                top.setPadding(0, 0, 0, if (wide) b + dp(10) else 0)
                list.setPadding(0, if (wide) dp(10) else 0, 0, b + dp(24))
            }
        }
        setContentView(root)
    }

    protected fun hint(t: String) = text(t, 13f, colors.soft).apply { gravity = Gravity.CENTER; setPadding(dp(18), dp(10), dp(18), dp(10)) }

    /** The last line of the screen: back to how it was. */
    protected fun restore(label: String, tap: () -> Unit) = row(
        ImageView(this).apply { setImageResource(R.drawable.ic_revert); imageTintList = ColorStateList.valueOf(colors.mark) },
        text(label, 16f, colors.mark, Fonts.bold),
    ).apply {
        getChildAt(0).layoutParams = LinearLayout.LayoutParams(dp(24), dp(24)).apply { marginEnd = dp(16) }
        minimumHeight = dp(56); setPadding(dp(18), dp(8), dp(18), dp(8))
        background = ripple(null, 0); isFocusable = true
        setOnClickListener { tap() }
    }
}

/**
 * Equal cells, [across] to a row, or all in one row when that is 0. Holding a child picks it up, and the others make room while it is dragged.
 * [moved] has to put the children in their new order.
 */
@SuppressLint("ViewConstructor")
open class Shuffle(context: Context, private val across: Int, private val high: Int, private val gap: Int, private val moved: (Int, Int) -> Unit) : ViewGroup(context) {
    /** How many children at the end always stay there. */
    var fixed = 0
    private val order = ArrayList<View>()
    private var held: View? = null
    private var downX = 0f
    private var downY = 0f

    private val columns get() = if (across > 0) across else maxOf(1, childCount)
    private val wide get() = (width - paddingLeft - paddingRight + gap) / columns
    private fun x(i: Int) = paddingLeft + wide * (i % columns).let { if (layoutDirection == LAYOUT_DIRECTION_RTL) columns - 1 - it else it }
    private fun y(i: Int) = paddingTop + (high + gap) * (i / columns)

    override fun onMeasure(w: Int, h: Int) {
        val full = MeasureSpec.getSize(w)
        val cell = (full - paddingLeft - paddingRight + gap) / columns - gap
        for (i in 0 until childCount) getChildAt(i).measure(MeasureSpec.makeMeasureSpec(cell, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(high, MeasureSpec.EXACTLY))
        val rows = (childCount + columns - 1) / columns
        setMeasuredDimension(full, paddingTop + paddingBottom + rows * (high + gap) - gap)
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        for (i in 0 until childCount) getChildAt(i).let { it.layout(x(i), y(i), x(i) + it.measuredWidth, y(i) + high) }
    }

    private val hold = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
        override fun onLongPress(e: MotionEvent) {
            val v = (0 until childCount - fixed).map(::getChildAt).firstOrNull { e.x >= it.left && e.x < it.right && e.y >= it.top && e.y < it.bottom } ?: return
            MotionEvent.obtain(e).let { it.action = MotionEvent.ACTION_CANCEL; super@Shuffle.dispatchTouchEvent(it); it.recycle() }
            parent.requestDisallowInterceptTouchEvent(true)
            performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
            order.clear(); for (i in 0 until childCount) order += getChildAt(i)
            held = v; downX = e.x; downY = e.y
            v.animate().scaleX(1.08f).scaleY(1.08f).translationZ(dp(8).toFloat()).setDuration(120)
        }
    })

    override fun dispatchTouchEvent(e: MotionEvent): Boolean {
        val v = held
        if (v == null) { hold.onTouchEvent(e); return super.dispatchTouchEvent(e) }
        when (e.actionMasked) {
            MotionEvent.ACTION_MOVE -> drag(v, e.x - downX, e.y - downY)
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> { hold.onTouchEvent(e); drop(v, e.actionMasked == MotionEvent.ACTION_UP) }
        }
        return true
    }

    private fun drag(v: View, dx: Float, dy: Float) {
        v.translationX = dx.coerceIn(-v.left.toFloat(), (width - v.right).toFloat())
        v.translationY = dy.coerceIn(-v.top.toFloat(), (height - v.bottom).toFloat())
        val mx = v.x + v.width / 2; val my = v.y + v.height / 2
        val to = (0 until childCount - fixed).minBy { val a = x(it) + v.width / 2 - mx; val b = y(it) + high / 2 - my; a * a + b * b }
        if (order[to] === v) return
        order.remove(v); order.add(to, v)
        performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
        order.forEachIndexed { i, o -> if (o !== v) o.animate().translationX(x(i) - o.left.toFloat()).translationY(y(i) - o.top.toFloat()).setDuration(160) }
    }

    private fun drop(v: View, keep: Boolean) {
        held = null
        val from = indexOfChild(v)
        val to = if (keep) order.indexOf(v) else from
        val left = v.x; val top = v.y
        if (to != from) moved(from, to)
        for (i in 0 until childCount) getChildAt(i).let {
            if (i == to) { it.translationX = left - x(i); it.translationY = top - y(i); it.scaleX = 1.08f; it.scaleY = 1.08f; it.translationZ = dp(8).toFloat() }
            it.animate().translationX(0f).translationY(0f).scaleX(1f).scaleY(1f).translationZ(0f).setDuration(160)
        }
    }
}
