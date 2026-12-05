package net.sit30.keyboard.input

import android.graphics.PointF
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import net.sit30.keyboard.engine.SwipeCandidate
import net.sit30.keyboard.layout.Key
import net.sit30.keyboard.layout.KeyAction

/**
 * Всё, что клавиатура делает с текстом поля: порядок действий, пробелы вокруг слов свайпа,
 * заглавные буквы, замена слова вариантом, стирание слова свайпа одним нажатием и подсказки
 * к слову, набранному нажатиями. Перенос TextInput.swift с iOS.
 *
 * Порядок. Слово свайпа приходит с потока движка через миллисекунды после отпускания пальца.
 * Нажатия, сделанные за это время, и следующие свайпы встают в очередь и применяются строго
 * после него, поэтому слова не переставляются при быстром наборе.
 *
 * Режим курсора (палец держит пробел): сдвиги курсора тоже идут через очередь, курсор ведёт CursorController.
 * Когда курсор переставили (в режиме курсора или тапом в текст) и слово сейчас не набирается, строка
 * подсказок показывает варианты к слову у курсора, выбор заменяет это слово целиком.
 *
 * Все вызовы - с главного потока.
 */
class TextInput(private val editor: TextEditor) {
    var onShiftChange: ((ShiftState) -> Unit)? = null

    /** Строка подсказок: три места (слева, в середине, справа); пустой список - убрать подсказки. */
    var onSuggestionsChange: ((List<Suggestion?>) -> Unit)? = null

    /** Слово, набранное нажатиями, изменилось: нужны подсказки к нему (ответ - typedSuggestionsArrived). */
    var onTypedWordChange: ((TypedWordRequest) -> Unit)? = null

    /**
     * Слово закончено (пробел, знак, ввод, следующее слово, выбор варианта, поле очищено после отправки):
     * его учит личная база. Стёртое сразу после свайпа не учится.
     */
    var onWordCommitted: ((CommittedWord) -> Unit)? = null

    /** «Стереть» сразу после конца слова вернуло это слово под курсор: выученное отменить. */
    var onWordReverted: ((CommittedWord) -> Unit)? = null

    var shift: ShiftState = ShiftState.OFF
        private set(value) {
            if (field != value) {
                field = value
                onShiftChange?.invoke(value)
            }
        }

    /** Shift включён самой клавиатурой (начало предложения), а не человеком. */
    private var shiftIsAuto = false
    private var lastShiftTap = 0L
    private var lastSpaceTap = 0L

    /** Последнее слово свайпа, которое ещё можно заменить вариантом или стереть целиком. */
    private class SwipedWord(
        var text: String,
        val leadingSpace: Boolean,
        val capitalized: Boolean,
        val allCaps: Boolean,
        /** Заглавная из-за начала предложения (Shift включила клавиатура). */
        val autoCapitalized: Boolean,
        /** Варианты в порядке движка. */
        val options: List<String>,
    )

    private var swiped: SwipedWord? = null

    /** Слово перед курсором, которое набирается нажатиями: подсказки к нему просит контроллер. */
    private class TypedWord(
        var text: String,
        val points: MutableList<PointF?>,
        /** Первая буква набрана с Shift, который включила клавиатура. */
        val autoCapitalized: Boolean = false,
        var id: Int = 0,
    )

    private var typed: TypedWord? = null
    private var nextTypedId = 1

    /** Последнее законченное слово: если «стереть» вернёт его под курсор, выученное отменяется. */
    private var lastCommitted: CommittedWord? = null

    private sealed interface Pending {
        class KeyPress(val key: Key, val text: String?, val point: PointF?) : Pending

        /** Смайлик из панели смайликов. */
        class Emoji(val emoji: String) : Pending
        class Swipe(val id: Int, val options: List<String>?) : Pending

        /** Сдвиг курсора в режиме курсора: ждёт слова свайпа, начатого раньше. */
        class Cursor(val columns: Int, val lines: Int) : Pending
        data object CursorEnd : Pending
    }

    private val pending = ArrayList<Pending>()

    /** Режим курсора: палец держит пробел. Курсор ведёт CursorController, он появляется при первом сдвиге. */
    private var inCursorMode = false
    private var cursor: CursorController? = null

