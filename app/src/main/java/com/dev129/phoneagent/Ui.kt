package com.dev129.phoneagent

import android.content.Context
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.Switch
import android.widget.TextView

/**
 * A tiny Material 3 style kit built in code (the app has no AndroidX).
 * Colors follow the phone's light or dark mode; sizes are in dp so they scale on every screen.
 */
class Ui(val ctx: Context) {

    val dark = (ctx.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
    private val density = ctx.resources.displayMetrics.density
    fun dp(v: Int) = (v * density + 0.5f).toInt()
    fun dpf(v: Int) = v * density

    // Palette (Material 3 tones around an indigo seed)
    val bg = c(if (dark) "#111318" else "#F8F9FC")
    val surface = c(if (dark) "#1B1E25" else "#FFFFFF")
    val surfaceHigh = c(if (dark) "#252933" else "#EEF0F6")
    val outline = c(if (dark) "#3A3F4B" else "#DADDE6")
    val text = c(if (dark) "#E3E5EC" else "#1A1C22")
    val textMuted = c(if (dark) "#A3A8B5" else "#5D6170")
    val primary = c(if (dark) "#B8C3FF" else "#3F51D6")
    val onPrimary = c(if (dark) "#14206B" else "#FFFFFF")
    val primaryContainer = c(if (dark) "#2C3790" else "#DFE2FF")
    val onPrimaryContainer = c(if (dark) "#DFE2FF" else "#0F1A66")
    val success = c(if (dark) "#7EDB9A" else "#1E7A3D")
    val successContainer = c(if (dark) "#173A24" else "#DDF5E3")
    val warn = c(if (dark) "#FFC870" else "#8A5300")
    val warnContainer = c(if (dark) "#3D2C0B" else "#FFEFD2")
    val error = c(if (dark) "#FFB4AB" else "#BA1A1A")
    val errorContainer = c(if (dark) "#4A1513" else "#FFE4E0")

    private fun c(hex: String) = Color.parseColor(hex)

    // ------------------------------------------------------------------ shapes

    fun rounded(color: Int, radiusDp: Int, strokeColor: Int? = null): GradientDrawable =
        GradientDrawable().apply {
            setColor(color); cornerRadius = dpf(radiusDp)
            if (strokeColor != null) setStroke(dp(1), strokeColor)
        }

    fun ripple(content: Drawable?, radiusDp: Int, rippleColor: Int = withAlpha(text, 0.12f)): Drawable =
        RippleDrawable(ColorStateList.valueOf(rippleColor), content, rounded(Color.WHITE, radiusDp))

    fun withAlpha(color: Int, a: Float) = Color.argb((a * 255).toInt(), Color.red(color), Color.green(color), Color.blue(color))

    // ------------------------------------------------------------------ text

    fun text(s: CharSequence = "", size: Float = 15f, color: Int = text, bold: Boolean = false): TextView =
        TextView(ctx).apply {
            this.text = s; textSize = size; setTextColor(color)
            if (bold) typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setLineSpacing(0f, 1.15f)
        }

    fun title(s: String) = text(s, 22f, text, bold = true)
    fun sectionLabel(s: String) = text(s, 13f, primary, bold = true).apply {
        setPadding(dp(4), dp(20), dp(4), dp(8)); letterSpacing = 0.02f
    }
    fun muted(s: CharSequence, size: Float = 13f) = text(s, size, textMuted)

    // ------------------------------------------------------------------ buttons

    enum class Style { FILLED, TONAL, OUTLINED, TEXT, DANGER }

    fun button(label: String, style: Style = Style.FILLED, onClick: () -> Unit): TextView {
        val (bgc, fg, stroke) = when (style) {
            Style.FILLED -> Triple(primary, onPrimary, null)
            Style.TONAL -> Triple(primaryContainer, onPrimaryContainer, null)
            Style.OUTLINED -> Triple(Color.TRANSPARENT, primary, outline)
            Style.TEXT -> Triple(Color.TRANSPARENT, primary, null)
            Style.DANGER -> Triple(Color.TRANSPARENT, error, null)
        }
        return text(label, 14f, fg, bold = true).apply {
            gravity = Gravity.CENTER
            minHeight = dp(40)
            setPadding(dp(if (style == Style.TEXT || style == Style.DANGER) 12 else 20), dp(8), dp(if (style == Style.TEXT || style == Style.DANGER) 12 else 20), dp(8))
            background = ripple(rounded(bgc, 20, stroke), 20)
            isClickable = true; isFocusable = true
            setOnClickListener { onClick() }
        }
    }

    fun iconButton(icon: Int, desc: String, tint: Int = text, bgColor: Int = Color.TRANSPARENT, sizeDp: Int = 44, onClick: () -> Unit): ImageView =
        ImageView(ctx).apply {
            setImageResource(icon); setColorFilter(tint)
            contentDescription = desc
            scaleType = ImageView.ScaleType.CENTER
            background = ripple(rounded(bgColor, sizeDp / 2), sizeDp / 2)
            isClickable = true; isFocusable = true
            setOnClickListener { onClick() }
            layoutParams = LinearLayout.LayoutParams(dp(sizeDp), dp(sizeDp))
        }

    fun chip(label: String, onClick: () -> Unit): TextView = text(label, 14f, text).apply {
        setPadding(dp(14), dp(9), dp(14), dp(9))
        background = ripple(rounded(surface, 12, outline), 12)
        isClickable = true; isFocusable = true
        maxLines = 2; ellipsize = TextUtils.TruncateAt.END
        setOnClickListener { onClick() }
    }

    // ------------------------------------------------------------------ containers

    fun column(padH: Int = 0, padV: Int = 0) = LinearLayout(ctx).apply {
        orientation = LinearLayout.VERTICAL; setPadding(dp(padH), dp(padV), dp(padH), dp(padV))
    }

    fun row(gravity: Int = Gravity.CENTER_VERTICAL) = LinearLayout(ctx).apply {
        orientation = LinearLayout.HORIZONTAL; this.gravity = gravity
    }

    fun card(color: Int = surface, radius: Int = 20, pad: Int = 16, stroke: Int? = null) = column(pad, pad).apply {
        background = rounded(color, radius, stroke)
    }

    fun dot(color: Int, sizeDp: Int = 8) = View(ctx).apply {
        background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(color) }
        layoutParams = LinearLayout.LayoutParams(dp(sizeDp), dp(sizeDp))
    }

