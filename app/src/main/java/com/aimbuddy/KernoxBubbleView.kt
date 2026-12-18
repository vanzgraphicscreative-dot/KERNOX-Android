package com.aimbuddy

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import android.view.View
import kotlin.math.min

/**
 * The floating menu button: the KERNOX mark, a violet gradient disc with the white K monogram and
 * a small spark, matching the launcher icon. It is drawn in code so it stays sharp at any density.
 */
class KernoxBubbleView(context: Context) : View(context) {

    private val backgroundPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val haloPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = HALO }
    private val rimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = RIM
        style = Paint.Style.STROKE
    }
    private val monogramPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val sparkPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = SPARK }

    /** Multiplier from the 108-unit launcher-icon viewport to this view's pixels. */
    private var scale = 1f

    // A tap makes OverlayController call this, and so does an accessibility service pressing the button.
    override fun performClick(): Boolean = super.performClick()

    override fun onSizeChanged(width: Int, height: Int, oldWidth: Int, oldHeight: Int) {
        super.onSizeChanged(width, height, oldWidth, oldHeight)
        val radius = min(width, height) / 2f
        val centerX = width / 2f
        val centerY = height / 2f
        scale = radius / VIEWPORT_HALF
        backgroundPaint.shader = LinearGradient(
            centerX - radius,
            centerY - radius,
            centerX + radius,
            centerY + radius,
            intArrayOf(GRADIENT_START, GRADIENT_MIDDLE, GRADIENT_END),
            floatArrayOf(0f, 0.52f, 1f),
            Shader.TileMode.CLAMP,
        )
        rimPaint.strokeWidth = 1.2f * scale
        monogramPaint.strokeWidth = 11f * scale
    }

    override fun onDraw(canvas: Canvas) {
        val radius = min(width, height) / 2f
        val centerX = width / 2f
        val centerY = height / 2f
        canvas.drawCircle(centerX, centerY, radius, backgroundPaint)
        canvas.drawCircle(centerX, centerY, radius * HALO_RATIO, haloPaint)

        fun x(value: Float) = centerX + (value - VIEWPORT_CENTER) * scale
        fun y(value: Float) = centerY + (value - VIEWPORT_CENTER) * scale

        // White K: upright stem, upper arm and lower leg, the same shape as the launcher icon.
        canvas.drawLine(x(41f), y(33f), x(41f), y(75f), monogramPaint)
        canvas.drawLine(x(44f), y(55f), x(65f), y(33f), monogramPaint)
        canvas.drawLine(x(46f), y(53f), x(68f), y(75f), monogramPaint)
        canvas.drawCircle(x(74f), y(30f), 3.6f * scale, sparkPaint)
        canvas.drawCircle(centerX, centerY, radius - 0.6f * scale, rimPaint)
    }

    private companion object {
        const val VIEWPORT_CENTER = 54f
        const val VIEWPORT_HALF = 54f
        const val HALO_RATIO = 37f / 54f

        val GRADIENT_START = 0xFF210A3B.toInt()
        val GRADIENT_MIDDLE = 0xFF4C1D95.toInt()
        val GRADIENT_END = 0xFF8B5CF6.toInt()
        val HALO = 0x1FFFFFFF
        val RIM = 0x40FFFFFF
        val SPARK = 0xFFE9D5FF.toInt()
    }
}
