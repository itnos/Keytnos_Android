package net.sit30.keytnos.layout

import android.graphics.PointF
import android.graphics.RectF
import java.util.Locale
import kotlin.math.abs

/** Язык клавиатуры: раскладка букв и словарь свайпа. Переключается свайпом по пробелу и глобусом. */
enum class KeyboardLanguage(
    /** Код языка: ключ таблиц, словаря и настроек. */
    val code: String,
    /** Надпись на пробеле - название языка на нём самом. */
    val displayName: String,
    /** Надпись клавиши возврата со страниц знаков к буквам. */
    val lettersPageLabel: String,
    /** Имя файла словаря в ассетах (ru_aosp.trie, en_aosp.trie). */
    val dictionaryName: String,
) {
    RUSSIAN("ru", "Русский", "АБВ", "ru_aosp"),
    ENGLISH("en", "English", "ABC", "en_aosp");

    val locale: Locale get() = Locale.forLanguageTag(if (this == RUSSIAN) "ru-RU" else "en-US")

    /**
     * Буквенные ряды. Русская - как на iPhone: 11, 11 и 9 букв; совпадает с раскладкой «East Slavic» FUTO.
     * Английская - QWERTY 10, 9 и 7; совпадает с en_qwerty FUTO (q = 0,05, a = 0,10, z = 0,20).
     */
    internal val letterRows: List<String>
        get() = when (this) {
            RUSSIAN -> listOf("йцукенгшщзх", "фывапролджэ", "ячсмитьбю")
            ENGLISH -> listOf("qwertyuiop", "asdfghjkl", "zxcvbnm")
        }

    /** Сколько буквенных клавиш помещается в ряд. */
    internal val rowUnits: Float get() = if (this == RUSSIAN) 11f else 10f

    /** Ширина Shift и «стереть» в третьем ряду. */
    internal val functionWidth: Float get() = if (this == RUSSIAN) 1f else 1.5f

    /** Буквы по долгому нажатию - из таблицы AOSP (KeyAlternates.kt, tools/build_alternates.py). */
    internal val alternates: Map<String, KeyAlternatives> get() = KeyAlternatesTable.table[code] ?: emptyMap()

    /**
     * Знаки над буквами (настройка «Дополнительные символы»): по строке на буквенный ряд, по знаку на букву слева
     * направо. Русская - цифры, частые знаки, валюты и кавычки-ёлочки; английская - те же знаки на тех же местах,
     * сколько клавиш в ряду.
     */
    internal val extraSymbolRows: List<List<String>>
        get() = EXTRA_SYMBOL_ROWS.zip(letterRows) { symbols, letters -> symbols.take(letters.length) }

    /** Следующий язык при свайпе по пробелу (direction: 1 - вправо, -1 - влево). */
    fun switched(direction: Int): KeyboardLanguage {
        val all = entries
        val step = if (direction >= 0) 1 else all.size - 1
        return all[(ordinal + step) % all.size]
    }

    companion object {
        fun fromCode(code: String?): KeyboardLanguage = entries.firstOrNull { it.code == code } ?: RUSSIAN

        private val EXTRA_SYMBOL_ROWS = listOf(
            listOf("1", "2", "3", "4", "5", "6", "7", "8", "9", "0", "~"),
            listOf("-", "/", ":", ";", "(", ")", "₽", "&", "@", "\"", "="),
            listOf("\$", "€", ".", ",", "?", "!", "'", "«", "»"),
        )
    }
}

/** Что делает клавиша. */
sealed interface KeyAction {
    /** Буква: печатается нажатием и участвует в свайпе. */
    data class Letter(val text: String) : KeyAction

    /** Цифра или знак: только нажатие. */
    data class Symbol(val text: String) : KeyAction
    data object Shift : KeyAction
    data object Backspace : KeyAction
    data object Space : KeyAction
    data object Enter : KeyAction

    /** Нажатие - смена языка, удержание - меню глобуса (GlobeMenuItem). */
    data object Globe : KeyAction
    data class Page(val page: KeyboardPage) : KeyAction
}

