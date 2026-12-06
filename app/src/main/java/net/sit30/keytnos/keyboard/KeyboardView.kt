package net.sit30.keytnos.keyboard

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.PointF
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import androidx.core.content.ContextCompat
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import net.sit30.keytnos.R
import net.sit30.keytnos.engine.SwipeGesture
import net.sit30.keytnos.input.CursorTrackpad
import net.sit30.keytnos.input.ShiftState
import net.sit30.keytnos.layout.GlobeMenuItem
import net.sit30.keytnos.layout.Key
import net.sit30.keytnos.layout.KeyAction
import net.sit30.keytnos.layout.KeyboardGeometry
import net.sit30.keytnos.layout.KeyboardLanguage
import net.sit30.keytnos.layout.KeyboardLayout
import net.sit30.keytnos.layout.KeyboardPage
import net.sit30.keytnos.layout.PlacedKey

/** Что нарисовано на клавише ввода: значок действия поля или надпись. */
data class EnterLabel(val iconRes: Int = R.drawable.ic_key_enter, val text: String? = null)

/**
 * Клавиши (KeyboardView на iOS): рисует раскладку, различает нажатие, свайп и долгое нажатие, ведёт след пальца.
 * Касания обрабатывает сама по ячейкам KeyboardGeometry, а не кнопками: свайп проходит через много клавиш.
 *
 * Верхние stripBand px этой View лежат на нижней полоске строки подсказок (её видно сквозь них): касание
 * оттуда может стать свайпом, а нажатие без движения уходит в строку, как будто нажали её саму.
 * Клавиши начинаются ниже, с y = stripBand; координаты клавиш (геометрия, жест) отсчитываются от этой линии,
 * полоска - отрицательные y, как на iOS.
 */
class KeyboardView(context: Context) : View(context) {
    interface Listener {
        /** Нажата клавиша: text - буква (строчная), знак или буква долгого нажатия; point - место касания 0..1. */
        fun onKey(key: Key, text: String?, point: PointF?)
        fun onSwipeBegin()
        fun onSwipeEnd(gesture: SwipeGesture)
        fun onSwipeCancel()

        /** Поменялись размеры или раскладка: новые центры клавиш для движка. */
        fun onGeometryChanged(geometry: KeyboardGeometry)

        /** Палец провели по пробелу вбок: смена языка. direction: 1 - вправо, -1 - влево. */
        fun onSpaceSwipe(direction: Int)

        /** Пробел держали 0,4 с, не двигая палец: режим курсора, вся клавиатура - тачпад. */
        fun onCursorModeBegin()

        /** Палец в режиме курсора сдвинулся: columns знаков вбок (плюс - вправо), lines строк (плюс - вниз). */
        fun onCursorMove(columns: Int, lines: Int)
        fun onCursorModeEnd()

        /** Палец опустился на значок микрофона справа на пробеле: голос может заранее готовить запись. */
        fun onMicTouched()

        /** Значок микрофона держали 0,38 с, не двигая палец: голосовой ввод. */
        fun onVoiceHoldBegin()

        /** Палец, включивший голос, поднят; cancelled - касание отменила система. */
        fun onVoiceHoldEnd(cancelled: Boolean)

        /** Глобус держали, пока не открылось меню, и отпустили на пункте. */
        fun onGlobeMenu(item: GlobeMenuItem)
    }

    var listener: Listener? = null

    /** Палец коснулся клавиши; repeated - повтор «стереть» по удержанию: звук и виброотклик (KeyFeedback). */
    var onKeyDown: ((key: Key, repeated: Boolean) -> Unit)? = null

    /** Над клавишей открылось окошко по долгому нажатию (знаки, меню глобуса): виброотклик. */
    var onKeyHeld: (() -> Unit)? = null

    var layoutModel: KeyboardLayout = KeyboardLayout.letters(KeyboardLanguage.RUSSIAN)
        set(value) {
            field = value
            cancelAllTouches()
            rebuildGeometry()
            invalidate()
        }

    var theme: KeyboardTheme = KeyboardTheme.make(context)
        set(value) {
            field = value
            trail?.color = value.trail
            popup?.theme = value
            invalidate()
        }

    var shiftState: ShiftState = ShiftState.OFF
        set(value) {
            if (field != value) {
                field = value
                invalidate()
            }
        }

    var enterLabel: EnterLabel = EnterLabel()
        set(value) {
            if (field != value) {
                field = value
                invalidate()
            }
        }

    /** Альбомная ориентация: ниже ряды и меньше зазоры. */
    var compact = false
        set(value) {
            if (field != value) {
                field = value
                rebuildGeometry()
                invalidate()
            }
        }

    /** Значок микрофона справа на пробеле (есть голосовой ввод). */
    var micVisible = false
        set(value) {
            if (field != value) {
                field = value
                invalidate()
            }
        }

    /** Свайп разрешён (в полях пароля - нет). */
    var swipeEnabled = true

    /** Высота нижней полоски строки подсказок, которую эта View забирает себе, px. */
    var stripBand = 0f
        set(value) {
            field = value
            rebuildGeometry()
            invalidate()
        }

