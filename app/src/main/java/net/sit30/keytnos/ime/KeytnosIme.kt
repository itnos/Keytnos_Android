package net.sit30.keytnos.ime

import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.res.Configuration
import android.graphics.PointF
import android.inputmethodservice.InputMethodService
import android.os.Build
import android.os.Bundle
import android.text.InputType
import android.util.Log
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InlineSuggestionsRequest
import android.view.inputmethod.InlineSuggestionsResponse
import android.view.inputmethod.InputMethodManager
import androidx.annotation.RequiresApi
import java.text.Normalizer
import net.sit30.keytnos.R
import net.sit30.keytnos.app.MainActivity
import net.sit30.keytnos.emoji.EmojiFeatureFactory
import net.sit30.keytnos.engine.SwipeGesture
import net.sit30.keytnos.engine.SwipeService
import net.sit30.keytnos.engine.TypingRequest
import net.sit30.keytnos.engine.TypingSuggester
import net.sit30.keytnos.input.ShiftState
import net.sit30.keytnos.input.TextEditor
import net.sit30.keytnos.input.TextInput
import net.sit30.keytnos.input.TypedWordRequest
import net.sit30.keytnos.keyboard.EnterLabel
import net.sit30.keytnos.keyboard.KeyFeedback
import net.sit30.keytnos.keyboard.KeyboardTheme
import net.sit30.keytnos.keyboard.KeyboardView
import net.sit30.keytnos.keyboard.SuggestionStrip
import net.sit30.keytnos.layout.GlobeMenuItem
import net.sit30.keytnos.layout.Key
import net.sit30.keytnos.layout.KeyAction
import net.sit30.keytnos.layout.KeyboardGeometry
import net.sit30.keytnos.layout.KeyboardLanguage
import net.sit30.keytnos.layout.KeyboardLayout
import net.sit30.keytnos.layout.KeyboardPage
import net.sit30.keytnos.voice.VoiceFeatureFactory
import net.sit30.keytnos.words.WordsFeatureFactory

/**
 * Клавиатура (KeyboardViewController на iOS): строка подсказок сверху, под ней клавиши.
 * Свайп: KeyboardView собирает точки и рисует след -> SwipeService распознаёт на своём потоке ->
 * TextInput вставляет слово в порядке жестов и показывает варианты замены.
 * Пробел, который держат на месте, включает режим курсора; значок микрофона справа на пробеле - голос
 * (VoiceFeature); значок справа в строке подсказок - смайлики (EmojiFeature); законченные слова учит
 * личная база (WordsFeature). Глобус меняет язык, а удержание открывает меню: настройки, свернуть, закрыть.
 */
class KeytnosIme : InputMethodService(), KeyboardHost, KeyboardView.Listener {
    private var root: KeyboardRootView? = null