    /** Слово у курсора, когда курсор переставили: подсказки к нему, выбор заменяет его целиком. */
    private class CursorWord(var before: String, var after: String, val id: Int) {
        val text: String get() = before + after
    }

    private var cursorWord: CursorWord? = null
    private val handler = Handler(Looper.getMainLooper())
    private val cursorWordUpdate = Runnable { updateCursorWord() }

    // region Входящие действия

    /** point - где было нажатие (0..1, как точки свайпа): по нему движок исправляет опечатки. */
    fun handleTap(key: Key, text: String?, point: PointF? = null) {
        if (key.action == KeyAction.Shift) {  // Shift меняет только состояние, ждать слов свайпа ему незачем
            toggleShift()
            return
        }
        if (pending.isEmpty()) apply(key, text, point) else pending.add(Pending.KeyPress(key, text, point))
    }

    /** Смайлик из панели: встаёт в очередь, как нажатие (после слов свайпа, которые ещё распознаются). */
    fun insertEmoji(emoji: String) {
        if (pending.isEmpty()) applyEmoji(emoji) else pending.add(Pending.Emoji(emoji))
    }

    /** Жест отправлен в движок: место для его слова в очереди. */
    fun swipeSubmitted(id: Int) {
        pending.add(Pending.Swipe(id, null))
    }

    /**
     * Пришли варианты для жеста id (пустой список - ничего не распознано).
     * Возвращает true, если слово этого жеста вставлено прямо сейчас.
     */
    fun swipeRecognized(id: Int, options: List<String>): Boolean {
        val index = pending.indexOfFirst { it is Pending.Swipe && it.id == id }
        if (index < 0) return false
        pending[index] = Pending.Swipe(id, options)
        return drain(id)
    }

    /**
     * Пришли варианты к набранному слову id (лучший первым, в написании словаря; регистр подгоняется здесь).
     * Строка: если лучший вариант не совпал с набранным - слева набранное в кавычках, в середине лучший,
     * справа следующий; если совпал - он в середине, по бокам следующие.
     */
    fun typedSuggestionsArrived(id: Int, options: List<String>) {
        cursorWord?.let { word ->
            if (word.id == id) {
                showCursorSuggestions(word, options)
                return
            }
        }
        val word = typed ?: return
        if (word.id != id || !context().endsWith(word.text)) return
        val list = casedOptions(options, word.text)
        val best = list.firstOrNull()
        if (best == null) {
            onSuggestionsChange?.invoke(emptyList())
            return
        }
        val rest = list.drop(1).filter { it != word.text }.map { Suggestion(it) }
        if (best == word.text) {
            onSuggestionsChange?.invoke(listOf(rest.getOrNull(0), Suggestion(best), rest.getOrNull(1)))
        } else {
            onSuggestionsChange?.invoke(listOf(Suggestion(word.text, quoted = true), Suggestion(best), rest.getOrNull(0)))
        }
    }

    /** Человек выбрал вариант в строке подсказок. */
    fun choose(option: String) {
        cursorWord?.let { word ->
            // пока палец ведёт курсор, вариант не выбирается: слово под курсором ещё меняется
            if (!inCursorMode && pending.isEmpty()) replaceCursorWord(word, option)
            return
        }
        val word = typed
        if (word != null && pending.isEmpty() && context().endsWith(word.text)) {
            // слово, набранное нажатиями: заменить выбранным и поставить пробел, как системная клавиатура
            editor.batch {
                if (option != word.text) {
                    editor.deleteBefore(word.text.length)
                    editor.insert(option)
                }
                // после email и в полях почты и адресов пробел не нужен
                if (!keepsCase(option) && !editor.isEmailOrUrl) editor.insert(" ")
            }
            // выбрал своё написание в кавычках - это слово человека, оно сразу идёт в подсказки
            commit(option, word.autoCapitalized, confirmed = option == word.text)
            clearTyped()
            updateAutoShift()
            return
        }
        val current = swiped
        if (!pending.isEmpty() || current == null || !context().endsWith(current.text)) {
            clearSwipe()
            return
        }
        val text = if (keepsCase(option)) option else cased(option, current.capitalized, current.allCaps)
        editor.batch {
            editor.deleteBefore(current.text.length)
            editor.insert(text)
        }
        current.text = text
        publishSuggestions()
    }

