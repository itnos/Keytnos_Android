package net.sit30.keytnos.app

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import net.sit30.keytnos.BuildConfig

/** Открытый компонент с лицензией. */
private class Component(val name: String, val role: String, val license: String, val url: String)

private val components = listOf(
    Component(
        "FUTO Swipe", "движок распознавания свайпа (C++)",
        "GPL-3.0-or-later", "https://gitlab.futo.org/keyboard/swipe-library",
    ),
    Component(
        "Модель FUTO Swipe honorable_sturgeon", "нейросеть, переводящая жест в буквы",
        "FUTO Model Weights License 1.0", "https://huggingface.co/futo-org/futo-swipe",
    ),
    Component("ExecuTorch", "запуск модели на телефоне", "BSD-3-Clause", "https://github.com/pytorch/executorch"),
    Component(
        "Словари AOSP LatinIME", "русские и английские слова с частотами, буквы по долгому нажатию",
        "Apache License 2.0", "https://android.googlesource.com/platform/packages/inputmethods/LatinIME/",
    ),
    Component(
        "tinyasr", "распознавание речи для голосового ввода (Rust), модель en-ru-uk",
        "GPL-3.0-or-later", "https://github.com/dkaraush/tinyasr",
    ),
    Component("Silero VAD", "поиск речи в звуке, внутри tinyasr", "MIT", "https://github.com/snakers4/silero-vad"),
    Component(
        "Unicode Emoji и CLDR", "список смайликов, их порядок и названия для поиска",
        "Unicode License v3, © 1991-2026 Unicode, Inc.", "https://www.unicode.org/license.txt",
    ),
    Component(
        "Material Icons и Material Symbols", "значки клавиш и разделов настроек",
        "Apache License 2.0", "https://github.com/google/material-design-icons",
    ),
)

/**
 * «О приложении»: версия, «Как включить» и открытые компоненты с лицензиями.
 * Строка «работает на технологии FUTO Swipe» обязательна по лицензии весов модели
 * (FUTO Model Weights License 1.0, ThirdParty/FutoSwipeModel/LICENSE.md): её нельзя убирать.
 */
@Composable
fun AboutScreen(onSetup: () -> Unit) {
    val context = LocalContext.current
    LazyColumn(contentPadding = PaddingValues(bottom = 24.dp)) {
        item {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Версия ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})", style = MaterialTheme.typography.bodyLarge)
                Text("Свайп работает на технологии FUTO Swipe.", style = MaterialTheme.typography.titleMedium)
            }
            HorizontalDivider()
            ListItem(
                headlineContent = { Text("Как включить") },
                supportingContent = { Text("Включить Keytnos в настройках Android и выбрать для ввода") },
                modifier = Modifier.clickable(onClick = onSetup),
            )
            HorizontalDivider()
            Text(
                "Открытые компоненты",
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.padding(start = 16.dp, top = 16.dp, bottom = 4.dp),
            )
        }
        items(components) { component ->
            Column(
                Modifier
                    .fillMaxWidth()
                    .clickable {
                        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(component.url)))
                    }
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(component.name, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.SemiBold)
                Text(component.role, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(component.license, style = MaterialTheme.typography.bodySmall)
                Text(
                    component.url,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.primary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}
