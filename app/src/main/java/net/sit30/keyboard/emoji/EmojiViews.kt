package net.sit30.keyboard.emoji

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.text.TextPaint
import android.text.TextUtils
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.RecyclerView
import kotlin.math.min
import kotlin.math.roundToInt
import net.sit30.keyboard.R
import net.sit30.keyboard.keyboard.KeyboardTheme

/**
 * Цвета панели смайликов - из темы клавиатуры (Material 3, динамическая палитра на Android 12+):
 * фон - фон клавиатуры, поле поиска - цвет буквенной клавиши, круги под крестиком и выбранной вкладкой -
 * цвет служебной клавиши, подсказки и невыбранные вкладки - цвет второстепенных надписей.
 */
data class EmojiTheme(
    val background: Int,
    val field: Int,
    val fieldText: Int,
    val text: Int,
    val closeBackground: Int,
    val selected: Int,
    val icon: Int,
    val pressed: Int,
    val caret: Int,
) {
    companion object {
        fun from(theme: KeyboardTheme) = EmojiTheme(
            background = theme.background,
            field = theme.letterKey,
            fieldText = theme.keyHint,
            text = theme.keyLabel,
            closeBackground = theme.functionKey,
            selected = theme.functionKey,
            icon = theme.keyHint,
            pressed = theme.suggestionPressed,
            caret = theme.enterKey,
        )
    }
}

/** Размеры панели в dp: портрет (панель 264 dp) и альбомная ориентация (200 dp). */
class EmojiMetrics private constructor(
    /** Верхняя строка панели: поле поиска и крестик. */
    val barHeight: Float,
    val fieldHeight: Float,
    /** Нижняя строка: «АБВ», вкладки, «стереть». */
    val bottomHeight: Float,
    val columnWidth: Float,
    /** Размер шрифта смайлика в сетке. */
    val emojiSize: Float,
    /** Круг под выбранной вкладкой. */
    val circle: Float,
    val textSize: Float,
    /** Строка поля в поиске над клавишами и ряд найденного под ней. */
    val searchFieldRow: Float,
    val searchResults: Float,
) {
    companion object {
        /** Промежуток между разделами в сетке. */
        const val SECTION_GAP = 22f

        /** Отступ сетки от краёв. */
        const val SIDE_INSET = 4f

        /** Ширина «АБВ» и «стереть» по краям нижней строки. */
        const val BOTTOM_SIDE = 52f

        /** Желаемая высота ряда сетки: рядов столько, чтобы они были около неё. */
        const val ROW = 34f

        fun make(compact: Boolean): EmojiMetrics = if (compact) {
            EmojiMetrics(
                barHeight = 40f, fieldHeight = 30f, bottomHeight = 36f, columnWidth = 42f, emojiSize = 22f,
                circle = 28f, textSize = 15f, searchFieldRow = 38f, searchResults = 40f,
            )
        } else {
            EmojiMetrics(
                barHeight = 48f, fieldHeight = 36f, bottomHeight = 44f, columnWidth = 44f, emojiSize = 25f,
                circle = 32f, textSize = 16f, searchFieldRow = 46f, searchResults = 48f,
            )
        }
    }
}

/** Общая кисть смайликов сетки: размер шрифта и сдвиг до базовой линии, чтобы смайлик стоял по центру ячейки. */
internal class EmojiCellStyle(density: Float, emojiSizeDp: Float, val pressed: Int) {
    val paint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        textSize = emojiSizeDp * density
    }

    /** От середины ячейки до базовой линии: по рамке 😀 (у всех смайликов шрифта одна и та же). */
    val baseline: Float = Rect().let {
        paint.getTextBounds(SAMPLE, 0, SAMPLE.length, it)
        -(it.top + it.bottom) / 2f
    }

    val radius = 8 * density

    private companion object {
        const val SAMPLE = "😀"
    }
}

