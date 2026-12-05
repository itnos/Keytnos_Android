package net.sit30.keyboard.voice

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.os.SystemClock
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.text.TextUtils
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.animation.LinearInterpolator
import androidx.core.content.ContextCompat
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import net.sit30.keyboard.keyboard.KeyboardTheme

/** Цвета голосового ввода из цветов клавиатуры (Material 3, динамическая палитра системы). */
data class VoiceTheme(
    /** Уточнено вторым проходом, ещё может поменяться. */
    val open: Int,
    /** Быстрый живой проход. */
    val tail: Int,
    /** Фраза закончена и стоит в поле. */
    val done: Int,
    val hint: Int,
    val button: Int,
    val buttonText: Int,
    /** Заливка «Паузы», пока она дослушивает. */
    val buttonFill: Int,
    /** «Готово», «Вернуть», «Голос», выделенное слово. */
    val primary: Int,
    val primaryText: Int,
    /** Вспышка исправленного слова. */
    val flash: Int,
    val stat: Int,
    val timer: Int,
    val recordDot: Int,
    val pauseDot: Int,
    val deleteBackground: Int,
    val deleteText: Int,
    val track: Int,
    val languageText: Int,
) {
    companion object {
        fun from(k: KeyboardTheme): VoiceTheme = VoiceTheme(
            open = k.keyLabel,
            tail = k.keyHint,
            done = blend(k.keyLabel, k.background, 0.18f),
            hint = k.keyHint,
            button = k.functionKey,
            buttonText = k.keyLabel,
            buttonFill = k.functionKeyPressed,
            primary = k.enterKey,
            primaryText = k.enterLabel,
            flash = KeyboardTheme.withAlpha(k.trail, 0.55f),
            stat = blend(k.keyLabel, k.background, 0.12f),
            timer = k.keyHint,
            // точка записи и «Стереть» - красные тона Material (ошибка), в тёмной теме светлее
            recordDot = if (k.dark) Color.rgb(0xF2, 0x8B, 0x82) else Color.rgb(0xD9, 0x30, 0x25),
            pauseDot = k.keyHint,
            deleteBackground = if (k.dark) Color.rgb(0x8C, 0x1D, 0x18) else Color.rgb(0xF9, 0xDE, 0xDC),
            deleteText = if (k.dark) Color.rgb(0xF9, 0xDE, 0xDC) else Color.rgb(0x41, 0x0E, 0x0B),
            track = KeyboardTheme.withAlpha(k.keyLabel, 0.12f),
            languageText = k.keyHint,
        )

        /** Цвет a, сдвинутый к b на долю f. */
        private fun blend(a: Int, b: Int, f: Float): Int = Color.rgb(
            (Color.red(a) + (Color.red(b) - Color.red(a)) * f).toInt(),
            (Color.green(a) + (Color.green(b) - Color.green(a)) * f).toInt(),
            (Color.blue(a) + (Color.blue(b) - Color.blue(a)) * f).toInt(),
        )
    }
}

/** Анимации включены в системе (иначе всё встаёт на место сразу, как «уменьшение движения» на iPhone). */
internal fun animationsEnabled(): Boolean = ValueAnimator.areAnimatorsEnabled()

private fun easeOut(t: Float): Float {
    val x = t.coerceIn(0f, 1f)
    return 1 - (1 - x) * (1 - x) * (1 - x)
}

/**
 * Крупный живой текст панели: слова по строкам, прижаты к низу, старые строки уходят вверх.
 * Каждое слово - своя плашка: новое выплывает снизу, исправленное вспыхивает, законченное светлеет,
 * нажатое выделено. Нажать можно только законченные слова (DONE, SELECTED).
 */
@SuppressLint("ViewConstructor")
class VoiceTextView(context: Context) : View(context) {
    enum class Style { TAIL, OPEN, DONE, FIXED, SELECTED }

    /** key - ключ плашки: та же плашка живёт, пока ключ тот же (слово черновика становится законченным на месте). */
    data class Item(val key: Long, val text: String, val style: Style)

    var onTap: ((Long) -> Unit)? = null

    var theme: VoiceTheme? = null
        set(value) {
            field = value
            invalidate()
        }

    /** Подсказка, пока слов нет: «Говори», «Пауза». */
    var hint: String? = null
        set(value) {
            if (field == value) return
            field = value
            invalidate()
        }

