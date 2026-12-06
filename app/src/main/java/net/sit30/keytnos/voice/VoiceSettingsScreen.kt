package net.sit30.keytnos.voice

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect

/**
 * Экран «Голосовой ввод» в приложении, раздел «Жесты и голос» (VoiceSettingsView на iOS): как пользоваться,
 * разрешение на микрофон (его спрашивает приложение, клавиатура пользуется им), движок распознавания tinyasr
 * (скачан ли, скачать заранее, удалить).
 */
@Composable
fun VoiceSettingsScreen() {
    val context = LocalContext.current
    var micGranted by remember { mutableStateOf(micGranted(context)) }
    // отказали насовсем («больше не спрашивать»): спросить можно только в настройках Android
    var micBlocked by rememberSaveable { mutableStateOf(false) }
    var installed by remember { mutableStateOf(VoiceModel.isInstalled(context)) }
    var usedBytes by remember { mutableLongStateOf(VoiceModel.usedBytes(context)) }
    var downloading by remember { mutableStateOf(VoiceModelDownloader.isRunning) }
    var fraction by remember { mutableFloatStateOf(0f) }
    var progressText by remember { mutableStateOf("") }
    var failure by remember { mutableStateOf<String?>(null) }
    val downloadMegabytes = VoiceModel.megabytes(VoiceModel.downloadSize)

    fun refresh() {
        micGranted = micGranted(context)
        if (micGranted) micBlocked = false
        installed = VoiceModel.isInstalled(context)
        usedBytes = VoiceModel.usedBytes(context)
        downloading = VoiceModelDownloader.isRunning
    }

    // вернулись из настроек Android: разрешение могло поменяться
    LifecycleResumeEffect(Unit) {
        refresh()
        onPauseOrDispose { }
    }

    DisposableEffect(Unit) {
        val listener = object : VoiceModelDownloader.Listener {
            override fun downloadProgressed(progress: VoiceModelDownloader.Progress) {
                downloading = true
                fraction = (progress.received.toDouble() / maxOf(1L, progress.total)).toFloat()
                progressText = if (progress.installing) {
                    "Распаковка и проверка…"
                } else {
                    var text = "${VoiceModel.megabytes(progress.received)} из ${VoiceModel.megabytes(progress.total)} МБ"
                    progress.secondsLeft?.let { text += " · ещё ${maxOf(1, Math.ceil(it).toInt())} с" }
                    text
                }
            }

            override fun downloadFinished(error: VoiceModelException?) {
                downloading = false
                // остановили сами - не ошибка
                failure = error?.takeIf { it.kind != VoiceModelException.Kind.CANCELLED }?.message
                refresh()
            }
        }
        VoiceModelDownloader.addListener(listener)
        VoiceModelDownloader.lastProgress?.let { listener.downloadProgressed(it) }
        onDispose { VoiceModelDownloader.removeListener(listener) }
    }

    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        micGranted = granted
        val activity = context.findActivity()
        micBlocked = !granted && activity != null &&
            !activity.shouldShowRequestPermissionRationale(Manifest.permission.RECORD_AUDIO)
    }

    Column(Modifier.verticalScroll(rememberScrollState()).padding(bottom = 24.dp)) {
        SectionTitle("Как пользоваться")
        Paragraph(
            "Удерживайте значок микрофона справа на пробеле и говорите. Отпустили сразу - запись идёт без рук, пока " +
                "не нажмёте «Готово». Держите дольше - запись до отпускания пальца, как рация.",
        )
        Paragraph(
            "«Пауза» дослушивает ещё секунду, потом звук в текст не идёт: можно подумать или переждать шум. " +
                "Нажмите на слово в панели, чтобы заменить его или стереть.",
        )
        Paragraph(
            "Речь распознаётся прямо на телефоне движком tinyasr и никуда не отправляется. Язык записи - как на " +
                "клавиатуре: русский или английский.",
        )

        SectionTitle("Микрофон")
        StatusRow("Микрофон", if (micGranted) "Разрешён" else if (micBlocked) "Запрещён" else "Не разрешён")
        if (!micGranted) {
            if (micBlocked) {
                OutlinedButton(
                    onClick = {
                        context.startActivity(
                            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null))
                                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                        )
                    },
                    modifier = Modifier.padding(horizontal = 16.dp),
                ) { Text("Открыть настройки") }
            } else {
                Button(
                    onClick = { permission.launch(Manifest.permission.RECORD_AUDIO) },
                    modifier = Modifier.padding(horizontal = 16.dp),
                ) { Text("Разрешить микрофон") }
            }
        }
        Footnote(
            "Разрешение спрашивает приложение: у клавиатуры своего окна вопроса нет. Звук пишется, только пока " +
                "идёт запись голоса; на Android 12 и новее в это время в углу экрана горит значок микрофона.",
        )

        SectionTitle("Движок распознавания")
        StatusRow(
            "Движок",
            when {
                downloading -> "Загрузка"
                installed -> "Скачан, ${VoiceModel.megabytes(usedBytes)} МБ"
                else -> "Не скачан"
            },
        )
        when {
            downloading -> {
                Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    LinearProgressIndicator(progress = { fraction }, modifier = Modifier.fillMaxWidth())
                    Text(progressText, style = MaterialTheme.typography.bodySmall)
                    TextButton(onClick = { VoiceModelDownloader.cancel() }) { Text("Остановить") }
                }
            }
            !installed -> Button(
                onClick = {
                    failure = null
                    downloading = true
                    fraction = 0f
                    progressText = "0 из $downloadMegabytes МБ"
                    VoiceModelDownloader.start(context)
                },
                modifier = Modifier.padding(horizontal = 16.dp),
            ) { Text("Скачать сейчас, $downloadMegabytes МБ") }
            else -> OutlinedButton(
                onClick = {
                    failure = try {
                        VoiceModel.remove(context)
                        null
                    } catch (e: VoiceModelException) {
                        e.message
                    }
                    refresh()
                },
                colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error),
                modifier = Modifier.padding(horizontal = 16.dp),
            ) { Text("Удалить движок") }
        }
        failure?.let {
            Text(
                it,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
            )
        }
        Footnote(
            "Скачивается один раз при первом включении голоса, около $downloadMegabytes МБ, со страницы Keytnos на " +
                "GitHub; файлы сверяются по контрольной сумме. Можно скачать заранее здесь, например по Wi-Fi. " +
                "Интернет клавиатуре нужен только для этого.",
        )
    }
}

private fun micGranted(context: Context): Boolean =
    context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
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
private fun Paragraph(text: String) {
    Text(text, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp))
}

@Composable
private fun StatusRow(title: String, value: String) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(title, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
        Text(value, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun Footnote(text: String) {
    Column {
        Text(
            text,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 10.dp),
        )
        HorizontalDivider(Modifier.padding(start = 16.dp, end = 16.dp, top = 14.dp))
    }
}
