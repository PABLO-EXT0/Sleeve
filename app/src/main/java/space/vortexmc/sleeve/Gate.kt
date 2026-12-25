package space.vortexmc.sleeve

import android.animation.ObjectAnimator
import android.annotation.SuppressLint
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Paint
import android.text.InputType
import android.text.TextUtils
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.KeyEvent
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Space
import android.widget.TextView
import androidx.core.view.ViewCompat
import androidx.core.widget.doAfterTextChanged

/** One dot for every digit typed. */
@SuppressLint("ViewConstructor")
private class PinDots(private val s: Screen) : View(s) {
    var n = 0; set(v) { if (field != v) { field = v; contentDescription = if (v == 1) "1 digit entered" else "$v digits entered"; invalidate() } }
    private val full = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = s.colors.mark }
    private val free = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = s.colors.softInk }
    init { accessibilityLiveRegion = ACCESSIBILITY_LIVE_REGION_POLITE; isScreenReaderFocusable = true; contentDescription = "No digits entered" }

    override fun onDraw(c: Canvas) {
        // Four empty places, because that is the least. The real length isn't given away.
        val all = maxOf(4, n)
        val step = minOf(dp(28).toFloat(), width.toFloat() / all)
        for (i in 0 until all) c.drawCircle(width / 2f + (i - (all - 1) / 2f) * step, height / 2f, minOf(dp(8).toFloat(), step * 0.36f), if (i < n) full else free)
    }
}

/** What stands in front of the locked album: the explanation, the keypad, or a password field. It covers everything behind it. */
@SuppressLint("ViewConstructor", "SetTextI18n")
class Gate(private val s: Screen, private val back: () -> Unit) : LinearLayout(s) {
    private val title = s.text("", 60f, font = Fonts.gothic).apply { ViewCompat.setAccessibilityHeading(this, true) }
    private val message = s.text("", 16f, s.colors.soft).apply { setLineSpacing(0f, 1.25f); accessibilityLiveRegion = ACCESSIBILITY_LIVE_REGION_POLITE }
    private val dots = PinDots(s)
    private val links = LinearLayout(s).apply { gravity = Gravity.CENTER }
    private val field = EditText(s).apply {
        typeface = Fonts.sans; textSize = 18f; setTextColor(s.colors.ink); setHintTextColor(s.colors.softInk); hint = "Password"; isSingleLine = true
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        imeOptions = EditorInfo.IME_ACTION_DONE or EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING or EditorInfo.IME_FLAG_NO_EXTRACT_UI
        typeface = Fonts.sans; background = null; isSaveEnabled = false
        importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO
        setOnEditorActionListener { _, _, _ -> enter(); true }
        doAfterTextChanged { if (!it.isNullOrEmpty()) say(plain) }
    }
    private val pill = s.row(field, s.iconButton(R.drawable.ic_check, "OK", s.colors.onPicked) { enter() }.apply { background = s.ripple(s.colors.picked, 22) }).apply {
        background = shape(s.colors.panel, 30); setPadding(dp(18), dp(6), dp(6), dp(6))
        field.layoutParams = LayoutParams(0, dp(48), 1f)
    }
    private val points = LinearLayout(s).apply { orientation = VERTICAL }
    private val words = LinearLayout(s).apply {
        orientation = VERTICAL
        addView(s.iconButton(R.drawable.ic_back, "Back", s.colors.ink) { back() }.apply { background = s.ripple(s.colors.panel, 24) }, LayoutParams(dp(48), dp(48)).apply { setMargins(dp(14), dp(8), dp(14), dp(10)) })
        addView(title.apply { setPadding(dp(18), 0, dp(18), 0) })
        addView(message.apply { setPadding(dp(18), dp(8), dp(18), 0) })
        addView(ScrollView(s).apply { addView(points) }, LayoutParams(-1, 0, 1f))
        addView(Space(s), LayoutParams(-1, 0, 1f))
        addView(dots, LayoutParams(-1, dp(40)))
        addView(pill, LayoutParams(-1, -2).apply { setMargins(dp(14), dp(12), dp(14), dp(6)) })
        addView(links, LayoutParams(-1, -2).apply { setMargins(dp(6), dp(10), dp(6), dp(6)) })
    }
    private val hollow = words.getChildAt(4)
    private val list = words.getChildAt(3)
    private val pad = LinearLayout(s).apply {
        orientation = VERTICAL
        background = shape(s.colors.panel, 30)
        setPadding(dp(6), dp(6), dp(6), dp(6))
        for (line in listOf("123", "456", "789", "<0>")) addView(LinearLayout(s).apply { for (k in line) addView(key(k), LayoutParams(0, -1, 1f).apply { setMargins(dp(3), dp(3), dp(3), dp(3)) }) })
    }
    private val start = s.button("") { begin() }.apply { textSize = 17f; background = s.ripple(s.colors.mark, 30); minHeight = dp(60) }
    private val low = LinearLayout(s).apply { gravity = Gravity.CENTER; isBaselineAligned = false; addView(pad); addView(start) }

