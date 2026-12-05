package net.sit30.keyboard.voice

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.text.Layout
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import kotlin.math.max
import kotlin.math.min
import net.sit30.keyboard.R

/**
 * Панель голоса на месте клавиш (вариант Б, как на iPhone): крупный живой текст, волна, три кнопки -
 * «Пауза»/«Дальше», язык или «Клавиши», «Готово». Касания мимо кнопок и слов клавишам под панелью не уходят.
 */
@SuppressLint("ViewConstructor")
class VoicePanelView(context: Context) : ViewGroup(context) {
    val text = VoiceTextView(context)
    val wave = VoiceWaveView(context)
    val pauseButton = VoiceButton(context, 12f, 15f)
    val middleButton = VoiceButton(context, 12f, 15f)
    val doneButton = VoiceButton(context, 12f, 15f)

    /** Средняя кнопка: название языка без фона (во время записи) или «Клавиши» (в паузе). */
    var middleIsLanguage = true
        set(value) {
            if (field == value) return
            field = value
            applyTheme()
        }

    var theme: VoiceTheme? = null
        set(value) {
            field = value
            applyTheme()
        }

    /** Альбомная ориентация: волна и кнопки ниже. */
    var compact = false
        set(value) {
            if (field == value) return
            field = value
            requestLayout()
        }

    private val density = resources.displayMetrics.density

    init {
        for (view in listOf(text, wave, pauseButton, middleButton, doneButton)) addView(view)
        doneButton.set("Готово", R.drawable.ic_voice_done)
    }

    override fun shouldDelayChildPressedState(): Boolean = false

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = MeasureSpec.getSize(widthMeasureSpec)
        val height = MeasureSpec.getSize(heightMeasureSpec)
        setMeasuredDimension(width, height)
        val frames = frames(width, height)
        for ((view, frame) in frames) {
            view.measure(
                MeasureSpec.makeMeasureSpec(frame.width(), MeasureSpec.EXACTLY),
                MeasureSpec.makeMeasureSpec(frame.height(), MeasureSpec.EXACTLY),
            )
        }
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        for ((view, frame) in frames(r - l, b - t)) view.layout(frame.left, frame.top, frame.right, frame.bottom)
    }

    /** Текст сверху, под ним волна, внизу три равные кнопки (отступы - как на iPhone). */
    private fun frames(width: Int, height: Int): List<Pair<View, Rect>> {
        fun dp(value: Float) = (value * density).toInt()
        val side = dp(15f)
        val buttonHeight = dp(if (compact) 34f else 42f)
        val waveHeight = dp(if (compact) 28f else 44f)
        val buttonsTop = height - dp(4f) - buttonHeight
        val waveTop = buttonsTop - dp(2f) - waveHeight
        val textTop = dp(12f)
        val gap = dp(8f)
        val buttonWidth = (width - 2 * side - 2 * gap) / 3
        val frames = ArrayList<Pair<View, Rect>>()
        frames.add(text to Rect(side, textTop, width - side, max(textTop, waveTop)))
        frames.add(wave to Rect(side, waveTop, width - side, waveTop + waveHeight))
        var x = side
        for (button in listOf(pauseButton, middleButton, doneButton)) {
            val right = if (button === doneButton) width - side else x + buttonWidth
            frames.add(button to Rect(x, buttonsTop, right, buttonsTop + buttonHeight))
            x += buttonWidth + gap
        }
        return frames
    }

    private fun applyTheme() {
        val theme = theme ?: return
        text.theme = theme
        wave.color = theme.primary
        for (button in listOf(pauseButton, middleButton, doneButton)) {
            button.color = theme.button
            button.textColor = theme.buttonText
            button.fillColor = theme.buttonFill
        }
        doneButton.color = theme.primary
        doneButton.textColor = theme.primaryText
        if (middleIsLanguage) {
            middleButton.color = Color.TRANSPARENT
            middleButton.textColor = theme.languageText
        }
    }

    /** Мимо кнопок и слов: касание заканчивается здесь, клавиши под панелью его не получают. */
    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean = true
}

/**
 * Строка над панелью на месте подсказок (VoiceStripView на iOS): что происходит, время записи и крестик
 * «стереть надиктованное»; загрузка движка с полоской; варианты слова и «Стереть»; «Вернуть»;
 * полоска «Голос на паузе» над клавишами; сообщение, если голос не включился.
 */
@SuppressLint("ViewConstructor")
class VoiceStripView(context: Context) : ViewGroup(context) {
    enum class Dot { RECORDING, PAUSED, LOADING }
    enum class Mode { LIVE, OPTIONS, UNDO, KEYS, MESSAGE }

