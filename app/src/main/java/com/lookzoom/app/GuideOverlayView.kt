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
import kotlin.math.abs
import kotlin.math.hypot

/**
 * Draws the aiming guide on top of the camera preview.
 *
 * The orange rectangle is the best object the app found in the camera view.
 * The dot at the center of the screen shows where the camera points now.
 * A dashed line leads from the dot to the rectangle. Turn or tilt the phone
 * until the dot is inside the rectangle. Then the rectangle gets a soft
 * orange fill.
 *
 * The rectangle uses the same pixel coordinates as this view.
 */
class GuideOverlayView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0,
) : View(context, attrs, defStyleAttr) {

    private var target: RectF? = null
    private var hint = ""
    private var aligned = false
    private var active = false

    private val density = resources.displayMetrics.density

    private val gridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1f * density
        color = 0x40FFB74D.toInt()
    }
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        color = GUIDE_ORANGE
    }
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = 0x14FF8A00.toInt()
    }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        typeface = Typeface.DEFAULT_BOLD
        textSize = 19f * density
        color = GUIDE_ORANGE
        setShadowLayer(6f * density, 0f, 2f * density, 0xCC000000.toInt())
    }

    /** Turns the guide (rectangle, dot, line, hint) on or off. The grid stays. */
    fun setActive(isActive: Boolean) {
        if (active == isActive) return
        active = isActive
        invalidate()
    }

    /**
     * Shows the target rectangle and a hint. [rect] is in pixels of this view.
     * Pass null when the app found no object yet.
     */
    fun setTarget(rect: RectF?, hintText: String, isAligned: Boolean) {
        if (sameRect(rect, target) && hintText == hint && isAligned == aligned) return
        target = rect?.let { RectF(it) }
        hint = hintText
        aligned = isAligned
        invalidate()
    }

    private fun sameRect(a: RectF?, b: RectF?): Boolean {
        if (a == null || b == null) return a == null && b == null
        return abs(a.left - b.left) < 0.5f && abs(a.top - b.top) < 0.5f &&
            abs(a.right - b.right) < 0.5f && abs(a.bottom - b.bottom) < 0.5f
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
        val d = density
        val markerRadius = 10f * d
        val t = target

        if (t != null) {
            val corner = 14f * d
            fillPaint.color = if (aligned) 0x3DFF8A00 else 0x14FF8A00
            canvas.drawRoundRect(t, corner, corner, fillPaint)
            strokePaint.pathEffect = null
            strokePaint.strokeWidth = 5f * d
            canvas.drawRoundRect(t, corner, corner, strokePaint)

            // Dashed line from the aim dot to the nearest point of the rectangle.
            val nearestX = cx.coerceIn(t.left, t.right)
            val nearestY = cy.coerceIn(t.top, t.bottom)
            val dx = nearestX - cx
            val dy = nearestY - cy
            val dist = hypot(dx, dy)
            val startGap = markerRadius + 8f * d
            val endGap = 8f * d
            if (dist > startGap + endGap + 6f * d) {
                val ux = dx / dist
                val uy = dy / dist
                strokePaint.strokeWidth = 4f * d
                strokePaint.pathEffect = DashPathEffect(floatArrayOf(9f * d, 8f * d), 0f)
                canvas.drawLine(
                    cx + ux * startGap,
                    cy + uy * startGap,
                    nearestX - ux * endGap,
                    nearestY - uy * endGap,
                    strokePaint,
                )
                strokePaint.pathEffect = null
            }

            // Hint text above the rectangle, or below when there is no room above.
            if (hint.isNotEmpty()) {
                val above = t.top - 24f * d
                val y = if (above > 40f * d) {
                    above
                } else {
                    (t.bottom + 44f * d).coerceAtMost(height - 16f * d)
                }
                canvas.drawText(hint, cx, y, textPaint)
            }
        } else if (hint.isNotEmpty()) {
            canvas.drawText(hint, cx, cy + 64f * d, textPaint)
        }

        // Aim dot at the center of the screen.
        fillPaint.color = Color.WHITE
        canvas.drawCircle(cx, cy, markerRadius, fillPaint)
        strokePaint.pathEffect = null
        strokePaint.strokeWidth = 3f * d
        canvas.drawCircle(cx, cy, markerRadius, strokePaint)
    }

    companion object {
        private val GUIDE_ORANGE = Color.parseColor("#FF8A00")
    }
}
