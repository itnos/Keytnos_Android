package net.sit30.keytnos.words

import net.sit30.keytnos.ime.KeyboardHost
import net.sit30.keytnos.ime.WordsFeature

/** Личная база слов клавиатуры: учит законченные слова и отдаёт их движку вторым словарём. */
object WordsFeatureFactory {
    fun create(host: KeyboardHost): WordsFeature = PersonalDictionary(host)
}
