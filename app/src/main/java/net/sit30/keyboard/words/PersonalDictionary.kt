package net.sit30.keyboard.words

import android.util.Log
import net.sit30.keyboard.engine.PersonalWord
import net.sit30.keyboard.ime.KeyboardHost
import net.sit30.keyboard.ime.WordsFeature
import net.sit30.keyboard.input.CommittedWord
import net.sit30.keyboard.layout.KeyboardLanguage

/**
 * Личная база в клавиатуре (PersonalDictionary.swift на iOS). Учит слова, которые человек заканчивает набирать,
 * и отдаёт их движку вторым словарём (SwipeService): частые слова человека поднимаются в свайпе и подсказках.
 * Сами учатся только слова из общего словаря, в его написании (опечатка после пробела в базу не попадает);
 * новое слово (имя, «щас») попадает в базу, только когда человек сам его добавил: «+ «…» в мои слова».
 * «Стереть» сразу после конца слова отменяет выученное, долгое нажатие на подсказку - «Забыть «…»».
 */
class PersonalDictionary(private val host: KeyboardHost) : WordsFeature {
    private val store = UserWordsStore.also { it.init(host.context) }

    /** Последнее выученное слово и каким оно было до этого: «стереть» сразу после конца слова отменяет выученное. */
    private class Last(val language: String, val key: String, val before: UserWord?)

    private var last: Last? = null
    private var unsaved = 0

    /** Какую правку базы языка движок уже знает (UserWordsStore.revision). */
    private val published = HashMap<String, Long>()

    private val appEditListener: (String) -> Unit = { language -> publishAll(language) }

    init {
        store.addAppEditListener(appEditListener)
    }

    /** Клавиатура открылась: базы, изменённые с прошлого раза (например, в приложении), - движку целиком. */
    override fun reload(language: KeyboardLanguage) {
        for (code in UserWords.languages) {
            if (published[code] != store.revision(code)) publishAll(code)
        }
    }

    override fun learn(word: CommittedWord) {
        if (!store.learning || !UserWords.isWord(word.text)) return
        val language = UserWords.language(word.text) ?: return
        val dictionary = KeyboardLanguage.fromCode(language).dictionaryName
        host.swipeService.onEngine({ engine -> engine?.dictionarySpelling(word.text, dictionary) }) { spelling ->
            val learned = learnNow(word, language, spelling)
            // своё написание в кавычках, а такого слова нет ни в словаре, ни в базе: предложить добавить
            if (!learned && word.confirmed && host.strip.isEmpty) {
                host.strip.showOffer("+ «${word.text}» в мои слова") {
                    add(word, language)
                    host.strip.showNote("«${word.text}» в моих словах")
                }
            }
        }
    }

    /** true - слово выучено (словарное или уже своё); false - его нет ни в словаре, ни в базе. */
    private fun learnNow(word: CommittedWord, language: String, spelling: String?): Boolean {
        val key: String
        val surface: String
        if (spelling != null) {
            // слово словаря - в словарном написании: «еще» → «ещё», «москва» → «Москва», «Привет» → «привет»
            key = spelling.lowercase()
            surface = spelling
        } else {
            val own = store.word(language, word.text.lowercase()) ?: return false
            key = word.text.lowercase()  // своё новое слово, добавленное раньше
            surface = own.surface
        }
        last = Last(language, key, store.word(language, key))
        publish(language, key, store.learn(language, key, surface, confirmed = false))
        unsaved += 1
        if (unsaved >= SAVE_EVERY) save()
        return true
    }

    /** Человек сам добавил новое слово из строки подсказок. Сохраняется сразу. */
    private fun add(word: CommittedWord, language: String) {
        if (!UserWords.isWord(word.text)) return
        val key = word.text.lowercase()
        // заглавная из-за начала предложения не запоминается: «Щас» в начале фразы → «щас»
        val surface = if (word.explicitCase) word.text else store.word(language, key)?.surface ?: UserWords.lowercasedFirst(word.text)
        publish(language, key, store.learn(language, key, surface, confirmed = true))
        save()
    }

    override fun revert(word: CommittedWord) {
        val last = last ?: return
        if (last.key != word.text.lowercase()) return
        this.last = null
        store.restore(last.language, last.key, last.before)
        publish(last.language, last.key, last.before)
        unsaved = maxOf(0, unsaved - 1)
    }

    /** Долгое нажатие на вариант: слово базы можно забыть, про слово общего словаря - подсказка. */
    override fun longPress(text: String) {
        val language = UserWords.language(text) ?: return
        val key = text.lowercase()
        val word = store.word(language, key)
        if (word == null || (word.count <= 0 && !word.isOwn)) {
            host.strip.showNote("«$text» из общего словаря")
            return
        }
        host.strip.showPrompt("Забыть «$text»") {
            if (last?.key == key) last = null
            store.forget(language, key)
            publish(language, key, null)
            host.strip.showNote("Слово «$text» забыто")
        }
    }

    override fun save() {
        unsaved = 0
        last = null  // записанное уже не отменить
        store.save()
    }

    // region Движок

    private fun publishAll(language: String) {
        val now = UserWords.now()
        val words = store.words(language).mapNotNull { (key, w) ->
            if (w.count <= 0 && !w.isOwn) null else PersonalWord(key, w.surface, w.frequencyAt(now), w.isOwn)
        }
        host.swipeService.setPersonalWords(words, language)
        published[language] = store.revision(language)
        Log.i(TAG, "личная база $language: движку ${words.size} слов")
    }

    private fun publish(language: String, key: String, word: UserWord?) {
        if (word == null || (word.count <= 0 && !word.isOwn)) {
            host.swipeService.removePersonalWord(key, language)
        } else {
            host.swipeService.updatePersonalWord(PersonalWord(key, word.surface, word.frequencyAt(UserWords.now()), word.isOwn), language)
        }
        published[language] = store.revision(language)
    }

    // endregion

    companion object {
        private const val TAG = "KeytnosWords"

        /** Сохранять после стольких выученных слов (и всегда, когда клавиатура закрывается). */
        const val SAVE_EVERY = 20
    }
}
