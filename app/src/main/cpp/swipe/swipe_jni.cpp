// Мост JNI движка свайпа: функции объекта net.sit30.keyboard.engine.NativeSwipe (NativeSwipe.kt).
// Движок - kb::SwipeRecognizer, его адрес живёт в Kotlin как Long (handle). Все вызовы - с потока SwipeService.
// Строки в обе стороны - через UTF-16 (GetStringChars / NewString), а не «modified UTF-8» JNI.
// Слова для Kotlin - массив Object[4]: написания каждого слова через \u001F, оценки, частоты, свои слова.
// Без ExecuTorch (ThirdParty/ExecuTorch/build.sh не запускали) собирается только available() = false.
#include <jni.h>

#if KEYTNOS_HAS_EXECUTORCH

#include <algorithm>
#include <memory>
#include <string>
#include <vector>

#include "SwipeRecognizer.hpp"

namespace {

std::string toUtf8(JNIEnv* env, jstring text) {
    std::string out;
    if (!text) return out;
    const jsize length = env->GetStringLength(text);
    const jchar* chars = env->GetStringChars(text, nullptr);
    if (!chars) return out;
    out.reserve(static_cast<size_t>(length));
    for (jsize i = 0; i < length; ++i) {
        uint32_t cp = chars[i];
        if (cp >= 0xD800 && cp <= 0xDBFF && i + 1 < length && chars[i + 1] >= 0xDC00 && chars[i + 1] <= 0xDFFF) {
            cp = 0x10000 + ((cp - 0xD800) << 10) + (chars[i + 1] - 0xDC00);
            ++i;
        }
        if (cp < 0x80) {
            out += static_cast<char>(cp);
        } else if (cp < 0x800) {
            out += static_cast<char>(0xC0 | (cp >> 6));
            out += static_cast<char>(0x80 | (cp & 0x3F));
        } else if (cp < 0x10000) {
            out += static_cast<char>(0xE0 | (cp >> 12));
            out += static_cast<char>(0x80 | ((cp >> 6) & 0x3F));
            out += static_cast<char>(0x80 | (cp & 0x3F));
        } else {
            out += static_cast<char>(0xF0 | (cp >> 18));
            out += static_cast<char>(0x80 | ((cp >> 12) & 0x3F));
            out += static_cast<char>(0x80 | ((cp >> 6) & 0x3F));
            out += static_cast<char>(0x80 | (cp & 0x3F));
        }
    }
    env->ReleaseStringChars(text, chars);
    return out;
}

jstring toJava(JNIEnv* env, const std::string& text) {
    std::u16string out;
    out.reserve(text.size());
    const auto* s = reinterpret_cast<const unsigned char*>(text.data());
    const size_t n = text.size();
    for (size_t i = 0; i < n;) {
        uint32_t cp = s[i];
        const size_t extra = cp < 0x80 ? 0 : cp < 0xE0 ? 1 : cp < 0xF0 ? 2 : 3;
        if (extra > 0 && i + extra >= n) break;  // обрезанный символ в конце
        if (extra > 0) cp &= 0x3Fu >> extra;
        for (size_t k = 1; k <= extra; ++k) cp = (cp << 6) | (s[i + k] & 0x3F);
        i += extra + 1;
        if (cp >= 0x10000) {
            cp -= 0x10000;
            out += static_cast<char16_t>(0xD800 + (cp >> 10));
            out += static_cast<char16_t>(0xDC00 + (cp & 0x3FF));
        } else {
            out += static_cast<char16_t>(cp);
        }
    }
    return env->NewString(reinterpret_cast<const jchar*>(out.data()), static_cast<jsize>(out.size()));
}

void throwError(JNIEnv* env, const std::string& message) {
    jclass type = env->FindClass("java/lang/IllegalStateException");
    if (type) env->ThrowNew(type, message.c_str());
}

kb::SwipeRecognizer* recognizer(jlong handle) {
    return reinterpret_cast<kb::SwipeRecognizer*>(handle);
}

std::vector<float> floats(JNIEnv* env, jfloatArray array) {
    std::vector<float> out(array ? static_cast<size_t>(env->GetArrayLength(array)) : 0);
    if (!out.empty()) env->GetFloatArrayRegion(array, 0, static_cast<jsize>(out.size()), out.data());
    return out;
}

std::vector<std::string> strings(JNIEnv* env, jobjectArray array) {
    std::vector<std::string> out;
    const jsize n = array ? env->GetArrayLength(array) : 0;
    out.reserve(static_cast<size_t>(n));
    for (jsize i = 0; i < n; ++i) {
        auto item = static_cast<jstring>(env->GetObjectArrayElement(array, i));
        out.push_back(toUtf8(env, item));
        env->DeleteLocalRef(item);
    }
    return out;
}

jobjectArray toJavaStrings(JNIEnv* env, const std::vector<std::string>& values) {
    jclass type = env->FindClass("java/lang/String");
    jobjectArray out = env->NewObjectArray(static_cast<jsize>(values.size()), type, nullptr);
    for (size_t i = 0; i < values.size(); ++i) {
        jstring item = toJava(env, values[i]);
        env->SetObjectArrayElement(out, static_cast<jsize>(i), item);
        env->DeleteLocalRef(item);
    }
    return out;
}

kb::KeyCenters keyCenters(JNIEnv* env, jstring letters, jfloatArray x, jfloatArray y) {
    kb::KeyCenters keys;
    keys.letters = toUtf8(env, letters);
    keys.x = floats(env, x);
    keys.y = floats(env, y);
    return keys;
}

kb::DictionarySource source(JNIEnv* env, jstring name, jint fd, jlong offset, jlong length, jstring path) {
    kb::DictionarySource out;
    out.name = toUtf8(env, name);
    out.fd = fd;
    out.offset = offset;
    out.length = length;
    out.path = toUtf8(env, path);
    return out;
}

// Слова для Kotlin: Object[] {String[] написания через \u001F, float[] оценки, int[] частоты, boolean[] свои}.
jobjectArray toJavaCandidates(JNIEnv* env, const std::vector<kb::Candidate>& candidates) {
    const auto n = static_cast<jsize>(candidates.size());
    std::vector<std::string> joined;
    std::vector<jfloat> scores;
    std::vector<jint> frequencies;
    std::vector<jboolean> own;
    for (const kb::Candidate& c : candidates) {
        std::string surfaces;
        for (size_t i = 0; i < c.surfaces.size(); ++i) {
            if (i) surfaces += '\x1F';
            surfaces += c.surfaces[i];
        }
        joined.push_back(std::move(surfaces));
        scores.push_back(c.score);
        frequencies.push_back(c.frequency);
        own.push_back(c.own ? JNI_TRUE : JNI_FALSE);
    }
    jobjectArray words = toJavaStrings(env, joined);
    jfloatArray scoreArray = env->NewFloatArray(n);
    env->SetFloatArrayRegion(scoreArray, 0, n, scores.data());
    jintArray frequencyArray = env->NewIntArray(n);
    env->SetIntArrayRegion(frequencyArray, 0, n, frequencies.data());
    jbooleanArray ownArray = env->NewBooleanArray(n);
    env->SetBooleanArrayRegion(ownArray, 0, n, own.data());
    jobjectArray out = env->NewObjectArray(4, env->FindClass("java/lang/Object"), nullptr);
    env->SetObjectArrayElement(out, 0, words);
    env->SetObjectArrayElement(out, 1, scoreArray);
    env->SetObjectArrayElement(out, 2, frequencyArray);
    env->SetObjectArrayElement(out, 3, ownArray);
    return out;
}

kb::PersonalWordIn personalWord(JNIEnv* env, jstring key, jstring surface, jint frequency, jboolean own) {
    kb::PersonalWordIn word;
    word.key = toUtf8(env, key);
    word.surface = toUtf8(env, surface);
    word.frequency = frequency;
    word.own = own == JNI_TRUE;
    return word;
}

}  // namespace

