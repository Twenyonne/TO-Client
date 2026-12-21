package com.toclient.android.ui

import android.content.Context
import android.graphics.Typeface
import android.graphics.fonts.Font
import android.graphics.fonts.FontFamily
import android.graphics.fonts.FontStyle
import android.os.Build
import android.view.View
import android.view.ViewGroup
import android.widget.TextView

enum class AppFontMode(val storageKey: String) {
    CUSTOM("custom"),
    CLASSIC_SLAB("classic_slab"),
    SYSTEM("system");

    companion object {
        fun fromStorage(value: String?): AppFontMode =
            entries.firstOrNull { it.storageKey == value } ?: CUSTOM
    }
}

object ToTypography {
    private const val PREFS_NAME = "to_client_ui"
    private const val KEY_USE_CUSTOM_FONT = "use_custom_font"
    private const val KEY_FONT_MODE = "app_font_mode"

    @Volatile private var cachedCustomRegular: Typeface? = null
    @Volatile private var cachedCustomBold: Typeface? = null
    @Volatile private var cachedSlabRegular: Typeface? = null
    @Volatile private var cachedSlabBold: Typeface? = null

    fun fontMode(context: Context): AppFontMode {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val stored = prefs.getString(KEY_FONT_MODE, null)
        if (stored != null) return AppFontMode.fromStorage(stored)
        return if (prefs.getBoolean(KEY_USE_CUSTOM_FONT, true)) AppFontMode.CUSTOM else AppFontMode.SYSTEM
    }

    fun setFontMode(context: Context, mode: AppFontMode) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_FONT_MODE, mode.storageKey)
            .putBoolean(KEY_USE_CUSTOM_FONT, mode != AppFontMode.SYSTEM)
            .apply()
    }

    fun isCustomFontEnabled(context: Context): Boolean =
        fontMode(context) != AppFontMode.SYSTEM

    fun setCustomFontEnabled(context: Context, enabled: Boolean) {
        setFontMode(context, if (enabled) AppFontMode.CUSTOM else AppFontMode.SYSTEM)
    }

    fun typeface(context: Context, style: Int = Typeface.NORMAL): Typeface {
        val isBold = (style and Typeface.BOLD) != 0
        return when (fontMode(context)) {
            AppFontMode.SYSTEM -> Typeface.create("sans", if (isBold) Typeface.BOLD else Typeface.NORMAL)
            AppFontMode.CLASSIC_SLAB -> slabTypeface(context, isBold)
            AppFontMode.CUSTOM -> customTypeface(context, isBold)
        }
    }

    private fun customTypeface(context: Context, bold: Boolean): Typeface {
        val existing = if (bold) cachedCustomBold else cachedCustomRegular
        if (existing != null) return existing

        val loaded = loadBundledTypeface(
            context = context,
            latinPath = if (bold) "fonts/inter_bold.ttf" else "fonts/inter_regular.ttf",
            persianPath = if (bold) "fonts/estedad_bold.ttf" else "fonts/estedad_regular.ttf",
            bold = bold,
        )
        if (loaded != null) {
            if (bold) cachedCustomBold = loaded else cachedCustomRegular = loaded
            return loaded
        }
        return Typeface.create("sans", if (bold) Typeface.BOLD else Typeface.NORMAL)
    }

    private fun slabTypeface(context: Context, bold: Boolean): Typeface {
        val existing = if (bold) cachedSlabBold else cachedSlabRegular
        if (existing != null) return existing

        val loaded = loadBundledTypeface(
            context = context,
            latinPath = if (bold) "fonts/arvo_bold.ttf" else "fonts/arvo.ttf",
            persianPath = if (bold) "fonts/estedad_bold.ttf" else "fonts/estedad_regular.ttf",
            bold = bold,
        )
        if (loaded != null) {
            if (bold) cachedSlabBold = loaded else cachedSlabRegular = loaded
            return loaded
        }
        return customTypeface(context, bold)
    }

    private fun loadBundledTypeface(
        context: Context,
        latinPath: String,
        persianPath: String,
        bold: Boolean,
    ): Typeface? = runCatching {
        val assets = context.assets
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val fontWeight = if (bold) FontStyle.FONT_WEIGHT_BOLD else FontStyle.FONT_WEIGHT_NORMAL
            val style = FontStyle(fontWeight, FontStyle.FONT_SLANT_UPRIGHT)
            val latinFamily = FontFamily.Builder(
                Font.Builder(assets, latinPath).setWeight(fontWeight).build(),
            ).build()
            val persianFamily = FontFamily.Builder(
                Font.Builder(assets, persianPath).setWeight(fontWeight).build(),
            ).build()
            Typeface.CustomFallbackBuilder(latinFamily)
                .addCustomFallback(persianFamily)
                .setStyle(style)
                .setSystemFallback("sans-serif")
                .build()
        } else {
            Typeface.createFromAsset(assets, latinPath)
        }
    }.getOrNull()

    fun applyToTextView(view: TextView, style: Int? = null) {
        val targetStyle = style ?: if (view.typeface?.isBold == true) Typeface.BOLD else Typeface.NORMAL
        view.typeface = typeface(view.context, targetStyle)
    }

    fun applyToHierarchy(view: View?, context: Context? = view?.context) {
        if (view == null || context == null) return
        if (view is TextView) {
            val isBold = view.typeface?.isBold == true
            view.typeface = typeface(context, if (isBold) Typeface.BOLD else Typeface.NORMAL)
        }
        if (view is ViewGroup) {
            for (i in 0 until view.childCount) {
                applyToHierarchy(view.getChildAt(i), context)
            }
        }
    }
}
