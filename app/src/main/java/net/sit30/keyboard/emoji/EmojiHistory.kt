package net.sit30.keyboard.emoji

import android.content.Context
import android.content.SharedPreferences
import java.util.Locale
import kotlin.math.max
import kotlin.math.pow

/**
 * История смайликов: панель открывается на ней, и чем чаще смайлик выбирают,
 * тем ближе он к левому верхнему углу - сетка заполняется по столбцам сверху вниз.
 * Счёт у смайлика тот же, что у слов персонализации: каждый выбор +1, без выборов счёт затухает вдвое
 * за месяц. Поэтому смайлик, который выбирали много раз давно, со временем уступает сегодняшним,
 * а только что выбранный встаёт впереди давних одиночных.
 *
 * Лежит в настройках «emoji» (ключ emoji.history) текстом того же вида, что файл истории смайликов
 * iOS-версии («#KBEMOJI 1», строки «e, смайлик, счёт, время»; время - секунды от 1 января 2001 года, как там).
 * Клавиатура и приложение - один процесс: «Перенос данных» в приложении правит историю через свой
 * EmojiHistory (entries, merge, clear), а клавиатура подхватывает правку сразу (слушает настройки).
 */
class EmojiHistory(private val prefs: SharedPreferences) {
    /** Смайлик истории: счёт на момент time (секунды от 1 января 2001 года). */
    class Entry(val emoji: String, val count: Double, val time: Double)

    private val items = HashMap<String, Entry>()

    /** Текст, который этот экземпляр прочитал или записал последним: свою запись перечитывать незачем. */
    private var known: String? = null

    /** Историю поменял другой экземпляр (приложение): перечитать. Ссылка нужна - настройки держат слушателей слабо. */
    private val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == null || key == KEY) reload()
    }

    init {
        reload()
        prefs.registerOnSharedPreferenceChangeListener(listener)
    }

    val isEmpty: Boolean get() = items.isEmpty()

    /** Все смайлики истории, первым - самый частый. */
    val entries: List<Entry> get() = top(Int.MAX_VALUE).map { items.getValue(it) }

    /** Смайлик выбран: счёт на сейчас плюс один. */
    fun record(emoji: String, now: Double = now()) {
        val count = items[emoji]?.let { decayed(it.count, it.time, now) } ?: 0.0
        items[emoji] = Entry(emoji, count + 1, now)
        trim(emoji, now)
        save()
    }

    /** Самые частые смайлики, первым - самый частый; при равном счёте - выбранный позже. */
    fun top(limit: Int = SHOWN, now: Double = now()): List<String> =
        items.values
            .map { Triple(it.emoji, decayed(it.count, it.time, now), it.time) }
            .sortedWith { a, b -> if (a.second != b.second) b.second.compareTo(a.second) else b.third.compareTo(a.third) }
            .take(limit)
            .map { it.first }

    /** Счёт смайлика на сейчас (0 - не выбирали): поиск ставит частые выше. */
    fun score(emoji: String, now: Double = now()): Double {
        val item = items[emoji] ?: return 0.0
        return decayed(item.count, item.time, now)
    }

    /** Загрузка из файла: у общих смайликов - больший счёт на общее время (как на iOS), без удвоения. */
    fun merge(incoming: List<Entry>) {
        for (other in incoming) {
            if (other.emoji.isEmpty() || other.count <= 0) continue
            val mine = items[other.emoji]
            items[other.emoji] = if (mine == null) other else {
                val t = max(mine.time, other.time)
                Entry(other.emoji, max(decayed(mine.count, mine.time, t), decayed(other.count, other.time, t)), t)
            }
        }
        trim(null, now())
        save()
    }

    /** Очистка истории. */
    fun clear() {
        items.clear()
        save()
    }

    /** Лишние сверх CAPACITY - с самым маленьким счётом (keeping - только что выбранный - остаётся). */
    private fun trim(keeping: String?, now: Double) {
        val extra = items.size - CAPACITY
        if (extra <= 0) return
        items.values.filter { it.emoji != keeping }
            .sortedBy { decayed(it.count, it.time, now) }
            .take(extra)
            .forEach { items.remove(it.emoji) }
    }

    private fun reload() {
        val text = prefs.getString(KEY, null).orEmpty()
        if (text == known) return
        known = text
        items.clear()
        for (line in text.split('\n')) {
            val f = line.split('\t')
            if (f.size < 4 || f[0] != "e" || f[1].isEmpty()) continue
            val count = f[2].toDoubleOrNull() ?: continue
            val time = f[3].toDoubleOrNull() ?: continue
            items[f[1]] = Entry(f[1], count, time)
        }
    }

    /** Текст истории: как EmojiHistoryFile iOS-версии, время с долями секунды (порядок выборов в одну секунду). */
    private fun text(): String = buildString {
        append("#KBEMOJI 1\n")
        for (emoji in items.keys.sorted()) {
            val item = items.getValue(emoji)
            append("e\t").append(emoji).append('\t')
            append(String.format(Locale.ROOT, "%.3f\t%.3f\n", item.count, item.time))
        }
    }

    private fun save() {
        val text = text()
        known = text
        prefs.edit().putString(KEY, text).apply()
    }

    companion object {
        /** Сколько смайликов в разделе истории: шесть столбцов по пять. */
        const val SHOWN = 30

        /** Сколько смайликов помнить: лишние - с самым маленьким счётом. */
        const val CAPACITY = 120

        /** Полураспад счёта - 30 дней. */
        private const val HALF_LIFE = 30 * 24 * 3600.0
        private const val PREFS = "emoji"
        private const val KEY = "emoji.history"

        /** Настройки, где лежит история (для клавиатуры и приложения одни и те же). */
        fun preferences(context: Context): SharedPreferences = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

        /** Секунды от 1 января 2001 года (точка отсчёта времени в iOS): unixSeconds - 978307200. */
        fun now(): Double = System.currentTimeMillis() / 1000.0 - 978_307_200.0

        private fun decayed(count: Double, time: Double, now: Double): Double =
            if (now <= time) count else count * 0.5.pow((now - time) / HALF_LIFE)
    }
}
