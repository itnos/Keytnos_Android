package net.sit30.keyboard.emoji

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.util.Log
import android.view.View
import android.view.ViewGroup
import java.util.concurrent.FutureTask
import net.sit30.keyboard.ime.EmojiFeature
import net.sit30.keyboard.ime.KeyboardHost
import net.sit30.keyboard.layout.Key
import net.sit30.keyboard.layout.KeyAction

/**
 * Панель смайликов (EmojiController на iOS): значок смайлика справа в строке подсказок открывает её
 * на месте строки и клавиш. Внизу «АБВ» и вкладки разделов, справа «стереть», сверху «Поиск» и крестик.
 * По умолчанию открыта история: чаще выбираемые - слева сверху (EmojiHistory).
 * Поиск: поле и ряд найденного встают над обычными клавишами, нажатия и свайп идут в запрос, а не в поле.
 * Всё - с главного потока; каталог читается заранее на своём потоке.
 */
class EmojiController(private val host: KeyboardHost) : EmojiFeature {
    /** Что сейчас на месте клавиатуры: обычные клавиши, панель смайликов или поиск над клавишами. */
    private enum class Mode { CLOSED, PANEL, SEARCH }

    private var mode = Mode.CLOSED
    private val context: Context = host.context
    private val history = EmojiHistory(EmojiHistory.preferences(context))

    /**
     * Каталог (emoji.tsv и проверка шрифта) читается на своём потоке вскоре после появления клавиатуры,
     * чтобы панель открывалась сразу; если панель открыли раньше - читается тут же, на главном.
     */
    private val loader = FutureTask { EmojiCatalog.load(context.applicationContext) }
    private var catalog: EmojiCatalog? = null
    private var panel: EmojiPanelView? = null
    private var searchBar: EmojiSearchBar? = null
    private var query = ""

