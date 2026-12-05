package net.sit30.keyboard.voice

import android.content.Context
import android.os.Debug
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.os.SystemClock
import android.util.Log
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt
import net.sit30.keyboard.layout.KeyboardLanguage
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/** Событие tinyasr для панели и поля. */
sealed interface VoiceEvent {
    /** Слова открытого предложения: open уточнены вторым проходом, tail - быстрый живой проход. */
    data class Partial(val open: List<String>, val tail: List<String>) : VoiceEvent

    /**
     * Готовые слова, уже со словарным «ё» и написанием словаря. firstCanLower: словарь знает первое слово строчным,
     * в середине предложения его можно писать с маленькой. sessionStart: первые слова сеанса (начало записи,
     * «Дальше», смена языка) - их заглавная может быть только началом предложения для tinyasr.
     */
    data class Commit(val words: List<String>, val firstCanLower: Boolean, val sessionStart: Boolean) : VoiceEvent
}

/**
 * Звук и распознавание на одном своём потоке (VoiceEngine на iOS): звук 16 кГц -> tinyasr. tinyasr не потокобезопасен,
 * все его вызовы здесь; поток закреплён за большими ядрами, туда же tinyasr ставит свои потоки (tinyasr.h).
 * Пока движок качается или грузится, звук и команды копятся по порядку и потом догоняются.
 * Обратные вызовы - на главном потоке; громкость для волны считается сразу на потоке звука.
 */
class VoiceEngine(context: Context) {
    sealed interface ModelState {
        data object Unloaded : ModelState
        data object Loading : ModelState
        data object Ready : ModelState
        data class Failed(val reason: String) : ModelState
    }

    var onEvents: ((List<VoiceEvent>) -> Unit)? = null

    /** Громкость 0..1 и слышен ли голос (уровень заметно выше шума), на каждый кусок звука (~20 раз в секунду). */
    var onLevel: ((Float, Boolean) -> Unit)? = null
    var onModelState: ((ModelState) -> Unit)? = null

    /**
     * Словарное написание слов (вызывается на потоке движка голоса и ждёт ответа): «еще» -> «ещё»,
     * «москва» -> «Москва»; null - слова нет в словаре. Ответ - по слову на каждое из words.
     */
    var spelling: ((List<String>, KeyboardLanguage) -> List<String?>)? = null

    /** Состояние движка для главного потока. */
    var modelState: ModelState = ModelState.Unloaded
        private set

    private val appContext = context.applicationContext
    private val main = Handler(Looper.getMainLooper())
    private val meter = VoiceMeter()
    private val executor: ExecutorService = Executors.newSingleThreadExecutor { runnable ->
        Thread({
            Process.setThreadPriority(Process.THREAD_PRIORITY_FOREGROUND)
            // tinyasr.h: поток, который зовёт tinyasr, - на большие ядра; столько же потоков делят большие шаги
            bigCores = if (NativeVoice.isAvailable) NativeVoice.pinToBigCores() else 0
            runnable.run()
        }, "KeytnosVoice")
    }

    private sealed interface Item {
        class Start(val language: KeyboardLanguage) : Item
        class Audio(val samples: FloatArray) : Item
        class Finish(val restart: KeyboardLanguage?, val done: (() -> Unit)?) : Item
    }

    // дальше - только на потоке движка
    private var bigCores = 0
    private var state: ModelState = ModelState.Unloaded
    private var models = 0L
    private var session = 0L
    private var language = KeyboardLanguage.RUSSIAN

    /** Сколько раз текущий сеанс уже отдал готовые слова. */
    private var sessionCommits = 0

    /** Звук идёт в текст (запись, дослушивание). В паузе - нет: микрофон слушает, но звук выбрасывается. */
    private var feeding = false
    private val backlog = ArrayList<Item>()
    private var backlogSamples = 0
    private var statSeconds = 0.0
    private var statBusy = 0.0
    private var statNext = 5.0

    // region Команды (с главного потока)

    /** Загрузить движок из скачанных файлов. Накопленное догоняется после загрузки. */
    fun load() {
        if (modelState != ModelState.Unloaded && modelState !is ModelState.Failed) return
        setModelState(ModelState.Loading)
        submit { loadModels() }
    }

