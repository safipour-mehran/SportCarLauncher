package com.custom.carlauncher

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.SweepGradient
import android.graphics.Typeface
import android.util.AttributeSet
import android.view.View
import android.view.animation.DecelerateInterpolator
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

class SpeedometerView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private val maxSpeed = 240f
    private val startAngle = 135f
    private val sweepAngle = 270f

    private var currentSpeed = 0f
    private var maxRecordedSpeed = 0f
    private var animator: ValueAnimator? = null

    private var cx = 0f
    private var cy = 0f
    private var radius = 0f
    private val arcRect = RectF()
    private val shaderMatrix = Matrix()

    private val bgCirclePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#13171F")
        style = Paint.Style.FILL
    }

    private val rimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#40FFFFFF")
        style = Paint.Style.STROKE
        strokeWidth = 2f
    }

    private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#28313F")
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }

    private val progressPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }

    private val majorTickPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#E6F2FA")
        strokeCap = Paint.Cap.ROUND
    }

    private val minorTickPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#5F6978")
        strokeCap = Paint.Cap.ROUND
    }

    private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#9299A5")
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create("sans-serif", Typeface.NORMAL)
    }

    private val needlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#A9D9F5")
        strokeCap = Paint.Cap.ROUND
    }

    private val hubOuterPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#222834")
        style = Paint.Style.FILL
    }

    private val hubInnerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#F3F4F6")
        style = Paint.Style.FILL
    }

    private val speedTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#F3F4F6")
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create("sans-serif-light", Typeface.NORMAL)
    }

    private val unitTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#A9D9F5")
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    }

    private val maxTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#9299A5")
        textAlign = Paint.Align.CENTER
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        cx = w / 2f
        cy = h * 0.50f
        radius = min(w, h) * 0.44f

        val strokeW = radius * 0.068f
        trackPaint.strokeWidth = strokeW
        progressPaint.strokeWidth = strokeW
        majorTickPaint.strokeWidth = radius * 0.016f
        minorTickPaint.strokeWidth = radius * 0.010f
        needlePaint.strokeWidth = radius * 0.024f

        labelPaint.textSize = radius * 0.105f
        speedTextPaint.textSize = radius * 0.34f
        unitTextPaint.textSize = radius * 0.095f
        maxTextPaint.textSize = radius * 0.075f

        val arcInset = radius * 0.88f
        arcRect.set(cx - arcInset, cy - arcInset, cx + arcInset, cy + arcInset)

        val gradient = SweepGradient(
            cx,
            cy,
            intArrayOf(
                Color.parseColor("#6BAFD8"),
                Color.parseColor("#A9D9F5"),
                Color.parseColor("#DCEFFC"),
                Color.parseColor("#E5C07B"),
                Color.parseColor("#E07A7A")
            ),
            floatArrayOf(0f, 0.35f, 0.56f, 0.72f, 1f)
        )
        shaderMatrix.setRotate(startAngle - 2f, cx, cy)
        gradient.setLocalMatrix(shaderMatrix)
        progressPaint.shader = gradient
    }

    fun setSpeed(speedKmh: Float, animate: Boolean = true) {
        val target = speedKmh.coerceIn(0f, maxSpeed)
        if (target > maxRecordedSpeed) {
            maxRecordedSpeed = target
        }

        animator?.cancel()
        if (animate) {
            animator = ValueAnimator.ofFloat(currentSpeed, target).apply {
                duration = 280L
                interpolator = DecelerateInterpolator()
                addUpdateListener {
                    currentSpeed = it.animatedValue as Float
                    invalidate()
                }
                start()
            }
        } else {
            currentSpeed = target
            invalidate()
        }
    }

    fun resetPeak() {
        maxRecordedSpeed = currentSpeed
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (radius <= 0f) return

        canvas.drawCircle(cx, cy, radius * 0.97f, bgCirclePaint)
        canvas.drawCircle(cx, cy, radius * 0.97f, rimPaint)

        canvas.drawArc(arcRect, startAngle, sweepAngle, false, trackPaint)
        val activeSweep = (currentSpeed / maxSpeed) * sweepAngle
        if (activeSweep > 0.5f) {
            canvas.drawArc(arcRect, startAngle, activeSweep, false, progressPaint)
        }

        for (value in 0..maxSpeed.toInt() step 10) {
            val isMajor = value % 20 == 0
            val angleDeg = startAngle + (value / maxSpeed) * sweepAngle
            val angleRad = Math.toRadians(angleDeg.toDouble())
            val cosA = cos(angleRad).toFloat()
            val sinA = sin(angleRad).toFloat()

            val outerR = radius * 0.78f
            val innerR = if (isMajor) radius * 0.69f else radius * 0.74f

            canvas.drawLine(
                cx + cosA * outerR,
                cy + sinA * outerR,
                cx + cosA * innerR,
                cy + sinA * innerR,
                if (isMajor) majorTickPaint else minorTickPaint
            )

            if (value % 40 == 0) {
                val textR = radius * 0.55f
                val tx = cx + cosA * textR
                val ty = cy + sinA * textR + labelPaint.textSize * 0.35f
                canvas.drawText(value.toString(), tx, ty, labelPaint)
            }
        }

        val needleDeg = startAngle + (currentSpeed / maxSpeed) * sweepAngle
        val needleRad = Math.toRadians(needleDeg.toDouble())
        val nCos = cos(needleRad).toFloat()
        val nSin = sin(needleRad).toFloat()
        canvas.drawLine(
            cx - nCos * (radius * 0.12f),
            cy - nSin * (radius * 0.12f),
            cx + nCos * (radius * 0.69f),
            cy + nSin * (radius * 0.69f),
            needlePaint
        )

        canvas.drawCircle(cx, cy, radius * 0.075f, hubOuterPaint)
        canvas.drawCircle(cx, cy, radius * 0.032f, hubInnerPaint)

        canvas.drawText(currentSpeed.toInt().toString(), cx, cy + radius * 0.52f, speedTextPaint)
        canvas.drawText("KM/H", cx, cy + radius * 0.67f, unitTextPaint)
        canvas.drawText("MAX ${maxRecordedSpeed.toInt()}", cx, cy + radius * 0.82f, maxTextPaint)
    }

    override fun onDetachedFromWindow() {
        animator?.cancel()
        super.onDetachedFromWindow()
    }
}
