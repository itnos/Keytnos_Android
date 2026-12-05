#include "SwipeRecognizer.hpp"

#include <algorithm>
#include <utility>

#include "TextFold.hpp"
#include "swipe_decoder/engine.hpp"
#include "swipe_decoder/layout.hpp"

namespace kb {
namespace {

size_t codepointCount(const std::string& s) {
    size_t n = 0;
    for (unsigned char c : s) n += (c & 0xC0) != 0x80;
    return n;
}

// Первая буква слова отдельно от остального: «Москва» -> («М», «осква»).
std::pair<int, std::string> splitFirst(const std::string& s) {
    std::vector<int> cps = swipe_decoder::utf8_to_codepoints(s);
    if (cps.empty()) return {0, std::string()};
    std::string rest;
    for (size_t i = 1; i < cps.size(); ++i) swipe_decoder::utf8_encode_one(cps[i], rest);
    return {cps[0], rest};
}

// Отличаются только регистром первой буквы: «москва» и «Москва» (но не «спс» и «СПС»).
bool sameButFirstLetterCase(const std::string& a, const std::string& b) {
    if (a.empty() || b.empty()) return false;
    const auto fa = splitFirst(a), fb = splitFirst(b);
    return lowerLetter(fa.first) == lowerLetter(fb.first) && fa.second == fb.second;
}

// Написания одного слова из двух словарей: сначала привычные человеку (личный словарь, по его частоте),
// потом остальные из общего. Личное написание с первой строчной берёт заглавную из общего словаря: человек
// набрал «Москва» в начале предложения (в базу оно идёт строчными) - в подсказке всё равно «Москва».
// Сокращения не трогаются: «спс» человека остаётся «спс», хотя в общем словаре есть «СПС».
std::vector<std::string> mergeSurfaces(const std::vector<std::string>& personal, const std::vector<std::string>& common) {
    std::vector<std::string> out;
    out.reserve(personal.size() + common.size());
    for (const std::string& surface : personal) {
        std::string pick = surface;
        if (surface == lowercaseText(surface)) {
            for (const std::string& c : common) {
                if (c != surface && sameButFirstLetterCase(c, surface)) {
                    pick = c;
                    break;
                }
            }
        }
        if (std::find(out.begin(), out.end(), pick) == out.end()) out.push_back(std::move(pick));
    }
    for (const std::string& c : common) {
        if (std::find(out.begin(), out.end(), c) == out.end()) out.push_back(c);
    }
    return out;
}

}  // namespace

SwipeRecognizer::SwipeRecognizer() : layout_(std::make_unique<swipe_decoder::KeyboardLayout>()) {}

SwipeRecognizer::~SwipeRecognizer() {
    engine_.reset();  // движок держит указатели на словари: он уходит первым
}

// Открывает словарь или берёт уже открытый (по имени).
MappedTrie* SwipeRecognizer::openDictionary(const DictionarySource& source, std::string& error) {
    auto found = tries_.find(source.name);
    if (found != tries_.end()) return found->second.get();
    auto trie = std::make_unique<MappedTrie>();
    const bool ok = source.fd >= 0 ? trie->openRegion(source.fd, source.offset, source.length, error)
                                   : trie->open(source.path, error);
    if (!ok) {
        error = source.name + ": " + error;
        return nullptr;
    }
    MappedTrie* raw = trie.get();
    tries_.emplace(source.name, std::move(trie));
    return raw;
}

// Раскладка для движка: центры клавиш в порядке букв словаря (индекс буквы в словаре = индекс клавиши).
bool SwipeRecognizer::makeLayout(swipe_decoder::KeyboardLayout& layout, MappedTrie* trie, const KeyCenters& keys,
                                 std::string& error) {
    const std::vector<int> letters = swipe_decoder::utf8_to_codepoints(keys.letters);
    if (letters.size() != keys.x.size() || letters.size() != keys.y.size()) {
        error = "букв и центров клавиш разное число";
        return false;
    }
    const std::vector<int> alphabet = swipe_decoder::utf8_to_codepoints(trie->alphabet());
    std::vector<float> cx, cy;
    for (int letter : alphabet) {
        auto it = std::find(letters.begin(), letters.end(), letter);
        if (it == letters.end()) {
            std::string s;
            swipe_decoder::utf8_encode_one(letter, s);
            error = "на раскладке нет буквы «" + s + "»";
            return false;
        }
        const size_t i = static_cast<size_t>(it - letters.begin());
        cx.push_back(keys.x[i]);
        cy.push_back(keys.y[i]);
    }
    layout = swipe_decoder::make_layout(trie->alphabet(), cx.data(), cy.data(), static_cast<int>(cx.size()));
    return true;
}

std::unique_ptr<SwipeRecognizer> SwipeRecognizer::create(const std::string& modelPath, const DictionarySource& dictionary,
                                                         const KeyCenters& keys, std::string& error) {
    std::unique_ptr<SwipeRecognizer> self(new SwipeRecognizer());
    self->trie_ = self->openDictionary(dictionary, error);
    if (!self->trie_) return nullptr;
    self->alphabet_ = swipe_decoder::utf8_to_codepoints(self->trie_->alphabet());
    if (!self->makeLayout(*self->layout_, self->trie_, keys, error)) return nullptr;

    swipe_decoder::SwipeEngine::Config config;
    config.num_threads = 1;  // модель маленькая: один поток быстрее, чем будить пул (так и у FUTO по умолчанию)
    config.beam_width = 100;
    config.top_k = 5;
    config.encoder_path = modelPath;
    config.layout = *self->layout_;
    config.dictionaries = {self->trie_->itrie()};

    self->engine_ = std::make_unique<swipe_decoder::SwipeEngine>();
    if (!self->engine_->init(config)) {
        const size_t slash = modelPath.find_last_of('/');
        error = "движок не загрузил модель " + (slash == std::string::npos ? modelPath : modelPath.substr(slash + 1));
        return nullptr;
    }
    return self;
}

const std::string& SwipeRecognizer::letters() const {
    return trie_->alphabet();
}

uint32_t SwipeRecognizer::dictionaryWordCount() const {
    return trie_->wordCount();
}

bool SwipeRecognizer::useDictionary(const DictionarySource& dictionary, const KeyCenters& keys, std::string& error) {
    MappedTrie* trie = openDictionary(dictionary, error);
    if (!trie) return false;
    swipe_decoder::KeyboardLayout layout;
    if (!makeLayout(layout, trie, keys, error)) return false;
    swipe_decoder::SwipeEngine::Mode mode;
    mode.layout = layout;
    mode.dictionaries = std::vector<ITrie*>{trie->itrie()};
    if (!engine_->setMode(mode)) {
        error = "движок не принял новый словарь и раскладку";
        return false;
    }
    if (trie != trie_) personal_.clear();  // слова прежнего языка: буквенные формы считались по его алфавиту
    personalTrie_.reset();                 // движок уже смотрит только на новый общий словарь
    ownPaths_.clear();
    personalDirty_ = !personal_.empty();
    trie_ = trie;
    alphabet_ = swipe_decoder::utf8_to_codepoints(trie_->alphabet());
    *layout_ = layout;
    return true;
}

bool SwipeRecognizer::setKeys(const KeyCenters& keys, std::string& error) {
    swipe_decoder::KeyboardLayout layout;
    if (!makeLayout(layout, trie_, keys, error)) return false;
    if (layout.key_cx == layout_->key_cx && layout.key_cy == layout_->key_cy) return true;
    swipe_decoder::SwipeEngine::Mode mode;
    mode.layout = layout;
    if (!engine_->setMode(mode)) {
        error = "движок не принял новую раскладку";
        return false;
    }
    *layout_ = layout;
    return true;
}

// MARK: - Личный словарь

SwipeRecognizer::PersonalEntry SwipeRecognizer::personalEntry(const PersonalWordIn& word) const {
    PersonalEntry entry;
    entry.surface = word.surface;
    entry.path = trie_->pathLetters(entry.surface);  // обычные слова: буквы раскладки, ё, ъ, дефисы
    if (entry.path.empty()) entry.path = trie_->pathLetters(trieText(word.surface, alphabet_));  // café
    entry.freq = static_cast<uint8_t>(std::clamp(word.frequency, 0, 255));
    entry.own = word.own;
    return entry;
}

void SwipeRecognizer::setPersonalWords(const std::vector<PersonalWordIn>& words) {
    personal_.clear();
    for (const PersonalWordIn& word : words) {
        if (!word.key.empty()) personal_[word.key] = personalEntry(word);
    }
    personalDirty_ = true;
}

void SwipeRecognizer::updatePersonalWord(const PersonalWordIn& word) {
    if (word.key.empty()) return;
    const PersonalEntry entry = personalEntry(word);
    auto found = personal_.find(word.key);
    const bool known = found != personal_.end();
    const PersonalEntry old = known ? found->second : PersonalEntry{};
    personal_[word.key] = entry;
    if (personalDirty_) return;
    const bool wasIn = known && !old.path.empty(), isIn = !entry.path.empty();
    if (!wasIn && !isIn) return;  // буквы не с этой раскладки: в дереве такого слова нет и не будет
    // частое: слово уже в дереве, поменялась только частота - правим узел без пересборки
    if (wasIn && isIn && personalTrie_ && old.path == entry.path && old.surface == entry.surface && old.own == entry.own) {
        const TrieId id = personalTrie_->find(entry.path);
        if (personalTrie_->isWord(id) && personalTrie_->surfacesAt(id).size() == 1 &&
            personalTrie_->setFrequency(id, entry.freq)) {
            return;
        }
    }
    personalDirty_ = true;
}

void SwipeRecognizer::removePersonalWord(const std::string& key) {
    if (personal_.erase(key) > 0) personalDirty_ = true;
}

size_t SwipeRecognizer::personalWordCount() {
    preparePersonal();
    return personalTrie_ ? personalTrie_->wordCount() : 0;
}

std::vector<std::string> SwipeRecognizer::dictionarySurfaces(const std::string& text, const DictionarySource& dictionary) {
    std::string error;
    MappedTrie* trie = openDictionary(dictionary, error);
    if (!trie) return {};
    const std::string path = trie->pathLetters(trieText(text, swipe_decoder::utf8_to_codepoints(trie->alphabet())));
    if (path.empty()) return {};
    const TrieId id = trie->find(path);
    if (!trie->isWord(id)) return {};
    return trie->surfacesAt(id);
}

// Пересобирает дерево личного словаря, если записи менялись, и отдаёт движку оба словаря.
void SwipeRecognizer::preparePersonal() {
    if (!personalDirty_) return;
    personalDirty_ = false;
    std::unordered_map<std::string, std::vector<const PersonalEntry*>> byPath;
    ownPaths_.clear();
    for (const auto& item : personal_) {
        const PersonalEntry& entry = item.second;
        if (entry.path.empty()) continue;  // буквы не с этой раскладки
        byPath[entry.path].push_back(&entry);
        if (entry.own) ownPaths_.insert(entry.path);
    }
    std::vector<MappedTrie::BuildWord> words;
    words.reserve(byPath.size());
    for (auto& group : byPath) {
        auto& list = group.second;
        std::sort(list.begin(), list.end(), [](const PersonalEntry* a, const PersonalEntry* b) {
            return a->freq != b->freq ? a->freq > b->freq : a->surface < b->surface;
        });
        MappedTrie::BuildWord word;
        word.path = group.first;
        for (const PersonalEntry* entry : list) {
            word.surfaces.push_back(entry->surface);
            word.freq = std::max(word.freq, entry->freq);
        }
        words.push_back(std::move(word));
    }
    std::unique_ptr<MappedTrie> trie;
    std::vector<char> buffer = MappedTrie::build(trie_->alphabet(), words);
    if (!buffer.empty()) {
        trie = std::make_unique<MappedTrie>();
        std::string error;
        if (!trie->openBuffer(std::move(buffer), error)) trie.reset();
    }
    swipe_decoder::SwipeEngine::Mode mode;
    mode.dictionaries = trie ? std::vector<ITrie*>{trie_->itrie(), trie->itrie()} : std::vector<ITrie*>{trie_->itrie()};
    engine_->setMode(mode);
    personalTrie_ = std::move(trie);  // прежнее дерево освобождается, когда движок уже смотрит на новое
}

// Слово по буквенной форме сразу из обоих словарей: написания (привычные человеку первыми) и большая
// из двух частот. false - такого слова нет ни там, ни там. Без жеста (useScore = false) score - частота.
bool SwipeRecognizer::candidateForPath(const std::string& path, float score, bool useScore, Candidate& out) const {
    std::vector<std::string> common, personal;
    int frequency = -1;
    bool own = false;
    const TrieId id = trie_->find(path);
    if (trie_->isWord(id)) {
        common = trie_->surfacesAt(id);
        frequency = trie_->node(id).freq;
    }
    if (personalTrie_) {
        const TrieId personalId = personalTrie_->find(path);
        if (personalTrie_->isWord(personalId)) {
            personal = personalTrie_->surfacesAt(personalId);
            frequency = std::max(frequency, static_cast<int>(personalTrie_->node(personalId).freq));
            own = ownPaths_.count(path) > 0;
        }
    }
    if (frequency < 0) return false;
    std::vector<std::string> surfaces = mergeSurfaces(personal, common);
    if (surfaces.empty()) return false;
    out.surfaces = std::move(surfaces);
    out.score = useScore ? score : static_cast<float>(frequency);
    out.frequency = frequency;
    out.own = own;
    return true;
}

// Буквенная форма написания из словаря (первое написание узла, слово от движка). Буквы со знаками
// (café, tést) MappedTrie сам не сводит к основной букве - тогда через trieText.
std::string SwipeRecognizer::pathOfSurface(const char* surface) const {
    std::string path = trie_->pathLetters(surface);
    if (path.empty()) path = trie_->pathLetters(trieText(surface, alphabet_));
    return path;
}

// Дописывание по началу (буквенная форма) из обоих словарей: до limit слов, частые и короткие первыми.
void SwipeRecognizer::appendCompletions(const std::string& prefix, int limit, std::vector<Candidate>& result) const {
    if (limit <= 0) return;
    std::vector<std::string> paths;
    std::unordered_set<std::string> seen;
    for (const MappedTrie* trie : {static_cast<const MappedTrie*>(trie_), static_cast<const MappedTrie*>(personalTrie_.get())}) {
        if (!trie) continue;
        for (TrieId id : trie->completions(prefix, static_cast<size_t>(limit))) {
            std::string path = pathOfSurface(trie->firstSurface(id));
            if (!path.empty() && seen.insert(path).second) paths.push_back(std::move(path));
        }
    }
    std::vector<std::pair<Candidate, size_t>> found;
    for (const std::string& path : paths) {
        Candidate candidate;
        if (candidateForPath(path, 0, false, candidate)) found.emplace_back(std::move(candidate), codepointCount(path));
    }
    std::stable_sort(found.begin(), found.end(), [](const auto& a, const auto& b) {
        if (a.first.frequency != b.first.frequency) return a.first.frequency > b.first.frequency;
        return a.second < b.second;  // при равной частоте короче раньше
    });
    for (size_t i = 0; i < found.size() && static_cast<int>(i) < limit; ++i) result.push_back(std::move(found[i].first));
}

// MARK: - Поиск по словарям

std::string SwipeRecognizer::pathForText(const std::string& text) {
    return trie_->pathLetters(trieText(text, alphabet_));
}

std::vector<std::string> SwipeRecognizer::surfacesForText(const std::string& text) {
    preparePersonal();
    const std::string path = trie_->pathLetters(trieText(text, alphabet_));
    if (path.empty()) return {};
    Candidate candidate;
    return candidateForPath(path, 0, false, candidate) ? candidate.surfaces : std::vector<std::string>{};
}

std::vector<Candidate> SwipeRecognizer::completionsForPrefix(const std::string& prefix, int limit) {
    preparePersonal();
    std::vector<Candidate> result;
    const std::string path = trie_->pathLetters(trieText(prefix, alphabet_));
    if (!path.empty()) appendCompletions(path, limit, result);
    return result;
}

std::vector<Candidate> SwipeRecognizer::wordsForPaths(const std::vector<std::string>& paths) {
    preparePersonal();
    std::vector<Candidate> result;
    for (const std::string& path : paths) {
        if (path.empty()) continue;
        Candidate candidate;
        if (candidateForPath(path, 0, false, candidate)) result.push_back(std::move(candidate));
    }
    return result;
}

std::vector<Candidate> SwipeRecognizer::completionsForPaths(const std::vector<std::string>& paths, int limit) {
    preparePersonal();
    std::vector<Candidate> result;
    for (const std::string& path : paths) {
        if (!path.empty()) appendCompletions(path, limit, result);
    }
    return result;
}

// MARK: - Жест

std::vector<Candidate> SwipeRecognizer::recognize(const float* x, const float* y, const float* t, size_t count, int topK) {
    lastModelMs_ = lastSearchMs_ = lastTotalMs_ = 0;
    if (count < 2) return {};
    preparePersonal();
    // одно слово может прийти из обоих словарей («все» из общего, «всё» из личного): просим с запасом
    const int requested = topK + (personalTrie_ ? 2 : 0);
    std::vector<swipe_decoder::DecodedWord> words = engine_->recognize(x, y, t, count, {}, requested);

    const auto& timing = engine_->last_timing();
    lastModelMs_ = (timing.resample_us + timing.encoder_us + timing.decoder_us) / 1000.0;
    lastSearchMs_ = timing.beam_us / 1000.0;
    lastTotalMs_ = timing.total_us / 1000.0;

    std::vector<Candidate> result;
    std::unordered_set<std::string> seen;
    for (const auto& w : words) {
        const std::string path = pathOfSurface(w.word.c_str());
        if (path.empty() || !seen.insert(path).second) continue;
        Candidate candidate;
        if (candidateForPath(path, w.final_score, true, candidate)) result.push_back(std::move(candidate));
        if (static_cast<int>(result.size()) == topK) break;
    }
    return result;
}

}  // namespace kb
