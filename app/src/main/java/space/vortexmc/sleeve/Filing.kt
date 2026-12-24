package space.vortexmc.sleeve

import android.animation.ValueAnimator
import android.graphics.RectF
import android.os.Build
import android.view.HapticFeedbackConstants
import kotlin.math.abs

/**
 * Putting the photo in front into an album: pulled up, its card gets small and follows the finger, and is dropped on an album in the [Tray].
 * A quick swipe leaves the photo above the open tray instead, to tap an album.
 */
class Filing(private val v: ViewerActivity) {
    private enum class State { OFF, HELD, OPEN, BUSY }

    val tray = Tray(v)
    private var state = State.OFF
    val on get() = state != State.OFF
    val open get() = state == State.OPEN
    /** It moves by itself or waits for Android's question, and fingers have to wait too. */
    val busy get() = state == State.BUSY

    private val pager get() = v.pager
    private val card = RectF()
    private var x0 = 0f
    private var y0 = 0f
    private var far = 0f
    // Where the card is: its middle, its size, and how much it leans.
    private var cx = 0f
    private var cy = 0f
    private var k = 1f
    private var lean = 0f
    // What is left of the way to the finger, when the photo is taken up again.
    private var offX = 0f
    private var offY = 0f
    private var offK = 0f
    private var motion: ValueAnimator? = null
    private var w = 0
    private var h = 0
    private var ceiling = 0f

    fun arrange(w: Int, h: Int, l: Int, t: Int, r: Int, b: Int) {
        tray.arrange(w, h, l, r, b)
        ceiling = t + v.dp(10).toFloat()
        val turned = this.w != 0 && (w != this.w || h != this.h)
        this.w = w; this.h = h
        if (turned) pager.post { if (on && !busy) { motion?.cancel(); reset() } }
    }

    /** Only from the plain card, and only photos that belong to the phone. */
    fun fits(p: Page) = v.files && v.focus == 0f && !p.zoomed && !p.flying

    /** Finishes a card that is still on its way back, so nothing has to wait for it. */
    fun hurry() { if (state == State.OFF) motion?.end() }

    fun begin(p: Page, x: Float, y: Float) {
        hurry()
        x0 = x; y0 = y; far = 0f; offX = 0f; offY = 0f; offK = 0f
        card.set(p.seen)
        state = State.HELD
        tray.fill()
        pager.translationZ = 1f
        v.showBars()
    }

    /** The photo is waiting above the tray and a finger takes it. */
    fun grab(x: Float, y: Float) {
        motion?.cancel()
        val fromX = cx; val fromY = cy; val fromK = k
        x0 = x; far = FAR * v.density; y0 = y + far
        state = State.HELD
        pager.translationZ = 1f
        offX = 0f; offY = 0f; offK = 0f
        move(x, y)
        val wayX = fromX - cx; val wayY = fromY - cy; val wayK = fromK - k
        motion = v.run(180) { offX = wayX * (1 - it); offY = wayY * (1 - it); offK = wayK * (1 - it); move(lastX, lastY) }
    }

    fun onPhoto(x: Float, y: Float) = abs(x - cx) < card.width() * k / 2 && abs(y - cy) < card.height() * k / 2

    private var lastX = 0f
    private var lastY = 0f

    fun move(x: Float, y: Float) {
        if (state != State.HELD) return
        lastX = x; lastY = y
        far = maxOf(far, y0 - y)
        val t = (far / (FAR * v.density)).coerceIn(0f, 1f)
        val q = t * (2 - t)
        val small = minOf(v.dp(140) / card.height(), v.dp(120) / card.width(), 0.6f)
        val size = mix(1f, small, q) + offK
        // At first the finger holds the spot it touched. Small, the photo sits on top of the finger, so the albums and their names stay in view.
        val above = (minOf(y - v.dp(16), tray.edge - v.dp(16)) - card.height() * size / 2).coerceAtLeast(ceiling + card.height() * size / 2)
        put(mix(x + (card.centerX() - x0) * size, x, q) + offX, mix(y + (card.centerY() - y0) * size, above, q) + offY, size, -3f * q)
        v.others = (1 - t * 2.5f).coerceAtLeast(0f)
        if (far > RISE * v.density) tray.rise()
        tray.aim(if (tray.up) tray.at(x, y).takeIf { it >= 0 && !here(it) } ?: -1 else -1)
    }

    private fun here(i: Int) = v.now()?.let(tray.slot(i)::holds) == true

    private fun put(x: Float, y: Float, size: Float, turn: Float) {
        cx = x; cy = y; k = size; lean = turn
        pager.pivotX = card.centerX(); pager.pivotY = card.centerY()
        pager.translationX = x - card.centerX(); pager.translationY = y - card.centerY()
        pager.scaleX = size; pager.scaleY = size; pager.rotation = turn
    }

