package net.sit30.keytnos.backup

import android.content.Context
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import net.sit30.keytnos.BuildConfig
import net.sit30.keytnos.emoji.EmojiHistory
import net.sit30.keytnos.ime.KeyboardSettings
import net.sit30.keytnos.words.UserWord
import net.sit30.keytnos.words.UserWords
import net.sit30.keytnos.words.UserWordsStore

/** Часть данных в окнах «Переноса и очистки данных». */
enum class BackupPart(val title: String, val fileName: String) {
    OWN("Мои слова", "мои слова"),
    LEARNED("Выученные слова", "выученные слова"),
    EMOJI("История смайликов", "смайлики"),
    SETTINGS("Настройки", "настройки");

    companion object {
        /** Что можно очистить: настройки не удаляются. */
        val clearable = listOf(OWN, LEARNED, EMOJI)
    }
}

/**
 * Данные «Переноса и очистки данных» (BackupModel в BackupView.swift на iOS): что выгружать, как загруженное ложится
 * в базу, как работает очистка. На Android клавиатура и приложение - один процесс: загрузка и очистка правят базу слов
 * (UserWordsStore) и историю смайликов (EmojiHistory) сразу, и клавиатура видит их тут же.
 */
class BackupModel(context: Context) {
    private val app = context.applicationContext

    init {
        UserWordsStore.init(app)
    }

    /** Всё, что есть сейчас, как файл переноса. */
    fun current(): UserDataBackup {
        val own = ArrayList<UserDataBackup.Word>()
        val learned = ArrayList<UserDataBackup.Word>()
        for (language in UserWords.languages) {
            for (w in UserWordsStore.words(language).toSortedMap().values) {
                val word = UserDataBackup.Word(language, w.surface, w.count, w.time, w.manual, w.confirmed)
                if (w.isOwn) own.add(word) else if (w.count > 0) learned.add(word)
            }
        }
        val emoji = EmojiHistory(EmojiHistory.preferences(app)).entries
            .map { UserDataBackup.Emoji(it.emoji, it.count, it.time) }
            .sortedBy { it.emoji }
        return UserDataBackup(
            app = "${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})",
            ownWords = own, learnedWords = learned, emoji = emoji,
            settings = UserDataBackup.Settings(
                UserWordsStore.learning, UserWordsStore.profanity, KeyboardSettings.numberRow(app), KeyboardSettings.extraSymbols(app),
                KeyboardSettings.sound(app), KeyboardSettings.haptics(app),
                Math.round(KeyboardSettings.hapticStrength(app) * 100.0) / 100.0,
            ),
        )
    }

    /** Файл с выбранными частями и имя для него: «Keytnos 2026-12-05.json» или с частями, если взято не всё. */
    fun export(parts: Set<BackupPart>): Pair<String, String> {
        val now = current()
        val backup = UserDataBackup(
            created = Date(),
            app = now.app,
            ownWords = now.ownWords.takeIf { BackupPart.OWN in parts },
            learnedWords = now.learnedWords.takeIf { BackupPart.LEARNED in parts },
            emoji = now.emoji.takeIf { BackupPart.EMOJI in parts },
            settings = now.settings.takeIf { BackupPart.SETTINGS in parts },
        )
        val available = BackupPart.entries.filter { detail(it, now) != null }.toSet()
        var name = "Keytnos " + SimpleDateFormat("yyyy-MM-dd", Locale.ROOT).format(Date())
        if (!parts.containsAll(available)) name += " " + BackupPart.entries.filter { it in parts }.joinToString(", ") { it.fileName }
        return backup.encoded() to "$name.json"
    }

