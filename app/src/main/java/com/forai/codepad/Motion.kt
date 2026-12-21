package com.forai.codepad

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.view.animation.Interpolator
import android.view.animation.PathInterpolator
import android.view.inputmethod.InputMethodManager

/**
 * The one set of animation timings (milliseconds). Page animations in res/anim use the same numbers:
 * ENTER 280 + FADE_IN 220 after 60, EXIT 200 + FADE_OUT 160. Do not invent other durations.
 */
object Motion {
    const val ENTER = 280L
    const val FADE_IN = 220L
    const val FADE_IN_DELAY = 60L
    const val EXIT = 200L
    const val FADE_OUT = 160L

    /** Small elements: toast, menus, badges. */
    const val SMALL = 200L

    /** Same curve as FastOutSlowInEasing. */
    val EASING: Interpolator = PathInterpolator(0.4f, 0f, 0.2f, 1f)
}

/** Lets one navigation tap through, then ignores more for a moment. Never used for the system Back gesture. */
object NavGuard {
    private const val GAP = 350L
    private var last = 0L

    fun allow(): Boolean {
        val now = SystemClock.uptimeMillis()
        if (now - last < GAP) return false
        last = now
        return true
    }
}

/** Opening and closing full-screen pages (Settings, Plugins, Backup, Preview). */
object Nav {

    /** Opens a page once, even if the button is tapped twice. */
    fun open(ctx: Context, cls: Class<*>): Boolean {
        if (!NavGuard.allow()) return false
        ctx.startActivity(Intent(ctx, cls))
        return true
    }

    /** Call in onCreate of a page: it rises over the old page and sinks away when closed. */
    @Suppress("DEPRECATION")
    fun attachPage(a: Activity, saved: Bundle?) {
        if (Build.VERSION.SDK_INT >= 34) {
            a.overrideActivityTransition(Activity.OVERRIDE_TRANSITION_OPEN, R.anim.page_in, R.anim.page_stay)
            a.overrideActivityTransition(Activity.OVERRIDE_TRANSITION_CLOSE, R.anim.page_stay_back, R.anim.page_out)
        } else if (saved == null) {
            a.overridePendingTransition(R.anim.page_in, R.anim.page_stay)
        }
    }

    /** Call just before finish(): the keyboard must never hang over the next screen. */
    fun pageClosing(a: Activity) {
        hideKeyboard(a)
    }

    /** Call just after finish() (older Android versions play the closing animation from here). */
    @Suppress("DEPRECATION")
    fun pageClosed(a: Activity) {
        if (Build.VERSION.SDK_INT < 34) a.overridePendingTransition(R.anim.page_stay_back, R.anim.page_out)
    }

    fun hideKeyboard(a: Activity) {
        val f = a.currentFocus ?: return
        val imm = a.getSystemService(InputMethodManager::class.java)
        imm?.hideSoftInputFromWindow(f.windowToken, 0)
        f.clearFocus()
    }
}