    /** Текст поля изменился не нами (курсор переставили, приложение поменяло текст), или сообщение о нашей правке. */
    fun contextDidChange() {
        val ctx = context()
        swiped?.let { if (!ctx.endsWith(it.text)) clearSwipe() }  // слово свайпа осталось в тексте: учится
        typed?.let { word ->
            if (!ctx.endsWith(word.text)) {
                // поле очистилось - сообщение отправлено, последнее слово закончено; курсор ушёл - слово не дописано
                if (ctx.isEmpty() && editor.textAfterCursor(1).isEmpty()) commit(word.text, word.autoCapitalized)
                clearTyped()
            }
        }
        updateAutoShift()
        // курсор переставили (тапом в текст или после режима курсора), а слово сейчас не набирается:
        // подсказки к слову у курсора, как у системной клавиатуры
        if (typed == null && swiped == null && !inCursorMode && cursor == null && pending.isEmpty()) {
            scheduleCursorWordUpdate(CURSOR_WORD_FIELD_DELAY_MS)
        }
    }

    /** Новое поле (или клавиатуру открыли снова): всё, что относилось к прежнему, забыть. */
    fun reset() {
        pending.clear()
        swiped = null
        typed = null
        lastCommitted = null
        inCursorMode = false
        cursor = null
        handler.removeCallbacks(cursorWordUpdate)
        cursorWord = null
        shiftIsAuto = false
        shift = ShiftState.OFF
        onSuggestionsChange?.invoke(emptyList())
        updateAutoShift()
    }

    // endregion

    // region Режим курсора

    /** Палец держит пробел: клавиатура стала тачпадом. */
    fun beginCursorMode() {
        inCursorMode = true
    }

    /** Палец в режиме курсора сдвинулся: columns знаков вбок (плюс - вправо), lines строк (плюс - вниз). */
    fun moveCursor(columns: Int, lines: Int) {
        if (columns == 0 && lines == 0) return
        if (pending.isEmpty()) {
            applyCursorMove(columns, lines)
            return
        }
        val last = pending.lastOrNull()
        if (last is Pending.Cursor) {
            pending[pending.size - 1] = Pending.Cursor(last.columns + columns, last.lines + lines)
        } else {
            pending.add(Pending.Cursor(columns, lines))
        }
    }

    /** Палец поднят: режим курсора кончился, курсор остаётся, где стоит. */
    fun endCursorMode() {
        inCursorMode = false
        if (pending.isEmpty()) finishCursorMode() else pending.add(Pending.CursorEnd)
    }

    private fun applyCursorMove(columns: Int, lines: Int) {
        if (cursor == null) {
            // первый сдвиг: слово свайпа остаётся в тексте и учится, недописанное нажатиями - нет
            clearSwipe()
            clearTyped()
            clearCursorWord()
            cursor = CursorController(editor)
        }
        if (cursor?.move(columns, lines) == true) scheduleCursorWordUpdate(CURSOR_WORD_DELAY_MS)
    }

    private fun finishCursorMode() {
        if (cursor == null) return
        cursor = null
        // поле обрабатывает стрелки не сразу: слово у курсора и Shift - чуть позже, по тексту поля
        scheduleCursorWordUpdate(CURSOR_WORD_DELAY_MS)
        handler.postDelayed({ updateAutoShift() }, CURSOR_WORD_DELAY_MS)
    }

    private fun scheduleCursorWordUpdate(delayMs: Long) {
        handler.removeCallbacks(cursorWordUpdate)
        handler.postDelayed(cursorWordUpdate, delayMs)
    }

    /**
     * Слово у курсора по тексту поля. Новое слово - запрос подсказок (ответ приходит в typedSuggestionsArrived),
     * курсор не у слова - строка пустеет.
     */
    private fun updateCursorWord() {
        handler.removeCallbacks(cursorWordUpdate)
        if (typed != null || swiped != null || !pending.isEmpty()) return
        val (before, after) = fieldWordAroundCursor()
        val text = before + after
        if (text.isEmpty()) {
            clearCursorWord()
            return
        }
        cursorWord?.let { word ->
            if (word.text == text) {
                // курсор сдвинулся внутри того же слова: подсказки те же, меняется только место курсора в нём
                word.before = before
                word.after = after
                return
            }
        }
        val word = CursorWord(before, after, nextTypedId++)
        cursorWord = word
        onTypedWordChange?.invoke(TypedWordRequest(word.id, text, List(text.length) { null }))
    }

