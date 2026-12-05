package net.sit30.keyboard.engine

import android.os.Debug
import android.os.SystemClock
import android.system.Os
import android.system.OsConstants
import android.util.Log
import java.io.File
import net.sit30.keyboard.BuildConfig

/**
 * Замеры свайпа (SwipeStats на iOS): задержка от отпускания пальца до слова в поле, первый жест после
 * открытия, медиана и максимум серии, долгие паузы, память процесса. Каждый жест - строка в журнале
 * (тег KeytnosSwipe): `adb logcat -s KeytnosSwipe:*`. Слова - только в отладочной сборке, уровнем debug.
 * На клавиатуре цифр нет. Звать с главного потока, сразу после того как слово встало в поле.
 */
class SwipeStats {
    private val latencies = ArrayList<Long>()
    private var first: Long? = null
    private var longPauses = 0

    fun record(result: SwipeResult, insertedAt: Long = SystemClock.uptimeMillis()) {
        val latency = (insertedAt - result.releaseTime).coerceAtLeast(0)
        if (first == null) first = latency
        latencies.add(latency)
        if (latencies.size > HISTORY) latencies.removeAt(0)
        if (latency > LONG_PAUSE_MS) longPauses++
        val sorted = latencies.sorted()
        Log.i(
            SwipeService.TAG,
            "жест #%d: до слова %d мс (движок %.1f: модель %.1f, поиск %.1f), точек %d, жест %.0f мс; первый %d, медиана %d, макс %d, долгих %d; память %.1f МБ (native %.1f)".format(
                result.gestureId, latency, result.engineMs, result.modelMs, result.searchMs, result.pointCount,
                result.durationMs, first, sorted[sorted.size / 2], sorted.last(), longPauses, residentMB(), nativeHeapMB(),
            ),
        )
        if (BuildConfig.DEBUG) {
            Log.d(SwipeService.TAG, "жест #${result.gestureId}: [${result.candidates.joinToString { it.word }}]")
        }
    }

    companion object {
        /** Задержка больше этой - долгая пауза. */
        const val LONG_PAUSE_MS = 100L

        /** Сколько последних жестов держать для медианы. */
        private const val HISTORY = 500

        private val pageSize: Long by lazy { Os.sysconf(OsConstants._SC_PAGESIZE) }

        /** Резидентная память процесса (RSS из /proc/self/statm), МБ: вместе с отображёнными словарями и моделью. */
        fun residentMB(): Double = try {
            val pages = File("/proc/self/statm").readText().trim().split(' ')[1].toLong()
            pages * pageSize / 1_048_576.0
        } catch (e: Exception) {
            0.0
        }

        /** Куча C++ (движок, личный словарь, ExecuTorch), МБ. */
        fun nativeHeapMB(): Double = Debug.getNativeHeapAllocatedSize() / 1_048_576.0
    }
}
