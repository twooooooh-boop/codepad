package com.forai.codepad

import android.content.Context
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.content.res.Resources
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.google.android.material.button.MaterialButton
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.app.AppCompatDelegate
import androidx.appcompat.widget.SwitchCompat
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import kotlin.math.max

/** Shared building blocks so every screen looks like part of the same app and follows the editor theme. */
object Ui {

    fun systemNight(): Boolean =
        (Resources.getSystem().configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES

    fun resolveTheme(ctx: Context): EditorTheme {
        val saved = Themes.byName(AppSettings(ctx).theme)
        return saved ?: if (systemNight()) Themes.all[0] else Themes.all[4]
    }

    /** Makes system dialogs and widgets light or dark to match the editor theme. */
    fun syncNightMode(t: EditorTheme) {
        val want = if (t.isLight) AppCompatDelegate.MODE_NIGHT_NO else AppCompatDelegate.MODE_NIGHT_YES
        if (AppCompatDelegate.getDefaultNightMode() != want) AppCompatDelegate.setDefaultNightMode(want)
    }

    fun dp(ctx: Context, v: Int): Int = (v * ctx.resources.displayMetrics.density).toInt()

    fun alpha(color: Int, a: Int): Int = (color and 0x00FFFFFF) or (a shl 24)

    fun rounded(ctx: Context, fill: Int, radiusDp: Int, stroke: Int = 0, strokeDp: Int = 0): GradientDrawable {
        val g = GradientDrawable()
        g.setColor(fill)
        g.cornerRadius = dp(ctx, radiusDp).toFloat()
        if (strokeDp > 0) g.setStroke(dp(ctx, strokeDp), stroke)
        return g
    }

    fun ripple(ctx: Context): Drawable? {
        val tv = TypedValue()
        ctx.theme.resolveAttribute(android.R.attr.selectableItemBackground, tv, true)
        return if (tv.resourceId != 0) ContextCompat.getDrawable(ctx, tv.resourceId) else null
    }

    fun styleSwitch(sw: SwitchCompat, t: EditorTheme) {
        val states = arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf())
        sw.thumbTintList = ColorStateList(states, intArrayOf(t.accent, alpha(t.barFg, 0xCC)))
        sw.trackTintList = ColorStateList(states, intArrayOf(alpha(t.accent, 0x66), alpha(t.barFg, 0x40)))
    }

    /** Black or white, whichever is easier to read on [bg]. */
    fun onColor(bg: Int): Int {
        val lum = (0.299 * android.graphics.Color.red(bg) + 0.587 * android.graphics.Color.green(bg) +
                0.114 * android.graphics.Color.blue(bg)) / 255.0
        return if (lum > 0.6) 0xFF000000.toInt() else 0xFFFFFFFF.toInt()
    }

    /** Filled main-action button in the editor theme's accent colour (or [fill] when given). */
    fun primaryButton(ctx: Context, t: EditorTheme, text: String, fill: Int = t.accent): MaterialButton {
        val b = MaterialButton(ctx)
        b.text = text
        b.isAllCaps = false
        b.cornerRadius = dp(ctx, 12)
        b.minimumHeight = dp(ctx, 48)
        val states = arrayOf(intArrayOf(-android.R.attr.state_enabled), intArrayOf())
        b.backgroundTintList = ColorStateList(states, intArrayOf(alpha(t.fg, 0x1F), fill))
        b.setTextColor(ColorStateList(states, intArrayOf(alpha(t.fg, 0x61), onColor(fill))))
        return b
    }

    /** Outlined secondary button. */
    fun outlinedButton(ctx: Context, t: EditorTheme, text: String, color: Int = t.accent): MaterialButton {
        val b = MaterialButton(ctx, null, com.google.android.material.R.attr.materialButtonOutlinedStyle)
        b.text = text
        b.isAllCaps = false
        b.cornerRadius = dp(ctx, 12)
        b.minimumHeight = dp(ctx, 48)
        val states = arrayOf(intArrayOf(-android.R.attr.state_enabled), intArrayOf())
        b.setTextColor(ColorStateList(states, intArrayOf(alpha(t.fg, 0x61), color)))
        b.strokeColor = ColorStateList(states, intArrayOf(alpha(t.fg, 0x1F), color))
        return b
    }

    class Screen(val root: LinearLayout, val content: LinearLayout)

