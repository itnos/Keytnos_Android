package net.sit30.keytnos.words

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import java.text.Collator
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/*
 * Личная база в приложении, два экрана (UserWordsView.swift на iOS):
 * - «Мои слова» - что человек добавил сам (названия, термины, фразы, email): подставляются первыми, их можно изменить;
 * - «Персонализация» - что клавиатура собрала сама из набранного, выключатели обучения и нецензурных слов.
 * Клавиатура и приложение - один процесс и одна база (UserWordsStore): списки показывают её сразу.
 */

/** Строка списка. */
private class WordRow(val language: String, val key: String, val surface: String, val details: String)

/** «Мои слова»: добавить, найти, изменить, удалить. */
@Composable
fun OwnWordsScreen() {
    val context = LocalContext.current
    remember { UserWordsStore.init(context) }
    val version by UserWordsStore.version.collectAsState()
    var newWord by rememberSaveable { mutableStateOf("") }
    var query by rememberSaveable { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    var editing by remember { mutableStateOf<WordRow?>(null) }
    var deleting by remember { mutableStateOf<WordRow?>(null) }
    val rows = remember(version) { ownRows() }
    val shown = filtered(rows, query)

    fun add() {
        val text = UserWords.normalizedEntry(newWord)
        if (text.isEmpty()) return
        error = entryError(text, rows, editing = null)
        if (error != null) return
        UserWordsStore.addOwn(text)
        newWord = ""
    }

    LazyColumn(modifier = Modifier.imePadding(), contentPadding = PaddingValues(bottom = 24.dp)) {
        item {
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(
                    value = newWord,
                    onValueChange = {
                        newWord = it
                        error = null
                    },
                    modifier = Modifier.weight(1f),
                    singleLine = true,
                    label = { Text("Слово, фраза или email") },
                    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.None, autoCorrectEnabled = false, imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = { add() }),
                )
                Spacer(Modifier.width(8.dp))
                Button(onClick = { add() }, enabled = newWord.isNotBlank()) { Text("Добавить") }
            }
            error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(horizontal = 16.dp)) }
            Note(
                "Пишите так, как должно стоять в тексте: «ВКонтакте», «iPhone», «добрый вечер», email. В клавиатуре слово добавляется так: " +
                    "нажмите его в кавычках в строке подсказок, затем «+ … в мои слова».",
            )
            SearchField(query) { query = it }
            Header("Мои слова: ${rows.size}")
        }
        if (shown.isEmpty()) item { Empty(query) }
        items(shown, key = { it.language + ":" + it.key }) { row ->
            WordItem(row, onClick = { editing = row }) { deleting = row }
        }
        item {
            Note(
                "Эти слова подставляются первыми: наберите начало - и слово уже в подсказках, раньше словарных. " +
                    "Сами они не забываются; изменить - нажмите на слово, удалить - значок корзины справа.",
            )
        }
    }
    editing?.let { row -> EditWordDialog(row, rows) { editing = null } }
    deleting?.let { row ->
        ConfirmDeleteDialog(row, "Слово уйдёт из «Моих слов», клавиатура перестанет подставлять его первым. Это нельзя отменить.") {
            deleting = null
        }
    }
}

