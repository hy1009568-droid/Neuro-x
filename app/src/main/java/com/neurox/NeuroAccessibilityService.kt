package com.neurox

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.PointF
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.View

class NeuroAccessibilityService : AccessibilityService() {
    private var windowManager: WindowManager? = null
    private var cursor: GlobalCursorView? = null

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager
        cursor = GlobalCursorView().also { view ->
            val params = WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.MATCH_PARENT,
                if (Build.VERSION.SDK_INT >= 26) WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY else WindowManager.LayoutParams.TYPE_SYSTEM_ALERT,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT
            ).apply { gravity = Gravity.TOP or Gravity.START }
            windowManager?.addView(view, params)
        }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {}
    override fun onInterrupt() {}

    override fun onDestroy() {
        try { cursor?.let { windowManager?.removeView(it) } } catch (_: Exception) {}
        cursor = null
        if (instance === this) instance = null
        super.onDestroy()
    }

    private fun move(x: Float, y: Float) { cursor?.setPoint(x, y) }

    private fun click(x: Float, y: Float) {
        val path = Path().apply { moveTo(x, y) }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, 85))
            .build()
        dispatchGesture(gesture, null, null)
    }

    private fun doubleClick(x: Float, y: Float) {
        val path = Path().apply { moveTo(x, y) }
        val builder = GestureDescription.Builder()
        builder.addStroke(GestureDescription.StrokeDescription(path, 0, 75))
        builder.addStroke(GestureDescription.StrokeDescription(path, 140, 75))
        dispatchGesture(builder.build(), null, null)
    }

    private fun scroll(down: Boolean) {
        val metrics = resources.displayMetrics
        val x = metrics.widthPixels * .5f
        val centerY = metrics.heightPixels * .5f
        val distance = metrics.heightPixels * .28f
        val path = Path().apply {
            moveTo(x, if (down) centerY - distance else centerY + distance)
            lineTo(x, if (down) centerY + distance else centerY - distance)
        }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, 320))
            .build()
        dispatchGesture(gesture, null, null)
    }

    private inner class GlobalCursorView : View(this@NeuroAccessibilityService) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 4f; color = 0xFF53E6FF.toInt() }
        private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF53E6FF.toInt() }
        private var px = .5f; private var py = .5f; private var selectedUntil = 0L
        fun setPoint(x: Float, y: Float) { px = x.coerceIn(0f,1f); py = y.coerceIn(0f,1f); postInvalidateOnAnimation() }
        fun select() { selectedUntil = System.currentTimeMillis()+350; invalidate() }
        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val selected = System.currentTimeMillis() < selectedUntil
            paint.color = if (selected) 0xFFFFC857.toInt() else 0xFF53E6FF.toInt()
            fill.color = paint.color
            canvas.drawCircle(px*width, py*height, 20f, paint)
            canvas.drawCircle(px*width, py*height, 3.5f, fill)
            if (selected) postInvalidateDelayed(35)
        }
    }

    companion object {
        @Volatile private var instance: NeuroAccessibilityService? = null
        @Volatile private var currentX = .5f
        @Volatile private var currentY = .5f
        fun updateCursor(x: Float, y: Float) {
            currentX = x; currentY = y
            instance?.let { service -> service.mainExecutor.execute { service.move(x, y) } }
        }
        private val handler = Handler(Looper.getMainLooper())
        private var pendingSingle: Runnable? = null
        private var lastBlinkAt = 0L

        fun registerBlink() {
            val now = System.currentTimeMillis()
            val service = instance ?: return
            service.mainExecutor.execute {
                val pending = pendingSingle
                if (pending != null && now - lastBlinkAt <= 430L) {
                    handler.removeCallbacks(pending)
                    pendingSingle = null
                    service.cursor?.select()
                    val metrics = service.resources.displayMetrics
                    service.doubleClick(currentX * metrics.widthPixels, currentY * metrics.heightPixels)
                } else {
                    lastBlinkAt = now
                    val task = Runnable {
                        val active = instance
                        if (active != null) {
                            val metrics = active.resources.displayMetrics
                            active.cursor?.select()
                            active.click(currentX * metrics.widthPixels, currentY * metrics.heightPixels)
                        }
                        pendingSingle = null
                    }
                    pendingSingle = task
                    handler.postDelayed(task, 430L)
                }
            }
        }

        fun performGlobalClick() {
            instance?.let { service ->
                service.mainExecutor.execute {
                    val metrics = service.resources.displayMetrics
                    service.cursor?.select()
                    service.click(currentX * metrics.widthPixels, currentY * metrics.heightPixels)
                }
            }
        }

        fun performScroll(down: Boolean) {
            instance?.let { service -> service.mainExecutor.execute { service.scroll(down) } }
        }
    }
}