    private val density = resources.displayMetrics.density
    // размеры - в dp View: внутри apply у TextPaint своё поле density (1,0), с ним текст выходит крошечным
    private val textPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = 21 * this@VoiceTextView.density
        textAlign = Paint.Align.CENTER
    }
    private val hintPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 17 * this@VoiceTextView.density }
    private val backPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val lineHeight = 28 * density
    private val wordGap = 5.5f * density
    private val widthCache = HashMap<String, Float>()

    private class Word(var text: String, var style: Style) {
        /** Место по раскладке. */
        val frame = RectF()

        /** Откуда плашка переезжает на frame (старт - moveStart). */
        val from = RectF()
        var moveStart = -1L
        var appearStart = -1L
        var flashStart = -1L
    }

    private var items: List<Item> = emptyList()
    private val words = HashMap<Long, Word>()
    private val shown = RectF()

    /** Новые слова. flash - ключи слов, которые вспыхнут (исправлены tinyasr или заменены человеком). */
    fun set(newItems: List<Item>, flash: Set<Long> = emptySet()) {
        val animated = isAttachedToWindow && animationsEnabled()
        val now = SystemClock.uptimeMillis()
        val keys = newItems.mapTo(HashSet()) { it.key }
        words.keys.retainAll(keys)
        // где плашки видны сейчас (посреди переезда - на полпути): оттуда они поедут на новые места
        val old = HashMap<Long, RectF>()
        for ((key, word) in words) old[key] = RectF().also { displayedFrame(word, now, it) }
        val fresh = ArrayList<Word>()
        for (item in newItems) {
            val word = words[item.key] ?: Word(item.text, item.style).also {
                words[item.key] = it
                fresh.add(it)
            }
            word.text = item.text
            word.style = item.style
            if (item.key in flash && item.style != Style.SELECTED && animated) word.flashStart = now
            if (item.style == Style.SELECTED) word.flashStart = -1
        }
        items = newItems
        layoutWords()
        if (animated) {
            for ((key, word) in words) {
                if (word in fresh) {
                    word.appearStart = now
                    continue
                }
                val from = old[key] ?: continue
                if (from == word.frame || from.isEmpty) continue
                word.from.set(from)
                word.moveStart = now
            }
        }
        invalidate()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        layoutWords()
    }

    /** Строки слева направо с переносом по ширине, прижаты к низу: лишние строки уходят вверх за край. */
    private fun layoutWords() {
        val width = width.toFloat()
        if (width <= 0) return
        val lines = ArrayList<ArrayList<Pair<Word, Float>>>()
        lines.add(ArrayList())
        var x = 0f
        for (item in items) {
            val word = words[item.key] ?: continue
            val w = textWidth(item.text) + 2 * density
            if (x > 0 && x + w > width) {
                lines.add(ArrayList())
                x = 0f
            }
            lines.last().add(word to w)
            x += w + wordGap
        }
        var y = height - lines.size * lineHeight
        for (line in lines) {
            var lx = 0f
            for ((word, w) in line) {
                word.frame.set(lx, y + density, lx + w, y + lineHeight - density)
                lx += w + wordGap
            }
            y += lineHeight
        }
    }

    private fun textWidth(text: String): Float = widthCache.getOrPut(text) {
        if (widthCache.size > 500) widthCache.clear()
        ceil(textPaint.measureText(text))
    }

    /** Где плашка видна в момент now (переезд - 0,2 с с замедлением). */
    private fun displayedFrame(word: Word, now: Long, out: RectF) {
        if (word.moveStart < 0) {
            out.set(word.frame)
            return
        }
        val t = (now - word.moveStart) / 200f
        if (t >= 1) {
            word.moveStart = -1
            out.set(word.frame)
            return
        }
        val e = easeOut(t)
        out.set(
            word.from.left + (word.frame.left - word.from.left) * e,
            word.from.top + (word.frame.top - word.from.top) * e,
            word.from.right + (word.frame.right - word.from.right) * e,
            word.from.bottom + (word.frame.bottom - word.from.bottom) * e,
        )
    }

    override fun onDraw(canvas: Canvas) {
        val theme = theme ?: return
        val now = SystemClock.uptimeMillis()
        var animating = false
        for (item in items) {
            val word = words[item.key] ?: continue
            displayedFrame(word, now, shown)
            if (word.moveStart >= 0) animating = true
            var alpha = 1f
            if (word.appearStart >= 0) {
                val t = (now - word.appearStart) / 350f
                if (t >= 1) {
                    word.appearStart = -1
                } else {
                    val e = easeOut(t)
                    alpha = e
                    shown.offset(0f, 5 * density * (1 - e))
                    animating = true
                }
            }
            if (shown.bottom < 0 || shown.top > height) continue
            val radius = 5 * density
            when {
                word.style == Style.SELECTED -> {
                    backPaint.color = theme.primary
                    canvas.drawRoundRect(shown, radius, radius, backPaint)
                }
                word.flashStart >= 0 -> {
                    val t = (now - word.flashStart) / 800f
                    if (t >= 1) {
                        word.flashStart = -1
                    } else {
                        backPaint.color = theme.flash
                        backPaint.alpha = (Color.alpha(theme.flash) * (1 - easeOut(t))).toInt()
                        canvas.drawRoundRect(shown, radius, radius, backPaint)
                        animating = true
                    }
                }
            }
            textPaint.color = when (word.style) {
                Style.TAIL -> theme.tail
                Style.OPEN -> theme.open
                Style.DONE, Style.FIXED -> theme.done
                Style.SELECTED -> theme.primaryText
            }
            textPaint.alpha = (Color.alpha(textPaint.color) * alpha).toInt()
            val baseline = shown.centerY() - (textPaint.descent() + textPaint.ascent()) / 2
            canvas.drawText(word.text, shown.centerX(), baseline, textPaint)
        }
        val hint = hint
        if (items.isEmpty() && hint != null) {
            hintPaint.color = theme.hint
            val box = 24 * density
            val top = height - box - 2 * density
            val baseline = top + box / 2 - (hintPaint.descent() + hintPaint.ascent()) / 2
            val shownHint = TextUtils.ellipsize(hint, hintPaint, width - 2 * density, TextUtils.TruncateAt.END)
            canvas.drawText(shownHint, 0, shownHint.length, density, baseline, hintPaint)
        }
        if (animating) postInvalidateOnAnimation()
    }

    private var downX = 0f
    private var downY = 0f
    private val slop = ViewConfiguration.get(context).scaledTouchSlop

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = event.x
                downY = event.y
            }
            MotionEvent.ACTION_UP -> {
                if (abs(event.x - downX) > slop || abs(event.y - downY) > slop) return true
                val now = SystemClock.uptimeMillis()
                for (item in items) {
                    if (item.style != Style.DONE && item.style != Style.SELECTED) continue
                    val word = words[item.key] ?: continue
                    // плашка с запасом: слово легче попасть пальцем
                    displayedFrame(word, now, shown)
                    shown.inset(-3 * density, -3 * density)
                    if (shown.contains(event.x, event.y)) {
                        onTap?.invoke(item.key)
                        break
                    }
                }
            }
        }
        return true
    }
}

