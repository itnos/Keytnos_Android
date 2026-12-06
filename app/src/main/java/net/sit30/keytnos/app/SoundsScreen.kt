package net.sit30.keytnos.app

import android.content.Context
import android.content.Intent
import android.os.Build
import android.provider.Settings
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import kotlin.math.abs
import net.sit30.keytnos.ime.KeyboardSettings
import net.sit30.keytnos.keyboard.KeyFeedback

/**
 * «Звуки и вибрации» (SoundsSettingsView на iOS): звук и виброотклик нажатия клавиш, сила виброотклика.
 * Значения - в KeyboardSettings: клавиатура читает их при каждом касании, поэтому меняется сразу. Включённый звук
 * и вибрацию сразу слышно и чувствуется: проба та же, что у клавиш (KeyFeedback).
 */
@Composable
fun SoundsScreen() {
    val context = LocalContext.current
    val feedback = remember { KeyFeedback(context) }
    var sound by remember { mutableStateOf(KeyboardSettings.sound(context)) }
    var haptics by remember { mutableStateOf(KeyboardSettings.haptics(context)) }
    var strength by remember { mutableFloatStateOf(KeyboardSettings.hapticStrength(context)) }
    // сила последней пробы, пока двигают ползунок: вибрация пробуется на каждом шаге 0,1
    var tried by remember { mutableStateOf<Float?>(null) }
    // отклик на касания в настройках Android: без него система гасит вибрацию клавиш (KeyFeedback)
    var touchFeedbackOff by remember { mutableStateOf(false) }
    LifecycleResumeEffect(Unit) {
        touchFeedbackOff = isTouchFeedbackOff(context)
        onPauseOrDispose { }
    }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        ToggleRow("Звуки", sound) {
            sound = it
            KeyboardSettings.setSound(context, it)
            if (it) feedback.playSound()
        }
        ToggleRow("Виброотклик клавиш", haptics) {
            haptics = it
            KeyboardSettings.setHaptics(context, it)
            if (it) feedback.vibrate(strength)
        }
        Column(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 12.dp)) {
            Text(
                "Сила виброотклика",
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = FontWeight.Medium,
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = if (haptics) 1f else 0.38f),
            )
            Slider(
                value = strength,
                onValueChange = { value ->
                    strength = value
                    val last = tried
                    if (last == null || abs(value - last) >= 0.1f) {
                        tried = value
                        feedback.vibrate(value)
                    }
                },
                onValueChangeFinished = {
                    tried = null
                    feedback.vibrate(strength)
                    KeyboardSettings.setHapticStrength(context, strength)
                },
                enabled = haptics,
                modifier = Modifier.semantics { contentDescription = "Сила виброотклика" },
            )
        }
        if (haptics && touchFeedbackOff) {
            Text(
                "В настройках Android выключен отклик на касания, поэтому клавиатура не вибрирует. " +
                    "Включите его в разделе звука и вибрации.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.padding(horizontal = 16.dp),
            )
            TextButton(
                onClick = { context.startActivity(Intent(Settings.ACTION_SOUND_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) },
                modifier = Modifier.padding(horizontal = 4.dp),
            ) { Text("Открыть настройки") }
        }
        HorizontalDivider(Modifier.padding(horizontal = 16.dp))
        Text(
            "Звук и вибрация - в момент касания клавиши. Звука нет, когда телефон в беззвучном режиме или в режиме вибрации.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(16.dp),
        )
    }
}

/** Android 13+ гасит короткие вибрации приложений, если в системе выключен отклик на касания. */
private fun isTouchFeedbackOff(context: Context): Boolean =
    Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
        Settings.System.getInt(context.contentResolver, Settings.System.HAPTIC_FEEDBACK_ENABLED, 1) == 0

@Composable
private fun ToggleRow(title: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable { onChange(!checked) }.padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(title, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium, modifier = Modifier.weight(1f))
        Spacer(Modifier.width(12.dp))
        Switch(checked = checked, onCheckedChange = onChange)
    }
    HorizontalDivider(Modifier.padding(horizontal = 16.dp))
}
