package com.toclient.android.ui

import android.app.AlertDialog
import android.animation.AnimatorSet
import android.animation.ObjectAnimator
import android.animation.StateListAnimator
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.RadioButton
import android.widget.Switch
import android.widget.TextView
import kotlin.math.roundToInt

enum class ToSurfaceLevel {
    BASE,
    SELECTED,
    FLOATING,
    MODAL,
    TRANSIENT,
}

object ToMetrics {
    const val PAGE_HORIZONTAL_DP = 20
    const val CARD_SPACING_DP = 10
    const val CARD_RADIUS_DP = 18
    const val BUTTON_RADIUS_DP = 16
    const val ICON_SIZE_DP = 22
    const val BUTTON_HEIGHT_DP = 48
    const val PRIMARY_BUTTON_HEIGHT_DP = 54
    const val NORMAL_STROKE_DP = 1f
    const val SELECTED_STROKE_DP = 1.5f
}

enum class ToAccentTheme(val storageKey: String) {
    DEFAULT("default"),
    OCEAN_BLUE("ocean_blue"),
    ELECTRIC_PURPLE("electric_purple"),
    EMERALD("emerald"),
    CYAN_AQUA("cyan_aqua"),
    AMBER("amber"),
    ROSE("rose"),
    CRIMSON("crimson"),
    GRAY("gray"),
    HELLO_KITTY("hello_kitty");

    fun palette(light: Boolean): ToPalette = ToPalette.forTheme(this, light)

    companion object {
        fun fromStorage(value: String?): ToAccentTheme =
            entries.firstOrNull { it.storageKey == value } ?: DEFAULT
    }
}