/** Окно «Изменить слово»: поле с прежним написанием, «Сохранить» и «Отмена». */
@Composable
private fun EditWordDialog(row: WordRow, rows: List<WordRow>, onDismiss: () -> Unit) {
    var value by remember(row.key) { mutableStateOf(TextFieldValue(row.surface, TextRange(row.surface.length))) }
    var error by remember(row.key) { mutableStateOf<String?>(null) }
    val focus = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current

    fun save() {
        val text = UserWords.normalizedEntry(value.text)
        if (text.isEmpty()) return
        if (text != row.surface) {
            error = entryError(text, rows, editing = row)
            if (error != null) return
            UserWordsStore.editOwn(row.language, row.key, text)
        }
        onDismiss()
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Изменить слово") },
        text = {
            OutlinedTextField(
                value = value,
                onValueChange = {
                    value = it
                    error = null
                },
                modifier = Modifier.fillMaxWidth().focusRequester(focus),
                singleLine = true,
                isError = error != null,
                supportingText = error?.let { message -> { Text(message) } },
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.None, autoCorrectEnabled = false, imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { save() }),
            )
            LaunchedEffect(row.key) {
                runCatching { focus.requestFocus() }
                keyboard?.show()
            }
        },
        confirmButton = { TextButton(onClick = { save() }, enabled = value.text.isNotBlank()) { Text("Сохранить") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Отмена") } },
    )
}

/**
 * Что не так с записью для «Моих слов» (text - уже через UserWords.normalizedEntry), null - всё в порядке.
 * editing - слово, которое сейчас правится: совпасть с самим собой ему можно.
 */
private fun entryError(text: String, rows: List<WordRow>, editing: WordRow?): String? {
    if (!UserWords.isEntry(text)) return "Нужно от 2 до 64 знаков: буквы (только русские или только латинские), цифры, пробел, @ . _ - + ' &."
    val key = text.lowercase()
    // при добавлении то же слово в другом регистре - не повтор: написание просто заменится («москва» → «Москва»)
    val taken = rows.any { row ->
        val self = editing != null && row.language == editing.language && row.key == editing.key
        !self && row.key == key && (editing != null || row.surface == text)
    }
    return if (taken) "«$text» уже в моих словах." else null
}

/** «Персонализация»: что клавиатура собрала сама, по языкам; выключатель обучения, удалить, очистить. */
@Composable
fun PersonalizationScreen() {
    val context = LocalContext.current
    remember { UserWordsStore.init(context) }
    val version by UserWordsStore.version.collectAsState()
    var language by rememberSaveable { mutableStateOf("ru") }
    var query by rememberSaveable { mutableStateOf("") }
    var confirmClear by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf<WordRow?>(null) }
    val rows = remember(version, language) { learnedRows(language) }
    val shown = filtered(rows, query)
    val learning = remember(version) { UserWordsStore.learning }
    val profanity = remember(version) { UserWordsStore.profanity }

    LazyColumn(contentPadding = PaddingValues(bottom = 24.dp)) {
        item {
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("Учиться на моих словах", style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
                Switch(checked = learning, onCheckedChange = { UserWordsStore.learning = it })
            }
            Note(status(learning))
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("Нецензурные слова", style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
                Switch(checked = profanity, onCheckedChange = { UserWordsStore.profanity = it })
            }
            Note("Мат и грубые слова подсказываются и распознаются свайпом, как обычные. Выключите, если они не нужны.")
            SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
                listOf("ru" to "Русский", "en" to "English").forEachIndexed { i, (code, title) ->
                    SegmentedButton(
                        selected = language == code,
                        onClick = { language = code },
                        shape = SegmentedButtonDefaults.itemShape(index = i, count = 2),
                    ) { Text(title) }
                }
            }
            SearchField(query) { query = it }
            Header("Слова: ${rows.size}")
        }
        if (shown.isEmpty()) item { Empty(query) }
        items(shown, key = { it.language + ":" + it.key }) { row -> WordItem(row) { deleting = row } }
        item {
            Note(
                "Слова из словаря клавиатуры, которые вы набираете, в словарном написании: опечатки сюда не попадают. " +
                    "Частые поднимаются в подсказках и свайпе, сверху - самые частые. Слово, которым долго не пользуются, " +
                    "теряет вес вдвое за месяц и через несколько месяцев забывается.",
            )
            if (rows.isNotEmpty()) {
                OutlinedButton(onClick = { confirmClear = true }, modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
                    Text("Очистить персонализацию", color = MaterialTheme.colorScheme.error)
                }
                Note("Удаляет слова этого языка, собранные клавиатурой. «Мои слова» остаются.")
            }
        }
    }

    if (confirmClear) {
        AlertDialog(
            onDismissRequest = { confirmClear = false },
            title = { Text("Удалить слова этого языка, собранные клавиатурой?") },
            confirmButton = {
                TextButton(onClick = {
                    confirmClear = false
                    UserWordsStore.clearLearned(language)
                }) { Text("Очистить", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { confirmClear = false }) { Text("Отмена") } },
        )
    }
    deleting?.let { row ->
        ConfirmDeleteDialog(row, "Клавиатура забудет, сколько раз вы его набирали. Это нельзя отменить.") { deleting = null }
    }
}

/** Окно «Удалить «…»?» перед удалением слова из списка: «Удалить» красным и «Отмена». */
@Composable
private fun ConfirmDeleteDialog(row: WordRow, text: String, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Удалить «${row.surface}»?") },
        text = { Text(text) },
        confirmButton = {
            TextButton(onClick = {
                UserWordsStore.remove(row.language, row.key)
                onDismiss()
            }) { Text("Удалить", color = MaterialTheme.colorScheme.error) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Отмена") } },
    )
}

// region Части экранов

@Composable
private fun SearchField(query: String, onChange: (String) -> Unit) {
    OutlinedTextField(
        value = query,
        onValueChange = onChange,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
        singleLine = true,
        leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
        placeholder = { Text("Найти") },
    )
}

@Composable
private fun Header(title: String) {
    Text(
        title,
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 4.dp),
    )
}

