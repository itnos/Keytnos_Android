package net.sit30.keytnos.debug

import android.app.PendingIntent
import android.app.assist.AssistStructure
import android.content.Intent
import android.graphics.drawable.Icon
import android.os.Build
import android.os.CancellationSignal
import android.service.autofill.AutofillService
import android.service.autofill.Dataset
import android.service.autofill.FillCallback
import android.service.autofill.FillRequest
import android.service.autofill.FillResponse
import android.service.autofill.InlinePresentation
import android.service.autofill.SaveCallback
import android.service.autofill.SaveRequest
import android.text.InputType
import android.view.View
import android.view.autofill.AutofillId
import android.view.autofill.AutofillValue
import android.widget.RemoteViews
import android.widget.inline.InlinePresentationSpec
import androidx.annotation.RequiresApi
import androidx.autofill.inline.UiVersions
import androidx.autofill.inline.v1.InlineSuggestionUi
import net.sit30.keytnos.R

/**
 * Служба автозаполнения только для отладочной сборки: проверить в эмуляторе предложения менеджера паролей в строке
 * подсказок клавиатуры. На каждое текстовое поле предлагает два тестовых входа (адрес и пароль вымышленные).
 * В манифесте выключена; в эмуляторе:
 *   adb shell am broadcast -n net.sit30.keytnos/.debug.TestToggleReceiver --ez on true
 *   adb shell settings put secure autofill_service net.sit30.keytnos/.debug.TestAutofillService
 *   adb shell am start -n net.sit30.keytnos/.debug.TestLoginActivity
 * После проверки - вернуть прежнюю службу (settings put secure autofill_service <прежняя>) и выключить:
 *   adb shell am broadcast -n net.sit30.keytnos/.debug.TestToggleReceiver --ez on false
 */
@RequiresApi(Build.VERSION_CODES.R)
class TestAutofillService : AutofillService() {
    override fun onFillRequest(request: FillRequest, cancellationSignal: CancellationSignal, callback: FillCallback) {
        val structure = request.fillContexts.lastOrNull()?.structure ?: return callback.onSuccess(null)
        val fields = ArrayList<Pair<AutofillId, Boolean>>()
        fun walk(node: AssistStructure.ViewNode) {
            val id = node.autofillId
            if (id != null && node.autofillType == View.AUTOFILL_TYPE_TEXT) fields.add(id to isPassword(node))
            for (i in 0 until node.childCount) walk(node.getChildAt(i))
        }
        for (i in 0 until structure.windowNodeCount) walk(structure.getWindowNodeAt(i).rootViewNode)
        if (fields.isEmpty()) return callback.onSuccess(null)

        val specs = request.inlineSuggestionsRequest?.inlinePresentationSpecs.orEmpty()
        val response = FillResponse.Builder()
        for (n in 1..2) {
            val login = "test$n@example.com"
            val dataset = Dataset.Builder()
            for ((id, password) in fields) {
                val value = AutofillValue.forText(if (password) "test-password-$n" else login)
                val menu = RemoteViews(packageName, android.R.layout.simple_list_item_1).apply {
                    setTextViewText(android.R.id.text1, "Тестовый вход $n")
                }
                val inline = specs.getOrNull(minOf(n - 1, specs.size - 1))?.let { inlinePresentation(it, "Тестовый вход $n", login) }
                if (inline != null) {
                    @Suppress("DEPRECATION")
                    dataset.setValue(id, value, menu, inline)
                } else {
                    @Suppress("DEPRECATION")
                    dataset.setValue(id, value, menu)
                }
            }
            response.addDataset(dataset.build())
        }
        callback.onSuccess(response.build())
    }

    override fun onSaveRequest(request: SaveRequest, callback: SaveCallback) = callback.onSuccess()

    private fun isPassword(node: AssistStructure.ViewNode): Boolean {
        val variation = node.inputType and InputType.TYPE_MASK_VARIATION
        val passwordVariation = variation == InputType.TYPE_TEXT_VARIATION_PASSWORD ||
            variation == InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD ||
            variation == InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
        return passwordVariation || node.autofillHints.orEmpty().any { it.contains("password", ignoreCase = true) }
    }

    private fun inlinePresentation(spec: InlinePresentationSpec, title: String, subtitle: String): InlinePresentation? {
        if (!UiVersions.getVersions(spec.style).contains(UiVersions.INLINE_UI_VERSION_1)) return null
        val attribution = PendingIntent.getService(
            this, 0, Intent(this, TestAutofillService::class.java), PendingIntent.FLAG_IMMUTABLE,
        )
        val content = InlineSuggestionUi.newContentBuilder(attribution)
            .setTitle(title)
            .setSubtitle(subtitle)
            .setStartIcon(Icon.createWithResource(this, R.mipmap.ic_launcher))
            .build()
        return InlinePresentation(content.slice, spec, false)
    }
}
