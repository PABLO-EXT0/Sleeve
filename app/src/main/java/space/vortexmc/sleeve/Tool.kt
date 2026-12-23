package space.vortexmc.sleeve

import android.graphics.Canvas
import android.view.MotionEvent
import android.view.View

/** One tab of the editor. Each tool lives in its own file and only talks to [EditorActivity]. */
abstract class Tool(val ed: EditorActivity, val icon: Int, val label: String) {
    /** The controls above the tab bar. Built once, the first time the tool opens. At most about 190dp tall. */
    abstract fun panel(): View
    /** Also called after undo and redo, so the controls must be set again from [EditorActivity.edit]. */
    open fun sync() {}
    open fun opened() {}
    open fun closed() {}
    /** True when the tool draws the photo itself and takes every touch, as cropping does. */
    open val ownsCanvas get() = false
    /** True while two fingers belong to the tool too, instead of zooming. It then gets every touch, with all its fingers. */
    open val wantsTwoFingers get() = false
    /** Drawn on top of the photo, in view pixels. */
    open fun draw(c: Canvas) {}
    /** One-finger touches. ACTION_CANCEL means a second finger came down: throw the unfinished gesture away. */
    open fun touch(e: MotionEvent): Boolean = true
    /** Returns true when the back gesture was used up inside the tool. */
    open fun back(): Boolean = false
}
