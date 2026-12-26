package com.lookzoom.app

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.PointF
import android.graphics.RectF
import android.graphics.Typeface
import android.util.AttributeSet
import android.view.View
import kotlin.math.abs
import kotlin.math.hypot

/**
 * Draws the aiming guide on top of the camera preview.
 *
 * The orange rectangle is the best picture the app found in the camera view.
 * It stays still on the screen. The dot at the center of the screen shows
 * where the camera points now. One orange line joins the middle of the screen
 * to where the found subject is now. Move the phone until the subject comes
 * to the dot and the line is short. Then the rectangle gets a soft orange fill.
 *
 * The rectangle uses the same pixel coordinates as this view.
 */
class GuideOverlayView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0,
) : View(context, attrs, defStyleAttr) {

    private var target: RectF? = null
    private var lineEnd: PointF? = null
    private var message = ""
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
    private val messagePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        typeface = Typeface.DEFAULT_BOLD
        textSize = 19f * density
        color = GUIDE_ORANGE
        setShadowLayer(6f * density, 0f, 2f * density, 0xCC000000.toInt())
    }

    /** Turns the guide (rectangle, dot, line, message) on or off. The grid stays. */
    fun setActive(isActive: Boolean) {
        if (active == isActive) return
        active = isActive
        invalidate()
    }

    /**
     * Shows the target rectangle. [rect] is in pixels of this view.
     * Pass null when the app found no picture yet, with a short [messageText].
     * [lineTarget] is the end of the guide line, in pixels of this view.
     */
    fun setTarget(
        rect: RectF?,
        isAligned: Boolean,
        messageText: String = "",
        lineTarget: PointF? = null,
    ) {
        val sameEnd = if (lineEnd == null || lineTarget == null) {
            lineEnd == null && lineTarget == null
        } else {
            abs(lineEnd!!.x - lineTarget.x) < 0.5f && abs(lineEnd!!.y - lineTarget.y) < 0.5f
        }
        if (sameRect(rect, target) && messageText == message && isAligned == aligned && sameEnd) return
        target = rect?.let { RectF(it) }
        lineEnd = lineTarget?.let { PointF(it.x, it.y) }
        message = messageText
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

            // Line from the aim dot to the middle of the found subject.
            // Without a live subject, the line goes to the rectangle middle.
            val tx = lineEnd?.x ?: t.centerX()
            val ty = lineEnd?.y ?: t.centerY()
            val dx = tx - cx
            val dy = ty - cy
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
                    tx - ux * endGap,
                    ty - uy * endGap,
                    strokePaint,
                )
                strokePaint.pathEffect = null
                // Small orange dot marks the end of the line.
                fillPaint.color = GUIDE_ORANGE
                canvas.drawCircle(tx, ty, 5f * d, fillPaint)
            } else {
                // The subject is at the aim dot.
                fillPaint.color = GUIDE_ORANGE
                canvas.drawCircle(tx, ty, 5f * d, fillPaint)
            }
        } else if (message.isNotEmpty()) {
            canvas.drawText(message, cx, cy + 64f * d, messagePaint)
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
