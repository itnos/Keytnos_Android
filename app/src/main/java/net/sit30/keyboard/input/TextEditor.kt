package net.sit30.keyboard.input

/** Как поле просит ставить заглавные буквы (флаги TYPE_TEXT_FLAG_CAP_* поля). */
enum class CapsMode { NONE, SENTENCES, WORDS, CHARACTERS }

/**
 * Текст поля и выделение в нём (UTF-16). Поле может отдать не весь текст, а кусок вокруг курсора:
 * offset - где этот кусок начинается в полном тексте; selectionStart и selectionEnd - внутри text.
 */
class FieldSnapshot(val text: String, val offset: Int, val selectionStart: Int, val selectionEnd: Int)

/**
 * Поле, в которое пишет клавиатура (UITextDocumentProxy на iOS). Реализация - в KeytnosIme
 * поверх InputConnection; все вызовы - с главного потока.
 */
interface TextEditor {
    /** Текст перед курсором (до max знаков UTF-16); пусто - начало поля или поля нет. */
    fun textBeforeCursor(max: Int = 1000): String

    /** Текст после курсора (до max знаков UTF-16). */
    fun textAfterCursor(max: Int = 1000): String

    /** Выделенный текст; пусто - выделения нет. */
    fun selectedText(): String

    /** Вставить текст на место курсора (или вместо выделенного). */
    fun insert(text: String)

    /** Стереть length знаков UTF-16 прямо перед курсором. */
    fun deleteBefore(length: Int)

    /** Стереть знак перед курсором (целиком, вместе с эмодзи из нескольких кодов) или выделенное. */
    fun deleteBackward()

    /** Стереть вокруг курсора: before знаков UTF-16 до него и after после. */
    fun deleteAround(before: Int, after: Int)

    /** Клавиша ввода: действие поля («Найти», «Отправить»…) или новая строка. */
    fun enter()

    /** Весь текст поля с выделением; null - поле его не отдаёт. */
    fun snapshot(): FieldSnapshot?

    /** Поставить курсор в абсолютную позицию (UTF-16). */
    fun setCursor(position: Int)

    /** Сдвинуть курсор на columns знаков стрелками поля (когда поле не отдаёт свой текст). */
    fun moveByKeys(columns: Int): Boolean

    /** Курсор на lines строк вниз (плюс) или вверх (минус) стрелками поля - по настоящим строкам. */
    fun moveLines(lines: Int)

    /** В поле несколько строк: можно ходить вверх и вниз. */
    val isMultiLine: Boolean

    val capsMode: CapsMode

    /** Поле почты или адреса сайта: после подсказки пробел не ставится. */
    val isEmailOrUrl: Boolean

    /** Поле пароля: ни свайпа, ни подсказок (на iPhone в таких полях система сама ставит свою клавиатуру). */
    val isPassword: Boolean

    /** Можно ли учить здесь слова человека: не пароли, не почта и адреса, не цифры и коды. */
    val learningAllowed: Boolean

    /** Несколько правок одним шагом: поле обновится один раз. */
    fun batch(block: () -> Unit)
}
