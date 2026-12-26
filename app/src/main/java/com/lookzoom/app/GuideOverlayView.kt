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
 * An orange rectangle sits in the center of the screen. It is the target.
 * The orange dot shows where the phone points now. A dashed line leads from
 * the dot to the rectangle. Move the phone until the dot is inside the
 * rectangle. Then the rectangle gets a soft orange fill.
 *
 * [directionX] and [directionY] are the dot offset in screen coordinates
 * (x to the right, y down), each in -1..1.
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
    private val rect = RectF()

    /** Turns the guide (rectangle, dot, line, hint) on or off. The grid stays. */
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
        val base = minOf(width, height).toFloat()
        val guideRadius = base * GUIDE_RADIUS_FRAC
        val rectHalfW = base * RECT_HALF_W_FRAC
        val rectHalfH = base * RECT_HALF_H_FRAC
        val rectCorner = 16f * density
        val markerRadius = 10f * density
        val markerX = cx + dirX * guideRadius
        val markerY = cy + dirY * guideRadius

        // Dashed line from the dot to the nearest edge of the rectangle.
        val dx = cx - markerX
        val dy = cy - markerY
        val tx = if (abs(dx) > 0.001f) rectHalfW / abs(dx) else Float.MAX_VALUE
        val ty = if (abs(dy) > 0.001f) rectHalfH / abs(dy) else Float.MAX_VALUE
        val tEdge = minOf(tx, ty)
        if (tEdge < 1f) {
            val dist = hypot(dx, dy)
            val startGap = markerRadius + 8f * density
            val endGap = 8f * density
            val lineLen = tEdge * dist
            if (dist > 0.001f && lineLen > startGap + endGap + 6f * density) {
                val ux = dx / dist
                val uy = dy / dist
                strokePaint.strokeWidth = 4f * density
                strokePaint.pathEffect = DashPathEffect(floatArrayOf(9f * density, 8f * density), 0f)
                canvas.drawLine(
                    markerX + ux * startGap,
                    markerY + uy * startGap,
                    markerX + ux * (lineLen - endGap),
                    markerY + uy * (lineLen - endGap),
                    strokePaint,
                )
                strokePaint.pathEffect = null
            }
        }

        // Orange target rectangle in the center.
        rect.set(cx - rectHalfW, cy - rectHalfH, cx + rectHalfW, cy + rectHalfH)
        fillPaint.color = if (aligned) 0x3DFF8A00 else 0x14FF8A00
        canvas.drawRoundRect(rect, rectCorner, rectCorner, fillPaint)
        strokePaint.strokeWidth = 5f * density
        canvas.drawRoundRect(rect, rectCorner, rectCorner, strokePaint)

        // Small orange crosshair at the exact center of the rectangle.
        val crossArm = 12f * density
        strokePaint.strokeWidth = 4f * density
        canvas.drawLine(cx - crossArm, cy, cx + crossArm, cy, strokePaint)
        canvas.drawLine(cx, cy - crossArm, cx, cy + crossArm, strokePaint)

        // Orange dot that shows where the phone points now.
        fillPaint.color = Color.WHITE
        canvas.drawCircle(markerX, markerY, markerRadius, fillPaint)
        strokePaint.strokeWidth = 3f * density
        canvas.drawCircle(markerX, markerY, markerRadius, strokePaint)

        // Hint text above the rectangle.
        if (hint.isNotEmpty()) {
            canvas.drawText(hint, cx, cy - rectHalfH - 24f * density, textPaint)
        }
    }

    companion object {
        private val GUIDE_ORANGE = Color.parseColor("#FF8A00")

        /** Radius of the dot path, as a part of the shorter screen side. */
        const val GUIDE_RADIUS_FRAC = 0.36f

        /** Half width of the target rectangle, as a part of the shorter screen side. */
        const val RECT_HALF_W_FRAC = 0.30f

        /** Half height of the target rectangle, as a part of the shorter screen side. */
        const val RECT_HALF_H_FRAC = 0.20f

        /** Dot offset limits at which the dot is inside the target rectangle. */
        val ALIGN_X = RECT_HALF_W_FRAC / GUIDE_RADIUS_FRAC
        val ALIGN_Y = RECT_HALF_H_FRAC / GUIDE_RADIUS_FRAC
    }
}