    private val typed = CharArray(32)
    private var n = 0
    private var plain = ""
    private var on = true
    private var then: (CharArray) -> Unit = {}
    private var begin: () -> Unit = {}

    init {
        setBackgroundColor(s.colors.back)
        isClickable = true
        addView(words); addView(low)
        insets { l, t, r, b -> setPadding(l, t, r, b) }
        arrange()
    }

    /** A phone on its side has the keys beside the words. */
    fun arrange() {
        val c = resources.configuration
        val wide = c.orientation == Configuration.ORIENTATION_LANDSCAPE && c.screenHeightDp < 480
        orientation = if (wide) HORIZONTAL else VERTICAL
        words.layoutParams = if (wide) LayoutParams(0, -1, 1f) else LayoutParams(-1, 0, 1f)
        low.layoutParams = if (wide) LayoutParams(dp(340), -1) else LayoutParams(-1, -2)
        val tall = dp(((c.screenHeightDp - if (wide) 60 else 430) / 4).coerceIn(56, 80))
        for (i in 0 until pad.childCount) pad.getChildAt(i).layoutParams = LayoutParams(-1, tall)
        pad.layoutParams = LayoutParams(minOf(dp(c.screenWidthDp - 28), dp(if (wide) 312 else 420)), -2).apply { setMargins(dp(14), dp(6), dp(14), dp(14)) }
        start.layoutParams = LayoutParams(-1, -2).apply { setMargins(dp(14), 0, dp(14), dp(14)) }
    }

    private fun key(k: Char): View = when (k) {
        '<' -> icon(R.drawable.ic_backspace, "Delete digit", s.colors.ink).apply {
            setOnClickListener { feel(it); if (n > 0) typed[--n] = '\u0000'; dots.n = n }
            setOnLongClickListener { clear(); true }
        }
        '>' -> icon(R.drawable.ic_check, "OK", s.colors.onPicked).apply { background = s.ripple(s.colors.picked, 24); setOnClickListener { feel(it); enter() } }
        else -> s.text(k.toString(), 38f, s.colors.ink, Fonts.gothic).apply {
            gravity = Gravity.CENTER; background = s.ripple(s.colors.ink and 0xFFFFFF or 0x0F000000, 24); isFocusable = true
            setOnClickListener { feel(it); type(k) }
        }
    }

    private fun icon(icon: Int, label: String, tint: Int) = ImageView(s).apply {
        setImageResource(icon); imageTintList = ColorStateList.valueOf(tint); scaleType = ImageView.ScaleType.CENTER
        contentDescription = label; background = s.ripple(null, 24); isFocusable = true
    }

    private fun feel(v: View) = v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
    private fun type(k: Char) { if (!on || n == typed.size) return; if (n == 0) say(plain); typed[n++] = k; dots.n = n }

    /** Digits from a real keyboard. */
    fun key(code: Int): Boolean {
        if (pad.visibility != VISIBLE) return false
        when (code) {
            in KeyEvent.KEYCODE_0..KeyEvent.KEYCODE_9 -> type('0' + (code - KeyEvent.KEYCODE_0))
            in KeyEvent.KEYCODE_NUMPAD_0..KeyEvent.KEYCODE_NUMPAD_9 -> type('0' + (code - KeyEvent.KEYCODE_NUMPAD_0))
            KeyEvent.KEYCODE_DEL -> if (n > 0) { typed[--n] = '\u0000'; dots.n = n }
            else -> return false
        }
        return true
    }

