package net.sit30.keytnos.keyboard

import android.content.Context
import android.content.SharedPreferences
import android.media.AudioManager
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import kotlin.math.roundToInt
import kotlin.math.roundToLong
import net.sit30.keytnos.ime.KeyboardSettings
import net.sit30.keytnos.layout.Key
import net.sit30.keytnos.layout.KeyAction

/**
 * Звук и виброотклик нажатия клавиш (Shared/KeyFeedback.swift на iOS): «Звуки», «Виброотклик клавиш» и «Сила
 * виброотклика» на экране «Звуки и вибрации» (KeyboardSettings). Клавиатура откликается в момент касания клавиши,
 * повтор «стереть» по удержанию - только звуком, долгое нажатие (окошко, меню глобуса, режим курсора, голос) -
 * только вибрацией.
 * Приложение даёт попробовать тот же звук и ту же вибрацию.
 *
 * Звук - стандартные звуки клавиш Android (буква, пробел, «стереть», ввод), только в обычном режиме звонка;
 * громкость - системная. Вибрация - своя, с силой по ползунку (vibrate): с управлением амплитудой - толчок, без него -
 * готовые отклики системы. Android 13+ относит такую короткую вибрацию к откликам на касания: если отклик на касания выключен
 * в настройках Android (Settings.System.HAPTIC_FEEDBACK_ENABLED = 0), система её гасит, как и у других клавиатур;
 * экран «Звуки и вибрации» тогда об этом подсказывает (проверено в эмуляторе на Android 16, 06.12.2026).
 * Настройки читаются при каждом касании: SharedPreferences отдаёт их из памяти, а приложение меняет их сразу.
 */
class KeyFeedback(context: Context) {
    private val prefs: SharedPreferences = KeyboardSettings.preferences(context)
    private val audio: AudioManager? = context.getSystemService(AudioManager::class.java)
    private val vibrator: Vibrator? = systemVibrator(context)?.takeIf { it.hasVibrator() }
    private val amplitudeControl = vibrator?.hasAmplitudeControl() == true

    /** Палец коснулся клавиши. repeated - повтор «стереть» по удержанию: только звук, иначе телефон дрожит без перерыва. */
    fun keyDown(key: Key, repeated: Boolean) {
        if (!repeated && prefs.getBoolean(KeyboardSettings.HAPTICS, true)) vibrate(KeyboardSettings.hapticStrength(prefs))
        if (prefs.getBoolean(KeyboardSettings.SOUND, false)) playSound(key.action)
    }

    /**
     * Сработало долгое нажатие: окошко знаков, меню глобуса, режим курсора, начало записи голоса.
     * Только вибрация: выключенный «Виброотклик клавиш» гасит всю вибрацию клавиатуры.
     */
    fun keyHeld() {
        if (prefs.getBoolean(KeyboardSettings.HAPTICS, true)) vibrate(KeyboardSettings.hapticStrength(prefs))
    }

    /**
     * Толчок силой strength (0..1): тот же у клавиш и у пробы в приложении. Если вибромотор управляет амплитудой,
     * сила - длительность и амплитуда одного толчка. Если нет, толчки разной длительности на части телефонов
     * ощущаются одинаково (мотор играет короткое включение одним и тем же откликом), поэтому сила выбирает один из
     * готовых откликов системы: «тик», «щелчок», «сильный щелчок». Готовый «щелчок» с силой
     * (Composition.PRIMITIVE_CLICK) не берём: часть телефонов играет его одинаково при любой силе.
     */
    fun vibrate(strength: Float) {
        val vibrator = vibrator ?: return
        val s = strength.coerceIn(0f, 1f)
        val effect = if (amplitudeControl) {
            val duration = (MIN_PULSE_MS + (MAX_PULSE_MS - MIN_PULSE_MS) * s).roundToLong()
            VibrationEffect.createOneShot(duration, (MIN_AMPLITUDE + (255 - MIN_AMPLITUDE) * s).roundToInt())
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            VibrationEffect.createPredefined(
                when {
                    s < 1f / 3 -> VibrationEffect.EFFECT_TICK
                    s < 2f / 3 -> VibrationEffect.EFFECT_CLICK
                    else -> VibrationEffect.EFFECT_HEAVY_CLICK
                }
            )
        } else {
            VibrationEffect.createOneShot(
                (MIN_PULSE_MS + (MAX_PULSE_MS - MIN_PULSE_MS) * s).roundToLong(),
                VibrationEffect.DEFAULT_AMPLITUDE,
            )
        }
        vibrator.vibrate(effect)
    }

    /** Стандартный звук клавиши (action null - звук буквы); в беззвучном режиме и в режиме вибрации - тишина. */
    fun playSound(action: KeyAction? = null) {
        val audio = audio ?: return
        if (audio.ringerMode != AudioManager.RINGER_MODE_NORMAL) return
        val effect = when (action) {
            KeyAction.Backspace -> AudioManager.FX_KEYPRESS_DELETE
            KeyAction.Space -> AudioManager.FX_KEYPRESS_SPACEBAR
            KeyAction.Enter -> AudioManager.FX_KEYPRESS_RETURN
            else -> AudioManager.FX_KEYPRESS_STANDARD
        }
        audio.playSoundEffect(effect, -1f)  // -1: обычная громкость звуков клавиш
    }

    private companion object {
        /** Длительность толчка, мс: на левом краю ползунка слабый, но ещё чувствуется, на правом - сильный. */
        const val MIN_PULSE_MS = 10f
        const val MAX_PULSE_MS = 45f

        /** Самая слабая амплитуда из 255 (если вибромотор управляет амплитудой). */
        const val MIN_AMPLITUDE = 110

        fun systemVibrator(context: Context): Vibrator? =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                context.getSystemService(VibratorManager::class.java)?.defaultVibrator
            } else {
                @Suppress("DEPRECATION")
                context.getSystemService(Vibrator::class.java)
            }
    }
}
