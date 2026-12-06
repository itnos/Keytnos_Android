package net.sit30.keytnos.voice

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.PointF
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.Choreographer
import android.view.View
import android.view.ViewGroup
import java.util.concurrent.CountDownLatch
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import net.sit30.keytnos.BuildConfig
import net.sit30.keytnos.R
import net.sit30.keytnos.engine.SwipeService
import net.sit30.keytnos.engine.TypingRequest
import net.sit30.keytnos.engine.TypingSuggester
import net.sit30.keytnos.ime.KeyboardHost
import net.sit30.keytnos.ime.KeytnosIme
import net.sit30.keytnos.ime.VoiceFeature
import net.sit30.keytnos.input.CapsMode
import net.sit30.keytnos.layout.KeyboardLanguage

/**
 * Голосовой ввод прямо на клавиатуре (VoiceController на iOS):
 * удержание значка микрофона справа на пробеле включает запись, клавиши уступают место панели с живым текстом.
 * Короткое удержание - запись без рук до «Готово», удержание дольше 1,2 с - как рация (отпустил - конец).
 * «Пауза» дослушивает ещё секунду и закрывает фразу; в паузе микрофон слушает, но звук в текст не идёт.
 * «Готово» и отпущенный палец ждут конца слова (до секунды). Готовая фраза сразу встаёт в поле, туда, где курсор;
 * слова в панели можно заменить вариантом или стереть, крестик стирает надиктованное (5 с можно вернуть).
 * Движок tinyasr качается при первом включении, запись при этом уже идёт и потом догоняется.
 * Пока голос открыт (от начала записи до возврата клавиш), экран сам не гаснет.
 * Всё - на главном потоке.
 */
class VoiceController(private val host: KeyboardHost) : VoiceFeature, VoiceModelDownloader.Listener {
    enum class Phase { IDLE, RECORDING, TAIL, PAUSED, KEYS, FINISHING }

    private val context = host.context
    private val density = context.resources.displayMetrics.density
    private val main = Handler(Looper.getMainLooper())
    private val swipe: SwipeService = host.swipeService
    private val engine = VoiceEngine(context)
    private var capture: VoiceCapture? = null
    private var testSource: VoiceFileSource? = null
    private var theme = VoiceTheme.from(host.theme)
    private var panelView: VoicePanelView? = null
    private var stripView: VoiceStripView? = null

    var phase = Phase.IDLE
        private set
    private var ptt = false
    private var holdStarted = 0.0

    /** Дослушивание: true - после него конец записи («Готово»), false - пауза. */
    private var finishAfterTail = false
    private var tailUntil = 0.0
    private var pausedAt = 0.0
    private var recorded = 0.0
    private var lastFrame = 0.0
    private var lastSpeech = 0.0

    /**
     * Последнее касание панели (слово, вариант, «Стереть», крестик, «Вернуть»): пока человек правит текст,
     * запись без рук по тишине не кончается, и клавиши не возвращаются у него под пальцем.
     */
    private var lastTouch = 0.0
    private var level = 0f
    private var speaking = false
    private var language = KeyboardLanguage.RUSSIAN

    /** Загрузку движка ждёт эта запись (её начала клавиатура или к ней присоединилась). */
    private var downloading = false
    private var downloadText = ""
    private var downloadProgress = 0.0

    /** После «Готово» ждём последние слова tinyasr: они ещё встанут в поле. */
    private var awaitingFinal = false

    /** Надиктованное в этой записи по местам поля (курсор переставили - новое место). */
    private val regions = ArrayList<VoiceRegion>()

    /** Открытое предложение: уточнённые слова и быстрый живой проход. */
    private var draftOpen: List<String> = emptyList()
    private var draftTail: List<String> = emptyList()

    /** Крестик: слова закрытого им предложения идут не в поле, а в «Вернуть». */
    private var discarding = false

    private class Undo(val region: Int?, val phrases: List<VoicePhrase>, var discarded: List<String>)

    private var undo: Undo? = null

    private data class WordRef(val region: Int, val phrase: Int, val word: Int)

    private var selection: WordRef? = null
    private var selectionOptions: List<String> = emptyList()

    /** Номера запросов вариантов к слову: отрицательные, чтобы не путать с подсказками к набору. */
    private var alternativesRequest = 0

    private val selectionTimer = Runnable { dropSelection() }
    private val undoTimer = Runnable {
        undo = null
        updateStripMode()
    }
    private val unloadTimer = Runnable {
        if (phase == Phase.IDLE) {
            engine.unload()
            capture = null
        }
    }
    private var messageTimer: Runnable? = null
    private var frameScheduled = false
    private val frameCallback = Choreographer.FrameCallback {
        frameScheduled = false
        if (phase != Phase.IDLE) tick()
        if (phase != Phase.IDLE) scheduleFrame()
    }

