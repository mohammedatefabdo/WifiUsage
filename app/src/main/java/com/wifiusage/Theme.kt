package com.wifiusage

import android.content.Context
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView

class Palette(val isDark: Boolean) {
    val bg = if (isDark) Color.parseColor("#0B1220") else Color.parseColor("#F4F7FB")
    val card = if (isDark) Color.parseColor("#131D31") else Color.parseColor("#FFFFFF")
    val cardAlt = if (isDark) Color.parseColor("#1A2640") else Color.parseColor("#EDF3FA")
    val navBg = if (isDark) Color.parseColor("#111A2C") else Color.parseColor("#FFFFFF")
    val border = if (isDark) Color.parseColor("#22304C") else Color.parseColor("#E3EAF3")
    val textPrimary = if (isDark) Color.parseColor("#F1F5F9") else Color.parseColor("#0F172A")
    val textSecondary = if (isDark) Color.parseColor("#94A3B8") else Color.parseColor("#64748B")
    val textMuted = if (isDark) Color.parseColor("#64748B") else Color.parseColor("#94A3B8")

    val primary = if (isDark) Color.parseColor("#38BDF8") else Color.parseColor("#1767C0")
    val primaryDeep = Color.parseColor("#1767C0")
    val cyan = if (isDark) Color.parseColor("#22D3EE") else Color.parseColor("#03A9C1")
    val accentSoft = if (isDark) Color.parseColor("#15304A") else Color.parseColor("#E3F2FD")
    val success = if (isDark) Color.parseColor("#34D399") else Color.parseColor("#10B981")
    val successSoft = if (isDark) Color.parseColor("#0D332B") else Color.parseColor("#E6F9F2")
    val warning = if (isDark) Color.parseColor("#FBBF24") else Color.parseColor("#F59E0B")
    val warningSoft = if (isDark) Color.parseColor("#3A2A0E") else Color.parseColor("#FEF3C7")
    val danger = if (isDark) Color.parseColor("#F87171") else Color.parseColor("#EF4444")
    val dangerSoft = if (isDark) Color.parseColor("#3B161C") else Color.parseColor("#FEE2E2")
    val ripple = if (isDark) Color.parseColor("#26FFFFFF") else Color.parseColor("#18000000")
    val track = if (isDark) Color.parseColor("#223352") else Color.parseColor("#E2ECF7")
    val navPill = if (isDark) Color.parseColor("#1A3554") else Color.parseColor("#E0F2FE")
}

object Ui {
    fun resolvePalette(ctx: Context): Palette {
        return when (Store.themeMode(ctx)) {
            "dark" -> Palette(true)
            "light" -> Palette(false)
            else -> {
                val night = (ctx.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
                    Configuration.UI_MODE_NIGHT_YES
                Palette(night)
            }
        }
    }

    fun dp(ctx: Context, v: Int): Int =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), ctx.resources.displayMetrics).toInt()

    fun dpf(ctx: Context, v: Float): Float =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, ctx.resources.displayMetrics)

    fun cardBg(ctx: Context, color: Int, radiusDp: Float = 20f, strokeColor: Int = 0, strokeDp: Float = 1f): GradientDrawable {
        return GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dpf(ctx, radiusDp)
            setColor(color)
            if (strokeColor != 0) setStroke(dp(ctx, strokeDp.toInt().coerceAtLeast(1)), strokeColor)
        }
    }

    fun heroGradient(ctx: Context, radiusDp: Float = 24f): GradientDrawable {
        return GradientDrawable(
            GradientDrawable.Orientation.TL_BR,
            intArrayOf(
                Color.parseColor("#134FA3"),
                Color.parseColor("#0F7AB8"),
                Color.parseColor("#03A9C1")
            )
        ).apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dpf(ctx, radiusDp)
        }
    }

    fun pillBg(ctx: Context, color: Int, strokeColor: Int = 0): GradientDrawable {
        return GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dpf(ctx, 999f)
            setColor(color)
            if (strokeColor != 0) setStroke(dp(ctx, 1), strokeColor)
        }
    }

    fun ripple(ctx: Context, content: GradientDrawable, rippleColor: Int): RippleDrawable {
        return RippleDrawable(ColorStateList.valueOf(rippleColor), content, null)
    }

    fun label(
        ctx: Context,
        text: CharSequence,
        sizeSp: Float,
        color: Int,
        bold: Boolean = false,
        maxLines: Int = Int.MAX_VALUE
    ): TextView {
        return TextView(ctx).apply {
            this.text = text
            setTextSize(TypedValue.COMPLEX_UNIT_SP, sizeSp)
            setTextColor(color)
            typeface = if (bold) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
            if (maxLines < Int.MAX_VALUE) {
                this.maxLines = maxLines
                ellipsize = android.text.TextUtils.TruncateAt.END
            }
        }
    }

    fun button(
        ctx: Context,
        text: String,
        bgColor: Int,
        textColor: Int,
        p: Palette,
        radiusDp: Float = 14f,
        strokeColor: Int = 0,
        padV: Int = 12,
        padH: Int = 18,
        sizeSp: Float = 14f,
        onClick: () -> Unit
    ): TextView {
        return TextView(ctx).apply {
            this.text = text
            setTextSize(TypedValue.COMPLEX_UNIT_SP, sizeSp)
            setTextColor(textColor)
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            setPadding(dp(ctx, padH), dp(ctx, padV), dp(ctx, padH), dp(ctx, padV))
            background = ripple(ctx, cardBg(ctx, bgColor, radiusDp, strokeColor), p.ripple)
            isClickable = true
            isFocusable = true
            setOnClickListener { onClick() }
        }
    }

    fun gradientButton(
        ctx: Context,
        text: String,
        p: Palette,
        radiusDp: Float = 16f,
        padV: Int = 13,
        onClick: () -> Unit
    ): TextView {
        return TextView(ctx).apply {
            this.text = text
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            setTextColor(Color.WHITE)
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            setPadding(dp(ctx, 20), dp(ctx, padV), dp(ctx, 20), dp(ctx, padV))
            background = ripple(ctx, heroGradient(ctx, radiusDp), Color.parseColor("#33FFFFFF"))
            isClickable = true
            isFocusable = true
            setOnClickListener { onClick() }
        }
    }

    fun vSpace(ctx: Context, heightDp: Int): View =
        View(ctx).apply {
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(ctx, heightDp))
        }

    fun hSpace(ctx: Context, widthDp: Int): View =
        View(ctx).apply {
            layoutParams = LinearLayout.LayoutParams(dp(ctx, widthDp), 1)
        }

    fun lpMatchWrap(topDp: Int = 0, bottomDp: Int = 0, startDp: Int = 0, endDp: Int = 0, ctx: Context? = null): LinearLayout.LayoutParams {
        return LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply {
            if (ctx != null) {
                topMargin = dp(ctx, topDp)
                bottomMargin = dp(ctx, bottomDp)
                marginStart = dp(ctx, startDp)
                marginEnd = dp(ctx, endDp)
            }
        }
    }
}