    /**
     * Буквы слова у курсора по тексту поля. Если выделено одно слово целиком, оно и есть слово у курсора;
     * часть слова, несколько слов или знаки - слова у курсора нет.
     */
    private fun fieldWordAroundCursor(): Pair<String, String> {
        val selected = editor.selectedText()
        val before = trailingWord(editor.textBeforeCursor(64))
        val after = leadingWord(editor.textAfterCursor(64))
        if (selected.isEmpty()) return before to after
        if (!selected.all { it.isLetter() } || before.isNotEmpty() || after.isNotEmpty()) return "" to ""
        return selected to ""
    }

    private fun clearCursorWord() {
        handler.removeCallbacks(cursorWordUpdate)
        if (cursorWord == null) return
        cursorWord = null
        onSuggestionsChange?.invoke(emptyList())
    }

    /**
     * Строка для слова у курсора: само слово выделено (оно уже в тексте), по бокам варианты замены.
     * Если лучший вариант другой (похоже на опечатку), слово слева в кавычках, вариант в середине.
     */
    private fun showCursorSuggestions(word: CursorWord, options: List<String>) {
        val list = casedOptions(options, word.text)
        val best = list.firstOrNull()
        if (best == null) {
            onSuggestionsChange?.invoke(emptyList())
            return
        }
        val rest = list.drop(1).filter { it != word.text }.map { Suggestion(it) }
        if (best == word.text) {
            onSuggestionsChange?.invoke(listOf(rest.getOrNull(0), Suggestion(word.text, isCurrent = true), rest.getOrNull(1)))
        } else {
            onSuggestionsChange?.invoke(
                listOf(Suggestion(word.text, quoted = true, isCurrent = true), Suggestion(best), rest.getOrNull(0)),
            )
        }
    }

    /** Выбран вариант к слову у курсора: слово заменяется целиком, курсор встаёт за ним. */
    private fun replaceCursorWord(word: CursorWord, option: String) {
        clearCursorWord()
        // в поле у курсора должно стоять то же слово, что в строке подсказок
        val (before, after) = fieldWordAroundCursor()
        if (option == word.text || before != word.before || after != word.after) return
        val hasSelection = editor.selectedText().isNotEmpty()
        val textBeforeWord = if (hasSelection) context() else context().dropLast(word.before.length)
        editor.batch {
            if (!hasSelection) editor.deleteAround(word.before.length, word.after.length)
            editor.insert(option)
        }
        commit(option, isAutoCapitalized(option, textBeforeWord + option))
    }

    // endregion

    // region Применение

    private fun drain(id: Int): Boolean {
        var applied = false
        while (pending.isNotEmpty()) {
            when (val first = pending[0]) {
                is Pending.KeyPress -> {
                    pending.removeAt(0)
                    apply(first.key, first.text, first.point)
                }
                is Pending.Emoji -> {
                    pending.removeAt(0)
                    applyEmoji(first.emoji)
                }
                is Pending.Swipe -> {
                    val options = first.options ?: return applied  // ждём слово этого жеста
                    pending.removeAt(0)
                    insertSwipe(options)
                    if (first.id == id) applied = true
                }
                is Pending.Cursor -> {
                    pending.removeAt(0)
                    applyCursorMove(first.columns, first.lines)
                }
                Pending.CursorEnd -> {
                    pending.removeAt(0)
                    finishCursorMode()
                }
            }
        }
        return applied
    }

