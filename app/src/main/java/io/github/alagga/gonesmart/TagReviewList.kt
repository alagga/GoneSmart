package io.github.alagga.gonesmart

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.widget.ListView
import kotlin.math.abs

/** Horizontal gestures for the tag results only. Taps, checkbox touches and
 * vertical scrolling stay with ListView until a clear left drag wins. */
internal class TagReviewList(context:Context):ListView(context) {
    var canSwipe: (Int)->Boolean = { false }
    var ignore: (Int)->Unit = {}
    private val slop=ViewConfiguration.get(context).scaledTouchSlop
    private var startX=0f
    private var startY=0f
    private var index=-1
    private var card:View?=null
    private var dragging=false
    private var settling=false
    private val paint=Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color=LibraryToolUi.ACCENT
        textAlign=Paint.Align.RIGHT
        textSize=14f*resources.displayMetrics.scaledDensity
        isFakeBoldText=true
    }

    override fun dispatchDraw(canvas:Canvas) {
        card?.let { row ->
            if(row.translationX<0 && row.parent===this) {
                val save=canvas.save()
                canvas.clipRect(row.right+row.translationX,row.top.toFloat(),row.right.toFloat(),row.bottom.toFloat())
                canvas.drawText("Ignore",row.right-16f*resources.displayMetrics.density,
                    (row.top+row.bottom-paint.ascent()-paint.descent())/2f,paint)
                canvas.restoreToCount(save)
            }
        }
        super.dispatchDraw(canvas)
    }

    fun resetSwipe() {
        val row=card
        card=null
        index=-1
        dragging=false
        settling=false
        row?.animate()?.cancel()
        row?.translationX=0f
        parent?.requestDisallowInterceptTouchEvent(false)
        invalidate()
    }

    private fun finishSwipe(commit:Boolean) {
        val row=card ?: return
        val position=index
        dragging=false
        settling=true
        row.animate().translationX(if(commit) -row.width.toFloat() else 0f)
            .setDuration(135L).withEndAction {
                val valid=card===row && getChildAt(position-firstVisiblePosition)===row
                resetSwipe()
                if(commit && valid && canSwipe(position)) ignore(position)
            }.start()
    }

    override fun dispatchTouchEvent(event:MotionEvent):Boolean {
        if(settling) return true
        if(event.actionMasked==MotionEvent.ACTION_DOWN) {
            resetSwipe()
            startX=event.x
            startY=event.y
            val pos=pointToPosition(startX.toInt(),startY.toInt())
            if(pos>=0 && canSwipe(pos)) {
                index=pos
                card=getChildAt(pos-firstVisiblePosition)
            }
        }
        val row=card ?: return super.dispatchTouchEvent(event)
        if(event.pointerCount>1 || event.actionMasked==MotionEvent.ACTION_CANCEL ||
            getChildAt(index-firstVisiblePosition)!==row) {
            val owned=dragging
            resetSwipe()
            return owned || super.dispatchTouchEvent(event)
        }
        val dx=event.x-startX
        val dy=event.y-startY
        if(event.actionMasked==MotionEvent.ACTION_MOVE && !dragging && maxOf(abs(dx),abs(dy))>slop) {
            if(!TagReviewPolicy.leftDrag(dx,dy)) {
                card=null
                return super.dispatchTouchEvent(event)
            }
            val cancel=MotionEvent.obtain(event)
            cancel.action=MotionEvent.ACTION_CANCEL
            try { super.dispatchTouchEvent(cancel) } finally { cancel.recycle() }
            parent?.requestDisallowInterceptTouchEvent(true)
            dragging=true
        }
        if(!dragging) {
            if(event.actionMasked==MotionEvent.ACTION_UP) card=null
            return super.dispatchTouchEvent(event)
        }
        row.translationX=dx.coerceIn(-row.width.toFloat(),0f)
        invalidate()
        if(event.actionMasked==MotionEvent.ACTION_UP) finishSwipe(TagReviewPolicy.dismiss(dx,row.width))
        return true
    }

    override fun onDetachedFromWindow() {
        resetSwipe()
        super.onDetachedFromWindow()
    }
}