    init {
        engine.spelling = { words, language -> dictionarySpelling(words, language) }
        engine.onEvents = { events -> handle(events) }
        engine.onLevel = { level, speaking -> levelChanged(level, speaking) }
        engine.onModelState = { state -> modelStateChanged(state) }
        VoiceModelDownloader.addListener(this)
    }

    private val panel: VoicePanelView
        get() = panelView ?: VoicePanelView(context).also { view ->
            panelView = view
            view.theme = theme
            view.compact = host.isCompact
            view.pauseButton.setOnClickListener { pauseTapped() }
            view.middleButton.setOnClickListener { middleTapped() }
            view.doneButton.setOnClickListener { doneTapped() }
            view.text.onTap = { key -> wordTapped(key) }
        }

    private val strip: VoiceStripView
        get() = stripView ?: VoiceStripView(context).also { view ->
            stripView = view
            view.theme = theme
            view.onClear = { clearAll() }
            view.onUndo = { undoClear() }
            view.onResume = { resume() }
            view.onDone = { finishNow() }
            view.onOption = { i -> replaceSelection(i) }
            view.onDelete = { deleteSelection() }
        }

    private val now: Double get() = SystemClock.uptimeMillis() / 1000.0

    // region Пробел и жизнь клавиатуры (VoiceFeature)

    /** Палец опустился на значок микрофона: на Android запись готовить заранее не нужно. */
    override fun micTouched() = Unit

    /** Значок микрофона держали 0,38 с: запись (в паузе с клавишами - продолжить запись). */
    override fun holdBegan() {
        if (phase == Phase.KEYS) return resume()
        if (phase != Phase.IDLE) return
        if (!NativeVoice.isAvailable) return showMessage("Голосовой ввод не собран: нет библиотеки tinyasr")
        if (context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            return showMessage("Разрешите микрофон в приложении Keytnos, раздел «Жесты и голос»")
        }
        begin()
    }

    /**
     * Палец, включивший запись, поднят. Держал дольше 1,2 с - рация: конец записи (с дослушиванием слова).
     * Короче - запись продолжается без рук до «Готово».
     */
    override fun holdEnded(cancelled: Boolean) {
        if (!ptt) return
        ptt = false
        if (!cancelled && phase == Phase.RECORDING && now - holdStarted > 1.2) doneTapped() else render()
    }

    /**
     * Поле изменилось (текст или курсор). Если перед курсором уже не то, что записал голос, место «отцепляется»:
     * старое больше не правится, новое встанет туда, где курсор.
     */
    override fun fieldChanged() {
        if (phase == Phase.IDLE && !awaitingFinal) return
        val r = regions.lastIndex
        if (r < 0 || regions[r].detached) return
        if (regions[r].matches(fieldContext(regions[r]))) return
        regions[r].detached = true
        if (selection?.region == r) dropSelection()
        render()
    }

    /** Клавиатура уходит: запись заканчивается (последние слова ещё встанут в поле), микрофон и движок освобождаются. */
    override fun keyboardHidden() {
        if (phase != Phase.IDLE) finishNow()
        if (downloading) VoiceModelDownloader.cancel()
        capture?.stop()
        capture = null
        main.removeCallbacks(unloadTimer)
        engine.unload()
    }

    /**
     * Тема или ориентация: цвета и высоты. При смене конфигурации клавиатура пересоздаёт своё окно: если запись идёт,
     * панель и строка переезжают в новое, клавиши под панелью снова прячутся.
     */
    override fun appearanceChanged() {
        theme = VoiceTheme.from(host.theme)
        panelView?.theme = theme
        panelView?.compact = host.isCompact
        stripView?.theme = theme
        if (phase == Phase.IDLE) return
        val root = runCatching { host.strip.parent }.getOrNull()
        if (root != null) {
            if (stripView?.parent !== root) attachStrip()
            if (phase != Phase.KEYS && panelView?.parent !== root) {
                attachPanel()
                host.showKeys(false)
            }
        }
        render()
    }

    override fun trimMemory() {
        if (phase == Phase.IDLE) engine.unload()
    }

    override fun release() {
        stopCapture()
        stopFrames()
        for (timer in listOf(selectionTimer, undoTimer, unloadTimer)) main.removeCallbacks(timer)
        messageTimer?.let { main.removeCallbacks(it) }
        VoiceModelDownloader.removeListener(this)
        if (downloading) VoiceModelDownloader.cancel()
        engine.close()
    }

    // endregion

    // region Запись

    private fun begin() {
        language = host.language
        ptt = true
        holdStarted = now
        recorded = 0.0
        lastSpeech = now
        lastFrame = now
        regions.clear()
        draftOpen = emptyList()
        draftTail = emptyList()
        discarding = false
        awaitingFinal = false
        undo = null
        selection = null
        main.removeCallbacks(unloadTimer)
        phase = Phase.RECORDING
        Log.i(VoiceEngine.TAG, "запись, ${language.code}")
        host.haptic()
        prepareEngine()
        engine.start(language)
        startCapture()
        panel.wave.reset()  // новая запись начинается с ровной строки точек
        showUI(true)
        keepScreenOn(true)
        scheduleFrame()
        updateStripMode()
        render()
    }