    /** Предложения менеджера паролей в строке подсказок (Android 11+). */
    private val inlineAutofill: InlineAutofill? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) InlineAutofill(this) { root } else null
    private lateinit var service: SwipeService
    private lateinit var input: TextInput
    private lateinit var editorImpl: InputConnectionEditor
    private lateinit var prefs: SharedPreferences
    private var voice: VoiceFeature? = null
    private var emoji: EmojiFeature? = null
    private var words: WordsFeature? = null
    private var featuresCreated = false
    private var nextGestureId = 1

    /** Страница клавиш: буквы, «123» или «#+=». */
    private var page = KeyboardPage.LETTERS

    /** Ряд цифр над буквами (KeyboardSettings.NUMBER_ROW). */
    private var numberRow = false

    /** Знаки мелко над буквами, долгое нажатие ставит знак (KeyboardSettings.EXTRA_SYMBOLS). */
    private var extraSymbols = false

    /** Звук и виброотклик нажатия клавиш (экран «Звуки и вибрации» приложения). */
    private val feedback by lazy { KeyFeedback(this) }

    /** Настройку меняет приложение (тот же процесс): клавиатура перестраивается сразу. Ссылка держит слушателя живым. */
    private val settingsListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == KeyboardSettings.NUMBER_ROW) applyNumberRow()
        if (key == KeyboardSettings.EXTRA_SYMBOLS) applyExtraSymbols()
    }

    override var language: KeyboardLanguage = KeyboardLanguage.RUSSIAN
        private set(value) {
            field = value
            prefs.edit().putString(KeyboardSettings.LANGUAGE, value.code).apply()
        }

    // region Жизненный цикл

    override fun onCreate() {
        super.onCreate()
        prefs = KeyboardSettings.preferences(this)
        language = KeyboardLanguage.fromCode(prefs.getString(KeyboardSettings.LANGUAGE, null))
        numberRow = prefs.getBoolean(KeyboardSettings.NUMBER_ROW, false)
        extraSymbols = prefs.getBoolean(KeyboardSettings.EXTRA_SYMBOLS, false)
        prefs.registerOnSharedPreferenceChangeListener(settingsListener)
        service = SwipeService(this)
        editorImpl = InputConnectionEditor(this)
        input = TextInput(editorImpl)
        input.onShiftChange = { shift ->
            if (emoji?.isSearching != true) root?.keyboard?.shiftState = shift  // запрос поиска - строчными
        }
        input.onSuggestionsChange = { slots -> root?.strip?.show(slots) }
        input.onTypedWordChange = { request -> suggest(request) }
        input.onWordCommitted = { word -> if (editorImpl.learningAllowed) words?.learn(word) }
        input.onWordReverted = { word -> words?.revert(word) }
        service.onStateChange = { state -> Log.i(SwipeService.TAG, "состояние движка: $state") }
    }

    override fun onCreateInputView(): View {
        val view = KeyboardRootView(this)
        root = view
        view.keyboard.listener = this
        view.keyboard.onKeyDown = { key, repeated -> feedback.keyDown(key, repeated) }
        view.keyboard.onKeyHeld = { feedback.keyHeld() }
        view.strip.onSelect = { word -> input.choose(word) }
        view.strip.onLongPress = { text -> words?.longPress(text) }
        view.strip.onEmoji = { emoji?.open() }
        if (!featuresCreated) {
            featuresCreated = true
            voice = VoiceFeatureFactory.create(this)
            emoji = EmojiFeatureFactory.create(this)
            words = WordsFeatureFactory.create(this)
        }
        view.keyboard.micVisible = voice != null
        view.strip.emojiVisible = emoji != null
        applyAppearance()
        view.numberRow = numberRow
        view.keyboard.layoutModel = layoutFor(page)
        return view
    }

    override fun onStartInputView(info: EditorInfo, restarting: Boolean) {
        super.onStartInputView(info, restarting)
        applyAppearance()
        root?.keyboard?.enterLabel = enterLabel(info)
        root?.keyboard?.swipeEnabled = !editorImpl.isPassword
        if (!restarting) {
            // числовые и телефонные поля открываются на цифрах, остальные - на буквах
            val inputClass = info.inputType and InputType.TYPE_MASK_CLASS
            page = if (inputClass == InputType.TYPE_CLASS_NUMBER || inputClass == InputType.TYPE_CLASS_PHONE ||
                inputClass == InputType.TYPE_CLASS_DATETIME
            ) KeyboardPage.SYMBOLS else KeyboardPage.LETTERS
            root?.keyboard?.layoutModel = layoutFor(page)
            input.reset()
        } else {
            input.contextDidChange()
        }
        words?.reload(language)
    }

    override fun onFinishInputView(finishingInput: Boolean) {
        super.onFinishInputView(finishingInput)
        inlineAutofill?.clear()
        root?.keyboard?.cancelTouches()
        voice?.keyboardHidden()
        emoji?.keyboardHidden()
        words?.save()
    }

    override fun onUpdateSelection(
        oldSelStart: Int, oldSelEnd: Int, newSelStart: Int, newSelEnd: Int,
        candidatesStart: Int, candidatesEnd: Int,
    ) {
        super.onUpdateSelection(oldSelStart, oldSelEnd, newSelStart, newSelEnd, candidatesStart, candidatesEnd)
        input.contextDidChange()
        voice?.fieldChanged()
    }

    /** Окошки над верхним рядом выходят на прозрачную полосу: приложению отдаётся только сама клавиатура. */
    override fun onComputeInsets(outInsets: Insets) {
        super.onComputeInsets(outInsets)
        val view = root ?: return
        if (!isInputViewShown || view.visibility != View.VISIBLE) return
        val location = IntArray(2)
        view.getLocationInWindow(location)
        val top = location[1] + view.keyboardTop
        outInsets.contentTopInsets = top
        outInsets.visibleTopInsets = top
        outInsets.touchableInsets = Insets.TOUCHABLE_INSETS_REGION
        outInsets.touchableRegion.set(0, top, view.width, location[1] + view.height)
    }

    /** Во весь экран (в альбомной) клавиатура не раскрывается: поле приложения остаётся видно. */
    override fun onEvaluateFullscreenMode(): Boolean = false

    @RequiresApi(Build.VERSION_CODES.R)
    override fun onCreateInlineSuggestionsRequest(uiExtras: Bundle): InlineSuggestionsRequest? =
        inlineAutofill?.request(uiExtras, root?.theme ?: KeyboardTheme.make(this))

    @RequiresApi(Build.VERSION_CODES.R)
    override fun onInlineSuggestionsResponse(response: InlineSuggestionsResponse): Boolean =
        inlineAutofill?.response(response) ?: false

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        applyAppearance()
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        voice?.trimMemory()
        emoji?.trimMemory()
    }

    override fun onDestroy() {
        prefs.unregisterOnSharedPreferenceChangeListener(settingsListener)
        voice?.release()
        service.close()
        super.onDestroy()
    }

    // endregion

    // region Вид

    /** Тема по системе (светлая или тёмная) и ориентация. */
    private fun applyAppearance() {
        val view = root ?: return
        val theme = KeyboardTheme.make(this)
        if (theme != view.theme) view.theme = theme
        val compact = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        if (compact != view.compact) view.compact = compact
        voice?.appearanceChanged()
        emoji?.appearanceChanged()
    }

    /** Значок клавиши ввода по полю: «Найти», «Отправить», «Далее», «Готово» или новая строка. */
    private fun enterLabel(info: EditorInfo): EnterLabel {
        if (emoji?.isSearching == true) return EnterLabel(R.drawable.ic_key_done)
        if (info.imeOptions and EditorInfo.IME_FLAG_NO_ENTER_ACTION != 0) return EnterLabel()
        return when (info.imeOptions and EditorInfo.IME_MASK_ACTION) {
            EditorInfo.IME_ACTION_SEARCH -> EnterLabel(R.drawable.ic_key_search)
            EditorInfo.IME_ACTION_SEND -> EnterLabel(R.drawable.ic_key_send)
            EditorInfo.IME_ACTION_GO, EditorInfo.IME_ACTION_NEXT -> EnterLabel(R.drawable.ic_key_go)
            EditorInfo.IME_ACTION_PREVIOUS -> EnterLabel(R.drawable.ic_key_previous)
            EditorInfo.IME_ACTION_DONE -> EnterLabel(R.drawable.ic_key_done)
            else -> EnterLabel()
        }
    }

    private fun setPage(newPage: KeyboardPage) {
        page = newPage
        root?.keyboard?.layoutModel = layoutFor(newPage)
    }

    private fun layoutFor(page: KeyboardPage): KeyboardLayout = KeyboardLayout.forPage(page, language, numberRow, extraSymbols)

    /** Включили или выключили ряд цифр над буквами: клавиши - на ряд выше или ниже, раскладка - заново. */
    private fun applyNumberRow() {
        val value = prefs.getBoolean(KeyboardSettings.NUMBER_ROW, false)
        if (value == numberRow) return
        numberRow = value
        root?.numberRow = value
        root?.keyboard?.layoutModel = layoutFor(page)
    }

    /** Включили или выключили знаки над буквами: та же раскладка со знаками или без них. */
    private fun applyExtraSymbols() {
        val value = prefs.getBoolean(KeyboardSettings.EXTRA_SYMBOLS, false)
        if (value == extraSymbols) return
        extraSymbols = value
        root?.keyboard?.layoutModel = layoutFor(page)
    }

    /** Другой язык: клавиши просто перерисовываются, без анимации; со страниц знаков - сразу буквы. */
    private fun changeLanguage(newLanguage: KeyboardLanguage) {
        language = newLanguage
        setPage(KeyboardPage.LETTERS)
        words?.reload(newLanguage)
    }

    // endregion

    // region KeyboardView.Listener

    override fun onKey(key: Key, text: String?, point: PointF?) {
        if (emoji?.isSearching == true && emoji?.searchKey(key, text) == true) return
        when (val action = key.action) {
            is KeyAction.Page -> setPage(action.page)
            // глобус меняет язык, как свайп по пробелу; со страниц знаков сразу возвращает буквы
            KeyAction.Globe -> changeLanguage(language.switched(1))
            else -> {
                input.handleTap(key, text, point)
                // пробел на страницах знаков возвращает буквы, как в системной клавиатуре
                if (action == KeyAction.Space && page != KeyboardPage.LETTERS) setPage(KeyboardPage.LETTERS)
            }
        }
    }

    override fun onSwipeBegin() = Unit

    override fun onSwipeEnd(gesture: SwipeGesture) {
        if (gesture.size < 2) return
        val id = nextGestureId++
        if (emoji?.isSearching == true) {  // слово свайпа - в запрос поиска смайликов, не в поле
            service.recognize(gesture, id) { result ->
                TextInput.options(result.candidates).firstOrNull()?.let { emoji?.searchWord(it) }
            }
            return
        }
        input.swipeSubmitted(id)
        // задержку до слова, медиану и память пишет в журнал сам SwipeService (SwipeStats)
        service.recognize(gesture, id) { result ->
            input.swipeRecognized(result.gestureId, TextInput.options(result.candidates))
        }
    }

    override fun onSwipeCancel() = Unit

    override fun onGeometryChanged(geometry: KeyboardGeometry) {
        val view = root ?: return
        if (view.keyboard.layoutModel.page != KeyboardPage.LETTERS) return
        val centers = geometry.letterCenters
        if (centers.letters.isEmpty()) return
        // первый раз грузит движок, при смене языка - словарь, иначе только центры клавиш
        service.configure(
            view.keyboard.layoutModel.language, centers,
            geometry.lettersArea.width() / geometry.unit, geometry.lettersArea.height() / geometry.unit,
        )
    }

    override fun onSpaceSwipe(direction: Int) {
        changeLanguage(language.switched(direction))
    }

    // в поиске смайликов клавиши набирают запрос: курсор поля и голос не включаются

    override fun onCursorModeBegin() {
        if (emoji?.isSearching != true) input.beginCursorMode()
    }

    override fun onCursorMove(columns: Int, lines: Int) {
        if (emoji?.isSearching != true) input.moveCursor(columns, lines)
    }

    override fun onCursorModeEnd() {
        if (emoji?.isSearching != true) input.endCursorMode()
    }

    override fun onMicTouched() {
        if (emoji?.isSearching != true) voice?.micTouched()
    }

    override fun onVoiceHoldBegin() {
        if (emoji?.isSearching != true) voice?.holdBegan()
    }

    override fun onVoiceHoldEnd(cancelled: Boolean) {
        if (emoji?.isSearching != true) voice?.holdEnded(cancelled)
    }

    override fun onGlobeMenu(item: GlobeMenuItem) {
        when (item) {
            GlobeMenuItem.SETTINGS -> openApp(null)
            GlobeMenuItem.HIDE_KEYBOARD -> requestHideSelf(0)
            GlobeMenuItem.NEXT_KEYBOARD -> switchToNextKeyboard()
        }
    }

    /** «Закрыть» в меню глобуса: следующая клавиатура системы, а если её нет - системный выбор клавиатуры. */
    private fun switchToNextKeyboard() {
        val imm = getSystemService(InputMethodManager::class.java)
        val switched = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            switchToNextInputMethod(false)
        } else {
            val token = window?.window?.attributes?.token
            @Suppress("DEPRECATION")
            token != null && imm.switchToNextInputMethod(token, false)
        }
        if (!switched) imm.showInputMethodPicker()
    }

    // endregion

    // region Подсказки при наборе

    /** Подсказки к слову, набранному нажатиями: ломаная через точки нажатий уходит в движок (TypingSuggester). */
    private fun suggest(request: TypedWordRequest) {
        if (editorImpl.isPassword) return  // в пароле подсказок нет: набранное не уходит даже в движок
        val geometry = root?.keyboard?.geometry
        val centers = geometry?.letterCenters
        val keys = centers?.letters.orEmpty()
        val points = ArrayList<PointF>()
        for ((i, c) in request.text.withIndex()) {
            val point = request.points.getOrNull(i)
            if (point != null) {
                points.add(point)
            } else {
                val k = keyIndex(c, keys)
                if (k >= 0 && centers != null) points.add(PointF(centers.x[k], centers.y[k]))  // буква стояла в поле раньше
            }
        }
        if (points.size != request.text.length) points.clear()  // не все буквы нашлись на клавишах: без движка
        val density = resources.displayMetrics.density
        val areaW = (geometry?.lettersArea?.width() ?: (396 * density)) / density
        val areaH = (geometry?.lettersArea?.height() ?: (162 * density)) / density
        val (x, y, t) = TypingSuggester.gesture(points, areaW, areaH)
        val typing = TypingRequest(
            request.id, request.text,
            FloatArray(points.size) { points[it].x }, FloatArray(points.size) { points[it].y }, x, y, t,
        )
        service.suggest(typing) { result -> input.typedSuggestionsArrived(result.id, result.options) }
    }

    // endregion

    // region KeyboardHost

    override val context: Context get() = this
    override val theme: KeyboardTheme get() = root?.theme ?: KeyboardTheme.make(this)
    override val isCompact: Boolean get() = root?.compact ?: false
    override val editor: TextEditor get() = editorImpl
    override val textInput: TextInput get() = input
    override val strip: SuggestionStrip get() = root!!.strip
    override val geometry: KeyboardGeometry? get() = root?.keyboard?.geometry
    override val swipeService: SwipeService get() = service

    override fun switchLanguage() {
        changeLanguage(language.switched(1))
    }

    override fun showTopBar(bar: View?, heightPx: Int) {
        root?.showTopBar(bar, heightPx)
    }

    override fun showPanel(panel: View?, coverStrip: Boolean) {
        root?.showPanel(panel, coverStrip)
    }

    override fun showKeys(visible: Boolean) {
        root?.keyboard?.animate()?.alpha(if (visible) 1f else 0f)?.setDuration(200)?.start()
    }

    override fun haptic() {
        feedback.keyHeld()  // по настройке «Виброотклик клавиш», как режим курсора
    }

    override fun openApp(screen: String?) {
        words?.save()
        val intent = Intent(this, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        if (screen != null) intent.putExtra(MainActivity.EXTRA_SCREEN, screen)
        startActivity(intent)
    }

    override fun textChanged() {
        input.contextDidChange()
    }

    override fun refreshKeys() {
        val view = root ?: return
        if (page != KeyboardPage.LETTERS) setPage(KeyboardPage.LETTERS)
        view.keyboard.shiftState = if (emoji?.isSearching == true) ShiftState.OFF else input.shift
        currentInputEditorInfo?.let { view.keyboard.enterLabel = enterLabel(it) }
    }

    // endregion

    companion object {

        /** Клавиша буквы: заглавные, «ё», «ъ» и буквы со знаками (é) - по своей основной клавише. */
        fun keyIndex(c: Char, keys: String): Int {
            var s = c.lowercaseChar()
            if (s == 'ё') s = 'е' else if (s == 'ъ') s = 'ь'
            val i = keys.indexOf(s)
            if (i >= 0) return i
            val base = Normalizer.normalize(s.toString(), Normalizer.Form.NFD).firstOrNull() ?: return -1
            return keys.indexOf(base)
        }
    }
}
