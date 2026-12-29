package com.capsule.recorder

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View

/**
 * Shows the crop frame over the video preview.
 * Presets show a fixed centre frame. In manual mode the frame and its corners can be dragged.
 * The crop rectangle is stored in fractions of the video (0..1) on both axes.
 */
class CropOverlayView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    private companion object {
        const val HANDLE_NONE = 0
        const val HANDLE_TL = 1
        const val HANDLE_TR = 2
        const val HANDLE_BL = 3
        const val HANDLE_BR = 4
        const val HANDLE_MOVE = 5
    }

    private var videoW = 0
    private var videoH = 0
    private val rect = RectF(0f, 0f, 1f, 1f) // left, top, right, bottom in 0..1 of the video
    private var showCrop = false
    private var manual = false
    private var presetAspect: Float? = null
    private var activeHandle = HANDLE_NONE
    private var lastTouchX = 0f
    private var lastTouchY = 0f
    private val density = resources.displayMetrics.density

    var onRectChanged: (() -> Unit)? = null

    private val scrim = Paint().apply {
        color = 0x99000000.toInt()
        style = Paint.Style.FILL
    }
    private val border = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFFFFFFF.toInt()
        style = Paint.Style.STROKE
        strokeWidth = 2f * density
    }
    private val handleFill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFFFFFFF.toInt()
        style = Paint.Style.FILL
    }
    private val handleStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xCC000000.toInt()
        style = Paint.Style.STROKE
        strokeWidth = 1.5f * density
    }

    fun setVideoSize(w: Int, h: Int) {
        if (w > 0 && h > 0) {
            videoW = w
            videoH = h
            val a = presetAspect
            if (!manual && a != null) applyCenterAspect(a)
            invalidate()
        }
    }

    /** Current crop rectangle in 0..1 of the video. Full rect means "no crop". */
    val cropRect: RectF
        get() = RectF(rect)

    /** aspect == null means no crop. */
    fun setPreset(aspect: Float?) {
        manual = false
        presetAspect = aspect
        if (aspect == null) {
            rect.set(0f, 0f, 1f, 1f)
            showCrop = false
        } else {
            showCrop = true
            if (videoW > 0 && videoH > 0) applyCenterAspect(aspect)
        }
        activeHandle = HANDLE_NONE
        invalidate()
        onRectChanged?.invoke()
    }

    private fun applyCenterAspect(a: Float) {
        val va = videoW.toFloat() / videoH.toFloat()
        if (va > a) {
            // Video is wider than the target: keep full height, cut the sides.
            val fx = (a / va).coerceIn(0.05f, 1f)
            val m = (1f - fx) / 2f
            rect.set(m, 0f, 1f - m, 1f)
        } else {
            // Video is taller than the target: keep full width, cut top and bottom.
            val fy = (va / a).coerceIn(0.05f, 1f)
            val m = (1f - fy) / 2f
            rect.set(0f, m, 1f, 1f - m)
        }
    }

    fun enableManual() {
        manual = true
        showCrop = true
        presetAspect = null
        if (videoW <= 0 || videoH <= 0) rect.set(0f, 0f, 1f, 1f)
        invalidate()
    }

    private fun fitRect(): RectF {
        val vw = width.toFloat()
        val vh = height.toFloat()
        val scale = minOf(vw / videoW, vh / videoH)
        val fw = videoW * scale
        val fh = videoH * scale
        val left = (vw - fw) / 2f
        val top = (vh - fh) / 2f
        return RectF(left, top, left + fw, top + fh)
    }

    private fun viewRect(fit: RectF): RectF = RectF(
        fit.left + rect.left * fit.width(),
        fit.top + rect.top * fit.height(),
        fit.left + rect.right * fit.width(),
        fit.top + rect.bottom * fit.height()
    )

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (!showCrop || videoW <= 0 || videoH <= 0) return
        val vw = width.toFloat()
        val vh = height.toFloat()
        if (vw <= 0f || vh <= 0f) return

        val fit = fitRect()
        val r = viewRect(fit)

        canvas.drawRect(0f, 0f, vw, r.top, scrim)
        canvas.drawRect(0f, r.bottom, vw, vh, scrim)
        canvas.drawRect(0f, r.top, r.left, r.bottom, scrim)
        canvas.drawRect(r.right, r.top, vw, r.bottom, scrim)

        val radius = 4f * density
        canvas.drawRoundRect(r, radius, radius, border)

        if (manual) {
            val hr = 7f * density
            for ((cx, cy) in listOf(
                r.left to r.top, r.right to r.top, r.left to r.bottom, r.right to r.bottom
            )) {
                canvas.drawCircle(cx, cy, hr, handleFill)
                canvas.drawCircle(cx, cy, hr, handleStroke)
            }
        }
    }

    private fun near(x: Float, y: Float, cx: Float, cy: Float): Boolean {
        val d = 28f * density
        return Math.abs(x - cx) <= d && Math.abs(y - cy) <= d
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (!manual || !showCrop || videoW <= 0 || videoH <= 0) return false
        val fit = fitRect()
        val r = viewRect(fit)
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                lastTouchX = event.x
                lastTouchY = event.y
                activeHandle = when {
                    near(event.x, event.y, r.left, r.top) -> HANDLE_TL
                    near(event.x, event.y, r.right, r.top) -> HANDLE_TR
                    near(event.x, event.y, r.left, r.bottom) -> HANDLE_BL
                    near(event.x, event.y, r.right, r.bottom) -> HANDLE_BR
                    r.contains(event.x, event.y) -> HANDLE_MOVE
                    else -> HANDLE_NONE
                }
                return activeHandle != HANDLE_NONE
            }
            MotionEvent.ACTION_MOVE -> {
                if (activeHandle == HANDLE_NONE) return false
                val dx = event.x - lastTouchX
                val dy = event.y - lastTouchY
                lastTouchX = event.x
                lastTouchY = event.y
                val minW = maxOf(48f * density, fit.width() * 0.06f)
                val minH = maxOf(48f * density, fit.height() * 0.06f)
                when (activeHandle) {
                    HANDLE_MOVE -> {
                        val w = r.width()
                        val h = r.height()
                        r.offset(dx, dy)
                        if (r.left < fit.left) r.offsetTo(fit.left, r.top)
                        if (r.top < fit.top) r.offsetTo(r.left, fit.top)
                        if (r.right > fit.right) r.offsetTo(fit.right - w, r.top)
                        if (r.bottom > fit.bottom) r.offsetTo(r.left, fit.bottom - h)
                    }
                    HANDLE_TL -> {
                        r.left = (r.left + dx).coerceIn(fit.left, r.right - minW)
                        r.top = (r.top + dy).coerceIn(fit.top, r.bottom - minH)
                    }
                    HANDLE_TR -> {
                        r.right = (r.right + dx).coerceIn(r.left + minW, fit.right)
                        r.top = (r.top + dy).coerceIn(fit.top, r.bottom - minH)
                    }
                    HANDLE_BL -> {
                        r.left = (r.left + dx).coerceIn(fit.left, r.right - minW)
                        r.bottom = (r.bottom + dy).coerceIn(r.top + minH, fit.bottom)
                    }
                    HANDLE_BR -> {
                        r.right = (r.right + dx).coerceIn(r.left + minW, fit.right)
                        r.bottom = (r.bottom + dy).coerceIn(r.top + minH, fit.bottom)
                    }
                }
                rect.set(
                    ((r.left - fit.left) / fit.width()).coerceIn(0f, 1f),
                    ((r.top - fit.top) / fit.height()).coerceIn(0f, 1f),
                    ((r.right - fit.left) / fit.width()).coerceIn(0f, 1f),
                    ((r.bottom - fit.top) / fit.height()).coerceIn(0f, 1f)
                )
                invalidate()
                onRectChanged?.invoke()
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (activeHandle != HANDLE_NONE) {
                    activeHandle = HANDLE_NONE
                    onRectChanged?.invoke()
                    return true
                }
            }
        }
        return false
    }
}