    /** Движок в памяти, грузится или качается: звук до его готовности копится. */
    private fun prepareEngine() {
        when (engine.modelState) {
            VoiceEngine.ModelState.Ready, VoiceEngine.ModelState.Loading -> Unit
            else -> if (VoiceModel.isInstalled(context)) engine.load() else if (!downloading) startDownload()
        }
    }

    private fun pauseTapped() {
        when (phase) {
            Phase.RECORDING -> startTail(finish = false)
            Phase.PAUSED -> resume()
            else -> Unit
        }
    }

    /** Средняя кнопка: во время записи - язык, в паузе - «Клавиши». */
    private fun middleTapped() {
        when (phase) {
            Phase.RECORDING, Phase.TAIL -> {
                host.switchLanguage()
                language = host.language
                engine.finish(restart = if (phase == Phase.RECORDING || !finishAfterTail) language else null)
                render()
            }
            Phase.PAUSED -> {
                phase = Phase.KEYS
                dropSelection()
                panelView?.visibility = View.GONE
                host.showKeys(true)
                updateStripMode()
                render()
            }
            else -> Unit
        }
    }

    /** «Готово»: если человек ещё говорит - дослушать конец слова (до секунды), в тишине - сразу. */
    private fun doneTapped() {
        when (phase) {
            Phase.RECORDING -> if (now - lastSpeech < 0.25) startTail(finish = true) else finishNow()
            Phase.TAIL -> finishAfterTail = true
            Phase.PAUSED, Phase.KEYS -> finishNow()
            else -> Unit
        }
    }

    private fun startTail(finish: Boolean) {
        ptt = false
        finishAfterTail = finish
        tailUntil = now + 1
        phase = Phase.TAIL
        if (!finish) panel.pauseButton.runFill(1000)
        render()
    }

    private fun endTail() {
        panel.pauseButton.runFill(null)
        if (finishAfterTail) return finishNow()
        // пауза: tinyasr закрывает фразу, дальше звук в текст не идёт, микрофон слушает (не съест первое слово)
        engine.finish { clearDraft() }
        phase = Phase.PAUSED
        pausedAt = now
        render()
    }

    private fun resume() {
        if (phase != Phase.PAUSED && phase != Phase.KEYS) return
        if (phase == Phase.KEYS) {
            host.showKeys(false)
            panelView?.visibility = View.VISIBLE
        }
        phase = Phase.RECORDING
        lastSpeech = now
        engine.start(language)
        updateStripMode()
        render()
    }

    /**
     * Конец записи: микрофон выключается, tinyasr доразбирает последнее, конец текста доводится («.»).
     * Пока движок качается, панель ждёт: сказанное разберётся после загрузки.
     */
    private fun finishNow() {
        if (phase == Phase.IDLE || phase == Phase.FINISHING) return
        stopCapture()
        panelView?.pauseButton?.runFill(null)
        awaitingFinal = true
        engine.finish { finalWordsArrived() }
        if (downloading || engine.modelState == VoiceEngine.ModelState.Loading) {
            phase = Phase.FINISHING
            dropSelection()
            render()
        } else {
            close()
        }
    }

    private fun finalWordsArrived() {
        clearDraft()
        if (awaitingFinal) {
            awaitingFinal = false
            tidyEnd()
        }
        if (phase == Phase.FINISHING) close()
        scheduleUnload()
    }

    /** Клавиши возвращаются. */
    private fun close() {
        phase = Phase.IDLE
        ptt = false
        stopFrames()
        dropSelection()
        main.removeCallbacks(undoTimer)
        undo = null
        keepScreenOn(false)
        showUI(false)
        host.textChanged()
    }

    // endregion

    // region Звук

    private fun ensureCapture(): VoiceCapture = capture ?: VoiceCapture(
        context,
        sink = { samples -> engine.push(samples) },
        onFailure = { failure -> captureFailed(failure) },
    ).also { capture = it }

    private fun startCapture() {
        engine.resetMeter()
        if (BuildConfig.DEBUG) {
            val file = VoiceFileSource.testFile(context)
            val source = file?.let { VoiceFileSource.open(it) { samples -> engine.push(samples) } }
            if (source != null) {
                Log.i(VoiceEngine.TAG, "отладка, звук из ${file.name}")
                testSource = source
                source.start()
                return
            }
        }
        ensureCapture().start()
    }

    private fun stopCapture() {
        capture?.stop()
        testSource?.stop()
        testSource = null
    }

    private fun captureFailed(failure: VoiceCapture.Failure) {
        if (phase == Phase.IDLE || phase == Phase.FINISHING) return
        val text = when (failure) {
            VoiceCapture.Failure.Denied -> "Нет доступа к микрофону: разрешите его в приложении Keytnos"
            is VoiceCapture.Failure.Unavailable -> "Запись недоступна (${failure.reason})"
            is VoiceCapture.Failure.Interrupted -> "Запись прервалась (${failure.reason})"
        }
        finishNow()
        showMessage(text)
    }

