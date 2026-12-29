package com.capsule.recorder

import android.animation.ObjectAnimator
import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.math.abs

/**
 * A small floating "capsule" (pill) drawn over other apps. It shows the elapsed time and
 * has a stop button. Drag it anywhere on the screen.
 */
class OverlayCapsule(private val context: Context, private val onStop: () -> Unit) {
    private val wm = context.getSystemService(WindowManager::class.java)
    private val density = context.resources.displayMetrics.density
    private val prefs = context.getSharedPreferences("capsule_prefs", Context.MODE_PRIVATE)

    private val root: LinearLayout
    private val timerView: TextView
    private val dot: View
    private val params: WindowManager.LayoutParams
    private val pulse: ObjectAnimator

    private fun dp(v: Number): Int = (v.toFloat() * density + 0.5f).toInt()

    init {
        root = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(10), dp(5), dp(5), dp(5))
            background = GradientDrawable().apply {
                cornerRadius = dp(100).toFloat()
                setColor(Color.parseColor("#F5141418"))
                setStroke(dp(1), Color.parseColor("#40FFFFFF"))
            }
            elevation = dp(10).toFloat()
        }

        dot = View(context).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.parseColor("#FF453A"))
            }
        }
        root.addView(dot, LinearLayout.LayoutParams(dp(10), dp(10)).apply {
            marginStart = dp(6)
            marginEnd = dp(10)
        })

        timerView = TextView(context).apply {
            text = "00:00"
            setTextColor(Color.WHITE)
            textSize = 15f
            typeface = Typeface.MONOSPACE
            setTypeface(Typeface.MONOSPACE, Typeface.BOLD)
            includeFontPadding = false
        }
        root.addView(timerView, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { marginEnd = dp(12) })

        val divider = View(context).apply { setBackgroundColor(Color.parseColor("#33FFFFFF")) }
        root.addView(divider, LinearLayout.LayoutParams(dp(1), dp(22)).apply {
            gravity = Gravity.CENTER_VERTICAL
            marginEnd = dp(8)
        })

        val stopButton = FrameLayout(context).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.WHITE)
            }
            isClickable = true
            isFocusable = true
            contentDescription = "Stop recording"
            setOnClickListener { onStop() }
        }
        val square = View(context).apply {
            background = GradientDrawable().apply {
                cornerRadius = dp(3).toFloat()
                setColor(Color.parseColor("#141418"))
            }
        }
        stopButton.addView(square, FrameLayout.LayoutParams(dp(12), dp(12), Gravity.CENTER))
        root.addView(stopButton, LinearLayout.LayoutParams(dp(38), dp(38)))

        params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
        }

        pulse = ObjectAnimator.ofFloat(dot, View.ALPHA, 1f, 0.25f).apply {
            duration = 700
            repeatCount = ValueAnimator.INFINITE
            repeatMode = ValueAnimator.REVERSE
        }

        root.setOnTouchListener(object : View.OnTouchListener {
            private var startX = 0
            private var startY = 0
            private var downRawX = 0f
            private var downRawY = 0f
            private var moved = false

            override fun onTouch(v: View, e: MotionEvent): Boolean {
                when (e.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        startX = params.x
                        startY = params.y
                        downRawX = e.rawX
                        downRawY = e.rawY
                        moved = false
                        return true
                    }
                    MotionEvent.ACTION_MOVE -> {
                        val dx = (e.rawX - downRawX).toInt()
                        val dy = (e.rawY - downRawY).toInt()
                        if (abs(dx) + abs(dy) > dp(6)) moved = true
                        val size = screenSize()
                        params.x = (startX + dx).coerceIn(0, (size.first - root.width).coerceAtLeast(0))
                        params.y = (startY + dy).coerceIn(0, (size.second - root.height).coerceAtLeast(0))
                        runCatching { wm.updateViewLayout(root, params) }
                        return true
                    }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                        if (moved) {
                            prefs.edit().putInt("x", params.x).putInt("y", params.y).apply()
                        }
                        return true
                    }
                }
                return false
            }
        })
    }

    private fun screenSize(): Pair<Int, Int> {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val b = wm.maximumWindowMetrics.bounds
            b.width() to b.height()
        } else {
            val dm = context.resources.displayMetrics
            dm.widthPixels to dm.heightPixels
        }
    }

    private fun statusBarHeight(): Int {
        val id = context.resources.getIdentifier("status_bar_height", "dimen", "android")
        return if (id > 0) context.resources.getDimensionPixelSize(id) else dp(28)
    }

    fun show() {
        root.measure(
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
        )
        val w = root.measuredWidth.coerceAtLeast(dp(120))
        val h = root.measuredHeight.coerceAtLeast(dp(48))
        val size = screenSize()
        val savedX = prefs.getInt("x", Int.MIN_VALUE)
        val savedY = prefs.getInt("y", Int.MIN_VALUE)
        if (savedX == Int.MIN_VALUE || savedY == Int.MIN_VALUE) {
            params.x = ((size.first - w) / 2).coerceAtLeast(0)
            params.y = statusBarHeight() + dp(48)
        } else {
            params.x = savedX.coerceIn(0, (size.first - w).coerceAtLeast(0))
            params.y = savedY.coerceIn(0, (size.second - h).coerceAtLeast(0))
        }
        wm.addView(root, params)
        pulse.start()
    }

    fun hide() {
        runCatching { pulse.cancel() }
        runCatching { wm.removeView(root) }
    }

    fun setElapsed(ms: Long) {
        timerView.text = formatDuration(ms)
    }
}
