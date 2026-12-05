package net.sit30.keyboard.ime

import android.icu.text.BreakIterator
import android.inputmethodservice.InputMethodService
import android.os.Build
import android.text.InputType
import android.view.KeyEvent
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.ExtractedTextRequest
import android.view.inputmethod.InputConnection
import net.sit30.keyboard.input.CapsMode
import net.sit30.keyboard.input.FieldSnapshot
import net.sit30.keyboard.input.TextEditor

/** Поле приложения для TextInput: всё через InputConnection текущего поля. */
class InputConnectionEditor(private val service: InputMethodService) : TextEditor {
    private val ic: InputConnection? get() = service.currentInputConnection
    private val info: EditorInfo? get() = service.currentInputEditorInfo

    override fun textBeforeCursor(max: Int): String = ic?.getTextBeforeCursor(max, 0)?.toString() ?: ""

    override fun textAfterCursor(max: Int): String = ic?.getTextAfterCursor(max, 0)?.toString() ?: ""

    override fun selectedText(): String = ic?.getSelectedText(0)?.toString() ?: ""

    override fun insert(text: String) {
        ic?.commitText(text, 1)
    }

    override fun deleteBefore(length: Int) {
        if (length > 0) ic?.deleteSurroundingText(length, 0)
    }

    override fun deleteBackward() {
        val ic = ic ?: return
        if (!ic.getSelectedText(0).isNullOrEmpty()) {
            ic.commitText("", 1)
            return
        }
        val before = ic.getTextBeforeCursor(32, 0)?.toString().orEmpty()
        if (before.isEmpty()) {
            // перед курсором пусто: пусть поле само решит (некоторые убирают так «значки» адресатов)
            service.sendDownUpKeyEvents(KeyEvent.KEYCODE_DEL)
            return
        }
        // последний знак целиком: эмодзи из нескольких кодов, буква с ударением
        val it = BreakIterator.getCharacterInstance()
        it.setText(before)
        val start = it.preceding(before.length).coerceAtLeast(0)
        ic.deleteSurroundingText(before.length - start, 0)
    }

    override fun deleteAround(before: Int, after: Int) {
        if (before > 0 || after > 0) ic?.deleteSurroundingText(before, after)
    }

    override fun enter() {
        val ic = ic ?: return
        val options = info?.imeOptions ?: 0
        val action = options and EditorInfo.IME_MASK_ACTION
        if (options and EditorInfo.IME_FLAG_NO_ENTER_ACTION == 0 &&
            action != EditorInfo.IME_ACTION_NONE && action != EditorInfo.IME_ACTION_UNSPECIFIED
        ) {
            ic.performEditorAction(action)
        } else {
            service.sendKeyChar('\n')
        }
    }

    override fun snapshot(): FieldSnapshot? {
        val extracted = ic?.getExtractedText(ExtractedTextRequest(), 0) ?: return null
        val text = extracted.text?.toString() ?: return null
        return FieldSnapshot(text, extracted.startOffset, extracted.selectionStart, extracted.selectionEnd)
    }

    override fun setCursor(position: Int) {
        ic?.setSelection(position, position)
    }

    override fun moveByKeys(columns: Int): Boolean {
        val ic = ic ?: return false
        var moved = false
        repeat(kotlin.math.abs(columns)) {
            // у края текста стрелка увела бы фокус на соседнее поле: туда не жмём
            val edge = if (columns > 0) ic.getTextAfterCursor(1, 0) else ic.getTextBeforeCursor(1, 0)
            if (edge.isNullOrEmpty()) return moved
            service.sendDownUpKeyEvents(if (columns > 0) KeyEvent.KEYCODE_DPAD_RIGHT else KeyEvent.KEYCODE_DPAD_LEFT)
            moved = true
        }
        return moved
    }

    override fun moveLines(lines: Int) {
        repeat(kotlin.math.abs(lines)) {
            service.sendDownUpKeyEvents(if (lines > 0) KeyEvent.KEYCODE_DPAD_DOWN else KeyEvent.KEYCODE_DPAD_UP)
        }
    }

    private val inputClass: Int get() = (info?.inputType ?: 0) and InputType.TYPE_MASK_CLASS
    private val variation: Int get() = (info?.inputType ?: 0) and InputType.TYPE_MASK_VARIATION

    override val isMultiLine: Boolean
        get() = inputClass == InputType.TYPE_CLASS_TEXT && (info?.inputType ?: 0) and InputType.TYPE_TEXT_FLAG_MULTI_LINE != 0

    override val capsMode: CapsMode
        get() {
            val type = info?.inputType ?: 0
            if (inputClass != InputType.TYPE_CLASS_TEXT || isPassword || isEmailOrUrl) return CapsMode.NONE
            return when {
                type and InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS != 0 -> CapsMode.CHARACTERS
                type and InputType.TYPE_TEXT_FLAG_CAP_WORDS != 0 -> CapsMode.WORDS
                type and InputType.TYPE_TEXT_FLAG_CAP_SENTENCES != 0 -> CapsMode.SENTENCES
                else -> CapsMode.NONE
            }
        }

    override val isEmailOrUrl: Boolean
        get() = inputClass == InputType.TYPE_CLASS_TEXT && variation in setOf(
            InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS,
            InputType.TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS,
            InputType.TYPE_TEXT_VARIATION_URI,
        )

    override val isPassword: Boolean
        get() = (inputClass == InputType.TYPE_CLASS_TEXT && variation in setOf(
            InputType.TYPE_TEXT_VARIATION_PASSWORD,
            InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD,
            InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD,
        )) || (inputClass == InputType.TYPE_CLASS_NUMBER && variation == InputType.TYPE_NUMBER_VARIATION_PASSWORD)

    /** Не учимся в паролях, почте и адресах, в цифрах и там, где приложение просит не запоминать (инкогнито). */
    override val learningAllowed: Boolean
        get() {
            val info = info ?: return false
            if (inputClass != InputType.TYPE_CLASS_TEXT || isPassword || isEmailOrUrl) return false
            if (variation == InputType.TYPE_TEXT_VARIATION_FILTER) return false
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
                info.imeOptions and EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING != 0
            ) return false
            return true
        }

    override fun batch(block: () -> Unit) {
        val ic = ic
        if (ic == null) {
            block()
            return
        }
        ic.beginBatchEdit()
        try {
            block()
        } finally {
            ic.endBatchEdit()
        }
    }
}