    init {
        Handler(Looper.getMainLooper()).postDelayed({
            Thread({
                Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND)
                loader.run()
            }, "KeytnosEmoji").start()
        }, PRELOAD_DELAY_MS)
    }

    override val isSearching: Boolean get() = mode == Mode.SEARCH

    // region Панель

    /** Значок смайлика в строке подсказок: панель на истории. */
    override fun open() {
        if (mode != Mode.CLOSED) return
        val catalog = catalog() ?: return
        val panel = panel()
        panel.lettersTitle = host.language.lettersPageLabel
        panel.show(history.top().filter(catalog::contains), catalog.sections)
        setMode(Mode.PANEL)
    }

    /** «АБВ» или крестик: обратно к буквам. */
    private fun close() {
        if (mode == Mode.CLOSED) return
        panel?.stopRepeating()
        setMode(Mode.CLOSED)
    }

    /** Клавиатура спрятана (другое приложение, другое поле): в следующий раз - буквы. */
    override fun keyboardHidden() {
        close()
    }

    /**
     * Сменилась тема или ориентация. При этом система пересоздаёт окно клавиатуры: открытая панель
     * (или поиск) встаёт в новое окно, поиск - ещё и с новой высотой.
     */
    override fun appearanceChanged() {
        applyAppearance()
        when (mode) {
            Mode.CLOSED -> Unit
            Mode.PANEL -> panel?.let { if (it.parent !== host.strip.parent) host.showPanel(detached(it), true) }
            Mode.SEARCH -> searchBar?.let { host.showTopBar(detached(it), EmojiSearchBar.height(host.isCompact, density)) }
        }
    }

    override fun trimMemory() {
        catalog?.releaseSearchIndex()
    }

    private fun catalog(): EmojiCatalog? {
        catalog?.let { return it }
        loader.run()  // загрузка ещё не началась - читаем здесь; уже идёт - ждём её
        val loaded = try {
            loader.get()
        } catch (e: Exception) {
            Log.e(EmojiCatalog.TAG, "каталог не прочитан", e)
            null
        }
        catalog = loaded
        return loaded
    }

    private fun panel(): EmojiPanelView = panel ?: EmojiPanelView(context).also { view ->
        view.onPick = { pick(it) }
        view.onClose = { close() }
        view.onSearch = { startSearch() }
        view.onDelete = { host.textInput.handleTap(Key(KeyAction.Backspace, 1f), null) }
        panel = view
        applyAppearance()
    }

    private fun searchBar(): EmojiSearchBar = searchBar ?: EmojiSearchBar(context).also { view ->
        view.onPick = { pick(it) }
        view.onCancel = { endSearch() }
        searchBar = view
        applyAppearance()
    }

    private fun applyAppearance() {
        val theme = EmojiTheme.from(host.theme)
        val compact = host.isCompact
        panel?.let {
            if (it.theme != theme) it.theme = theme
            it.compact = compact
        }
        searchBar?.let {
            if (it.theme != theme) it.theme = theme
            it.compact = compact
        }
    }

    /** Смайлик в поле (через TextInput: по очереди с недораспознанными словами свайпа) и в историю. */
    private fun pick(emoji: String) {
        host.textInput.insertEmoji(emoji)
        history.record(emoji)
    }

    /**
     * Панель - на месте строки подсказок и клавиш; поиск - клавиши видны, строку подсказок заменяют поле
     * и ряд найденного. Клавиши после панели и поиска - на буквах, в поиске Shift выключен,
     * клавиша ввода - «Готово» (host.refreshKeys).
     */
    private fun setMode(newMode: Mode) {
        val old = mode
        mode = newMode
        if (old == Mode.SEARCH) host.showTopBar(null, 0)
        when (newMode) {
            Mode.PANEL -> host.showPanel(detached(panel()), true)
            Mode.SEARCH -> {
                host.showPanel(null, false)
                host.showTopBar(detached(searchBar()), EmojiSearchBar.height(host.isCompact, density))
            }
            Mode.CLOSED -> if (old == Mode.PANEL) host.showPanel(null, false)
        }
        if (newMode != Mode.PANEL || old == Mode.SEARCH) host.refreshKeys()
    }

    /** View уходит из прежнего окна клавиатуры (его пересоздала система), чтобы встать в новое. */
    private fun <T : View> detached(view: T): T {
        (view.parent as? ViewGroup)?.removeView(view)
        return view
    }

    private val density: Float get() = context.resources.displayMetrics.density

    // endregion

    // region Поиск

    private fun startSearch() {
        if (mode != Mode.PANEL) return
        panel?.stopRepeating()
        query = ""
        searchBar()
        updateResults()
        setMode(Mode.SEARCH)
    }

    /** Крестик поиска или клавиша ввода: обратно к панели. */
    private fun endSearch() {
        if (mode != Mode.SEARCH) return
        query = ""
        setMode(Mode.PANEL)
    }

    /** Поиск смайликов: буквы, знаки, пробел и «стереть» правят запрос, ввод возвращает к панели. */
    override fun searchKey(key: Key, text: String?): Boolean {
        if (mode != Mode.SEARCH) return false
        when (key.action) {
            is KeyAction.Letter, is KeyAction.Symbol -> text?.let { type(it) }
            KeyAction.Space -> {
                type(" ")
                host.refreshKeys()  // со страницы знаков - снова буквы, как после пробела в тексте
            }
            KeyAction.Backspace -> deleteBackward()
            KeyAction.Enter -> endSearch()
            KeyAction.Shift -> Unit
            else -> return false  // страницы знаков и глобус работают как обычно
        }
        return true
    }

    /** Слово свайпа - в запрос отдельным словом. */
    override fun searchWord(word: String) {
        if (mode != Mode.SEARCH) return
        if (query.isNotEmpty() && !query.endsWith(" ")) query += " "
        query += word.lowercase()
        updateResults()
    }

    /** Буква, цифра, знак или пробел с клавиш - в запрос. */
    private fun type(text: String) {
        if (text == " " && (query.isEmpty() || query.endsWith(" "))) return
        query += text.lowercase()
        updateResults()
    }

    private fun deleteBackward() {
        if (query.isEmpty()) return
        query = query.substring(0, query.offsetByCodePoints(query.length, -1))
        updateResults()
    }

    private fun updateResults() {
        val bar = searchBar ?: return
        bar.query = query
        val catalog = catalog ?: return
        if (EmojiCatalog.words(query).isEmpty()) {
            bar.show(history.top().filter(catalog::contains), "Например: сердце, улыбка, cat")
        } else {
            bar.show(catalog.search(query) { history.score(it) }, "Ничего не нашлось")
        }
    }

    // endregion

    private companion object {
        /** Каталог читается через 1,5 с после появления клавиатуры: первым грузится движок свайпа. */
        const val PRELOAD_DELAY_MS = 1500L
    }
}
