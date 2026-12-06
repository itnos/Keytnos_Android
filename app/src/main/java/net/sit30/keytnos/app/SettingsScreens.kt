package net.sit30.keytnos.app

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.view.inputmethod.InputMethodManager
import androidx.annotation.DrawableRes
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import kotlinx.coroutines.delay
import net.sit30.keytnos.R
import net.sit30.keytnos.ime.KeyboardSettings
import net.sit30.keytnos.voice.VoiceModel
import net.sit30.keytnos.words.UserWordsStore

/*
 * Разделы главного экрана (SettingsSections.swift на iOS): «Языки», «Кнопки», «Жесты и голос», «Персонализация»,
 * «Как включить», поиск по настройкам и общие строки разделов. «Звуки и вибрации» - SoundsScreen.kt,
 * «О приложении» - AboutScreen.kt. Настройки хранятся там же, где раньше (KeyboardSettings, UserWordsStore),
 * и все попадают в файл «Перенос и очистка данных».
 */

// region Разделы

/** «Языки»: какие раскладки есть и как между ними переключаться. */
@Composable
fun LanguagesScreen() {
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        SectionHeader("Раскладки")
        ListItem(headlineContent = { Text("Русский") }, supportingContent = { Text("ЙЦУКЕН") })
        ListItem(headlineContent = { Text("English") }, supportingContent = { Text("QWERTY") })
        Footnote(
            "Язык меняется глобусом слева от запятой или если провести пальцем по пробелу влево или вправо. " +
                "Подсказки, свайп и голосовой ввод работают на языке клавиатуры.",
        )
    }
}

/** «Кнопки»: ряд цифр над буквами и дополнительные символы. KeyboardSettings: клавиатура меняется сразу. */
@Composable
fun KeysScreen() {
    val context = LocalContext.current
    // читаются при каждом входе: их могли поменять загрузкой файла в «Перенос и очистка данных»
    var numberRow by remember { mutableStateOf(KeyboardSettings.numberRow(context)) }
    var extraSymbols by remember { mutableStateOf(KeyboardSettings.extraSymbols(context)) }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        SwitchRow("Ряд цифр над буквами", "Цифры 1-0 всегда видны над буквами, без перехода на «123».", numberRow) {
            numberRow = it
            KeyboardSettings.setNumberRow(context, it)
        }
        SwitchRow(
            "Дополнительные символы",
            "Цифры и знаки мелко над буквами, долгое нажатие на букву ставит её знак.",
            extraSymbols,
        ) {
            extraSymbols = it
            KeyboardSettings.setExtraSymbols(context, it)
        }
    }
}

/** «Жесты и голос»: как набирать жестами; голосовой ввод - отдельный экран (VoiceSettingsScreen). */
@Composable
fun GesturesScreen(open: (Screen) -> Unit) {
    val context = LocalContext.current
    var installed by remember { mutableStateOf(VoiceModel.isInstalled(context)) }
    var mic by remember { mutableStateOf(micAllowed(context)) }
    LifecycleResumeEffect(Unit) {
        installed = VoiceModel.isInstalled(context)
        mic = micAllowed(context)
        onPauseOrDispose { }
    }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        SectionHeader("Жесты")
        HintRow(
            R.drawable.ic_settings_swipe, "Свайп",
            "Ведите пальцем по буквам и отпустите: слово появится в тексте. Другой вариант - в строке над клавишами.",
        )
        HintRow(
            R.drawable.ic_settings_cursor, "Курсор",
            "Подержите пробел: клавиши погаснут, и пальцем по клавиатуре можно водить курсор по тексту.",
        )
        HintRow(
            R.drawable.ic_settings_switch_language, "Смена языка",
            "Проведите по пробелу влево или вправо или нажмите глобус.",
        )
        HintRow(
            R.drawable.ic_settings_language, "Меню глобуса",
            "Подержите глобус: настройки, свернуть клавиатуру, переключиться на другую клавиатуру.",
        )
        SectionHeader("Голос")
        SettingsRow(R.drawable.ic_settings_voice, "Голосовой ввод", voiceStatus(installed, mic)) { open(Screen.VOICE) }
        Footnote("Подержите микрофон справа на пробеле и говорите. Речь распознаётся прямо на телефоне движком tinyasr.")
    }
}

private fun micAllowed(context: Context): Boolean =
    context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

private fun voiceStatus(installed: Boolean, mic: Boolean): String =
    (if (installed) "Движок скачан" else "Движок не скачан") + ", " + (if (mic) "микрофон разрешён" else "микрофон не разрешён")

