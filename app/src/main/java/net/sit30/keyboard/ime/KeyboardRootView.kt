package net.sit30.keyboard.ime

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.os.Build
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import net.sit30.keyboard.keyboard.KeyPopup
import net.sit30.keyboard.keyboard.KeyboardTheme
import net.sit30.keyboard.keyboard.KeyboardView
import net.sit30.keyboard.keyboard.SuggestionStrip
import net.sit30.keyboard.keyboard.SwipeTrail

/**
 * Всё окно клавиатуры, сверху вниз:
 * - прозрачная полоса popupZone: в неё выходят окошки верхнего ряда (приложению она не мешает, см. onComputeInsets);
 * - строка подсказок (или своя строка панели: строка записи голоса, поиск смайликов - topBar);
 * - клавиши; их View заходит вверх на нижнюю полоску строки подсказок (stripBand), оттуда начинается свайп;
 * - отступ под системную полосу навигации (цвет фона клавиатуры).
 * Поверх: след пальца (над клавишами), окошки над клавишами (всё окно), панель голоса или смайликов.
 */
@SuppressLint("ViewConstructor")
class KeyboardRootView(context: Context) : ViewGroup(context) {
    private val density = resources.displayMetrics.density

    val strip = SuggestionStrip(context)
    val keyboard = KeyboardView(context)
    val trail = SwipeTrail(context)
    val popup = KeyPopup(context)

    /** Своя строка вместо строки подсказок (строка записи голоса, поиск смайликов). */
    private var topBar: View? = null
    private var topBarHeight = 0

    /** Панель на месте клавиш (голос) или строки и клавиш (смайлики). */
    private var panel: View? = null
    private var panelCoversStrip = false

    var theme: KeyboardTheme = KeyboardTheme.make(context)
        set(value) {
            field = value
            keyboard.theme = value
            strip.theme = value
            backgroundPaint.color = value.background
            invalidate()
        }

    /** Альбомная ориентация: ниже ряды. */
    var compact = false
        set(value) {
            field = value
            keyboard.compact = value
            keyboard.stripBand = stripBandPx().toFloat()
            requestLayout()
        }

    private var bottomInset = 0
    private val backgroundPaint = Paint().apply { color = theme.background }

    init {
        setWillNotDraw(false)
        clipChildren = false
        addView(strip)
        addView(keyboard)
        addView(trail)
        addView(popup)
        keyboard.strip = strip
        keyboard.popup = popup
        keyboard.trail = trail
        keyboard.stripBand = stripBandPx().toFloat()
        keyboard.theme = theme
        strip.theme = theme
    }

    /** Прозрачная полоса над строкой подсказок для окошек верхнего ряда, px. */
    val popupZone: Int get() = (24 * density).toInt()

    private fun stripHeightPx(): Int = ((if (compact) 40 else 48) * density).toInt()
    private fun stripBandPx(): Int = ((if (compact) 16 else 20) * density).toInt()
    private fun keysHeightPx(): Int = ((if (compact) 40 else 54) * density * 4).toInt()

    /** Высота строки над клавишами: строка подсказок или своя строка панели. */
    private fun barHeightPx(): Int = if (topBar != null) topBarHeight else stripHeightPx()

    /** Вместо строки подсказок - своя строка (null - вернуть строку подсказок). */
    fun showTopBar(bar: View?, heightPx: Int) {
        topBar?.let { removeView(it) }
        topBar = bar
        topBarHeight = heightPx
        if (bar != null) addView(bar, indexOfChild(keyboard))
        strip.visibility = if (bar == null) VISIBLE else GONE
        // нижняя полоска строки подсказок нужна клавишам, только когда видна сама строка
        keyboard.stripBand = if (bar == null) stripBandPx().toFloat() else 0f
        trail.offsetY = keyboard.stripBand
        requestLayout()
    }

    /** Панель на месте клавиш (coverStrip - и строки над ними); null - убрать панель. */
    fun showPanel(view: View?, coverStrip: Boolean) {
        panel?.let { removeView(it) }
        panel = view
        panelCoversStrip = coverStrip
        if (view != null) addView(view, indexOfChild(popup))
        requestLayout()
    }

    /** Верх видимой клавиатуры (под прозрачной полосой) в координатах этой View. */
    val keyboardTop: Int get() = popupZone

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        // Клавиатура, созданная заново в уже открытом окне (смена темы, перезапуск процесса), отступов
        // сама не получит: окно рассылает их только при изменении. Берём их у окна сразу и просим заново.
        rootWindowInsets?.let { applyBottomInset(it) }
        requestApplyInsets()
    }

    override fun onApplyWindowInsets(insets: WindowInsets): WindowInsets {
        applyBottomInset(insets)
        return insets
    }

    private fun applyBottomInset(insets: WindowInsets) {
        // Окно клавиатуры лежит под системной полосой навигации (Android 15+): клавиши - выше неё.
        // При жестах система рисует в окне клавиатуры свою полосу с кнопками «свернуть» и «сменить
        // клавиатуру» (tappableElement, 48 dp) - клавиши встают над ней, как у Gboard.
        val bottom = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            maxOf(
                insets.getInsets(WindowInsets.Type.navigationBars()).bottom,
                insets.getInsets(WindowInsets.Type.tappableElement()).bottom,
            )
        } else {
            @Suppress("DEPRECATION")
            insets.systemWindowInsetBottom
        }
        if (bottom != bottomInset) {
            bottomInset = bottom
            requestLayout()
        }
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = MeasureSpec.getSize(widthMeasureSpec)
        val bar = barHeightPx()
        val keys = keysHeightPx()
        val height = popupZone + bar + keys + bottomInset
        fun exactly(size: Int) = MeasureSpec.makeMeasureSpec(size, MeasureSpec.EXACTLY)
        strip.measure(exactly(width), exactly(stripHeightPx()))
        topBar?.measure(exactly(width), exactly(topBarHeight))
        val band = keyboard.stripBand.toInt()
        keyboard.measure(exactly(width), exactly(keys + band))
        trail.measure(exactly(width), exactly(keys + band))
        popup.measure(exactly(width), exactly(height))
        panel?.measure(exactly(width), exactly(if (panelCoversStrip) bar + keys else keys))
        setMeasuredDimension(width, height)
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val width = r - l
        val barTop = popupZone
        val bar = barHeightPx()
        val keysTop = barTop + bar
        val keys = keysHeightPx()
        strip.layout(0, barTop, width, barTop + stripHeightPx())
        topBar?.layout(0, barTop, width, barTop + topBarHeight)
        val band = keyboard.stripBand.toInt()
        keyboard.layout(0, keysTop - band, width, keysTop + keys)
        trail.layout(0, keysTop - band, width, keysTop + keys)
        popup.layout(0, 0, width, b - t)
        panel?.layout(0, if (panelCoversStrip) barTop else keysTop, width, keysTop + keys)
    }

    override fun onDraw(canvas: Canvas) {
        // фон клавиатуры - от строки подсказок до низа, вместе с местом под полосой навигации
        canvas.drawRect(0f, popupZone.toFloat(), width.toFloat(), height.toFloat(), backgroundPaint)
    }
}
