package net.sit30.keytnos.words

import java.text.Normalizer
import java.util.Locale
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * Личная база слов: слова, которые человек набирает сам, со счётчиком употреблений (Shared/UserWords.swift на iOS).
 * Клавиатура учит базу и поднимает эти слова в подсказках и свайпе, приложение показывает списки и даёт добавлять
 * и удалять слова.
 *
 * В базу попадают только правильные слова: сами учатся слова из общего словаря клавиатуры, в его написании;
 * новое слово (имя, сленг) - только когда человек сам его добавил: в строке подсказок («+ … в мои слова»)
 * или в приложении.
 *
 * Два списка: «Мои слова» - добавленные человеком (UserWord.isOwn): названия, термины, фразы, email; подставляются
 * первыми и сами не забываются. «Выученные слова» - то, что клавиатура собрала сама.
 *
 * Время - секунды от 1 января 2001 года (точка отсчёта Apple), как на iOS и в файле «Переноса данных».
 */
object UserWords {
    val languages = listOf("ru", "en")

    /** Счётчик слова уменьшается вдвое за это время без употребления, секунды. */
    const val HALF_LIFE = 30.0 * 24 * 3600

    /** Выученных слов в базе одного языка; лишние - самые редкие (свои слова не вытесняются). */
    const val CAPACITY = 10_000

    /** Счётчик ниже этого - слово забыто (одно употребление - примерно через четыре месяца). */
    const val FORGET_BELOW = 0.05

    /** Секунд от 1 января 1970 до 1 января 2001 (Apple Date.timeIntervalSinceReferenceDate). */
    const val APPLE_EPOCH_OFFSET = 978_307_200L

    /** Сейчас, в целых секундах от 2001 года: в файлах время целое, сравнения совпадают после чтения. */
    fun now(): Double = (System.currentTimeMillis() / 1000 - APPLE_EPOCH_OFFSET).toDouble()

    /** Время базы (секунды от 2001) - в миллисекунды Unix. */
    fun toUnixMillis(time: Double): Long = ((time + APPLE_EPOCH_OFFSET) * 1000).toLong()

    /**
     * Частота 0..255 в шкале словаря AOSP по счётчику: 100 + 40·log2(1 + счётчик). Один раз - 140 (выше книжных
     * «приводит» 139 и «привело» 138), три раза - 180, пятнадцать - 255. Свои слова - всегда 255.
     */
    fun frequency(count: Double, own: Boolean): Int {
        if (own) return 255
        return min(255, (100 + 40 * (ln(1 + max(count, 0.0)) / ln(2.0))).roundToInt())
    }

    /**
     * Запись для «Моих слов» (добавляет человек): название, термин, фраза из нескольких слов, email. От 2 до 64 знаков,
     * хотя бы одна буква; кроме букв и цифр можно @ . _ - + ' ’ & и пробел между частями (не в начале и не в конце,
     * не два подряд). Буквы - только русские или только латинские. Правило общее с iOS: по нему же проверяется
     * файл «Переноса данных». Ввод человека перед проверкой - через normalizedEntry.
     */
    fun isEntry(text: String): Boolean {
        val n = text.codePointCount(0, text.length)
        if (n !in 2..64 || text.none { it.isLetter() } || language(text) == null) return false
        if (text.startsWith(' ') || text.endsWith(' ') || "  " in text) return false
        return text.all { it.isLetterOrDigit() || it in "@._-+'’& " }
    }

    /**
     * Ввод для «Моих слов»: края обрезаны, любая серия пробельных знаков между частями (пробелы, неразрывный пробел,
     * табуляция, перевод строки) - один обычный пробел.
     */
    fun normalizedEntry(text: String): String {
        val out = StringBuilder()
        var space = false
        for (c in text) {
            if (c.isWhitespace()) {
                space = true
                continue
            }
            if (space && out.isNotEmpty()) out.append(' ')
            space = false
            out.append(c)
        }
        return out.toString()
    }

    /** Слово для базы: буквы, внутри дефис или апостроф («кто-то», «don't»), от 2 до 48 знаков. */
    fun isWord(text: String): Boolean {
        if (text.length !in 2..48 || !text.first().isLetter() || !text.last().isLetter()) return false
        return text.all { it.isLetter() || it == '-' || it == '\'' || it == '’' }
    }

    /** Первая буква строчная: заглавная была только из-за начала предложения («Привет» → «привет»); «ООО» не трогается. */
    fun lowercasedFirst(text: String): String {
        if (text.isEmpty()) return text
        if (text.length > 1 && text.drop(1).none { it.isLowerCase() }) return text
        return text.substring(0, 1).lowercase(Locale.ROOT) + text.substring(1)
    }