/**
 * Волна под текстом - громкость голоса за последние секунды: столбики идут волнами за голосом.
 * Раз в 60 мс появляется новый столбик с пиком громкости за этот отрезок, все столбики плавно плывут
 * (направление - FLOW) и гаснут у дальнего края. Тишина - ровная строка точек. В паузе и после «Готово» волна стоит.
 */
class VoiceWaveView(context: Context) : View(context) {
    var color: Int = Color.BLUE
        set(value) {
            field = value
            invalidate()
        }

    private val density = resources.displayMetrics.density
    private val barWidth = 3 * density
    private val gap = 3 * density
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val bar = RectF()

    /** Громкость готовых столбиков 0..1, [0] - самый новый. */
    private val levels = FloatArray(COUNT)

    /** Пик громкости текущего отрезка: до него растёт набирающийся столбик. */
    private var pending = 0f
    private var stepStarted = -1L

    /** На какую долю шага столбики уже сдвинулись (0..1). */
    private var shift = 0f

    init {
        isClickable = false
    }

    /** Новая запись: ровная строка точек. */
    fun reset() {
        levels.fill(0f)
        pending = 0f
        stepStarted = -1
        shift = 0f
        invalidate()
    }

    /**
     * Кадр. level - громкость 0..1 сейчас; live - звук идёт в запись, иначе (пауза, «Готово») волна стоит.
     * still - анимации выключены в системе: столбики сдвигаются по одному, без плавности.
     */
    fun update(level: Float, live: Boolean, timeMs: Long, still: Boolean) {
        if (!live) {
            stepStarted = -1  // после паузы отрезок начнётся заново, без скачка
            return
        }
        val value = level.coerceIn(0f, 1f)
        pending = max(pending, value)
        if (stepStarted < 0) {
            stepStarted = timeMs
            shift = 0f
            invalidate()
            return
        }
        var elapsed = timeMs - stepStarted
        if (elapsed >= STEP_MS) {
            val steps = (elapsed / STEP_MS).toInt()
            repeat(min(steps, COUNT)) {
                System.arraycopy(levels, 0, levels, 1, COUNT - 1)
                levels[0] = pending
                pending = value
            }
            stepStarted += steps * STEP_MS
            elapsed -= steps * STEP_MS
        }
        shift = if (still) 0f else elapsed.toFloat() / STEP_MS
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        val total = min(width.toFloat(), COUNT * (barWidth + gap) - gap)
        if (total <= 0) return
        val left = (width - total) / 2
        val pitch = barWidth + gap
        val maxHeight = min(38 * density, height.toFloat())
        val fade = total / 4  // последняя четверть полосы: столбики гаснут до нуля
        val cy = height / 2f
        canvas.save()
        canvas.clipRect(left, 0f, left + total, height.toFloat())
        for (i in 0..COUNT) {
            // расстояние от ближнего края, где появляются новые столбики
            val offset = (i - 1 + shift) * pitch + barWidth / 2
            val value = if (i == 0) pending else levels[i - 1]
            val h = barWidth + value * (maxHeight - barWidth)
            val x = left + if (FLOW > 0) offset else total - offset
            val alpha = ((total - offset) / fade).coerceIn(0f, 1f)
            if (alpha <= 0f) continue
            paint.color = color
            paint.alpha = (Color.alpha(color) * alpha).toInt()
            bar.set(x - barWidth / 2, cy - h / 2, x + barWidth / 2, cy + h / 2)
            canvas.drawRoundRect(bar, barWidth / 2, barWidth / 2, paint)
        }
        canvas.restore()
    }

