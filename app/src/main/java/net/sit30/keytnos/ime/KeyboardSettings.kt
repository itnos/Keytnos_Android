package net.sit30.keytnos.ime

import android.content.Context
import android.content.SharedPreferences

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

    fun preferences(context: Context): SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun numberRow(context: Context): Boolean = preferences(context).getBoolean(NUMBER_ROW, false)

    fun setNumberRow(context: Context, value: Boolean) {
        preferences(context).edit().putBoolean(NUMBER_ROW, value).apply()
    }
}
