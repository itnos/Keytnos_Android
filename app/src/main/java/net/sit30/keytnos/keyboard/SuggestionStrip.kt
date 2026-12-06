package net.sit30.keytnos.keyboard

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.text.TextPaint
import android.text.TextUtils
import android.view.MotionEvent
import android.view.View
import androidx.core.content.ContextCompat
import kotlin.math.abs
import kotlin.math.min
import net.sit30.keytnos.R
import net.sit30.keytnos.input.Suggestion

/**
 * Строка подсказок над клавишами, три места (SuggestionBar на iOS).
 * После свайпа: в середине вставленное слово (выделено), по бокам два варианта; вариант заменяет слово.
 * При наборе нажатиями: слева набранное в кавычках, в середине лучший вариант, справа следующий;
 * нажатый вариант встаёт вместо набранного, за ним пробел.
 * Долгое нажатие на вариант - вопрос «Забыть …» для слов личной базы.
 * Справа значок смайлика - панель смайликов; слева столько же места пусто, чтобы средний вариант стоял
 * посередине клавиатуры.
 * Нижнюю полоску строки забирает KeyboardView (оттуда может начаться свайп) и передаёт сюда её нажатия:
 * slotIndexAt, setSlotHighlighted, release, longPress; значок смайлика там - место EMOJI_SLOT.
 */
class SuggestionStrip(context: Context) : View(context) {
    var onSelect: ((String) -> Unit)? = null

    /** Долгое нажатие на вариант. */
    var onLongPress: ((String) -> Unit)? = null

    /** Нажат значок смайлика. */
    var onEmoji: (() -> Unit)? = null

    /** Варианты в строке сменились (пустая строка или нет - isEmpty). */
    var onContentChange: (() -> Unit)? = null

    /** Показывать значок смайлика (есть панель смайликов). */
    var emojiVisible = false
        set(value) {
            field = value
            invalidate()
        }

    var theme: KeyboardTheme? = null
        set(value) {
            field = value
            invalidate()
        }

    private val density = resources.displayMetrics.density
    private var slots: Array<Suggestion?> = arrayOfNulls(3)

    /** Вопрос вместо вариантов: что было в строке до него и действие середины. */
    private var prompt: Pair<List<Suggestion?>, () -> Unit>? = null
    private var noteShowing = false
    private val noteTimer = Runnable { show(emptyList()) }
    private val highlighted = BooleanArray(4)

