package net.sit30.keytnos.ime

import android.content.Context
import android.graphics.drawable.Icon
import android.os.Build
import android.os.Bundle
import android.util.Log
import android.util.Size
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.InlineSuggestionsRequest
import android.view.inputmethod.InlineSuggestionsResponse
import android.widget.inline.InlinePresentationSpec
import androidx.annotation.RequiresApi
import androidx.autofill.inline.UiVersions
import androidx.autofill.inline.common.ImageViewStyle
import androidx.autofill.inline.common.TextViewStyle
import androidx.autofill.inline.common.ViewStyle
import androidx.autofill.inline.v1.InlineSuggestionUi
import net.sit30.keytnos.R
import net.sit30.keytnos.keyboard.KeyboardTheme

/**
 * Предложения менеджера паролей в строке подсказок (автозаполнение Android 11+, как у Gboard). Система спрашивает
 * у клавиатуры, как показывать предложения (request), служба автозаполнения (Bitwarden, Google и другие) присылает
 * готовые View (response), клавиатура только кладёт их в строку подсказок. Что в них, клавиатура не видит: нажатие
 * заполняет поле само, без клавиатуры.
 */
@RequiresApi(Build.VERSION_CODES.R)
class InlineAutofill(private val context: Context, private val root: () -> KeyboardRootView?) {
    /** Растёт с каждым ответом и при закрытии клавиатуры: View от устаревшего ответа не показываются. */
    private var generation = 0

    /** Вид предложений: скруглённая плашка цвета клавиши, значок службы и надписи в цветах клавиатуры. */
    fun request(uiExtras: Bundle, theme: KeyboardTheme): InlineSuggestionsRequest? {
        if (!UiVersions.getVersions(uiExtras).contains(UiVersions.INLINE_UI_VERSION_1)) return null
        val density = context.resources.displayMetrics.density
        fun px(dp: Int) = (dp * density).toInt()
        val chip = Icon.createWithResource(context, R.drawable.inline_chip).setTint(theme.letterKey)
        val style = InlineSuggestionUi.newStyleBuilder()
            .setSingleIconChipStyle(ViewStyle.Builder().setBackground(chip).setPadding(px(8), 0, px(8), 0).build())
            .setChipStyle(ViewStyle.Builder().setBackground(chip).setPadding(px(12), 0, px(12), 0).build())
            .setStartIconStyle(ImageViewStyle.Builder().setLayoutMargin(0, 0, px(6), 0).build())
            .setTitleStyle(
                TextViewStyle.Builder().setLayoutMargin(0, 0, px(4), 0).setTextColor(theme.keyLabel).setTextSize(15f).build(),
            )
            .setSubtitleStyle(
                TextViewStyle.Builder().setLayoutMargin(0, 0, px(4), 0).setTextColor(theme.keyHint).setTextSize(13f).build(),
            )
            .setEndIconStyle(ImageViewStyle.Builder().setLayoutMargin(0, 0, 0, 0).build())
            .build()
        val styles = UiVersions.newStylesBuilder().addStyle(style).build()
        val height = root()?.inlineHeight ?: px(38)
        val maxWidth = context.resources.displayMetrics.widthPixels - px(96)
        val spec = InlinePresentationSpec.Builder(Size(height, height), Size(maxWidth, height)).setStyle(styles).build()
        return InlineSuggestionsRequest.Builder(listOf(spec))
            .setMaxSuggestionCount(InlineSuggestionsRequest.SUGGESTION_COUNT_UNLIMITED)
            .build()
    }

    /** Ответ службы: каждое предложение - в свою View, все вместе - в строку подсказок, в порядке службы. */
    fun response(response: InlineSuggestionsResponse): Boolean {
        val suggestions = response.inlineSuggestions
        val current = ++generation
        Log.i(TAG, "предложений автозаполнения: ${suggestions.size}")
        if (suggestions.isEmpty()) {
            root()?.showInline(emptyList())
            return true
        }
        val views = arrayOfNulls<View>(suggestions.size)
        var waiting = suggestions.size
        val size = Size(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        suggestions.forEachIndexed { i, suggestion ->
            suggestion.inflate(context, size, context.mainExecutor) { view ->
                Log.d(TAG, "предложение $i: ${if (view == null) "не создано" else "готово"}, ответ $current, сейчас $generation")
                if (current != generation) return@inflate
                views[i] = view
                waiting -= 1
                if (waiting == 0) root()?.showInline(views.filterNotNull())
            }
        }
        return true
    }

    /** Клавиатура закрылась или поле сменилось: прежние предложения больше не нужны. */
    fun clear() {
        Log.d(TAG, "убрать предложения")
        generation += 1
        root()?.showInline(emptyList())
    }

    private companion object {
        const val TAG = "KeytnosAutofill"
    }
}
