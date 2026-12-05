package net.sit30.keyboard.engine

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.os.SystemClock
import android.util.Log
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import net.sit30.keyboard.layout.KeyboardLanguage
import net.sit30.keyboard.layout.LetterCenters

/**
 * Движок свайпа на своём потоке (SwipeService на iOS). Движок не потокобезопасен: к нему обращается
 * только этот поток, он же держит порядок жестов. Ответы приходят на главный поток.
 * Личный словарь хранится здесь по языкам: при смене языка движок получает слова нового.
 *
 * Пока нативный движок не собран (SwipeEngineFactory отдаёт null), распознавание и подсказки
 * отвечают пустыми списками, а состояние - Failed.
 */
class SwipeService(context: Context) {
    sealed interface State {
        data object Loading : State
        data class Ready(val loadMs: Double) : State
        data class Failed(val message: String) : State
    }

    /** Состояние движка (загрузка, готов, ошибка) - на главном потоке. */
    var onStateChange: ((State) -> Unit)? = null

    private val appContext = context.applicationContext
    private val main = Handler(Looper.getMainLooper())
    private val executor: ExecutorService = Executors.newSingleThreadExecutor { runnable ->
        Thread({
            Process.setThreadPriority(Process.THREAD_PRIORITY_DISPLAY)
            runnable.run()
        }, "KeytnosSwipe")
    }

    // Поля ниже - только на потоке движка.
    private var engine: SwipeEngine? = null
    private var engineFailed: String? = null
    private var language: KeyboardLanguage? = null
    private var centers: LetterCenters? = null

    /** Личный словарь по языкам: код языка -> слово строчными -> запись (поток движка). */
    private val personalWords = HashMap<String, LinkedHashMap<String, PersonalWord>>()

    /** Замеры жестов - на главном потоке. */
    private val stats = SwipeStats()

    /** Номер последнего запроса подсказок: устаревший, пока ждал очереди, пропускается. */
    private val latestSuggestId = AtomicInteger(0)

    /**
     * Раскладка на экране: первый раз грузит движок, при смене языка - словарь, иначе только центры клавиш.
     * keyScaleX, keyScaleY - сколько клавиш в ширине и высоте области букв (для подсказок при наборе).
     */
    fun configure(language: KeyboardLanguage, centers: LetterCenters, keyScaleX: Float, keyScaleY: Float) {
        executor.execute {
            this.centers = centers
            keyScale = floatArrayOf(keyScaleX, keyScaleY)
            if (engine == null && engineFailed == null) {
                post { onStateChange?.invoke(State.Loading) }
                val started = SystemClock.elapsedRealtimeNanos()
                try {
                    engine = SwipeEngineFactory.create(appContext, language, centers)
                    val ms = (SystemClock.elapsedRealtimeNanos() - started) / 1e6
                    if (engine == null) {
                        engineFailed = "движок не собран"
                        Log.i(TAG, "движок свайпа не собран: распознавания нет")
                        post { onStateChange?.invoke(State.Failed(engineFailed!!)) }
                    } else {
                        this.language = language
                        personalList(language)?.let { engine?.setPersonalWords(it) }
                        Log.i(TAG, "движок готов за %.0f мс, язык %s, слов %d".format(ms, language.code, engine?.dictionaryWordCount ?: 0))
                        post { onStateChange?.invoke(State.Ready(ms)) }
                    }
                } catch (e: Throwable) {
                    engineFailed = e.message ?: e.toString()
                    Log.e(TAG, "движок не загрузился", e)
                    post { onStateChange?.invoke(State.Failed(engineFailed!!)) }
                }
                return@execute
            }
            val current = engine ?: return@execute
            try {
                if (this.language != language) {
                    val started = SystemClock.elapsedRealtimeNanos()
                    current.useDictionary(language.dictionaryName, centers)
                    this.language = language
                    current.setPersonalWords(personalList(language) ?: emptyList())
                    val ms = (SystemClock.elapsedRealtimeNanos() - started) / 1e6
                    Log.i(TAG, "язык %s: словарь за %.1f мс, слов %d".format(language.code, ms, current.dictionaryWordCount))
                } else {
                    current.setKeys(centers)
                }
            } catch (e: Throwable) {
                Log.e(TAG, "раскладка не принята движком", e)
            }
        }
    }

    /** Сколько клавиш в ширине и высоте области букв (поток движка). */
    @Volatile
    var keyScale = floatArrayOf(11f, 4.5f)
        private set