    /** A full-screen page: top bar with a back arrow, then a scrolling content column. */
    fun screen(a: AppCompatActivity, t: EditorTheme, title: String): Screen {
        val root = LinearLayout(a)
        root.orientation = LinearLayout.VERTICAL
        root.setBackgroundColor(t.bg)

        val bar = LinearLayout(a)
        bar.orientation = LinearLayout.HORIZONTAL
        bar.gravity = Gravity.CENTER_VERTICAL
        bar.setBackgroundColor(t.bar)

        val back = ImageView(a)
        back.setImageResource(R.drawable.ic_back)
        back.setColorFilter(t.barFg)
        back.setPadding(dp(a, 16), dp(a, 16), dp(a, 16), dp(a, 16))
        back.contentDescription = "Back"
        back.setOnClickListener { if (NavGuard.allow()) a.finish() }
        bar.addView(back, LinearLayout.LayoutParams(dp(a, 56), dp(a, 56)))

        val tv = TextView(a)
        tv.text = title
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f)
        tv.typeface = Typeface.DEFAULT_BOLD
        tv.setTextColor(t.barFg)
        bar.addView(tv, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        root.addView(bar, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(a, 56)))

        val line = View(a)
        line.setBackgroundColor(alpha(t.barFg, 0x26))
        root.addView(line, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 1))

        val scroll = ScrollView(a)
        val content = LinearLayout(a)
        content.orientation = LinearLayout.VERTICAL
        content.setPadding(dp(a, 12), dp(a, 4), dp(a, 12), dp(a, 28))
        scroll.addView(content)
        val thumb = ThumbFrame(a)
        thumb.thumbColor = t.fg
        thumb.addView(scroll, android.widget.FrameLayout.LayoutParams(android.widget.FrameLayout.LayoutParams.MATCH_PARENT, android.widget.FrameLayout.LayoutParams.MATCH_PARENT))
        root.addView(thumb, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))

        ViewCompat.setOnApplyWindowInsetsListener(root) { v, insets ->
            val b = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            val ime = insets.getInsets(WindowInsetsCompat.Type.ime())
            v.setPadding(b.left, b.top, b.right, max(b.bottom, ime.bottom))
            WindowInsetsCompat.CONSUMED
        }
        val wic = WindowCompat.getInsetsController(a.window, root)
        wic.isAppearanceLightStatusBars = t.isLight
        wic.isAppearanceLightNavigationBars = t.isLight
        a.setContentView(root)
        return Screen(root, content)
    }

    /** Sections of rounded cards with divider lines between rows (used by Settings and Plugins). */
    class Cards(private val ctx: Context, private val t: EditorTheme, private val content: LinearLayout) {
        private var card: LinearLayout? = null

        private fun dp(v: Int): Int = Ui.dp(ctx, v)

        private fun newCard(): LinearLayout {
            val c = LinearLayout(ctx)
            c.orientation = LinearLayout.VERTICAL
            c.background = rounded(ctx, t.gutterBg, 14)
            content.addView(c, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
            card = c
            return c
        }

        fun header(text: String) {
            val h = TextView(ctx)
            h.text = text.uppercase()
            h.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            h.typeface = Typeface.DEFAULT_BOLD
            h.setTextColor(t.accent)
            h.setPadding(dp(8), dp(20), dp(8), dp(6))
            content.addView(h)
            newCard()
        }

        fun note(text: String) {
            val n = TextView(ctx)
            n.text = text
            n.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            n.setTextColor(alpha(t.fg, 0x99))
            n.setPadding(dp(8), dp(10), dp(8), dp(6))
            content.addView(n)
        }

        fun add(row: View) {
            val c = card ?: newCard()
            if (c.childCount > 0) {
                val d = View(ctx)
                d.setBackgroundColor(alpha(t.barFg, 0x22))
                val lp = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 1)
                lp.setMargins(dp(14), 0, dp(14), 0)
                c.addView(d, lp)
            }
            c.addView(row)
        }

        fun twoLine(title: String, sub: String?): LinearLayout {
            val col = LinearLayout(ctx)
            col.orientation = LinearLayout.VERTICAL
            val a = TextView(ctx)
            a.text = title
            a.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            a.setTextColor(t.fg)
            col.addView(a)
            if (!sub.isNullOrEmpty()) {
                val b = TextView(ctx)
                b.text = sub
                b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                b.setTextColor(alpha(t.fg, 0x99))
                col.addView(b)
            }
            return col
        }

        fun clickRow(title: String, sub: String?, onClick: () -> Unit): View {
            val col = twoLine(title, sub)
            col.setPadding(dp(16), dp(13), dp(16), dp(13))
            col.foreground = ripple(ctx)
            col.setOnClickListener { onClick() }
            add(col)
            return col
        }

        fun switchRow(title: String, sub: String?, checked: Boolean, onChange: (Boolean) -> Unit) {
            val row = LinearLayout(ctx)
            row.orientation = LinearLayout.HORIZONTAL
            row.gravity = Gravity.CENTER_VERTICAL
            row.setPadding(dp(16), dp(11), dp(12), dp(11))
            row.addView(twoLine(title, sub), LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            val sw = SwitchCompat(ctx)
            sw.isChecked = checked
            styleSwitch(sw, t)
            sw.setOnCheckedChangeListener { _, v -> onChange(v) }
            row.addView(sw)
            row.foreground = ripple(ctx)
            row.setOnClickListener { sw.toggle() }
            add(row)
        }
    }
}