    /** Загрузить выбранные части файла. Возвращает, что загружено, по строке на часть. */
    fun load(parts: Set<BackupPart>, file: UserDataBackup): List<String> {
        val done = ArrayList<String>()
        val words = (if (BackupPart.OWN in parts) file.ownWords.orEmpty() else emptyList()) +
            (if (BackupPart.LEARNED in parts) file.learnedWords.orEmpty() else emptyList())
        for (language in UserWords.languages) {
            val incoming = HashMap<String, UserWord>()
            for (w in words) {
                if (w.language != language) continue
                val key = w.word.lowercase()
                val word = UserWord(w.word, w.count, w.time, w.manual, w.confirmed)
                val have = incoming[key]
                incoming[key] = if (have == null) word else have.copy(
                    count = maxOf(have.count, word.count), time = maxOf(have.time, word.time),
                    manual = have.manual || word.manual, confirmed = have.confirmed || word.confirmed,
                )
            }
            if (incoming.isNotEmpty()) UserWordsStore.importWords(language, incoming)
        }
        for (part in listOf(BackupPart.OWN, BackupPart.LEARNED)) {
            if (part !in parts) continue
            val n = (if (part == BackupPart.OWN) file.ownWords else file.learnedWords)?.size ?: 0
            if (n > 0) done.add("${part.title}: $n")
        }
        val emoji = file.emoji
        if (BackupPart.EMOJI in parts && !emoji.isNullOrEmpty()) {
            EmojiHistory(EmojiHistory.preferences(app)).merge(emoji.map { EmojiHistory.Entry(it.emoji, it.count, it.time) })
            done.add("${BackupPart.EMOJI.title}: ${emoji.size}")
        }
        val settings = file.settings
        if (BackupPart.SETTINGS in parts && settings != null) {
            UserWordsStore.learning = settings.learning
            settings.profanity?.let { UserWordsStore.profanity = it }
            settings.numberRow?.let { KeyboardSettings.setNumberRow(app, it) }
            settings.extraSymbols?.let { KeyboardSettings.setExtraSymbols(app, it) }
            settings.sound?.let { KeyboardSettings.setSound(app, it) }
            settings.haptics?.let { KeyboardSettings.setHaptics(app, it) }
            settings.hapticStrength?.let { KeyboardSettings.setHapticStrength(app, it.toFloat()) }
            done.add("Настройки: " + settingsText(settings))
        }
        return done
    }

    /** Удалить выбранные части. Возвращает, что удалено, по строке на часть. */
    fun clear(parts: Set<BackupPart>): List<String> {
        val now = current()
        val done = ArrayList<String>()
        if (BackupPart.OWN in parts) {
            for (language in UserWords.languages) UserWordsStore.clearOwn(language)
            done.add("${BackupPart.OWN.title}: ${now.ownWords?.size ?: 0}")
        }
        if (BackupPart.LEARNED in parts) {
            for (language in UserWords.languages) UserWordsStore.clearLearned(language)
            done.add("${BackupPart.LEARNED.title}: ${now.learnedWords?.size ?: 0}")
        }
        if (BackupPart.EMOJI in parts) {
            EmojiHistory(EmojiHistory.preferences(app)).clear()
            done.add("${BackupPart.EMOJI.title}: ${now.emoji?.size ?: 0}")
        }
        return done
    }

    companion object {
        /** Сколько данных у части - для строки с галочкой; null - данных нет (строка серая). */
        fun detail(part: BackupPart, backup: UserDataBackup): String? = when (part) {
            BackupPart.OWN -> words(backup.ownWords?.size ?: 0)
            BackupPart.LEARNED -> words(backup.learnedWords?.size ?: 0)
            BackupPart.EMOJI -> (backup.emoji?.size ?: 0).takeIf { it > 0 }?.let { plural(it, "смайлик", "смайлика", "смайликов") }
            BackupPart.SETTINGS -> backup.settings?.let { settingsText(it) }
        }

        /** «обучение включено, нецензурные слова включены, ряд цифр выключен». */
        private fun settingsText(settings: UserDataBackup.Settings): String {
            var text = if (settings.learning) "обучение включено" else "обучение выключено"
            settings.profanity?.let { text += if (it) ", нецензурные слова включены" else ", нецензурные слова выключены" }
            settings.numberRow?.let { text += if (it) ", ряд цифр включён" else ", ряд цифр выключен" }
            settings.extraSymbols?.let { text += if (it) ", знаки над буквами включены" else ", знаки над буквами выключены" }
            settings.sound?.let { text += if (it) ", звуки включены" else ", звуки выключены" }
            settings.haptics?.let { text += if (it) ", виброотклик включён" else ", виброотклик выключен" }
            settings.hapticStrength?.let { text += ", сила виброотклика ${Math.round(it * 100)}%" }
            return text
        }

        private fun words(n: Int): String? = if (n == 0) null else plural(n, "слово", "слова", "слов")

        /** «1 слово», «2 слова», «5 слов». */
        fun plural(n: Int, one: String, few: String, many: String): String {
            val n10 = n % 10
            val n100 = n % 100
            val word = if (n10 == 1 && n100 != 11) one else if (n10 in 2..4 && n100 !in 12..14) few else many
            return "$n $word"
        }
    }
}