data class ToPalette(
    val isLight: Boolean,
    val background: Int,
    val elevated: Int,
    val glass: Int,
    val glassStrong: Int,
    val primary: Int,
    val secondary: Int,
    val text: Int,
    val textSecondary: Int,
    val muted: Int,
    val line: Int,
    val lineStrong: Int,
    val success: Int,
    val warning: Int,
    val error: Int,
    val selected: Int,
) {
    companion object {
        val Dark = ToPalette(
            isLight = false,
            background = Color.rgb(8, 13, 18),
            elevated = Color.rgb(13, 21, 28),
            glass = Color.rgb(20, 33, 42),
            glassStrong = Color.rgb(26, 43, 52),
            primary = Color.rgb(57, 214, 181),
            secondary = Color.rgb(30, 159, 137),
            text = Color.rgb(242, 247, 245),
            textSecondary = Color.rgb(145, 165, 163),
            muted = Color.rgb(95, 113, 111),
            line = Color.argb(38, 221, 247, 241),
            lineStrong = Color.argb(70, 221, 247, 241),
            success = Color.rgb(66, 214, 165),
            warning = Color.rgb(231, 184, 92),
            error = Color.rgb(255, 107, 114),
            selected = Color.rgb(18, 57, 55),
        )
        val Light = ToPalette(
            isLight = true,
            background = Color.rgb(225, 234, 232),
            elevated = Color.rgb(245, 249, 248),
            glass = Color.rgb(255, 255, 255),
            glassStrong = Color.WHITE,
            primary = Color.rgb(6, 118, 102),
            secondary = Color.rgb(18, 142, 124),
            text = Color.rgb(12, 28, 26),
            textSecondary = Color.rgb(48, 72, 68),
            muted = Color.rgb(80, 100, 98),
            line = Color.argb(46, 12, 28, 26),
            lineStrong = Color.argb(86, 12, 28, 26),
            success = Color.rgb(6, 118, 102),
            warning = Color.rgb(142, 98, 8),
            error = Color.rgb(184, 52, 62),
            selected = Color.rgb(207, 240, 232),
        )

        fun forTheme(theme: ToAccentTheme, light: Boolean): ToPalette {
            if (theme == ToAccentTheme.DEFAULT) return if (light) Light else Dark
            return (if (light) lightPalettes else darkPalettes).getValue(theme)
        }

        fun gaming(light: Boolean): ToPalette = if (light) {
            lightPalette(
                background = 0xFFE6E9EE,
                elevated = 0xFFF0F3F6,
                glass = 0xFFF8FAFC,
                glassStrong = 0xFFFCFEFF,
                primary = 0xFFCC2032,
                secondary = 0xFF38536B,
                text = 0xFF101318,
                textSecondary = 0xFF3B4452,
                muted = 0xFF555E6D,
                lineRgb = 0xFF101318,
                success = 0xFF0B7047,
                warning = 0xFF965800,
                error = 0xFFC01C2F,
                selected = 0xFFFCE3E6,
            )
        } else {
            darkPalette(
                background = 0xFF030406,
                elevated = 0xFF090A0E,
                glass = 0xFF0C0E13,
                glassStrong = 0xFF12151C,
                primary = 0xFFFF2E44,
                secondary = 0xFF9CB3CF,
                text = 0xFFF7F9FC,
                textSecondary = 0xFFA4AEBD,
                muted = 0xFF6B7688,
                lineRgb = 0xFFE2E8F0,
                success = 0xFF28D17C,
                warning = 0xFFFFB020,
                error = 0xFFFF2942,
                selected = 0xFF24080E,
            )
        }

        /*
         * Every non-default entry is a complete palette, not an accent patch.
         * This keeps all color-bearing UI on the same centralized token set while
         * allowing glass surfaces, chrome, text, states, and the Orb to share a
         * coherent color identity. The original Dark and Light palettes above are
         * deliberately untouched and remain the exact Default / Current theme.
         */
        private val darkPalettes = mapOf(
            ToAccentTheme.OCEAN_BLUE to darkPalette(
                background = 0xFF07111F, elevated = 0xFF0B192B,
                glass = 0xFF10253B, glassStrong = 0xFF17324D,
                primary = 0xFF63A8FF, secondary = 0xFF397DDB,
                text = 0xFFF0F6FF, textSecondary = 0xFF9DB3CD, muted = 0xFF6D8299,
                lineRgb = 0xFFD7E9FF, success = 0xFF55D6B0,
                warning = 0xFFF0BE67, error = 0xFFFF7D89, selected = 0xFF182D47,
            ),
            ToAccentTheme.ELECTRIC_PURPLE to darkPalette(
                background = 0xFF100A1B, elevated = 0xFF181026,
                glass = 0xFF251A38, glassStrong = 0xFF32234A,
                primary = 0xFFB58CFF, secondary = 0xFF8059D6,
                text = 0xFFF8F3FF, textSecondary = 0xFFB9A8D0, muted = 0xFF85749C,
                lineRgb = 0xFFE9DCFF, success = 0xFF69D6B2,
                warning = 0xFFF0BF70, error = 0xFFFF8095, selected = 0xFF302447,
            ),
            ToAccentTheme.EMERALD to darkPalette(
                background = 0xFF07150F, elevated = 0xFF0B2017,
                glass = 0xFF123023, glassStrong = 0xFF19412F,
                primary = 0xFF4FDB8B, secondary = 0xFF229A5C,
                text = 0xFFF0FBF5, textSecondary = 0xFF9BBEAA, muted = 0xFF6B8A77,
                lineRgb = 0xFFD6F4E2, success = 0xFF56DEA0,
                warning = 0xFFE7BC67, error = 0xFFFF7D84, selected = 0xFF153D2A,
            ),
            ToAccentTheme.CYAN_AQUA to darkPalette(
                background = 0xFF061417, elevated = 0xFF0A1E23,
                glass = 0xFF102E34, glassStrong = 0xFF174049,
                primary = 0xFF42D7E8, secondary = 0xFF169AAD,
                text = 0xFFEFFBFC, textSecondary = 0xFF98BBC0, muted = 0xFF68888D,
                lineRgb = 0xFFD2F4F7, success = 0xFF51D5A7,
                warning = 0xFFE8BD68, error = 0xFFFF7C89, selected = 0xFF143A40,
            ),
            ToAccentTheme.AMBER to darkPalette(
                background = 0xFF171107, elevated = 0xFF231A0B,
                glass = 0xFF342713, glassStrong = 0xFF48351A,
                primary = 0xFFF2C45D, secondary = 0xFFC48A22,
                text = 0xFFFFF8E9, textSecondary = 0xFFC9B58B, muted = 0xFF948260,
                lineRgb = 0xFFFFECC4, success = 0xFF70CF93,
                warning = 0xFFFFCE68, error = 0xFFFF7E72, selected = 0xFF44351B,
            ),
            ToAccentTheme.ROSE to darkPalette(
                background = 0xFF180B11, elevated = 0xFF24111B,
                glass = 0xFF351B28, glassStrong = 0xFF492437,
                primary = 0xFFF28BB3, secondary = 0xFFC95C88,
                text = 0xFFFFF3F7, textSecondary = 0xFFC9A6B4, muted = 0xFF967482,
                lineRgb = 0xFFFFDFEA, success = 0xFF67D19E,
                warning = 0xFFE8BA68, error = 0xFFFF7A82, selected = 0xFF472635,
            ),
            ToAccentTheme.CRIMSON to darkPalette(
                background = 0xFF19090C, elevated = 0xFF251013,
                glass = 0xFF37191E, glassStrong = 0xFF4B2228,
                primary = 0xFFFF707C, secondary = 0xFFCB3F4D,
                text = 0xFFFFF3F4, textSecondary = 0xFFCBA4A8, muted = 0xFF987277,
                lineRgb = 0xFFFFDDE0, success = 0xFF68D09B,
                warning = 0xFFEABD67, error = 0xFFFF7880, selected = 0xFF482126,
            ),
            ToAccentTheme.GRAY to darkPalette(
                background = 0xFF0B0B0B, elevated = 0xFF121212,
                glass = 0xFF1A1A1A, glassStrong = 0xFF242424,
                primary = 0xFFD5D5D5, secondary = 0xFFA8A8A8,
                text = 0xFFF5F5F5, textSecondary = 0xFFB2B2B2, muted = 0xFF7E7E7E,
                lineRgb = 0xFFE4E4E4, success = 0xFFC8C8C8,
                warning = 0xFFB6B6B6, error = 0xFFE0E0E0, selected = 0xFF333333,
            ),
            ToAccentTheme.HELLO_KITTY to darkPalette(
                background = 0xFF110F12, elevated = 0xFF19151A,
                glass = 0xFF241B22, glassStrong = 0xFF30212A,
                primary = 0xFFFF8FC1, secondary = 0xFFFF5FA7,
                text = 0xFFFFF8FC, textSecondary = 0xFFE6BDD0, muted = 0xFFB28D9F,
                lineRgb = 0xFFFFD4E7, success = 0xFF7AD6A8,
                warning = 0xFFF1C978, error = 0xFFFF7895, selected = 0xFF5A2942,
            ),
        )

        private val lightPalettes = mapOf(
            ToAccentTheme.OCEAN_BLUE to lightPalette(
                background = 0xFFE2EBF6, elevated = 0xFFEEF4FC,
                glass = 0xFFF6FAFE, glassStrong = 0xFFFCFEFF,
                primary = 0xFF0E5BC0, secondary = 0xFF1B62B8,
                text = 0xFF0C1E33, textSecondary = 0xFF2F4863, muted = 0xFF485E77,
                lineRgb = 0xFF0C1E33, success = 0xFF0D755E,
                warning = 0xFF8A5900, error = 0xFFB82E42, selected = 0xFFD4E5FA,
            ),
            ToAccentTheme.ELECTRIC_PURPLE to lightPalette(
                background = 0xFFECE4F6, elevated = 0xFFF3EEFA,
                glass = 0xFFF9F6FE, glassStrong = 0xFFFEFCFF,
                primary = 0xFF5E27C0, secondary = 0xFF6C3DC7,
                text = 0xFF221235, textSecondary = 0xFF4D3664, muted = 0xFF64507A,
                lineRgb = 0xFF221235, success = 0xFF11735A,
                warning = 0xFF855500, error = 0xFFB52B4A, selected = 0xFFE3D6FA,
            ),
            ToAccentTheme.EMERALD to lightPalette(
                background = 0xFFDFEDE5, elevated = 0xFFECF5F0,
                glass = 0xFFF5FBF8, glassStrong = 0xFFFBFEFC,
                primary = 0xFF0B703C, secondary = 0xFF127042,
                text = 0xFF0C261B, textSecondary = 0xFF2C5240, muted = 0xFF446353,
                lineRgb = 0xFF0C261B, success = 0xFF0B703C,
                warning = 0xFF865600, error = 0xFFB6313B, selected = 0xFFCFECDD,
            ),
            ToAccentTheme.CYAN_AQUA to lightPalette(
                background = 0xFFDCEDF0, elevated = 0xFFEAF5F7,
                glass = 0xFFF4FAFB, glassStrong = 0xFFFBFEFE,
                primary = 0xFF046B7E, secondary = 0xFF087082,
                text = 0xFF0B2429, textSecondary = 0xFF2D5158, muted = 0xFF436269,
                lineRgb = 0xFF0B2429, success = 0xFF0C715B,
                warning = 0xFF875700, error = 0xFFB52F42, selected = 0xFFCCEAF0,
            ),
            ToAccentTheme.AMBER to lightPalette(
                background = 0xFFF0E7D6, elevated = 0xFFF7F1E6,
                glass = 0xFFFCF9F2, glassStrong = 0xFFFFFDFA,
                primary = 0xFF8E4A00, secondary = 0xFF955200,
                text = 0xFF2B1D08, textSecondary = 0xFF5A431E, muted = 0xFF6E5835,
                lineRgb = 0xFF2B1D08, success = 0xFF1A6C44,
                warning = 0xFF8A5400, error = 0xFFB2352A, selected = 0xFFF6E4C2,
            ),
            ToAccentTheme.ROSE to lightPalette(
                background = 0xFFF1E3E9, elevated = 0xFFF7EEF2,
                glass = 0xFFFCF6F9, glassStrong = 0xFFFFFCFD,
                primary = 0xFFAE2359, secondary = 0xFFB82E64,
                text = 0xFF2E111C, textSecondary = 0xFF5E3444, muted = 0xFF754D5D,
                lineRgb = 0xFF2E111C, success = 0xFF186D48,
                warning = 0xFF875500, error = 0xFFB6293B, selected = 0xFFF8D5E3,
            ),
            ToAccentTheme.CRIMSON to lightPalette(
                background = 0xFFF2E2E4, elevated = 0xFFF8ECEE,
                glass = 0xFFFDF6F7, glassStrong = 0xFFFFFCFC,
                primary = 0xFFB21A2A, secondary = 0xFFBC2635,
                text = 0xFF300F13, textSecondary = 0xFF603238, muted = 0xFF784C52,
                lineRgb = 0xFF300F13, success = 0xFF1A6D44,
                warning = 0xFF865400, error = 0xFFB21A2A, selected = 0xFFF9D2D6,
            ),
            ToAccentTheme.GRAY to lightPalette(
                background = 0xFFE3E3E3, elevated = 0xFFEFEFEF,
                glass = 0xFFF7F7F7, glassStrong = 0xFFFDFDFD,
                primary = 0xFF1F1F1F, secondary = 0xFF484848,
                text = 0xFF121212, textSecondary = 0xFF404040, muted = 0xFF5C5C5C,
                lineRgb = 0xFF121212, success = 0xFF333333,
                warning = 0xFF4D4D4D, error = 0xFF1F1F1F, selected = 0xFFD4D4D4,
            ),
            ToAccentTheme.HELLO_KITTY to lightPalette(
                background = 0xFFF7E4EE, elevated = 0xFFFBF0F6,
                glass = 0xFFFEF7FB, glassStrong = 0xFFFFFDFF,
                primary = 0xFFB21D65, secondary = 0xFFBD2B72,
                text = 0xFF331423, textSecondary = 0xFF66364D, muted = 0xFF7E4E65,
                lineRgb = 0xFF331423, success = 0xFF1B6D4A,
                warning = 0xFF885400, error = 0xFFB42849, selected = 0xFFFDD0E6,
            ),
        )

        private fun darkPalette(
            background: Long,
            elevated: Long,
            glass: Long,
            glassStrong: Long,
            primary: Long,
            secondary: Long,
            text: Long,
            textSecondary: Long,
            muted: Long,
            lineRgb: Long,
            success: Long,
            warning: Long,
            error: Long,
            selected: Long,
        ) = ToPalette(
            isLight = false,
            background = background.toInt(),
            elevated = elevated.toInt(),
            glass = glass.toInt(),
            glassStrong = glassStrong.toInt(),
            primary = primary.toInt(),
            secondary = secondary.toInt(),
            text = text.toInt(),
            textSecondary = textSecondary.toInt(),
            muted = muted.toInt(),
            line = lineRgb.withAlpha(38),
            lineStrong = lineRgb.withAlpha(70),
            success = success.toInt(),
            warning = warning.toInt(),
            error = error.toInt(),
            selected = selected.toInt(),
        )

        private fun lightPalette(
            background: Long,
            elevated: Long,
            glass: Long,
            glassStrong: Long,
            primary: Long,
            secondary: Long,
            text: Long,
            textSecondary: Long,
            muted: Long,
            lineRgb: Long,
            success: Long,
            warning: Long,
            error: Long,
            selected: Long,
        ) = ToPalette(
            isLight = true,
            background = background.toInt(),
            elevated = elevated.toInt(),
            glass = glass.toInt(),
            glassStrong = glassStrong.toInt(),
            primary = primary.toInt(),
            secondary = secondary.toInt(),
            text = text.toInt(),
            textSecondary = textSecondary.toInt(),
            muted = muted.toInt(),
            line = lineRgb.withAlpha(46),
            lineStrong = lineRgb.withAlpha(86),
            success = success.toInt(),
            warning = warning.toInt(),
            error = error.toInt(),
            selected = selected.toInt(),
        )

        private fun Long.withAlpha(alpha: Int): Int =
            Color.argb(alpha, (this shr 16).toInt() and 0xFF, (this shr 8).toInt() and 0xFF, toInt() and 0xFF)
    }
}