    private fun levelChanged(level: Float, speaking: Boolean) {
        this.level = level
        this.speaking = speaking
        if (speaking && (phase == Phase.RECORDING || phase == Phase.TAIL)) lastSpeech = now
    }

    // endregion

    // region Движок

    private fun startDownload() {
        downloading = true
        downloadProgress = 0.0
        downloadText = "Загрузка 0 из ${VoiceModel.megabytes(VoiceModel.downloadSize)} МБ"
        VoiceModelDownloader.start(context)
    }

    override fun downloadProgressed(progress: VoiceModelDownloader.Progress) {
        if (!downloading) return
        downloadProgress = progress.received.toDouble() / maxOf(1L, progress.total)
        downloadText = if (progress.installing) {
            "Готовлю движок…"
        } else {
            var text = "Загрузка ${VoiceModel.megabytes(progress.received)} из ${VoiceModel.megabytes(progress.total)} МБ"
            progress.secondsLeft?.let { text += " · ещё ${maxOf(1, Math.ceil(it).toInt())} с" }
            text
        }
        render()
    }

    override fun downloadFinished(error: VoiceModelException?) {
        if (!downloading) return
        downloading = false
        if (error == null) {
            engine.load()
            render()
            return
        }
        // запись ждала движок: сказанное уже не разобрать, клавиши возвращаются (до engine.fail: иначе
        // modelStateChanged скажет «не загрузился» вместо «не скачался»)
        if (phase != Phase.IDLE) {
            awaitingFinal = false
            stopCapture()
            close()
            if (error.kind != VoiceModelException.Kind.CANCELLED) showMessage("Движок не скачался: ${error.message}")
        }
        engine.fail(error.message)
    }

    private fun modelStateChanged(state: VoiceEngine.ModelState) {
        if (state is VoiceEngine.ModelState.Failed && phase != Phase.IDLE && !downloading) {
            awaitingFinal = false
            stopCapture()
            close()
            showMessage("Движок не загрузился: ${state.reason}")
        }
        render()
    }

    private fun scheduleUnload() {
        main.removeCallbacks(unloadTimer)
        main.postDelayed(unloadTimer, UNLOAD_DELAY_MS)
    }

    /**
     * Написание слов по словарю клавиатуры (зовёт поток движка голоса и ждёт): движок свайпа отвечает на своём потоке.
     * Пока движок свайпа не собран, слова идут как от tinyasr.
     */
    private fun dictionarySpelling(words: List<String>, language: KeyboardLanguage): List<String?> {
        val answer = AtomicReference<List<String?>>(emptyList())
        val done = CountDownLatch(1)
        try {
            swipe.onEngine { engine ->
                if (engine != null) {
                    answer.set(words.map { word ->
                        try {
                            engine.dictionarySpelling(word, language.dictionaryName)
                        } catch (e: Throwable) {
                            null
                        }
                    })
                }
                done.countDown()
            }
            done.await(SPELLING_WAIT_MS, TimeUnit.MILLISECONDS)
        } catch (e: RejectedExecutionException) {
            return emptyList()  // клавиатуру уже закрыли
        }
        return answer.get()
    }

    // endregion

    // region Слова tinyasr

    private fun handle(events: List<VoiceEvent>) {
        if (phase == Phase.IDLE && !awaitingFinal) return
        val flash = HashSet<Long>()
        for (event in events) {
            when (event) {
                is VoiceEvent.Partial -> {
                    if (discarding) continue
                    val old = draftOpen + draftTail
                    draftOpen = event.open
                    draftTail = event.tail
                    val new = event.open + event.tail
                    if (new.isNotEmpty()) lastSpeech = now
                    val base = nextPhraseRef()
                    for (i in new.indices) {
                        if (i < old.size && old[i] != new[i]) flash.add(key(WordRef(base.first, base.second, i)))
                    }
                }
                is VoiceEvent.Commit -> {
                    if (discarding) {
                        undo?.let { it.discarded = it.discarded + event.words }
                        continue
                    }
                    val old = draftOpen + draftTail
                    draftOpen = emptyList()
                    draftTail = emptyList()
                    val ref = commit(VoicePhrase(event.words, event.sessionStart, event.firstCanLower)) ?: continue
                    lastSpeech = now
                    val shown = regions[ref.region].displayWords[ref.phrase]
                    for (i in shown.indices) {
                        if (i < old.size && old[i] != shown[i]) flash.add(key(WordRef(ref.region, ref.phrase, i)))
                    }
                }
            }
        }
        render(flash)
    }

