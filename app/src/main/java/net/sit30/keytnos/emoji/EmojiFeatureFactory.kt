package net.sit30.keytnos.emoji

import net.sit30.keytnos.ime.EmojiFeature
import net.sit30.keytnos.ime.KeyboardHost

/** Панель смайликов: с ней в строке подсказок появляется значок смайлика. */
object EmojiFeatureFactory {
    fun create(host: KeyboardHost): EmojiFeature? = EmojiController(host)
}
