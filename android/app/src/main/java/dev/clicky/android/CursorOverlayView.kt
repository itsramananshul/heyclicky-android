package dev.clicky.android

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PointF
import android.graphics.RectF
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.util.TypedValue
import android.view.View
import android.view.animation.AccelerateDecelerateInterpolator
import android.view.animation.OvershootInterpolator
import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Full-screen, touch-through layer that draws Clicky's blue triangle as it
 * flies out of the bubble and points at something in another app, plus the
 * label next to it and a caption of what Clicky is saying.
 *
 * This is the phone version of the Mac app's BlueCursorView
 * (OverlayWindow.swift): same triangle, same #3380FF glow, same curved
 * flight that grows mid-air and turns to face where it is going.
 * Every position passed in is in real screen pixels.
 */
class CursorOverlayView(context: Context) : View(context) {

    private val cursorBlue = Color.parseColor("#3380FF")
    private val triangleSideLength = dp(22f)
    private val triangleHeight = triangleSideLength * sqrt(3f) / 2f
    private val restingTriangleRotationDegrees = -35f

    private val trianglePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = cursorBlue
        style = Paint.Style.FILL
        setShadowLayer(dp(9f), 0f, 0f, cursorBlue)
    }
    private val targetRingPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = cursorBlue
        style = Paint.Style.STROKE
        strokeWidth = dp(2.5f)
    }
    private val labelBackgroundPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = cursorBlue
        setShadowLayer(dp(6f), 0f, 0f, Color.argb(128, 0x33, 0x80, 0xFF))
    }
    private val labelTextPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textSize = sp(14f)
        isFakeBoldText = true
    }
    private val captionBackgroundPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(242, 22, 22, 24)
        setShadowLayer(dp(14f), 0f, dp(5f), Color.argb(90, 0, 0, 0))
    }
    private val captionTextPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textSize = sp(15f)
    }

    // Triangle with its tip at (0,0) pointing straight up, so the tip lands exactly on the target.
    private val trianglePathWithTipAtOrigin = Path().apply {
        moveTo(0f, 0f)
        lineTo(-triangleSideLength / 2f, triangleHeight)
        lineTo(triangleSideLength / 2f, triangleHeight)
        close()
    }

    private var isCursorOutOfBubble = false
    private val cursorTipScreenPosition = PointF()
    private var cursorRotationDegrees = restingTriangleRotationDegrees
    private var cursorFlightScale = 1f
    private var cursorFlightAnimator: ValueAnimator? = null

    private var targetRingProgress = 0f
    private var targetRingAnimator: ValueAnimator? = null

    private var pointingLabelText: String? = null
    private var pointingLabelScale = 0f

    private var captionStaticLayout: StaticLayout? = null
    private var captionAlpha = 0f
    private var captionPrefersTopOfScreen = false
    private var captionFadeAnimator: ValueAnimator? = null

    private val viewLocationOnScreen = IntArray(2)

    val isPointing: Boolean
        get() = isCursorOutOfBubble

    /** Flies the triangle from the bubble to [targetScreenPoint] and shows [elementLabel] when it lands. */
    fun flyCursorToTarget(bubbleCenterScreenPoint: PointF, targetScreenPoint: PointF, elementLabel: String?) {
        isCursorOutOfBubble = true
        pointingLabelText = elementLabel ?: NAVIGATION_POINTER_PHRASES.random()
        pointingLabelScale = 0f
        // Keep the caption out of the way of whatever Clicky is pointing at.
        captionPrefersTopOfScreen = targetScreenPoint.y > height / 2f
        animateCursorAlongArc(bubbleCenterScreenPoint, targetScreenPoint) {
            settleRotationAndPopLabel()
            startTargetRingPulse()
        }
    }

    /** Flies the triangle home into the bubble, then hides it. */
    fun flyCursorBackToBubble(bubbleCenterScreenPoint: PointF, onLanded: () -> Unit = {}) {
        if (!isCursorOutOfBubble) {
            onLanded()
            return
        }
        pointingLabelText = null
        targetRingAnimator?.cancel()
        targetRingProgress = 0f
        animateCursorAlongArc(PointF(cursorTipScreenPosition.x, cursorTipScreenPosition.y), bubbleCenterScreenPoint) {
            isCursorOutOfBubble = false
            invalidate()
            onLanded()
        }
    }

    fun showCaption(captionText: String) {
        val captionMaximumWidth = min(width - dp(40f), dp(380f)).toInt().coerceAtLeast(1)
        captionStaticLayout = StaticLayout.Builder
            .obtain(captionText, 0, captionText.length, captionTextPaint, captionMaximumWidth)
            .setAlignment(Layout.Alignment.ALIGN_NORMAL)
            .setLineSpacing(dp(2f), 1f)
            .setMaxLines(8)
            .setEllipsize(android.text.TextUtils.TruncateAt.END)
            .build()
        if (!isCursorOutOfBubble) captionPrefersTopOfScreen = false
        animateCaptionAlpha(1f)
    }

    fun hideCaption() {
        animateCaptionAlpha(0f)
    }

    private fun animateCursorAlongArc(startScreenPoint: PointF, endScreenPoint: PointF, onArrived: () -> Unit) {
        cursorFlightAnimator?.cancel()
        val flightDistance = hypot(endScreenPoint.x - startScreenPoint.x, endScreenPoint.y - startScreenPoint.y)
        // Bow the path sideways by a quarter of its length so it swoops like the Mac buddy.
        val midpointX = (startScreenPoint.x + endScreenPoint.x) / 2f
        val midpointY = (startScreenPoint.y + endScreenPoint.y) / 2f
        val perpendicularX = if (flightDistance > 0f) -(endScreenPoint.y - startScreenPoint.y) / flightDistance else 0f
        val perpendicularY = if (flightDistance > 0f) (endScreenPoint.x - startScreenPoint.x) / flightDistance else 0f
        val arcBow = flightDistance * 0.25f
        val controlPoint = PointF(midpointX + perpendicularX * arcBow, midpointY + perpendicularY * arcBow)

        cursorTipScreenPosition.set(startScreenPoint)
        cursorFlightAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = (380 + flightDistance * 0.35f).toLong().coerceIn(420, 950)
            interpolator = AccelerateDecelerateInterpolator()
            addUpdateListener { animator ->
                val progress = animator.animatedValue as Float
                val inverseProgress = 1f - progress
                cursorTipScreenPosition.x = inverseProgress * inverseProgress * startScreenPoint.x +
                    2f * inverseProgress * progress * controlPoint.x + progress * progress * endScreenPoint.x
                cursorTipScreenPosition.y = inverseProgress * inverseProgress * startScreenPoint.y +
                    2f * inverseProgress * progress * controlPoint.y + progress * progress * endScreenPoint.y
                // Face the direction of travel: the tip leads.
                val tangentX = 2f * inverseProgress * (controlPoint.x - startScreenPoint.x) +
                    2f * progress * (endScreenPoint.x - controlPoint.x)
                val tangentY = 2f * inverseProgress * (controlPoint.y - startScreenPoint.y) +
                    2f * progress * (endScreenPoint.y - controlPoint.y)
                if (hypot(tangentX, tangentY) > 0.01f) {
                    cursorRotationDegrees = Math.toDegrees(atan2(tangentY, tangentX).toDouble()).toFloat() + 90f
                }
                cursorFlightScale = 1f + 0.3f * sin(PI.toFloat() * progress)
                invalidate()
            }
            addListener(object : AnimatorListenerAdapter() {
                private var wasCanceled = false
                override fun onAnimationCancel(animation: Animator) {
                    wasCanceled = true
                }

                override fun onAnimationEnd(animation: Animator) {
                    cursorFlightScale = 1f
                    if (!wasCanceled) onArrived()
                }
            })
            start()
        }
    }

    private fun settleRotationAndPopLabel() {
        val rotationAtLanding = cursorRotationDegrees
        ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 320
            interpolator = OvershootInterpolator(1.6f)
            addUpdateListener { animator ->
                val progress = animator.animatedValue as Float
                cursorRotationDegrees = rotationAtLanding +
                    (shortestRotationDelta(rotationAtLanding, restingTriangleRotationDegrees)) * progress
                pointingLabelScale = progress
                invalidate()
            }
            start()
        }
    }

    private fun startTargetRingPulse() {
        targetRingAnimator?.cancel()
        targetRingAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 1200
            repeatCount = ValueAnimator.INFINITE
            addUpdateListener { animator ->
                targetRingProgress = animator.animatedValue as Float
                invalidate()
            }
            start()
        }
    }

    private fun animateCaptionAlpha(targetCaptionAlpha: Float) {
        captionFadeAnimator?.cancel()
        captionFadeAnimator = ValueAnimator.ofFloat(captionAlpha, targetCaptionAlpha).apply {
            duration = 220
            addUpdateListener { animator ->
                captionAlpha = animator.animatedValue as Float
                invalidate()
            }
            start()
        }
    }

    override fun onDetachedFromWindow() {
        cursorFlightAnimator?.cancel()
        targetRingAnimator?.cancel()
        captionFadeAnimator?.cancel()
        super.onDetachedFromWindow()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        // Positions arrive in screen pixels; shift by wherever this window really sits.
        getLocationOnScreen(viewLocationOnScreen)
        canvas.save()
        canvas.translate(-viewLocationOnScreen[0].toFloat(), -viewLocationOnScreen[1].toFloat())

        if (isCursorOutOfBubble) {
            drawTargetRing(canvas)
            drawCursorTriangle(canvas)
            drawPointingLabel(canvas)
        }
        canvas.restore()

        drawCaption(canvas)
    }

    private fun drawTargetRing(canvas: Canvas) {
        if (targetRingProgress <= 0f) return
        targetRingPaint.alpha = ((1f - targetRingProgress) * 200).toInt()
        canvas.drawCircle(
            cursorTipScreenPosition.x,
            cursorTipScreenPosition.y,
            dp(6f) + dp(22f) * targetRingProgress,
            targetRingPaint,
        )
    }

    private fun drawCursorTriangle(canvas: Canvas) {
        canvas.save()
        canvas.translate(cursorTipScreenPosition.x, cursorTipScreenPosition.y)
        canvas.rotate(cursorRotationDegrees)
        canvas.scale(cursorFlightScale, cursorFlightScale)
        canvas.drawPath(trianglePathWithTipAtOrigin, trianglePaint)
        canvas.restore()
    }

    private fun drawPointingLabel(canvas: Canvas) {
        val labelText = pointingLabelText ?: return
        if (pointingLabelScale <= 0f) return

        val horizontalPadding = dp(11f)
        val verticalPadding = dp(6f)
        val labelTextWidth = labelTextPaint.measureText(labelText)
        val labelWidth = labelTextWidth + horizontalPadding * 2
        val labelHeight = labelTextPaint.textSize + verticalPadding * 2

        // Sit below-right of the tip, like a tooltip on a mouse cursor; flip when it would leave the screen.
        val screenRight = viewLocationOnScreen[0] + width.toFloat()
        val screenBottom = viewLocationOnScreen[1] + height.toFloat()
        var labelLeft = cursorTipScreenPosition.x + dp(14f)
        var labelTop = cursorTipScreenPosition.y + dp(22f)
        if (labelLeft + labelWidth > screenRight - dp(8f)) labelLeft = cursorTipScreenPosition.x - dp(14f) - labelWidth
        if (labelTop + labelHeight > screenBottom - dp(8f)) labelTop = cursorTipScreenPosition.y - dp(22f) - labelHeight

        canvas.save()
        canvas.scale(pointingLabelScale, pointingLabelScale, labelLeft, labelTop)
        val labelRect = RectF(labelLeft, labelTop, labelLeft + labelWidth, labelTop + labelHeight)
        canvas.drawRoundRect(labelRect, labelHeight / 2f, labelHeight / 2f, labelBackgroundPaint)
        canvas.drawText(
            labelText,
            labelLeft + horizontalPadding,
            labelTop + verticalPadding - labelTextPaint.ascent() * 0.92f,
            labelTextPaint,
        )
        canvas.restore()
    }

    private fun drawCaption(canvas: Canvas) {
        val captionLayout = captionStaticLayout ?: return
        if (captionAlpha <= 0f) return

        val captionPadding = dp(14f)
        val captionCardWidth = captionLayout.width + captionPadding * 2
        val captionCardHeight = captionLayout.height + captionPadding * 2
        val captionLeft = (width - captionCardWidth) / 2f
        val captionTop = if (captionPrefersTopOfScreen) dp(64f) else height - captionCardHeight - dp(110f)

        val alphaByte = (captionAlpha * 255).toInt()
        captionBackgroundPaint.alpha = (captionAlpha * 242).toInt()
        captionTextPaint.alpha = alphaByte
        val captionRect = RectF(captionLeft, captionTop, captionLeft + captionCardWidth, captionTop + captionCardHeight)
        canvas.drawRoundRect(captionRect, dp(18f), dp(18f), captionBackgroundPaint)
        canvas.save()
        canvas.translate(captionLeft + captionPadding, captionTop + captionPadding)
        captionLayout.draw(canvas)
        canvas.restore()
    }

    private fun shortestRotationDelta(fromDegrees: Float, toDegrees: Float): Float {
        var rotationDelta = (toDegrees - fromDegrees) % 360f
        if (rotationDelta > 180f) rotationDelta -= 360f
        if (rotationDelta < -180f) rotationDelta += 360f
        return rotationDelta
    }

    private fun dp(value: Float): Float =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value, resources.displayMetrics)

    private fun sp(value: Float): Float =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, value, resources.displayMetrics)

    private companion object {
        // Same phrases the Mac buddy uses when the model gives no label.
        val NAVIGATION_POINTER_PHRASES = listOf("right here!", "this one!", "over here!", "tap this!", "here it is!")
    }
}
