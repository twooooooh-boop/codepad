package com.forai.codepad

import android.app.Activity
import android.content.Context
import android.graphics.Typeface
import android.os.Handler
import android.os.Looper
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * The one in-app message bar. A rounded card at the bottom with an icon, a short line and an optional action
 * (Undo, Retry...). One at a time, swipe left or right to dismiss. When no screen is open (background work)
 * it falls back to the Android system Toast.
 */
object UndoToast {

    enum class Kind { SUCCESS, ERROR, INFO }

    private const val TAG = "codepad.toast.host"
    private val main = Handler(Looper.getMainLooper())
    private var host: ToastHost? = null

    // Word lists used when the caller gives no kind. Check ERROR first, then SUCCESS. Extend for other languages.
    private val ERROR_WORDS = listOf("fail", "could not", "couldn't", "can't", "cannot", "unable", "error", "invalid", "wrong")
    private val SUCCESS_WORDS = listOf(
        "saved", "restored", "copied", "exported", "moved", "imported", "installed", "reloaded", "renamed", "created", "deleted"
    )

    fun guessKind(message: String): Kind {
        val s = message.lowercase()
        if (ERROR_WORDS.any { s.contains(it) }) return Kind.ERROR
        if (SUCCESS_WORDS.any { s.contains(it) }) return Kind.SUCCESS
        return Kind.INFO
    }

