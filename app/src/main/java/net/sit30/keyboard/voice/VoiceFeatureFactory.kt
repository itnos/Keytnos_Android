package net.sit30.keyboard.voice

import net.sit30.keyboard.ime.KeyboardHost
import net.sit30.keyboard.ime.VoiceFeature

/**
 * Голосовой ввод на tinyasr: значок микрофона справа на пробеле. Если библиотека tinyasr не собрана
 * (ThirdParty/TinyASR/fetch.sh), значок есть, а удержание отвечает, что голос не собран.
 */
object VoiceFeatureFactory {
    fun create(host: KeyboardHost): VoiceFeature? = VoiceController(host)
}