    private val textPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER }
    private val regular = Typeface.DEFAULT
    private val medium = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    private val separatorPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val pressedPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val emojiIcon: Drawable = ContextCompat.getDrawable(context, R.drawable.ic_emoji)!!.mutate()

    // своё касание строки (не нижняя полоска: та приходит из KeyboardView)
    private var touchSlot: Int? = null
    private var touchLongPressed = false
    private var touchDownX = 0f
    private var touchDownY = 0f
    private val longPressRunnable = Runnable {
        val slot = touchSlot ?: return@Runnable
        touchLongPressed = true
        setSlotHighlighted(slot, false)
        longPress(slot)
    }

    /** Ширина значка смайлика и пустого места слева: квадрат по высоте строки, не больше 48 dp. */
    private val side: Float get() = min(height.toFloat(), 48 * density)

    /** Три места: слева, в середине (выделено), справа; пустой список - пустая строка. */
    fun show(newSlots: List<Suggestion?>) {
        prompt = null
        removeCallbacks(noteTimer)
        noteShowing = false
        render(newSlots)
    }

    /** Вопрос вместо вариантов: слева «Отмена» (варианты возвращаются), в середине действие. */
    fun showPrompt(title: String, action: () -> Unit) {
        val saved = slots.toList()
        show(listOf(Suggestion("Отмена"), Suggestion(title), null))
        prompt = saved to action
    }

    /** Предложение в середине строки (добавить слово в мои слова): нажатие выполняет его, новые варианты убирают. */
    fun showOffer(title: String, action: () -> Unit) {
        show(listOf(null, Suggestion(title), null))
        prompt = emptyList<Suggestion?>() to action
    }

    /** В строке ничего нет (варианты не пришли, вопроса нет). */
    val isEmpty: Boolean get() = slots.all { it == null }

    /** Короткая надпись в середине строки; через 1,5 с строка пустеет, если её не заняли новые варианты. */
    fun showNote(text: String) {
        show(listOf(null, Suggestion(text, isCurrent = true), null))
        noteShowing = true
        postDelayed(noteTimer, NOTE_MS)
    }

    private fun render(newSlots: List<Suggestion?>) {
        slots = Array(3) { newSlots.getOrNull(it) }
        highlighted.fill(false)
        invalidate()
        onContentChange?.invoke()
    }

    // region Нажатия

    /** Место под точкой x (в координатах строки), если оно показано; над значком смайлика - EMOJI_SLOT. */
    fun slotIndexAt(x: Float): Int? {
        if (emojiVisible && x >= width - side - 4 * density) return EMOJI_SLOT
        for (i in 0 until 3) {
            if (slots[i] == null) continue
            val frame = slotFrame(i)
            if (x >= frame.left - 4 * density && x <= frame.right + 4 * density) return i
        }
        return null
    }

    fun setSlotHighlighted(index: Int, on: Boolean) {
        if (index !in highlighted.indices || highlighted[index] == on) return
        highlighted[index] = on
        invalidate()
    }

    /**
     * Палец поднят после касания места index (точка в координатах строки). Вариант выбирается, только
     * если палец поднят на самой строке над ним (с запасом 10 dp по высоте).
     */
    fun release(index: Int, x: Float, y: Float) {
        if (y < -10 * density || y > height + 10 * density) return
        if (index == EMOJI_SLOT) {
            if (emojiVisible && x >= width - side - 4 * density) onEmoji?.invoke()
            return
        }
        if (slots.getOrNull(index) == null) return
        val frame = slotFrame(index)
        if (x < frame.left - 4 * density || x > frame.right + 4 * density) return
        tapped(index)
    }

    /** Долгое нажатие на место index; значок смайлика и долгим нажатием открывает панель. */
    fun longPress(index: Int) {
        if (index == EMOJI_SLOT) {
            onEmoji?.invoke()
            return
        }
        if (prompt != null || noteShowing) return
        val slot = slots.getOrNull(index) ?: return
        onLongPress?.invoke(slot.text)
    }

    private fun tapped(index: Int) {
        prompt?.let { (saved, action) ->
            if (index == CENTER) action() else show(saved)
            return
        }
        val slot = slots[index] ?: return
        if (slot.isCurrent) return
        onSelect?.invoke(slot.text)
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                touchDownX = event.x
                touchDownY = event.y
                touchLongPressed = false
                touchSlot = slotIndexAt(event.x)?.also {
                    setSlotHighlighted(it, true)
                    postDelayed(longPressRunnable, LONG_PRESS_MS)
                }
            }
            MotionEvent.ACTION_MOVE -> {
                val slot = touchSlot ?: return true
                if (abs(event.x - touchDownX) > 12 * density || abs(event.y - touchDownY) > 12 * density) {
                    removeCallbacks(longPressRunnable)
                }
                val inside = event.y >= -10 * density && event.y <= height + 10 * density && slotIndexAt(event.x) == slot
                setSlotHighlighted(slot, inside && !touchLongPressed)
            }
            MotionEvent.ACTION_UP -> {
                removeCallbacks(longPressRunnable)
                val slot = touchSlot
                touchSlot = null
                if (slot != null) {
                    setSlotHighlighted(slot, false)
                    if (!touchLongPressed) release(slot, event.x, event.y)
                }
            }
            MotionEvent.ACTION_CANCEL -> {
                removeCallbacks(longPressRunnable)
                touchSlot?.let { setSlotHighlighted(it, false) }
                touchSlot = null
            }
        }
        return true
    }

    // endregion

    // region Рисование

    /** Рамка места index: три равных места между пустым местом слева и значком справа. */
    private fun slotFrame(index: Int): RectF {
        val s = side
        // одна надпись в середине (предложение, заметка) - на всю ширину между краями, чтобы не обрезалась
        if (index == CENTER && slots[0] == null && slots[2] == null) return RectF(s, 0f, width - s, height.toFloat())
        val w = (width - 2 * s) / 3
        return RectF(s + index * w, 0f, s + (index + 1) * w, height.toFloat())
    }

    override fun onDraw(canvas: Canvas) {
        val theme = theme ?: return
        val s = side
        // нажатые места
        pressedPaint.color = theme.suggestionPressed
        for (i in 0 until 3) {
            if (!highlighted[i] || slots[i] == null) continue
            val frame = slotFrame(i).apply { inset(4 * density, 4 * density) }
            canvas.drawRoundRect(frame, 10 * density, 10 * density, pressedPaint)
        }
        if (emojiVisible && highlighted[EMOJI_SLOT]) {
            val r = min(s, height.toFloat()) * 0.4f
            canvas.drawCircle(width - s / 2, height / 2f, r, pressedPaint)
        }
        // надписи
        for (i in 0 until 3) {
            val slot = slots[i] ?: continue
            val frame = slotFrame(i)
            val text = if (slot.quoted) "«${slot.text}»" else slot.text
            drawLabel(canvas, text, frame, if (i == CENTER) medium else regular, theme.suggestionText)
        }
        // разделители между соседними показанными местами
        separatorPaint.color = theme.separator
        separatorPaint.strokeWidth = density
        val sepTop = height * 0.3f
        val sepBottom = height * 0.7f
        val w = (width - 2 * s) / 3
        if (slots[0] != null && slots[1] != null) canvas.drawLine(s + w, sepTop, s + w, sepBottom, separatorPaint)
        if (slots[1] != null && slots[2] != null) canvas.drawLine(s + 2 * w, sepTop, s + 2 * w, sepBottom, separatorPaint)
        // значок смайлика справа
        if (emojiVisible) {
            val size = (24 * density).toInt()
            val left = (width - s / 2 - size / 2f).toInt()
            val top = (height / 2f - size / 2f).toInt()
            emojiIcon.setTint(theme.suggestionText)
            emojiIcon.setBounds(left, top, left + size, top + size)
            emojiIcon.draw(canvas)
        }
    }

    /** Надпись по центру места: длинная (email) мельче, до половины размера, потом с многоточием. */
    private fun drawLabel(canvas: Canvas, text: String, frame: RectF, typeface: Typeface, color: Int) {
        val maxWidth = frame.width() - 12 * density
        textPaint.typeface = typeface
        textPaint.color = color
        var size = 17 * density
        textPaint.textSize = size
        val full = textPaint.measureText(text)
        if (full > maxWidth) {
            size = (size * maxWidth / full).coerceAtLeast(size * 0.5f)
            textPaint.textSize = size
        }
        val shown = TextUtils.ellipsize(text, textPaint, maxWidth, TextUtils.TruncateAt.END).toString()
        val y = frame.centerY() - (textPaint.descent() + textPaint.ascent()) / 2
        canvas.drawText(shown, frame.centerX(), y, textPaint)
    }

    // endregion

    companion object {
        /** Номер значка смайлика для slotIndexAt, setSlotHighlighted, release. */
        const val EMOJI_SLOT = 3
        private const val CENTER = 1
        private const val NOTE_MS = 1500L
        private const val LONG_PRESS_MS = 500L
    }
}