    /**
     * Язык слова по буквам: «ru» - все буквы русские, «en» - все латинские (с надстрочными знаками: café),
     * null - смесь или другие буквы (такое слово на раскладках клавиатуры не набрать).
     */
    fun language(text: String): String? {
        val letters = text.lowercase(Locale.ROOT).filter { it.isLetter() }
        if (letters.isEmpty()) return null
        if (letters.all { it in RUSSIAN }) return "ru"
        val latin = letters.all { c ->
            Normalizer.normalize(c.toString(), Normalizer.Form.NFD).filter { it.isLetter() }.all { it in 'a'..'z' }
        }
        return if (latin) "en" else null
    }

    private const val RUSSIAN = "абвгдеёжзийклмнопрстуфхцчшщъыьэюя"
}

/** Слово базы. */
data class UserWord(
    /** Написание: строчными, если заглавная была только из-за начала предложения. */
    var surface: String,
    /** Употреблений на момент time, с затуханием (UserWords.HALF_LIFE). */
    var count: Double,
    /** Последнее употребление или правка, секунды от 2001 года. */
    var time: Double,
    /** Добавлено человеком в приложении («Мои слова»). */
    var manual: Boolean = false,
    /** Новое слово, которое человек добавил из строки подсказок клавиатуры. */
    var confirmed: Boolean = false,
) {
    fun countAt(now: Double): Double = if (now <= time) count else count * 0.5.pow((now - time) / UserWords.HALF_LIFE)

    /** Своё слово - из «Моих слов»: подставляется первым, не забывается само. */
    val isOwn: Boolean get() = manual || confirmed

    fun frequencyAt(now: Double): Int = UserWords.frequency(countAt(now), isOwn)
}

/** База одного языка: слова по ключу (слово строчными). */
class UserWordList {
    val words = HashMap<String, UserWord>()

    /** Когда база последний раз записана (секунды от 2001, 0 - ещё ни разу). */
    var saved = 0.0

    /** Человек закончил слово: счётчик +1. surface - написание для базы (словарное или подтверждённое человеком). */
    fun learn(key: String, surface: String, confirmed: Boolean, now: Double) {
        val word = words[key]?.copy() ?: UserWord(surface, 0.0, now)
        word.count = word.countAt(now) + 1
        word.time = max(word.time, now)
        word.surface = surface
        word.confirmed = word.confirmed || confirmed
        words[key] = word
    }

    /**
     * Слить слова из загрузки («Перенос данных»): счётчики не складываются, берётся больший, поэтому повторная
     * загрузка того же файла ничего не удваивает. Свои слова остаются своими.
     */
    fun mergeImported(other: Map<String, UserWord>) {
        for ((key, w) in other) {
            if (w.count <= 0 && !w.isOwn) continue
            val b = words[key]
            if (b == null) {
                words[key] = w.copy()
                continue
            }
            val t = max(b.time, w.time)
            val merged = b.copy(
                count = max(b.countAt(t), w.countAt(t)),
                surface = if (w.time > b.time) w.surface else b.surface,
                time = t,
                manual = b.manual || w.manual,
                confirmed = b.confirmed || w.confirmed,
            )
            words[key] = merged
        }
    }

    /** Убрать давно забытые слова и лишние сверх UserWords.CAPACITY (самые редкие); свои слова остаются. */
    fun prune(now: Double) {
        words.entries.removeAll { (_, w) -> !w.isOwn && (w.count <= 0 || w.countAt(now) < UserWords.FORGET_BELOW) }
        val extra = words.size - UserWords.CAPACITY
        if (extra <= 0) return
        words.entries.filter { !it.value.isOwn }.sortedBy { it.value.countAt(now) }.take(extra).forEach { words.remove(it.key) }
    }

    /**
     * #KBWORDS 1, строка «saved», затем по слову: w, ключ, написание, счётчик, время, флаги (m - добавлено вручную,
     * c - выбрано человеком, «-» - нет). Поля через табуляцию. Тот же вид, что у базы на iOS.
     */
    val text: String
        get() = buildString {
            append("#KBWORDS 1\nsaved\t").append(saved.toLong()).append('\n')
            for (key in words.keys.sorted()) {
                val w = words[key] ?: continue
                val flags = (if (w.manual) "m" else "") + (if (w.confirmed) "c" else "")
                append("w\t").append(key).append('\t').append(w.surface).append('\t')
                append(String.format(Locale.ROOT, "%.3f", w.count)).append('\t').append(w.time.toLong()).append('\t')
                append(flags.ifEmpty { "-" }).append('\n')
            }
        }

    companion object {
        fun parse(text: String): UserWordList {
            val list = UserWordList()
            for (line in text.lineSequence()) {
                val f = line.split('\t')
                when (f.firstOrNull()) {
                    "saved" -> list.saved = f.getOrNull(1)?.toDoubleOrNull() ?: 0.0
                    "w" -> {
                        if (f.size < 6 || f[1].isEmpty()) continue
                        val count = f[3].toDoubleOrNull() ?: continue
                        val time = f[4].toDoubleOrNull() ?: continue
                        list.words[f[1]] = UserWord(
                            surface = f[2].ifEmpty { f[1] }, count = count, time = time,
                            manual = 'm' in f[5], confirmed = 'c' in f[5],
                        )
                    }
                }
            }
            return list
        }
    }
}