    var onClear: (() -> Unit)? = null
    var onUndo: (() -> Unit)? = null
    var onResume: (() -> Unit)? = null
    var onDone: (() -> Unit)? = null
    var onOption: ((Int) -> Unit)? = null
    var onDelete: (() -> Unit)? = null

    var theme: VoiceTheme? = null
        set(value) {
            field = value
            applyTheme()
        }

    var mode = Mode.LIVE
        private set

    private val density = resources.displayMetrics.density

    /** Слой одного режима: во всю строку; места детей задаёт строка (frames); невидимый не принимает касаний. */
    private open inner class Layer : ViewGroup(context) {
        var interactive = true

        override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) = Unit
        override fun shouldDelayChildPressedState(): Boolean = false
        override fun dispatchTouchEvent(ev: MotionEvent): Boolean = interactive && super.dispatchTouchEvent(ev)
    }

    /** Слой записи: точку и полоску загрузки рисует сам. */
    private inner class LiveLayer : Layer() {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val rect = RectF()

        init {
            setWillNotDraw(false)
        }

        override fun onDraw(canvas: Canvas) {
            val theme = theme ?: return
            // точка: запись - красная, пауза - серая, загрузка - основного цвета
            paint.color = when (dotStyle) {
                Dot.RECORDING -> theme.recordDot
                Dot.PAUSED -> theme.pauseDot
                Dot.LOADING -> theme.primary
            }
            val r = 4 * density
            canvas.drawCircle(12 * density + r, height / 2f, r, paint)
            val value = progress ?: return
            if (dotStyle != Dot.LOADING) return
            rect.set(12 * density, height - 5 * density, width - 12 * density, height - 2 * density)
            paint.color = theme.track
            canvas.drawRoundRect(rect, 1.5f * density, 1.5f * density, paint)
            rect.right = rect.left + rect.width() * value.toFloat().coerceIn(0f, 1f)
            paint.color = theme.primary
            canvas.drawRoundRect(rect, 1.5f * density, 1.5f * density, paint)
        }
    }

    // запись: точка, что происходит, время, крестик; полоска загрузки
    private val live = LiveLayer()
    private val stat = VoiceLabel(context, 15f)
    private val timer = VoiceLabel(context, 14f).apply {
        alignment = Layout.Alignment.ALIGN_OPPOSITE
        monospacedDigits = true
    }
    private val clearButton = VoiceButton(context, 17f, 13f).apply {
        round = true
        set(null, R.drawable.ic_voice_close)
        contentDescription = "Стереть надиктованное"
    }
    private var progress: Double? = null
    private var dotStyle = Dot.RECORDING

    // варианты слова; «Стереть» создаётся один раз: пока ищутся варианты, он уже стоит справа и не пересоздаётся
    private val options = Layer()
    private var optionButtons: List<VoiceButton> = emptyList()
    private val deleteButton = VoiceButton(context, 9f, 15f).apply { set("Стереть", null) }

    /** Вариантов нет: «Стереть» во всю ширину. */
    private var deleteWide = false
    private var deleteFrom: Rect? = null
    private var deleteAnimator: ValueAnimator? = null
    private var deleteProgress = 1f

    // «Вернуть»
    private val undo = Layer()
    private val undoLabel = VoiceLabel(context, 14f).apply {
        text = "Надиктованное стёрто"
        alignment = Layout.Alignment.ALIGN_CENTER
        minScale = 0.7f
    }
    private val undoButton = VoiceButton(context, 9f, 15f).apply { set("Вернуть", null) }

    // над клавишами в паузе
    private val keys = Layer()
    private val resumeButton = VoiceButton(context, 9f, 15f).apply { set("Голос", R.drawable.ic_voice_play) }
    private val keysLabel = VoiceLabel(context, 14f).apply {
        text = "Голос на паузе"
        alignment = Layout.Alignment.ALIGN_CENTER
        minScale = 0.7f
    }
    private val keysDoneButton = VoiceButton(context, 9f, 15f).apply { set("Готово", null) }

    // сообщение (нет разрешения, нет сети...)
    private val message = Layer()
    private val messageLabel = VoiceLabel(context, 14f, maxLines = 2).apply {
        alignment = Layout.Alignment.ALIGN_CENTER
        minScale = 0.7f
    }

    private val layers: List<Pair<Layer, Mode>> =
        listOf(live to Mode.LIVE, options to Mode.OPTIONS, undo to Mode.UNDO, keys to Mode.KEYS, message to Mode.MESSAGE)

    init {
        for ((layer, _) in layers) addView(layer)
        for (view in listOf(stat, timer, clearButton)) live.addView(view)
        options.addView(deleteButton)
        undo.addView(undoLabel)
        undo.addView(undoButton)
        for (view in listOf(resumeButton, keysLabel, keysDoneButton)) keys.addView(view)
        message.addView(messageLabel)
        clearButton.setOnClickListener { onClear?.invoke() }
        undoButton.setOnClickListener { onUndo?.invoke() }
        resumeButton.setOnClickListener { onResume?.invoke() }
        keysDoneButton.setOnClickListener { onDone?.invoke() }
        deleteButton.setOnClickListener { onDelete?.invoke() }
        setMode(Mode.LIVE, animated = false)
    }

    override fun shouldDelayChildPressedState(): Boolean = false

    // region Раскладка

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = MeasureSpec.getSize(widthMeasureSpec)
        val height = MeasureSpec.getSize(heightMeasureSpec)
        setMeasuredDimension(width, height)
        for ((layer, _) in layers) layer.measure(exactly(width), exactly(height))
        for ((view, frame) in frames(width, height)) view.measure(exactly(frame.width()), exactly(frame.height()))
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val width = r - l
        val height = b - t
        for ((layer, _) in layers) layer.layout(0, 0, width, height)
        for ((view, frame) in frames(width, height)) view.layout(frame.left, frame.top, frame.right, frame.bottom)
    }

    private fun exactly(size: Int) = MeasureSpec.makeMeasureSpec(max(0, size), MeasureSpec.EXACTLY)

    /** Места всех надписей и кнопок внутри своих слоёв (отступы - как на iPhone). */
    private fun frames(width: Int, height: Int): List<Pair<View, Rect>> {
        fun dp(value: Float) = (value * density).toInt()
        val pad = dp(8f)
        val gap = dp(6f)
        val button = min(dp(34f), height - dp(4f))
        val rowY = (height - button) / 2
        val frames = ArrayList<Pair<View, Rect>>()
        // строка записи: точка, что происходит, время, крестик; при загрузке - только надпись
        var right = width - pad
        if (dotStyle != Dot.LOADING) {
            frames.add(clearButton to Rect(right - button, rowY, right, rowY + button))
            right -= button + gap
            frames.add(timer to Rect(right - dp(38f), 0, right, height))
            right -= dp(38f) + gap
        }
        val statLeft = dp(12f) + dp(8f) + dp(7f)
        frames.add(stat to Rect(statLeft, 0, max(statLeft, right), height))
        // варианты слова слева, «Стереть» справа на трети ширины; вариантов нет - «Стереть» во всю ширину
        val third = (width - 2 * pad - 2 * gap) / 3
        val deleteTarget = if (deleteWide) Rect(pad, rowY, width - pad, rowY + button)
        else Rect(width - pad - third, rowY, width - pad, rowY + button)
        val from = deleteFrom
        frames.add(deleteButton to if (from != null && deleteProgress < 1f) lerp(from, deleteTarget, deleteProgress) else deleteTarget)
        if (optionButtons.isNotEmpty()) {
            val count = optionButtons.size
            val optionWidth = (width - 2 * pad - third - gap * count) / count
            var x = pad
            for (optionButton in optionButtons) {
                frames.add(optionButton to Rect(x, rowY, x + optionWidth, rowY + button))
                x += optionWidth + gap
            }
        }
        // «Надиктованное стёрто» и «Вернуть»
        val undoUnit = (width - 2 * pad - gap) / 2.4f
        frames.add(undoLabel to Rect(pad, 0, pad + (undoUnit * 1.4f).toInt(), height))
        frames.add(undoButton to Rect(pad + (undoUnit * 1.4f).toInt() + gap, rowY, width - pad, rowY + button))
        // «▶ Голос», «Голос на паузе», «Готово»
        val keysUnit = (width - 2 * pad - 2 * gap) / 3.4f
        val resumeRight = pad + keysUnit.toInt()
        val labelRight = resumeRight + gap + (keysUnit * 1.4f).toInt()
        frames.add(resumeButton to Rect(pad, rowY, resumeRight, rowY + button))
        frames.add(keysLabel to Rect(resumeRight + gap, 0, labelRight, height))
        frames.add(keysDoneButton to Rect(labelRight + gap, rowY, width - pad, rowY + button))
        frames.add(messageLabel to Rect(dp(12f), dp(2f), width - dp(12f), height - dp(2f)))
        return frames
    }

    private fun lerp(a: Rect, b: Rect, f: Float) = Rect(
        (a.left + (b.left - a.left) * f).toInt(), (a.top + (b.top - a.top) * f).toInt(),
        (a.right + (b.right - a.right) * f).toInt(), (a.bottom + (b.bottom - a.bottom) * f).toInt(),
    )

    // endregion

    // region Что показывать

    /** Строка записи. timer null и clearEnabled null - загрузка движка: время и крестик спрятаны. */
    fun showLive(stat: String, dot: Dot, timer: String?, clearEnabled: Boolean?) {
        val relayout = dot != dotStyle
        dotStyle = dot
        this.stat.text = stat
        this.stat.color = theme?.let { if (dot == Dot.LOADING) it.open else it.stat } ?: Color.BLACK
        this.timer.text = timer ?: ""
        this.timer.visibility = if (timer == null) INVISIBLE else VISIBLE
        clearButton.visibility = if (clearEnabled == null) INVISIBLE else VISIBLE
        clearButton.isEnabled = clearEnabled ?: false
        if (relayout) requestLayout()
        live.invalidate()
    }

    /** Загрузка движка: 0..1, null - полоски нет. */
    fun setProgress(value: Double?) {
        if (progress == value) return
        progress = value
        live.invalidate()
    }

    /** Варианты замены нажатого слова и «Стереть». null - варианты ещё ищутся, «Стереть» уже нажимается. */
    fun showOptions(titles: List<String>?) {
        val arriving = mode == Mode.OPTIONS && isAttachedToWindow && animationsEnabled()
        for (button in optionButtons) options.removeView(button)
        val theme = theme
        optionButtons = (titles ?: emptyList()).mapIndexed { i, title ->
            VoiceButton(context, 9f, 15f).apply {
                set(title, null)
                setOnClickListener { onOption?.invoke(i) }
                if (theme != null) {
                    color = theme.button
                    textColor = theme.buttonText
                }
                options.addView(this)
            }
        }
        val wide = titles?.isEmpty() == true
        deleteAnimator?.cancel()
        if (arriving && wide != deleteWide) {
            // строка уже открыта: «Стереть» растёт на своё место, варианты проявляются на своих
            deleteFrom = Rect(deleteButton.left, deleteButton.top, deleteButton.right, deleteButton.bottom)
            deleteProgress = 0f
            deleteAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
                duration = 150
                addUpdateListener {
                    deleteProgress = it.animatedValue as Float
                    requestLayout()
                }
                start()
            }
        } else {
            deleteFrom = null
            deleteProgress = 1f
        }
        deleteWide = wide
        if (arriving) {
            for (button in optionButtons) {
                button.alpha = 0f
                button.animate().alpha(1f).setDuration(150).start()
            }
        }
        setMode(Mode.OPTIONS)
        requestLayout()
    }

    fun showUndo() = setMode(Mode.UNDO)

    fun showKeys() = setMode(Mode.KEYS)

    fun showMessage(text: String) {
        messageLabel.text = text
        setMode(Mode.MESSAGE)
    }

    /** Вернуть строку записи (варианты и «Вернуть» закрыты). */
    fun showLiveLayer() = setMode(Mode.LIVE)

    private fun setMode(newMode: Mode, animated: Boolean = true) {
        mode = newMode
        val animate = animated && isAttachedToWindow && animationsEnabled()
        for ((layer, m) in layers) {
            val on = m == newMode
            layer.interactive = on
            layer.animate().cancel()
            if (animate) {
                if (on) layer.visibility = VISIBLE
                layer.animate().alpha(if (on) 1f else 0f).setDuration(200)
                    .withEndAction { if (mode != m) layer.visibility = INVISIBLE }
                    .start()
            } else {
                layer.alpha = if (on) 1f else 0f
                layer.visibility = if (on) VISIBLE else INVISIBLE
            }
        }
    }

    private fun applyTheme() {
        val theme = theme ?: return
        stat.color = if (dotStyle == Dot.LOADING) theme.open else theme.stat
        timer.color = theme.timer
        clearButton.color = theme.button
        clearButton.textColor = theme.buttonText
        undoLabel.color = theme.stat
        keysLabel.color = theme.stat
        messageLabel.color = theme.stat
        for (button in listOf(undoButton, resumeButton)) {
            button.color = theme.primary
            button.textColor = theme.primaryText
        }
        keysDoneButton.color = theme.button
        keysDoneButton.textColor = theme.buttonText
        for (button in optionButtons) {
            button.color = theme.button
            button.textColor = theme.buttonText
        }
        deleteButton.color = theme.deleteBackground
        deleteButton.textColor = theme.deleteText
        live.invalidate()
    }

    // endregion

    /** Мимо кнопок: касание заканчивается здесь, клавиши его не получают. */
    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean = true
}
