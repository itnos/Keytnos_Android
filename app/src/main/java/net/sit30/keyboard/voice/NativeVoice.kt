package net.sit30.keyboard.voice

import android.util.Log

/**
 * Мост JNI к tinyasr (cpp/voice/voice_jni.cpp, C API v7). tinyasr не потокобезопасен: всё, кроме isAvailable,
 * зовёт только поток VoiceEngine. Ответы tinyasr - JSON событий в UTF-8, байтами; null - событий нет.
 */
internal object NativeVoice {
    /** Библиотека моста загрузилась. */
    private val loaded: Boolean = try {
        System.loadLibrary("keytnos_voice")
        true
    } catch (e: UnsatisfiedLinkError) {
        Log.e(VoiceEngine.TAG, "мост голоса не загрузился", e)
        false
    }

    /** tinyasr собран (ThirdParty/TinyASR/fetch.sh) и мост на месте. */
    val isAvailable: Boolean by lazy { loaded && available() }

    @JvmStatic private external fun available(): Boolean

    /** Закрепить вызывающий поток за большими ядрами; ответ - сколько их (0 - не закреплён). */
    @JvmStatic external fun pinToBigCores(): Int

    /** Загрузить модели из файлов; ответ - указатель на них. Ошибка - IllegalStateException с причиной. */
    @JvmStatic external fun load(asrPath: String, vadPath: String): Long

    /** Сколько потоков делят большие шаги разбора (зовётся сразу после load). */
    @JvmStatic external fun setThreads(models: Long, threads: Int)

    @JvmStatic external fun free(models: Long)

    /** Сеанс живого звука на языке language («ru», «en»); beam 0 - по умолчанию (4). 0 - не создан. */
    @JvmStatic external fun sessionNew(models: Long, language: String, beam: Int): Long

    /** Кусок звука: 16 кГц, моно, -1..1. */
    @JvmStatic external fun sessionPush(session: Long, pcm: FloatArray, count: Int): ByteArray?

    /** Конец звука: tinyasr доразбирает остаток и отдаёт последние слова. */
    @JvmStatic external fun sessionFinish(session: Long): ByteArray?

    @JvmStatic external fun sessionFree(session: Long)
}
