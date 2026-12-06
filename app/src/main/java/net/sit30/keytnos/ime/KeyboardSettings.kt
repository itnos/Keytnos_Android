package net.sit30.keytnos.ime

import android.content.Context
import android.content.SharedPreferences
import kotlin.math.roundToInt

/**
 * Настройки клавиатуры, общие для приложения и клавиатуры (они - один процесс): файл SharedPreferences «keyboard».
 * Клавиатура слушает его и меняет раскладку сразу, даже открытая.
 */
object KeyboardSettings {
    const val PREFS = "keyboard"

    /** Язык букв (KeyboardLanguage.code). */
    const val LANGUAGE = "keyboard.language"

    /** Ряд цифр 1-0 над буквами (по умолчанию выключен). */
    const val NUMBER_ROW = "keyboard.numberRow"

    /** «Дополнительные символы»: знаки мелко над буквами, долгое нажатие ставит знак (по умолчанию выключено). */
    const val EXTRA_SYMBOLS = "keyboard.extraSymbols"

    /** «Звуки»: звук нажатия клавиш (по умолчанию выключен; keyboard/KeyFeedback.kt). */
    const val SOUND = "keyboard.sound"

    /** «Виброотклик клавиш» (по умолчанию включён). */
    const val HAPTICS = "keyboard.haptics"

    /** «Сила виброотклика», 0..1 (по умолчанию посередине). */
    const val HAPTIC_STRENGTH = "keyboard.hapticStrength"
    const val DEFAULT_HAPTIC_STRENGTH = 0.5f

    fun preferences(context: Context): SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun numberRow(context: Context): Boolean = preferences(context).getBoolean(NUMBER_ROW, false)

    fun setNumberRow(context: Context, value: Boolean) {
        preferences(context).edit().putBoolean(NUMBER_ROW, value).apply()
    }

    fun extraSymbols(context: Context): Boolean = preferences(context).getBoolean(EXTRA_SYMBOLS, false)

    fun setExtraSymbols(context: Context, value: Boolean) {
        preferences(context).edit().putBoolean(EXTRA_SYMBOLS, value).apply()
    }

    fun sound(context: Context): Boolean = preferences(context).getBoolean(SOUND, false)

    fun setSound(context: Context, value: Boolean) {
        preferences(context).edit().putBoolean(SOUND, value).apply()
    }

    fun haptics(context: Context): Boolean = preferences(context).getBoolean(HAPTICS, true)

    fun setHaptics(context: Context, value: Boolean) {
        preferences(context).edit().putBoolean(HAPTICS, value).apply()
    }

    fun hapticStrength(context: Context): Float = hapticStrength(preferences(context))

    fun hapticStrength(prefs: SharedPreferences): Float =
        prefs.getFloat(HAPTIC_STRENGTH, DEFAULT_HAPTIC_STRENGTH).coerceIn(0f, 1f)

    /** Сила хранится с точностью до сотых, как в файле переноса. */
    fun setHapticStrength(context: Context, value: Float) {
        val rounded = (value.coerceIn(0f, 1f) * 100).roundToInt() / 100f
        preferences(context).edit().putFloat(HAPTIC_STRENGTH, rounded).apply()
    }
}