    /** Готовая фраза - в поле, к своему месту. Если место потеряно (курсор переставили), новое место у курсора. */
    private fun commit(phrase: VoicePhrase): WordRef? {
        if (phrase.words.isEmpty()) return null
        var r = regionForAppending()
        regions[r].phrases = regions[r].phrases + phrase
        if (!write(r)) {
            regions[r].phrases = regions[r].phrases.dropLast(1)
            r = newRegion()
            regions[r].phrases = listOf(phrase)
            if (!write(r)) {
                Log.e(VoiceEngine.TAG, "фраза не встала в поле")
                return null
            }
        }
        return WordRef(r, regions[r].phrases.size - 1, 0)
    }

    private fun regionForAppending(): Int {
        val r = regions.lastIndex
        if (r >= 0 && !regions[r].detached) {
            if (regions[r].matches(fieldContext(regions[r]))) return r
            regions[r].detached = true
        }
        return newRegion()
    }

    private fun newRegion(): Int {
        val context = host.editor.textBeforeCursor(CONTEXT_CHARS)
        val rule = when (host.editor.capsMode) {
            CapsMode.NONE -> VoiceTextRules.Capitalization.NONE
            CapsMode.WORDS -> VoiceTextRules.Capitalization.WORDS
            CapsMode.CHARACTERS -> VoiceTextRules.Capitalization.ALL
            CapsMode.SENTENCES -> VoiceTextRules.Capitalization.SENTENCES
        }
        regions.add(VoiceRegion(VoiceTextRules.needsSpace(context), VoiceTextRules.startsSentence(context, rule)))
        return regions.lastIndex
    }

    /** Текст перед курсором - не меньше записанного голосом, чтобы его хвост можно было сверить и стереть. */
    private fun fieldContext(region: VoiceRegion): String =
        host.editor.textBeforeCursor(maxOf(CONTEXT_CHARS, region.written.length + 64))

    /**
     * Поле догоняет место r: стирается расходящийся хвост, вписывается новый. false - поле перед курсором
     * уже не то, место отцеплено.
     */
    private fun write(r: Int): Boolean {
        val region = regions.getOrNull(r) ?: return false
        val target = region.text
        val context = fieldContext(region)
        val edit = if (!region.detached && region.matches(context)) VoiceRegion.edit(region.written, target, context) else null
        if (edit == null) {
            region.detached = true
            return false
        }
        val editor = host.editor
        editor.batch {
            if (edit.delete > 0) editor.deleteBefore(edit.delete)
            if (edit.insert.isNotEmpty()) editor.insert(edit.insert)
        }
        region.written = target
        host.textChanged()
        return true
    }

    /** Конец записи: последнее слово без запятой и с точкой, если предложение не закончено. */
    private fun tidyEnd() {
        val r = regions.lastIndex
        if (r < 0 || regions[r].detached) return
        val phrases = regions[r].phrases
        val p = phrases.lastIndex
        if (p < 0 || phrases[p].words.isEmpty()) return
        val words = phrases[p].words
        val word = words.last()
        val finished = VoiceTextRules.finished(word)
        if (finished == word) return
        regions[r].phrases = phrases.toMutableList().also { it[p] = phrases[p].copy(words = words.dropLast(1) + finished) }
        if (!write(r)) regions[r].phrases = phrases
    }

    private fun clearDraft() {
        if (draftOpen.isEmpty() && draftTail.isEmpty()) return
        draftOpen = emptyList()
        draftTail = emptyList()
        render()
    }

    // endregion

    // region Правка слов

    /** Куда встанет следующая фраза: в текущее место или в новое. */
    private fun nextPhraseRef(): Pair<Int, Int> {
        val r = regions.lastIndex
        if (r >= 0 && !regions[r].detached) return r to regions[r].phrases.size
        return regions.size to 0
    }

    private fun key(ref: WordRef): Long = ref.region * 1_000_000L + ref.phrase * 1_000L + ref.word

    private fun ref(key: Long): WordRef =
        WordRef((key / 1_000_000).toInt(), (key / 1_000 % 1_000).toInt(), (key % 1_000).toInt())

    private fun displayedWord(ref: WordRef): String? =
        regions.getOrNull(ref.region)?.displayWords?.getOrNull(ref.phrase)?.getOrNull(ref.word)

    /** Нажали на законченное слово: сверху варианты из словаря клавиатуры и «Стереть» (6 с или до нового нажатия). */
    private fun wordTapped(key: Long) {
        lastTouch = now  // и повторное нажатие, снимающее выделение, продлевает запись
        val ref = ref(key)
        if (selection == ref) return dropSelection()
        val word = displayedWord(ref) ?: return
        if (regions[ref.region].detached) return
        selection = ref
        selectionOptions = emptyList()
        val parts = VoiceTextRules.split(word)
        // «Стереть» сразу на своём месте, варианты подъедут, когда их найдёт словарь
        strip.showOptions(if (parts.core.isEmpty()) emptyList() else null)
        main.removeCallbacks(selectionTimer)
        main.postDelayed(selectionTimer, SELECTION_MS)
        render()
        if (parts.core.isEmpty()) return
        alternatives(parts.core.lowercase()) { options ->
            if (selection != ref) return@alternatives
            val seen = hashSetOf(VoiceTextRules.normalized(parts.core))
            val list = ArrayList<String>()
            for (option in options) {
                if (list.size >= 2) break
                if (seen.add(VoiceTextRules.normalized(option))) list.add(parts.lead + cased(option, parts.core) + parts.trail)
            }
            selectionOptions = list
            strip.showOptions(list)
        }
    }

