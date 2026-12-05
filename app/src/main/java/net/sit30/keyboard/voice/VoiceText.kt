package net.sit30.keyboard.voice

/**
 * Правила текста голосового ввода: слова tinyasr со знаками, словарное написание, заглавные по месту.
 * Без Android: проверяется отдельно от клавиатуры.
 */
object VoiceTextRules {
    /** Как поле просит ставить заглавные. */
    enum class Capitalization { NONE, WORDS, SENTENCES, ALL }

    class Parts(val lead: String, val core: String, val trail: String)

    /** Слово tinyasr со знаками вокруг: «(привет,» -> «(», «привет», «,». Дефис и апостроф внутри слова - часть слова. */
    fun split(word: String): Parts {
        val first = word.indexOfFirst(::isWordCharacter)
        val last = word.indexOfLast(::isWordCharacter)
        if (first < 0 || last < 0) return Parts(word, "", "")
        return Parts(word.substring(0, first), word.substring(first, last + 1), word.substring(last + 1))
    }

    fun isWordCharacter(c: Char): Boolean = c.isLetterOrDigit()

    class Respelled(val word: String, val knownLower: Boolean)

    /**
     * Словарное написание слова при сохранённом регистре tinyasr: «еще» -> «ещё», «москва» -> «Москва»,
     * «Еще» в начале предложения -> «Ещё», «ЕЩЕ» -> «ЕЩЁ» (только е/ё и регистр, буквы те же).
     * knownLower - словарь знает слово строчным: в середине предложения его можно писать с маленькой.
     */
    fun respell(word: String, dictionary: (String) -> String?): Respelled {
        val parts = split(word)
        if (parts.core.isEmpty() || parts.core.none { it.isLetter() }) return Respelled(word, false)
        val spelled = dictionary(parts.core) ?: return Respelled(word, false)
        if (normalized(spelled) != normalized(parts.core)) return Respelled(word, false)
        val knownLower = spelled.firstOrNull()?.let { !it.isUpperCase() } ?: false
        var core = spelled
        if (isAllCaps(parts.core)) {
            core = spelled.uppercase()
        } else if (parts.core.first().isUpperCase() && spelled.firstOrNull()?.isUpperCase() == false) {
            core = capitalizedFirst(spelled)
        }
        return Respelled(parts.lead + core + parts.trail, knownLower)
    }

    /** Для сравнения со словарём: строчные, «ё» как «е». */
    fun normalized(s: String): String = s.lowercase().replace('ё', 'е')

    fun isAllCaps(s: String): Boolean = s.length > 1 && s == s.uppercase() && s != s.lowercase()

    /** Первая буква слова (после открывающих знаков) заглавная. */
    fun capitalizedFirst(word: String): String {
        val i = word.indexOfFirst { it.isLetter() }
        if (i < 0) return word
        return word.substring(0, i) + word[i].uppercase() + word.substring(i + 1)
    }

    /** Первая буква слова строчная; аббревиатуры («МГУ») не трогаем. */
    fun lowercasedFirst(word: String): String {
        val core = split(word).core
        val i = word.indexOfFirst { it.isLetter() }
        if (isAllCaps(core) || i < 0) return word
        return word.substring(0, i) + word[i].lowercase() + word.substring(i + 1)
    }

    /** Слово заканчивает предложение: точка, вопрос, восклицание, многоточие (закрывающие кавычки и скобки не мешают). */
    fun endsSentence(word: String): Boolean {
        val trimmed = word.trimEnd { it in "\"»”')]" }
        val last = trimmed.lastOrNull() ?: return false
        return last in ".!?…"
    }

    /**
     * tinyasr ставит «...» на слово, на котором предложение оборвалось (говорящий ещё не договорил):
     * в тексте многоточие не нужно, конец фразы доводит клавиатура.
     */
    fun strippingCutOff(words: List<String>): List<String> {
        val last = words.lastOrNull() ?: return words
        if (!last.endsWith("...")) return words
        val cut = last.dropLast(3)
        return if (cut.isEmpty()) words.dropLast(1) else words.dropLast(1) + cut
    }

    /**
     * Конец надиктованного при «Готово»: запятая, точка с запятой, двоеточие уходят, точка встаёт,
     * если предложение не закончено.
     */
    fun finished(word: String): String {
        val w = word.trimEnd { it in ",;:" }
        if (w.isEmpty()) return word
        return if (endsSentence(w)) w else "$w."
    }

    /**
     * Нужен ли пробел перед надиктованным: не нужен в начале поля, после пробела, перевода строки,
     * открывающих скобок и кавычек.
     */
    fun needsSpace(after: String): Boolean {
        val last = after.lastOrNull() ?: return false
        if (last.isWhitespace()) return false
        return last !in "([{«„“\"'/-"
    }

