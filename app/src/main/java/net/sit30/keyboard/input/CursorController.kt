package net.sit30.keyboard.input

import android.icu.text.BreakIterator
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Курсор в режиме курсора (CursorMover на iOS). Android отдаёт клавиатуре весь текст поля, поэтому курсор
 * ставится точно: по знакам (эмодзи и буква с ударением - один шаг) в снимке текста, вверх и вниз - стрелками
 * самого поля, то есть по настоящим строкам. После стрелок снимок перечитывается.
 */
class CursorController(private val editor: TextEditor) {
    private var text: String? = null
    private var offset = 0
    private var position = 0
    private var stale = true

    /** Сдвинуть курсор; true - курсор сдвинулся. */
    fun move(columns: Int, lines: Int): Boolean {
        var moved = false
        if (lines != 0 && editor.isMultiLine) {
            editor.moveLines(lines)
            stale = true
            moved = true
        }
        if (columns != 0) {
            if (stale) refresh()
            val snapshot = text
            if (snapshot == null) {
                moved = editor.moveByKeys(columns) || moved
            } else {
                val target = step(snapshot, position, columns)
                if (target != position) {
                    position = target
                    editor.setCursor(offset + target)
                    moved = true
                }
            }
        }
        return moved
    }

    private fun refresh() {
        val snapshot = editor.snapshot()
        text = snapshot?.text
        offset = snapshot?.offset ?: 0
        position = snapshot?.let { if (it.selectionEnd >= 0) it.selectionEnd else 0 } ?: 0
        stale = false
    }

    /** На columns знаков (графем) от from; не дальше краёв текста. */
    private fun step(text: String, from: Int, columns: Int): Int {
        val graphemes = BreakIterator.getCharacterInstance()
        graphemes.setText(text)
        var pos = min(max(from, 0), text.length)
        repeat(abs(columns)) {
            val next = if (columns > 0) graphemes.following(pos) else if (pos == 0) BreakIterator.DONE else graphemes.preceding(pos)
            if (next == BreakIterator.DONE) return pos
            pos = next
        }
        return pos
    }
}

/**
 * Перевод движения пальца в режиме курсора в шаги (CursorTrackpad на iOS): 10 dp вбок - знак, 36 dp по высоте -
 * строка; от 150 до 900 dp/с шаг растёт до трёх раз, после паузы 0,1 с разгон сбрасывается; движение поперёк
 * основного направления идёт за четверть.
 */
class CursorTrackpad(private val density: Float) {
    private var restX = 0f
    private var restY = 0f
    private var speed = 0f
    private var directionX = 0f
    private var directionY = 0f

    /** dx, dy - сдвиг пальца с прошлого раза, px; dtMs - сколько прошло, мс. Ответ - (знаки, строки). */
    fun feed(dxPx: Float, dyPx: Float, dtMs: Long): Pair<Int, Int> {
        val dx = dxPx / density
        val dy = dyPx / density
        if (dtMs > 1) {
            val instant = min(abs(dx) / (dtMs / 1000f), 4000f)
            speed = if (dtMs > 100) instant else speed + (instant - speed) * 0.4f
        }
        directionX += (dx - directionX) * 0.3f
        directionY += (dy - directionY) * 0.3f
        val mostlyVertical = abs(directionY) > abs(directionX) * 2
        val mostlyHorizontal = abs(directionX) > abs(directionY) * 2
        val ramp = ((speed - SLOW_SPEED) / (FAST_SPEED - SLOW_SPEED)).coerceIn(0f, 1f)
        val boost = 1 + (MAX_BOOST - 1) * ramp
        restX += if (mostlyVertical) dx * 0.25f else dx * boost
        restY += if (mostlyHorizontal) dy * 0.25f else dy
        val columns = (restX / DP_PER_COLUMN).toInt()
        restX -= columns * DP_PER_COLUMN
        val lines = (restY / DP_PER_LINE).toInt()
        restY -= lines * DP_PER_LINE
        return columns to lines
    }

    companion object {
        const val DP_PER_COLUMN = 10f
        const val DP_PER_LINE = 36f
        const val SLOW_SPEED = 150f
        const val FAST_SPEED = 900f
        const val MAX_BOOST = 3f
    }
}
