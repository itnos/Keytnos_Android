package net.sit30.keyboard.keyboard

import android.content.Context
import android.content.res.Configuration
import android.graphics.Color
import android.os.Build
import androidx.annotation.ColorInt
import androidx.annotation.RequiresApi

/**
 * Цвета клавиатуры в духе Gboard (Material 3). На Android 12+ - из динамической палитры системы
 * (те же тона, что у системных приложений и Gboard), иначе постоянная серая тема.
 * Светлая или тёмная - вслед за темой системы.
 */
data class KeyboardTheme(
    val dark: Boolean,
    val background: Int,
    val letterKey: Int,
    val letterKeyPressed: Int,
    val functionKey: Int,
    val functionKeyPressed: Int,
    val enterKey: Int,
    val enterKeyPressed: Int,
    val enterLabel: Int,
    val keyLabel: Int,
    /** Второстепенное на клавишах: стрелки на пробеле, шестерёнка у глобуса. */
    val keyHint: Int,
    val trail: Int,
    /** Окошко над нажатой клавишей, ряд дополнительных букв, меню глобуса. */
    val popup: Int,
    val popupSelected: Int,
    val popupSelectedLabel: Int,
    val suggestionText: Int,
    val suggestionPressed: Int,
    val separator: Int,
) {
    companion object {
        fun isDark(context: Context): Boolean =
            (context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES

        fun make(context: Context, dark: Boolean = isDark(context)): KeyboardTheme =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) dynamic(context, dark) else static(dark)

        /** Тона палитры Material You: 10 - почти белый, 50, 100, 200 … 900 - почти чёрный. */
        @RequiresApi(Build.VERSION_CODES.S)
        private fun dynamic(context: Context, dark: Boolean): KeyboardTheme {
            fun tone(id: Int) = context.getColor(id)
            return if (dark) {
                KeyboardTheme(
                    dark = true,
                    background = tone(android.R.color.system_neutral1_900),
                    letterKey = tone(android.R.color.system_neutral2_800),
                    letterKeyPressed = tone(android.R.color.system_neutral2_700),
                    functionKey = tone(android.R.color.system_accent2_800),
                    functionKeyPressed = tone(android.R.color.system_accent2_700),
                    enterKey = tone(android.R.color.system_accent1_200),
                    enterKeyPressed = tone(android.R.color.system_accent1_300),
                    enterLabel = tone(android.R.color.system_accent1_800),
                    keyLabel = tone(android.R.color.system_neutral1_50),
                    keyHint = tone(android.R.color.system_neutral2_300),
                    trail = tone(android.R.color.system_accent1_300),
                    popup = tone(android.R.color.system_neutral2_700),
                    popupSelected = tone(android.R.color.system_accent1_200),
                    popupSelectedLabel = tone(android.R.color.system_accent1_800),
                    suggestionText = tone(android.R.color.system_neutral1_50),
                    suggestionPressed = tone(android.R.color.system_neutral2_800),
                    separator = withAlpha(tone(android.R.color.system_neutral2_300), 0.35f),
                )
            } else {
                KeyboardTheme(
                    dark = false,
                    background = tone(android.R.color.system_neutral2_50),
                    letterKey = tone(android.R.color.system_neutral1_10),
                    letterKeyPressed = tone(android.R.color.system_neutral2_100),
                    functionKey = tone(android.R.color.system_accent2_100),
                    functionKeyPressed = tone(android.R.color.system_accent2_200),
                    enterKey = tone(android.R.color.system_accent1_600),
                    enterKeyPressed = tone(android.R.color.system_accent1_700),
                    enterLabel = tone(android.R.color.system_accent1_0),
                    keyLabel = tone(android.R.color.system_neutral1_900),
                    keyHint = tone(android.R.color.system_neutral2_500),
                    trail = tone(android.R.color.system_accent1_500),
                    popup = tone(android.R.color.system_neutral1_10),
                    popupSelected = tone(android.R.color.system_accent1_600),
                    popupSelectedLabel = tone(android.R.color.system_accent1_0),
                    suggestionText = tone(android.R.color.system_neutral1_900),
                    suggestionPressed = tone(android.R.color.system_neutral2_100),
                    separator = withAlpha(tone(android.R.color.system_neutral2_500), 0.35f),
                )
            }
        }

        /** Постоянная тема для Android 8-11, по образцу Gboard без динамических цветов. */
        private fun static(dark: Boolean): KeyboardTheme = if (dark) {
            KeyboardTheme(
                dark = true,
                background = rgb(0x202124),
                letterKey = rgb(0x3C4043),
                letterKeyPressed = rgb(0x5F6368),
                functionKey = rgb(0x2D2E31),
                functionKeyPressed = rgb(0x45474A),
                enterKey = rgb(0x8AB4F8),
                enterKeyPressed = rgb(0xAECBFA),
                enterLabel = rgb(0x202124),
                keyLabel = rgb(0xE8EAED),
                keyHint = rgb(0x9AA0A6),
                trail = rgb(0x8AB4F8),
                popup = rgb(0x3C4043),
                popupSelected = rgb(0x8AB4F8),
                popupSelectedLabel = rgb(0x202124),
                suggestionText = rgb(0xE8EAED),
                suggestionPressed = rgb(0x3C4043),
                separator = withAlpha(rgb(0x9AA0A6), 0.35f),
            )
        } else {
            KeyboardTheme(
                dark = false,
                background = rgb(0xEEF0F3),
                letterKey = rgb(0xFFFFFF),
                letterKeyPressed = rgb(0xDADDE2),
                functionKey = rgb(0xD5DAE1),
                functionKeyPressed = rgb(0xBFC6D0),
                enterKey = rgb(0x1A73E8),
                enterKeyPressed = rgb(0x1765CC),
                enterLabel = rgb(0xFFFFFF),
                keyLabel = rgb(0x202124),
                keyHint = rgb(0x5F6368),
                trail = rgb(0x1A73E8),
                popup = rgb(0xFFFFFF),
                popupSelected = rgb(0x1A73E8),
                popupSelectedLabel = rgb(0xFFFFFF),
                suggestionText = rgb(0x202124),
                suggestionPressed = rgb(0xDADDE2),
                separator = withAlpha(rgb(0x5F6368), 0.35f),
            )
        }

        private fun rgb(value: Int) = Color.rgb(value shr 16 and 0xFF, value shr 8 and 0xFF, value and 0xFF)

        fun withAlpha(@ColorInt color: Int, alpha: Float): Int =
            Color.argb((alpha * 255).toInt().coerceIn(0, 255), Color.red(color), Color.green(color), Color.blue(color))
    }
}