#define NATIVE(name) Java_net_sit30_keyboard_engine_NativeSwipe_##name

extern "C" {

JNIEXPORT jboolean JNICALL NATIVE(available)(JNIEnv*, jclass) {
    return JNI_TRUE;
}

JNIEXPORT jlong JNICALL NATIVE(create)(JNIEnv* env, jclass, jstring modelPath, jstring name, jint fd, jlong offset,
                                       jlong length, jstring path, jstring letters, jfloatArray x, jfloatArray y) {
    std::string error;
    auto created = kb::SwipeRecognizer::create(toUtf8(env, modelPath), source(env, name, fd, offset, length, path),
                                               keyCenters(env, letters, x, y), error);
    if (!created) {
        throwError(env, error);
        return 0;
    }
    return reinterpret_cast<jlong>(created.release());
}

JNIEXPORT void JNICALL NATIVE(destroy)(JNIEnv*, jclass, jlong handle) {
    delete recognizer(handle);
}

JNIEXPORT jstring JNICALL NATIVE(letters)(JNIEnv* env, jclass, jlong handle) {
    return toJava(env, recognizer(handle)->letters());
}

JNIEXPORT jint JNICALL NATIVE(dictionaryWordCount)(JNIEnv*, jclass, jlong handle) {
    return static_cast<jint>(recognizer(handle)->dictionaryWordCount());
}

JNIEXPORT void JNICALL NATIVE(setKeys)(JNIEnv* env, jclass, jlong handle, jstring letters, jfloatArray x, jfloatArray y) {
    std::string error;
    if (!recognizer(handle)->setKeys(keyCenters(env, letters, x, y), error)) throwError(env, error);
}

JNIEXPORT void JNICALL NATIVE(useDictionary)(JNIEnv* env, jclass, jlong handle, jstring name, jint fd, jlong offset,
                                             jlong length, jstring path, jstring letters, jfloatArray x, jfloatArray y) {
    std::string error;
    if (!recognizer(handle)->useDictionary(source(env, name, fd, offset, length, path), keyCenters(env, letters, x, y),
                                           error)) {
        throwError(env, error);
    }
}

JNIEXPORT void JNICALL NATIVE(setPersonalWords)(JNIEnv* env, jclass, jlong handle, jobjectArray keys,
                                                jobjectArray surfaces, jintArray frequencies, jbooleanArray own) {
    const std::vector<std::string> keyList = strings(env, keys);
    const std::vector<std::string> surfaceList = strings(env, surfaces);
    const jsize n = static_cast<jsize>(keyList.size());
    std::vector<jint> freq(static_cast<size_t>(n));
    std::vector<jboolean> ownFlags(static_cast<size_t>(n));
    if (n > 0) {
        env->GetIntArrayRegion(frequencies, 0, n, freq.data());
        env->GetBooleanArrayRegion(own, 0, n, ownFlags.data());
    }
    std::vector<kb::PersonalWordIn> words;
    words.reserve(static_cast<size_t>(n));
    for (jsize i = 0; i < n && static_cast<size_t>(i) < surfaceList.size(); ++i) {
        kb::PersonalWordIn word;
        word.key = keyList[static_cast<size_t>(i)];
        word.surface = surfaceList[static_cast<size_t>(i)];
        word.frequency = freq[static_cast<size_t>(i)];
        word.own = ownFlags[static_cast<size_t>(i)] == JNI_TRUE;
        words.push_back(std::move(word));
    }
    recognizer(handle)->setPersonalWords(words);
}

JNIEXPORT void JNICALL NATIVE(updatePersonalWord)(JNIEnv* env, jclass, jlong handle, jstring key, jstring surface,
                                                  jint frequency, jboolean own) {
    recognizer(handle)->updatePersonalWord(personalWord(env, key, surface, frequency, own));
}

JNIEXPORT void JNICALL NATIVE(removePersonalWord)(JNIEnv* env, jclass, jlong handle, jstring key) {
    recognizer(handle)->removePersonalWord(toUtf8(env, key));
}

JNIEXPORT jint JNICALL NATIVE(personalWordCount)(JNIEnv*, jclass, jlong handle) {
    return static_cast<jint>(recognizer(handle)->personalWordCount());
}

JNIEXPORT jobjectArray JNICALL NATIVE(dictionarySurfaces)(JNIEnv* env, jclass, jlong handle, jstring text, jstring name,
                                                          jint fd, jlong offset, jlong length, jstring path) {
    return toJavaStrings(env, recognizer(handle)->dictionarySurfaces(toUtf8(env, text),
                                                                     source(env, name, fd, offset, length, path)));
}

JNIEXPORT jobjectArray JNICALL NATIVE(recognize)(JNIEnv* env, jclass, jlong handle, jfloatArray x, jfloatArray y,
                                                 jfloatArray t, jint topK) {
    const std::vector<float> xs = floats(env, x), ys = floats(env, y), ts = floats(env, t);
    const size_t count = std::min(xs.size(), std::min(ys.size(), ts.size()));
    return toJavaCandidates(env, recognizer(handle)->recognize(xs.data(), ys.data(), ts.data(), count, topK));
}

JNIEXPORT jstring JNICALL NATIVE(pathForText)(JNIEnv* env, jclass, jlong handle, jstring text) {
    return toJava(env, recognizer(handle)->pathForText(toUtf8(env, text)));
}

JNIEXPORT jobjectArray JNICALL NATIVE(surfacesForText)(JNIEnv* env, jclass, jlong handle, jstring text) {
    return toJavaStrings(env, recognizer(handle)->surfacesForText(toUtf8(env, text)));
}

JNIEXPORT jobjectArray JNICALL NATIVE(completionsForPrefix)(JNIEnv* env, jclass, jlong handle, jstring prefix, jint limit) {
    return toJavaCandidates(env, recognizer(handle)->completionsForPrefix(toUtf8(env, prefix), limit));
}

JNIEXPORT jobjectArray JNICALL NATIVE(wordsForPaths)(JNIEnv* env, jclass, jlong handle, jobjectArray paths) {
    return toJavaCandidates(env, recognizer(handle)->wordsForPaths(strings(env, paths)));
}

JNIEXPORT jobjectArray JNICALL NATIVE(completionsForPaths)(JNIEnv* env, jclass, jlong handle, jobjectArray paths,
                                                           jint limit) {
    return toJavaCandidates(env, recognizer(handle)->completionsForPaths(strings(env, paths), limit));
}

JNIEXPORT void JNICALL NATIVE(lastTimings)(JNIEnv* env, jclass, jlong handle, jdoubleArray out) {
    const kb::SwipeRecognizer* r = recognizer(handle);
    const jdouble values[3] = {r->lastModelMs(), r->lastSearchMs(), r->lastTotalMs()};
    env->SetDoubleArrayRegion(out, 0, 3, values);
}

}  // extern "C"

#else  // без ExecuTorch: движок «не собран»

extern "C" JNIEXPORT jboolean JNICALL Java_net_sit30_keyboard_engine_NativeSwipe_available(JNIEnv*, jclass) {
    return JNI_FALSE;
}

#endif
