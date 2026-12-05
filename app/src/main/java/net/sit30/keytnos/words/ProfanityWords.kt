package net.sit30.keytnos.words

import android.content.Context
import android.util.Log

/**
 * Нецензурные слова (assets/ru_profanity.txt, тот же файл у iOS): формы слов с частотами в шкале словаря AOSP.
 * В общем словаре клавиатуры их почти нет. Пока включён переключатель «Нецензурные слова» (UserWordsStore.profanity,
 * по умолчанию включён), PersonalDictionary отдаёт их движку вместе с личной базой: они распознаются свайпом,
 * подсказываются и учатся, как обычные слова. Выключен - не подсказываются, и выученные из них тоже.
 */
object ProfanityWords {
    /** Язык списка: только русский. */
    const val LANGUAGE = "ru"

    private const val ASSET = "ru_profanity.txt"
    private const val TAG = "KeytnosWords"

    /** Слово строчными -> написание и частота 0..255. */
    class Entry(val surface: String, val frequency: Int)

    @Volatile
    private var loaded: Map<String, Entry>? = null

    /** Весь список (читается из assets один раз). */
    fun all(context: Context): Map<String, Entry> {
        loaded?.let { return it }
        val words = HashMap<String, Entry>()
        try {
            context.applicationContext.assets.open(ASSET).bufferedReader().useLines { lines ->
                for (line in lines) {
                    if (line.isBlank() || line.startsWith("#")) continue
                    val tab = line.indexOf('\t')
                    if (tab <= 0) continue
                    val surface = line.substring(0, tab)
                    val frequency = line.substring(tab + 1).trim().toIntOrNull()?.coerceIn(0, 255) ?: continue
                    val key = surface.lowercase()
                    val have = words[key]
                    if (have == null || have.frequency < frequency) words[key] = Entry(surface, frequency)
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "не прочитан $ASSET", e)
        }
        loaded = words
        return words
    }

    fun entry(context: Context, key: String): Entry? = all(context)[key]
}
