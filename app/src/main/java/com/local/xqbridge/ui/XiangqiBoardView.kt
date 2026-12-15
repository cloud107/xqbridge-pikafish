package com.local.xqbridge.ui

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import com.local.xqbridge.chess.ChessMove
import com.local.xqbridge.chess.XiangqiRules
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.random.Random

data class EngineArrow(
    val move: ChessMove,
    val rank: Int, // 1 = best, 2 = 2nd, 3 = 3rd, -1 = blunder actual move
    val label: String = "",
    val isBlunder: Boolean = false
)

/**
 * Interactive 9x10 Chinese Chess board with legal move indicators, check halo,
 * last-move markers, flip support, and live Pikafish candidate move arrows.
 */
class XiangqiBoardView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    var onUserMove: ((ChessMove) -> Unit)? = null

    private var board: Array<IntArray> = XiangqiRules.binitToBoard(XiangqiRules.STANDARD_BINIT)
    private var sideToMove: Int = XiangqiRules.SIDE_RED
    private var lastMove: ChessMove? = null
    private var engineArrows: List<EngineArrow> = emptyList()
    var isFlipped: Boolean = false
        set(value) {
            if (field == value) return
            field = value
            clearSelection()
            invalidate()
            if (ValueAnimator.areAnimatorsEnabled()) {
                scaleX = 0.97f
                scaleY = 0.97f
                animate().scaleX(1f).scaleY(1f).setDuration(220).setInterpolator(ReviewMotion).start()
            }
        }

    private var selectedCol: Int = -1
    private var selectedRow: Int = -1
    private var legalFromSelected: List<ChessMove> = emptyList()

    // Layout metrics computed in onSizeChanged / onDraw
    private var cellSize = 0f
    private var originX = 0f
    private var originY = 0f
    private val boardRect = RectF()
    private val badgeRect = RectF()
    private val arrowPath = Path()

    private val bgBoardPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
        color = 0xFFEDC897.toInt()
    }
    private var travel: ValueAnimator? = null
    private var moving: ChessMove? = null
    private var progress = 1f
    private var fromCol = 0f
    private var fromRow = 0f
    private var captured = -1

    // Bake a fixed, subtle wood grain once per size, outside the frame loop.
    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (w <= 0 || h <= 0) return
        val surface = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(surface)
        canvas.drawColor(bgBoardPaint.color)
        canvas.scale(w / 360f, h / 418f)
        val rng = Random(483)
        val grain = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
        }
        val path = Path()
        repeat(310) {
            val y = rng.nextFloat() * 430f - 6f
            val x = rng.nextFloat() * 510f - 160f
            val length = 34f + rng.nextFloat() * 430f
            val bend = 6f * sin(y / 27f)
            path.rewind()
            path.moveTo(x, y)
            path.rCubicTo(length * .3f, bend, length * .65f, -bend, length, bend * .6f)
            grain.color = if (rng.nextBoolean()) 0x16B37338 else 0x22FFF5D6
            grain.strokeWidth = 0.25f + rng.nextFloat() * 1.2f
            canvas.drawPath(path, grain)
        }
        bgBoardPaint.shader = BitmapShader(surface, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
    }

    private val gridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF92683F.toInt()
        style = Paint.Style.STROKE
    }
    private val riverTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF6C4729.toInt()
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create(Typeface.SERIF, Typeface.BOLD)
    }
    private val coordPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF6C4729.toInt()
        textAlign = Paint.Align.CENTER
        typeface = Typeface.MONOSPACE
    }

    private val pieceShadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x44000000 }
    private val pieceFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFFFF3DC.toInt() }
    private val pieceRimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val pieceTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create(Typeface.SERIF, Typeface.BOLD)
    }

    private val lastMovePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF3587BC.toInt()
        style = Paint.Style.STROKE
    }
    private val selectedPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF10B981.toInt()
        style = Paint.Style.STROKE
    }
    private val legalDotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xCC10B981.toInt()
        style = Paint.Style.FILL
    }
    private val legalCapturePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xDDDC2626.toInt()
        style = Paint.Style.STROKE
    }
    private val checkHaloPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0x55EF4444
        style = Paint.Style.FILL
    }

    private val arrowShaftPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val arrowHeadPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val badgeBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val badgeTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFFFFFFF.toInt()
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
    }

    fun updateState(
        newBoard: Array<IntArray>,
        newSideToMove: Int,
        newLastMove: ChessMove?,
        step: ChessMove? = null
    ) {
        // Only animate parent/child transitions. A jump never invents a move.
        val previous = moving
        travel?.cancel()
        moving = null
        if (step != null && isLaidOut) {
            val reversing = previous != null && previous.tc == step.fc && previous.tr == step.fr
            fromCol = if (reversing) fromCol + (step.fc - fromCol) * progress else step.fc.toFloat()
            fromRow = if (reversing) fromRow + (step.fr - fromRow) * progress else step.fr.toFloat()
            captured = board[step.tr][step.tc]
            moving = step
            progress = 0f
            travel = ReviewMotion.animate(265) {
                progress = it
                if (it >= 1f) moving = null
                invalidate()
            }
        }
        board = XiangqiRules.cloneBoard(newBoard)
        sideToMove = newSideToMove
        lastMove = newLastMove
        clearSelection()
        invalidate()
    }

    override fun onDetachedFromWindow() {
        travel?.cancel()
        moving = null
        super.onDetachedFromWindow()
    }

    fun setArrows(arrows: List<EngineArrow>) {
        engineArrows = arrows
        invalidate()
    }

    fun clearSelection() {
        selectedCol = -1
        selectedRow = -1
        legalFromSelected = emptyList()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val availW = MeasureSpec.getSize(widthMeasureSpec)
        val availH = MeasureSpec.getSize(heightMeasureSpec)
        if (availW <= 0 || availH <= 0) {
            super.onMeasure(widthMeasureSpec, heightMeasureSpec)
            return
        }
        // Ideal aspect ratio ~ 9.24 : 10.72 (including piece radius & file labels)
        val ratio = 9.24f / 10.72f
        var w = availW.toFloat()
        var h = w / ratio
        if (h > availH) {
            h = availH.toFloat()
            w = h * ratio
        }
        setMeasuredDimension(w.roundToInt(), h.roundToInt())
    }

    private fun computeGeometry() {
        val w = width.toFloat()
        val h = height.toFloat()
        cellSize = min(w / 9.24f, h / 10.72f)
        originX = (w - 8f * cellSize) / 2f
        originY = (h - 9f * cellSize) / 2f
        val padX = cellSize * 0.62f
        val padY = cellSize * 0.86f
        boardRect.set(
            originX - padX,
            originY - padY,
            originX + 8f * cellSize + padX,
            originY + 9f * cellSize + padY
        )
    }

    private fun boardToScreenX(col: Int): Float {
        val viewCol = if (isFlipped) 8 - col else col
        return originX + viewCol * cellSize
    }

    private fun boardToScreenY(row: Int): Float {
        val viewRow = if (isFlipped) 9 - row else row
        return originY + viewRow * cellSize
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (width <= 0 || height <= 0) return
        computeGeometry()

        val corner = cellSize * 0.38f
        canvas.drawRoundRect(boardRect, corner, corner, bgBoardPaint)
        drawGridAndMarkers(canvas)
        drawCoordinates(canvas)
        drawLastMoveAndCheck(canvas)
        drawPieces(canvas)
        drawSelectionAndLegalMoves(canvas)
        if (moving == null) drawEngineArrows(canvas)
    }

    private fun drawGridAndMarkers(canvas: Canvas) {
        gridPaint.strokeWidth = cellSize * 0.026f

        // 10 horizontal rank lines
        for (r in 0..9) {
            val y = originY + r * cellSize
            canvas.drawLine(originX, y, originX + 8f * cellSize, y, gridPaint)
        }
        // 9 vertical file lines (outer files continuous across river, inner files split)
        for (c in 0..8) {
            val x = originX + c * cellSize
            if (c == 0 || c == 8) {
                canvas.drawLine(x, originY, x, originY + 9f * cellSize, gridPaint)
            } else {
                canvas.drawLine(x, originY, x, originY + 4f * cellSize, gridPaint)
                canvas.drawLine(x, originY + 5f * cellSize, x, originY + 9f * cellSize, gridPaint)
            }
        }

        // Palace diagonals
        canvas.drawLine(originX + 3f * cellSize, originY, originX + 5f * cellSize, originY + 2f * cellSize, gridPaint)
        canvas.drawLine(originX + 5f * cellSize, originY, originX + 3f * cellSize, originY + 2f * cellSize, gridPaint)
        canvas.drawLine(originX + 3f * cellSize, originY + 7f * cellSize, originX + 5f * cellSize, originY + 9f * cellSize, gridPaint)
        canvas.drawLine(originX + 5f * cellSize, originY + 7f * cellSize, originX + 3f * cellSize, originY + 9f * cellSize, gridPaint)

        // Cannon & Pawn crosshairs
        val starPoints = arrayOf(
            1 to 2, 7 to 2, 1 to 7, 7 to 7,
            0 to 3, 2 to 3, 4 to 3, 6 to 3, 8 to 3,
            0 to 6, 2 to 6, 4 to 6, 6 to 6, 8 to 6
        )
        for ((c, r) in starPoints) {
            drawStarMark(canvas, c, r)
        }

        // River calligraphy text
        riverTextPaint.textSize = cellSize * 0.46f
        val fm = riverTextPaint.fontMetrics
        val riverMidY = originY + 4.5f * cellSize - (fm.ascent + fm.descent) / 2f
        val leftLabel = if (isFlipped) "汉  界" else "楚  河"
        val rightLabel = if (isFlipped) "楚  河" else "汉  界"
        canvas.drawText(leftLabel, originX + 2f * cellSize, riverMidY, riverTextPaint)
        canvas.drawText(rightLabel, originX + 6f * cellSize, riverMidY, riverTextPaint)
    }

    private fun drawStarMark(canvas: Canvas, viewCol: Int, viewRow: Int) {
        val cx = originX + viewCol * cellSize
        val cy = originY + viewRow * cellSize
        val gap = cellSize * 0.08f
        val len = cellSize * 0.18f
        if (viewCol > 0) {
            canvas.drawLine(cx - gap, cy - gap, cx - gap - len, cy - gap, gridPaint)
            canvas.drawLine(cx - gap, cy - gap, cx - gap, cy - gap - len, gridPaint)
            canvas.drawLine(cx - gap, cy + gap, cx - gap - len, cy + gap, gridPaint)
            canvas.drawLine(cx - gap, cy + gap, cx - gap, cy + gap + len, gridPaint)
        }
        if (viewCol < 8) {
            canvas.drawLine(cx + gap, cy - gap, cx + gap + len, cy - gap, gridPaint)
            canvas.drawLine(cx + gap, cy - gap, cx + gap, cy - gap - len, gridPaint)
            canvas.drawLine(cx + gap, cy + gap, cx + gap + len, cy + gap, gridPaint)
            canvas.drawLine(cx + gap, cy + gap, cx + gap, cy + gap + len, gridPaint)
        }
    }

    private fun drawCoordinates(canvas: Canvas) {
        coordPaint.textSize = cellSize * 0.27f
        val redFiles = "九八七六五四三二一"
        val topY = originY - cellSize * 0.53f
        val botY = originY + 9f * cellSize + cellSize * 0.74f
        for (vc in 0..8) {
            val x = originX + vc * cellSize
            val topLabel = if (isFlipped) redFiles[8 - vc].toString() else (vc + 1).toString()
            val botLabel = if (isFlipped) (9 - vc).toString() else redFiles[vc].toString()
            canvas.drawText(topLabel, x, topY, coordPaint)
            canvas.drawText(botLabel, x, botY, coordPaint)
        }
    }

    private fun drawLastMoveAndCheck(canvas: Canvas) {
        lastMove?.let { mv ->
            lastMovePaint.strokeWidth = cellSize * 0.065f
            val fx = boardToScreenX(mv.fc)
            val fy = boardToScreenY(mv.fr)
            val tx = boardToScreenX(mv.tc)
            val ty = boardToScreenY(mv.tr)
            lastMovePaint.style = Paint.Style.FILL
            canvas.drawCircle(fx, fy, cellSize * 0.10f, lastMovePaint)
            lastMovePaint.style = Paint.Style.STROKE
            canvas.drawCircle(tx, ty, cellSize * 0.47f, lastMovePaint)
        }

        // Highlight King if either side is currently in check
        for (side in intArrayOf(XiangqiRules.SIDE_RED, XiangqiRules.SIDE_BLACK)) {
            if (XiangqiRules.isKingAttacked(board, side)) {
                val targetKing = if (side == XiangqiRules.SIDE_RED) 6 else 13
                for (r in 0..9) {
                    for (c in 0..8) {
                        if (board[r][c] == targetKing) {
                            canvas.drawCircle(
                                boardToScreenX(c),
                                boardToScreenY(r),
                                cellSize * 0.54f,
                                checkHaloPaint
                            )
                        }
                    }
                }
            }
        }
    }

    private fun drawPieces(canvas: Canvas) {
        val step = moving
        pieceTextPaint.textSize = cellSize * 0.52f
        val offset = -(pieceTextPaint.ascent() + pieceTextPaint.descent()) / 2f
        for (r in 0..9) for (c in 0..8) {
            val piece = board[r][c]
            if (piece == -1 || (step != null && r == step.tr && c == step.tc)) continue
            drawPiece(canvas, piece, boardToScreenX(c), boardToScreenY(r), offset)
        }
        if (step != null) {
            val tx = boardToScreenX(step.tc)
            val ty = boardToScreenY(step.tr)
            if (captured != -1 && progress < .98f) {
                canvas.save()
                canvas.scale(1f - progress, 1f - progress, tx, ty)
                drawPiece(canvas, captured, tx, ty, offset)
                canvas.restore()
            }
            val remaining = (1f - progress) * cellSize * if (isFlipped) -1f else 1f
            drawPiece(canvas, board[step.tr][step.tc],
                tx + (fromCol - step.tc) * remaining, ty + (fromRow - step.tr) * remaining, offset)
        }
    }

    private fun drawPiece(canvas: Canvas, piece: Int, x: Float, y: Float, offset: Float) {
        val red = XiangqiRules.pieceSide(piece) == XiangqiRules.SIDE_RED
        val ink = if (red) 0xFFB51F1C.toInt() else 0xFF1A1B1F.toInt()
        canvas.drawCircle(x, y + cellSize * .044f, cellSize * .435f, pieceShadowPaint)
        canvas.drawCircle(x, y, cellSize * .435f, pieceFillPaint)
        pieceRimPaint.color = ink
        pieceRimPaint.strokeWidth = cellSize * .024f
        canvas.drawCircle(x, y, cellSize * .366f, pieceRimPaint)
        pieceTextPaint.color = ink
        canvas.drawText(XiangqiRules.pieceLabel(piece), x, y + offset, pieceTextPaint)
    }

    private fun drawSelectionAndLegalMoves(canvas: Canvas) {
        if (selectedCol in 0..8 && selectedRow in 0..9) {
            selectedPaint.strokeWidth = cellSize * 0.075f
            canvas.drawCircle(
                boardToScreenX(selectedCol),
                boardToScreenY(selectedRow),
                cellSize * 0.48f,
                selectedPaint
            )
        }

        legalCapturePaint.strokeWidth = cellSize * 0.07f
        for (mv in legalFromSelected) {
            val tx = boardToScreenX(mv.tc)
            val ty = boardToScreenY(mv.tr)
            if (board[mv.tr][mv.tc] == -1) {
                canvas.drawCircle(tx, ty, cellSize * 0.14f, legalDotPaint)
            } else {
                canvas.drawCircle(tx, ty, cellSize * 0.47f, legalCapturePaint)
            }
        }
    }

    private fun drawEngineArrows(canvas: Canvas) {
        if (engineArrows.isEmpty()) return
        // Draw lower-priority arrows first, then blunder comparison arrow, then PV#1 green arrow on top
        val ordered = engineArrows.sortedBy { a ->
            when {
                a.rank == 1 -> 100
                a.isBlunder -> 90
                else -> 50 - a.rank
            }
        }
        for (arrow in ordered) {
            val color = when {
                arrow.isBlunder -> 0xE6EF4444.toInt() // Crimson red: actual blunder move
                arrow.rank == 1 -> 0xE610B981.toInt() // Emerald: PV#1 best move
                arrow.rank == 2 -> 0xB80284C7.toInt() // Sky Blue: PV#2
                else -> 0xA8D97706.toInt()            // Amber: PV#3+
            }
            val fx = boardToScreenX(arrow.move.fc)
            val fy = boardToScreenY(arrow.move.fr)
            val tx = boardToScreenX(arrow.move.tc)
            val ty = boardToScreenY(arrow.move.tr)

            val dx = tx - fx
            val dy = ty - fy
            val dist = hypot(dx, dy)
            if (dist < 1f) continue

            val angle = atan2(dy, dx)
            val isPrimary = arrow.rank == 1 || arrow.isBlunder
            val headLen = cellSize * if (isPrimary) 0.36f else 0.29f
            val headHalfW = headLen * 0.56f
            val shaftWidth = cellSize * when {
                arrow.rank == 1 -> 0.135f
                arrow.isBlunder -> 0.125f
                else -> 0.095f
            }

            val startOffset = cellSize * 0.14f
            val sx = fx + cos(angle) * startOffset
            val sy = fy + sin(angle) * startOffset
            val ex = tx - cos(angle) * (headLen * 0.75f)
            val ey = ty - sin(angle) * (headLen * 0.75f)

            arrowShaftPaint.color = color
            arrowShaftPaint.strokeWidth = shaftWidth
            canvas.drawLine(sx, sy, ex, ey, arrowShaftPaint)

            arrowPath.reset()
            arrowPath.moveTo(tx, ty)
            arrowPath.lineTo(
                tx - headLen * cos(angle) + headHalfW * sin(angle),
                ty - headLen * sin(angle) - headHalfW * cos(angle)
            )
            arrowPath.lineTo(
                tx - headLen * cos(angle) - headHalfW * sin(angle),
                ty - headLen * sin(angle) + headHalfW * cos(angle)
            )
            arrowPath.close()
            arrowHeadPaint.color = color
            canvas.drawPath(arrowPath, arrowHeadPaint)

            if ((arrow.rank == 1 || arrow.isBlunder) && arrow.label.isNotBlank()) {
                badgeTextPaint.textSize = cellSize * 0.23f
                val textW = badgeTextPaint.measureText(arrow.label)
                val tPos = if (arrow.isBlunder) 0.62f else 0.48f
                val mx = fx + dx * tPos
                val my = fy + dy * tPos
                val padH = cellSize * 0.10f
                val padV = cellSize * 0.06f
                val halfH = cellSize * 0.16f
                badgeRect.set(mx - textW / 2f - padH, my - halfH - padV, mx + textW / 2f + padH, my + halfH + padV)
                badgeBgPaint.color = if (arrow.isBlunder) 0xEE991B1B.toInt() else 0xEE065F46.toInt()
                canvas.drawRoundRect(badgeRect, cellSize * 0.12f, cellSize * 0.12f, badgeBgPaint)
                val fm = badgeTextPaint.fontMetrics
                canvas.drawText(arrow.label, mx, my - (fm.ascent + fm.descent) / 2f, badgeTextPaint)
            }
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (event.action != MotionEvent.ACTION_UP) return true
        if (cellSize <= 0f) return true

        val vc = ((event.x - originX) / cellSize).roundToInt()
        val vr = ((event.y - originY) / cellSize).roundToInt()
        if (vc !in 0..8 || vr !in 0..9) {
            clearSelection()
            invalidate()
            return true
        }
        val col = if (isFlipped) 8 - vc else vc
        val row = if (isFlipped) 9 - vr else vr

        // 1. Check if user tapped a legal destination for currently selected piece
        val chosenMove = legalFromSelected.firstOrNull { it.tc == col && it.tr == row }
        if (chosenMove != null) {
            clearSelection()
            invalidate()
            onUserMove?.invoke(chosenMove)
            return true
        }

        // 2. Otherwise check if user tapped a piece belonging to sideToMove
        val tappedPiece = board[row][col]
        if (XiangqiRules.pieceSide(tappedPiece) == sideToMove) {
            if (selectedCol == col && selectedRow == row) {
                clearSelection()
            } else {
                selectedCol = col
                selectedRow = row
                legalFromSelected = XiangqiRules.generateLegalMovesFrom(board, col, row)
            }
            invalidate()
            return true
        }

        clearSelection()
        invalidate()
        return true
    }
}