    /** Освободить память движка (около 46 МБ): после записи, при уходе клавиатуры, при нехватке памяти. */
    fun unload() {
        setModelState(ModelState.Unloaded)
        submit {
            dropSession()
            if (models != 0L) NativeVoice.free(models)
            models = 0
            state = ModelState.Unloaded
            flushBacklog()
            feeding = false
            Log.i(TAG, "движок выгружен, память ${nativeMegabytes()} МБ")
            // загрузка, начатая раньше, могла уже сказать главному потоку «готов»: последнее слово - за выгрузкой
            main.post { setModelState(ModelState.Unloaded) }
        }
    }

    /** Движок не загрузится (нет файлов, сети): накопленное выбрасывается, ожидающие «Готово» получают ответ. */
    fun fail(reason: String) {
        setModelState(ModelState.Failed(reason))
        submit {
            state = ModelState.Failed(reason)
            flushBacklog()
        }
    }

    /** Звук пошёл в текст: новый сеанс tinyasr на языке language. */
    fun start(language: KeyboardLanguage) {
        submit { enqueue(Item.Start(language)) }
    }

    /**
     * Закрыть открытое предложение: tinyasr доразбирает последние слова и отдаёт их commit.
     * restart - сразу новый сеанс (смена языка, «стереть всё» во время записи), иначе звук в текст больше не идёт.
     * done - на главном потоке, когда всё накопленное до этой команды разобрано.
     */
    fun finish(restart: KeyboardLanguage? = null, done: (() -> Unit)? = null) {
        submit { enqueue(Item.Finish(restart, done)) }
    }

    /** Новая запись: уровень шума для волны считается заново. */
    fun resetMeter() {
        meter.reset()
    }

    /**
     * Кусок звука 16 кГц с потока записи (или с главного - отладочный файл): громкость считается сразу,
     * в tinyasr звук идёт на потоке движка.
     */
    fun push(samples: FloatArray) {
        if (samples.isEmpty()) return
        val level = meter.measure(samples)
        main.post { onLevel?.invoke(level.level, level.speaking) }
        submit { accept(samples) }
    }

    /** Клавиатура уничтожена: поток движка останавливается, память отдаётся. */
    fun close() {
        unload()
        executor.shutdown()
    }

    // endregion

    // region Очередь

    /** Задача на поток движка; после close клавиатуры - ничего. */
    private fun submit(block: () -> Unit) {
        try {
            executor.execute(block)
        } catch (e: RejectedExecutionException) {
            Log.w(TAG, "движок голоса уже остановлен")
        }
    }

    private fun setModelState(state: ModelState) {
        modelState = state
        onModelState?.invoke(state)
    }

    private fun accept(samples: FloatArray) {
        if (!feeding) return
        enqueue(Item.Audio(samples))
    }

    private fun enqueue(item: Item) {
        when (item) {
            is Item.Start -> {
                feeding = true
                if (state is ModelState.Failed) state = ModelState.Unloaded  // новая запись - новая попытка загрузить движок
            }
            is Item.Finish -> feeding = item.restart != null
            is Item.Audio -> Unit
        }
        val current = state
        when {
            current == ModelState.Ready && backlog.isEmpty() -> run(item)
            current is ModelState.Failed -> if (item is Item.Finish) item.done?.let { main.post(it) }
            else -> {
                backlog.add(item)
                if (item is Item.Audio) {
                    backlogSamples += item.samples.size
                    trimBacklog()
                }
            }
        }
    }

    /** Старый звук сверх предела выбрасывается (команды остаются). */
    private fun trimBacklog() {
        while (backlogSamples > MAX_BACKLOG_SAMPLES) {
            val i = backlog.indexOfFirst { it is Item.Audio }
            if (i < 0) break
            backlogSamples -= (backlog.removeAt(i) as Item.Audio).samples.size
        }
    }

    /** Движок готов: накопленное догоняется по порядку. */
    private fun drainBacklog() {
        val items = backlog.toList()
        backlog.clear()
        backlogSamples = 0
        if (items.isNotEmpty()) Log.i(TAG, "догоняю ${items.size} кусков")
        for (item in items) run(item)
    }

    /** Движок не загрузится: «Готово», ждущие разбора, получают ответ, звук выбрасывается. */
    private fun flushBacklog() {
        for (item in backlog) if (item is Item.Finish) item.done?.let { main.post(it) }
        backlog.clear()
        backlogSamples = 0
    }