    /** [vy] is how fast the finger was, down being positive. */
    fun drop(x: Float, y: Float, vy: Float, up: Boolean) {
        if (state != State.HELD) return
        val i = tray.aimed
        val fast = vy < -700 * v.density && far > 16 * v.density
        when {
            up && i >= 0 -> choose(i)
            up && (fast || tray.up && tray.empty) -> rest()
            else -> {
                if (up && tray.up) tray.at(x, y).let { if (it >= 0 && here(it)) v.notice("Already in ${tray.slot(it).name}") }
                back()
            }
        }
    }

    private fun glide(x: Float, y: Float, size: Float, turn: Float, ms: Long, step: (Float) -> Unit = {}, done: () -> Unit = {}) {
        motion?.cancel()
        val x1 = cx; val y1 = cy; val k1 = k; val l1 = lean
        motion = v.run(ms, done) { put(mix(x1, x, it), mix(y1, y, it), mix(k1, size, it), mix(l1, turn, it)); step(it) }
    }

    /** The tray stays open with the photo above it. */
    private fun rest() {
        state = State.OPEN
        tray.rise()
        refresh()
        val o = v.others
        if (o > 0) v.run(160) { if (on) v.others = o * (1 - it) }
    }

    /** Fits the photo above the tray. */
    fun refresh() {
        if (!open) return
        val room = h - tray.high - v.dp(12) - ceiling
        val size = minOf(room / card.height(), (w - v.dp(80)) / card.width(), 0.8f)
        pager.translationZ = 0f
        glide(w / 2f, ceiling + room / 2, size, 0f, 260)
    }

    /** Everything as it was. */
    fun back() {
        if (!on) return
        state = State.OFF
        tray.sink()
        val o = v.others; val a = pager.alpha
        v.showBars()
        glide(card.centerX(), card.centerY(), 1f, 0f, 240, { v.others = mix(o, 1f, it); pager.alpha = mix(a, 1f, it) }) { reset() }
    }

    private fun reset() {
        state = State.OFF
        tray.sink()
        motion = null
        pager.translationX = 0f; pager.translationY = 0f; pager.scaleX = 1f; pager.scaleY = 1f; pager.rotation = 0f; pager.alpha = 1f; pager.translationZ = 0f
        v.others = 1f
        v.showBars()
        v.update()
    }

    fun choose(i: Int) {
        val m = v.now() ?: return back()
        val slot = tray.slot(i)
        if (busy) return
        if (here(i)) { v.notice("Already in ${slot.name}"); return back() }
        state = State.BUSY
        v.playback.pause()
        pager.translationZ = 1f
        tray.aim(i)
        tray.performHapticFeedback(HapticFeedbackConstants.CONFIRM)
        val spot = tray.spot(i)
        val size = minOf(spot.width() / card.width(), spot.height() / card.height())
        // It lies on the album while Android may be asking, and then goes in.
        glide(spot.centerX(), spot.centerY(), size, -3f, 200)
        val asked = !v.actions.silent
        var failed = false
        v.actions.send(listOf(m), slot.path, slot.volume, true, done = {
            glide(spot.centerX(), spot.centerY(), size * 0.85f, 0f, 170, { pager.alpha = 1 - ((it - 0.5f) * 2).coerceAtLeast(0f) }) {
                if (failed) back() else { tray.take(i, m); next() }
            }
        }, refused = ::back, ended = {
            failed = it == 0
            if (failed && !busy) v.goBackTo(m.id) else if (!failed && asked) offer()
        }, undone = {
            // An album made for this photo goes away with it, but stays in the tray.
            if (slot.fresh) Prefs.tray = Prefs.tray.map { if (it.path == slot.path && it.volume == slot.volume) slot else it }
            v.goBackTo(m.id)
        })
    }

    private fun next() {
        state = State.OFF
        tray.sink(160)
        v.turnPast()
        put(card.centerX(), card.centerY(), 1f, 0f)
        pager.translationZ = 0f
        v.others = 1f
        v.showBars()
        motion = v.run(260, ::reset) {
            pager.alpha = it; pager.translationY = v.dp(70) * (1 - it)
            pager.scaleX = mix(0.9f, 1f, it); pager.scaleY = pager.scaleX
        }
    }

    /** After a few photos that Android asked about, there is a way to stop that. It is only offered once. */
    private fun offer() {
        if (Build.VERSION.SDK_INT < 31) return
        Prefs.filed++
        if (Prefs.filed != 3) return
        tray.postDelayed({
            if (!v.isDestroyed) v.ask("Stop asking every time?", "Turn on Media management for Sleeve, and Android lets it move and delete photos without asking. Deleted photos still go to the trash first.", "Open settings") { v.actions.askForSilence() }
        }, 700)
    }

    private companion object {
        /** How far up the photo is at its smallest, and where the tray starts to come, in dp. */
        const val FAR = 110f
        const val RISE = 36f
    }
}