    /** Начало предложения по тексту перед курсором (правило поля: предложения, слова, всё, ничего). */
    fun startsSentence(after: String, rule: Capitalization): Boolean = when (rule) {
        Capitalization.NONE -> false
        Capitalization.ALL, Capitalization.WORDS -> after.lastOrNull()?.let { it.isWhitespace() || it in "([{«„“\"" } ?: true
        Capitalization.SENTENCES -> {
            // пробелы и табуляции в конце не в счёт, перевод строки - начало предложения
            val trimmed = after.trimEnd { it.isWhitespace() && !isNewline(it) }
            val last = trimmed.lastOrNull()
            when {
                last == null -> true
                isNewline(last) || after.lastOrNull()?.let(::isNewline) == true -> true
                else -> last in ".!?…"
            }
        }
    }

    private fun isNewline(c: Char): Boolean = c == '\n' || c == '\r' || c == ' ' || c == ' '
}

/** Одна фраза: то, что tinyasr отдал одним «commit». */
data class VoicePhrase(
    val words: List<String>,
    /**
     * Первая фраза нового сеанса tinyasr (начало записи, «Дальше», смена языка): заглавная у неё может быть
     * только началом предложения для tinyasr, а в поле это середина предложения.
     */
    val sessionStart: Boolean,
    /** Словарь знает первое слово строчным: в середине предложения его можно писать с маленькой. */
    val firstCanLower: Boolean,
)

/**
 * Надиктованное в одном месте поля, подряд. Поле правится только через это: клавиатура помнит, что записала
 * (written), и перед любой правкой сверяет хвост поля перед курсором. Если там уже другое (курсор переставили,
 * человек печатал), место «отцепляется»: старое больше не правится, новое пишется туда, где курсор.
 * Списки фраз неизменяемые: сохранённая копия (крестик, «Вернуть») не меняется вместе с местом.
 */
class VoiceRegion(
    /** Пробел перед надиктованным поставили мы. */
    val leadingSpace: Boolean,
    /** Перед местом вставки - начало предложения: первая буква заглавная. */
    val startsSentence: Boolean,
) {
    var phrases: List<VoicePhrase> = emptyList()

    /** Что клавиатура записала в поле от этого места. */
    var written = ""
    var detached = false

    /**
     * Слова фраз с заглавной по месту: в начале предложения заглавная, первая фраза нового сеанса посреди
     * предложения - со строчной (если словарь знает слово строчным).
     */
    val displayWords: List<List<String>>
        get() {
            val result = ArrayList<List<String>>(phrases.size)
            var previous: String? = null
            for (phrase in phrases) {
                val words = phrase.words.toMutableList()
                if (words.isNotEmpty()) {
                    val start = previous?.let(VoiceTextRules::endsSentence) ?: startsSentence
                    if (start) {
                        words[0] = VoiceTextRules.capitalizedFirst(words[0])
                    } else if (phrase.sessionStart && phrase.firstCanLower) {
                        words[0] = VoiceTextRules.lowercasedFirst(words[0])
                    }
                    previous = words.last()
                }
                result.add(words)
            }
            return result
        }

    /** Как надиктованное должно стоять в поле. */
    val text: String
        get() {
            val words = displayWords.flatten()
            if (words.isEmpty()) return ""
            return (if (leadingSpace) " " else "") + words.joinToString(" ")
        }

    val isEmpty: Boolean get() = phrases.all { it.words.isEmpty() }

    /**
     * Поле перед курсором согласуется с записанным: одно из двух - хвост другого (поле может отдавать
     * не весь текст до курсора).
     */
    fun matches(context: String): Boolean =
        context.endsWith(written) || (context.isNotEmpty() && written.endsWith(context))

    /** Правка поля: сколько знаков (UTF-16) стереть перед курсором и что вписать. */
    class Edit(val delete: Int, val insert: String)

    companion object {
        /**
         * Правка, после которой из old получится new. null - стирать придётся то, чего в поле перед курсором
         * не видно или что там уже другое.
         */
        fun edit(old: String, new: String, context: String): Edit? {
            var common = 0
            while (common < old.length && common < new.length && old[common] == new[common]) common++
            // не резать пару суррогатов пополам
            if (common > 0 && common < old.length && old[common - 1].isHighSurrogate()) common--
            val removed = old.substring(common)
            if (removed.isNotEmpty() && !context.endsWith(removed)) return null
            return Edit(old.length - common, new.substring(common))
        }
    }
}
