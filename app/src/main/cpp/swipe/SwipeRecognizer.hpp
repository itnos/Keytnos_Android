// Движок свайпа для Kotlin (engine/SwipeEngine.kt): FUTO Swipe (модель-энкодер через ExecuTorch), общий словарь
// MappedTrie и личный словарь человека. Перенос SwipeRecognizer.mm с iOS на чистый C++, поведение то же.
// Не потокобезопасен, как и сам swipe_decoder::SwipeEngine: создавать и звать только с потока SwipeService.

#pragma once

#include <cstdint>
#include <memory>
#include <string>
#include <unordered_map>
#include <unordered_set>
#include <vector>

#include "MappedTrie.hpp"

namespace swipe_decoder {
class SwipeEngine;
struct KeyboardLayout;
}  // namespace swipe_decoder

namespace kb {

// Где лежит словарь: ассет без сжатия внутри APK (дескриптор, смещение, длина) или файл (path).
// name - имя словаря (ru_aosp): по нему уже открытые словари берутся из памяти.
struct DictionarySource {
    std::string name;
    int fd = -1;
    int64_t offset = 0;
    int64_t length = 0;
    std::string path;
};

// Центры клавиш: буквы строкой (по одной на клавишу, в любом порядке) и координаты 0..1.
struct KeyCenters {
    std::string letters;
    std::vector<float> x;
    std::vector<float> y;
};

// Слово-кандидат: написания по убыванию частоты (первое - слово), оценка, частота 0..255, своё слово.
struct Candidate {
    std::vector<std::string> surfaces;
    float score = 0;
    int frequency = 0;
    bool own = false;
};

// Слово личного словаря: key - строчными, surface - написание для подсказок, частота 0..255, своё слово.
struct PersonalWordIn {
    std::string key;
    std::string surface;
    int frequency = 0;
    bool own = false;
};

class SwipeRecognizer {
public:
    // Открывает словарь и модель (рядом с ней - <имя>.json). nullptr и причина в error - при ошибке.
    static std::unique_ptr<SwipeRecognizer> create(const std::string& modelPath, const DictionarySource& dictionary,
                                                   const KeyCenters& keys, std::string& error);
    ~SwipeRecognizer();

    // Буквы словаря в порядке индексов движка, например «абвгдежзийклмнопрстуфхцчшщыьэюя».
    const std::string& letters() const;
    uint32_t dictionaryWordCount() const;

    // Новые центры клавиш (поменялись размеры клавиатуры).
    bool setKeys(const KeyCenters& keys, std::string& error);

    // Другой язык: словарь и раскладка вместе. Уже открытые словари остаются в памяти (mmap).
    // Личный словарь прежнего языка убирается.
    bool useDictionary(const DictionarySource& dictionary, const KeyCenters& keys, std::string& error);

    void setPersonalWords(const std::vector<PersonalWordIn>& words);
    void updatePersonalWord(const PersonalWordIn& word);
    void removePersonalWord(const std::string& key);
    size_t personalWordCount();

    // Все написания слова в общем словаре языка dictionary (уже открытые - из памяти); пусто - такого слова нет.
    // Какое из них выбрать (то же без учёта регистра или первое) решает Kotlin.
    std::vector<std::string> dictionarySurfaces(const std::string& text, const DictionarySource& dictionary);

    // Жест: x, y в 0..1, t - миллисекунды от начала. До topK кандидатов, лучший первым.
    std::vector<Candidate> recognize(const float* x, const float* y, const float* t, size_t count, int topK);

    // Буквенная форма текста в словаре текущего языка; пустая - буква не с этой раскладки.
    std::string pathForText(const std::string& text);
    // Все написания слова (привычные человеку первыми); пусто - слова нет ни в общем, ни в личном словаре.
    std::vector<std::string> surfacesForText(const std::string& text);
    // Дописывание: до limit слов длиннее prefix, по частоте; score - частота.
    std::vector<Candidate> completionsForPrefix(const std::string& prefix, int limit);
    // Слова для буквенных форм; форм, которых нет в словарях, в ответе нет.
    std::vector<Candidate> wordsForPaths(const std::vector<std::string>& paths);
    // Дописывание для нескольких начал (буквенные формы): до limit слов на каждое.
    std::vector<Candidate> completionsForPaths(const std::vector<std::string>& paths, int limit);

    double lastModelMs() const { return lastModelMs_; }
    double lastSearchMs() const { return lastSearchMs_; }
    double lastTotalMs() const { return lastTotalMs_; }

private:
    struct PersonalEntry {
        std::string surface;
        std::string path;
        uint8_t freq = 0;
        bool own = false;
    };

    SwipeRecognizer();
    MappedTrie* openDictionary(const DictionarySource& source, std::string& error);
    bool makeLayout(swipe_decoder::KeyboardLayout& layout, MappedTrie* trie, const KeyCenters& keys, std::string& error);
    PersonalEntry personalEntry(const PersonalWordIn& word) const;
    void preparePersonal();
    bool candidateForPath(const std::string& path, float score, bool useScore, Candidate& out) const;
    std::string pathOfSurface(const char* surface) const;
    void appendCompletions(const std::string& prefix, int limit, std::vector<Candidate>& result) const;

    // Открытые словари по имени. Движок держит указатели на их ITrie, поэтому словари живут до конца объекта.
    std::unordered_map<std::string, std::unique_ptr<MappedTrie>> tries_;
    MappedTrie* trie_ = nullptr;  // словарь текущего языка
    std::vector<int> alphabet_;   // его буквы (кодовые точки)
    std::unique_ptr<swipe_decoder::SwipeEngine> engine_;
    std::unique_ptr<swipe_decoder::KeyboardLayout> layout_;
    // Личный словарь текущего языка: записи по слову строчными и дерево в памяти, собранное из них
    // (MappedTrie::build). Пересобирается лениво, перед ближайшим распознаванием или поиском.
    std::unordered_map<std::string, PersonalEntry> personal_;
    std::unique_ptr<MappedTrie> personalTrie_;
    std::unordered_set<std::string> ownPaths_;  // буквенные формы своих слов: подсказки ставят их первыми
    bool personalDirty_ = false;
    double lastModelMs_ = 0;
    double lastSearchMs_ = 0;
    double lastTotalMs_ = 0;
};

}  // namespace kb
