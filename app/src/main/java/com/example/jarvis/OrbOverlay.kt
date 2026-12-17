package com.example.jarvis

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RectF
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.WindowManager

/**
 * A small floating arc-reactor in the corner of the screen. It pulses while JARVIS is listening, turns
 * red in an emergency, and being a visible overlay it also lets Android allow JARVIS to open apps while
 * you are not looking at the screen. Needs "Display over other apps" (granted once in setup).
 * Main thread only.
 */
class OrbOverlay(private val context: Context) {

    private val wm = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private var view: OrbView? = null

    private fun dp(v: Int) = (v * context.resources.displayMetrics.density).toInt()

    /** [visible] false = a 1-pixel invisible window (keeps the app-launch privilege without drawing anything). */
    fun show(visible: Boolean) {
        hide()
        if (!Settings.canDrawOverlays(context)) return
        val size = if (visible) dp(52) else 1
        val lp = WindowManager.LayoutParams(
            size, size,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.END
            x = dp(10)
            y = dp(48)
        }
        val v = OrbView(context, visible)
        try {
            wm.addView(v, lp)
            view = v
        } catch (e: Exception) {
            // Overlay not permitted; JARVIS still works, it just can't show the orb.
        }
    }

    fun hide() {
        view?.let {
            it.shutdown()
            try { wm.removeView(it) } catch (_: Exception) {}
        }
        view = null
    }

    fun setEmergency(on: Boolean) { view?.emergency = on }

    /** Draw nothing (used by silent emergency mode so nobody watching the screen sees a change). */
    fun setStealth(on: Boolean) { view?.stealth = on }

    private class OrbView(context: Context, private val drawOrb: Boolean) : View(context) {
        var emergency = false
        var stealth = false
        private var angle = 0f
        private val cyan = Color.parseColor("#39D9FF")
        private val red = Color.parseColor("#FF4D4D")
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeCap = Paint.Cap.ROUND }
        private val rect = RectF()

        private val tick = object : Runnable {
            override fun run() {
                angle = (angle + 7f) % 360f
                invalidate()
                postDelayed(this, 66)
            }
        }

        override fun onAttachedToWindow() {
            super.onAttachedToWindow()
            if (drawOrb) post(tick)
        }

        override fun onDetachedFromWindow() {
            removeCallbacks(tick)
            super.onDetachedFromWindow()
        }

        fun shutdown() { removeCallbacks(tick) }

        override fun onDraw(canvas: Canvas) {
            if (!drawOrb || stealth) return
            val w = width.toFloat()
            val cx = w / 2f
            val cy = height / 2f
            val r = w / 2f - 4f
            paint.color = if (emergency) red else cyan

            paint.style = Paint.Style.STROKE
            paint.strokeWidth = 3f
            canvas.drawCircle(cx, cy, r, paint)

            paint.strokeWidth = 5f
            rect.set(cx - r + 8f, cy - r + 8f, cx + r - 8f, cy + r - 8f)
            for (i in 0 until 3) canvas.drawArc(rect, angle + i * 120f, 70f, false, paint)

            paint.style = Paint.Style.FILL
            paint.alpha = 210
            canvas.drawCircle(cx, cy, r * 0.28f, paint)
        }
    }
}
