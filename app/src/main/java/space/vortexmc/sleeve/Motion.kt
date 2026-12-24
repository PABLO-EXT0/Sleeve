package space.vortexmc.sleeve

import android.animation.AnimatorSet
import android.animation.ObjectAnimator
import android.animation.StateListAnimator
import android.view.View
import android.view.animation.DecelerateInterpolator
import android.view.animation.OvershootInterpolator

/*
 * Small movements that answer a touch. Nothing waits for them: what was asked for has already happened when they start. A phone that is
 * set to remove animations shows none of them, because Android then makes them all zero long.
 */
object Motion {
    /** Gives way under the finger, and springs back when it lifts. */
    fun <T : View> T.springy(by: Float = 0.92f): T = apply {
        fun to(size: Float, ms: Long, how: android.animation.TimeInterpolator) = AnimatorSet().apply {
            playTogether(ObjectAnimator.ofFloat(null, View.SCALE_X, size), ObjectAnimator.ofFloat(null, View.SCALE_Y, size)); duration = ms; interpolator = how
        }
        stateListAnimator = StateListAnimator().apply {
            addState(intArrayOf(android.R.attr.state_pressed), to(by, 90, DecelerateInterpolator()))
            addState(intArrayOf(), to(1f, 280, OvershootInterpolator(3f)))
        }
    }

    /** Grows into its place, a little too far at first. */
    fun View.pop(from: Float = 0.7f) {
        scaleX = from; scaleY = from
        animate().scaleX(1f).scaleY(1f).setDuration(300).setInterpolator(OvershootInterpolator(3f))
    }

    /** Comes up to where it belongs. */
    fun View.rise(by: Int = 14, after: Long = 0, fade: Boolean = true) {
        if (fade) alpha = 0f
        translationY = dp(by).toFloat()
        animate().alpha(1f).translationY(0f).setStartDelay(after).setDuration(240).setInterpolator(OvershootInterpolator(1.4f))
    }
}
