package net.sit30.keytnos.words

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Личная база слов на телефоне - одна на клавиатуру и приложение. На Android они - один процесс, поэтому
 * в отличие от iOS (App Group, у каждого файла один писатель, правки приложения отдельным файлом) база живёт
 * в памяти здесь, а файлы пишет только этот объект: `files/user_words/ru.words`, `en.words` (тот же текстовый
 * вид, что у iOS) и `settings` (выключатели «Учиться на моих словах» и «Нецензурные слова»).
 *
 * Звать с главного потока. Запись в файлы - на своём потоке, целым файлом через переименование.
 */
object UserWordsStore {
    private const val TAG = "KeytnosWords"

    private var dir: File? = null
    private val lists = HashMap<String, UserWordList>()
    private val revisions = HashMap<String, Long>()
    private val dirty = HashSet<String>()
    private var learningFlag = true
    private var profanityFlag = true
    private val writer = Executors.newSingleThreadExecutor { Thread(it, "KeytnosWords") }
    private val main = Handler(Looper.getMainLooper())

    /** Растёт при каждой правке: экраны приложения перерисовываются по нему. */
    private val versionFlow = MutableStateFlow(0L)
    val version: StateFlow<Long> = versionFlow.asStateFlow()

    /** Правки из приложения (добавить, изменить, удалить, очистить): клавиатура отдаёт базу языка движку заново. */
    private val appEditListeners = CopyOnWriteArrayList<(String) -> Unit>()

    fun init(context: Context) {
        if (dir != null) return
        val folder = File(context.applicationContext.filesDir, "user_words")
        dir = folder
        for (language in UserWords.languages) {
            val file = File(folder, "$language.words")
            lists[language] = if (file.isFile) UserWordList.parse(file.readText()) else UserWordList()
            revisions[language] = 0
        }
        readSettings(File(folder, "settings"))
        Log.i(TAG, "личная база: ru ${lists["ru"]?.words?.size ?: 0}, en ${lists["en"]?.words?.size ?: 0}, учиться $learningFlag, мат $profanityFlag")
    }

    // region Чтение

    /** Слово языка по ключу (строчными), копия. */
    fun word(language: String, key: String): UserWord? = lists[language]?.words?.get(key)?.copy()

    /** Все слова языка, копия. */
    fun words(language: String): Map<String, UserWord> =
        lists[language]?.words?.mapValues { it.value.copy() } ?: emptyMap()

    /** Номер правки базы языка: изменился - базу пора отдать движку заново. */
    fun revision(language: String): Long = revisions[language] ?: 0

    /** Когда база записывалась в последний раз (секунды от 2001, 0 - ни разу). */
    fun lastSaved(): Double = lists.values.maxOfOrNull { it.saved } ?: 0.0

    /** «Учиться на моих словах». */
    var learning: Boolean
        get() = learningFlag
        set(value) {
            if (value == learningFlag) return
            learningFlag = value
            writeSettings()
            bump(null)
        }

    /**
     * «Нецензурные слова» (ProfanityWords), по умолчанию включено. Смена - правка базы русского языка для движка:
     * клавиатура отдаёт её заново.
     */
    var profanity: Boolean
        get() = profanityFlag
        set(value) {
            if (value == profanityFlag) return
            profanityFlag = value
            writeSettings()
            bump(ProfanityWords.LANGUAGE)
            notifyAppEdit(ProfanityWords.LANGUAGE)
        }

    // endregion

    // region Правки клавиатуры (движку слова отдаёт сама клавиатура)

    /** Человек закончил слово (или добавил своё из строки подсказок, confirmed): счётчик +1. Ответ - новое слово. */
    fun learn(language: String, key: String, surface: String, confirmed: Boolean): UserWord? {
        val list = lists[language] ?: return null
        list.learn(key, surface, confirmed, UserWords.now())
        changed(language)
        return list.words[key]?.copy()
    }

    /** Вернуть слово, каким оно было до последнего learn («стереть» сразу после конца слова). */
    fun restore(language: String, key: String, before: UserWord?) {
        val list = lists[language] ?: return
        if (before == null) list.words.remove(key) else list.words[key] = before.copy()
        changed(language)
    }

    /** Забыть слово (долгое нажатие на подсказку). */
    fun forget(language: String, key: String) {
        val list = lists[language] ?: return
        if (list.words.remove(key) != null) changed(language)
        save()
    }

    // endregion

    // region Правки приложения

    /** Добавить в «Мои слова» (в базу языка, чьи буквы у записи). */
    fun addOwn(text: String) {
        val language = UserWords.language(text) ?: return
        val list = lists[language] ?: return
        val key = text.lowercase()
        val now = UserWords.now()
        val word = list.words[key]?.copy() ?: UserWord(text, 0.0, now)
        word.surface = text
        word.manual = true
        word.confirmed = true
        if (now > word.time) {
            word.count = word.countAt(now)
            word.time = now
        }
        list.words[key] = word
        changed(language)
        save()
        notifyAppEdit(language)
    }

