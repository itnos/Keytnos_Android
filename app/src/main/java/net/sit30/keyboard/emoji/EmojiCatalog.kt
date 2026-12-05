package net.sit30.keyboard.emoji

import android.content.Context
import android.graphics.Paint
import android.os.SystemClock
import android.util.Log
import java.text.Normalizer

/**
 * Разделы панели смайликов - как во вкладках системных клавиатур: смайлы и люди, животные, еда, спорт,
 * транспорт, предметы, символы, флаги. Номер раздела - второе поле emoji.tsv (tools/build_emoji.py).
 */
enum class EmojiSection(val title: String) {
    SMILEYS("Смайлы и люди"),
    ANIMALS("Животные и природа"),
    FOOD("Еда и напитки"),
    ACTIVITY("Спорт и занятия"),
    TRAVEL("Путешествия и места"),
    OBJECTS("Предметы"),
    SYMBOLS("Символы"),
    FLAGS("Флаги"),
}

/**
 * Все смайлики панели из assets/emoji.tsv (делает tools/build_emoji.py из данных Unicode в ThirdParty/UnicodeEmoji):
 * порядок CLDR, разделы и слова для поиска на русском и английском.
 * Смайлики, которых нет в шрифте телефона, не показываются (Paint.hasGlyph): система нарисовала бы их
 * двумя-тремя значками или пустым квадратом.
 */
