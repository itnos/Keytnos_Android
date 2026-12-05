package net.sit30.keyboard.keyboard

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.view.View
import androidx.core.content.ContextCompat
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

/**
 * Всплывающее над клавишей (KeyBalloonView на iOS), в духе Gboard:
 * - при нажатии - увеличенная буква в скруглённом окошке над клавишей;
 * - при долгом нажатии - ряд дополнительных букв ([ё, е], [a, à, á, …]); выбранная подсвечена основным цветом,
 *   выбор меняется движением пальца вбок, при отпускании печатается выбранная;
 * - при долгом нажатии на глобус - так же ряд значков меню: настройки, свернуть клавиатуру, закрыть.
 * Лежит поверх всей клавиатуры вместе с прозрачной полосой над ней, поэтому окошко верхнего ряда
 * выходит выше строки подсказок. Координаты - этой View.
 */
class KeyPopup(context: Context) : View(context) {
    var theme: KeyboardTheme? = null
        set(value) {
            field = value
            invalidate()
        }

    var selectedIndex = 0
        private set

    private val density = resources.displayMetrics.density
    private val shapePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val selectionPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        typeface = Typeface.DEFAULT
    }
    private var panel: RectF? = null
    private var cells: List<RectF> = emptyList()
    private var texts: List<String> = emptyList()
    private var icons: List<Drawable> = emptyList()
    private var textSize = 0f

    /** Открыт ряд выбора (дополнительные буквы или меню глобуса), а не увеличенная буква. */
    private var choiceRow = false

    init {
        isClickable = false
        isFocusable = false
        setWillNotDraw(false)
    }

    val isShowing: Boolean get() = panel != null

    /** Увеличенная буква над клавишей keyFrame (в координатах этой View). */
    fun showPreview(text: String, keyFrame: RectF) {
        choiceRow = false
        val width = min(max(keyFrame.width() * 1.35f, keyFrame.width() + 14 * density), 84 * density)
        val height = keyFrame.height() * 1.25f
        val head = rectAbove(width, height, 6 * density, keyFrame)
        cells = listOf(head)
        texts = listOf(text)
        icons = emptyList()
        textSize = 30 * density
        panel = head
        invalidate()
    }

    /** Ряд дополнительных букв над клавишей; selected - какая выбрана сразу. */
    fun showAlternatives(options: List<String>, selected: Int, keyFrame: RectF) {
        if (options.isEmpty()) return
        texts = options
        icons = emptyList()
        textSize = 24 * density
        showRow(options.size, selected, keyFrame)
    }

    /** Меню глобуса: значки в ряд над клавишей, как дополнительные буквы; selected - выбранный сразу. */
    fun showMenu(iconIds: List<Int>, selected: Int, keyFrame: RectF) {
        if (iconIds.isEmpty()) return
        texts = emptyList()
        icons = iconIds.map { ContextCompat.getDrawable(context, it)!!.mutate() }
        showRow(iconIds.size, selected, keyFrame)
    }

    /** Палец сдвинулся по ряду выбора: выбрать ячейку под ним. x - в координатах этой View. */
    fun select(x: Float) {
        if (!choiceRow) return
        val first = cells.firstOrNull() ?: return
        val index = floor((x - first.left) / first.width()).toInt()
        select(min(max(index, 0), cells.size - 1))
    }

    fun hide() {
        if (panel == null) return
        panel = null
        choiceRow = false
        invalidate()
    }

    /** Ряд ячеек шириной с клавишу над ней: выбранная сразу ячейка - над самой клавишей, не за краями. */
    private fun showRow(count: Int, selected: Int, keyFrame: RectF) {
        choiceRow = true
        val cellWidth = max(keyFrame.width(), 30 * density)
        val pad = 5 * density
        val width = count * cellWidth + 2 * pad
        val height = keyFrame.height() + 2 * pad
        var x = keyFrame.centerX() - pad - (selected + 0.5f) * cellWidth
        x = min(max(x, 2 * density), this.width - width - 2 * density)
        val row = rectAbove(width, height, 4 * density, keyFrame)
        row.offsetTo(x, row.top)
        cells = (0 until count).map {
            RectF(x + pad + it * cellWidth, row.top + pad, x + pad + (it + 1) * cellWidth, row.top + pad + keyFrame.height())
        }
        panel = row
        selectedIndex = -1
        select(min(max(selected, 0), count - 1))
        invalidate()
    }

    private fun rectAbove(width: Float, height: Float, gap: Float, key: RectF): RectF {
        var top = key.top - gap - height
        if (top < 0) top = 0f  // выше окна клавиатуры рисовать нельзя: окошко опускается на клавишу
        val left = min(max(key.centerX() - width / 2, 2 * density), this.width - width - 2 * density)
        return RectF(left, top, left + width, top + height)
    }

    private fun select(index: Int) {
        if (index == selectedIndex || index !in cells.indices) return
        selectedIndex = index
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        val panel = panel ?: return
        val theme = theme ?: return
        val radius = 12 * density
        shapePaint.color = theme.popup
        // тень рисуется аппаратно с Android 9; на 8 окошко без тени
        shapePaint.setShadowLayer(4 * density, 0f, 1 * density, 0x55000000)
        canvas.drawRoundRect(panel, radius, radius, shapePaint)
        if (choiceRow && selectedIndex in cells.indices) {
            selectionPaint.color = theme.popupSelected
            val cell = RectF(cells[selectedIndex]).apply { inset(2 * density, 2 * density) }
            canvas.drawRoundRect(cell, 9 * density, 9 * density, selectionPaint)
        }
        textPaint.textSize = textSize
        texts.forEachIndexed { i, text ->
            val cell = cells.getOrNull(i) ?: return@forEachIndexed
            textPaint.color = if (choiceRow && i == selectedIndex) theme.popupSelectedLabel else theme.keyLabel
            val y = cell.centerY() - (textPaint.descent() + textPaint.ascent()) / 2
            canvas.drawText(text, cell.centerX(), y, textPaint)
        }
        val iconSize = (20 * density).toInt()
        icons.forEachIndexed { i, icon ->
            val cell = cells.getOrNull(i) ?: return@forEachIndexed
            icon.setTint(if (choiceRow && i == selectedIndex) theme.popupSelectedLabel else theme.keyLabel)
            val left = (cell.centerX() - iconSize / 2f).toInt()
            val top = (cell.centerY() - iconSize / 2f).toInt()
            icon.setBounds(left, top, left + iconSize, top + iconSize)
            icon.draw(canvas)
        }
    }
}