    /** Called from onResume of every screen that shows messages. */
    fun attach(a: Activity, t: EditorTheme, bottomDp: Int) {
        val content = a.findViewById<ViewGroup>(android.R.id.content) ?: return
        val existing: ToastHost? = content.findViewWithTag(TAG)
        val h = existing ?: ToastHost(a).also {
            it.tag = TAG
            content.addView(it, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM))
        }
        h.theme = t
        h.bottomDp = bottomDp
        host = h
    }

    /** Called from onPause. */
    fun detach(a: Activity) {
        val h = host ?: return
        if (h.context === a) {
            h.clearNow()
            host = null
        }
    }

    /** A plain message. The kind is guessed from the wording when it is not given. */
    fun toast(ctx: Context, message: String, kind: Kind? = null) {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            main.post { toast(ctx, message, kind) }
            return
        }
        val h = host
        if (h != null) {
            h.show(message, kind ?: guessKind(message), null, null)
        } else {
            Toast.makeText(ctx.applicationContext, message, Toast.LENGTH_SHORT).show()
        }
    }

    /** A message with an Undo button. [onUndo] runs when the person taps it. */
    fun show(message: String, onUndo: (() -> Unit)? = null, kind: Kind? = null) {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            main.post { show(message, onUndo, kind) }
            return
        }
        host?.show(message, kind ?: guessKind(message), if (onUndo != null) "Undo" else null, onUndo)
    }

    /** A message with a custom action button (Retry, View...). */
    fun showAction(message: String, actionLabel: String, kind: Kind?, onAction: () -> Unit) {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            main.post { showAction(message, actionLabel, kind, onAction) }
            return
        }
        host?.show(message, kind ?: guessKind(message), actionLabel, onAction)
    }

    fun dismiss() {
        host?.dismissCurrent()
    }

    // ------------------------------------------------------------------ host

    private class ToastHost(activity: Activity) : FrameLayout(activity) {
        var theme: EditorTheme = Themes.all[0]
        var bottomDp = 16
        private var card: ToastCard? = null
        private val ui = Handler(Looper.getMainLooper())
        private var dismissRun: Runnable? = null

        init {
            isClickable = false
            isFocusable = false
        }

        fun show(message: String, kind: Kind, actionLabel: String?, onAction: (() -> Unit)?) {
            clearNow()
            val c = ToastCard(context, theme, message, kind, actionLabel)
            c.onSwiped = { if (card === c) clearNow() }
            c.onDragState = { dragging ->
                cancelTimer()
                if (!dragging) startTimer(c, actionLabel != null)
            }
            c.onActionClick = {
                val act = onAction
                clearNow()
                act?.invoke()
            }

            val lp = LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL)
            val ins = ViewCompat.getRootWindowInsets(this)
            val nav = ins?.getInsets(WindowInsetsCompat.Type.systemBars())?.bottom ?: 0
            val ime = ins?.getInsets(WindowInsetsCompat.Type.ime())?.bottom ?: 0
            lp.leftMargin = Ui.dp(context, 16)
            lp.rightMargin = Ui.dp(context, 16)
            lp.bottomMargin = max(nav, ime) + Ui.dp(context, bottomDp)
            addView(c, lp)
            card = c

            c.alpha = 0f
            c.translationY = Ui.dp(context, 24).toFloat()
            c.animate().alpha(1f).translationY(0f).setDuration(Motion.SMALL).setInterpolator(Motion.EASING).start()
            startTimer(c, actionLabel != null)
        }

        private fun startTimer(c: ToastCard, hasAction: Boolean) {
            val r = Runnable { if (card === c) dismissCurrent() }
            dismissRun = r
            ui.postDelayed(r, if (hasAction) 6000L else 4000L)
        }

        private fun cancelTimer() {
            dismissRun?.let { ui.removeCallbacks(it) }
            dismissRun = null
        }

        /** Fades the bar out. */
        fun dismissCurrent() {
            val c = card ?: return
            cancelTimer()
            card = null
            c.animate().cancel()
            c.animate().alpha(0f).setDuration(Motion.SMALL).withEndAction { removeView(c) }.start()
        }

        /** Removes the bar at once (a new message replaces it, or the screen is going away). */
        fun clearNow() {
            cancelTimer()
            card?.animate()?.cancel()
            removeAllViews()
            card = null
        }
    }

    // ------------------------------------------------------------------ card

    private class ToastCard(
        ctx: Context,
        t: EditorTheme,
        msgText: String,
        kind: Kind,
        actionLabel: String?
    ) : LinearLayout(ctx) {

        var onSwiped: () -> Unit = {}
        var onDragState: (Boolean) -> Unit = {}
        var onActionClick: () -> Unit = {}

        private val message: TextView
        private val action: TextView?
        private val maxW = Ui.dp(ctx, 420)
        private val iconSpace = Ui.dp(ctx, 30)
        private val slop = ViewConfiguration.get(ctx).scaledTouchSlop
        private var downX = 0f
        private var downY = 0f
        private var dragging = false

        init {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = Ui.dp(ctx, 48)
            val inverse = if (t.isLight) 0xFF313033.toInt() else 0xFFE6E1E5.toInt()
            val onInverse = if (t.isLight) 0xFFF4EFF4.toInt() else 0xFF313033.toInt()
            val inversePrimary = if (t.isLight) 0xFFD0BCFF.toInt() else 0xFF6750A4.toInt()
            background = Ui.rounded(ctx, Ui.alpha(inverse, 0xE0), 16)
            elevation = Ui.dp(ctx, 4).toFloat()
            val hasAction = actionLabel != null
            setPadding(Ui.dp(ctx, 14), Ui.dp(ctx, 6), Ui.dp(ctx, if (hasAction) 6 else 16), Ui.dp(ctx, 6))
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE

            val icon = ImageView(ctx)
            val iconColor: Int
            when (kind) {
                Kind.SUCCESS -> {
                    icon.setImageResource(R.drawable.ic_toast_check)
                    iconColor = 0xFF2E9E5B.toInt()
                }
                Kind.ERROR -> {
                    icon.setImageResource(R.drawable.ic_toast_warning)
                    iconColor = 0xFFE5534B.toInt()
                }
                Kind.INFO -> {
                    icon.setImageResource(R.drawable.ic_toast_info)
                    iconColor = inversePrimary
                }
            }
            icon.setColorFilter(iconColor)
            icon.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            val ilp = LayoutParams(Ui.dp(ctx, 20), Ui.dp(ctx, 20))
            ilp.rightMargin = Ui.dp(ctx, 10)
            addView(icon, ilp)

            val tv = TextView(ctx)
            tv.text = msgText
            tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            tv.setTextColor(onInverse)
            tv.maxLines = 3
            tv.ellipsize = android.text.TextUtils.TruncateAt.END
            this.message = tv
            addView(tv, LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))

            if (actionLabel != null) {
                val b = TextView(ctx)
                b.text = actionLabel
                b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                b.typeface = Typeface.DEFAULT_BOLD
                b.setTextColor(inversePrimary)
                b.gravity = Gravity.CENTER
                b.minHeight = Ui.dp(ctx, 48)
                b.minWidth = Ui.dp(ctx, 64)
                b.setPadding(Ui.dp(ctx, 12), 0, Ui.dp(ctx, 12), 0)
                b.foreground = Ui.ripple(ctx)
                b.setOnClickListener { onActionClick() }
                action = b
                val blp = LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                blp.leftMargin = Ui.dp(ctx, 8)
                addView(b, blp)
            } else {
                action = null
            }
        }

        override fun onMeasure(widthSpec: Int, heightSpec: Int) {
            val avail = min(MeasureSpec.getSize(widthSpec), maxW)
            var fixed = paddingLeft + paddingRight + iconSpace
            val a = action
            if (a != null) {
                a.measure(MeasureSpec.UNSPECIFIED, MeasureSpec.UNSPECIFIED)
                fixed += a.measuredWidth + Ui.dp(context, 8)
            }
            message.maxWidth = max(Ui.dp(context, 80), avail - fixed)
            super.onMeasure(MeasureSpec.makeMeasureSpec(avail, MeasureSpec.AT_MOST), heightSpec)
        }

        // Swipe left or right to dismiss.
        override fun onInterceptTouchEvent(e: MotionEvent): Boolean {
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = e.rawX
                    downY = e.rawY
                    dragging = false
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = e.rawX - downX
                    if (!dragging && abs(dx) > slop && abs(dx) > abs(e.rawY - downY)) {
                        beginDrag()
                        return true
                    }
                }
            }
            return false
        }

        private fun beginDrag() {
            dragging = true
            onDragState(true)
            parent?.requestDisallowInterceptTouchEvent(true)
        }

        override fun onTouchEvent(e: MotionEvent): Boolean {
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = e.rawX
                    downY = e.rawY
                    dragging = false
                    return true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = e.rawX - downX
                    if (!dragging && abs(dx) > slop && abs(dx) > abs(e.rawY - downY)) beginDrag()
                    if (dragging) {
                        translationX = dx
                        alpha = (1f - abs(dx) / max(1, width)).coerceIn(0f, 1f)
                    }
                    return true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    if (dragging) {
                        dragging = false
                        finishDrag(translationX)
                        onDragState(false)
                    }
                    return true
                }
            }
            return super.onTouchEvent(e)
        }

        private fun finishDrag(dx: Float) {
            if (abs(dx) > width / 3f) {
                val to = if (dx > 0) width.toFloat() else -width.toFloat()
                animate().translationX(to).alpha(0f).setDuration(140L).withEndAction { onSwiped() }.start()
            } else {
                animate().translationX(0f).alpha(1f).setDuration(160L).start()
            }
        }
    }
}