    private fun apply(key: Key, keyText: String?, point: PointF?) {
        clearCursorWord()  // клавиша: подсказки к слову у курсора больше не нужны
        when (val action = key.action) {
            is KeyAction.Letter, is KeyAction.Symbol -> {
                var text = keyText ?: return
                if (action is KeyAction.Letter && shift != ShiftState.OFF) text = text.uppercase(java.util.Locale.ROOT)
                // знак препинания заканчивает слово, набранное нажатиями; дефис, апостроф и цифра - нет:
                // слово может продолжаться («кто-то»), такое в личную базу не идёт
                if (text.isNotEmpty() && endsWord(text[0])) commitTyped()
                // буква или цифра сразу после слова свайпа - это новое слово: ставим пробел
                swiped?.let { if (context().endsWith(it.text) && text.isNotEmpty() && isWordCharacter(text[0])) text = " $text" }
                editor.insert(text)
                clearSwipe()
                if (shift == ShiftState.ON) {
                    shift = ShiftState.OFF
                    shiftIsAuto = false
                }
                if (text.lastOrNull()?.isLetter() == true) typedLetterAdded(point) else clearTyped()  // цифра или знак закончили слово
            }
            KeyAction.Space -> {
                commitTyped()
                val now = SystemClock.uptimeMillis()
                val ctx = context()
                // двойной пробел после слова - точка и пробел, как в системной клавиатуре
                if (now - lastSpaceTap < DOUBLE_SPACE_MS && ctx.endsWith(" ") && ctx.length >= 2 && isWordCharacter(ctx[ctx.length - 2])) {
                    editor.batch {
                        editor.deleteBefore(1)
                        editor.insert(". ")
                    }
                    lastSpaceTap = 0
                } else {
                    editor.insert(" ")
                    lastSpaceTap = now
                }
                clearSwipe()
                clearTyped()
            }
            KeyAction.Enter -> {
                commitTyped()
                editor.enter()
                clearSwipe()
                clearTyped()
            }
            KeyAction.Backspace -> {
                val word = swiped
                if (word != null && context().endsWith(word.text)) {
                    // первое «стереть» после свайпа убирает слово целиком вместе с нашим пробелом; такое не учится
                    var count = word.text.length
                    if (word.leadingSpace && context().dropLast(count).endsWith(" ")) count += 1
                    editor.deleteBefore(count)
                    clearSwipe(learn = false)
                } else {
                    editor.deleteBackward()
                }
                revertIfUnfinished()
                typedLetterRemoved()
            }
            KeyAction.Shift, KeyAction.Globe, is KeyAction.Page -> Unit
        }
        updateAutoShift()
    }

    /**
     * Смайлик заканчивает слово, набранное нажатиями (оно учится, как перед знаком). Сразу после слова свайпа
     * смайлик идёт через пробел, как следующее слово свайпа: пробелы между словами свайпа ставит клавиатура.
     */
    private fun applyEmoji(emoji: String) {
        clearCursorWord()
        commitTyped()
        var text = emoji
        swiped?.let { if (context().endsWith(it.text)) text = " $text" }
        editor.insert(text)
        clearSwipe()
        clearTyped()
        updateAutoShift()
    }

    private fun insertSwipe(options: List<String>) {
        val best = options.firstOrNull() ?: return
        clearCursorWord()
        commitTyped()  // слово, набранное нажатиями прямо перед свайпом, закончено
        typed = null   // слово свайпа начинает новое слово; строку займут его подсказки
        swiped?.let { previous ->  // свайп за свайпом: прежнее слово осталось в тексте
            swiped = null
            commit(previous.text, previous.autoCapitalized)
        }
        val needsSpace = needsSpace(context())
        val allCaps = shift == ShiftState.LOCKED
        val capitalized = shift == ShiftState.ON
        val text = cased(best, capitalized, allCaps)
        editor.insert((if (needsSpace) " " else "") + text)
        swiped = SwipedWord(text, needsSpace, capitalized, allCaps, capitalized && shiftIsAuto, options)
        if (shift == ShiftState.ON) {
            shift = ShiftState.OFF
            shiftIsAuto = false
        }
        updateAutoShift()
        publishSuggestions()
    }

    /** Слово свайпа больше не заменить вариантом. learn - оно осталось в тексте (не стёрто сразу) и учится. */
    private fun clearSwipe(learn: Boolean = true) {
        val word = swiped ?: return
        swiped = null
        if (learn) commit(word.text, word.autoCapitalized)
        onSuggestionsChange?.invoke(emptyList())
    }

    // endregion

    // region Личная база

