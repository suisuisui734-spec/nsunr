package com.nsunr.runtime

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.view.MotionEvent
import android.view.View

class TouchHudOverlayView(context: Context) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textSize = 28f
        alpha = 210
    }
    var visibleHud = true
        set(value) { field = value; invalidate() }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (!visibleHud) return
        val w = width.toFloat()
        val h = height.toFloat()
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 3f
        canvas.drawCircle(w * .16f, h * .75f, h * .14f, paint)
        canvas.drawCircle(w * .82f, h * .72f, h * .10f, paint)
        paint.style = Paint.Style.FILL
        canvas.drawText("WASD", w * .13f, h * .76f, paint)
        canvas.drawText("A  B  X  Y", w * .76f, h * .73f, paint)
    }
    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (!visibleHud) return false
        if (event.actionMasked == MotionEvent.ACTION_UP) performClick()
        return true
    }
    override fun performClick(): Boolean = super.performClick()
}
