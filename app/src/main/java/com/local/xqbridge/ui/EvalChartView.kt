package com.local.xqbridge.ui

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import com.local.xqbridge.chess.EvalPoint
import com.local.xqbridge.chess.MoveGrade
import kotlin.math.abs

/**
 * Interactive game-wide win-probability curve highlighting Blunders (red dots) and Mistakes (orange dots).
 * Tapping anywhere on the chart invokes [onSelectPly] with the nearest scanned ply.
 */
class EvalChartView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    private var points: List<EvalPoint> = emptyList()
    private var totalPlies: Int = 1
    private var activePly: Int = -1
    private var filterSide: Int = 0 // 0 = all, 1 = Red, 2 = Black

    var onSelectPly: ((EvalPoint) -> Unit)? = null

    private val bgTopPaint = Paint().apply { color = 0xFF2B1618.toInt() } // Red advantage half
    private val bgBotPaint = Paint().apply { color = 0xFF151922.toInt() } // Black advantage half
    private val midLinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0x66A8A29E
        strokeWidth = 2f
        style = Paint.Style.STROKE
        pathEffect = DashPathEffect(floatArrayOf(8f, 6f), 0f)
    }
    private val fillRedPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0x44DC2626
        style = Paint.Style.FILL
    }
    private val curvePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFF5F5F4.toInt()
        strokeWidth = 4f
        style = Paint.Style.STROKE
        strokeJoin = Paint.Join.ROUND
        strokeCap = Paint.Cap.ROUND
    }
    private val activeLinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xCC38BDF8.toInt()
        strokeWidth = 3f
    }
    private val blunderDotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFEF4444.toInt()
        style = Paint.Style.FILL
    }
    private val mistakeDotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFF97316.toInt()
        style = Paint.Style.FILL
    }
    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFFFFFFF.toInt()
        style = Paint.Style.STROKE
        strokeWidth = 2.5f
    }
    private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xAA9CA3AF.toInt()
        textSize = 26f
    }

    private val curvePath = Path()
    private val fillPath = Path()

    fun setData(
        evalPoints: List<EvalPoint>,
        totalGamePlies: Int,
        currentPly: Int,
        sideFilter: Int = 0
    ) {
        points = evalPoints
        totalPlies = totalGamePlies.coerceAtLeast(1)
        activePly = currentPly
        filterSide = sideFilter
        invalidate()
    }

    private fun padH(): Float = 16f
    private fun padV(): Float = 14f

    private fun plyToX(ply: Int): Float {
        val left = padH()
        val usableW = (width - 2f * left).coerceAtLeast(1f)
        return left + usableW * (ply.toFloat() / totalPlies.toFloat()).coerceIn(0f, 1f)
    }

    private fun fracToY(redWinFrac: Float): Float {
        val top = padV()
        val usableH = (height - 2f * top).coerceAtLeast(1f)
        // redWinFrac = 1.0 -> top, 0.0 -> bottom
        return top + usableH * (1f - redWinFrac.coerceIn(0f, 1f))
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        val midY = h / 2f
        canvas.drawRect(0f, 0f, w, midY, bgTopPaint)
        canvas.drawRect(0f, midY, w, h, bgBotPaint)
        canvas.drawLine(0f, midY, w, midY, midLinePaint)

        labelPaint.textSize = (h * 0.13f).coerceIn(20f, 28f)
        canvas.drawText("红优", 12f, labelPaint.textSize + 4f, labelPaint)
        canvas.drawText("黑优", 12f, h - 8f, labelPaint)

        if (points.isEmpty()) return

        // Build polyline and subtle fill under curve toward center
        curvePath.reset()
        fillPath.reset()
        points.forEachIndexed { idx, pt ->
            val x = plyToX(pt.ply)
            val y = fracToY(pt.redWinFrac)
            if (idx == 0) {
                curvePath.moveTo(x, y)
                fillPath.moveTo(x, midY)
                fillPath.lineTo(x, y)
            } else {
                curvePath.lineTo(x, y)
                fillPath.lineTo(x, y)
            }
            if (idx == points.lastIndex) {
                fillPath.lineTo(x, midY)
                fillPath.close()
            }
        }
        canvas.drawPath(fillPath, fillRedPaint)
        canvas.drawPath(curvePath, curvePaint)

        // Current viewing ply cursor
        if (activePly in 0..totalPlies) {
            val ax = plyToX(activePly)
            canvas.drawLine(ax, 0f, ax, h, activeLinePaint)
        }

        // Draw Blunder & Mistake markers
        for (pt in points) {
            if (filterSide != 0 && pt.moverSide != filterSide) continue
            if (pt.grade != MoveGrade.BLUNDER && pt.grade != MoveGrade.MISTAKE) continue
            val x = plyToX(pt.ply)
            val y = fracToY(pt.redWinFrac)
            val radius = if (pt.grade == MoveGrade.BLUNDER) 9.5f else 7f
            val paint = if (pt.grade == MoveGrade.BLUNDER) blunderDotPaint else mistakeDotPaint
            canvas.drawCircle(x, y, radius, paint)
            canvas.drawCircle(x, y, radius, ringPaint)
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (event.action != MotionEvent.ACTION_UP) return true
        if (points.isEmpty()) return true
        val tx = event.x
        val nearest = points.minByOrNull { abs(plyToX(it.ply) - tx) } ?: return true
        onSelectPly?.invoke(nearest)
        return true
    }
}
