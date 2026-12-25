package space.vortexmc.sleeve

import android.app.Activity
import android.app.AlertDialog
import android.app.Dialog
import android.content.Context
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.InsetDrawable
import android.graphics.drawable.RippleDrawable
import android.text.InputType
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.WindowManager
import android.view.WindowManager.LayoutParams.FLAG_SECURE
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.core.content.res.ResourcesCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import space.vortexmc.sleeve.Motion.pop
import space.vortexmc.sleeve.Motion.rise
import space.vortexmc.sleeve.Motion.springy

val Context.density get() = resources.displayMetrics.density
fun Context.dp(v: Int) = (v * density + 0.5f).toInt()
fun View.dp(v: Int) = context.dp(v)

class Colors(black: Boolean = false) {
    val dark = true
    val back = if (black) Color.BLACK else 0xFF161210.toInt()
    val raised = 0xFF2A2320.toInt()
    val empty = 0xFF2A2320.toInt()
    val text = 0xFFFFF5E0.toInt()
    val soft = 0xFFBDB09C.toInt()
    val line = 0xFF3A312C.toInt()
    val mark = 0xFFFFC93A.toInt()
    val onMark = 0xFF1A1206.toInt()
    val active = mark
    /** Bars, sheets and dialogs are [panel] with [ink] on them, and what is chosen in them is [picked] with [onPicked]. All dark. */
    val panel = 0xFF241E1B.toInt()
    val ink = 0xFFFFF5E0.toInt()
    val softInk = 0xFFBDB09C.toInt()
    val picked = 0xFF4A3D33.toInt()
    val onPicked = mark
    /** For lines, knobs and words on photos and strong colours, and for what goes on light ones. */
    val light = 0xFFFFF5E0.toInt()
    val deep = 0xFF1A1206.toInt()
    /** For throwing away and keeping, with [light] on them. */
    val bin = 0xFFD63C26.toInt()
    val keep = 0xFF1F8A52.toInt()
}

object Fonts {
    lateinit var sans: Typeface; lateinit var bold: Typeface; lateinit var gothic: Typeface
    private var ready = false
    fun init(c: Context) {
        if (ready) return
        sans = ResourcesCompat.getFont(c, R.font.sans)!!
        bold = ResourcesCompat.getFont(c, R.font.sans_bold)!!
        gothic = ResourcesCompat.getFont(c, R.font.gothic)!!
        ready = true
    }
}

abstract class Screen : ComponentActivity() {
    lateinit var colors: Colors
    /** Full-screen photos can sit on plain black. */
    protected open val onBlack = false
    val actions = Actions(this)
    private var front: Dialog? = null

    /** Sheets and questions are windows of their own, so they have to be kept out of screenshots too if this screen is. */
    fun track(d: Dialog) { front = d; d.window!!.setFlags(window.attributes.flags and FLAG_SECURE, FLAG_SECURE) }
    fun closeDialog() { front?.dismiss(); front = null }

    override fun attachBaseContext(base: Context) {
        super.attachBaseContext(base)
        applyOverrideConfiguration(Configuration().apply { uiMode = Configuration.UI_MODE_NIGHT_YES })
    }

    protected fun setUp() {
        Fonts.init(this)
        colors = Colors(onBlack)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        window.isNavigationBarContrastEnforced = false
        WindowCompat.getInsetsController(window, window.decorView).apply {
            isAppearanceLightStatusBars = false
            isAppearanceLightNavigationBars = false
        }
        if (!onBlack) window.decorView.setBackgroundColor(colors.back)
    }

    override fun onResume() {
        super.onResume()
        if (!isFinishing) Actions.unsaid?.let { Actions.unsaid = null; it(this) }
    }
}

fun View.shape(color: Int, radius: Int) = GradientDrawable().apply { setColor(color); cornerRadius = dp(radius).toFloat() }

fun Screen.text(s: CharSequence, size: Float = 15f, color: Int = colors.text, font: Typeface = Fonts.sans) = TextView(this).apply {
    text = s; textSize = size; setTextColor(color); typeface = font; includeFontPadding = false
}

fun Screen.iconButton(icon: Int, label: String, tint: Int = colors.text, tap: (View) -> Unit) = ImageView(this).apply {
    setImageResource(icon)
    imageTintList = ColorStateList.valueOf(tint)
    scaleType = ImageView.ScaleType.CENTER
    contentDescription = label
    tooltipText = label
    background = ripple(null)
    isFocusable = true
    layoutParams = LinearLayout.LayoutParams(dp(48), dp(48))
    setOnClickListener(tap)
    springy(0.85f)
}

fun Screen.ripple(content: Int?, radius: Int = 24): RippleDrawable {
    fun shape(c: Int) = GradientDrawable().apply { setColor(c); cornerRadius = dp(radius).toFloat() }
    return RippleDrawable(ColorStateList.valueOf(colors.soft and 0xFFFFFF or 0x33000000), content?.let(::shape), shape(Color.WHITE))
}