class ToAlertDialogBuilder(
    context: Context,
    themeResId: Int,
    private val palette: ToPalette,
) : AlertDialog.Builder(context, themeResId) {
    override fun create(): AlertDialog = super.create().also { dialog ->
        dialog.window?.setBackgroundDrawable(
            surfaceBackground(palette, ToSurfaceLevel.MODAL, context.dp(22).toFloat(), context.dp(1)),
        )
        dialog.setOnShowListener { applyToDialog(dialog, palette) }
    }

    override fun show(): AlertDialog = create().also(AlertDialog::show)
}

fun applyToDialog(dialog: AlertDialog, palette: ToPalette) {
    dialog.window?.setBackgroundDrawable(
        surfaceBackground(
            palette,
            ToSurfaceLevel.MODAL,
            dialog.context.dp(22).toFloat(),
            dialog.context.dp(1),
        ),
    )
    listOf(
        AlertDialog.BUTTON_POSITIVE,
        AlertDialog.BUTTON_NEGATIVE,
        AlertDialog.BUTTON_NEUTRAL,
    ).forEach {
        dialog.getButton(it)?.apply {
            setTextColor(palette.primary)
            ToTypography.applyToTextView(this, Typeface.BOLD)
            installPressFeedback()
        }
    }
    dialog.findViewById<TextView>(android.R.id.message)?.apply {
        setTextColor(palette.textSecondary)
        ToTypography.applyToTextView(this, Typeface.NORMAL)
    }
    val titleId = dialog.context.resources.getIdentifier("alertTitle", "id", "android")
    if (titleId != 0) dialog.findViewById<TextView>(titleId)?.apply {
        setTextColor(palette.text)
        ToTypography.applyToTextView(this, Typeface.BOLD)
    }
    fun tintListRow(view: View?) {
        if (view is TextView) {
            view.setTextColor(palette.text)
            ToTypography.applyToTextView(view)
        }
        if (view is ViewGroup) for (i in 0 until view.childCount) tintListRow(view.getChildAt(i))
    }
    dialog.listView?.let { list ->
        tintListRow(list)
        list.setOnHierarchyChangeListener(object : ViewGroup.OnHierarchyChangeListener {
            override fun onChildViewAdded(parent: View?, child: View?) { tintListRow(child) }
            override fun onChildViewRemoved(parent: View?, child: View?) = Unit
        })
    }
    tintDialogControls(dialog.window?.decorView, palette)
}