    /**
     * Изменить своё слово: старая запись уходит, новая (text, уже проверенная UserWords.isEntry) встаёт на её место -
     * в базу языка, чьи буквы у записи («Москва» → «Moscow» переезжает из ru в en). Счётчик употреблений сохраняется,
     * отметки - как у добавленного здесь. Совпадение с другим своим словом проверяет экран до вызова.
     */
    fun editOwn(language: String, key: String, text: String) {
        val newLanguage = UserWords.language(text) ?: return
        val old = lists[language]?.words?.get(key) ?: return
        val list = lists[newLanguage] ?: return
        val newKey = text.lowercase()
        val now = UserWords.now()
        lists[language]?.words?.remove(key)
        val other = list.words[newKey]  // то же слово, уже выученное клавиатурой: счёт - больший из двух
        list.words[newKey] = UserWord(
            surface = text,
            count = maxOf(old.countAt(now), other?.countAt(now) ?: 0.0),
            time = maxOf(now, old.time, other?.time ?: 0.0),
            manual = true,
            confirmed = true,
        )
        changed(language)
        if (newLanguage != language) changed(newLanguage)
        save()
        notifyAppEdit(language)
        if (newLanguage != language) notifyAppEdit(newLanguage)
    }

    fun remove(language: String, key: String) {
        val list = lists[language] ?: return
        if (list.words.remove(key) == null) return
        changed(language)
        save()
        notifyAppEdit(language)
    }

    /** Очистить персонализацию языка: выученное уходит, «Мои слова» остаются. */
    fun clearLearned(language: String) {
        val list = lists[language] ?: return
        if (!list.words.entries.removeAll { !it.value.isOwn }) return
        changed(language)
        save()
        notifyAppEdit(language)
    }

    /** Загрузка из файла («Перенос данных»): слова сливаются без удвоения. */
    fun importWords(language: String, words: Map<String, UserWord>) {
        val list = lists[language] ?: return
        list.mergeImported(words)
        changed(language)
        save()
        notifyAppEdit(language)
    }

    /** Удалить «Мои слова» языка (очистка в «Переносе данных»). */
    fun clearOwn(language: String) {
        val list = lists[language] ?: return
        if (!list.words.entries.removeAll { it.value.isOwn }) return
        changed(language)
        save()
        notifyAppEdit(language)
    }

    fun addAppEditListener(listener: (String) -> Unit) {
        appEditListeners.add(listener)
    }

    fun removeAppEditListener(listener: (String) -> Unit) {
        appEditListeners.remove(listener)
    }

    private fun notifyAppEdit(language: String) {
        for (listener in appEditListeners) main.post { listener(language) }
    }

    // endregion

    // region Файлы

    /** Записать изменившиеся базы (клавиатура закрывается, каждые 20 выученных слов, правки приложения). */
    fun save() {
        val folder = dir ?: return
        if (dirty.isEmpty()) return
        val now = UserWords.now()
        val texts = dirty.mapNotNull { language ->
            val list = lists[language] ?: return@mapNotNull null
            list.prune(now)
            list.saved = now
            language to list.text
        }
        dirty.clear()
        for ((language, text) in texts) writeAtomically(File(folder, "$language.words"), text)
        bump(null)
    }

    private fun changed(language: String) {
        dirty.add(language)
        bump(language)
    }

    private fun bump(language: String?) {
        if (language != null) revisions[language] = (revisions[language] ?: 0) + 1
        versionFlow.value = versionFlow.value + 1
    }

    private fun writeAtomically(file: File, text: String) {
        writer.execute {
            try {
                file.parentFile?.mkdirs()
                val temp = File(file.parentFile, file.name + ".tmp")
                temp.writeText(text)
                if (!temp.renameTo(file)) throw java.io.IOException("не переименовать ${temp.name}")
            } catch (e: Exception) {
                Log.e(TAG, "не записан ${file.name}", e)
            }
        }
    }

    /** #KBSETTINGS 1, затем строки «имя<TAB>0 или 1»: learning, profanity. Нет файла или строки - включено. */
    private fun readSettings(file: File) {
        if (!file.isFile) return
        for (line in file.readLines()) {
            val f = line.split('\t')
            if (f.size != 2) continue
            when (f[0]) {
                "learning" -> learningFlag = f[1] != "0"
                "profanity" -> profanityFlag = f[1] != "0"
            }
        }
    }

    private fun writeSettings() {
        val folder = dir ?: return
        val text = "#KBSETTINGS 1\nlearning\t${if (learningFlag) 1 else 0}\nprofanity\t${if (profanityFlag) 1 else 0}\n"
        writeAtomically(File(folder, "settings"), text)
    }

    // endregion
}