    private fun enter() {
        if (!on) return
        val code = if (pill.visibility == VISIBLE) CharArray(field.length()).also { TextUtils.getChars(field.text, 0, it.size, it, 0) } else typed.copyOf(n)
        if (code.size < 4) { fail(if (pill.visibility == VISIBLE) "It has at least 4 characters." else "It has at least 4 digits."); return }
        clear()
        then(code)
    }

    private fun clear() { typed.fill('\u0000'); n = 0; dots.n = 0; field.text.clear() }

    // What it shows

    private fun show(name: String, text: String, dots: Boolean = false, field: Boolean = false, button: String? = null) {
        clear(); enable(true)
        title.text = name; plain = text; say(text)
        points.removeAllViews(); links.removeAllViews()
        this.dots.visibility = if (dots) VISIBLE else GONE; pad.visibility = this.dots.visibility
        pill.visibility = if (field) VISIBLE else GONE
        start.visibility = if (button != null) VISIBLE else GONE; start.text = button
        list.visibility = GONE; hollow.visibility = VISIBLE
        val keyboard = s.getSystemService(InputMethodManager::class.java)
        if (field) { this.field.requestFocus(); this.field.post { keyboard.showSoftInput(this.field, 0) } }
        else keyboard.hideSoftInputFromWindow(windowToken, 0)
    }

    /** Asks for a PIN, or for a password if [letters]. A [code] from someone else can be read while it is typed. */
    fun ask(name: String, text: String, letters: Boolean, more: List<Pair<String, () -> Unit>>, code: Boolean = false, then: (CharArray) -> Unit) {
        show(name, text, dots = !letters, field = letters)
        this.then = then
        field.hint = if (code) "Code" else "Password"
        field.inputType = InputType.TYPE_CLASS_TEXT or if (code) InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS else InputType.TYPE_TEXT_VARIATION_PASSWORD
        field.typeface = Fonts.sans // Android changes it together with the type.
        for ((label, tap) in more) link(label, tap)
    }

    private fun link(label: String, tap: () -> Unit) = links.addView(s.text(label, 14f, s.colors.text, Fonts.bold).apply {
        gravity = Gravity.CENTER; minHeight = dp(48); setPadding(dp(12), 0, dp(12), 0); background = s.ripple(null, 24); isFocusable = true
        setOnClickListener { tap() }
    })

    fun explain(name: String, lines: List<Pair<Int, String>>, button: String, more: List<Pair<String, () -> Unit>> = emptyList(), then: () -> Unit) {
        show(name, "", button = button)
        for ((label, tap) in more) link(label, tap)
        message.visibility = GONE; list.visibility = VISIBLE; hollow.visibility = GONE
        begin = then
        for ((icon, line) in lines) points.addView(s.row(
            ImageView(s).apply { setImageResource(icon); imageTintList = ColorStateList.valueOf(s.colors.mark); layoutParams = LayoutParams(dp(26), dp(26)) },
            s.text(line, 17f).apply { setLineSpacing(0f, 1.25f); layoutParams = LayoutParams(0, -2, 1f).apply { marginStart = dp(18) } },
        ).apply { setPadding(dp(18), dp(14), dp(18), dp(14)) })
    }

    /** Only words, while something is going on. */
    fun rest(name: String, text: String) = show(name, text)

    fun say(text: String) { if (message.text.toString() != text) message.text = text; message.setTextColor(s.colors.soft); message.visibility = if (text.isEmpty()) GONE else VISIBLE }

    fun fail(text: String) {
        clear()
        say(text); message.setTextColor(s.colors.mark)
        performHapticFeedback(HapticFeedbackConstants.REJECT)
        val k = dp(10).toFloat()
        ObjectAnimator.ofFloat(if (pill.visibility == VISIBLE) pill else dots, View.TRANSLATION_X, 0f, -k, k, -k, k, -k / 2, 0f).setDuration(380).start()
    }

    /** Off while the PIN is being checked or while there is a wait. */
    fun enable(yes: Boolean) {
        on = yes
        for (i in 0 until pad.childCount) (pad.getChildAt(i) as LinearLayout).let { r -> for (k in 0 until r.childCount) r.getChildAt(k).isEnabled = yes }
        pad.alpha = if (yes) 1f else 0.45f
        pill.alpha = pad.alpha; field.isEnabled = yes
    }
}