    private fun commit(text: String, autoCapitalized: Boolean, confirmed: Boolean = false) {
        val word = CommittedWord(text, explicitCase = !autoCapitalized, confirmed = confirmed)
        lastCommitted = word
        onWordCommitted?.invoke(word)
    }

    /** Слово, набранное нажатиями, закончено (вызывать до вставки пробела или знака). */
    private fun commitTyped() {
        val word = typed ?: return
        if (context().endsWith(word.text)) commit(word.text, word.autoCapitalized)
    }

    /** После «стереть»: если под курсор вернулось последнее законченное слово, оно снова не дописано. */
    private fun revertIfUnfinished() {
        val word = lastCommitted ?: return
        if (trailingWord(context()) != word.text) return
        lastCommitted = null
        onWordReverted?.invoke(word)
    }

    /**
     * Заглавная первая буква слова в конце text объяснима началом предложения (её поставил бы
     * автоматический Shift): тогда в личную базу слово идёт строчными.
     */
    private fun isAutoCapitalized(word: String, text: String): Boolean {
        if (word.firstOrNull()?.isUpperCase() != true || !text.endsWith(word)) return false
        return shouldCapitalize(text.dropLast(word.length))
    }

    private fun publishSuggestions() {
        val word = swiped
        if (word == null) {
            onSuggestionsChange?.invoke(emptyList())
            return
        }
        // варианты в регистре слова свайпа: «За» в начале предложения - по бокам «Зав», «Зам», а не «зав», «зам»
        val alternatives = ArrayList<String>()
        for (option in word.options) {
            val variant = if (keepsCase(option)) option else cased(option, word.capitalized, word.allCaps)
            if (variant != word.text && variant !in alternatives) alternatives.add(variant)
        }
        onSuggestionsChange?.invoke(
            listOf(alternatives.getOrNull(0)?.let { Suggestion(it) }, Suggestion(word.text, isCurrent = true), alternatives.getOrNull(1)?.let { Suggestion(it) }),
        )
    }

    // endregion

    // region Слово, набранное нажатиями

    /** После буквы: слово перед курсором выросло на неё или началось новое - нужны подсказки. */
    private fun typedLetterAdded(point: PointF?) {
        val ctx = context()
        val word = trailingWord(ctx)
        if (word.isEmpty()) {
            clearTyped()
            return
        }
        val current = typed
        if (current != null && word.length == current.text.length + 1 && word.startsWith(current.text)) {
            current.text = word
            current.points.add(point)
        } else {
            val points = MutableList<PointF?>(word.length - 1) { null }
            points.add(point)
            typed = TypedWord(word, points, isAutoCapitalized(word, ctx))
        }
        requestTypedSuggestions()
    }

    /** После «стереть»: слово перед курсором укоротилось или курсор вернулся к концу прежнего слова. */
    private fun typedLetterRemoved() {
        val ctx = context()
        val word = trailingWord(ctx)
        if (word.isEmpty()) {
            clearTyped()
            return
        }
        val current = typed
        if (current != null && current.text.length == word.length + 1 && current.text.startsWith(word)) {
            current.text = word
            if (current.points.isNotEmpty()) current.points.removeAt(current.points.size - 1)
        } else if (current?.text != word) {
            typed = TypedWord(word, MutableList(word.length) { null }, isAutoCapitalized(word, ctx))
        }
        requestTypedSuggestions()
    }

    private fun requestTypedSuggestions() {
        val word = typed ?: return
        word.id = nextTypedId++
        onTypedWordChange?.invoke(TypedWordRequest(word.id, word.text, word.points.toList()))
    }

    private fun clearTyped() {
        if (typed == null) return
        typed = null
        onSuggestionsChange?.invoke(emptyList())
    }

    // endregion

    // region Shift

    private fun toggleShift() {
        val now = SystemClock.uptimeMillis()
        shift = when {
            now - lastShiftTap < DOUBLE_SHIFT_MS && shift == ShiftState.ON -> ShiftState.LOCKED
            shift == ShiftState.OFF -> ShiftState.ON
            else -> ShiftState.OFF
        }
        lastShiftTap = now
        shiftIsAuto = false
    }

