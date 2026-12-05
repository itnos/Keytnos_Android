package net.sit30.keyboard.emoji

import net.sit30.keyboard.ime.EmojiFeature
import net.sit30.keyboard.ime.KeyboardHost

/** Панель смайликов: с ней в строке подсказок появляется значок смайлика. */
object EmojiFeatureFactory {
    fun create(host: KeyboardHost): EmojiFeature? = EmojiController(host)
}