    private fun run(item: Item) {
        when (item) {
            is Item.Start -> openSession(item.language)
            is Item.Audio -> feed(item.samples)
            is Item.Finish -> {
                closeSession()
                item.restart?.let { openSession(it) }
                item.done?.let { main.post(it) }
            }
        }
    }

    // endregion

    // region tinyasr

    private fun loadModels() {
        if (state == ModelState.Ready) return drainBacklog()
        state = ModelState.Loading
        val started = SystemClock.elapsedRealtimeNanos()
        val before = nativeMegabytes()
        var reason = "нет файлов движка"
        val threads = if (bigCores > 0) bigCores else 1
        if (!NativeVoice.isAvailable) {
            reason = "tinyasr не собран: ThirdParty/TinyASR/fetch.sh"
        } else if (VoiceModel.isInstalled(appContext)) {
            try {
                models = NativeVoice.load(
                    VoiceModel.fileOf(appContext, VoiceModel.asr).path,
                    VoiceModel.fileOf(appContext, VoiceModel.vad).path,
                )
                NativeVoice.setThreads(models, threads)
            } catch (e: Throwable) {
                models = 0
                reason = e.message ?: e.toString()
            }
        }
        if (models == 0L) {
            Log.e(TAG, "движок не загрузился: $reason")
            val failed = ModelState.Failed(reason)
            state = failed
            flushBacklog()
            main.post { setModelState(failed) }
            return
        }
        val ms = (SystemClock.elapsedRealtimeNanos() - started) / 1_000_000
        Log.i(TAG, "движок загружен за $ms мс, потоков $threads (больших ядер $bigCores), память $before -> ${nativeMegabytes()} МБ")
        state = ModelState.Ready
        main.post { setModelState(ModelState.Ready) }
        drainBacklog()
    }

    private fun openSession(language: KeyboardLanguage) {
        dropSession()
        this.language = language
        sessionCommits = 0
        if (models == 0L) return
        session = NativeVoice.sessionNew(models, language.code, 0)
    }

    private fun feed(samples: FloatArray) {
        if (session == 0L) return
        val started = SystemClock.elapsedRealtimeNanos()
        val json = NativeVoice.sessionPush(session, samples, samples.size)
        val busy = (SystemClock.elapsedRealtimeNanos() - started) / 1e9
        json?.let(::emit)
        // раз в 5 с звука - сколько движок тратит на секунду звука и память
        statSeconds += samples.size / 16_000.0
        statBusy += busy
        if (statSeconds >= statNext) {
            statNext = statSeconds + 5
            Log.i(TAG, "${statSeconds.toInt()} с звука, разбор ${(statBusy / statSeconds * 1000).toInt()} мс на секунду, память ${nativeMegabytes()} МБ")
        }
    }

    /** Конец предложения: tinyasr отдаёт последние слова; сеанс освобождается. */
    private fun closeSession() {
        if (session == 0L) return
        NativeVoice.sessionFinish(session)?.let(::emit)
        NativeVoice.sessionFree(session)
        session = 0
    }

    /** Сеанс без разбора остатка (выгрузка движка). */
    private fun dropSession() {
        if (session != 0L) NativeVoice.sessionFree(session)
        session = 0
    }

    private fun emit(bytes: ByteArray) {
        val json = String(bytes, Charsets.UTF_8)
        val raw = try {
            JSONArray(json)
        } catch (e: JSONException) {
            Log.e(TAG, "не разобрал ответ tinyasr: $json")
            return
        }
        val events = ArrayList<VoiceEvent>()
        for (i in 0 until raw.length()) {
            val event = raw.optJSONObject(i) ?: continue
            when (event.optString("type")) {
                "partial" -> {
                    val open = words(event.optJSONArray("open"))
                    val tail = words(event.optJSONArray("tail"))
                    // «...» на последнем слове: говорящий продолжит, в панели не показываем
                    events.add(
                        if (tail.isEmpty()) VoiceEvent.Partial(VoiceTextRules.strippingCutOff(open), emptyList())
                        else VoiceEvent.Partial(open, VoiceTextRules.strippingCutOff(tail)),
                    )
                }
                "commit" -> {
                    val words = VoiceTextRules.strippingCutOff(words(event.optJSONArray("words")))
                    if (words.isEmpty()) continue
                    val spelled = respell(words)
                    events.add(VoiceEvent.Commit(spelled.map { it.word }, spelled[0].knownLower, sessionCommits == 0))
                    sessionCommits++
                }
                else -> Unit  // language, eou: клавиатуре не нужны
            }
        }
        if (events.isNotEmpty()) main.post { onEvents?.invoke(events) }
    }