/**
 * Ячейка сетки: смайлик по центру, при касании - скруглённая подложка. Подложка появляется сразу,
 * без обычной задержки View в прокручиваемом месте (как на iOS); началась прокрутка - сетка отменяет касание.
 */
@SuppressLint("ViewConstructor")
internal class EmojiCellView(context: Context) : View(context) {
    var emoji = ""
        set(value) {
            field = value
            contentDescription = value
            invalidate()
        }
    var style: EmojiCellStyle? = null
    private val highlight = Paint(Paint.ANTI_ALIAS_FLAG)
    private val box = RectF()

    /** Палец на ячейке. */
    private var touched = false
        set(value) {
            if (field != value) {
                field = value
                invalidate()
            }
        }

    init {
        isClickable = true
        isSoundEffectsEnabled = false
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> touched = true
            MotionEvent.ACTION_MOVE -> if (event.x < 0 || event.y < 0 || event.x > width || event.y > height) touched = false
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> touched = false
        }
        return super.onTouchEvent(event)  // нажатие (onClick) - обычное, View само отличает его от прокрутки
    }

    override fun drawableStateChanged() {
        super.drawableStateChanged()
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        val style = style ?: return
        val cx = width / 2f
        val cy = height / 2f
        if (touched || isPressed) {
            val d = min(width, height) - 2 * resources.displayMetrics.density
            box.set(cx - d / 2, cy - d / 2, cx + d / 2, cy + d / 2)
            highlight.color = style.pressed
            canvas.drawRoundRect(box, style.radius, style.radius, highlight)
        }
        canvas.drawText(emoji, cx, cy + style.baseline, style.paint)
    }
}

/**
 * Смайлики в сетку или ряд: строка "" - промежуток между разделами (во весь столбец сетки).
 * Ячейки сами рисуют смайлик (EmojiCellView), нажатие - onPick.
 */
internal class EmojiAdapter(private val onPick: (String) -> Unit) : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
    var items: List<String> = emptyList()
    var style: EmojiCellStyle? = null
    var columnWidth = 0
    var gapWidth = 0

    private class Holder(view: View) : RecyclerView.ViewHolder(view)

    override fun getItemCount(): Int = items.size

    override fun getItemViewType(position: Int): Int = if (items[position].isEmpty()) GAP else CELL

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
        val view = if (viewType == GAP) View(parent.context) else EmojiCellView(parent.context).apply {
            setOnClickListener { if (emoji.isNotEmpty()) onPick(emoji) }
        }
        view.layoutParams = RecyclerView.LayoutParams(if (viewType == GAP) gapWidth else columnWidth, ViewGroup.LayoutParams.MATCH_PARENT)
        return Holder(view)
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        val view = holder.itemView
        val width = if (view is EmojiCellView) columnWidth else gapWidth
        if (view.layoutParams.width != width) view.layoutParams = RecyclerView.LayoutParams(width, ViewGroup.LayoutParams.MATCH_PARENT)
        if (view is EmojiCellView) {
            view.style = style
            view.emoji = items[position]
        }
    }

    companion object {
        const val CELL = 0
        const val GAP = 1
    }
}

/** Сетка и ряд смайликов: подложка под смайликом - сразу при касании, без задержки на случай прокрутки. */
internal class EmojiRecyclerView(context: Context) : RecyclerView(context) {
    init {
        overScrollMode = OVER_SCROLL_IF_CONTENT_SCROLLS
        isHorizontalScrollBarEnabled = false
        clipToPadding = false
        itemAnimator = null
        // смайлики одного вида: держать больше готовых ячеек на быструю прокрутку
        recycledViewPool.setMaxRecycledViews(EmojiAdapter.CELL, 80)
    }

    override fun shouldDelayChildPressedState(): Boolean = false
}

/**
 * Поле поиска смайликов: лупа и запрос (пустой - «Поиск» цветом подсказки); в поиске за текстом мигает курсор.
 * Само поле текст не принимает: запрос набирают клавиши клавиатуры (EmojiController). Длинный запрос
 * обрезается слева - видно конец, где курсор.
 */
