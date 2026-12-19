package com.solarwidget.sunsynk

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.animation.Interpolator
import androidx.dynamicanimation.animation.DynamicAnimation
import androidx.dynamicanimation.animation.FloatValueHolder
import androidx.dynamicanimation.animation.SpringAnimation
import androidx.dynamicanimation.animation.SpringForce
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import java.util.WeakHashMap
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Spring motion, in the spirit of Material 3 Expressive, without changing how anything looks.
 * Everything here settles instantly when "Remove animations" is on.
 */
object Motion {
    /** False when the phone's animations are turned off (accessibility or developer options). */
    fun on(): Boolean = ValueAnimator.areAnimatorsEnabled()

    private val springs = WeakHashMap<View, MutableMap<DynamicAnimation.ViewProperty, SpringAnimation>>()

    /** Springs one property of a view to [target]. A second call mid-move keeps the momentum. */
    fun spring(v: View, prop: DynamicAnimation.ViewProperty, target: Float, damping: Float = 0.75f, stiffness: Float = 500f) {
        val a = springs.getOrPut(v) { mutableMapOf() }.getOrPut(prop) { SpringAnimation(v, prop) }
        if (!on()) { if (a.isRunning) a.cancel(); prop.setValue(v, target); return }
        val force = a.spring ?: SpringForce().also { a.setSpring(it) }
        force.setDampingRatio(damping).setStiffness(stiffness)
        a.animateToFinalPosition(target)
    }

    /** Springs a plain number (heights, progress) and reports each step. Returns the animation so it can be steered again. */
    fun value(existing: SpringAnimation?, from: Float, to: Float, damping: Float, stiffness: Float,
              minChange: Float = 1f, step: (Float) -> Unit, done: (Float) -> Unit = {}): SpringAnimation? {
        if (!on()) { existing?.cancel(); step(to); done(to); return existing }
        val a = existing ?: SpringAnimation(FloatValueHolder()).apply {
            setMinimumVisibleChange(minChange)
            addUpdateListener { _, v, _ -> (getTag(this) ?: return@addUpdateListener).first(v) }
            addEndListener { _, canceled, v, _ -> if (!canceled) getTag(this)?.second?.invoke(v) }
        }
        tags[a] = step to done
        a.setSpring((a.spring ?: SpringForce()).setDampingRatio(damping).setStiffness(stiffness))
        if (!a.isRunning) a.setStartValue(from)
        a.animateToFinalPosition(to)
        return a
    }
    private val tags = WeakHashMap<SpringAnimation, Pair<(Float) -> Unit, (Float) -> Unit>>()
    private fun getTag(a: SpringAnimation) = tags[a]

    /** Cards and buttons squash a little while pressed and spring back when let go. Safe to call twice. */
    @SuppressLint("ClickableViewAccessibility")
    fun press(v: View) {
        if (v.getTag(R.id.motion_press) == true) return
        v.setTag(R.id.motion_press, true)
        v.setOnTouchListener { view, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    // About 6 dp in from each side, whatever the size, so big cards don't shrink a lot.
                    val inset = 12 * view.resources.displayMetrics.density
                    val s = (1f - inset / maxOf(view.width, view.height, 1)).coerceIn(0.93f, 0.985f)
                    spring(view, DynamicAnimation.SCALE_X, s, 1f, 1400f)
                    spring(view, DynamicAnimation.SCALE_Y, s, 1f, 1400f)
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    spring(view, DynamicAnimation.SCALE_X, 1f, 0.5f, 600f)
                    spring(view, DynamicAnimation.SCALE_Y, 1f, 0.5f, 600f)
                }
            }
            false   // the tap still goes through as normal
        }
    }

    /** Adds [press] to every tappable card and button under [root]. */
    fun pressAll(root: View) {
        if ((root is MaterialCardView && root.isClickable) || root is MaterialButton) press(root)
        if (root is ViewGroup) for (i in 0 until root.childCount) pressAll(root.getChildAt(i))
    }

    /** A bouncy curve for layout transitions, shaped like a spring that settles in the given time. */
    class SpringInterpolator(private val damping: Float = 0.72f, private val cycles: Float = 1.6f) : Interpolator {
        override fun getInterpolation(t: Float): Float {
            val w = 2 * Math.PI * cycles
            val wd = w * sqrt(1.0 - damping * damping)
            val e = exp(-damping * w * t)
            return (1 - e * (cos(wd * t) + damping * w / wd * sin(wd * t))).toFloat()
        }
    }
}
