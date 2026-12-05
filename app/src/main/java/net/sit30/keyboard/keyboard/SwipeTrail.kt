package net.sit30.keyboard.keyboard

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.os.SystemClock
import android.view.View
import kotlin.math.hypot
import kotlin.math.max

/**
 * След пальца при свайпе (SwipeTrailView на iOS): сужающаяся к хвосту линия, хвост тает за FADE_MS.
 * Рисуется заливкой одного контура линии переменной толщины, путь сглажен кривой Катмулла-Рома,
 * обновляется каждый кадр экрана, пока след виден. Лежит поверх KeyboardView, точки - в её координатах
 * (offsetY - сдвиг от координат клавиш к координатам этой View).
 */
class SwipeTrail(context: Context) : View(context) {
    var color: Int = 0xFF1A73E8.toInt()
        set(value) {
            field = value
            paint.color = value
            invalidate()
        }

    /** Толщина головы линии, px. */
    var maxWidth = 7f * resources.displayMetrics.density

    /** Сдвиг по y от координат клавиш (жеста) к координатам этой View. */
    var offsetY = 0f

    private class TrailPoint(val x: Float, val y: Float, val time: Long)

    private val points = ArrayList<TrailPoint>()
    private var finishing = false
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = this@SwipeTrail.color
    }
    private val path = Path()

    init {
        isClickable = false
        isFocusable = false
        setWillNotDraw(false)
    }

    /** Начать след с уже пройденных точек (x, y в координатах клавиш, time - uptimeMillis). */
    fun begin(xs: FloatArray, ys: FloatArray, times: LongArray, count: Int) {
        finishing = false
        points.clear()
        for (i in 0 until count) points.add(TrailPoint(xs[i], ys[i] + offsetY, times[i]))
        postInvalidateOnAnimation()
    }

    fun append(x: Float, y: Float, time: Long) {
        points.add(TrailPoint(x, y + offsetY, time))
        postInvalidateOnAnimation()
    }

    /** Палец отпущен: хвост дотаивает к последней точке. */
    fun finish() {
        finishing = true
        postInvalidateOnAnimation()
    }

    fun cancel() {
        points.clear()
        finishing = false
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        if (points.isEmpty()) return
        val now = SystemClock.uptimeMillis()
        // точки старше FADE_MS не нужны, но одну старую оставляем как начало хвоста
        val firstAlive = points.indexOfFirst { now - it.time < FADE_MS }
        if (firstAlive > 1) points.subList(0, firstAlive - 1).clear()
        if (finishing && points.all { now - it.time >= FADE_MS }) {
            cancel()
            return
        }
        val raw = points.map { p ->
            Triple(p.x, p.y, max(0f, 1f - (now - p.time).toFloat() / FADE_MS))
        }
        buildPath(smooth(raw))
        canvas.drawPath(path, paint)
        postInvalidateOnAnimation()
    }

    /** Кривая Катмулла-Рома через точки, по 3 промежуточные на отрезок; «жизнь» точки - линейно. */
    private fun smooth(pts: List<Triple<Float, Float, Float>>): List<Triple<Float, Float, Float>> {
        if (pts.size <= 2) return pts
        val out = ArrayList<Triple<Float, Float, Float>>(pts.size * 4)
        for (i in 0 until pts.size - 1) {
            val p0 = pts[max(i - 1, 0)]
            val p1 = pts[i]
            val p2 = pts[i + 1]
            val p3 = pts[minOf(i + 2, pts.size - 1)]
            out.add(p1)
            for (s in 1..3) {
                val t = s / 4f
                val t2 = t * t
                val t3 = t2 * t
                val x = 0.5f * (2 * p1.first + (-p0.first + p2.first) * t +
                    (2 * p0.first - 5 * p1.first + 4 * p2.first - p3.first) * t2 +
                    (-p0.first + 3 * p1.first - 3 * p2.first + p3.first) * t3)
                val y = 0.5f * (2 * p1.second + (-p0.second + p2.second) * t +
                    (2 * p0.second - 5 * p1.second + 4 * p2.second - p3.second) * t2 +
                    (-p0.second + 3 * p1.second - 3 * p2.second + p3.second) * t3)
                out.add(Triple(x, y, p1.third + (p2.third - p1.third) * t))
            }
        }
        out.add(pts.last())
        return out
    }

    /** Контур линии: толщина в точке = maxWidth * жизнь точки, на голове круглый торец. */
    private fun buildPath(pts: List<Triple<Float, Float, Float>>) {
        path.reset()
        val head = pts.lastOrNull() ?: return
        val headRadius = maxWidth / 2 * max(head.third, 0.15f)
        path.addCircle(head.first, head.second, headRadius, Path.Direction.CW)
        if (pts.size < 2) return
        val leftX = FloatArray(pts.size)
        val leftY = FloatArray(pts.size)
        val rightX = FloatArray(pts.size)
        val rightY = FloatArray(pts.size)
        for (i in pts.indices) {
            val a = pts[max(i - 1, 0)]
            val b = pts[minOf(i + 1, pts.size - 1)]
            var dx = b.first - a.first
            var dy = b.second - a.second
            val len = max(hypot(dx, dy), 0.0001f)
            dx /= len
            dy /= len
            val w = maxWidth / 2 * pts[i].third
            leftX[i] = pts[i].first - dy * w
            leftY[i] = pts[i].second + dx * w
            rightX[i] = pts[i].first + dy * w
            rightY[i] = pts[i].second - dx * w
        }
        path.moveTo(leftX[0], leftY[0])
        for (i in 1 until pts.size) path.lineTo(leftX[i], leftY[i])
        for (i in pts.size - 1 downTo 0) path.lineTo(rightX[i], rightY[i])
        path.close()
    }

    companion object {
        /** Сколько видна точка следа, мс. */
        const val FADE_MS = 450L
    }
}
