package com.toclient.android.ui

import android.content.Context
import android.graphics.Typeface
import android.view.Gravity
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast

/**
 * Single presentation path for short in-app messages.
 *
 * Message content, timing, and triggering remain owned by existing callers.
 */
@Suppress("DEPRECATION")
fun Context.showToClientMessage(message: CharSequence) {
    val preferences = getSharedPreferences("to_client_ui", Context.MODE_PRIVATE)
    val palette = ToAccentTheme.fromStorage(
        preferences.getString("accent_theme", null),
    ).palette(preferences.getBoolean("light_theme", false))
    val content = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        layoutDirection = resources.configuration.layoutDirection
        background = surfaceBackground(palette, ToSurfaceLevel.TRANSIENT, dp(18).toFloat(), dp(1))
        elevation = dp(12).toFloat()
        setPadding(dp(14), dp(11), dp(16), dp(11))
        addView(
            ToIconView(this@showToClientMessage, ToIcon.BRAND, palette.text, palette.primary),
            LinearLayout.LayoutParams(dp(23), dp(23)),
        )
        addView(TextView(this@showToClientMessage).apply {
            text = message
            setTextColor(palette.text)
            textSize = 13f
            typeface = ToTypography.typeface(this@showToClientMessage, Typeface.BOLD)
            includeFontPadding = false
            maxLines = 2
            maxWidth = dp(286)
            setPaddingRelative(dp(11), 0, 0, 0)
        }, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
        ))
    }
    Toast(this).apply {
        duration = Toast.LENGTH_SHORT
        setGravity(Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL, 0, dp(88))
        view = content
        show()
    }
}