private fun tintDialogControls(view: View?, palette: ToPalette) {
    if (view is TextView) {
        ToTypography.applyToTextView(view)
    }
    when (view) {
        is CheckBox -> view.buttonTintList = controlTint(palette)
        is RadioButton -> view.buttonTintList = controlTint(palette)
        is Switch -> {
            view.thumbTintList = controlTint(palette)
            view.trackTintList = ColorStateList.valueOf(palette.selected)
        }
        is EditText -> {
            view.setTextColor(palette.text)
            view.setHintTextColor(palette.muted)
            // Tinting an entire custom filled background erases its outline. Keep the fill
            // and use a focused/unfocused border; native underline inputs keep their shape.
            when (val current = view.background) {
                is InputBoundaryDrawable -> view.backgroundTintList = null
                is GradientDrawable -> {
                    view.backgroundTintList = null
                    view.background = inputBoundaryDrawable(current, palette, view.context.dp(1))
                }
                else -> view.backgroundTintList = ColorStateList(
                    arrayOf(intArrayOf(android.R.attr.state_focused), intArrayOf()),
                    intArrayOf(palette.primary, palette.textSecondary),
                )
            }
        }
        is ProgressBar -> {
            view.progressTintList = ColorStateList.valueOf(palette.primary)
            view.indeterminateTintList = ColorStateList.valueOf(palette.primary)
        }
    }
    if (view is ViewGroup) {
        for (index in 0 until view.childCount) tintDialogControls(view.getChildAt(index), palette)
    }
}

