package net.sit30.keyboard.engine

import android.util.Log

/**
 * Функции моста JNI libkeytnos_swipe.so (app/src/main/cpp/swipe/swipe_jni.cpp). Движок живёт в C++,
 * его адрес - handle. Звать только с потока SwipeService, кроме [loaded] и [available].
 * Ошибки (нет буквы на раскладке, словарь не открылся, модель не загрузилась) - IllegalStateException.
 *
 * Словарь задаётся именем (ru_aosp) и местом: ассет без сжатия в APK (fd, offset, length) или файл (path).
 * Уже открытый словарь движок берёт из памяти по имени, тогда fd = -1 и path = null.
 *
 * Слова приходят массивом Object[4]: написания каждого слова через \u001F, оценки, частоты, свои слова
 * (разбирает NativeSwipeEngine.candidates).
 */
internal object NativeSwipe {
    /** Библиотека загрузилась (без неё - заготовка не собрана вовсе, такого быть не должно). */
    val loaded: Boolean = try {
        System.loadLibrary("keytnos_swipe")
        true
    } catch (e: UnsatisfiedLinkError) {
        Log.e(SwipeService.TAG, "libkeytnos_swipe.so не загрузилась", e)
        false
    }

    /** Движок собран с ExecuTorch; false - собрана заготовка (ThirdParty/ExecuTorch/build.sh не запускали). */
    @JvmStatic external fun available(): Boolean

    @JvmStatic external fun create(
        modelPath: String, name: String, fd: Int, offset: Long, length: Long, path: String?,
        letters: String, x: FloatArray, y: FloatArray,
    ): Long

    @JvmStatic external fun destroy(handle: Long)
    @JvmStatic external fun letters(handle: Long): String
    @JvmStatic external fun dictionaryWordCount(handle: Long): Int
    @JvmStatic external fun setKeys(handle: Long, letters: String, x: FloatArray, y: FloatArray)

    @JvmStatic external fun useDictionary(
        handle: Long, name: String, fd: Int, offset: Long, length: Long, path: String?,
        letters: String, x: FloatArray, y: FloatArray,
    )

    @JvmStatic external fun setPersonalWords(
        handle: Long, keys: Array<String>, surfaces: Array<String>, frequencies: IntArray, own: BooleanArray,
    )

    @JvmStatic external fun updatePersonalWord(handle: Long, key: String, surface: String, frequency: Int, own: Boolean)
    @JvmStatic external fun removePersonalWord(handle: Long, key: String)
    @JvmStatic external fun personalWordCount(handle: Long): Int

    @JvmStatic external fun dictionarySurfaces(
        handle: Long, text: String, name: String, fd: Int, offset: Long, length: Long, path: String?,
    ): Array<String>

    @JvmStatic external fun recognize(handle: Long, x: FloatArray, y: FloatArray, t: FloatArray, topK: Int): Array<Any>
    @JvmStatic external fun pathForText(handle: Long, text: String): String
    @JvmStatic external fun surfacesForText(handle: Long, text: String): Array<String>
    @JvmStatic external fun completionsForPrefix(handle: Long, prefix: String, limit: Int): Array<Any>
    @JvmStatic external fun wordsForPaths(handle: Long, paths: Array<String>): Array<Any>
    @JvmStatic external fun completionsForPaths(handle: Long, paths: Array<String>, limit: Int): Array<Any>

    /** Время последнего распознавания: модель, поиск, всего (мс) - в out[0..2]. */
    @JvmStatic external fun lastTimings(handle: Long, out: DoubleArray)
}
