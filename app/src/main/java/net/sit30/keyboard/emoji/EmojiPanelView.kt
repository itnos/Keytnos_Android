package net.sit30.keyboard.emoji

import android.annotation.SuppressLint
import android.content.Context
import android.view.MotionEvent
import android.view.ViewGroup
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.roundToInt
import net.sit30.keyboard.R

/**
 * Панель смайликов на месте строки подсказок и клавиш:
 * сверху поле «Поиск» и крестик (назад к буквам), посередине сетка смайликов с прокруткой вбок - разделы идут
 * подряд, заполняются по столбцам сверху вниз; снизу «АБВ» (назад к буквам), вкладки разделов и «стереть».
 * Первый раздел - история: частые смайлики слева сверху (EmojiHistory).
 */
@SuppressLint("ViewConstructor")
class EmojiPanelView(context: Context) : ViewGroup(context) {
    var onPick: ((String) -> Unit)? = null
    var onClose: (() -> Unit)? = null
    var onSearch: (() -> Unit)? = null
    var onDelete: (() -> Unit)? = null

    var theme: EmojiTheme? = null
        set(value) {
            field = value
            if (value == null) return
            setBackgroundColor(value.background)
            searchField.theme = value
            closeButton.theme = value
            tabs.theme = value
            styleChanged()
        }

    var compact = false
        set(value) {
            if (field != value) {
                field = value
                metricsChanged()
            }
        }

    /** Надпись кнопки возврата к буквам по языку клавиатуры: «АБВ» или «ABC». */
    var lettersTitle: String
        get() = tabs.lettersTitle
        set(value) {
            tabs.lettersTitle = value
        }

    private val density = resources.displayMetrics.density
    private var metrics = EmojiMetrics.make(false)
    private val searchField = EmojiSearchField(context)
    private val closeButton = EmojiRoundButton(context, R.drawable.ic_emoji_close, "Закрыть смайлики")
    private val grid = EmojiRecyclerView(context)
    private val tabs = EmojiTabBar(context)
    private val adapter = EmojiAdapter { onPick?.invoke(it) }
    private val layoutManager = GridLayoutManager(context, 5, RecyclerView.HORIZONTAL, false)

    /** Разделы сетки: 0 - история, дальше разделы каталога (EmojiSection). */
    private var sections: List<List<String>> = emptyList()

    /** Позиция первого смайлика каждого раздела в сетке; -1 - раздел пуст. */
    private var sectionStart = IntArray(0)

    /** Раздел каждой позиции сетки (промежуток - раздел перед ним). */
    private var sectionOf = IntArray(0)