    /** Слова фразы в написании словаря клавиатуры (одним запросом к движку свайпа). */
    private fun respell(words: List<String>): List<VoiceTextRules.Respelled> {
        val cores = words.map { VoiceTextRules.split(it).core }
            .filter { core -> core.isNotEmpty() && core.any { it.isLetter() } }
            .distinct()
        val dictionary = HashMap<String, String>()
        val lookup = spelling
        if (cores.isNotEmpty() && lookup != null) {
            val answers = try {
                lookup(cores, language)
            } catch (e: Throwable) {
                Log.e(TAG, "написание по словарю не получено", e)
                emptyList()
            }
            for ((i, core) in cores.withIndex()) answers.getOrNull(i)?.let { dictionary[core] = it }
        }
        return words.map { word -> VoiceTextRules.respell(word) { dictionary[it] } }
    }

    private fun words(array: JSONArray?): List<String> {
        if (array == null) return emptyList()
        val result = ArrayList<String>(array.length())
        for (i in 0 until array.length()) {
            when (val item = array.opt(i)) {
                is JSONObject -> item.optString("text").takeIf { it.isNotEmpty() }?.let(result::add)
                is String -> if (item.isNotEmpty()) result.add(item)
            }
        }
        return result
    }

    // endregion

    companion object {
        const val TAG = "KeytnosVoice"

        /** Пока движок не готов, копится не больше 90 с звука (около 6 МБ): дальше старое выбрасывается. */
        const val MAX_BACKLOG_SAMPLES = 90 * 16_000

        /** Память в куче C/C++ процесса (там tinyasr), МБ - для журнала. */
        fun nativeMegabytes(): Long = Debug.getNativeHeapAllocatedSize() / 1_048_576
    }
}

/**
 * Громкость для волны и «есть ли голос» для «Готово» (ждать ли конца слова) и тишины 15 с. Считается на потоке
 * звука, сразу как пришёл кусок: поток движка бывает занят (загрузка tinyasr, догоняние записанного).
 */
private class VoiceMeter {
    class Level(val level: Float, val speaking: Boolean)

    private var noiseFloor = Float.NaN
    private var heardFirst = false
    private var meterSeconds = 0.0
    private var meterPeak = -120f

    @Synchronized
    fun reset() {
        noiseFloor = Float.NaN
        heardFirst = false
        meterSeconds = 0.0
        meterPeak = -120f
    }

    @Synchronized
    fun measure(samples: FloatArray): Level {
        var sum = 0.0
        for (s in samples) sum += s * s
        val rms = sqrt(sum / samples.size).toFloat()
        val db = 20 * log10(max(rms, 1e-6f))
        val seconds = samples.size / 16_000.0
        // уровень шума: с первого куска записи, дальше быстро вниз и медленно вверх (2 дБ в секунду)
        if (noiseFloor.isNaN() || db < noiseFloor) {
            noiseFloor = max(db, -90f)
        } else {
            noiseFloor += (2 * seconds).toFloat()
        }
        val speaking = db > max(noiseFloor + 10, -55f)
        val level = min(1f, max(0f, (db + 58) / 40))
        // журнал: дошёл ли звук и какой (около -90 дБ - тишина, звук с микрофона не доходит)
        if (!heardFirst) {
            heardFirst = true
            Log.i(VoiceEngine.TAG, "первый звук, ${db.toInt()} дБ")
        }
        meterSeconds += seconds
        meterPeak = max(meterPeak, db)
        if (meterSeconds >= 5) {
            Log.i(VoiceEngine.TAG, "звук за 5 с: пик ${meterPeak.toInt()} дБ, шум ${noiseFloor.toInt()} дБ")
            meterSeconds = 0.0
            meterPeak = -120f
        }
        return Level(level, speaking)
    }
}