enum class KeyboardPage {
    LETTERS,

    /** «123»: цифры и частые знаки. */
    SYMBOLS,

    /** «#+=»: скобки, математика, валюты. */
    MORE_SYMBOLS,
}

/**
 * Меню глобуса по удержанию: значки в ряд над глобусом, сразу выбраны настройки;
 * палец ведут вбок по значкам, при отпускании срабатывает выбранный.
 */
enum class GlobeMenuItem {
    /** Открыть приложение Keytnos с настройками. */
    SETTINGS,

    /** Свернуть клавиатуру. */
    HIDE_KEYBOARD,

    /** Закрыть: переключиться на следующую клавиатуру системы. */
    NEXT_KEYBOARD,
}

data class Key(
    val action: KeyAction,
    /** Ширина в «клавишах» раскладки: 1 - буква. Ширина ряда - KeyboardLayout.rowUnits. */
    val width: Float,
    /** Буквы и знаки по долгому нажатию: [ё, е] на «е», [a, à, á, …] на «a», [; / ( ) # … ! ?] на точке. */
    val alternatives: KeyAlternatives? = null,
    /** Знак мелко над буквой (настройка «Дополнительные символы»): первый в ряду долгого нажатия и выбран сразу. */
    val hint: String? = null,
) {
    val letter: String? get() = (action as? KeyAction.Letter)?.text

    /** Та же клавиша со знаком над буквой: долгое нажатие открывает [знак, прежние буквы] с выбранным знаком ([5, ё, е] на «е», [1] на «й»). */
    fun withHint(hint: String): Key =
        copy(hint = hint, alternatives = KeyAlternatives(listOf(hint) + (alternatives?.options ?: emptyList()), 0))
}

/**
 * Раскладка страницы: ряды клавиш. Ряд короче rowUnits ставится по центру
 * (средний ряд английской раскладки, как на iPhone).
 */
