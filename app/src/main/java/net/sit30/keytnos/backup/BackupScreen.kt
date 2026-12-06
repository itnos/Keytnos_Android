package net.sit30.keytnos.backup

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import java.text.SimpleDateFormat
import java.util.Locale
import net.sit30.keytnos.R

/**
 * «Перенос и очистка данных» (BackupView.swift на iOS): выгрузить в файл то, что накопилось в клавиатуре, загрузить
 * из файла и очистить - всё сразу или по частям (свои слова, выученные слова, история смайликов, настройки). Каждое
 * действие идёт в своём окне по шагам: галочками выбрать, что взять, нажать кнопку внизу, в конце окно говорит,
 * что сделано, как на iOS. Формат файла -
 * UserDataBackup, общий с iOS. Файл выбирает и сохраняет системное окно Android.
 */
@Composable
fun BackupScreen() {
    val context = LocalContext.current
    val model = remember { BackupModel(context) }
    var exporting by remember { mutableStateOf(false) }
    var clearing by remember { mutableStateOf(false) }
    var picked by remember { mutableStateOf<Pair<String, UserDataBackup>?>(null) }
    var readError by remember { mutableStateOf<String?>(null) }

    val chooseFile = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        try {
            val text = context.contentResolver.openInputStream(uri)?.use { it.readBytes().toString(Charsets.UTF_8) }
                ?: throw UserDataBackup.ReadError("Файл не прочитался.")
            val backup = UserDataBackup.decode(text)
            if (BackupPart.entries.none { BackupModel.detail(it, backup) != null }) {
                throw UserDataBackup.ReadError("В этом файле нет данных для загрузки.")
            }
            picked = displayName(context, uri) to backup
        } catch (e: UserDataBackup.ReadError) {
            readError = e.message
        } catch (e: Exception) {
            readError = "Файл не прочитался: ${e.message ?: e.javaClass.simpleName}"
        }
    }

    LazyColumn(contentPadding = PaddingValues(bottom = 24.dp)) {
        item {
            ActionRow(painterResource(R.drawable.ic_file_upload), "Выгрузить в файл", "Сохранить слова, историю смайликов и настройки в файл") {
                exporting = true
            }
            ActionRow(painterResource(R.drawable.ic_file_download), "Загрузить из файла", "Вернуть данные из файла, например на новом телефоне") {
                chooseFile.launch(arrayOf("application/json", "text/plain", "application/octet-stream", "*/*"))
            }
            Note(
                "Чтобы перенести данные на другой телефон или в новую версию приложения, выгрузите их здесь в файл, " +
                    "а потом загрузите этот файл в Keytnos там.",
            )
            HorizontalDivider(Modifier.padding(vertical = 8.dp))
            ActionRow(
                rememberVector(Icons.Filled.Delete), "Очистить данные", "Удалить свои или выученные слова, историю смайликов",
                destructive = true,
            ) { clearing = true }
        }
    }

    if (exporting) ExportDialog(model) { exporting = false }
    if (clearing) ClearDialog(model) { clearing = false }
    picked?.let { (name, backup) -> ImportDialog(model, name, backup) { picked = null } }
    readError?.let { message ->
        AlertDialog(
            onDismissRequest = { readError = null },
            title = { Text("Файл не открылся") },
            text = { Text(message) },
            confirmButton = { TextButton(onClick = { readError = null }) { Text("Понятно") } },
        )
    }
}

// region Окна

/** Выгрузка: галочки → «Сохранить в файл» (системное окно сохранения) → «Файл сохранён». */
@Composable
private fun ExportDialog(model: BackupModel, onClose: () -> Unit) {
    val context = LocalContext.current
    val current = remember { model.current() }
    val available = remember { BackupPart.entries.filter { BackupModel.detail(it, current) != null }.toSet() }
    var selection by remember { mutableStateOf(available) }
    var savedName by remember { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var pending by remember { mutableStateOf<String?>(null) }

    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        val text = pending
        if (uri == null || text == null) return@rememberLauncherForActivityResult
        try {
            context.contentResolver.openOutputStream(uri, "wt")?.use { it.write(text.toByteArray(Charsets.UTF_8)) }
                ?: throw java.io.IOException("файл не открылся на запись")
            savedName = displayName(context, uri)
        } catch (e: Exception) {
            error = "Файл не сохранился: ${e.message ?: e.javaClass.simpleName}"
        }
    }

    StepDialog(
        title = "Выгрузка",
        done = savedName != null,
        onClose = onClose,
        button = {
            if (savedName == null) {
                BottomButton("Сохранить в файл", enabled = selection.isNotEmpty()) {
                    val (text, name) = model.export(selection)
                    pending = text
                    save.launch(name)
                }
            } else {
                BottomButton("Готово") { onClose() }
            }
        },
    ) {
        val name = savedName
        if (name != null) {
            item {
                DoneView(
                    "Файл сохранён",
                    listOf(
                        "«$name»",
                        "Чтобы вернуть данные, на этом или другом телефоне откройте Keytnos → «Перенос и очистка данных» → «Загрузить из файла».",
                    ),
                )
            }
        } else {
            partsChecklist(
                header = "Что выгрузить",
                footer = "Файл можно сохранить в «Загрузки», на Google Диск или в другое место, которое предложит Android.",
                parts = BackupPart.entries,
                detail = { BackupModel.detail(it, current) },
                selection = selection,
                onChange = { selection = it },
            )
            error?.let { item { ErrorText(it) } }
        }
    }
}