/** An icon with its name underneath, for the bars at the bottom. */
fun Screen.tool(icon: Int, label: String, tint: Int = colors.text, tap: (View) -> Unit) = LinearLayout(this).apply {
    orientation = LinearLayout.VERTICAL
    gravity = Gravity.CENTER
    background = ripple(null, 12)
    isFocusable = true
    addView(ImageView(context).apply {
        setImageResource(icon); imageTintList = ColorStateList.valueOf(tint)
    }, LinearLayout.LayoutParams(dp(24), dp(24)))
    addView(text(label, 12f, tint).apply {
        gravity = Gravity.CENTER; setPadding(0, dp(5), 0, 0); maxLines = 1; ellipsize = TextUtils.TruncateAt.END
    })
    contentDescription = label
    layoutParams = LinearLayout.LayoutParams(0, dp(64), 1f)
    setOnClickListener(tap)
    springy(0.9f)
}

fun Screen.row(vararg views: View) = LinearLayout(this).apply {
    gravity = Gravity.CENTER_VERTICAL
    views.forEach(::addView)
}

fun Screen.button(label: String, tap: () -> Unit) = text(label, 15f, colors.onMark, Fonts.bold).apply {
    gravity = Gravity.CENTER
    background = ripple(colors.mark, 24)
    setPadding(dp(24), dp(14), dp(24), dp(14))
    isFocusable = true
    setOnClickListener { tap() }
    springy(0.94f)
}

/** The picture of a [tool], for when it was just chosen. */
fun View.popIcon(from: Float = 0.7f) = ((this as? ViewGroup)?.getChildAt(0) ?: this).pop(from)

fun View.insets(block: (l: Int, t: Int, r: Int, b: Int) -> Unit) {
    ViewCompat.setOnApplyWindowInsetsListener(this) { _, i ->
        val s = i.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
        val ime = i.getInsets(WindowInsetsCompat.Type.ime())
        block(s.left, s.top, s.right, maxOf(s.bottom, ime.bottom))
        i
    }
}

/** A dark sheet of choices that slides up from the bottom. Anything added to [list] by hand should be [Colors.ink] too. */
class Sheet(private val s: Screen, title: String? = null) {
    val dialog = Dialog(s, android.R.style.Theme_DeviceDefault_Dialog_NoActionBar)
    val list = LinearLayout(s).apply { orientation = LinearLayout.VERTICAL }

    init {
        if (title != null) list.addView(s.text(title, 34f, s.colors.ink, Fonts.gothic).apply {
            setPadding(dp(24), dp(2), dp(24), dp(12)); maxLines = 1; ellipsize = TextUtils.TruncateAt.MIDDLE
            ViewCompat.setAccessibilityHeading(this, true)
        })
    }

    fun item(label: String, icon: Int? = null, detail: String? = null, on: Boolean = false, tap: () -> Unit): Sheet {
        val r = LinearLayout(s).apply {
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(52)
            setPadding(dp(24), dp(8), dp(24), dp(8))
            background = s.ripple(null, 0)
            isFocusable = true
            setOnClickListener { dialog.dismiss(); tap() }
        }
        if (icon != null) r.addView(ImageView(s).apply {
            setImageResource(icon); imageTintList = ColorStateList.valueOf(s.colors.ink)
        }, LinearLayout.LayoutParams(s.dp(24), s.dp(24)).apply { marginEnd = s.dp(20) })
        r.addView(LinearLayout(s).apply {
            orientation = LinearLayout.VERTICAL
            addView(s.text(label, 16f, s.colors.ink))
            if (detail != null) addView(s.text(detail, 13f, s.colors.softInk).apply { setPadding(0, dp(4), 0, 0) })
        }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        if (on) {
            r.addView(ImageView(s).apply {
                setImageResource(R.drawable.ic_check); imageTintList = ColorStateList.valueOf(s.colors.ink)
            }, LinearLayout.LayoutParams(s.dp(24), s.dp(24)))
            r.isSelected = true
        }
        list.addView(r)
        return this
    }

    /** Puts an app's own icon, in its colours, on the row added last. */
    fun picture(own: Drawable) {
        ((list.getChildAt(list.childCount - 1) as ViewGroup).getChildAt(0) as ImageView).apply { imageTintList = null; setImageDrawable(own) }
    }

    /** Stays until [close]. */
    fun hold() = apply { dialog.setCancelable(false) }
    fun close() = dialog.dismiss()

    fun note(t: String): Sheet {
        list.addView(s.text(t, 13f, s.colors.softInk, Fonts.bold).apply { setPadding(dp(24), dp(18), dp(24), dp(6)) })
        return this
    }

    fun show() {
        val body = LinearLayout(s).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply {
                setColor(s.colors.panel)
                val r = dp(30).toFloat(); cornerRadii = floatArrayOf(r, r, r, r, 0f, 0f, 0f, 0f)
            }
            setPadding(0, dp(22), 0, dp(14))
            // Long lists scroll, and always leave a bit of the screen behind them in sight.
            addView(object : ScrollView(s) {
                override fun onMeasure(w: Int, h: Int) = super.onMeasure(w, MeasureSpec.makeMeasureSpec(resources.displayMetrics.heightPixels * 3 / 4, MeasureSpec.AT_MOST))
            }.apply { addView(list) })
            insets { _, _, _, b -> setPadding(0, dp(22), 0, dp(14) + b) }
        }
        dialog.setContentView(body)
        dialog.window!!.apply {
            setGravity(Gravity.BOTTOM)
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            setLayout(minOf(s.resources.displayMetrics.widthPixels, s.dp(560)), WRAP_CONTENT)
            setWindowAnimations(android.R.style.Animation_InputMethod)
            addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
            WindowCompat.setDecorFitsSystemWindows(this, false)
            WindowCompat.getInsetsController(this, decorView).isAppearanceLightNavigationBars = false
        }
        s.track(dialog)
        dialog.show()
        // The rows follow the sheet one after the other. They can be tapped at once.
        for (i in 0 until minOf(list.childCount, 12)) list.getChildAt(i).rise(10 + 5 * i, fade = false)
    }
}

