package com.local.xqbridge.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.util.AttributeSet
import android.view.View
import kotlin.math.abs

/**
 * Smooth horizontal Red-vs-Black evaluation bar showing Pikafish centipawn / mate advantage.
 */
class EvalBarView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    private var targetFraction = 0.5f
    private var displayFraction = 0.5f
    private var scoreLabel = "0.00"

    private val redPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFDC2626.toInt() }
    private val blackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF27272A.toInt() }
    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF52525B.toInt()
        style = Paint.Style.STROKE
        strokeWidth = dp(1f)
    }
    private val midTickPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0x99FFFFFF.toInt()
        strokeWidth = dp(1.5f)
    }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFFFFFFF.toInt()
        textSize = dp(11.5f)
        typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
    }
    private val rect = RectF()

    fun setEvaluation(redFraction: Float, label: String) {
        targetFraction = redFraction.coerceIn(0.03f, 0.97f)
        scoreLabel = label
        postInvalidateOnAnimation()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        val diff = targetFraction - displayFraction
        if (abs(diff) > 0.004f) {
            displayFraction += diff * 0.35f
            postInvalidateOnAnimation()
        } else {
            displayFraction = targetFraction
        }

        val radius = h / 2f
        rect.set(0f, 0f, w, h)
        canvas.drawRoundRect(rect, radius, radius, blackPaint)

        val redWidth = (w * displayFraction).coerceIn(radius, w)
        canvas.save()
        canvas.clipRect(0f, 0f, redWidth, h)
        canvas.drawRoundRect(rect, radius, radius, redPaint)
        canvas.restore()

        // Center 50% tick mark
        canvas.drawLine(w / 2f, 0f, w / 2f, h, midTickPaint)
        canvas.drawRoundRect(
            rect.apply { inset(dp(0.5f), dp(0.5f)) },
            radius,
            radius,
            borderPaint
        )

        val fm = textPaint.fontMetrics
        val baseline = h / 2f - (fm.ascent + fm.descent) / 2f
        val pad = dp(8f)
        if (displayFraction >= 0.5f) {
            textPaint.textAlign = Paint.Align.LEFT
            canvas.drawText("红 $scoreLabel", pad, baseline, textPaint)
        } else {
            textPaint.textAlign = Paint.Align.RIGHT
            canvas.drawText("黑 $scoreLabel", w - pad, baseline, textPaint)
        }
    }

    private fun dp(v: Float): Float = v * resources.displayMetrics.density
}