@Composable
private fun Note(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
    )
}

@Composable
private fun Empty(query: String) {
    Text(
        if (query.isBlank()) "Пока пусто" else "Ничего не найдено",
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
    )
}

/** Строка слова: onClick - нажатие на слово (в «Моих словах» - изменить), корзина справа - удалить. */
@Composable
private fun WordItem(row: WordRow, onClick: (() -> Unit)? = null, onDelete: () -> Unit) {
    val clickable = if (onClick != null) Modifier.clickable(onClickLabel = "Изменить", onClick = onClick) else Modifier
    Row(
        Modifier.fillMaxWidth().then(clickable).padding(start = 16.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(row.surface, style = MaterialTheme.typography.bodyLarge)
            if (row.details.isNotEmpty()) {
                Text(row.details, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        IconButton(onClick = onDelete) { Icon(Icons.Filled.Delete, contentDescription = "Удалить «${row.surface}»") }
    }
    HorizontalDivider(Modifier.padding(horizontal = 16.dp))
}

// endregion

// region Данные

/** «Мои слова» обоих языков по алфавиту. */
private fun ownRows(): List<WordRow> {
    val collator = Collator.getInstance(Locale.forLanguageTag("ru")).apply { strength = Collator.SECONDARY }
    return UserWords.languages.flatMap { language ->
        UserWordsStore.words(language).filter { it.value.isOwn }.map { (key, w) -> WordRow(language, key, w.surface, details(w)) }
    }.sortedWith { a, b -> collator.compare(a.surface, b.surface) }
}

/** Персонализация языка: частые первыми. */
private fun learnedRows(language: String): List<WordRow> {
    val now = UserWords.now()
    return UserWordsStore.words(language).filter { !it.value.isOwn && it.value.count > 0 }
        .entries.sortedWith(compareByDescending<Map.Entry<String, UserWord>> { it.value.frequencyAt(now) }.thenBy { it.key })
        .map { (key, w) -> WordRow(language, key, w.surface, details(w)) }
}

private fun filtered(rows: List<WordRow>, query: String): List<WordRow> {
    val q = query.trim().lowercase()
    return if (q.isEmpty()) rows else rows.filter { q in it.key }
}

private fun details(word: UserWord): String {
    val parts = ArrayList<String>()
    if (word.manual) parts.add("добавлено здесь") else if (word.confirmed) parts.add("добавлено в клавиатуре")
    if (word.count >= 0.5) parts.add("набрано ${times(Math.round(word.count).toInt())}")
    if (word.count > 0) parts.add(relative(word.time))
    return parts.joinToString(" · ")
}

private fun status(learning: Boolean): String {
    val parts = ArrayList<String>()
    val saved = UserWordsStore.lastSaved()
    parts.add(
        if (saved > 0) "Список обновляется сразу, пока вы печатаете; на телефон клавиатура записала его ${relative(saved)}."
        else "Клавиатура ещё ничего не выучила: слова появятся здесь, когда вы начнёте печатать ею.",
    )
    if (!learning) parts.add("Обучение выключено: новые слова не запоминаются, выученные по-прежнему подсказываются.")
    parts.add("Слова хранятся только на этом телефоне и никуда не отправляются.")
    return parts.joinToString(" ")
}

/** «1 раз», «2 раза», «5 раз». */
private fun times(n: Int): String {
    val n10 = n % 10
    val n100 = n % 100
    return if (n10 in 2..4 && n100 !in 12..14) "$n раза" else "$n раз"
}

/** Когда это было, по-русски: «только что», «5 мин назад», «вчера», «3 дек 2026». */
private fun relative(time: Double): String {
    val then = UserWords.toUnixMillis(time)
    val seconds = (System.currentTimeMillis() - then) / 1000
    return when {
        seconds < 60 -> "только что"
        seconds < 3600 -> "${seconds / 60} мин назад"
        seconds < 24 * 3600 -> "${seconds / 3600} ч назад"
        seconds < 48 * 3600 -> "вчера"
        seconds < 7 * 24 * 3600 -> "${seconds / (24 * 3600)} дн назад"
        else -> SimpleDateFormat("d MMM yyyy", Locale.forLanguageTag("ru")).format(Date(then))
    }
}

// endregion