private fun controlTint(palette: ToPalette): ColorStateList = ColorStateList(
    arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf(android.R.attr.state_focused), intArrayOf()),
    intArrayOf(palette.primary, palette.primary, palette.muted),
)

private class InputBoundaryDrawable : StateListDrawable()

private fun inputBoundaryDrawable(base: GradientDrawable, palette: ToPalette, strokeWidth: Int): StateListDrawable =
    InputBoundaryDrawable().apply {
        fun border(color: Int) = (base.constantState!!.newDrawable().mutate() as GradientDrawable).apply {
            setStroke(strokeWidth, color)
        }
        addState(intArrayOf(android.R.attr.state_focused), border(palette.primary))
        addState(intArrayOf(), border(palette.textSecondary))
    }

fun inputBackground(palette: ToPalette, radius: Float, strokeWidth: Int = 1,
    fill: Int = palette.glassStrong): StateListDrawable =
    inputBoundaryDrawable(roundedBackground(fill, radius), palette, strokeWidth)

fun Context.dp(value: Int): Int = (value * resources.displayMetrics.density).roundToInt()
fun Context.dp(value: Float): Int = (value * resources.displayMetrics.density).roundToInt()
fun Context.sp(value: Float): Float = value

fun roundedBackground(
    color: Int,
    radius: Float,
    strokeColor: Int? = null,
    strokeWidth: Int = 1,
): GradientDrawable = GradientDrawable().apply {
    shape = GradientDrawable.RECTANGLE
    setColor(color)
    cornerRadius = radius
    strokeColor?.let { setStroke(strokeWidth, it) }
}

