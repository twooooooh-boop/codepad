package com.forai.codepad

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.os.Handler
import android.os.Looper
import android.util.AttributeSet
import android.util.TypedValue
import android.view.MotionEvent
import android.view.View
import android.widget.AbsListView
import android.widget.FrameLayout
import android.widget.ListView
import android.widget.ScrollView
import androidx.core.content.ContextCompat
import kotlin.math.max

/**
 * Wraps one ScrollView or ListView and adds a thin fast scroller on the end edge.
 * Hidden until the content scrolls, fades out 700 ms after it stops, and can be dragged (36 dp wide touch zone).
 * Taps anywhere else go straight to the content.
 */
class ThumbFrame @JvmOverloads constructor(ctx: Context, attrs: AttributeSet? = null) : FrameLayout(ctx, attrs) {

    /** Colour of the thumb (drawn at 38% opacity times the fade). */
    var thumbColor: Int = defaultColor(ctx)
        set(v) {
            field = v
            invalidate()
        }

    private var target: View? = null
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rect = RectF()
    private val m = FloatArray(2)
    private var shown = 0f
    private var fadeTarget = 0f
    private var fade: ValueAnimator? = null
    private var dragging = false
    private var lastFirst = -1
    private var lastTop = Int.MIN_VALUE
    private val main = Handler(Looper.getMainLooper())
    private val hideRun = Runnable { fadeTo(0f, 900L) }

    private val zone = Ui.dp(ctx, 36)
    private val thumbW = Ui.dp(ctx, 4)
    private val edge = Ui.dp(ctx, 3)
    private val minThumb = Ui.dp(ctx, 32)

    private fun defaultColor(c: Context): Int {
        return try {
            val tv = TypedValue()
            c.theme.resolveAttribute(android.R.attr.textColorPrimary, tv, true)
            if (tv.resourceId != 0) ContextCompat.getColor(c, tv.resourceId) else Color.GRAY
        } catch (e: Exception) {
            Color.GRAY
        }
    }

    override fun onViewAdded(child: View) {
        super.onViewAdded(child)
        if (target != null) return
        if (child is ScrollView) {
            target = child
            child.setOnScrollChangeListener { _, _, _, _, _ -> onScrolled() }
        } else if (child is AbsListView) {
            target = child
            child.setOnScrollListener(object : AbsListView.OnScrollListener {
                override fun onScrollStateChanged(view: AbsListView?, scrollState: Int) {}

                override fun onScroll(view: AbsListView?, firstVisibleItem: Int, visibleItemCount: Int, totalItemCount: Int) {
                    val topNow = if (view != null && view.childCount > 0) view.getChildAt(0).top else 0
                    if (firstVisibleItem != lastFirst || topNow != lastTop) {
                        lastFirst = firstVisibleItem
                        lastTop = topNow
                        onScrolled()
                    }
                }
            })
        }
    }

    // ------------------------------------------------------------------ fading

    private fun onScrolled() {
        main.removeCallbacks(hideRun)
        if (fadeTarget != 1f) fadeTo(1f, 150L)
        if (!dragging) main.postDelayed(hideRun, 700L)
        invalidate()
    }

    private fun fadeTo(to: Float, ms: Long) {
        fade?.cancel()
        fadeTarget = to
        val a = ValueAnimator.ofFloat(shown, to)
        a.duration = ms
        a.addUpdateListener {
            shown = it.animatedValue as Float
            invalidate()
        }
        fade = a
        a.start()
    }

    override fun onDetachedFromWindow() {
        main.removeCallbacks(hideRun)
        fade?.cancel()
        super.onDetachedFromWindow()
    }

    // ------------------------------------------------------------------ measuring and drawing

    /** Fills [m] with {thumb size as a fraction of the track, position 0..1}. False when nothing can scroll. */
    private fun metrics(): Boolean {
        val t = target ?: return false
        if (height <= 0) return false
        val size: Float
        val pos: Float
        if (t is ScrollView) {
            val c = t.getChildAt(0) ?: return false
            val range = (c.height + t.paddingTop + t.paddingBottom).toFloat()
            val ext = t.height.toFloat()
            if (range <= ext + 1f) return false
            size = ext / range
            pos = t.scrollY / (range - ext)
        } else if (t is AbsListView) {
            val n = t.count
            val vis = t.childCount
            if (n <= 0 || vis <= 0) return false
            var sum = 0
            for (i in 0 until vis) sum += t.getChildAt(i).height
            val avg = sum.toFloat() / vis
            if (avg <= 0f) return false
            val range = avg * n
            val ext = t.height.toFloat()
            if (range <= ext + 1f) return false
            val offset = t.firstVisiblePosition * avg - t.getChildAt(0).top
            size = ext / range
            pos = offset / (range - ext)
        } else {
            return false
        }
        m[0] = size.coerceIn(0.02f, 1f)
        m[1] = pos.coerceIn(0f, 1f)
        return true
    }

    override fun dispatchDraw(canvas: Canvas) {
        super.dispatchDraw(canvas)
        if (shown <= 0.01f || !metrics()) return
        val trackH = height.toFloat()
        val th = max(minThumb.toFloat(), m[0] * trackH).coerceAtMost(trackH)
        val top = m[1] * (trackH - th)
        val rtl = layoutDirection == LAYOUT_DIRECTION_RTL
        val left = if (rtl) edge.toFloat() else (width - edge - thumbW).toFloat()
        rect.set(left, top, left + thumbW, top + th)
        val a = (0x61 * shown).toInt().coerceIn(0, 255)
        paint.color = (thumbColor and 0x00FFFFFF) or (a shl 24)
        canvas.drawRoundRect(rect, thumbW / 2f, thumbW / 2f, paint)
    }

    // ------------------------------------------------------------------ touch

    private fun inZone(x: Float): Boolean =
        if (layoutDirection == LAYOUT_DIRECTION_RTL) x <= zone else x >= width - zone

    override fun onInterceptTouchEvent(e: MotionEvent): Boolean {
        if (dragging) return true
        if (e.actionMasked == MotionEvent.ACTION_DOWN && shown >= 0.3f && inZone(e.x) && metrics()) {
            dragging = true
            parent?.requestDisallowInterceptTouchEvent(true)
            main.removeCallbacks(hideRun)
            jumpTo(e.y)
            return true
        }
        return super.onInterceptTouchEvent(e)
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (!dragging) return super.onTouchEvent(e)
        when (e.actionMasked) {
            MotionEvent.ACTION_MOVE -> jumpTo(e.y)
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                dragging = false
                parent?.requestDisallowInterceptTouchEvent(false)
                main.removeCallbacks(hideRun)
                main.postDelayed(hideRun, 700L)
            }
        }
        return true
    }

    private fun jumpTo(y: Float) {
        val t = target ?: return
        if (height <= 0) return
        val f = (y / height).coerceIn(0f, 1f)
        if (t is ScrollView) {
            val c = t.getChildAt(0) ?: return
            val range = c.height + t.paddingTop + t.paddingBottom
            val maxScroll = max(0, range - t.height)
            t.scrollTo(0, (f * maxScroll).toInt())
        } else if (t is AbsListView) {
            val n = t.count
            if (n <= 0) return
            val idx = (f * (n - 1)).toInt()
            if (t is ListView) t.setSelectionFromTop(idx, 0) else t.setSelection(idx)
        }
    }
}