    /**
     * Распознать жест id; ответ - на главном потоке, в порядке жестов. Сразу после ответа (слово уже
     * в поле) жест пишется в замеры (SwipeStats, журнал KeytnosSwipe).
     */
    fun recognize(gesture: SwipeGesture, id: Int, completion: (SwipeResult) -> Unit) {
        executor.execute {
            val current = engine
            var candidates = emptyList<SwipeCandidate>()
            var model = 0.0
            var search = 0.0
            var total = 0.0
            if (current != null && gesture.size >= 2) {
                try {
                    candidates = current.recognize(gesture.x, gesture.y, gesture.t, TOP_K)
                    model = current.lastModelMs
                    search = current.lastSearchMs
                    total = current.lastTotalMs
                } catch (e: Throwable) {
                    Log.e(TAG, "жест #$id не распознан", e)
                }
            }
            val result = SwipeResult(id, candidates, model, search, total, gesture.size, gesture.durationMs, gesture.releaseTime)
            post {
                completion(result)
                stats.record(result)
            }
        }
    }

    /** Подсказки к слову, набранному нажатиями (TypingSuggester); устаревший запрос пропускается. */
    fun suggest(request: TypingRequest, completion: (TypingResult) -> Unit) {
        if (request.id > 0) latestSuggestId.set(request.id)
        executor.execute {
            if (request.id > 0 && request.id != latestSuggestId.get()) return@execute
            val current = engine
            val started = SystemClock.elapsedRealtimeNanos()
            val scale = keyScale
            val options = if (current == null) emptyList() else try {
                TypingSuggester.suggest(current, request, centers, scale[0], scale[1])
            } catch (e: Throwable) {
                Log.e(TAG, "подсказки к «${request.text.length} букв» не собраны", e)
                emptyList()
            }
            val ms = (SystemClock.elapsedRealtimeNanos() - started) / 1e6
            val result = TypingResult(request.id, options, ms)
            post { completion(result) }
        }
    }

    // region Личный словарь (PersonalDictionary на iOS отдаёт слова сюда)

    /** Все слова личной базы языка (код языка - KeyboardLanguage.code): заменяют прежние. */
    fun setPersonalWords(words: List<PersonalWord>, language: String) {
        executor.execute {
            personalWords[language] = words.associateByTo(LinkedHashMap()) { it.key }
            if (this.language?.code == language) engine?.let { safely("личный словарь") { it.setPersonalWords(words) } }
        }
    }

    /** Одно слово выучено или поменялось. */
    fun updatePersonalWord(word: PersonalWord, language: String) {
        executor.execute {
            personalWords.getOrPut(language) { LinkedHashMap() }[word.key] = word
            if (this.language?.code == language) engine?.let { safely("личное слово") { it.updatePersonalWord(word) } }
        }
    }

    /** Слово забыто (key - строчными). */
    fun removePersonalWord(key: String, language: String) {
        executor.execute {
            personalWords[language]?.remove(key)
            if (this.language?.code == language) engine?.let { safely("личное слово") { it.removePersonalWord(key) } }
        }
    }

    private fun personalList(language: KeyboardLanguage): List<PersonalWord>? =
        personalWords[language.code]?.values?.toList()

    private inline fun safely(what: String, block: () -> Unit) {
        try {
            block()
        } catch (e: Throwable) {
            Log.e(TAG, "$what: движок не принял", e)
        }
    }

    // endregion

    /**
     * Выполнить работу на потоке движка (личная база, голос: написание по словарю).
     * engine - null, если движок не собран или не загрузился. Ответ - на главном потоке.
     */
    fun <T> onEngine(block: (SwipeEngine?) -> T, completion: (T) -> Unit) {
        executor.execute {
            val value = block(engine)
            post { completion(value) }
        }
    }

    /** То же без ответа (запись личных слов в движок и т.п.). */
    fun onEngine(block: (SwipeEngine?) -> Unit) {
        executor.execute { block(engine) }
    }

    /** Освободить движок (клавиатура уничтожена). */
    fun close() {
        executor.execute {
            engine?.close()
            engine = null
        }
        executor.shutdown()
    }

    private fun post(block: () -> Unit) {
        main.post(block)
    }

    companion object {
        const val TAG = "KeytnosSwipe"

        /** Сколько кандидатов просить у движка для жеста. */
        const val TOP_K = 5
    }
}