fun surfaceBackground(
    palette: ToPalette,
    level: ToSurfaceLevel,
    radius: Float,
    strokeWidth: Int = 1,
    accent: Int = palette.primary,
): GradientDrawable {
    val (fill, stroke) = when (level) {
        ToSurfaceLevel.BASE -> palette.glass to palette.line.scaleAlpha(.68f)
        ToSurfaceLevel.SELECTED -> palette.selected to accent.scaleAlpha(.52f)
        ToSurfaceLevel.FLOATING -> palette.elevated to palette.lineStrong.scaleAlpha(.88f)
        ToSurfaceLevel.MODAL -> palette.glassStrong to palette.lineStrong
        ToSurfaceLevel.TRANSIENT -> palette.glassStrong to palette.lineStrong.scaleAlpha(.92f)
    }
    return roundedBackground(fill, radius, stroke, strokeWidth)
}

fun gamingGradientCardBackground(
    palette: ToPalette,
    radius: Float,
    active: Boolean = false,
    strokeWidth: Int = 2,
): GradientDrawable {
    val startColor = if (active) palette.selected else palette.glassStrong
    val endColor = if (active) palette.elevated else palette.glass
    val stroke = if (active) palette.primary.scaleAlpha(.88f) else palette.primary.scaleAlpha(.32f)
    return GradientDrawable(
        GradientDrawable.Orientation.TL_BR,
        intArrayOf(startColor, endColor),
    ).apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = radius
        setStroke(strokeWidth, stroke)
    }
}