    /**
     * Варианты замены слова из словаря клавиатуры: как подсказки к слову, набранному нажатиями, по центрам его букв
     * (VoiceHost.voiceAlternatives на iOS).
     */
    private fun alternatives(word: String, completion: (List<String>) -> Unit) {
        val geometry = host.geometry
        val centers = geometry?.letterCenters
        val keys = centers?.letters.orEmpty()
        val points = ArrayList<PointF>()
        for (c in word) {
            val k = KeytnosIme.keyIndex(c, keys)
            if (k < 0 || centers == null) {
                points.clear()  // слово не на языке клавиш: только словарь
                break
            }
            points.add(PointF(centers.x[k], centers.y[k]))
        }
        val areaW = (geometry?.lettersArea?.width() ?: (396 * density)) / density
        val areaH = (geometry?.lettersArea?.height() ?: (162 * density)) / density
        val (x, y, t) = TypingSuggester.gesture(points, areaW, areaH)
        alternativesRequest -= 1
        val request = TypingRequest(
            alternativesRequest, word,
            FloatArray(points.size) { points[it].x }, FloatArray(points.size) { points[it].y }, x, y, t,
        )
        swipe.suggest(request) { result -> completion(result.options) }
    }

    private fun cased(option: String, word: String): String = when {
        VoiceTextRules.isAllCaps(word) -> option.uppercase()
        word.firstOrNull()?.isUpperCase() == true -> VoiceTextRules.capitalizedFirst(option)
        else -> option
    }

    private fun replaceSelection(index: Int) {
        lastTouch = now
        val ref = selection
        if (ref == null || index !in selectionOptions.indices || displayedWord(ref) == null) return dropSelection()
        val region = regions[ref.region]
        val saved = region.phrases
        val phrase = saved[ref.phrase]
        region.phrases = saved.toMutableList().also {
            it[ref.phrase] = phrase.copy(words = phrase.words.toMutableList().also { w -> w[ref.word] = selectionOptions[index] })
        }
        dropSelection()
        if (!write(ref.region)) {
            region.phrases = saved
            showNote("Не вышло: текст в поле уже другой")
        }
        render(setOf(key(ref)))
    }

    private fun deleteSelection() {
        lastTouch = now
        val ref = selection
        if (ref == null || displayedWord(ref) == null) return dropSelection()
        val region = regions[ref.region]
        val saved = region.phrases
        val phrase = saved[ref.phrase]
        val words = phrase.words.toMutableList().also { it.removeAt(ref.word) }
        region.phrases = saved.toMutableList().also {
            if (words.isEmpty()) it.removeAt(ref.phrase) else it[ref.phrase] = phrase.copy(words = words)
        }
        dropSelection()
        if (!write(ref.region)) {
            region.phrases = saved
            showNote("Не вышло: текст в поле уже другой")
        }
        render()
    }

    private fun dropSelection() {
        main.removeCallbacks(selectionTimer)
        if (selection == null) return
        selection = null
        selectionOptions = emptyList()
        updateStripMode()
        render()
    }

    /**
     * Крестик: надиктованное в этой записи стирается из поля и панели, 5 с его можно вернуть.
     * Открытое предложение tinyasr закрывает, его слова тоже уходят в «Вернуть».
     */
    private fun clearAll() {
        lastTouch = now
        val hasDraft = draftOpen.isNotEmpty() || draftTail.isNotEmpty()
        val r = regions.lastIndex.takeIf { it >= 0 && !regions[it].detached }
        val hasText = r != null && !regions[r].isEmpty
        if (!hasText && !hasDraft) return
        if (hasDraft && (phase == Phase.RECORDING || phase == Phase.TAIL)) {
            discarding = true
            engine.finish(restart = if (phase == Phase.RECORDING || !finishAfterTail) language else null) { discarding = false }
        }
        undo = Undo(r, r?.let { regions[it].phrases } ?: emptyList(), emptyList())
        if (r != null) {
            val saved = regions[r].phrases
            regions[r].phrases = emptyList()
            if (!write(r)) {
                regions[r].phrases = saved
                undo = null
                showNote("Не вышло: текст в поле уже другой")
            }
        }
        draftOpen = emptyList()
        draftTail = emptyList()
        dropSelection()
        if (undo != null) {
            main.removeCallbacks(undoTimer)
            main.postDelayed(undoTimer, UNDO_MS)
        }
        updateStripMode()
        render()
    }