    init {
        searchField.setOnClickListener { onSearch?.invoke() }
        closeButton.setOnClickListener { onClose?.invoke() }
        tabs.onLetters = { onClose?.invoke() }
        tabs.onDelete = { onDelete?.invoke() }
        tabs.onTab = { tabTapped(it) }
        layoutManager.spanSizeLookup = object : GridLayoutManager.SpanSizeLookup() {
            override fun getSpanSize(position: Int): Int =
                if (adapter.getItemViewType(position) == EmojiAdapter.GAP) layoutManager.spanCount else 1
        }
        grid.layoutManager = layoutManager
        grid.adapter = adapter
        val inset = (EmojiMetrics.SIDE_INSET * density).roundToInt()
        grid.setPadding(inset, 0, inset, 0)
        grid.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) {
                // вкладка следует за прокруткой пальцем; переход по вкладке её не трогает
                if (recyclerView.scrollState != RecyclerView.SCROLL_STATE_IDLE) selectTabAtLeftEdge()
            }
        })
        addView(searchField)
        addView(closeButton)
        addView(grid)
        addView(tabs)
        metricsChanged()
    }

    /** Панель открыта: история и разделы каталога, сетка в начале (на истории). */
    @SuppressLint("NotifyDataSetChanged")
    fun show(history: List<String>, catalog: List<List<String>>) {
        sections = listOf(history) + catalog
        val items = ArrayList<String>(2048)
        val of = ArrayList<Int>(2048)
        sectionStart = IntArray(sections.size) { -1 }
        val lastNonEmpty = sections.indexOfLast { it.isNotEmpty() }
        for ((s, list) in sections.withIndex()) {
            if (list.isEmpty()) continue
            sectionStart[s] = items.size
            for (emoji in list) {
                items.add(emoji)
                of.add(s)
            }
            // между разделами - промежуток; у пустой истории и после последнего раздела его нет
            if (s != lastNonEmpty) {
                items.add("")
                of.add(s)
            }
        }
        sectionOf = of.toIntArray()
        adapter.items = items
        adapter.notifyDataSetChanged()
        grid.stopScroll()
        layoutManager.scrollToPositionWithOffset(0, 0)
        tabs.selectedTab = if (history.isEmpty()) firstNonEmptyTab(1) else 0
    }

    /** Панель закрыта: «стереть» больше не повторяется. */
    fun stopRepeating() {
        tabs.stopRepeating()
    }

    // region Раскладка

    private fun metricsChanged() {
        metrics = EmojiMetrics.make(compact)
        searchField.textSizeDp = metrics.textSize
        tabs.metrics = metrics
        adapter.columnWidth = (metrics.columnWidth * density).roundToInt()
        adapter.gapWidth = (EmojiMetrics.SECTION_GAP * density).roundToInt()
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
        val g = gridFrame(width, height)
        if (layoutManager.spanCount != g.rows) layoutManager.spanCount = g.rows
        fun exactly(size: Int) = MeasureSpec.makeMeasureSpec(max(0, size), MeasureSpec.EXACTLY)
        val field = (metrics.fieldHeight * density).roundToInt()
        val margin = (8 * density).roundToInt()
        closeButton.measure(exactly(field), exactly(field))
        searchField.measure(exactly(width - 3 * margin - field), exactly(field))
        grid.measure(exactly(width), exactly(g.height))
        tabs.measure(exactly(width), exactly((metrics.bottomHeight * density).roundToInt()))
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val width = r - l
        val height = b - t
        val bar = (metrics.barHeight * density).roundToInt()
        val field = (metrics.fieldHeight * density).roundToInt()
        val margin = (8 * density).roundToInt()
        val fieldTop = (bar - field) / 2
        closeButton.layout(width - margin - field, fieldTop, width - margin, fieldTop + field)
        searchField.layout(margin, fieldTop, width - 2 * margin - field, fieldTop + field)
        val g = gridFrame(width, height)
        grid.layout(0, g.top, width, g.top + g.height)
        val bottom = (metrics.bottomHeight * density).roundToInt()
        tabs.layout(0, height - bottom, width, height)
    }

    private class GridFrame(val top: Int, val height: Int, val rows: Int)

    /** Сетка между верхней и нижней строками: целое число рядов высотой около 34 dp, по центру места. */
    private fun gridFrame(width: Int, height: Int): GridFrame {
        val bar = (metrics.barHeight * density).roundToInt()
        val bottom = (metrics.bottomHeight * density).roundToInt()
        val available = max(0, height - bar - bottom)
        val rows = max(3, (available / (EmojiMetrics.ROW * density)).roundToInt())
        val item = floor(available.toFloat() / rows).toInt()
        val gridHeight = item * rows
        return GridFrame(bar + (available - gridHeight) / 2, gridHeight, rows)
    }

    // endregion

    // region Вкладки

    private fun firstNonEmptyTab(from: Int): Int =
        (from until sections.size).firstOrNull { sections[it].isNotEmpty() } ?: from

    /** Вкладка выбрана: её раздел встаёт к левому краю (без анимации). */
    private fun tabTapped(tab: Int) {
        if (tab !in sections.indices) return
        grid.stopScroll()
        val start = sectionStart[tab]
        layoutManager.scrollToPositionWithOffset(if (start >= 0) start else 0, 0)
        tabs.selectedTab = if (sections[tab].isEmpty()) firstNonEmptyTab(tab) else tab
    }

    /** Прокрутка: выбрана вкладка раздела, который сейчас у левого края. */
    private fun selectTabAtLeftEdge() {
        val x = grid.paddingLeft + adapter.columnWidth / 2f
        for (i in 0 until grid.childCount) {
            val child = grid.getChildAt(i)
            if (child.left > x || child.right <= x) continue
            val position = grid.getChildAdapterPosition(child)
            if (position in sectionOf.indices) {
                tabs.selectedTab = sectionOf[position]
                return
            }
        }
    }

    // endregion

    /** Касания мимо кнопок и сетки панель забирает себе: клавиши под ней их не получают. */
    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean = true
}
