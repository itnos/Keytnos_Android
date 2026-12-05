package net.sit30.keyboard.ime

import android.content.Context
import android.view.View
import net.sit30.keyboard.engine.SwipeService
import net.sit30.keyboard.input.CommittedWord
import net.sit30.keyboard.input.TextEditor
import net.sit30.keyboard.input.TextInput
import net.sit30.keyboard.keyboard.KeyboardTheme
import net.sit30.keyboard.keyboard.SuggestionStrip
import net.sit30.keyboard.layout.Key
import net.sit30.keyboard.layout.KeyboardGeometry
import net.sit30.keyboard.layout.KeyboardLanguage

/**
 * Что клавиатура (KeytnosIme) даёт голосу, смайликам и личной базе слов - VoiceHost и EmojiHost на iOS.
 * Все вызовы - с главного потока.
 */
interface KeyboardHost {
    val context: Context
    val theme: KeyboardTheme

    /** Альбомная ориентация: ниже ряды. */
    val isCompact: Boolean

    /** Язык клавиатуры сейчас. */
    val language: KeyboardLanguage

    /** Сменить язык клавиатуры (голос меняет язык записи и клавиш вместе); клавиши - на буквы. */
    fun switchLanguage()

    /** Поле, его текст и правила вставки. */
    val editor: TextEditor
    val textInput: TextInput

    /** Строка подсказок (варианты, заметки, вопросы). */
    val strip: SuggestionStrip

    /** Геометрия клавиш (центры для подсказок к слову, как у набранного нажатиями). */
    val geometry: KeyboardGeometry?

    /** Движок свайпа и словари (на своём потоке). */
    val swipeService: SwipeService

    /** Вместо строки подсказок - своя строка heightPx высотой (null - вернуть строку подсказок). */
    fun showTopBar(bar: View?, heightPx: Int)

    /** Панель на месте клавиш (coverStrip - и строки над ними); null - убрать, вернуть клавиши. */
    fun showPanel(panel: View?, coverStrip: Boolean)

    /** Показать или спрятать клавиши (голос: клавиши уходят под панель). */
    fun showKeys(visible: Boolean)

    /** Короткий отклик вибрацией (начало записи голоса, режим курсора). */
    fun haptic()

    /** Открыть приложение Keytnos (screen - экран, например «voice»; null - главный). */
    fun openApp(screen: String?)

    /** Поле изменили не нажатием клавиши (голос вписал фразу): обновить Shift и подсказки. */
    fun textChanged()

    /**
     * Поиск смайликов открылся или закрылся (или в нём нажат пробел): клавиши - на буквы,
     * Shift и клавиша ввода - по режиму (в поиске Shift выключен, ввод - «Готово»).
     */
    fun refreshKeys()
}

/** Голосовой ввод (папка voice/): KeytnosIme зовёт эти методы, всё остальное голос делает сам через KeyboardHost. */
interface VoiceFeature {
    /** Палец опустился на значок микрофона: можно заранее готовить запись. */
    fun micTouched()

    /** Значок держали 0,38 с: начать запись. */
    fun holdBegan()

    /** Палец, начавший запись, поднят (cancelled - касание отменила система). */
    fun holdEnded(cancelled: Boolean)

    /** Поле или курсор изменились. */
    fun fieldChanged()

    /** Клавиатура ушла с экрана. */
    fun keyboardHidden()

    /** Сменилась тема или ориентация. */
    fun appearanceChanged()

    /** Мало памяти: выгрузить движок. */
    fun trimMemory()

    /** Клавиатура уничтожена. */
    fun release()
}

/** Панель смайликов (папка emoji/). */
interface EmojiFeature {
    /** Значок смайлика в строке подсказок: открыть панель. */
    fun open()

    /** Идёт поиск смайликов: клавиши и свайп набирают запрос, а не текст поля. */
    val isSearching: Boolean

    /** Клавиша во время поиска: true - клавиша ушла в запрос. */
    fun searchKey(key: Key, text: String?): Boolean

    /** Слово свайпа во время поиска - в запрос. */
    fun searchWord(word: String)

    /** Клавиатура ушла с экрана. */
    fun keyboardHidden()

    /** Сменилась тема или ориентация. */
    fun appearanceChanged()

    /** Мало памяти: отпустить индекс поиска. */
    fun trimMemory()
}

/** Личная база слов (папка words/): обучение на наборе, «+ в мои слова», «Забыть». */
interface WordsFeature {
    /** Клавиатура открылась: перечитать базу и правки приложения, отдать слова движку. */
    fun reload(language: KeyboardLanguage)

    /** Слово закончено. */
    fun learn(word: CommittedWord)

    /** «Стереть» сразу после конца слова: отменить выученное. */
    fun revert(word: CommittedWord)

    /** Долгое нажатие на вариант в строке подсказок. */
    fun longPress(text: String)

    /** Клавиатура уходит с экрана: записать базу. */
    fun save()
}