    companion object {
        /**
         * Куда плывут столбики: -1 - новый появляется справа, старые уходят влево и гаснут у левого края, как в
         * диктофонах и других приложениях; 1 - наоборот.
         */
        const val FLOW = -1
        private const val COUNT = 48

        /** Один столбик - 60 мс звука: 48 столбиков - около 3 с. */
        private const val STEP_MS = 60L
    }
}

/**
 * Кнопка панели и строки записи: значок и надпись по центру, скруглённый фон, заливка слева для «Паузы».
 * Нажатая - полупрозрачная, выключенная - бледная.
 */
@SuppressLint("ViewConstructor")
class VoiceButton(context: Context, radiusDp: Float, textSizeDp: Float, medium: Boolean = true) : View(context) {
    var color: Int = Color.DKGRAY
        set(value) {
            field = value
            invalidate()
        }
    var textColor: Int = Color.WHITE
        set(value) {
            field = value
            invalidate()
        }
    var fillColor: Int = Color.GRAY
        set(value) {
            field = value
            invalidate()
        }

    /** Круглая кнопка: радиус - половина высоты. */
    var round = false

    private val density = resources.displayMetrics.density
    private val radius = radiusDp * density
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val textPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = textSizeDp * this@VoiceButton.density  // не поле density у TextPaint
        typeface = if (medium) Typeface.create("sans-serif-medium", Typeface.NORMAL) else Typeface.DEFAULT
    }
    private var title: String? = null
    private var iconRes = 0
    private var icon: Drawable? = null
    private val rect = RectF()
    private var fill = 0f
    private var fillAnimator: ValueAnimator? = null

    init {
        isClickable = true
        isFocusable = false
    }

    fun set(title: String?, iconRes: Int?) {
        this.title = title
        contentDescription = title
        val res = iconRes ?: 0
        if (res != this.iconRes) {
            this.iconRes = res
            icon = if (res != 0) ContextCompat.getDrawable(context, res)?.mutate() else null
        }
        invalidate()
    }

    /** Заливка слева направо за durationMs («Пауза» дослушивает секунду); null - убрать. */
    fun runFill(durationMs: Long?) {
        fillAnimator?.cancel()
        fillAnimator = null
        fill = 0f
        if (durationMs != null) {
            fillAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
                duration = durationMs
                interpolator = LinearInterpolator()
                addUpdateListener {
                    fill = it.animatedValue as Float
                    invalidate()
                }
                start()
            }
        }
        invalidate()
    }

    override fun setEnabled(enabled: Boolean) {
        super.setEnabled(enabled)
        updateAlpha()
    }

    override fun drawableStateChanged() {
        super.drawableStateChanged()
        updateAlpha()
    }

    private fun updateAlpha() {
        alpha = if (!isEnabled) 0.35f else if (isPressed) 0.6f else 1f
    }

    override fun onDraw(canvas: Canvas) {
        rect.set(0f, 0f, width.toFloat(), height.toFloat())
        val r = if (round) height / 2f else radius
        if (Color.alpha(color) > 0) {
            paint.color = color
            canvas.drawRoundRect(rect, r, r, paint)
        }
        if (fill > 0f) {
            canvas.save()
            canvas.clipRect(0f, 0f, width * fill, height.toFloat())
            paint.color = fillColor
            canvas.drawRoundRect(rect, r, r, paint)
            canvas.restore()
        }
        // значок и надпись по центру, надпись с многоточием, если не влезает
        val iconSize = 18 * density
        val spacing = 6 * density
        val pad = 6 * density
        val icon = icon
        val title = title
        val hasIcon = icon != null
        val available = width - 2 * pad - if (hasIcon && title != null) iconSize + spacing else if (hasIcon) iconSize else 0f
        textPaint.color = textColor
        val shownTitle = title?.let { TextUtils.ellipsize(it, textPaint, max(0f, available), TextUtils.TruncateAt.END).toString() }
        val textWidth = shownTitle?.let { textPaint.measureText(it) } ?: 0f
        val content = (if (hasIcon) iconSize else 0f) + (if (hasIcon && shownTitle != null) spacing else 0f) + textWidth
        var x = (width - content) / 2
        if (icon != null) {
            icon.setTint(textColor)
            val top = (height - iconSize) / 2
            icon.setBounds(x.toInt(), top.toInt(), (x + iconSize).toInt(), (top + iconSize).toInt())
            icon.draw(canvas)
            x += iconSize + spacing
        }
        if (shownTitle != null) {
            val baseline = height / 2f - (textPaint.descent() + textPaint.ascent()) / 2
            canvas.drawText(shownTitle, x, baseline, textPaint)
        }
    }
}

