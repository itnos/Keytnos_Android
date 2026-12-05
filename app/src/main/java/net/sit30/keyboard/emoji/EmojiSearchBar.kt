package net.sit30.keyboard.emoji

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.text.TextPaint
import android.text.TextUtils
import android.view.MotionEvent
import android.view.ViewGroup
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import kotlin.math.max
import kotlin.math.roundToInt
import net.sit30.keyboard.R

/**
 * Поиск смайликов: сверху поле с запросом и крестик (назад к панели), под ним найденные смайлики в ряд,
 * с прокруткой вбок. Стоит над обычными клавишами на месте строки подсказок: клавишами набирают запрос,
 * клавиатура на это время выше на строку поля. Пустой запрос - в ряду история.
 */
@SuppressLint("ViewConstructor")
class EmojiSearchBar(context: Context) : ViewGroup(context) {
    var onPick: ((String) -> Unit)? = null
    var onCancel: (() -> Unit)? = null

    var theme: EmojiTheme? = null
        set(value) {
            field = value
            if (value == null) return
            setBackgroundColor(value.background)
            searchField.theme = value
            closeButton.theme = value
            styleChanged()
            invalidate()
        }

    var compact = false
        set(value) {
            if (field != value) {
                field = value
                metricsChanged()
            }
        }

    /** Запрос в поле. */
    var query: String
        get() = searchField.text
        set(value) {
            searchField.text = value
        }

    private val density = resources.displayMetrics.density
    private var metrics = EmojiMetrics.make(false)
    private val searchField = EmojiSearchField(context).apply { editing = true }
    private val closeButton = EmojiRoundButton(context, R.drawable.ic_emoji_close, "Назад к смайликам")
    private val results = EmojiRecyclerView(context)
    private val adapter = EmojiAdapter { onPick?.invoke(it) }
    private val hintPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER }
    private var hint: String? = null

    init {
        setWillNotDraw(false)
        closeButton.setOnClickListener { onCancel?.invoke() }
        results.layoutManager = LinearLayoutManager(context, RecyclerView.HORIZONTAL, false)
        results.adapter = adapter
        val inset = (EmojiMetrics.SIDE_INSET * density).roundToInt()
        results.setPadding(inset, 0, inset, 0)
        addView(searchField)
        addView(closeButton)
        addView(results)
        metricsChanged()
    }

    /** Найденное (или история при пустом запросе); пусто - вместо ряда подпись hint. */
    @SuppressLint("NotifyDataSetChanged")
    fun show(emoji: List<String>, hint: String) {
        adapter.items = emoji
        adapter.notifyDataSetChanged()
        results.stopScroll()
        results.scrollToPosition(0)
        this.hint = if (emoji.isEmpty()) hint else null
        invalidate()
    }

    private fun metricsChanged() {
        metrics = EmojiMetrics.make(compact)
        searchField.textSizeDp = metrics.textSize
        adapter.columnWidth = (metrics.columnWidth * density).roundToInt()
        styleChanged()
        requestLayout()
    }

    @SuppressLint("NotifyDataSetChanged")
    private fun styleChanged() {
        val theme = theme ?: return
        adapter.style = EmojiCellStyle(density, metrics.emojiSize, theme.pressed)
        adapter.notifyDataSetChanged()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = MeasureSpec.getSize(widthMeasureSpec)
        val height = MeasureSpec.getSize(heightMeasureSpec)
        setMeasuredDimension(width, height)
        fun exactly(size: Int) = MeasureSpec.makeMeasureSpec(max(0, size), MeasureSpec.EXACTLY)
        val field = (metrics.fieldHeight * density).roundToInt()
        val margin = (8 * density).roundToInt()
        val row = (metrics.searchFieldRow * density).roundToInt()
        closeButton.measure(exactly(field), exactly(field))
        searchField.measure(exactly(width - 3 * margin - field), exactly(field))
        results.measure(exactly(width), exactly(height - row))
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val width = r - l
        val height = b - t
        val field = (metrics.fieldHeight * density).roundToInt()
        val margin = (8 * density).roundToInt()
        val row = (metrics.searchFieldRow * density).roundToInt()
        val top = (row - field) / 2
        closeButton.layout(width - margin - field, top, width - margin, top + field)
        searchField.layout(margin, top, width - 2 * margin - field, top + field)
        results.layout(0, row, width, height)
    }

    override fun onDraw(canvas: Canvas) {
        val text = hint ?: return
        val theme = theme ?: return
        val row = metrics.searchFieldRow * density
        hintPaint.textSize = 15 * density
        hintPaint.color = theme.fieldText
        val shown = TextUtils.ellipsize(text, hintPaint, width - 24 * density, TextUtils.TruncateAt.END).toString()
        val cy = (row + height) / 2
        canvas.drawText(shown, width / 2f, cy - (hintPaint.descent() + hintPaint.ascent()) / 2, hintPaint)
    }

    /** Касания мимо поля, крестика и ряда - тоже сюда: под строкой нет ничего, что их ждёт. */
    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean = true

    companion object {
        /** Высота поиска над клавишами: строка поля и ряд найденного, px. */
        fun height(compact: Boolean, density: Float): Int {
            val m = EmojiMetrics.make(compact)
            return ((m.searchFieldRow + m.searchResults) * density).roundToInt()
        }
    }
}