class GamingBackdropView(
    context: Context,
    palette: ToPalette = ToPalette.gaming(false),
) : View(context) {
    var palette: ToPalette = palette
        set(value) {
            if (field == value) return
            field = value
            rebuildShaders()
            invalidate()
        }

    private val gridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1f
    }
    private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private var topGlow: RadialGradient? = null
    private var midGlow: RadialGradient? = null
    private var bottomGlow: RadialGradient? = null

    init {
        isClickable = false
        isFocusable = false
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        rebuildShaders()
    }

    private fun rebuildShaders() {
        if (width <= 0 || height <= 0) {
            topGlow = null
            midGlow = null
            bottomGlow = null
            return
        }
        val w = width.toFloat()
        val h = height.toFloat()
        val pR = Color.red(palette.primary)
        val pG = Color.green(palette.primary)
        val pB = Color.blue(palette.primary)
        val sR = Color.red(palette.secondary)
        val sG = Color.green(palette.secondary)
        val sB = Color.blue(palette.secondary)

        topGlow = if (palette.isLight) {
            RadialGradient(
                w * .14f,
                h * .08f,
                maxOf(w, h) * .45f,
                intArrayOf(
                    Color.argb(24, pR, pG, pB),
                    Color.argb(0, pR, pG, pB),
                ),
                null,
                Shader.TileMode.CLAMP,
            )
        } else {
            null
        }
        midGlow = RadialGradient(
            w * .50f,
            h * .30f,
            minOf(w, h) * .42f,
            intArrayOf(
                Color.argb(if (palette.isLight) 14 else 22, pR, pG, pB),
                Color.argb(0, pR, pG, pB),
            ),
            null,
            Shader.TileMode.CLAMP,
        )
        bottomGlow = if (palette.isLight) {
            RadialGradient(
                w * .88f,
                h * .82f,
                maxOf(w, h) * .44f,
                intArrayOf(
                    Color.argb(18, sR, sG, sB),
                    Color.argb(0, sR, sG, sB),
                ),
                null,
                Shader.TileMode.CLAMP,
            )
        } else {
            null
        }
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        topGlow?.let {
            glowPaint.shader = it
            canvas.drawRect(0f, 0f, w, h, glowPaint)
        }
        midGlow?.let {
            glowPaint.shader = it
            canvas.drawRect(0f, 0f, w, h, glowPaint)
        }
        bottomGlow?.let {
            glowPaint.shader = it
            canvas.drawRect(0f, 0f, w, h, glowPaint)
        }
        glowPaint.shader = null

        val pR = Color.red(palette.primary)
        val pG = Color.green(palette.primary)
        val pB = Color.blue(palette.primary)
        val sR = Color.red(palette.secondary)
        val sG = Color.green(palette.secondary)
        val sB = Color.blue(palette.secondary)

        // Subtle tactical hairline grid on deep black so cards stay razor-sharp
        val cell = context.dp(40).toFloat().coerceAtLeast(36f)
        linePaint.strokeWidth = context.dp(0.8f).toFloat().coerceAtLeast(1f)
        linePaint.color = Color.argb(if (palette.isLight) 14 else 11, sR, sG, sB)
        var gx = cell
        while (gx < w) {
            canvas.drawLine(gx, 0f, gx, h, linePaint)
            gx += cell
        }
        var gy = cell
        while (gy < h) {
            canvas.drawLine(0f, gy, w, gy, linePaint)
            gy += cell
        }

        // Subtle center radar rangefinder rings behind hero region
        val ringCx = w * 0.5f
        val ringCy = h * 0.34f
        val maxR = minOf(w, h) * 0.60f
        linePaint.color = Color.argb(if (palette.isLight) 16 else 16, pR, pG, pB)
        canvas.drawCircle(ringCx, ringCy, maxR * 0.55f, linePaint)
        linePaint.color = Color.argb(if (palette.isLight) 9 else 9, pR, pG, pB)
        canvas.drawCircle(ringCx, ringCy, maxR, linePaint)

        // Tactical intersection micro-plus marks every 2 cells
        val armTick = context.dp(2.5f).toFloat()
        gridPaint.color = Color.argb(if (palette.isLight) 24 else 18, pR, pG, pB)
        var ty = cell
        while (ty < h) {
            var tx = cell
            while (tx < w) {
                canvas.drawRect(tx - armTick, ty - 0.6f, tx + armTick, ty + 0.6f, gridPaint)
                canvas.drawRect(tx - 0.6f, ty - armTick, tx + 0.6f, ty + armTick, gridPaint)
                tx += cell * 2f
            }
            ty += cell * 2f
        }
    }
}

fun Int.scaleAlpha(factor: Float): Int = Color.argb(
    (Color.alpha(this) * factor).roundToInt().coerceIn(0, 255),
    Color.red(this),
    Color.green(this),
    Color.blue(this),
)

/**
 * Short native property feedback that runs only while an existing control is
 * pressed. It adds no timers or background rendering work.
 */
fun View.installPressFeedback(pressedScale: Float = .985f): View = apply {
    val pressed = AnimatorSet().apply {
        playTogether(
            ObjectAnimator.ofFloat(this@installPressFeedback, View.SCALE_X, pressedScale),
            ObjectAnimator.ofFloat(this@installPressFeedback, View.SCALE_Y, pressedScale),
        )
        duration = 55L
    }
    val released = AnimatorSet().apply {
        playTogether(
            ObjectAnimator.ofFloat(this@installPressFeedback, View.SCALE_X, 1f),
            ObjectAnimator.ofFloat(this@installPressFeedback, View.SCALE_Y, 1f),
        )
        duration = 90L
    }
    stateListAnimator = StateListAnimator().apply {
        addState(intArrayOf(android.R.attr.state_pressed), pressed)
        addState(intArrayOf(), released)
    }
}

