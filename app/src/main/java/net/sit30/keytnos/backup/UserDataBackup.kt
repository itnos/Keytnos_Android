package net.sit30.keytnos.backup

import android.icu.text.BreakIterator
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import org.json.JSONArray
import org.json.JSONObject
import net.sit30.keytnos.words.UserWords

/**
 * Файл «Переноса и очистки данных» (UserDataBackup.swift на iOS): всё, что накопилось в клавиатуре, или его часть -
 * свои слова, выученные слова, история смайликов, настройки. JSON `keytnos-backup` версии 1, общий с iOS:
 * файл с iPhone загружается здесь и наоборот (на iOS формат - Shared/UserDataBackup.swift в Keytnos_iOS).
 * Время слов и смайликов - секунды от 1 января 2001 года (точка отсчёта Apple), как на iOS.
 */
class UserDataBackup(
    val created: Date = Date(),
    /** Версия приложения, которое выгрузило файл («0.1.0 (1)»). */
    val app: String? = null,
    val ownWords: List<Word>? = null,
    val learnedWords: List<Word>? = null,
    val emoji: List<Emoji>? = null,
    val settings: Settings? = null,
) {
    class Word(
        /** ru или en: база, в которой слово лежит. */
        val language: String,
        /** Написание, как в тексте. */
        val word: String,
        val count: Double,
        val time: Double,
        /** Добавлено в приложении («Мои слова»). */
        val manual: Boolean = false,
        /** Добавлено из строки подсказок клавиатуры. */
        val confirmed: Boolean = false,
    )

    class Emoji(val emoji: String, val count: Double, val time: Double)

    /**
     * learning - «Учиться на моих словах», profanity - «Нецензурные слова», numberRow - «Ряд цифр над буквами»,
     * extraSymbols - «Дополнительные символы», sound - «Звуки», haptics - «Виброотклик клавиш», hapticStrength -
     * «Сила виброотклика», 0..1 (null - в файле нет, его выгрузила старая сборка).
     */
    class Settings(
        val learning: Boolean,
        val profanity: Boolean? = null,
        val numberRow: Boolean? = null,
        val extraSymbols: Boolean? = null,
        val sound: Boolean? = null,
        val haptics: Boolean? = null,
        val hapticStrength: Double? = null,
    )

    /** Файл не читается: текст для человека. */
    class ReadError(message: String) : Exception(message)

    /** JSON с отступами, ключи по алфавиту - как пишет iOS. */
    fun encoded(): String {
        val root = JSONObject()
        app?.let { root.put("app", it) }
        root.put("created", isoFormat().format(created))
        emoji?.let { list ->
            root.put("emoji", JSONArray(list.map { e ->
                JSONObject().put("count", rounded(e.count)).put("emoji", e.emoji).put("time", e.time.toLong())
            }))
        }
        root.put("format", FORMAT)
        learnedWords?.let { root.put("learnedWords", wordsArray(it)) }
        ownWords?.let { root.put("ownWords", wordsArray(it)) }
        settings?.let { s ->
            val json = JSONObject()
            s.extraSymbols?.let { json.put("extraSymbols", it) }
            s.haptics?.let { json.put("haptics", it) }
            s.hapticStrength?.let { json.put("hapticStrength", Math.round(it * 100) / 100.0) }
            json.put("learning", s.learning)
            s.numberRow?.let { json.put("numberRow", it) }
            s.profanity?.let { json.put("profanity", it) }
            s.sound?.let { json.put("sound", it) }
            root.put("settings", json)
        }
        root.put("version", VERSION)
        return root.toString(2) + "\n"
    }

    private fun wordsArray(words: List<Word>) = JSONArray(words.map { w ->
        JSONObject().apply {
            if (w.confirmed) put("confirmed", true)
            put("count", rounded(w.count))
            put("language", w.language)
            if (w.manual) put("manual", true)
            put("time", w.time.toLong())
            put("word", w.word)
        }
    })

    /** Счёт с тремя знаками после запятой, как в файлах базы. */
    private fun rounded(value: Double): Double = Math.round(value * 1000) / 1000.0

    companion object {
        const val FORMAT = "keytnos-backup"
        const val VERSION = 1

        private fun isoFormat() = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.ROOT).apply {
            timeZone = TimeZone.getTimeZone("UTC")
        }

        /**
         * Прочитать файл и отбросить записи, которые клавиатура всё равно не приняла бы (как UserDataBackup.decode на iOS).
         * Не наш файл или более новая версия - ReadError с текстом для человека.
         */
        fun decode(text: String): UserDataBackup {
            val root = try {
                JSONObject(text)
            } catch (e: Exception) {
                throw ReadError("Это не файл с данными Keytnos.")
            }
            if (root.optString("format") != FORMAT || !root.has("version")) throw ReadError("Это не файл с данными Keytnos.")
            val version = root.optInt("version", Int.MAX_VALUE)
            if (version > VERSION) throw ReadError("Файл выгружен более новой версией Keytnos: сначала обновите приложение.")
            val created = root.optString("created").takeIf { it.isNotEmpty() }?.let {
                runCatching { isoFormat().parse(it) }.getOrNull()
            } ?: Date(0)
            val own = root.optJSONArray("ownWords")?.let { words(it) }?.filter { w ->
                UserWords.isEntry(w.word) && UserWords.language(w.word) == w.language
            }
            val learned = root.optJSONArray("learnedWords")?.let { words(it) }?.filter { w ->
                w.language in UserWords.languages && UserWords.isWord(w.word) && w.count > 0
            }
            val emoji = root.optJSONArray("emoji")?.let { array ->
                (0 until array.length()).mapNotNull { i ->
                    val o = array.optJSONObject(i) ?: return@mapNotNull null
                    val e = o.optString("emoji")
                    val count = o.optDouble("count", Double.NaN)
                    val time = o.optDouble("time", Double.NaN)
                    if (e.isEmpty() || graphemes(e) > 4 || !count.isFinite() || count <= 0 || !time.isFinite()) null
                    else Emoji(e, count, time)
                }
            }
            val settings = root.optJSONObject("settings")?.let { s ->
                val keys = listOf("learning", "profanity", "numberRow", "extraSymbols", "sound", "haptics", "hapticStrength")
                if (keys.none { s.has(it) }) null
                else Settings(
                    s.optBoolean("learning", true),
                    if (s.has("profanity")) s.optBoolean("profanity", true) else null,
                    if (s.has("numberRow")) s.optBoolean("numberRow", false) else null,
                    if (s.has("extraSymbols")) s.optBoolean("extraSymbols", false) else null,
                    if (s.has("sound")) s.optBoolean("sound", false) else null,
                    if (s.has("haptics")) s.optBoolean("haptics", true) else null,
                    s.optDouble("hapticStrength", Double.NaN).takeIf { it.isFinite() }?.coerceIn(0.0, 1.0),
                )
            }
            return UserDataBackup(created, root.optString("app").ifEmpty { null }, own, learned, emoji, settings)
        }

        private fun words(array: JSONArray): List<Word> = (0 until array.length()).mapNotNull { i ->
            val o = array.optJSONObject(i) ?: return@mapNotNull null
            val count = o.optDouble("count", Double.NaN)
            val time = o.optDouble("time", Double.NaN)
            val word = o.optString("word")
            if (word.isEmpty() || !count.isFinite() || !time.isFinite()) null
            else Word(o.optString("language"), word, maxOf(count, 0.0), time, o.optBoolean("manual", false), o.optBoolean("confirmed", false))
        }

        private fun graphemes(text: String): Int {
            val it = BreakIterator.getCharacterInstance()
            it.setText(text)
            var n = 0
            while (it.next() != BreakIterator.DONE) n++
            return n
        }
    }
}
