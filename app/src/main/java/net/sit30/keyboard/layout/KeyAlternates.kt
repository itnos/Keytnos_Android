// Создан tools/build_alternates.py из AOSP LatinIME KeyboardTextsTable.java
// (ThirdParty/AOSPKeyboardTexts, Apache License 2.0). Руками не править - перегенерировать.

package net.sit30.keyboard.layout

/** Буквы по долгому нажатию: варианты в порядке показа и какой выбран сразу. */
data class KeyAlternatives(val options: List<String>, val selected: Int)

object KeyAlternatesTable {
    /** Код языка (KeyboardLanguage.code) -> буква клавиши -> варианты. */
    val table: Map<String, Map<String, KeyAlternatives>> = mapOf(
        "ru" to mapOf(
            "е" to KeyAlternatives(listOf("ё", "е"), 0),
            "ь" to KeyAlternatives(listOf("ъ", "ь"), 0),
        ),
        "en" to mapOf(
            "a" to KeyAlternatives(listOf("a", "à", "á", "â", "ä", "æ", "ã", "å", "ā"), 0),
            "c" to KeyAlternatives(listOf("c", "ç"), 0),
            "e" to KeyAlternatives(listOf("e", "é", "è", "ê", "ë", "ē"), 0),
            "i" to KeyAlternatives(listOf("i", "í", "î", "ï", "ī", "ì"), 0),
            "n" to KeyAlternatives(listOf("n", "ñ"), 0),
            "o" to KeyAlternatives(listOf("o", "ó", "ô", "ö", "ò", "œ", "ø", "ō", "õ"), 0),
            "s" to KeyAlternatives(listOf("s", "ß"), 0),
            "u" to KeyAlternatives(listOf("u", "ú", "û", "ü", "ù", "ū"), 0),
        ),
    )
}
