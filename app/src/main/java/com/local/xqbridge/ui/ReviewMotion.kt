package com.local.xqbridge.ui

import android.animation.TimeInterpolator
import android.animation.ValueAnimator
import kotlin.math.exp

/** Unit step of a critically damped spring, normalized to finish exactly at 1. */
internal object ReviewMotion : TimeInterpolator {
    override fun getInterpolation(input: Float): Float {
        val t = 8f * input
        return (1f - (1f + t) * exp(-t)) / (1f - 9f * exp(-8f))
    }

    fun animate(ms: Long, frame: (Float) -> Unit): ValueAnimator? {
        if (!ValueAnimator.areAnimatorsEnabled()) {
            frame(1f)
            return null
        }
        return ValueAnimator.ofFloat(0f, 1f).apply {
            duration = ms
            interpolator = ReviewMotion
            addUpdateListener { frame(it.animatedValue as Float) }
            start()
        }
    }
}
