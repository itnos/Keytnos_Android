package net.sit30.keytnos.voice

import net.sit30.keytnos.ime.KeyboardHost
import net.sit30.keytnos.ime.VoiceFeature

/**
 * Голосовой ввод на tinyasr: значок микрофона справа на пробеле. Если библиотека tinyasr не собрана
 * (ThirdParty/TinyASR/fetch.sh), значок есть, а удержание отвечает, что голос не собран.
 */
object VoiceFeatureFactory {
    fun create(host: KeyboardHost): VoiceFeature? = VoiceController(host)
}
