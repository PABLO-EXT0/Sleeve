package space.vortexmc.sleeve

import android.graphics.Bitmap
import android.os.Bundle
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.OnBackPressedCallback
import org.json.JSONObject
import java.util.concurrent.Executors

/** The photo editor. The tools change [edit]; this screen shows it, remembers the steps and saves the result. */
class EditorActivity : Screen() {
    lateinit var view: EditorView; private set
    /** The photo the recipe applies to. */
    lateinit var media: Media; private set
    /** The recipe as it is right now, including a slider that is still being dragged. */
    var edit = Edit(); private set
    var tool: Tool? = null; private set
    var busy = false; private set

    private val steps = ArrayList<Edit>()
    private var at = 0
    private var first = Edit()
    private lateinit var tools: List<Tool>
    private val panels = HashMap<Tool, View>()
    private lateinit var holder: FrameLayout
    private lateinit var tabs: LinearLayout
    private lateinit var undoButton: ImageView
    private lateinit var redoButton: ImageView
    private lateinit var compareButton: ImageView
    private lateinit var saveButton: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setUp()
        val open = Edits.begin(intent.getLongExtra("id", -1)) ?: return finish()
        media = open.original
        first = open.edit
        edit = savedInstanceState?.getString("edit")?.let { Edit.of(JSONObject(it)) } ?: first
        steps += first
        if (edit != first) { steps += edit; at = 1 }
        view = EditorView(this)
        tools = listOf(CropTool(this), FilterTool(this), LightTool(this), DrawTool(this), TextTool(this), MosaicTool(this), FrameTool(this))
        layout()
        choose(tools[savedInstanceState?.getInt("tool") ?: 0])
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() { if (tool?.back() != true) leave() }
        })
        worker.execute {
            val b = Edits.decode(this, media.uri, PREVIEW)
            runOnUiThread {
                if (isDestroyed) return@runOnUiThread
                if (b == null) { notice("This file can't be opened"); view.postDelayed({ finish() }, 1500) } else { view.show(b); tool?.sync() }
            }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        if (!::tools.isInitialized) return
        outState.putString("edit", edit.json().toString()); outState.putInt("tool", tools.indexOf(tool))
    }

    private fun layout() {
        undoButton = iconButton(R.drawable.ic_undo, "Undo") { go(at - 1) }
        redoButton = iconButton(R.drawable.ic_redo, "Redo") { go(at + 1) }
        compareButton = iconButton(R.drawable.ic_compare, "Hold to see the original") {}.apply {
            setOnTouchListener { v, e ->
                when (e.actionMasked) {
                    MotionEvent.ACTION_DOWN -> { view.plain = true; v.isPressed = true }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> { view.plain = false; v.isPressed = false }
                }
                true
            }
        }
        saveButton = button("Save") { save() }
        val head = row(iconButton(R.drawable.ic_close, "Close") { leave() }, View(this), undoButton, redoButton, compareButton, saveButton)
        (head.getChildAt(1).layoutParams as LinearLayout.LayoutParams).apply { width = 0; height = 1; weight = 1f }
        (saveButton.layoutParams as LinearLayout.LayoutParams).marginStart = dp(6)
        holder = FrameLayout(this)
        tabs = LinearLayout(this).apply {
            background = shape(colors.cream, 30)
            setPadding(dp(5), dp(5), dp(5), dp(5))
        }
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(colors.back)
            addView(head)
            addView(view, LinearLayout.LayoutParams(-1, 0, 1f))
            addView(holder, LinearLayout.LayoutParams(-1, -2))
            addView(tabs, LinearLayout.LayoutParams(-1, -2).apply { setMargins(dp(10), dp(8), dp(10), dp(10)) })
            insets { l, t, r, b -> setPadding(l, t, r, b); head.setPadding(dp(6), dp(6), dp(12), dp(6)) }
        }
        setContentView(FrameLayout(this).apply { addView(root) })
        buttons()
    }

    /** Also used by a tool to hand over to another one. */
    fun choose(t: Tool) {
        if (t === tool) return
        tool?.closed()
        tool = t
        val p = panels.getOrPut(t) { t.panel() }
        holder.removeAllViews()
        holder.addView(p, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM))
        p.alpha = 0f; p.translationY = dp(12).toFloat()
        p.animate().alpha(1f).translationY(0f).setDuration(180)
        tabs.removeAllViews()
        for (x in tools) tabs.addView(tool(x.icon, x.label, if (x === t) colors.onInk else colors.ink) { it.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP); choose(x) }.apply {
            isSelected = x === t
            if (x === t) background = shape(colors.ink, 24)
            layoutParams = LinearLayout.LayoutParams(0, dp(56), 1f)
        })
        view.resetZoom()
        t.opened(); t.sync()
        view.refresh()
    }

    // The recipe

    /** While a finger is still moving. Shows at once, but isn't a step yet. */
    fun preview(e: Edit) { edit = e; view.refresh() }

    /** One finished change, which undo takes back in one go. */
    fun commit(e: Edit = edit) {
        edit = e
        if (steps[at] != e) {
            while (steps.size > at + 1) steps.removeAt(steps.size - 1)
            steps += e
            if (steps.size > 200) steps.removeAt(0)
            at = steps.size - 1
        }
        view.refresh(); buttons()
    }

    private fun go(to: Int) {
        if (to !in steps.indices || busy) return
        at = to; edit = steps[to]
        view.refresh(); tool?.sync(); buttons()
    }

    private fun buttons() {
        fun set(v: View, on: Boolean) { v.isEnabled = on; v.alpha = if (on) 1f else 0.35f }
        set(undoButton, at > 0); set(redoButton, at < steps.size - 1)
        set(saveButton, edit != first && !busy)
    }

    private fun leave() {
        if (busy) return
        if (edit == first) finish() else ask("Leave without saving?", "Your changes to this photo will be lost.", "Leave") { finish() }
    }

    private fun save() {
        if (busy || view.photo == null) return
        tool?.closed(); tool?.opened()
        busy = true; buttons(); saveButton.text = "Saving"
        Edits.save(this, media, intent.getLongExtra("id", -1), edit) { made ->
            busy = false
            if (isDestroyed) return@save
            saveButton.text = "Save"; buttons()
            if (made == null) notice("Couldn't save. Your changes are still here, so you can try again.") else { ViewerActivity.lastSeen = made; setResult(RESULT_OK); finish() }
        }
    }

    companion object {
        /** The longer side of the preview, in pixels. */
        const val PREVIEW = 1600
        private val worker = Executors.newSingleThreadExecutor()
    }
}