    private fun undoClear() {
        lastTouch = now
        val saved = undo ?: return
        undo = null
        main.removeCallbacks(undoTimer)
        var phrases = saved.phrases
        if (saved.discarded.isNotEmpty()) phrases = phrases + VoicePhrase(saved.discarded, sessionStart = false, firstCanLower = false)
        if (phrases.isNotEmpty()) {
            val i = saved.region
            val r = if (i != null && i in regions.indices && !regions[i].detached) i else regionForAppending()
            val current = regions[r].phrases
            regions[r].phrases = phrases + current
            if (!write(r)) {
                regions[r].phrases = current
                showNote("Не вышло: текст в поле уже другой")
            }
        }
        updateStripMode()
        render()
    }

    // endregion

    // region Вид

    private fun stripHeight(): Int = ((if (host.isCompact) 40 else 48) * density).toInt()

    /** Строка записи - на место строки подсказок (вид мог остаться в прежнем окне клавиатуры - переносим). */
    private fun attachStrip() {
        val view = strip
        (view.parent as? ViewGroup)?.removeView(view)
        host.showTopBar(view, stripHeight())
    }

    /** Панель - на место клавиш. */
    private fun attachPanel() {
        val view = panel
        if (view.parent != null) (view.parent as? ViewGroup)?.removeView(view)
        view.visibility = View.VISIBLE
        host.showPanel(view, false)
    }

    private fun showUI(visible: Boolean) {
        messageTimer?.let { main.removeCallbacks(it) }
        messageTimer = null
        if (visible) {
            strip.showLiveLayer()
            attachStrip()
            val view = panel
            view.animate().cancel()
            attachPanel()
            host.showKeys(false)
            if (animationsEnabled()) {
                view.alpha = 0f
                view.animate().alpha(1f).setDuration(300).start()
            } else {
                view.alpha = 1f
            }
        } else {
            host.showTopBar(null, 0)
            host.showKeys(true)
            val view = panelView ?: return
            val removePanel = { if (phase == Phase.IDLE && view.parent != null) host.showPanel(null, false) }
            if (animationsEnabled() && view.visibility == View.VISIBLE && view.isAttachedToWindow) {
                view.animate().alpha(0f).setDuration(250).withEndAction(removePanel).start()
            } else {
                removePanel()
            }
        }
    }

    /**
     * Экран не гаснет, пока открыт голосовой ввод: человек диктует, не касаясь экрана, и смотрит на текст.
     * Флаг держит строка записи: она в окне клавиатуры всю запись, и в паузе с клавишами тоже;
     * клавиатура ушла с экрана - флаг больше не действует.
     */
    private fun keepScreenOn(on: Boolean) {
        (if (on) strip else stripView)?.keepScreenOn = on
    }

    /** Сообщение на месте подсказок, когда голос не включился (нет разрешения, нет сети...), на 4 с. */
    private fun showMessage(text: String) {
        Log.i(VoiceEngine.TAG, text)
        messageTimer?.let { main.removeCallbacks(it) }
        strip.showMessage(text)
        if (phase == Phase.IDLE) attachStrip()
        val timer = Runnable {
            messageTimer = null
            if (phase != Phase.IDLE) return@Runnable
            host.showTopBar(null, 0)
            strip.showLiveLayer()
        }
        messageTimer = timer
        main.postDelayed(timer, MESSAGE_MS)
    }

    /** Короткая заметка во время записи: на месте строки записи на 2 с. */
    private fun showNote(text: String) {
        strip.showMessage(text)
        messageTimer?.let { main.removeCallbacks(it) }
        val timer = Runnable {
            messageTimer = null
            updateStripMode()
        }
        messageTimer = timer
        main.postDelayed(timer, NOTE_MS)
    }

    private fun updateStripMode() {
        if (phase == Phase.IDLE) return
        if (selection != null) return  // варианты слова показывает wordTapped
        when {
            undo != null -> strip.showUndo()
            phase == Phase.KEYS -> strip.showKeys()
            else -> strip.showLiveLayer()
        }
    }