    /** Строка подсказок (нажатия полоски уходят в неё) и всплывающие окошки со следом - их ставит KeyboardRootView. */
    var strip: SuggestionStrip? = null
    var popup: KeyPopup? = null
        set(value) {
            field = value
            value?.theme = theme
        }
    var trail: SwipeTrail? = null
        set(value) {
            field = value
            value?.color = theme.trail
            value?.offsetY = stripBand
        }

    var geometry: KeyboardGeometry? = null
        private set

    private val density = resources.displayMetrics.density

    // region Рисование

    private val keyPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        typeface = Typeface.DEFAULT
    }
    private val icons = HashMap<Int, Drawable>()
    private val pressedKeys = HashSet<PlacedKey>()
    private var micHighlighted: PlacedKey? = null
    private var dim = 1f
    private var dimAnimator: ValueAnimator? = null

    private fun icon(res: Int): Drawable = icons.getOrPut(res) { ContextCompat.getDrawable(context, res)!!.mutate() }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        rebuildGeometry()
    }

    private fun rebuildGeometry() {
        if (width <= 0 || height <= stripBand) return
        val old = geometry
        val g = KeyboardGeometry(
            layoutModel, width.toFloat(), height - stripBand,
            hGap = 5 * density, vGap = (if (compact) 6 else 8) * density, sideInset = 3 * density,
        )
        geometry = g
        trail?.maxWidth = max(5 * density, g.unit * 0.2f)
        if (!g.sameShape(old)) listener?.onGeometryChanged(g)
    }

    override fun onDraw(canvas: Canvas) {
        val g = geometry ?: return
        canvas.save()
        canvas.translate(0f, stripBand)
        val radius = 7 * density
        for (placed in g.keys) {
            val pressed = placed in pressedKeys
            keyPaint.color = when {
                placed.key.action == KeyAction.Enter -> if (pressed) theme.enterKeyPressed else theme.enterKey
                isFunction(placed.key) -> if (pressed) theme.functionKeyPressed else theme.functionKey
                else -> if (pressed) theme.letterKeyPressed else theme.letterKey
            }
            keyPaint.alpha = (255 * dim).toInt()
            canvas.drawRoundRect(placed.frame, radius, radius, keyPaint)
            drawLabel(canvas, placed)
        }
        canvas.restore()
    }

    private fun isFunction(key: Key): Boolean = when (key.action) {
        KeyAction.Shift, KeyAction.Backspace, KeyAction.Globe, is KeyAction.Page -> true
        else -> false
    }

    private fun drawLabel(canvas: Canvas, placed: PlacedKey) {
        val f = placed.frame
        val labelColor = if (placed.key.action == KeyAction.Enter) theme.enterLabel else theme.keyLabel
        when (val action = placed.key.action) {
            is KeyAction.Letter -> {
                val hint = placed.key.hint
                // со знаком в углу буква чуть ниже середины, чтобы заглавные не упирались в знак
                val letterFrame = if (hint == null) f else hintedLetterFrame.apply { set(f); offset(0f, f.height() * 0.06f) }
                drawText(canvas, if (shiftState == ShiftState.OFF) action.text else action.text.uppercase(), letterFrame, labelSize(f), labelColor)
                hint?.let { drawHint(canvas, it, f) }
            }
            is KeyAction.Symbol -> drawText(canvas, action.text, f, labelSize(f), labelColor)
            KeyAction.Shift -> drawIcon(
                canvas,
                when (shiftState) {
                    ShiftState.OFF -> R.drawable.ic_key_shift
                    ShiftState.ON -> R.drawable.ic_key_shift_on
                    ShiftState.LOCKED -> R.drawable.ic_key_caps
                },
                f, 24, labelColor,
            )
            KeyAction.Backspace -> drawIcon(canvas, R.drawable.ic_key_backspace, f, 22, labelColor)
            KeyAction.Space -> drawSpace(canvas, placed)
            KeyAction.Enter -> {
                val text = enterLabel.text
                if (text != null) drawText(canvas, text, f, 15 * density, labelColor) else drawIcon(canvas, enterLabel.iconRes, f, 22, labelColor)
            }
            KeyAction.Globe -> {
                drawIcon(canvas, R.drawable.ic_key_globe, f, 21, labelColor)
                // маленькая шестерёнка в правом верхнем углу: удержание открывает меню с настройками
                val size = 10 * density
                drawIconAt(canvas, R.drawable.ic_key_settings, RectF(f.right - size - 4 * density, f.top + 4 * density, f.right - 4 * density, f.top + 4 * density + size), theme.keyHint)
            }
            is KeyAction.Page -> {
                val text = when (action.page) {
                    KeyboardPage.LETTERS -> layoutModel.language.lettersPageLabel
                    KeyboardPage.SYMBOLS -> "123"
                    KeyboardPage.MORE_SYMBOLS -> "#+="
                }
                drawText(canvas, text, f, 15 * density, labelColor)
            }
        }
    }

    private fun letterSize(): Float = (if (compact) 20 else 23) * density

    /** Рамка буквы под знаком в углу (сдвинута вниз), одна на все клавиши: onDraw без новых объектов. */
    private val hintedLetterFrame = RectF()

    /** Знак мелко над буквой («Дополнительные символы»), как у Gboard: в правом верхнем углу клавиши. */
    private fun drawHint(canvas: Canvas, hint: String, frame: RectF) {
        labelPaint.textSize = max(9 * density, letterSize() * 0.45f)
        labelPaint.color = theme.keyHint
        labelPaint.alpha = (labelPaint.alpha * dim).toInt()
        // верх цифры - в 3 dp от верха плашки (высота цифр Roboto - 0,71 кегля), правый край знака - в 5 dp от края
        val x = frame.right - 5 * density - labelPaint.measureText(hint) / 2
        val baseline = frame.top + 3 * density + labelPaint.textSize * 0.71f
        canvas.drawText(hint, x, baseline, labelPaint)
    }

    /** Надпись клавиши: как у букв, а в низком ряду (ряд цифр над буквами) - меньше, по высоте плашки. */
    private fun labelSize(frame: RectF): Float = min(letterSize(), frame.height() * 0.55f)

    /** Пробел: название языка и стрелки «‹ ›» вплотную к нему; справа значок микрофона, название левее. */
    private fun drawSpace(canvas: Canvas, placed: PlacedKey) {
        val f = placed.frame
        val micWidth = if (micVisible) micWidth(f.width()) else 0f
        val shift = if (micVisible) min(30 * density, micWidth * 0.65f) else 0f
        labelPaint.textSize = 15 * density
        val name = layoutModel.language.displayName
        val cx = f.centerX() - shift / 2
        drawText(canvas, name, RectF(cx - f.width() / 2, f.top, cx + f.width() / 2, f.bottom), 15 * density, theme.keyLabel)
        val nameWidth = labelPaint.measureText(name)
        val gap = 6 * density
        val arrowSize = 13 * density
        drawText(canvas, "‹", RectF(cx - nameWidth / 2 - gap - arrowSize, f.top, cx - nameWidth / 2 - gap, f.bottom), 17 * density, theme.keyHint)
        drawText(canvas, "›", RectF(cx + nameWidth / 2 + gap, f.top, cx + nameWidth / 2 + gap + arrowSize, f.bottom), 17 * density, theme.keyHint)
        if (micVisible) {
            val zone = RectF(f.right - micWidth, f.top, f.right, f.bottom)
            val on = micHighlighted == placed
            if (on) {
                keyPaint.color = theme.letterKeyPressed
                canvas.drawRoundRect(zone, 7 * density, 7 * density, keyPaint)
            }
            val size = (if (on) 22 else 18) * density
            drawIconAt(
                canvas, R.drawable.ic_key_mic,
                RectF(zone.centerX() - size / 2, zone.centerY() - size / 2, zone.centerX() + size / 2, zone.centerY() + size / 2),
                if (on) theme.keyLabel else KeyboardTheme.withAlpha(theme.keyLabel, 0.6f),
            )
        }
    }

    private fun drawText(canvas: Canvas, text: String, frame: RectF, size: Float, color: Int) {
        labelPaint.textSize = size
        labelPaint.color = color
        labelPaint.alpha = (labelPaint.alpha * dim).toInt()
        // длинная надпись (знаки на кнопке, название поля) мельче, но целиком
        val maxWidth = frame.width() - 4 * density
        val measured = labelPaint.measureText(text)
        if (measured > maxWidth && measured > 0) labelPaint.textSize = max(size * 0.6f, size * maxWidth / measured)
        val y = frame.centerY() - (labelPaint.descent() + labelPaint.ascent()) / 2
        canvas.drawText(text, frame.centerX(), y, labelPaint)
    }

    private fun drawIcon(canvas: Canvas, res: Int, frame: RectF, sizeDp: Int, color: Int) {
        val size = sizeDp * density
        drawIconAt(canvas, res, RectF(frame.centerX() - size / 2, frame.centerY() - size / 2, frame.centerX() + size / 2, frame.centerY() + size / 2), color)
    }

    private fun drawIconAt(canvas: Canvas, res: Int, bounds: RectF, color: Int) {
        val d = icon(res)
        d.setTint(color)
        d.alpha = (255 * dim).toInt()
        d.setBounds(bounds.left.toInt(), bounds.top.toInt(), bounds.right.toInt(), bounds.bottom.toInt())
        d.draw(canvas)
    }

    /** Ширина значка микрофона справа на пробеле (касание в ней - голос). */
    private fun micWidth(spaceWidth: Float): Float = min(46 * density, spaceWidth * 0.3f)

    // endregion

    // region Касания

    private inner class TouchState(val pointerId: Int, val placed: PlacedKey, val start: PointF, val inStrip: Boolean, startTime: Long) {
        /** Вариант строки подсказок под пальцем (касание полоски). */
        var slot: Int? = null

        /** Касание сразу после нажатия клавиши (быстрый набор): раннего следа у него нет. */
        var afterFastTyping = false
        val xs = FloatList()
        val ys = FloatList()
        val times = LongList()
        var swiping = false

        /** След уже рисуется, а свайпом касание ещё не стало. */
        var trailShown = false
        var committed = false
        var alternateShown = false

        /** Над глобусом открыто меню (держали 0,4 с): палец выбирает пункт, отпускание его выполняет. */
        var menuShown = false

        /** Свайпом касание стать уже не может (касание полоски, когда опустился второй палец). */
        var noSwipe = false

        /** Палец заходил на клавишу буквы (на саму плашку, не в промежуток). */
        var reachedLetters = false

        /** Самый большой сдвиг пальца от точки касания. */
        var maxDrift = 0f
        var longPress: Runnable? = null
        var repeat: Runnable? = null

        /** Пробел держали на месте 0,4 с: палец ведёт курсор по тексту. */
        var cursorMode = false
        var cursorTimer: Runnable? = null
        val cursorPad = CursorTrackpad(density)
        var cursorX = 0f
        var cursorY = 0f
        var cursorTime = 0L

        /** Касание началось на значке микрофона справа на пробеле. */
        var onMic = false
        var voiceTimer: Runnable? = null

        /** Значок держали 0,38 с: идёт голос, этот палец больше ничего не печатает. */
        var voiceHold = false

        init {
            xs.add(start.x)
            ys.add(start.y)
            times.add(startTime)
        }

        fun stopTimers() {
            longPress?.let { removeCallbacks(it) }
            repeat?.let { removeCallbacks(it) }
            cursorTimer?.let { removeCallbacks(it) }
            voiceTimer?.let { removeCallbacks(it) }
            longPress = null
            repeat = null
            cursorTimer = null
            voiceTimer = null
        }
    }

    private val active = LinkedHashMap<Int, TouchState>()

    /** Касания, начатые во время чужого свайпа: они не печатают. */
    private val ignored = HashMap<Int, PointF>()

    /** Палец, чья клавиша сейчас показана в окошке. */
    private var popupOwner: Int? = null

    /** Когда последний раз сработала клавиша (uptimeMillis). */
    private var lastKeyTime = 0L

    private val unitPx: Float get() = geometry?.unit ?: (34 * density)

    /** Сдвиг, после которого касание буквы становится свайпом. */
    private val swipeThreshold: Float get() = max(unitPx * 0.75f, 18 * density)

    /** После паузы в наборе след рисуется уже с этого сдвига; свайпом касание становится только после swipeThreshold. */
    private val earlyTrailThreshold: Float get() = max(unitPx * 0.4f, 10 * density)

    /** Палец «стоит на месте», пока сдвинулся меньше трети клавиши. */
    private val holdTolerance: Float get() = max(unitPx / 3, 8 * density)

    /** Сдвиг по пробелу, после которого это смена языка, а не пробел. */
    private val spaceSwipeThreshold: Float get() = max(unitPx * 1.2f, 36 * density)

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN -> {
                if (event.actionMasked == MotionEvent.ACTION_DOWN) requestUnbufferedDispatch(event)
                val i = event.actionIndex
                touchBegan(event.getPointerId(i), event.getX(i), event.getY(i) - stripBand, event.eventTime)
            }
            MotionEvent.ACTION_MOVE -> {
                for (i in 0 until event.pointerCount) {
                    val id = event.getPointerId(i)
                    val n = event.historySize
                    val sx = FloatArray(n + 1)
                    val sy = FloatArray(n + 1)
                    val st = LongArray(n + 1)
                    for (h in 0 until n) {
                        sx[h] = event.getHistoricalX(i, h)
                        sy[h] = event.getHistoricalY(i, h) - stripBand
                        st[h] = event.getHistoricalEventTime(h)
                    }
                    sx[n] = event.getX(i)
                    sy[n] = event.getY(i) - stripBand
                    st[n] = event.eventTime
                    touchMoved(id, sx, sy, st)
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP -> {
                val i = event.actionIndex
                touchEnded(event.getPointerId(i), event.getX(i), event.getY(i) - stripBand, event.eventTime)
            }
            MotionEvent.ACTION_CANCEL -> cancelAllTouches()
        }
        return true
    }

    private fun touchBegan(id: Int, x: Float, y: Float, time: Long) {
        val g = geometry ?: return
        val point = PointF(x, y)
        if (active.values.any { it.swiping }) {  // во время свайпа второй палец не печатает
            ignored[id] = point
            return
        }
        if (active.values.any { it.cursorMode || it.voiceHold }) return  // в режиме курсора и голоса второй палец ничего не делает
        // палец опущен, пока прежний ещё на клавише: прежнее нажатие засчитываем сразу, чтобы не путать порядок букв
        for (state in active.values.toList()) {
            if (!state.committed && !state.swiping && !state.alternateShown && !state.menuShown && !state.noSwipe) commitPress(state)
        }
        val placed = g.keyAt(x, y) ?: return
        val inStrip = y < 0
        val state = TouchState(id, placed, point, inStrip, time)
        state.afterFastTyping = time - lastKeyTime < FAST_TYPING_MS
        active[id] = state
        if (inStrip) {
            beginStripTouch(state)
            return
        }
        state.onMic = isOnMic(placed, x)
        if (state.onMic) {
            micHighlighted = placed
            listener?.onMicTouched()
        } else {
            pressedKeys.add(placed)
        }
        onKeyDown?.invoke(placed.key, false)
        invalidate()
        // буквы и знаки показывают увеличенную копию над собой
        displayedText(placed.key)?.let {
            popup?.showPreview(it, toPopup(placed.frame))
            popupOwner = id
        }
        when (placed.key.action) {
            KeyAction.Backspace -> startBackspaceHold(state)
            KeyAction.Space -> if (state.onMic) startVoiceHold(state) else startCursorHold(state)
            KeyAction.Globe -> startGlobeMenuHold(state)
            KeyAction.Shift -> Unit  // Shift срабатывает при отпускании: касание Shift может оказаться началом свайпа
            else -> placed.key.alternatives?.let { alternatives ->
                val timer = Runnable {
                    // окошко открывается, только если палец всё это время стоял на месте: иначе это начало свайпа
                    if (state.swiping || state.committed || state.trailShown || state.maxDrift >= holdTolerance) return@Runnable
                    if (active[id] !== state) return@Runnable
                    state.alternateShown = true
                    onKeyHeld?.invoke()
                    val options = alternatives.options.map { if (shiftState == ShiftState.OFF) it else it.uppercase() }
                    popup?.showAlternatives(options, alternatives.selected, toPopup(state.placed.frame))
                    popupOwner = id
                }
                state.longPress = timer
                postDelayed(timer, LONG_PRESS_MS)
            }
        }
    }

    /** Текст для увеличенной копии клавиши: только буквы и знаки, с учётом Shift. */
    private fun displayedText(key: Key): String? = when (val a = key.action) {
        is KeyAction.Letter -> if (shiftState == ShiftState.OFF) a.text else a.text.uppercase()
        is KeyAction.Symbol -> a.text
        else -> null
    }

    private fun hidePopup(id: Int) {
        if (popupOwner != id) return
        popup?.hide()
        popupOwner = null
    }

    private fun touchMoved(id: Int, sx: FloatArray, sy: FloatArray, st: LongArray) {
        val n = sx.size
        val px = sx[n - 1]
        val py = sy[n - 1]
        ignored[id]?.let { start ->
            if (distance(px, py, start.x, start.y) > swipeThreshold) ignored.remove(id)  // второй палец пошёл по буквам
            return
        }
        val state = active[id] ?: return
        if (state.cursorMode) {
            moveCursor(state, px, py, st[n - 1])
            return
        }
        if (state.voiceHold) return  // голос включён: палец держит запись, клавиши под панелью
        state.maxDrift = max(state.maxDrift, distance(px, py, state.start.x, state.start.y))
        if (state.onMic && state.maxDrift >= holdTolerance && micHighlighted == state.placed) {
            micHighlighted = null
            invalidate()
        }
        if (state.alternateShown || state.menuShown) {
            popup?.select(toPopupX(px))  // выбор дополнительной буквы или пункта меню движением пальца
            return
        }
        if (state.inStrip) state.slot?.let { strip?.setSlotHighlighted(it, !state.committed && !state.swiping && py < 0) }
        if (state.committed) {
            holdBackspace(state, px, py)
            return
        }
        for (k in 0 until n) {
            state.xs.add(sx[k])
            state.ys.add(sy[k])
            state.times.add(st[k])
            if (!state.reachedLetters && isOnLetter(sx[k], sy[k])) state.reachedLetters = true
        }
        if (state.swiping) {
            for (k in 0 until n) trail?.append(sx[k], sy[k], st[k])
            return
        }
        if (state.placed.key.action == KeyAction.Space && !state.reachedLetters) {
            // свайп по пробелу вбок меняет язык, пока палец не поднялся на буквы; пробел при этом не ставится
            val dx = px - state.start.x
            val dy = py - state.start.y
            if (abs(dx) > spaceSwipeThreshold && abs(dx) > abs(dy)) {
                state.committed = true
                state.stopTimers()
                pressedKeys.remove(state.placed)
                invalidate()
                listener?.onSpaceSwipe(if (dx > 0) 1 else -1)
                return
            }
        }
        val moved = distance(px, py, state.start.x, state.start.y)
        if (canSwipe(state) && moved > swipeThreshold) {
            beginSwipe(state)
        } else if (state.trailShown) {
            for (k in 0 until n) trail?.append(sx[k], sy[k], st[k])
        } else if (canShowEarlyTrail(state) && moved > earlyTrailThreshold) {
            state.trailShown = true
            trail?.begin(state.xs.array, state.ys.array, state.times.array, state.xs.size)
        }
    }

    private fun touchEnded(id: Int, x: Float, y: Float, time: Long) {
        ignored.remove(id)
        val state = active.remove(id) ?: return
        state.stopTimers()
        pressedKeys.remove(state.placed)
        if (micHighlighted == state.placed) micHighlighted = null
        invalidate()
        if (state.cursorMode) {
            endCursorMode()
            return
        }
        if (state.voiceHold) {
            listener?.onVoiceHoldEnd(false)
            return
        }
        if (state.swiping) {
            if (state.xs.last() != x || state.ys.last() != y) {
                state.xs.add(x)
                state.ys.add(y)
                state.times.add(time)
            }
            trail?.finish()
            listener?.onSwipeEnd(makeGesture(state, time))
        } else {
            if (state.trailShown) trail?.cancel()
            when {
                state.menuShown -> {
                    // срабатывает выбранный пункт меню, язык при этом не меняется; если окошко уже занял
                    // другой палец, ничего не делаем: что выбрано, человек не видит
                    val items = GlobeMenuItem.entries
                    val index = popup?.selectedIndex ?: -1
                    if (popupOwner == id && index in items.indices) listener?.onGlobeMenu(items[index])
                }
                state.alternateShown -> {
                    // печатается выбранная в окошке буква (строчная: заглавную делает TextInput по Shift);
                    // знак над буквой («Дополнительные символы») - первый в окошке, он печатается как клавиша знака
                    val key = state.placed.key
                    val options = key.alternatives?.options ?: emptyList()
                    val index = popup?.selectedIndex ?: -1
                    val hint = key.hint
                    if (hint != null && index == 0) {
                        lastKeyTime = SystemClock.uptimeMillis()
                        listener?.onKey(Key(KeyAction.Symbol(hint), key.width), hint, null)
                    } else if (index in options.indices) {
                        lastKeyTime = SystemClock.uptimeMillis()
                        listener?.onKey(key, options[index], geometry?.normalized(state.start.x, state.start.y))
                    }
                }
                state.inStrip -> finishStripTouch(state, x, y)
                !state.committed -> finishPress(state, x, y)
            }
        }
        hidePopup(id)
    }

    /** Клавиатура ушла с экрана: начатые касания забыть. */
    fun cancelTouches() = cancelAllTouches()

    /** Касание кончилось ничем (отмена системой, смена раскладки): таймеры, подсветка, окошко и след убираются. */
    private fun cancelAllTouches() {
        for ((id, state) in active.toList()) drop(state, id)
        active.clear()
        ignored.clear()
        pressedKeys.clear()
        micHighlighted = null
        invalidate()
    }

    private fun drop(state: TouchState, id: Int) {
        state.stopTimers()
        if (state.cursorMode) endCursorMode()
        if (state.voiceHold) listener?.onVoiceHoldEnd(true)
        pressedKeys.remove(state.placed)
        if (state.inStrip) state.slot?.let { strip?.setSlotHighlighted(it, false) }
        hidePopup(id)
        if (state.swiping) {
            trail?.cancel()
            listener?.onSwipeCancel()
        } else if (state.trailShown) {
            trail?.cancel()
        }
    }

    /** Свайп бывает только на буквенной странице. С клавиши буквы он начинается сразу, с соседних - когда палец зашёл на буквы. */
    private fun canSwipe(state: TouchState): Boolean {
        if (!swipeEnabled || layoutModel.page != KeyboardPage.LETTERS || state.noSwipe) return false
        if (state.placed.key.letter != null && !state.inStrip) return true
        return state.reachedLetters
    }

    /** Ранний след: только у касания буквы после паузы в наборе. */
    private fun canShowEarlyTrail(state: TouchState): Boolean =
        state.placed.key.letter != null && !state.inStrip && !state.afterFastTyping && canSwipe(state)

    /** Палец на клавише буквы: на самой плашке, не в промежутке между клавишами. */
    private fun isOnLetter(x: Float, y: Float): Boolean =
        geometry?.keys?.any { it.key.letter != null && it.frame.contains(x, y) } == true

    private fun beginSwipe(state: TouchState) {
        state.swiping = true
        state.stopTimers()  // окошко и стирание по удержанию больше не нужны
        pressedKeys.remove(state.placed)
        invalidate()
        if (state.inStrip) state.slot?.let { strip?.setSlotHighlighted(it, false) }
        hidePopup(state.pointerId)
        if (!state.trailShown) trail?.begin(state.xs.array, state.ys.array, state.times.array, state.xs.size)
        state.trailShown = true
        listener?.onSwipeBegin()
    }

    /** Второй палец опустился, пока этот ещё на клавише: нажатие засчитывается сразу. */
    private fun commitPress(state: TouchState) {
        if (state.trailShown) {
            trail?.cancel()
            state.trailShown = false
        }
        if (state.inStrip) state.noSwipe = true else commitTap(state)
    }

    /**
     * Палец поднят, свайпа не было: клавиша срабатывает. Если касание соседней клавиши заехало на буквы
     * и палец поднят не на ней самой, это не нажатие, а не начавшийся свайп: ничего не делаем.
     */
    private fun finishPress(state: TouchState, x: Float, y: Float) {
        if (state.placed.key.letter == null && state.reachedLetters && !state.placed.cell.contains(x, y)) return
        commitTap(state)
    }

    /** Касание полоски над буквами: вариант строки под пальцем подсвечивается, долгое нажатие работает, как у строки. */
    private fun beginStripTouch(state: TouchState) {
        val strip = strip ?: return
        val slot = strip.slotIndexAt(state.start.x) ?: return
        state.slot = slot
        strip.setSlotHighlighted(slot, true)
        val timer = Runnable {
            if (state.swiping || state.committed || state.maxDrift >= holdTolerance) return@Runnable
            state.committed = true
            strip.setSlotHighlighted(slot, false)
            strip.longPress(slot)
        }
        state.longPress = timer
        postDelayed(timer, STRIP_LONG_PRESS_MS)
    }

    /** Касание полоски не стало свайпом: вариант выбирается, только если палец поднят на самой строке над ним. */
    private fun finishStripTouch(state: TouchState, x: Float, y: Float) {
        val slot = state.slot ?: return
        val strip = strip ?: return
        strip.setSlotHighlighted(slot, false)
        if (!state.committed) strip.release(slot, x, toStripY(y))
    }

    /** «Стереть» срабатывает при отпускании; если палец стоит на месте - через 0,15 с, повтор с 0,45 с каждые 0,08 с. */
    private fun startBackspaceHold(state: TouchState) {
        val key = state.placed.key
        val hold = Runnable {
            if (state.swiping || state.committed || state.maxDrift >= holdTolerance) return@Runnable
            state.committed = true
            lastKeyTime = SystemClock.uptimeMillis()
            listener?.onKey(key, null, null)
            val repeat = object : Runnable {
                override fun run() {
                    listener?.onKey(key, null, null)
                    onKeyDown?.invoke(key, true)
                    postDelayed(this, BACKSPACE_REPEAT_INTERVAL_MS)
                }
            }
            state.repeat = repeat
            postDelayed(repeat, BACKSPACE_REPEAT_DELAY_MS - BACKSPACE_HOLD_DELAY_MS)
        }
        state.longPress = hold
        postDelayed(hold, BACKSPACE_HOLD_DELAY_MS)
    }

    /** «Стереть» уже стирает по удержанию: повтор останавливается, когда палец ушёл с клавиши дальше чем на полклавиши. */
    private fun holdBackspace(state: TouchState, x: Float, y: Float) {
        if (state.placed.key.action != KeyAction.Backspace) return
        val repeat = state.repeat ?: return
        val margin = unitPx / 2
        val area = RectF(state.placed.cell).apply { inset(-margin, -margin) }
        if (area.contains(x, y)) return
        removeCallbacks(repeat)
        state.repeat = null
    }

    /** Глобус держат, не двигая палец: через 0,4 с над ним меню - настройки (выбраны сразу), свернуть, закрыть. */
    private fun startGlobeMenuHold(state: TouchState) {
        val timer = Runnable {
            if (state.swiping || state.committed || state.trailShown || state.maxDrift >= holdTolerance) return@Runnable
            if (active[state.pointerId] !== state) return@Runnable
            state.menuShown = true
            onKeyHeld?.invoke()
            pressedKeys.remove(state.placed)
            invalidate()
            popup?.showMenu(GLOBE_MENU_ICONS, 0, toPopup(state.placed.frame))
            popupOwner = state.pointerId
        }
        state.longPress = timer
        postDelayed(timer, GLOBE_MENU_DELAY_MS)
    }

    /** Значок микрофона - правая часть пробела (и промежуток справа от пробела). */
    private fun isOnMic(placed: PlacedKey, x: Float): Boolean =
        micVisible && placed.key.action == KeyAction.Space && x >= placed.frame.right - micWidth(placed.frame.width())

    /** Значок микрофона держат, не двигая палец: через 0,38 с голосовой ввод. */
    private fun startVoiceHold(state: TouchState) {
        val timer = Runnable {
            if (state.swiping || state.committed || state.trailShown || state.maxDrift >= holdTolerance) return@Runnable
            if (active[state.pointerId] !== state) return@Runnable
            state.voiceHold = true
            state.committed = true  // пробел при отпускании уже не ставится
            state.noSwipe = true
            micHighlighted = null
            invalidate()
            listener?.onVoiceHoldBegin()
        }
        state.voiceTimer = timer
        postDelayed(timer, VOICE_HOLD_DELAY_MS)
    }

    /** Пробел держат, не двигая палец: через 0,4 с режим курсора, как у системной клавиатуры. */
    private fun startCursorHold(state: TouchState) {
        val timer = Runnable {
            if (state.swiping || state.committed || state.trailShown || state.maxDrift >= holdTolerance) return@Runnable
            if (active[state.pointerId] !== state) return@Runnable
            state.cursorMode = true
            state.committed = true  // пробел при отпускании уже не ставится
            state.noSwipe = true
            state.cursorX = state.xs.last()
            state.cursorY = state.ys.last()
            state.cursorTime = SystemClock.uptimeMillis()
            pressedKeys.remove(state.placed)
            setDimmed(true)
            onKeyHeld?.invoke()  // вибрация по настройке «Виброотклик клавиш», как у окошка долгого нажатия
            listener?.onCursorModeBegin()
        }
        state.cursorTimer = timer
        postDelayed(timer, CURSOR_HOLD_DELAY_MS)
    }

    private fun moveCursor(state: TouchState, x: Float, y: Float, time: Long) {
        val (columns, lines) = state.cursorPad.feed(x - state.cursorX, y - state.cursorY, time - state.cursorTime)
        state.cursorX = x
        state.cursorY = y
        state.cursorTime = time
        if (columns != 0 || lines != 0) listener?.onCursorMove(columns, lines)
    }

    private fun endCursorMode() {
        setDimmed(false)
        listener?.onCursorModeEnd()
    }

    /** В режиме курсора клавиши гаснут: видно, что клавиатура сейчас тачпад. */
    private fun setDimmed(dimmed: Boolean) {
        val target = if (dimmed) CURSOR_DIM_ALPHA else 1f
        dimAnimator?.cancel()
        dimAnimator = ValueAnimator.ofFloat(dim, target).apply {
            duration = 150
            addUpdateListener {
                dim = it.animatedValue as Float
                invalidate()
            }
            start()
        }
    }

    private fun commitTap(state: TouchState) {
        state.committed = true
        state.longPress?.let { removeCallbacks(it) }
        lastKeyTime = SystemClock.uptimeMillis()
        val key = state.placed.key
        when (val a = key.action) {
            is KeyAction.Letter -> listener?.onKey(key, a.text, geometry?.normalized(state.start.x, state.start.y))
            is KeyAction.Symbol -> listener?.onKey(key, a.text, geometry?.normalized(state.start.x, state.start.y))
            else -> listener?.onKey(key, null, null)
        }
    }

    private fun makeGesture(state: TouchState, releaseTime: Long): SwipeGesture {
        val g = geometry ?: return SwipeGesture(FloatArray(0), FloatArray(0), FloatArray(0), releaseTime)
        // свайп с Shift или «стереть»: кусок пути до первой точки на плашке буквы движку не отдаётся,
        // иначе начало пути на «стереть» движок относит к соседней «ю» («это» становилось «юто»)
        var from = 0
        val action = state.placed.key.action
        if (action == KeyAction.Shift || action == KeyAction.Backspace) {
            val first = (0 until state.xs.size).firstOrNull { isOnLetter(state.xs[it], state.ys[it]) }
            if (first != null) from = first
        }
        val count = state.xs.size - from
        val x = FloatArray(count)
        val y = FloatArray(count)
        val t = FloatArray(count)
        val t0 = state.times[from]
        // начало пути на строке подсказок или в нижнем ряду прижимается к краю буквенных рядов:
        // первой движок считает букву прямо под или над точкой касания
        val area = g.lettersArea
        var leading = true
        for (k in 0 until count) {
            var py = state.ys[from + k]
            if (leading) {
                if (py >= area.top && py <= area.bottom) leading = false else py = min(max(py, area.top), area.bottom)
            }
            val n = g.normalized(state.xs[from + k], py)
            x[k] = n.x
            y[k] = n.y
            t[k] = (state.times[from + k] - t0).toFloat()
        }
        return SwipeGesture(x, y, t, releaseTime)
    }

    // endregion

    // region Координаты соседних View

    /** Рамка клавиши (координаты клавиш) - в координаты окошек KeyPopup. */
    private fun toPopup(frame: RectF): RectF {
        val p = popup ?: return frame
        val dx = left - p.left
        val dy = top + stripBand - p.top
        return RectF(frame.left + dx, frame.top + dy, frame.right + dx, frame.bottom + dy)
    }

    private fun toPopupX(x: Float): Float = x + left - (popup?.left ?: 0)

    /** y в координатах клавиш (полоска - отрицательные) - в координаты строки подсказок. */
    private fun toStripY(y: Float): Float = y + stripBand + top - (strip?.top ?: 0)

    private fun distance(ax: Float, ay: Float, bx: Float, by: Float): Float = hypot(ax - bx, ay - by)

    // endregion

    /** Растущий массив float без упаковки. */
    private class FloatList {
        var array = FloatArray(64)
            private set
        var size = 0
            private set

        fun add(v: Float) {
            if (size == array.size) array = array.copyOf(size * 2)
            array[size++] = v
        }

        operator fun get(i: Int) = array[i]
        fun last() = array[size - 1]
    }

    private class LongList {
        var array = LongArray(64)
            private set
        var size = 0
            private set

        fun add(v: Long) {
            if (size == array.size) array = array.copyOf(size * 2)
            array[size++] = v
        }

        operator fun get(i: Int) = array[i]
    }

    companion object {
        private const val FAST_TYPING_MS = 350L
        private const val LONG_PRESS_MS = 400L
        private const val STRIP_LONG_PRESS_MS = 500L
        private const val BACKSPACE_HOLD_DELAY_MS = 150L
        private const val BACKSPACE_REPEAT_DELAY_MS = 450L
        private const val BACKSPACE_REPEAT_INTERVAL_MS = 80L
        private const val CURSOR_HOLD_DELAY_MS = 400L
        private const val VOICE_HOLD_DELAY_MS = 380L
        private const val GLOBE_MENU_DELAY_MS = 400L
        private const val CURSOR_DIM_ALPHA = 0.3f

        /** Значки меню глобуса в порядке GlobeMenuItem: шестерёнка, свернуть, закрыть. */
        private val GLOBE_MENU_ICONS = listOf(R.drawable.ic_key_settings, R.drawable.ic_key_hide, R.drawable.ic_key_close)
    }
}