internal class EmojiSearchField(context: Context) : View(context) {
    var text = ""
        set(value) {
            if (field != value) {
                field = value
                invalidate()
            }
        }
    var placeholder = "Поиск"
    var editing = false
        set(value) {
            if (field != value) {
                field = value
                caretVisible = true
                restartBlink()
                invalidate()
            }
        }
    var theme: EmojiTheme? = null
        set(value) {
            field = value
            invalidate()
        }
    var textSizeDp = 16f
        set(value) {
            field = value
            invalidate()
        }

    private val density = resources.displayMetrics.density
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val textPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Typeface.DEFAULT }
    private val icon: Drawable = ContextCompat.getDrawable(context, R.drawable.ic_key_search)!!.mutate()
    private val pill = RectF()
    private var caretVisible = true
    private val blink = object : Runnable {
        override fun run() {
            caretVisible = !caretVisible
            invalidate()
            postDelayed(this, BLINK_MS)
        }
    }

    init {
        isSoundEffectsEnabled = false
        contentDescription = "Поиск смайликов"
    }

    private fun restartBlink() {
        removeCallbacks(blink)
        if (editing && isAttachedToWindow) postDelayed(blink, BLINK_MS)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        restartBlink()
    }

    override fun onDetachedFromWindow() {
        removeCallbacks(blink)
        super.onDetachedFromWindow()
    }

    override fun drawableStateChanged() {
        super.drawableStateChanged()
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        val theme = theme ?: return
        val h = height.toFloat()
        val alpha = if (isPressed) 0.7f else 1f
        pill.set(0f, 0f, width.toFloat(), h)
        fill.color = theme.field
        fill.alpha = (255 * alpha).roundToInt()
        canvas.drawRoundRect(pill, h / 2, h / 2, fill)
        // лупа
        val iconSize = (min(h * 0.6f, 22 * density)).roundToInt()
        val iconLeft = (10 * density).roundToInt()
        val iconTop = ((h - iconSize) / 2).roundToInt()
        icon.setTint(theme.fieldText)
        icon.alpha = (255 * alpha).roundToInt()
        icon.setBounds(iconLeft, iconTop, iconLeft + iconSize, iconTop + iconSize)
        icon.draw(canvas)
        // запрос или «Поиск»
        val x = iconLeft + iconSize + 6 * density
        val available = (width - x - 14 * density).coerceAtLeast(0f)
        textPaint.textSize = textSizeDp * density
        textPaint.color = if (text.isEmpty()) theme.fieldText else theme.text
        textPaint.alpha = (textPaint.alpha * alpha).roundToInt()
        val shown = TextUtils.ellipsize(text.ifEmpty { placeholder }, textPaint, available, TextUtils.TruncateAt.START).toString()
        val baseline = h / 2 - (textPaint.descent() + textPaint.ascent()) / 2
        canvas.drawText(shown, x, baseline, textPaint)
        // мигающий курсор
        if (editing && caretVisible) {
            val caretX = if (text.isEmpty()) x else x + textPaint.measureText(shown) + density
            val caretHeight = textPaint.textSize * 1.25f
            fill.color = theme.caret
            canvas.drawRect(caretX, (h - caretHeight) / 2, caretX + 2 * density, (h + caretHeight) / 2, fill)
        }
    }

    private companion object {
        const val BLINK_MS = 500L
    }
}