/** «Персонализация»: свои и выученные слова, выключатели обучения и нецензурных слов, перенос и очистка данных. */
@Composable
fun PersonalizationSettingsScreen(open: (Screen) -> Unit) {
    val context = LocalContext.current
    remember { UserWordsStore.init(context) }
    val version by UserWordsStore.version.collectAsState()
    val learning = remember(version) { UserWordsStore.learning }
    val profanity = remember(version) { UserWordsStore.profanity }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        SectionHeader("Словарь")
        SettingsRow(R.drawable.ic_settings_own_words, "Мои слова", "Свои слова, названия, email: подставляются первыми") {
            open(Screen.OWN_WORDS)
        }
        SettingsRow(R.drawable.ic_settings_learned, "Выученные слова", "Собраны из вашего набора, частые выше") {
            open(Screen.LEARNED_WORDS)
        }
        SectionHeader("Обучение")
        SwitchRow(
            "Учиться на моих словах",
            if (learning) {
                "Клавиатура запоминает слова, которые вы набираете, и поднимает частые в подсказках и свайпе. " +
                    "Слова хранятся только на этом телефоне."
            } else {
                "Обучение выключено: новые слова не запоминаются, выученные по-прежнему подсказываются."
            },
            learning,
        ) { UserWordsStore.learning = it }
        SwitchRow(
            "Нецензурные слова",
            "Мат и грубые слова подсказываются и распознаются свайпом, как обычные. Выключите, если они не нужны.",
            profanity,
        ) { UserWordsStore.profanity = it }
        SectionHeader("Данные")
        SettingsRow(
            R.drawable.ic_settings_backup, "Перенос и очистка данных",
            "Слова, история смайликов и все настройки из всех разделов в одном файле",
        ) { open(Screen.BACKUP) }
    }
}

/** «Как включить»: два шага; включена ли Keytnos и выбрана ли, приложение видит само и отмечает галочкой. */
@Composable
fun SetupScreen() {
    val context = LocalContext.current
    val status = rememberKeyboardState()
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        SetupStep(
            number = 1,
            done = status.enabled,
            title = "Включите Keytnos",
            text = "Настройки → Система → Клавиатура → Экранная клавиатура: включите Keytnos.",
            action = "Открыть настройки",
        ) { openKeyboardSettings(context) }
        SetupStep(
            number = 2,
            done = status.selected,
            title = "Выберите Keytnos",
            text = "Выберите Keytnos клавиатурой для ввода.",
            action = if (status.enabled) "Выбрать клавиатуру" else null,
        ) { context.getSystemService(InputMethodManager::class.java).showInputMethodPicker() }
        Footnote(
            "Сделанные шаги отмечаются галочкой. Слова остаются на телефоне: в интернет клавиатура выходит только " +
                "один раз, чтобы скачать движок голосового ввода.",
        )
    }
}

/** Шаг «Как включить»: номер в круге или галочка, когда сделан; кнопка на шаг, пока он не сделан. */
@Composable
private fun SetupStep(number: Int, done: Boolean, title: String, text: String, action: String?, onAction: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Box(
            Modifier.size(40.dp).background(
                if (done) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.secondaryContainer,
                CircleShape,
            ),
            contentAlignment = Alignment.Center,
        ) {
            if (done) {
                Icon(Icons.Filled.Check, contentDescription = "Сделано", tint = MaterialTheme.colorScheme.onPrimary)
            } else {
                Text("$number", style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSecondaryContainer)
            }
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (!done && action != null) {
                Button(onClick = onAction, modifier = Modifier.padding(top = 8.dp)) { Text(action) }
            }
        }
    }
}

/** Включена ли Keytnos в системе и выбрана ли для ввода (KeyboardStatus), для Compose. */
internal class KeyboardState(enabled: Boolean, selected: Boolean) {
    var enabled by mutableStateOf(enabled)
    var selected by mutableStateOf(selected)
}

/** Состояние перепроверяется при возврате в приложение и после окна выбора клавиатуры. */
@Composable
internal fun rememberKeyboardState(): KeyboardState {
    val context = LocalContext.current
    val state = remember { KeyboardState(KeyboardStatus.isEnabled(context), KeyboardStatus.isSelected(context)) }
    val refresh: () -> Unit = {
        state.enabled = KeyboardStatus.isEnabled(context)
        state.selected = KeyboardStatus.isSelected(context)
    }
    LifecycleResumeEffect(Unit) {
        refresh()
        onPauseOrDispose { }
    }
    // окно выбора клавиатуры - поверх приложения: когда оно закрывается, окно приложения снова в фокусе
    val focused = LocalWindowInfo.current.isWindowFocused
    LaunchedEffect(focused) {
        if (focused) {
            refresh()
            delay(500) // выбранную клавиатуру система записывает не мгновенно
            refresh()
        }
    }
    return state
}

// endregion

// region Строки

/** Заголовок группы цветом темы, как в «Настройках» Android. */
@Composable
internal fun SectionHeader(title: String) {
    Text(
        title,
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 20.dp, bottom = 4.dp),
    )
}

/** Пояснение серым под группой. */
@Composable
internal fun Footnote(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
    )
}

