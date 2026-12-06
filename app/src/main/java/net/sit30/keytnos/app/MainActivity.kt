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
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import net.sit30.keytnos.backup.BackupScreen
import net.sit30.keytnos.ime.KeyboardSettings
import net.sit30.keytnos.ime.KeytnosIme
import net.sit30.keytnos.voice.VoiceSettingsScreen
import net.sit30.keytnos.words.OwnWordsScreen
import net.sit30.keytnos.words.PersonalizationScreen

/**
 * Приложение Keytnos (ContentView на iOS): как включить клавиатуру, поле «Проверка», «Голос», «Мои слова»,
 * «Персонализация», «О программе». Экраны переключаются состоянием, без библиотеки навигации.
 * Клавиатура открывает приложение из меню глобуса; экран можно передать в EXTRA_SCREEN.
 */
class MainActivity : ComponentActivity() {
    private val startScreen = mutableStateOf(Screen.MAIN)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        startScreen.value = screenFrom(intent) ?: Screen.MAIN
        setContent {
            KeytnosTheme {
                var screen by rememberSaveable { mutableStateOf(startScreen.value) }
                val requested by startScreen
                if (requested != screen && requested != Screen.MAIN) screen = requested
                BackHandler(enabled = screen != Screen.MAIN) {
                    screen = Screen.MAIN
                    startScreen.value = Screen.MAIN
                }
                val back = {
                    screen = Screen.MAIN
                    startScreen.value = Screen.MAIN
                }
                when (screen) {
                    Screen.MAIN -> MainScreen(onOpen = { screen = it })
                    Screen.VOICE -> SubScreen("Голос", back) { VoiceSettingsScreen() }
                    Screen.OWN_WORDS -> SubScreen("Мои слова", back) { OwnWordsScreen() }
                    Screen.PERSONALIZATION -> SubScreen("Персонализация", back) { PersonalizationScreen() }
                    Screen.BACKUP -> SubScreen("Перенос и очистка данных", back) { BackupScreen() }
                    Screen.ABOUT -> SubScreen("О программе", back) { AboutScreen() }
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        screenFrom(intent)?.let { startScreen.value = it }
    }

    private fun screenFrom(intent: Intent?): Screen? =
        intent?.getStringExtra(EXTRA_SCREEN)?.let { name -> Screen.entries.firstOrNull { it.key == name } }

    companion object {
        /** Какой экран открыть: «voice», «own_words», «personalization», «backup», «about». */
        const val EXTRA_SCREEN = "screen"
    }
}

enum class Screen(val key: String) {
    MAIN("main"), VOICE("voice"), OWN_WORDS("own_words"), PERSONALIZATION("personalization"), BACKUP("backup"), ABOUT("about")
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

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun MainScreen(onOpen: (Screen) -> Unit) {
    val context = LocalContext.current
    var enabled by remember { mutableStateOf(false) }
    var selected by remember { mutableStateOf(false) }
    LifecycleResumeEffect(Unit) {
        enabled = KeyboardStatus.isEnabled(context)
        selected = KeyboardStatus.isSelected(context)
        onPauseOrDispose { }
    }
    var text by rememberSaveable { mutableStateOf("") }
    Scaffold(topBar = { TopAppBar(title = { Text("Keytnos") }) }) { padding ->
        LazyColumn(
            modifier = Modifier.padding(padding).fillMaxSize().imePadding(),
            contentPadding = PaddingValues(bottom = 24.dp),
        ) {
            item { SectionTitle("Как включить") }
            item {
                Step(
                    number = 1,
                    text = "Включите Keytnos в списке клавиатур: Настройки → Система → Клавиатура → Экранная клавиатура.",
                    done = enabled,
                    action = "Открыть настройки",
                ) { context.startActivity(Intent(Settings.ACTION_INPUT_METHOD_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
            }
            item {
                Step(
                    number = 2,
                    text = "Выберите Keytnos клавиатурой для ввода.",
                    done = selected,
                    action = "Выбрать клавиатуру",
                ) { context.getSystemService(InputMethodManager::class.java).showInputMethodPicker() }
            }
            item {
                Hint(
                    "3. Ведите пальцем по буквам, не отрывая его, и отпустите: слово появится в тексте. Если клавиатура ошиблась, " +
                        "нажмите другой вариант в строке над клавишами.",
                )
            }
            item {
                Hint(
                    "4. Язык (русский или английский) меняется глобусом слева от запятой или если провести пальцем по пробелу " +
                        "влево или вправо. Если глобус удерживать, над ним откроется меню: настройки (это приложение), " +
                        "свернуть клавиатуру и закрыть - переключиться на другую клавиатуру.",
                )
            }
            item {
                Hint(
                    "5. Подержите пробел - клавиши погаснут, и пальцем по клавиатуре можно водить курсор по тексту. " +
                        "Слова остаются на телефоне: в интернет клавиатура выходит только один раз, чтобы скачать движок " +
                        "голосового ввода.",
                )
            }

            item { SectionTitle("Проверка") }
            item {
                OutlinedTextField(
                    value = text,
                    onValueChange = { text = it },
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp).heightIn(min = 140.dp),
                    placeholder = { Text("Поле для пробы клавиатуры") },
                    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
                )
            }
            item {
                Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        "Текст никуда не отправляется и не сохраняется.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.weight(1f),
                    )
                    if (text.isNotEmpty()) TextButton(onClick = { text = "" }) { Text("Очистить") }
                }
            }

            item { SectionTitle("Настройки") }
            item {
                var numberRow by remember { mutableStateOf(KeyboardSettings.numberRow(context)) }
                SwitchRow("Ряд цифр над буквами", "Цифры 1-0 всегда видны над буквами, без перехода на «123».", numberRow) {
                    numberRow = it
                    KeyboardSettings.setNumberRow(context, it)
                }
            }
            item { NavRow("Голос", "Речь распознаётся прямо на телефоне движком tinyasr.") { onOpen(Screen.VOICE) } }
            item { NavRow("Мои слова", "То, что вы добавили сами: названия, фразы, email; они подставляются первыми.") { onOpen(Screen.OWN_WORDS) } }
            item { NavRow("Персонализация", "Слова, которые клавиатура собрала из вашего набора.") { onOpen(Screen.PERSONALIZATION) } }
            item {
                NavRow(
                    "Перенос и очистка данных",
                    "Выгрузить слова, историю смайликов и настройки в файл и загрузить их обратно, например на другом телефоне, или очистить.",
                ) { onOpen(Screen.BACKUP) }
            }
            item { NavRow("О программе", null) { onOpen(Screen.ABOUT) } }
        }
    }
}

@Composable
private fun SectionTitle(title: String) {
    Text(
        title,
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 24.dp, bottom = 8.dp),
    )
}

@Composable
private fun Hint(text: String) {
    Text(text, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp))
}

@Composable
private fun Step(number: Int, text: String, done: Boolean, action: String, onAction: () -> Unit) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp)) {
        Row(verticalAlignment = Alignment.Top) {
            Text("$number. $text", style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
            if (done) {
                Spacer(Modifier.width(8.dp))
                Icon(Icons.Filled.CheckCircle, contentDescription = "Сделано", tint = MaterialTheme.colorScheme.primary)
            }
        }
        if (!done) {
            if (number == 1) {
                Button(onClick = onAction, modifier = Modifier.padding(top = 6.dp)) { Text(action) }
            } else {
                OutlinedButton(onClick = onAction, modifier = Modifier.padding(top = 6.dp)) { Text(action) }
            }
        }
    }
}

@Composable
private fun NavRow(title: String, subtitle: String?, onClick: () -> Unit) {
    Column(
        Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Text(title, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium)
        if (subtitle != null) {
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
    HorizontalDivider(Modifier.padding(horizontal = 16.dp))
}

@Composable
private fun SwitchRow(title: String, subtitle: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable { onChange(!checked) }.padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium)
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Spacer(Modifier.width(12.dp))
        Switch(checked = checked, onCheckedChange = onChange)
    }
    HorizontalDivider(Modifier.padding(horizontal = 16.dp))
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