private fun Screen.question() = AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)

private fun AlertDialog.dress(s: Screen) {
    window!!.setBackgroundDrawable(InsetDrawable(window!!.decorView.shape(s.colors.panel, 30), s.dp(20)))
    for (b in listOf(AlertDialog.BUTTON_POSITIVE, AlertDialog.BUTTON_NEGATIVE)) getButton(b)?.apply { setTextColor(s.colors.ink); typeface = Fonts.bold; isAllCaps = false }
}

fun Screen.ask(title: String, message: String?, yes: String, then: () -> Unit) {
    question().setTitle(title).setMessage(message)
        .setPositiveButton(yes) { _, _ -> then() }.setNegativeButton("Cancel", null).create().also(::track).apply { show(); dress(this@ask) }
}

/** [tidy] returns null for what can't be used. */
fun Screen.askName(title: String, initial: String, yes: String, tidy: (String) -> String? = ::clean, then: (String) -> Unit) {
    val field = EditText(this).apply {
        setText(initial); selectAll(); typeface = Fonts.sans; setTextColor(colors.ink)
        backgroundTintList = ColorStateList.valueOf(colors.ink)
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
        imeOptions = EditorInfo.IME_ACTION_DONE
        isSingleLine = true
    }
    val box = FrameLayout(this).apply { setPadding(dp(20), dp(8), dp(20), 0); addView(field) }
    val d = question().setTitle(title).setView(box)
        .setPositiveButton(yes) { _, _ -> tidy(field.text.toString())?.let(then) }.setNegativeButton("Cancel", null).create()
    d.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE)
    // A name typed behind the lock isn't for screenshots, or for the keyboard to remember.
    if (window.attributes.flags and FLAG_SECURE != 0) field.imeOptions = field.imeOptions or EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
    track(d)
    d.show()
    d.dress(this)
    field.requestFocus()
}

/** Names that would break a folder or file path lose the characters that do it. */
fun clean(name: String): String? =
    name.replace(Regex("[\\\\/:*?\"<>|\\p{Cntrl}]"), " ").trim().trim('.').take(80).trim().ifEmpty { null }

/** One line at the bottom of the screen, with an optional button. */
fun Activity.notice(message: String, action: String? = null, tap: () -> Unit = {}) {
    val s = this as Screen
    val root = findViewById<ViewGroup>(android.R.id.content)
    root.findViewWithTag<View>("notice")?.let(root::removeView)
    val bar = s.row(s.text(message, 15f, s.colors.onMark, Fonts.bold).apply { setPadding(0, dp(17), dp(8), dp(17)) }).apply {
        tag = "notice"
        background = shape(s.colors.mark, 26)
        setPadding(dp(20), 0, dp(6), 0)
        elevation = dp(6).toFloat()
        accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
    }
    (bar.getChildAt(0).layoutParams as LinearLayout.LayoutParams).apply { width = 0; weight = 1f }
    if (action != null) bar.addView(s.text(action, 15f, s.colors.onMark, Fonts.bold).apply {
        gravity = Gravity.CENTER; minHeight = dp(44); setPadding(dp(18), 0, dp(18), 0)
        background = s.ripple(0x387F7F7F, 22)
        setOnClickListener { root.removeView(bar); tap() }
    })
    // Screens with a floating bar have the notice right above it.
    val dock = root.findViewWithTag<View>("dock")?.takeIf { it.visibility != View.GONE && it.height > 0 }
    val low = ViewCompat.getRootWindowInsets(root)?.getInsets(WindowInsetsCompat.Type.systemBars())?.bottom ?: 0
    root.addView(bar, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT, Gravity.BOTTOM).apply {
        setMargins(dp(12), 0, dp(12), if (dock != null) root.height - dock.top + dp(10) else low + dp(76))
    })
    bar.alpha = 0f; bar.translationY = dp(24).toFloat()
    bar.animate().alpha(1f).translationY(0f).setDuration(320).setInterpolator(android.view.animation.OvershootInterpolator(1.6f))
    bar.postDelayed({ bar.animate().alpha(0f).translationY(bar.dp(16).toFloat()).setDuration(160).withEndAction { root.removeView(bar) } }, if (action != null) 8000 else 3000)
}