/** Загрузка: что в файле → галочки → «Загрузить» → «Данные загружены». */
@Composable
private fun ImportDialog(model: BackupModel, fileName: String, backup: UserDataBackup, onClose: () -> Unit) {
    val available = remember { BackupPart.entries.filter { BackupModel.detail(it, backup) != null }.toSet() }
    var selection by remember { mutableStateOf(available) }
    var done by remember { mutableStateOf<List<String>?>(null) }

    StepDialog(
        title = "Загрузка",
        done = done != null,
        onClose = onClose,
        button = {
            if (done == null) {
                BottomButton("Загрузить", enabled = selection.isNotEmpty()) { done = model.load(selection, backup) }
            } else {
                BottomButton("Готово") { onClose() }
            }
        },
    ) {
        val lines = done
        if (lines != null) {
            item { DoneView("Данные загружены", lines + "Клавиатура уже знает их: можно сразу печатать.") }
        } else {
            item {
                InfoRow("Файл", fileName)
                InfoRow("Выгружен", SimpleDateFormat("d MMMM yyyy, HH:mm", Locale.forLanguageTag("ru")).format(backup.created))
                HorizontalDivider(Modifier.padding(vertical = 4.dp))
            }
            partsChecklist(
                header = "Что загрузить",
                footer = "Слова из файла добавятся к тем, что уже есть. Если загрузить тот же файл ещё раз, ничего не удвоится.",
                parts = BackupPart.entries,
                detail = { BackupModel.detail(it, backup) },
                selection = selection,
                onChange = { selection = it },
            )
        }
    }
}

