package net.sit30.keytnos.debug

import android.app.Activity
import android.os.Bundle
import android.text.InputType
import android.view.View
import android.widget.EditText
import android.widget.LinearLayout

/**
 * Только отладочная сборка: экран входа (адрес и пароль) для проверки предложений автозаполнения в строке подсказок.
 * Обычные EditText с подсказками автозаполнения, как на экранах входа приложений. Как включить - TestAutofillService.
 */
class TestLoginActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val pad = (24 * resources.displayMetrics.density).toInt()
        val login = EditText(this).apply {
            hint = "Адрес почты"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS
            setAutofillHints(View.AUTOFILL_HINT_EMAIL_ADDRESS)
        }
        val password = EditText(this).apply {
            hint = "Пароль"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            setAutofillHints(View.AUTOFILL_HINT_PASSWORD)
        }
        setContentView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad * 4, pad, pad)
            addView(login)
            addView(password)
        })
    }
}