/** Круглая кнопка со значком: крестик панели и поиска. */
@SuppressLint("ViewConstructor")
internal class EmojiRoundButton(context: Context, iconRes: Int, description: String) : View(context) {
    var theme: EmojiTheme? = null
        set(value) {
            field = value
            invalidate()
        }
    private val icon: Drawable = ContextCompat.getDrawable(context, iconRes)!!.mutate()
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)

    init {
        isSoundEffectsEnabled = false
        contentDescription = description
    }

    override fun drawableStateChanged() {
        super.drawableStateChanged()
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        val theme = theme ?: return
        val d = min(width, height).toFloat()
        val cx = width / 2f
        val cy = height / 2f
        fill.color = theme.closeBackground
        if (isPressed) fill.alpha = 150
        canvas.drawCircle(cx, cy, d / 2, fill)
        val size = (d * 0.55f).roundToInt()
        val left = (cx - size / 2f).roundToInt()
        val top = (cy - size / 2f).roundToInt()
        icon.setTint(theme.text)
        icon.setBounds(left, top, left + size, top + size)
        icon.draw(canvas)
    }
}

/**
 * Нижняя строка панели: «АБВ» (назад к буквам), вкладки (недавние и разделы) и «стереть».
 * Выбранная вкладка - на круге. «Стереть» стирает сразу при касании, держать - повтор, как у клавиши:
 * с 0,45 с каждые 0,08 с.
 */
internal class EmojiTabBar(context: Context) : View(context) {
    var onLetters: (() -> Unit)? = null
    var onTab: ((Int) -> Unit)? = null
    var onDelete: (() -> Unit)? = null

    var lettersTitle = "АБВ"
        set(value) {
            field = value
            invalidate()
        }
    var theme: EmojiTheme? = null
        set(value) {
            field = value
            invalidate()
        }
    var metrics = EmojiMetrics.make(false)
        set(value) {
            field = value
            invalidate()
        }
    var selectedTab = 0
        set(value) {
            if (field != value) {
                field = value
                invalidate()
            }
        }

