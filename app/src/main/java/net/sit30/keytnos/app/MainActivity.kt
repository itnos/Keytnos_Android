package net.sit30.keytnos.app

import android.content.Intent
import android.os.Bundle
import android.provider.Settings
import android.view.inputmethod.InputMethodManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import net.sit30.keytnos.R
import net.sit30.keytnos.backup.BackupScreen
import net.sit30.keytnos.ime.KeytnosIme
import net.sit30.keytnos.voice.VoiceSettingsScreen
import net.sit30.keytnos.words.LearnedWordsScreen
import net.sit30.keytnos.words.OwnWordsScreen

/**
 * Приложение Keytnos (ContentView на iOS). Главный экран: поиск по настройкам, карточка «Keytnos не включена»
 * (пока клавиатура не включена или не выбрана), поле «Проверка» и разделы (SettingsScreens.kt), как в «Настройках»
 * Android. Экраны - стек состояний без библиотеки навигации; состояние экранов в стеке (текст, поиск, прокрутка)
 * хранит SaveableStateHolder. Клавиатура открывает приложение из меню глобуса; экран можно передать в EXTRA_SCREEN.
 */
class MainActivity : ComponentActivity() {
    /** Экран, который попросили открыть новым Intent, пока приложение уже открыто. */
    private val requested = mutableStateOf<Screen?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val start = screenFrom(intent)
        setContent {
            KeytnosTheme {
                // стек ключами через «/»: переживает поворот экрана и выгрузку процесса
                var path by rememberSaveable { mutableStateOf(pathTo(start)) }
                val stack = remember(path) { path.split('/').mapNotNull { Screen.of(it) }.ifEmpty { listOf(Screen.MAIN) } }
                val states = rememberSaveableStateHolder()
                val open: (Screen) -> Unit = { screen ->
                    if (screen != stack.last()) path = (stack + screen).joinToString("/") { it.key }
                }
                val back: () -> Unit = {
                    if (stack.size > 1) {
                        states.removeState(stack.last().key)
                        path = stack.dropLast(1).joinToString("/") { it.key }
                    }
                }
                val wanted by requested
                LaunchedEffect(wanted) {
                    val screen = wanted ?: return@LaunchedEffect
                    stack.drop(1).forEach { states.removeState(it.key) }
                    path = pathTo(screen)
                    requested.value = null
                }
                BackHandler(enabled = stack.size > 1, onBack = back)
                val screen = stack.last()
                states.SaveableStateProvider(screen.key) {
                    if (screen == Screen.MAIN) MainScreen(open) else SubScreen(screen.title, back) { ScreenContent(screen, open) }
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        screenFrom(intent)?.let { requested.value = it }
    }

    private fun screenFrom(intent: Intent?): Screen? = intent?.getStringExtra(EXTRA_SCREEN)?.let { Screen.of(it) }

    companion object {
        /** Какой экран открыть: ключ Screen («sounds», «voice», «own_words», «backup», «about»...). */
        const val EXTRA_SCREEN = "screen"
    }
}

/** Экраны приложения: ключ для стека и EXTRA_SCREEN, заголовок. */
enum class Screen(val key: String, val title: String) {
    MAIN("main", "Keytnos"),
    SETUP("setup", "Как включить"),
    LANGUAGES("languages", "Языки"),
    SOUNDS("sounds", "Звуки и вибрации"),
    KEYS("keys", "Кнопки"),
    GESTURES("gestures", "Жесты и голос"),
    VOICE("voice", "Голосовой ввод"),
    PERSONALIZATION("personalization", "Персонализация"),
    OWN_WORDS("own_words", "Мои слова"),
    LEARNED_WORDS("learned_words", "Выученные слова"),
    BACKUP("backup", "Перенос и очистка данных"),
    ABOUT("about", "О приложении");

    /** Раздел главного экрана, где лежит экран (у раздела - он сам). */
    val section: Screen
        get() = when (this) {
            VOICE -> GESTURES
            OWN_WORDS, LEARNED_WORDS, BACKUP -> PERSONALIZATION
            SETUP -> ABOUT
            else -> this
        }

    companion object {
        fun of(key: String): Screen? = entries.firstOrNull { it.key == key }
    }
}

/** Стек до экрана: главный, раздел, сам экран. */
private fun pathTo(screen: Screen?): String {
    val chain = when {
        screen == null || screen == Screen.MAIN -> listOf(Screen.MAIN)
        screen.section != screen -> listOf(Screen.MAIN, screen.section, screen)
        else -> listOf(Screen.MAIN, screen)
    }
    return chain.joinToString("/") { it.key }
}

@Composable
private fun ScreenContent(screen: Screen, open: (Screen) -> Unit) {
    when (screen) {
        Screen.MAIN -> Unit
        Screen.SETUP -> SetupScreen()
        Screen.LANGUAGES -> LanguagesScreen()
        Screen.SOUNDS -> SoundsScreen()
        Screen.KEYS -> KeysScreen()
        Screen.GESTURES -> GesturesScreen(open)
        Screen.VOICE -> VoiceSettingsScreen()
        Screen.PERSONALIZATION -> PersonalizationSettingsScreen(open)
        Screen.OWN_WORDS -> OwnWordsScreen()
        Screen.LEARNED_WORDS -> LearnedWordsScreen()
        Screen.BACKUP -> BackupScreen()
        Screen.ABOUT -> AboutScreen(onSetup = { open(Screen.SETUP) })
    }
}

/** Material 3: на Android 12+ цвета из обоев (как у системных приложений), иначе стандартные. */
@Composable
fun KeytnosTheme(content: @Composable () -> Unit) {
    val dark = isSystemInDarkTheme()
    val context = LocalContext.current
    val colors = when {
        android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.S ->
            if (dark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        dark -> darkColorScheme()
        else -> lightColorScheme()
    }
    MaterialTheme(colorScheme = colors, content = content)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SubScreen(title: String, onBack: () -> Unit, content: @Composable () -> Unit) {
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(title) },
                navigationIcon = {
                    IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Назад") }
                },
            )
        },
    ) { padding ->
        Column(Modifier.padding(padding).fillMaxSize()) { content() }
    }
}