/** Очистка: галочки (сначала ни одной) → «Удалить» → подтверждение → «Данные удалены». */
@Composable
private fun ClearDialog(model: BackupModel, onClose: () -> Unit) {
    val current = remember { model.current() }
    var selection by remember { mutableStateOf(emptySet<BackupPart>()) }
    var confirming by remember { mutableStateOf(false) }
    var done by remember { mutableStateOf<List<String>?>(null) }

    StepDialog(
        title = "Очистка",
        done = done != null,
        onClose = onClose,
        button = {
            if (done == null) {
                BottomButton("Удалить", enabled = selection.isNotEmpty(), destructive = true) { confirming = true }
            } else {
                BottomButton("Готово") { onClose() }
            }
        },
    ) {
        val lines = done
        if (lines != null) {
            item { DoneView("Данные удалены", lines + "Клавиатура уже забыла их.") }
        } else {
            partsChecklist(
                header = "Что удалить",
                footer = "Удалённое не вернуть. Чтобы данные остались у вас, сначала выгрузите их в файл.",
                parts = BackupPart.clearable,
                detail = { BackupModel.detail(it, current) },
                selection = selection,
                onChange = { selection = it },
            )
        }
    }

    if (confirming) {
        AlertDialog(
            onDismissRequest = { confirming = false },
            title = { Text("Удалить выбранные данные?") },
            text = { Text("Это нельзя отменить.") },
            confirmButton = {
                TextButton(onClick = {
                    confirming = false
                    done = model.clear(selection)
                }) { Text("Удалить", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { confirming = false }) { Text("Отмена") } },
        )
    }
}

// endregion

// region Части окон

/** Окно во весь экран: сверху название и «закрыть», внизу одна кнопка. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun StepDialog(
    title: String,
    done: Boolean,
    onClose: () -> Unit,
    button: @Composable () -> Unit,
    content: LazyListScope.() -> Unit,
) {
    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Scaffold(
            topBar = {
                TopAppBar(
                    title = { Text(title) },
                    navigationIcon = {
                        if (!done) IconButton(onClick = onClose) { Icon(Icons.Filled.Close, contentDescription = "Отмена") }
                    },
                )
            },
            bottomBar = { Column(Modifier.navigationBarsPadding().padding(16.dp)) { button() } },
        ) { padding ->
            LazyColumn(Modifier.padding(padding).fillMaxSize(), content = content)
        }
    }
}

/**
 * Галочки «что взять»: строка «Все данные» и по строке на часть. Части без данных серые («нет»), их не выбрать.
 */
private fun LazyListScope.partsChecklist(
    header: String,
    footer: String,
    parts: List<BackupPart>,
    detail: (BackupPart) -> String?,
    selection: Set<BackupPart>,
    onChange: (Set<BackupPart>) -> Unit,
) {
    val available = parts.filter { detail(it) != null }.toSet()
    item {
        val all = available.isNotEmpty() && selection.containsAll(available)
        CheckRow("Все данные", null, all, enabled = available.isNotEmpty()) { onChange(if (all) emptySet() else available) }
        HorizontalDivider()
        Text(
            header,
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.padding(start = 16.dp, top = 16.dp, bottom = 4.dp),
        )
    }
    parts.forEach { part ->
        item {
            val info = detail(part)
            CheckRow(part.title, info ?: "нет", part in selection, enabled = info != null) {
                onChange(if (part in selection) selection - part else selection + part)
            }
        }
    }
    item { Note(footer) }
}

@Composable
private fun CheckRow(title: String, detail: String?, checked: Boolean, enabled: Boolean, onToggle: () -> Unit) {
    val alpha = if (enabled) 1f else 0.45f
    val detailColor = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = alpha)
    // длинное описание (настройки) - под названием, как на iOS: справа оно сжимало название в столбик из букв;
    // короткое («нет», «12 слов») - справа
    val below = detail != null && detail.length > DETAIL_BESIDE_MAX
    Row(
        Modifier.fillMaxWidth().clickable(enabled = enabled, onClick = onToggle).padding(horizontal = 8.dp, vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Checkbox(checked = checked && enabled, onCheckedChange = { onToggle() }, enabled = enabled)
        Column(Modifier.weight(1f).padding(vertical = if (below) 8.dp else 0.dp)) {
            Text(title, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurface.copy(alpha = alpha))
            if (below && detail != null) {
                Text(detail, style = MaterialTheme.typography.bodyMedium, color = detailColor, modifier = Modifier.padding(top = 2.dp, end = 8.dp))
            }
        }
        if (!below && detail != null) {
            Text(detail, style = MaterialTheme.typography.bodyMedium, color = detailColor, modifier = Modifier.padding(end = 8.dp))
        }
    }
}

/** Описание длиннее этого (знаков) не помещается справа от названия и идёт под ним. */
private const val DETAIL_BESIDE_MAX = 24

@Composable
private fun DoneView(title: String, lines: List<String>) {
    Column(Modifier.fillMaxWidth().padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Icon(Icons.Filled.CheckCircle, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(56.dp))
        Text(title, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
        lines.forEach { Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant) }
    }
}

@Composable
private fun BottomButton(title: String, enabled: Boolean = true, destructive: Boolean = false, onClick: () -> Unit) {
    Button(
        onClick = onClick,
        enabled = enabled,
        modifier = Modifier.fillMaxWidth().height(52.dp),
        colors = if (destructive) ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error) else ButtonDefaults.buttonColors(),
    ) { Text(title) }
}

@Composable
private fun ActionRow(icon: Painter, title: String, subtitle: String, destructive: Boolean = false, onClick: () -> Unit) {
    val color = if (destructive) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface
    Row(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 16.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, contentDescription = null, tint = if (destructive) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary)
        Spacer(Modifier.width(16.dp))
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, style = MaterialTheme.typography.bodyLarge, color = color)
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun InfoRow(label: String, value: String) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp)) {
        Text(label, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.width(96.dp))
        Text(value, style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable
private fun Note(text: String) {
    Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp))
}

@Composable
private fun ErrorText(text: String) {
    Text(text, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(16.dp))
}

@Composable
private fun rememberVector(vector: androidx.compose.ui.graphics.vector.ImageVector): Painter =
    androidx.compose.ui.graphics.vector.rememberVectorPainter(vector)

// endregion

/** Имя файла, которое показывает системное окно (последняя часть адреса, если имени нет). */
private fun displayName(context: Context, uri: Uri): String {
    context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
        if (cursor.moveToFirst()) cursor.getString(0)?.let { return it }
    }
    return uri.lastPathSegment ?: "файл"
}