fun TextView.useTabularFigures(): TextView = apply {
    fontFeatureSettings = "tnum"
}

fun Context.vertical(
    spacing: Int = 0,
    block: LinearLayout.() -> Unit = {},
): LinearLayout = LinearLayout(this).apply {
    orientation = LinearLayout.VERTICAL
    if (spacing > 0) showDividers = LinearLayout.SHOW_DIVIDER_MIDDLE
    block()
}

fun Context.label(
    value: CharSequence,
    color: Int,
    size: Float = 14f,
    weight: Int = Typeface.NORMAL,
    gravityValue: Int = Gravity.START,
): TextView = TextView(this).apply {
    text = value
    setTextColor(color)
    textSize = size
    gravity = gravityValue
    textDirection = View.TEXT_DIRECTION_FIRST_STRONG
    includeFontPadding = false
    typeface = ToTypography.typeface(this@label, weight)
    setLineSpacing(0f, 1.1f)
}

fun View.animateSoftEntrance(offsetDp: Float = 8f, durationMs: Long = 160L) {
    animate().cancel()
    if (!PresentationMotion.enabled(context)) {
        alpha = 1f
        translationY = 0f
        translationX = 0f
        return
    }
    alpha = 0f
    translationY = context.dp(offsetDp).toFloat()
    animate()
        .alpha(1f)
        .translationY(0f)
        .setInterpolator(android.view.animation.DecelerateInterpolator(1.6f))
        .setDuration(durationMs)
        .start()
}

fun View.animateScreenEntrance(direction: Int = 0, durationMs: Long = 175L) {
    animate().cancel()
    if (!PresentationMotion.enabled(context)) {
        alpha = 1f
        translationX = 0f
        translationY = 0f
        return
    }
    alpha = 0f
    if (direction != 0) {
        translationX = direction * context.dp(14).toFloat()
        translationY = 0f
    } else {
        translationX = 0f
        translationY = context.dp(8).toFloat()
    }
    animate()
        .alpha(1f)
        .translationX(0f)
        .translationY(0f)
        .setInterpolator(android.view.animation.DecelerateInterpolator(1.6f))
        .setDuration(durationMs)
        .start()
}

fun View.animateSelectionPop(durationMs: Long = 190L) {
    animate().cancel()
    if (!PresentationMotion.enabled(context)) {
        alpha = 1f
        scaleX = 1f
        scaleY = 1f
        return
    }
    alpha = 0.72f
    scaleX = 0.92f
    scaleY = 0.92f
    animate()
        .alpha(1f)
        .scaleX(1f)
        .scaleY(1f)
        .setInterpolator(android.view.animation.OvershootInterpolator(1.25f))
        .setDuration(durationMs)
        .start()
}

fun View.pad(horizontal: Int, vertical: Int = horizontal): View = apply {
    setPadding(context.dp(horizontal), context.dp(vertical), context.dp(horizontal), context.dp(vertical))
}

fun ViewGroup.add(
    child: View,
    width: Int = if (this is LinearLayout && orientation == LinearLayout.HORIZONTAL) {
        ViewGroup.LayoutParams.WRAP_CONTENT
    } else {
        ViewGroup.LayoutParams.MATCH_PARENT
    },
    height: Int = ViewGroup.LayoutParams.WRAP_CONTENT,
    weight: Float = 0f,
): View {
    val params = if (this is LinearLayout) {
        LinearLayout.LayoutParams(width, height, weight)
    } else {
        ViewGroup.LayoutParams(width, height)
    }
    addView(child, params)
    return child
}

fun View.margin(
    left: Int = 0,
    top: Int = 0,
    right: Int = 0,
    bottom: Int = 0,
) {
    (layoutParams as? ViewGroup.MarginLayoutParams)?.setMargins(
        context.dp(left),
        context.dp(top),
        context.dp(right),
        context.dp(bottom),
    )
}

fun View.marginRelative(
    start: Int = 0,
    top: Int = 0,
    end: Int = 0,
    bottom: Int = 0,
) {
    (layoutParams as? ViewGroup.MarginLayoutParams)?.apply {
        marginStart = context.dp(start)
        topMargin = context.dp(top)
        marginEnd = context.dp(end)
        bottomMargin = context.dp(bottom)
    }
}