class KeyboardLayout(
    val page: KeyboardPage,
    val language: KeyboardLanguage,
    /** Сколько буквенных клавиш помещается в ряд. */
    val rowUnits: Float,
    val rows: List<List<Key>>,
    /** Высоты рядов в долях обычного ряда: ряд цифр над буквами ниже (NUMBER_ROW_HEIGHT), остальные - 1. */
    val rowHeights: List<Float> = List(rows.size) { 1f },
) {
    companion object {
        /**
         * numberRow - ряд цифр 1-0 над буквами (настройка «Ряд цифр над буквами»), extraSymbols - знаки мелко над буквами,
         * долгое нажатие ставит знак (настройка «Дополнительные символы»).
         */
        fun forPage(page: KeyboardPage, language: KeyboardLanguage, numberRow: Boolean = false, extraSymbols: Boolean = false): KeyboardLayout = when (page) {
            KeyboardPage.LETTERS -> letters(language, numberRow, extraSymbols)
            KeyboardPage.SYMBOLS -> symbols(language, more = false)
            KeyboardPage.MORE_SYMBOLS -> symbols(language, more = true)
        }

        fun letters(language: KeyboardLanguage, numberRow: Boolean = false, extraSymbols: Boolean = false): KeyboardLayout {
            val rows = language.letterRows
            val alternates = language.alternates
            val hints = if (extraSymbols) language.extraSymbolRows else emptyList()
            fun letterRow(row: Int) = rows[row].mapIndexed { i, c ->
                val s = c.toString()
                val key = Key(KeyAction.Letter(s), 1f, alternates[s])
                // с рядом цифр над буквами верхний ряд букв без знаков: цифры и так в ряду сверху
                hints.getOrNull(row)?.getOrNull(i)?.takeUnless { numberRow && row == 0 }?.let { key.withHint(it) } ?: key
            }
            val third = listOf(Key(KeyAction.Shift, language.functionWidth)) + letterRow(2) +
                Key(KeyAction.Backspace, language.functionWidth)
            val letterRows = listOf(letterRow(0), letterRow(1), third, bottomRow(KeyboardPage.LETTERS, language.rowUnits))
            // ряд цифр - во всю ширину букв, по десять клавиш: свайп его не видит (нормировка - по буквам)
            val digits = "1234567890".map { Key(KeyAction.Symbol(it.toString()), language.rowUnits / 10f) }
            if (!numberRow) return KeyboardLayout(KeyboardPage.LETTERS, language, language.rowUnits, letterRows)
            return KeyboardLayout(
                KeyboardPage.LETTERS, language, language.rowUnits,
                listOf(digits) + letterRows, listOf(NUMBER_ROW_HEIGHT) + List(letterRows.size) { 1f },
            )
        }

        /** Ряд цифр над буквами - дополнительный, он ниже обычного ряда. */
        const val NUMBER_ROW_HEIGHT = 0.7f

        /**
         * Две страницы знаков: «123» - цифры и частые знаки, «#+=» (more) - скобки, математика, валюты.
         * Третий ряд у обеих одинаковый: клавиша другой страницы знаков («#+=» или «123»), . , ? ! ' и «стереть».
         */
        fun symbols(language: KeyboardLanguage, more: Boolean): KeyboardLayout {
            fun symbolRow(symbols: List<String>, width: Float) = symbols.map { Key(KeyAction.Symbol(it), width) }
            val page = if (more) KeyboardPage.MORE_SYMBOLS else KeyboardPage.SYMBOLS
            val first = if (more) listOf("[", "]", "{", "}", "#", "%", "^", "*", "+", "=")
            else listOf("1", "2", "3", "4", "5", "6", "7", "8", "9", "0")
            val second = if (more) listOf("_", "\\", "|", "~", "<", ">", "$", "€", "£", "·")
            else listOf("-", "/", ":", ";", "(", ")", "₽", "&", "@", "\"")
            val third = listOf(Key(KeyAction.Page(if (more) KeyboardPage.SYMBOLS else KeyboardPage.MORE_SYMBOLS), 1.5f)) +
                symbolRow(listOf(".", ",", "?", "!", "'"), 1.6f) + Key(KeyAction.Backspace, 1.5f)
            return KeyboardLayout(
                page, language, 11f,
                listOf(symbolRow(first, 1.1f), symbolRow(second, 1.1f), third, bottomRow(page, 11f)),
            )
        }

        /**
         * Нижний ряд один и тот же на всех раскладках и страницах: смена страницы («123» или «АБВ»), глобус,
         * запятая, пробел, точка, ввод. Доли считаются от 11 клавиш русской, пробел забирает остаток.
         */
        private fun bottomRow(page: KeyboardPage, units: Float): List<Key> {
            val scale = units / 11f
            val row = listOf(
                Key(KeyAction.Page(if (page == KeyboardPage.LETTERS) KeyboardPage.SYMBOLS else KeyboardPage.LETTERS), 1.5f * scale),
                Key(KeyAction.Globe, 1f * scale),
                Key(KeyAction.Symbol(","), 1f * scale),
                Key(KeyAction.Space, 0f),
                Key(KeyAction.Symbol("."), 1f * scale, PERIOD_ALTERNATIVES),
                Key(KeyAction.Enter, 2f * scale),
            )
            val used = row.sumOf { it.width.toDouble() }.toFloat()
            return row.map { if (it.action == KeyAction.Space) Key(KeyAction.Space, units - used) else it }
        }

        /** Знаки долгим нажатием на точку у пробела: сразу выбран «?» - он стоит над самой точкой. */
        private val PERIOD_ALTERNATIVES = KeyAlternatives(listOf(";", "/", "(", ")", "#", "…", "!", "?"), 7)
    }
}

/** Клавиша на экране: ячейка (вся зона нажатия, ячейки покрывают клавиатуру без щелей) и видимая плашка внутри неё. */
class PlacedKey(val key: Key, val row: Int, val cell: RectF, val frame: RectF)