/** Раздел главного экрана: значок, пояснение (SettingsSection на iOS). */
private class MainSection(val screen: Screen, val icon: Int, val subtitle: String?)

private val mainSections = listOf(
    MainSection(Screen.LANGUAGES, R.drawable.ic_settings_language, "Русский, English"),
    MainSection(Screen.SOUNDS, R.drawable.ic_settings_sounds, null),
    MainSection(Screen.KEYS, R.drawable.ic_settings_keys, "Ряд цифр, дополнительные символы"),
    MainSection(Screen.GESTURES, R.drawable.ic_settings_gestures, "Свайп, курсор, голосовой ввод"),
    MainSection(Screen.PERSONALIZATION, R.drawable.ic_settings_personal, "Мои слова, обучение, перенос данных"),
    MainSection(Screen.ABOUT, R.drawable.ic_settings_about, "Версия, как включить, лицензии"),
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun MainScreen(open: (Screen) -> Unit) {
    val focus = LocalFocusManager.current
    val go: (Screen) -> Unit = { screen ->
        focus.clearFocus()
        open(screen)
    }
    var query by rememberSaveable { mutableStateOf("") }
    var text by rememberSaveable { mutableStateOf("") }
    Scaffold(topBar = { TopAppBar(title = { Text("Keytnos", style = MaterialTheme.typography.headlineMedium) }) }) { padding ->
        LazyColumn(
            modifier = Modifier.padding(padding).fillMaxSize().imePadding(),
            contentPadding = PaddingValues(bottom = 24.dp),
        ) {
            item { SearchField(query, onChange = { query = it }, onDone = { focus.clearFocus() }) }
            if (query.isBlank()) {
                item { SetupCard() }
                item { TryField(text) { text = it } }
                items(mainSections, key = { it.screen.key }) { section ->
                    SettingsRow(section.icon, section.screen.title, section.subtitle) { go(section.screen) }
                }
            } else {
                val found = SettingsSearch.matching(query)
                if (found.isEmpty()) {
                    item { Footnote("Ничего не найдено") }
                } else {
                    item { SectionHeader("Найдено: ${found.size}") }
                    items(found, key = { it.title }) { item ->
                        ListItem(
                            headlineContent = { Text(item.title) },
                            supportingContent = { Text(item.place) },
                            modifier = Modifier.clickable { go(item.screen) },
                        )
                    }
                }
            }
        }
    }
}

/** Поиск по названиям настроек, «пилюля» как в «Настройках» Android. */
@Composable
private fun SearchField(query: String, onChange: (String) -> Unit, onDone: () -> Unit) {
    TextField(
        value = query,
        onValueChange = onChange,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
        placeholder = { Text("Поиск настроек") },
        leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
        trailingIcon = if (query.isEmpty()) null else {
            { IconButton(onClick = { onChange("") }) { Icon(Icons.Filled.Clear, contentDescription = "Очистить поиск") } }
        },
        singleLine = true,
        shape = RoundedCornerShape(28.dp),
        colors = TextFieldDefaults.colors(
            focusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
            unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
            focusedIndicatorColor = Color.Transparent,
            unfocusedIndicatorColor = Color.Transparent,
        ),
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
        keyboardActions = KeyboardActions(onSearch = { onDone() }),
    )
}

/**
 * Карточка, пока Keytnos не включена в системе или не выбрана для ввода: одна кнопка на следующий шаг.
 * Когда оба шага сделаны, карточки нет (шаги и после этого видны в «О приложении» → «Как включить»).
 */
@Composable
private fun SetupCard() {
    val context = LocalContext.current
    val status = rememberKeyboardState()
    if (status.enabled && status.selected) return
    Card(
        modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 12.dp),
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.secondaryContainer,
            contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
        ),
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(
                if (status.enabled) "Keytnos не выбрана" else "Keytnos не включена",
                style = MaterialTheme.typography.titleMedium,
            )
            Text(
                if (status.enabled) "Клавиатура включена. Выберите её для ввода."
                else "Включите клавиатуру в настройках Android и выберите её для ввода.",
                style = MaterialTheme.typography.bodyMedium,
            )
            Row(Modifier.padding(top = 8.dp)) {
                if (status.enabled) {
                    Button(onClick = { context.getSystemService(InputMethodManager::class.java).showInputMethodPicker() }) {
                        Text("Выбрать клавиатуру")
                    }
                } else {
                    Button(onClick = { openKeyboardSettings(context) }) { Text("Открыть настройки") }
                }
            }
        }
    }
}

