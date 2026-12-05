package net.sit30.keyboard.words

import net.sit30.keyboard.ime.KeyboardHost
import net.sit30.keyboard.ime.WordsFeature

/** Личная база слов клавиатуры: учит законченные слова и отдаёт их движку вторым словарём. */
object WordsFeatureFactory {
    fun create(host: KeyboardHost): WordsFeature = PersonalDictionary(host)
}