    /** Shift по началу предложения (и выключить, если его включила клавиатура, а предложение уже идёт). */
    fun updateAutoShift() {
        if (shift == ShiftState.LOCKED) return
        val should = shouldCapitalize(context())
        if (should && shift == ShiftState.OFF) {
            shift = ShiftState.ON
            shiftIsAuto = true
        } else if (!should && shift == ShiftState.ON && shiftIsAuto) {
            shift = ShiftState.OFF
            shiftIsAuto = false
        }
    }

    /** Нужна ли заглавная у слова, перед которым стоит before (правило поля: предложения, слова, всё, ничего). */
    private fun shouldCapitalize(before: String): Boolean = when (editor.capsMode) {
        CapsMode.NONE -> false
        CapsMode.CHARACTERS -> true
        CapsMode.WORDS -> before.lastOrNull()?.isWhitespace() ?: true
        CapsMode.SENTENCES -> {
            val last = before.lastOrNull()
            when {
                last == null -> true
                last == '\n' -> true
                last != ' ' -> false
                else -> {
                    val end = before.trimEnd(' ').lastOrNull()
                    end == null || end in ".!?…" || end == '\n'
                }
            }
        }
    }

    // endregion

    // region Помощники

    private fun context(): String = editor.textBeforeCursor()

    /** Варианты в регистре слова text (с заглавной, все заглавные), без повторов; email - как записан. */
    private fun casedOptions(options: List<String>, text: String): List<String> {
        val allCaps = text.length > 1 && text == text.uppercase() && text != text.lowercase()
        val capitalized = !allCaps && (text.firstOrNull()?.isUpperCase() ?: false)
        val list = ArrayList<String>()
        for (option in options) {
            val variant = if (keepsCase(option)) option else cased(option, capitalized, allCaps)
            if (variant !in list) list.add(variant)
        }
        return list
    }

    private fun cased(word: String, capitalized: Boolean, allCaps: Boolean): String = when {
        allCaps -> word.uppercase()
        capitalized && word.isNotEmpty() -> word.substring(0, 1).uppercase() + word.substring(1)
        else -> word
    }

    companion object {
        /** Подсказки к слову у курсора просятся, когда курсор постоял столько (во время движения строка не мелькает). */
        private const val CURSOR_WORD_DELAY_MS = 150L

        /** Поле сообщает о сдвигах курсора с опозданием: слово у курсора берётся, когда оно затихло. */
        private const val CURSOR_WORD_FIELD_DELAY_MS = 300L
        private const val DOUBLE_SPACE_MS = 450L
        private const val DOUBLE_SHIFT_MS = 300L

        /** Варианты для подсказок из кандидатов движка: сначала все написания лучшего слова, потом остальные, без повторов. */
        fun options(candidates: List<SwipeCandidate>): List<String> {
            val out = ArrayList<String>()
            candidates.forEachIndexed { i, candidate ->
                for (surface in if (i == 0) candidate.surfaces.ifEmpty { listOf(candidate.word) } else listOf(candidate.word)) {
                    if (surface !in out) out.add(surface)
                }
            }
            return out
        }

        /** Нужен ли пробел перед словом свайпа: не нужен в начале поля, после пробела и открывающих скобок, кавычек, дефиса. */
        fun needsSpace(text: String): Boolean {
            val last = text.lastOrNull() ?: return false
            if (last.isWhitespace()) return false
            return last !in "([{«„“\"'/-"
        }

        fun isWordCharacter(c: Char): Boolean = c.isLetter() || c.isDigit()

        /** Запись вроде email («Мои слова»): ставится как записана, без смены регистра и без пробела после. */
        fun keepsCase(option: String): Boolean = option.contains('@')

        /** Знак, после которого слово закончено. Дефис, апостроф, цифры, @ и подчёркивание слово не заканчивают. */
        fun endsWord(c: Char): Boolean = c in ".,!?;:…)]}»“”\"/"

        /** Буквы прямо перед курсором - слово, которое сейчас набирается. */
        fun trailingWord(text: String): String = text.takeLastWhile { it.isLetter() }

        /** Буквы прямо после курсора - продолжение слова, в котором стоит курсор. */
        fun leadingWord(text: String): String = text.takeWhile { it.isLetter() }
    }
}