/** Системный список клавиатур, где Keytnos включают. */
internal fun openKeyboardSettings(context: android.content.Context) {
    context.startActivity(Intent(Settings.ACTION_INPUT_METHOD_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
}

/** Поле «Проверка»: попробовать клавиатуру, не выходя из приложения. Текст никуда не уходит. */
@Composable
private fun TryField(text: String, onChange: (String) -> Unit) {
    OutlinedTextField(
        value = text,
        onValueChange = onChange,
        modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 8.dp),
        label = { Text("Проверка") },
        placeholder = { Text("Поле для пробы клавиатуры") },
        trailingIcon = if (text.isEmpty()) null else {
            { IconButton(onClick = { onChange("") }) { Icon(Icons.Filled.Clear, contentDescription = "Очистить") } }
        },
        minLines = 2,
        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
    )
}

/** Включена ли клавиатура в системе и выбрана ли она сейчас. */
object KeyboardStatus {
    private fun id(context: android.content.Context): String =
        android.content.ComponentName(context, KeytnosIme::class.java).flattenToShortString()

    fun isEnabled(context: android.content.Context): Boolean {
        val imm = context.getSystemService(InputMethodManager::class.java)
        val ours = android.content.ComponentName(context, KeytnosIme::class.java)
        return imm.enabledInputMethodList.any { it.component == ours }
    }

    fun isSelected(context: android.content.Context): Boolean {
        val current = Settings.Secure.getString(context.contentResolver, Settings.Secure.DEFAULT_INPUT_METHOD) ?: return false
        val ours = android.content.ComponentName(context, KeytnosIme::class.java)
        return android.content.ComponentName.unflattenFromString(current) == ours || current == id(context)
    }
}
