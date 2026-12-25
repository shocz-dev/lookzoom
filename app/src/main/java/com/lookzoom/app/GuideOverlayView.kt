package com.lookzoom.app

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.util.AttributeSet
import android.view.View
import kotlin.math.hypot
import kotlin.math.max

/**
 * Draws the aiming guide on top of the camera preview.
 *
 * It looks like a camera guide: a 3x3 grid, a yellow box, a dashed line and a
 * yellow crosshair in the center. [directionX] and [directionY] move the box
 * in screen coordinates (x to the right, y down), each in -1..1. Move the
 * phone until the box sits on the crosshair. When the phone is aligned, the
 * box gets a soft yellow fill and the dashed line goes away.
 */
class GuideOverlayView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0,
) : View(context, attrs, defStyleAttr) {

    private var dirX = 0f
    private var dirY = 0f
    private var hint = ""
    private var aligned = true
    private var active = false

    private val density = resources.displayMetrics.density

    private val gridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1f * density
        color = 0x40FFE082.toInt()
    }
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        color = GUIDE_YELLOW
    }
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = 0x14FFC400.toInt()
    }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        typeface = Typeface.DEFAULT_BOLD
        textSize = 19f * density
        color = GUIDE_YELLOW
        setShadowLayer(6f * density, 0f, 2f * density, 0xCC000000.toInt())
    }
    private val boxRect = RectF()

    /** Turns the guide (box, line, crosshair, hint) on or off. The grid stays. */
    fun setActive(isActive: Boolean) {
        if (active == isActive) return
        active = isActive
        invalidate()
    }

    fun update(directionX: Float, directionY: Float, hintText: String, isAligned: Boolean) {
        if (directionX == dirX && directionY == dirY && hintText == hint && isAligned == aligned) {
            return
        }
        dirX = directionX
        dirY = directionY
        hint = hintText
        aligned = isAligned
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (width == 0 || height == 0) return

        // 3x3 grid over the whole preview.
        val thirdW = width / 3f
        val thirdH = height / 3f
        canvas.drawLine(thirdW, 0f, thirdW, height.toFloat(), gridPaint)
        canvas.drawLine(2f * thirdW, 0f, 2f * thirdW, height.toFloat(), gridPaint)
        canvas.drawLine(0f, thirdH, width.toFloat(), thirdH, gridPaint)
        canvas.drawLine(0f, 2f * thirdH, width.toFloat(), 2f * thirdH, gridPaint)

        if (!active) return

        val cx = width / 2f
        val cy = height / 2f
        val guideRadius = minOf(width, height) * 0.26f
        val boxHalf = 40f * density
        val boxCorner = 12f * density
        val crossArm = 14f * density

        val boxX = cx + dirX * guideRadius
        val boxY = cy + dirY * guideRadius

        // Dashed line from the box edge to the crosshair.
        val dx = cx - boxX
        val dy = cy - boxY
        val dist = hypot(dx, dy)
        val edge = boxHalf / max(Math.abs(dx), Math.abs(dy)).coerceAtLeast(0.001f) * dist
        val startGap = edge + 7f * density
        val endGap = crossArm + 10f * density
        if (dist > startGap + endGap + 6f * density) {
            val ux = dx / dist
            val uy = dy / dist
            strokePaint.strokeWidth = 4f * density
            strokePaint.pathEffect = DashPathEffect(floatArrayOf(9f * density, 8f * density), 0f)
            canvas.drawLine(
                boxX + ux * startGap,
                boxY + uy * startGap,
                cx - ux * endGap,
                cy - uy * endGap,
                strokePaint,
            )
            strokePaint.pathEffect = null
        }

        // Yellow rounded box around the current aim point.
        boxRect.set(boxX - boxHalf, boxY - boxHalf, boxX + boxHalf, boxY + boxHalf)
        fillPaint.color = if (aligned) 0x3DFFC400 else 0x14FFC400
        canvas.drawRoundRect(boxRect, boxCorner, boxCorner, fillPaint)
        strokePaint.strokeWidth = 5f * density
        canvas.drawRoundRect(boxRect, boxCorner, boxCorner, strokePaint)

        // Yellow crosshair in the center.
        strokePaint.strokeWidth = 4f * density
        strokePaint.color = GUIDE_YELLOW
        canvas.drawLine(cx - crossArm, cy, cx + crossArm, cy, strokePaint)
        canvas.drawLine(cx, cy - crossArm, cx, cy + crossArm, strokePaint)

        // Hint text above the guide.
        if (hint.isNotEmpty()) {
            canvas.drawText(hint, cx, cy - guideRadius - 44f * density, textPaint)
        }
    }

    companion object {
        private val GUIDE_YELLOW = Color.parseColor("#FFC400")
    }
}