/**
 * Надпись строки записи: одна или две строки, длинная сначала мельче (до minScale), потом с многоточием.
 */
@SuppressLint("ViewConstructor")
class VoiceLabel(context: Context, private val sizeDp: Float, private val maxLines: Int = 1) : View(context) {
    var text: String = ""
        set(value) {
            if (field == value) return
            field = value
            layout = null
            invalidate()
        }
    var color: Int = Color.BLACK
        set(value) {
            if (field == value) return
            field = value
            layout = null
            invalidate()
        }
    var alignment: Layout.Alignment = Layout.Alignment.ALIGN_NORMAL
    var minScale = 1f
    var monospacedDigits = false

    private val density = resources.displayMetrics.density
    private val paint = TextPaint(Paint.ANTI_ALIAS_FLAG)
    private var layout: StaticLayout? = null
    private var layoutWidth = 0

    private fun makeLayout(width: Int): StaticLayout {
        paint.color = color
        paint.textSize = sizeDp * density
        if (monospacedDigits) paint.fontFeatureSettings = "tnum"
        // мельче, пока не влезет (до minScale)
        if (minScale < 1f) {
            val lines = maxLines.toFloat()
            val full = paint.measureText(text)
            if (full > width * lines) paint.textSize = max(sizeDp * density * minScale, paint.textSize * width * lines / full)
        }
        return StaticLayout.Builder.obtain(text, 0, text.length, paint, max(1, width))
            .setAlignment(alignment)
            .setMaxLines(maxLines)
            .setEllipsize(TextUtils.TruncateAt.END)
            .setIncludePad(false)
            .build()
    }

    override fun onDraw(canvas: Canvas) {
        if (text.isEmpty() || width <= 0) return
        val layout = layout?.takeIf { layoutWidth == width } ?: makeLayout(width).also {
            layout = it
            layoutWidth = width
        }
        canvas.save()
        canvas.translate(0f, (height - layout.height) / 2f)
        layout.draw(canvas)
        canvas.restore()
    }
}