    private val density = resources.displayMetrics.density
    private val tabIcons: List<Drawable> = TAB_ICONS.map { ContextCompat.getDrawable(context, it)!!.mutate() }
    private val backspace: Drawable = ContextCompat.getDrawable(context, R.drawable.ic_key_backspace)!!.mutate()
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val textPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    }

    /** Что под пальцем: LETTERS, BACKSPACE или номер вкладки; null - ничего. */
    private var pressed: Int? = null
    private var pointerId = -1
    private var repeat: Runnable? = null

    private val side: Float get() = EmojiMetrics.BOTTOM_SIDE * density
    private val tabWidth: Float get() = (width - 2 * side) / tabIcons.size

    private fun frame(element: Int): RectF = when (element) {
        LETTERS -> RectF(0f, 0f, side, height.toFloat())
        BACKSPACE -> RectF(width - side, 0f, width.toFloat(), height.toFloat())
        else -> RectF(side + element * tabWidth, 0f, side + (element + 1) * tabWidth, height.toFloat())
    }

    private fun elementAt(x: Float): Int = when {
        x < side -> LETTERS
        x >= width - side -> BACKSPACE
        else -> ((x - side) / tabWidth).toInt().coerceIn(0, tabIcons.size - 1)
    }

    /** Панель закрыта: «стереть» больше не повторяется. */
    fun stopRepeating() {
        repeat?.let { removeCallbacks(it) }
        repeat = null
    }

    private fun startDelete() {
        onDelete?.invoke()
        stopRepeating()
        val r = object : Runnable {
            override fun run() {
                onDelete?.invoke()
                postDelayed(this, REPEAT_INTERVAL_MS)
            }
        }
        repeat = r
        postDelayed(r, REPEAT_DELAY_MS)
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                pointerId = event.getPointerId(0)
                val element = elementAt(event.x)
                pressed = element
                if (element == BACKSPACE) startDelete()
                invalidate()
            }
            MotionEvent.ACTION_MOVE -> {
                val element = pressed ?: return true
                val i = event.findPointerIndex(pointerId)
                if (i < 0) return true
                // палец ушёл с кнопки дальше чем на половину её размера: нажатие отменяется, повтор - тоже
                val f = frame(element)
                val area = RectF(f.left - f.width() / 2, f.top - f.height() / 2, f.right + f.width() / 2, f.bottom + f.height() / 2)
                if (!area.contains(event.getX(i), event.getY(i))) {
                    pressed = null
                    stopRepeating()
                    invalidate()
                }
            }
            MotionEvent.ACTION_UP -> release()
            // поднят палец, который нажал кнопку, а другой ещё на экране: нажатие кончилось
            MotionEvent.ACTION_POINTER_UP -> if (event.getPointerId(event.actionIndex) == pointerId) release()
            MotionEvent.ACTION_CANCEL -> {
                pressed = null
                stopRepeating()
                invalidate()
            }
        }
        return true
    }

    /** Палец поднят: «АБВ» и вкладка срабатывают, если палец не уходил с них; «стереть» перестаёт повторять. */
    private fun release() {
        val element = pressed
        pressed = null
        stopRepeating()
        invalidate()
        when (element) {
            null, BACKSPACE -> Unit
            LETTERS -> onLetters?.invoke()
            else -> onTab?.invoke(element)
        }
    }

    override fun onDetachedFromWindow() {
        stopRepeating()
        pressed = null
        super.onDetachedFromWindow()
    }

    override fun onDraw(canvas: Canvas) {
        val theme = theme ?: return
        val m = metrics
        val cy = height / 2f
        val circle = m.circle * density
        // подложка нажатого
        pressed?.let { element ->
            fill.color = theme.pressed
            val f = frame(element)
            if (element == LETTERS || element == BACKSPACE) {
                val r = RectF(f.centerX() - side * 0.4f, cy - circle / 2, f.centerX() + side * 0.4f, cy + circle / 2)
                canvas.drawRoundRect(r, circle / 2, circle / 2, fill)
            } else if (element != selectedTab) {
                canvas.drawCircle(f.centerX(), cy, circle / 2, fill)
            }
        }
        // круг под выбранной вкладкой
        val selectedFrame = frame(selectedTab)
        fill.color = theme.selected
        canvas.drawCircle(selectedFrame.centerX(), cy, circle / 2, fill)
        // «АБВ»
        textPaint.textSize = m.textSize * density
        textPaint.color = theme.text
        val letters = frame(LETTERS)
        canvas.drawText(lettersTitle, letters.centerX(), cy - (textPaint.descent() + textPaint.ascent()) / 2, textPaint)
        // вкладки
        val iconSize = ((if (circle < 30 * density) 18 else 20) * density).roundToInt()
        for ((i, icon) in tabIcons.withIndex()) {
            val f = frame(i)
            val left = (f.centerX() - iconSize / 2f).roundToInt()
            val top = (cy - iconSize / 2f).roundToInt()
            icon.setTint(if (i == selectedTab) theme.text else theme.icon)
            icon.setBounds(left, top, left + iconSize, top + iconSize)
            icon.draw(canvas)
        }
        // «стереть»
        val back = frame(BACKSPACE)
        val backSize = (22 * density).roundToInt()
        val left = (back.centerX() - backSize / 2f).roundToInt()
        val top = (cy - backSize / 2f).roundToInt()
        backspace.setTint(theme.text)
        backspace.setBounds(left, top, left + backSize, top + backSize)
        backspace.draw(canvas)
    }

    companion object {
        const val LETTERS = -1
        const val BACKSPACE = -2
        private const val REPEAT_DELAY_MS = 450L
        private const val REPEAT_INTERVAL_MS = 80L

        /** Значки вкладок: недавние (часы) и разделы EmojiSection по порядку (Material Icons). */
        val TAB_ICONS = listOf(
            R.drawable.ic_emoji_tab_recent,
            R.drawable.ic_emoji_tab_smileys,
            R.drawable.ic_emoji_tab_animals,
            R.drawable.ic_emoji_tab_food,
            R.drawable.ic_emoji_tab_activity,
            R.drawable.ic_emoji_tab_travel,
            R.drawable.ic_emoji_tab_objects,
            R.drawable.ic_emoji_tab_symbols,
            R.drawable.ic_emoji_tab_flags,
        )
    }
}
