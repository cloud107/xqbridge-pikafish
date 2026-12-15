package com.local.xqbridge.ui

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.util.AttributeSet
import android.view.View

class EvalBarView @JvmOverloads constructor(context: Context, attrs: AttributeSet? = null) : View(context, attrs) {
    private var target = 0.5f
    private var fraction = target
    private var animation: ValueAnimator? = null
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeCap = Paint.Cap.ROUND }

    fun setFraction(value: Float) {
        val next = value.coerceIn(0f, 1f)
        if (next == target) return
        target = next
        animation?.cancel()
        val start = fraction
        animation = ReviewMotion.animate(260) {
            fraction = start + (next - start) * it
            invalidate()
        }
    }

    override fun onDetachedFromWindow() {
        animation?.cancel()
        fraction = target
        super.onDetachedFromWindow()
    }

    override fun onDraw(canvas: Canvas) {
        val r = height / 2f
        val split = width * fraction
        paint.strokeWidth = height.toFloat()
        paint.color = 0xFFFFCB50.toInt()
        if (split > 2*r) canvas.drawLine(r, r, split - r*1.4f, r, paint)
        paint.color = 0xFF86C9F6.toInt()
        if (width - split > 2*r) canvas.drawLine(split + r*1.4f, r, width - r, r, paint)
    }
}
