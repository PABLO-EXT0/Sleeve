package space.vortexmc.sleeve

import android.app.Dialog
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.text.InputFilter
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import androidx.core.graphics.ColorUtils
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.widget.doAfterTextChanged
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver

/** Write, change or remove the note on [m]. Only Cancel drops what was typed: closing the sheet or leaving the app keeps it. */
fun Screen.writeNote(m: Media, done: () -> Unit = {}) {
    val old = Notes.text(m) ?: ""
    val dialog = Dialog(this, android.R.style.Theme_DeviceDefault_Dialog_NoActionBar)
    val left = text("", 13f, colors.softInk).apply { accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE }
    val field = EditText(this).apply {
        setText(old); setSelection(text.length)
        hint = "What should you remember about it?"
        textSize = 17f; typeface = Fonts.sans; setTextColor(colors.ink); setHintTextColor(colors.softInk)
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
        filters = arrayOf(InputFilter.LengthFilter(Notes.LONGEST))
        minLines = 4; maxLines = 8; gravity = Gravity.TOP or Gravity.START
        setLineSpacing(0f, 1.15f)
        background = shape(ColorUtils.setAlphaComponent(colors.ink, 20), 18); setPadding(dp(16), dp(14), dp(16), dp(14))
        fun room() { val n = Notes.LONGEST - length(); left.text = if (n > 100) "" else if (n == 1) "1 letter left" else "$n letters left" }
        doAfterTextChanged { room() }
        room()
    }
    var keep = true
    fun save() = Notes.write(m, if (keep) field.text.toString() else old)
    fun plain(label: String, tap: () -> Unit) = text(label, 15f, colors.ink, Fonts.bold).apply {
        gravity = Gravity.CENTER; background = ripple(null); setPadding(dp(18), 0, dp(18), 0); isFocusable = true
        setOnClickListener { tap() }
    }
    val top = row(
        text("Note", 34f, colors.ink, Fonts.gothic).apply { ViewCompat.setAccessibilityHeading(this, true); setPadding(dp(8), 0, 0, 0) }, left,
    ).apply { left.layoutParams = LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = dp(14); marginEnd = dp(8) } }
    top.minimumHeight = dp(48)
    if (old.isNotEmpty()) top.addView(iconButton(R.drawable.ic_trash, "Remove note", colors.ink) {
        keep = false
        dialog.dismiss()
        Notes.write(m, "")
        notice("Note removed", "Undo") { Notes.write(m, old) }
    })
    val card = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL; isClickable = true
        background = GradientDrawable().apply { setColor(this@writeNote.colors.panel); val r = dp(30).toFloat(); cornerRadii = floatArrayOf(r, r, r, r, 0f, 0f, 0f, 0f) }
        addView(top)
        addView(field, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })
        addView(LinearLayout(context).apply {
            gravity = Gravity.END
            addView(plain("Cancel") { keep = false; save(); dialog.dismiss() }, LinearLayout.LayoutParams(-2, dp(48)))
            addView(button("Save") { dialog.dismiss() }.apply { setPadding(dp(28), 0, dp(28), 0) }, LinearLayout.LayoutParams(-2, dp(48)).apply { marginStart = dp(6) })
        }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(12) })
        insets { l, _, r, b -> setPadding(dp(16) + l, dp(14), dp(16) + r, dp(12) + b) }
    }
    dialog.setContentView(FrameLayout(this).apply {
        setOnClickListener { dialog.dismiss() }
        addView(card, FrameLayout.LayoutParams(minOf(resources.displayMetrics.widthPixels, dp(560)), -2, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL))
    })
    val watch = LifecycleEventObserver { _, e ->
        if (e == Lifecycle.Event.ON_STOP) save() else if (e == Lifecycle.Event.ON_DESTROY) dialog.dismiss()
    }
    lifecycle.addObserver(watch)
    dialog.setOnDismissListener {
        lifecycle.removeObserver(watch)
        if (keep) { save(); done() }
    }
    dialog.window!!.apply {
        setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        setLayout(-1, -1)
        addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
        setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE or WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        WindowCompat.setDecorFitsSystemWindows(this, false)
        WindowCompat.getInsetsController(this, decorView).isAppearanceLightNavigationBars = false
    }
    dialog.show()
    field.requestFocus()
}