/** Строка-переход: значок в круге, название, пояснение (как разделы «Настроек» Android). */
@Composable
internal fun SettingsRow(@DrawableRes icon: Int, title: String, subtitle: String?, onClick: () -> Unit) {
    ListItem(
        headlineContent = { Text(title) },
        supportingContent = subtitle?.let { { Text(it) } },
        leadingContent = {
            Box(
                Modifier.size(40.dp).background(MaterialTheme.colorScheme.secondaryContainer, CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    painterResource(icon),
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSecondaryContainer,
                    modifier = Modifier.size(22.dp),
                )
            }
        },
        modifier = Modifier.clickable(onClick = onClick),
    )
}

/** Строка-пояснение без перехода: значок цветом темы на месте круга, название, текст. */
@Composable
private fun HintRow(@DrawableRes icon: Int, title: String, text: String) {
    ListItem(
        headlineContent = { Text(title) },
        supportingContent = { Text(text) },
        leadingContent = {
            Box(Modifier.size(40.dp), contentAlignment = Alignment.Center) {
                Icon(painterResource(icon), contentDescription = null, tint = MaterialTheme.colorScheme.primary)
            }
        },
    )
}

/** Выключатель на всю строку: название, пояснение, переключатель справа. */
@Composable
internal fun SwitchRow(title: String, subtitle: String?, checked: Boolean, onChange: (Boolean) -> Unit) {
    ListItem(
        headlineContent = { Text(title) },
        supportingContent = subtitle?.let { { Text(it) } },
        trailingContent = { Switch(checked = checked, onCheckedChange = null) },
        modifier = Modifier.toggleable(value = checked, role = Role.Switch, onValueChange = onChange),
    )
}

// endregion

// region Поиск

/** Что находит поиск главного экрана: название настройки или раздела и ещё слова, по которым её ищут. */
internal class SearchItem(val title: String, val screen: Screen, private val words: String) {
    /** Где лежит: раздел или «Раздел», если это сам раздел. */
    val place: String get() = if (screen.section.title == title) "Раздел" else screen.section.title

    fun inTitle(query: String): Boolean = fold(title).contains(query)

    fun inWords(query: String): Boolean = fold(words).contains(query)
}

/** Поиск по настройкам (SettingsSearchItem на iOS): те же названия, что на экранах. */
internal object SettingsSearch {
    private val all = listOf(
        SearchItem("Языки", Screen.LANGUAGES, "русский english английский раскладка йцукен qwerty"),
        SearchItem("Звуки и вибрации", Screen.SOUNDS, "звук вибрация отклик"),
        SearchItem("Звуки", Screen.SOUNDS, "звук нажатий щелчок"),
        SearchItem("Виброотклик клавиш", Screen.SOUNDS, "вибрация отдача"),
        SearchItem("Сила виброотклика", Screen.SOUNDS, "вибрация"),
        SearchItem("Кнопки", Screen.KEYS, "клавиши"),
        SearchItem("Ряд цифр над буквами", Screen.KEYS, "цифры 123"),
        SearchItem("Дополнительные символы", Screen.KEYS, "знаки долгое нажатие"),
        SearchItem("Жесты и голос", Screen.GESTURES, "жест"),
        SearchItem("Свайп", Screen.GESTURES, "непрерывный ввод провести по буквам"),
        SearchItem("Курсор", Screen.GESTURES, "пробел"),
        SearchItem("Смена языка", Screen.GESTURES, "глобус пробел переключить"),
        SearchItem("Меню глобуса", Screen.GESTURES, "свернуть другая клавиатура"),
        SearchItem("Голосовой ввод", Screen.VOICE, "голос микрофон речь диктовка движок tinyasr"),
        SearchItem("Персонализация", Screen.PERSONALIZATION, "словарь"),
        SearchItem("Мои слова", Screen.OWN_WORDS, "словарь добавить слово названия email"),
        SearchItem("Выученные слова", Screen.LEARNED_WORDS, "словарь собранные"),
        SearchItem("Учиться на моих словах", Screen.PERSONALIZATION, "обучение запоминать"),
        SearchItem("Нецензурные слова", Screen.PERSONALIZATION, "мат грубые"),
        SearchItem(
            "Перенос и очистка данных", Screen.BACKUP,
            "выгрузить загрузить файл очистить копия сохранить настройки",
        ),
        SearchItem("Как включить", Screen.SETUP, "включить выбрать добавить клавиатуру"),
        SearchItem("О приложении", Screen.ABOUT, "версия лицензии futo"),
    )

    /** Сначала совпадения в названии, потом по словам; «ё» и «е» не различаются. */
    fun matching(query: String): List<SearchItem> {
        val q = fold(query.trim())
        if (q.isEmpty()) return emptyList()
        val byTitle = all.filter { it.inTitle(q) }
        val byWords = all.filter { !it.inTitle(q) && it.inWords(q) }
        return byTitle + byWords
    }
}

private fun fold(text: String): String = text.lowercase().replace('ё', 'е')

// endregion
