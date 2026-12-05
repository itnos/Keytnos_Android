// Текст в буквы словаря: строчные, буквы со знаками - основная буква (é -> e, ё -> е), как KBTrieText
// в SwipeRecognizer.mm на iOS и fold_letter в tools/build_dictionary.py. Остальные замены (ъ -> ь, дефисы)
// делает MappedTrie::pathLetters. Текст из Kotlin приходит уже в NFC (буква со знаком - одним символом).

#pragma once

#include <string>
#include <vector>

namespace kb {

// Строчная буква для латиницы (с надстрочными знаками) и кириллицы; остальные символы - как есть.
int lowerLetter(int cp);

// Основная буква без надстрочного знака: é -> e, ё -> е, й -> и. У остальных - сама буква.
int baseLetter(int cp);

// Буквы раскладки (alphabet - их кодовые точки) остаются как есть, у остальных снимается надстрочный знак.
std::string trieText(const std::string& utf8, const std::vector<int>& alphabet);

// Строчные буквы во всём слове (lowerLetter).
std::string lowercaseText(const std::string& utf8);

}  // namespace kb
