package net.sit30.keyboard.engine

import net.sit30.keyboard.layout.LetterCenters

/**
 * Движок FUTO Swipe (C++ через JNI): модель-энкодер через ExecuTorch, общий словарь MappedTrie
 * и личный словарь человека. Те же возможности, что у SwipeRecognizer.h на iOS.
 *
 * Не потокобезопасен, как и сам swipe_decoder::SwipeEngine: создавать и звать только с потока
 * SwipeService (SwipeService.onEngine), не с главного.
 */
interface SwipeEngine {
    /** Буквы словаря в порядке индексов движка, например «абвгдежзийклмнопрстуфхцчшщыьэюя». */
    val letters: String
    val dictionaryWordCount: Int

    /** Новые центры клавиш (поменялись размеры клавиатуры). На раскладке должны быть все буквы словаря. */
    fun setKeys(centers: LetterCenters)

    /**
     * Другой язык: словарь и раскладка вместе (модель одна на все раскладки). Уже открытые словари
     * остаются в памяти (mmap), обратное переключение мгновенное. Личный словарь прежнего языка убирается.
     */
    fun useDictionary(dictionaryName: String, centers: LetterCenters)

    /** Личный словарь текущего языка: заменяет прежний целиком; дерево пересобирается при следующем поиске. */
    fun setPersonalWords(words: List<PersonalWord>)
    fun updatePersonalWord(word: PersonalWord)
    fun removePersonalWord(key: String)
    val personalWordCount: Int

    /**
     * Написание слова в общем словаре языка: то же слово без учёта регистра, если оно там есть
     * («москва» → «Москва»), иначе самое частое написание той же буквенной формы («еще» → «ещё»).
     * null - такого слова в общем словаре нет. Личная база учит только такие.
     */
    fun dictionarySpelling(text: String, dictionaryName: String): String?

    /** Распознаёт жест: точки x, y в 0..1, t - миллисекунды от начала. До topK кандидатов, лучший первым. */
    fun recognize(x: FloatArray, y: FloatArray, t: FloatArray, topK: Int): List<SwipeCandidate>

    /**
     * Буквенная форма текста в словаре текущего языка: строчные буквы раскладки, ё → е, ъ → ь,
     * без надстрочных знаков, дефисов и апострофов. Пустая строка - в тексте буква не с этой раскладки.
     */
    fun pathForText(text: String): String

    /** Все написания слова по убыванию частоты; пусто - такого слова нет ни в общем, ни в личном словаре. */
    fun surfacesForText(text: String): List<String>

    /** Дописывание: до limit слов, которые начинаются с prefix и длиннее него; score - частота. */
    fun completions(prefix: String, limit: Int): List<SwipeCandidate>

    /** Слова для буквенных форм (как у pathForText); форм, которых нет в словарях, в ответе нет. */
    fun wordsForPaths(paths: List<String>): List<SwipeCandidate>

    /** Дописывание для нескольких начал сразу: до limit слов на каждое начало, по частоте. */
    fun completionsForPaths(paths: List<String>, limit: Int): List<SwipeCandidate>

    /** Время последнего распознавания по этапам, миллисекунды. */
    val lastModelMs: Double
    val lastSearchMs: Double
    val lastTotalMs: Double

    /** Освободить нативную память. */
    fun close()
}