    fun progress(): ProgressBar = ProgressBar(ctx, null, android.R.attr.progressBarStyleHorizontal).apply {
        max = 1000
        progressTintList = ColorStateList.valueOf(primary)
        progressBackgroundTintList = ColorStateList.valueOf(surfaceHigh)
        layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, dp(6))
    }

    fun switchRow(label: String, sub: String?, checked: Boolean, onChange: (Boolean) -> Unit): LinearLayout {
        val r = row()
        val texts = column()
        texts.addView(text(label, 15f))
        if (sub != null) texts.addView(muted(sub))
        r.addView(texts, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        val sw = Switch(ctx).apply {
            isChecked = checked
            thumbTintList = ColorStateList(arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()), intArrayOf(primary, textMuted))
            trackTintList = ColorStateList(arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()), intArrayOf(withAlpha(primary, 0.5f), outline))
            setOnCheckedChangeListener { _, on -> onChange(on) }
        }
        r.addView(sw)
        r.setPadding(0, dp(8), 0, dp(8))
        r.setOnClickListener { sw.toggle() }
        return r
    }

    fun field(hintText: String, value: String = ""): android.widget.EditText = android.widget.EditText(ctx).apply {
        hint = hintText; setText(value); textSize = 15f
        setTextColor(this@Ui.text); setHintTextColor(textMuted)
        background = rounded(surfaceHigh, 12)
        setPadding(dp(14), dp(12), dp(14), dp(12))
    }

    fun divider() = View(ctx).apply {
        background = ColorDrawable(outline)
        layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, dp(1)).apply { topMargin = dp(8); bottomMargin = dp(8) }
    }

    fun lp(w: Int = MATCH_PARENT, h: Int = WRAP_CONTENT, top: Int = 0, bottom: Int = 0, start: Int = 0, end: Int = 0, weight: Float = 0f) =
        LinearLayout.LayoutParams(w, h, weight).apply { topMargin = dp(top); bottomMargin = dp(bottom); marginStart = dp(start); marginEnd = dp(end) }
}

/**
 * Centers its one child and caps its width, so the app reads well on a phone, a foldable,
 * a tablet or in landscape (the S20 FE gets the full width; big screens get a centered column).
 */
class MaxWidthFrame(ctx: Context, private val maxWidthPx: Int) : FrameLayout(ctx) {
    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        val h = MeasureSpec.getSize(heightMeasureSpec)
        val cw = MeasureSpec.makeMeasureSpec(minOf(w, maxWidthPx), MeasureSpec.EXACTLY)
        val ch = MeasureSpec.makeMeasureSpec(h, MeasureSpec.EXACTLY)
        for (i in 0 until childCount) getChildAt(i).measure(cw, ch)
        setMeasuredDimension(w, h)
    }

    companion object {
        fun wrap(ctx: Context, ui: Ui, child: View, maxDp: Int = 720): MaxWidthFrame =
            MaxWidthFrame(ctx, ui.dp(maxDp)).apply {
                addView(child, LayoutParams(MATCH_PARENT, MATCH_PARENT, Gravity.CENTER_HORIZONTAL))
            }
    }
}

/** Removes a view from its parent if it has one. */
fun View.detach() { (parent as? ViewGroup)?.removeView(this) }