    private fun render(flash: Set<Long> = emptySet()) {
        if (phase == Phase.IDLE) return
        val panel = panel
        // слова: законченные по местам, потом открытое предложение
        val items = ArrayList<VoiceTextView.Item>()
        for ((r, region) in regions.withIndex()) {
            for ((p, words) in region.displayWords.withIndex()) {
                for ((w, word) in words.withIndex()) {
                    val ref = WordRef(r, p, w)
                    val style = when {
                        region.detached -> VoiceTextView.Style.FIXED
                        selection == ref -> VoiceTextView.Style.SELECTED
                        else -> VoiceTextView.Style.DONE
                    }
                    items.add(VoiceTextView.Item(key(ref), word, style))
                }
            }
        }
        val next = nextPhraseRef()
        for ((i, word) in (draftOpen + draftTail).withIndex()) {
            val style = if (i < draftOpen.size) VoiceTextView.Style.OPEN else VoiceTextView.Style.TAIL
            items.add(VoiceTextView.Item(key(WordRef(next.first, next.second, i)), word, style))
        }
        panel.text.set(items, flash)
        val waiting = downloading || engine.modelState == VoiceEngine.ModelState.Loading
        panel.text.hint = when {
            waiting -> "Говори, текст появится после загрузки"
            phase == Phase.PAUSED -> "Пауза"
            else -> "Говори"
        }
        // кнопки
        val paused = phase == Phase.PAUSED
        panel.pauseButton.set(if (paused) "Дальше" else "Пауза", if (paused) R.drawable.ic_voice_play else R.drawable.ic_voice_pause)
        panel.middleIsLanguage = !paused
        panel.middleButton.set(if (paused) "Клавиши" else language.displayName, if (paused) R.drawable.ic_voice_keyboard else null)
        val enabled = phase != Phase.FINISHING
        for (button in listOf(panel.pauseButton, panel.middleButton, panel.doneButton)) button.isEnabled = enabled
        renderStrip()
    }

    private fun renderStrip() {
        val strip = strip
        val r = regions.lastOrNull()
        val hasText = r != null && !r.detached && !r.isEmpty
        val canClear = hasText || draftOpen.isNotEmpty() || draftTail.isNotEmpty()
        if (downloading) {
            strip.showLive(downloadText, VoiceStripView.Dot.LOADING, null, null)
            strip.setProgress(downloadProgress)
            return
        }
        strip.setProgress(null)
        var dot = VoiceStripView.Dot.RECORDING
        val stat = when (phase) {
            Phase.TAIL -> if (finishAfterTail) "Дописываю…" else "Дослушиваю…"
            Phase.PAUSED, Phase.KEYS -> {
                dot = VoiceStripView.Dot.PAUSED
                "Пауза, не слушаю"
            }
            Phase.FINISHING -> "Дописываю…"
            else -> if (ptt) "Говори, в конце отпусти палец" else "Слушаю"
        }
        val seconds = recorded.toInt()
        strip.showLive(
            stat, dot, "%d:%02d".format(seconds / 60, seconds % 60),
            if (phase == Phase.FINISHING) null else canClear,
        )
    }

    // endregion

    // region Кадры

    private fun scheduleFrame() {
        if (frameScheduled) return
        frameScheduled = true
        Choreographer.getInstance().postFrameCallback(frameCallback)
    }

    private fun stopFrames() {
        if (!frameScheduled) return
        frameScheduled = false
        Choreographer.getInstance().removeFrameCallback(frameCallback)
    }

    private fun tick() {
        val t = now
        val dt = (t - lastFrame).coerceIn(0.0, 0.1)
        lastFrame = t
        val live = phase == Phase.RECORDING || (phase == Phase.TAIL && t < tailUntil)
        if (live) recorded += dt
        if (phase == Phase.TAIL) {
            // «Готово» в середине слова: конец, когда 0,2 с тишины или прошла секунда; «Пауза» - всегда секунда
            val quiet = finishAfterTail && t - lastSpeech >= 0.2
            if (t >= tailUntil || quiet) endTail()
        }
        if (phase == Phase.RECORDING && !ptt && !downloading && engine.modelState == VoiceEngine.ModelState.Ready &&
            t - maxOf(lastSpeech, lastTouch) > SILENCE_LIMIT
        ) {
            Log.i(VoiceEngine.TAG, "15 с тишины, конец записи")
            finishNow()
        }
        if ((phase == Phase.PAUSED || phase == Phase.KEYS) && t - pausedAt > PAUSE_LIMIT) {
            Log.i(VoiceEngine.TAG, "долгая пауза, конец записи")
            finishNow()
        }
        if (phase == Phase.IDLE) return
        // волна: шум ниже порога «слышен голос» - точки, голос - волны; в паузе и после «Готово» стоит
        val panel = panel
        panel.wave.update(if (speaking) level else 0f, live, SystemClock.uptimeMillis(), !animationsEnabled())
        panel.wave.alpha = if (phase == Phase.PAUSED || phase == Phase.FINISHING) 0.35f else 1f
        renderStrip()
    }

    // endregion

    companion object {
        /** Сколько ждать тишины в записи без рук до конца записи, и сколько можно стоять на паузе, с. */
        private const val SILENCE_LIMIT = 15.0
        private const val PAUSE_LIMIT = 120.0

        /** Сколько держать движок в памяти после записи. */
        private const val UNLOAD_DELAY_MS = 30_000L
        private const val SELECTION_MS = 6_000L
        private const val UNDO_MS = 5_000L
        private const val MESSAGE_MS = 4_000L
        private const val NOTE_MS = 2_000L

        /** Сколько знаков перед курсором брать у поля для сверки места. */
        private const val CONTEXT_CHARS = 1000

        /** Сколько поток голоса ждёт написания по словарю, мс. */
        private const val SPELLING_WAIT_MS = 500L
    }
}
