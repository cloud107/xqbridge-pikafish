package com.local.xqbridge.ui

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.drawable.GradientDrawable
import android.util.AttributeSet
import android.view.Gravity
import android.view.View
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.view.doOnLayout
import com.local.xqbridge.R
import com.local.xqbridge.chess.MoveGrade
import com.local.xqbridge.chess.MoveNode
import com.local.xqbridge.chess.XiangqiRules
import kotlin.math.roundToInt

/** Each column represents a full move, including the empty red slot for black-to-move FENs. */
class MoveStripView(context: Context, attrs: AttributeSet) : LinearLayout(context, attrs) {
    var onSelect: ((MoveNode) -> Unit)? = null
    private val strip = LinearLayout(context)
    private val scroll = HorizontalScrollView(context).apply {
        isHorizontalScrollBarEnabled = false
        addView(strip)
    }
    private var columnWidth = dp(82)
    private val rowHeight = dp(44)
    private val titleHeight = dp(20)
    private var visibleColumns = 4
    private var line = emptyList<MoveNode>()
    private var active: MoveNode? = null
    private val cells = mutableMapOf<MoveNode, TextView>()
    private var slide: ValueAnimator? = null

    init {
        val labels = column()
        labels.addView(label("", titleHeight))
        labels.addView(label("红", rowHeight, R.color.ochre))
        labels.addView(label("黑", rowHeight, R.color.blue))
        addView(labels, dp(24), LayoutParams.WRAP_CONTENT)
        addView(scroll, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        scroll.setOnTouchListener { _, _ -> slide?.cancel(); false }
    }

    private fun dp(n: Int) = (resources.displayMetrics.density * n).roundToInt()
    private fun column() = LinearLayout(context).apply { orientation = VERTICAL }
    private fun label(value: String, h: Int, colorId: Int = R.color.muted) = TextView(context).apply {
        text = value
        gravity = Gravity.CENTER
        textSize = 12f
        setTextColor(context.getColor(colorId))
        layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, h)
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val available = MeasureSpec.getSize(widthMeasureSpec) - dp(24)
        if (available > 0) {
            visibleColumns = (available / dp(76)).coerceAtLeast(1)
            val nextWidth = available / visibleColumns
            if (columnWidth != nextWidth) {
                columnWidth = nextWidth
                for (index in 0 until strip.childCount) {
                    val view = strip.getChildAt(index)
                    if (view is LinearLayout) view.layoutParams.width = columnWidth
                }
                strip.forceLayout()
                scroll.forceLayout()
                revealCurrent(false)
            }
        }
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }

    fun bind(nodes: List<MoveNode>, current: MoveNode) {
        val changed = line != nodes
        if (changed) {
            line = nodes
            strip.removeAllViews()
            cells.clear()
            val offset = if (nodes.first().sideToMoveAfter == XiangqiRules.SIDE_BLACK) 1 else 0
            if (nodes.size == 1) {
                strip.addView(label("在棋盘上走子，或从右上角导入棋谱", titleHeight + 2 * rowHeight), dp(226), titleHeight + 2 * rowHeight)
            } else for (round in 0 until (nodes.size + offset) / 2) {
                val col = column()
                col.addView(label((round + 1).toString(), titleHeight))
                for (side in 0..1) {
                    val cell = label("", rowHeight)
                    val ply = round * 2 + side + 1 - offset
                    if (ply in 1..nodes.lastIndex) {
                        val node = nodes[ply]
                        cells[node] = cell
                        cell.setOnClickListener { onSelect?.invoke(node) }
                        cell.background = GradientDrawable().apply { cornerRadius = dp(9).toFloat() }
                        cell.setAutoSizeTextTypeUniformWithConfiguration(10, 15, 1, android.util.TypedValue.COMPLEX_UNIT_SP)
                        cell.maxLines = 1
                    }
                    col.addView(cell)
                }
                strip.addView(col, columnWidth, LayoutParams.WRAP_CONTENT)
            }
        }

        for ((node, cell) in cells) {
            val red = node.parent?.sideToMoveAfter == XiangqiRules.SIDE_RED
            val grade = node.review?.grade ?: MoveGrade.NONE
            val selected = node === current
            val title = node.moveChinese + (if (node.isMainline) "" else "*") + grade.symbol
            if (cell.text != title) cell.text = title
            cell.contentDescription = "第${roundOf(node)}回合" + (if (red) "红方" else "黑方") + title
            cell.isSelected = selected
            cell.alpha = if (node.ply > current.ply) 0.85f else 1f
            cell.setTextColor(when {
                selected -> context.getColor(R.color.ink)
                grade != MoveGrade.NONE -> grade.badgeColor
                else -> context.getColor(if (red) R.color.ochre else R.color.blue)
            })
            (cell.background as GradientDrawable).setColor(when {
                selected -> context.getColor(if (red) R.color.gold else R.color.sky)
                grade != MoveGrade.NONE -> grade.bgTintColor
                else -> 0
            })
        }
        if (!changed && active === current) return
        active = current
        revealCurrent(true)
    }

    private fun revealCurrent(animated: Boolean) {
        val current = active
        val column = cells[current]?.parent as? View
        scroll.doOnLayout {
            if (active !== current) return@doOnLayout
            val start = scroll.scrollX
            val target = ((column?.left ?: 0) - (visibleColumns / 2) * columnWidth)
                .coerceIn(0, (strip.width - scroll.width).coerceAtLeast(0))
            slide?.cancel()
            if (!animated) {
                scroll.scrollTo(target, 0)
            } else if (target != start) {
                slide = ReviewMotion.animate(250) { scroll.scrollTo((start + (target - start) * it).roundToInt(), 0) }
            }
        }
    }

    override fun onDetachedFromWindow() {
        slide?.cancel()
        super.onDetachedFromWindow()
    }

    companion object {
        fun roundOf(node: MoveNode): Int {
            if (node.ply == 0) return 0
            return (node.ply + if (node.sideToMoveAfter == XiangqiRules.SIDE_RED) 1 else 2) / 2
        }
    }
}