class EmojiCatalog private constructor(
    /** Смайлики по разделам (EmojiSection), в порядке панели. */
    val sections: List<List<String>>,
    private val entries: List<Entry>,
) {
    /** Строка emoji.tsv: смайлик, слова названия и ключевые слова (через пробел). */
    private class Entry(val emoji: String, val name: String, val keywords: String)

    /** Порядковый номер смайлика в каталоге: при равных очках поиска раньше тот, что раньше в панели. */
    private val order = HashMap<String, Int>(entries.size * 2).also { map ->
        entries.forEachIndexed { i, entry -> map[entry.emoji] = i }
    }

    private var index: SearchIndex? = null

    /** Есть ли смайлик в панели (история могла остаться от старой версии данных или другого шрифта). */
    fun contains(emoji: String): Boolean = order.containsKey(emoji)

    // region Поиск

    /**
     * Смайлики по запросу: каждое слово запроса - начало слова названия или ключевого слова (на русском
     * или английском, «ё» как «е»). Выше - совпадения с названием и целые слова. При равных очках:
     * чаще выбираемые человеком (usage), потом самые частые в мире, потом, если совпало название, более
     * короткое (на «огонь» 🔥 «огонь» раньше 🎇 «бенгальский огонь»), потом порядок панели.
     */
    fun search(query: String, limit: Int = 80, usage: (String) -> Double): List<String> {
        val tokens = words(query)
        if (tokens.isEmpty()) return emptyList()
        val index = this.index ?: buildIndex().also { this.index = it }
        var total: HashMap<Int, Match> = HashMap()
        for ((n, token) in tokens.withIndex()) {
            val matches = index.scores(token)
            if (n == 0) {
                total = matches
            } else {
                val next = HashMap<Int, Match>()
                for ((entry, match) in total) {
                    val add = matches[entry] ?: continue
                    next[entry] = Match(match.score + add.score, match.inName && add.inName)
                }
                total = next
            }
            if (total.isEmpty()) return emptyList()
        }
        class Ranked(val entry: Int, val score: Double, val usage: Double, val popular: Int, val length: Int)
        val ranked = total.map { (entry, match) ->
            val emoji = entries[entry].emoji
            val popular = POPULAR.indexOf(emoji).let { if (it < 0) POPULAR.size else it }
            Ranked(entry, match.score, usage(emoji), popular, if (match.inName) index.nameLengths[entry] else Int.MAX_VALUE)
        }.sortedWith { a, b ->
            when {
                a.score != b.score -> b.score.compareTo(a.score)
                a.usage != b.usage -> b.usage.compareTo(a.usage)
                a.popular != b.popular -> a.popular.compareTo(b.popular)
                a.length != b.length -> a.length.compareTo(b.length)
                else -> a.entry.compareTo(b.entry)
            }
        }
        return ranked.take(limit).map { entries[it.entry].emoji }
    }

    /** Индекс поиска занимает около 2 МБ: строится при первом поиске, при нехватке памяти отпускается. */
    fun releaseSearchIndex() {
        index = null
    }

    private fun buildIndex(): SearchIndex {
        val start = SystemClock.uptimeMillis()
        val table = HashMap<String, IntList>()
        val lengths = IntArray(entries.size)
        for ((i, entry) in entries.withIndex()) {
            val name = entry.name.split(' ').filter { it.isNotEmpty() }
            lengths[i] = name.size
            for (word in name) table.getOrPut(word) { IntList() }.add(i * 2 + 1)
            for (word in entry.keywords.split(' ')) {
                if (word.isNotEmpty()) table.getOrPut(word) { IntList() }.add(i * 2)
            }
        }
        val words = table.keys.toTypedArray().apply { sort() }
        val postings = Array(words.size) { table.getValue(words[it]).toArray() }
        Log.i(TAG, "индекс поиска: слов ${words.size}, ${SystemClock.uptimeMillis() - start} мс")
        return SearchIndex(words, postings, lengths)
    }

    /** Очки смайлика за слово запроса и совпало ли оно с названием. */
    private class Match(val score: Double, val inName: Boolean)

    /**
     * Все слова каталога по порядку (слова с общим началом идут подряд) и для каждого - смайлики,
     * у которых оно есть: номер смайлика * 2 + 1, если слово из названия.
     */
    private class SearchIndex(
        val words: Array<String>,
        val postings: Array<IntArray>,
        /** Сколько слов в названии каждого смайлика (русском и английском вместе). */
        val nameLengths: IntArray,
    ) {
        /**
         * Очки смайликов за одно слово запроса: слово названия целиком 4, ключевое слово целиком 3;
         * начало слова названия - от 2 до 3, ключевого - от 1 до 2, тем больше, чем больше слова уже набрано:
         * на «серд» выше «сердце» (❤️), чем «сердечками» (🥰).
         */
        fun scores(prefix: String): HashMap<Int, Match> {
            var low = 0
            var high = words.size
            while (low < high) {
                val mid = (low + high) ushr 1
                if (words[mid] < prefix) low = mid + 1 else high = mid
            }
            val keyLength = utf8Length(prefix)
            val result = HashMap<Int, Match>()
            var i = low
            while (i < words.size && words[i].startsWith(prefix)) {
                val length = utf8Length(words[i])
                val typed = keyLength.toDouble() / length
                for (posting in postings[i]) {
                    val isName = posting and 1 == 1
                    val score = if (length == keyLength) (if (isName) 4.0 else 3.0) else (if (isName) 2.0 else 1.0) + typed
                    val entry = posting shr 1
                    if (score > (result[entry]?.score ?: 0.0)) result[entry] = Match(score, isName)
                }
                i++
            }
            return result
        }
    }

    /** Растущий массив Int без упаковки (списки смайликов у слова индекса). */
    private class IntList {
        private var array = IntArray(4)
        private var size = 0

        fun add(v: Int) {
            if (size == array.size) array = array.copyOf(size * 2)
            array[size++] = v
        }

        fun toArray(): IntArray = array.copyOf(size)
    }

    // endregion

    companion object {
        const val TAG = "KeytnosEmoji"

        /**
         * Десять самых частых смайликов в мире по данным Unicode за 2021 год (блог Unicode, «Our most frequently
         * used emoji», 02.12.2021): при равных очках поиска на «сердце» первым ❤️, а не 💖.
         */
        private val POPULAR = listOf("😂", "❤️", "🤣", "👍", "😭", "🙏", "😘", "🥰", "😍", "😊")

        /**
         * Каталог из assets/emoji.tsv (около 260 КБ). Читается один раз и живёт, пока жива клавиатура.
         * Смайлики, которых нет в шрифте телефона, отбрасываются. Можно звать с любого потока.
         */
        fun load(context: Context): EmojiCatalog? {
            val start = SystemClock.uptimeMillis()
            val text = try {
                context.assets.open(ASSET).use { it.readBytes().toString(Charsets.UTF_8) }
            } catch (e: Exception) {
                Log.e(TAG, "нет $ASSET", e)
                return null
            }
            val paint = Paint()
            var hidden = 0
            val catalog = parse(text) { emoji -> paint.hasGlyph(emoji).also { if (!it) hidden++ } }
            Log.i(
                TAG,
                "каталог: смайликов ${catalog.entries.size}, нет в шрифте $hidden, ${SystemClock.uptimeMillis() - start} мс",
            )
            return catalog
        }

        private const val ASSET = "emoji.tsv"

        /** Разбор emoji.tsv: смайлик, раздел, версия Emoji, слова названия, ключевые слова; supported - есть ли в шрифте. */
        fun parse(tsv: String, supported: (String) -> Boolean): EmojiCatalog {
            val count = EmojiSection.entries.size
            val sections = List(count) { ArrayList<String>() }
            val entries = ArrayList<Entry>(2048)
            for (line in tsv.split('\n')) {
                if (line.isEmpty() || line.startsWith("#")) continue
                val fields = line.split('\t')
                if (fields.size < 5) continue
                val section = fields[1].toIntOrNull() ?: continue
                if (section !in 0 until count) continue
                val emoji = fields[0]
                if (!supported(emoji)) continue
                sections[section].add(emoji)
                entries.add(Entry(emoji, fields[3], fields[4]))
            }
            return EmojiCatalog(sections, entries)
        }

        /** Слова запроса так же, как слова в emoji.tsv: строчные, «ё» как «е», только буквы и цифры. */
        fun words(text: String): List<String> {
            val normalized = Normalizer.normalize(text, Normalizer.Form.NFC).lowercase().replace('ё', 'е')
            val result = ArrayList<String>()
            val word = StringBuilder()
            var i = 0
            while (i < normalized.length) {
                val cp = normalized.codePointAt(i)
                if (isWordChar(cp)) {
                    word.appendCodePoint(cp)
                } else if (word.isNotEmpty()) {
                    result.add(word.toString())
                    word.setLength(0)
                }
                i += Character.charCount(cp)
            }
            if (word.isNotEmpty()) result.add(word.toString())
            return result
        }

        /** Буква, цифра или знак числа (как isLetter || isNumber); знаки над буквами - часть слова. */
        private fun isWordChar(cp: Int): Boolean {
            if (Character.isLetterOrDigit(cp)) return true
            return when (Character.getType(cp).toByte()) {
                Character.LETTER_NUMBER, Character.OTHER_NUMBER,
                Character.NON_SPACING_MARK, Character.COMBINING_SPACING_MARK, Character.ENCLOSING_MARK,
                -> true
                else -> false
            }
        }

        /** Длина в байтах UTF-8: доля набранного слова считается так же, как в iOS-версии. */
        private fun utf8Length(s: String): Int {
            var n = 0
            var i = 0
            while (i < s.length) {
                val c = s[i]
                when {
                    c.code < 0x80 -> n += 1
                    c.code < 0x800 -> n += 2
                    Character.isHighSurrogate(c) && i + 1 < s.length && Character.isLowSurrogate(s[i + 1]) -> {
                        n += 4
                        i++
                    }
                    else -> n += 3
                }
                i++
            }
            return n
        }
    }
}