/** Центры буквенных клавиш для движка: буквы строкой и координаты 0..1 в системе точек жеста. */
class LetterCenters(val letters: String, val x: FloatArray, val y: FloatArray)

/**
 * Геометрия клавиш для заданного размера, в пикселях. Ряды начинаются с y = 0.
 * hGap и vGap - промежутки между плашками, sideInset - отступ рядов от краёв.
 */
class KeyboardGeometry(layout: KeyboardLayout, width: Float, height: Float, hGap: Float, vGap: Float, sideInset: Float) {
    val keys: List<PlacedKey>

    /**
     * Область трёх буквенных рядов. Точки жеста и центры клавиш нормируются по ней в 0..1:
     * ширина ряда (rowUnits клавиш) -> 0..1 по x, три ряда -> 0..1 по y (как в обучении модели FUTO).
     * Ряд цифр над буквами в неё не входит: для движка с ним ничего не меняется.
     */
    val lettersArea: RectF

    /** Ширина одной клавиши (буквы) в пикселях. */
    val unit: Float

    init {
        // обычный ряд - rowHeight, ряды со своей долей (ряд цифр) - ниже; сверху вниз без промежутков
        val rowHeight = height / layout.rowHeights.sum()
        unit = (width - 2 * sideInset) / layout.rowUnits
        val placed = ArrayList<PlacedKey>()
        val tops = FloatArray(layout.rows.size + 1)
        for (r in layout.rows.indices) tops[r + 1] = tops[r] + rowHeight * layout.rowHeights[r]
        layout.rows.forEachIndexed { r, row ->
            val rowWidth = row.sumOf { it.width.toDouble() }.toFloat()
            var x = sideInset + (layout.rowUnits - rowWidth) / 2 * unit
            val y = tops[r]
            val h = tops[r + 1] - tops[r]
            row.forEachIndexed { i, key ->
                val w = key.width * unit
                val cell = RectF(x, y, x + w, y + h)
                // крайние ячейки тянутся до краёв экрана, чтобы промах мимо края попадал в клавишу
                if (i == 0) cell.left = 0f
                if (i == row.size - 1) cell.right = width
                val frame = RectF(x + hGap / 2, y + vGap / 2, x + w - hGap / 2, y + h - vGap / 2)
                placed.add(PlacedKey(key, r, cell, frame))
                x += w
            }
        }
        keys = placed
        val firstLetterRow = layout.rows.indexOfFirst { row -> row.any { it.letter != null } }.coerceAtLeast(0)
        lettersArea = RectF(sideInset, tops[firstLetterRow], sideInset + unit * layout.rowUnits, tops[firstLetterRow] + 3 * rowHeight)
    }

    fun keyAt(x: Float, y: Float): PlacedKey? {
        keys.firstOrNull { it.cell.contains(x, y) }?.let { return it }
        // выше или ниже клавиатуры: ближайшая по горизонтали клавиша крайнего ряда
        val row = if (y < 0) 0 else keys.maxOfOrNull { it.row } ?: 0
        return keys.filter { it.row == row }.minByOrNull { abs(it.cell.centerX() - x) }
    }

    fun normalized(x: Float, y: Float): PointF =
        PointF((x - lettersArea.left) / lettersArea.width(), (y - lettersArea.top) / lettersArea.height())

    /** Фактические центры буквенных клавиш в нормированных координатах. */
    val letterCenters: LetterCenters by lazy {
        val letters = StringBuilder()
        val xs = ArrayList<Float>()
        val ys = ArrayList<Float>()
        for (placed in keys) {
            val letter = placed.key.letter ?: continue
            val p = normalized(placed.frame.centerX(), placed.frame.centerY())
            letters.append(letter)
            xs.add(p.x)
            ys.add(p.y)
        }
        LetterCenters(letters.toString(), xs.toFloatArray(), ys.toFloatArray())
    }

    /** Та же раскладка того же размера: центры клавиш для движка не поменялись. */
    fun sameShape(other: KeyboardGeometry?): Boolean =
        other != null && other.lettersArea == lettersArea && other.keys.size == keys.size
}
