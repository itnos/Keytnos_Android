// Мост JNI голосового ввода: tinyasr (C API, ThirdParty/TinyASR/include/tinyasr.h) для net.sit30.keyboard.voice.NativeVoice.
// tinyasr не потокобезопасен: Kotlin зовёт всё с одного потока движка голоса (VoiceEngine), закреплённого за большими
// ядрами. Ответы tinyasr - UTF-8 JSON; наружу они уходят байтами (строку делает Kotlin), чтобы не зависеть
// от «модифицированного UTF-8» JNI. Без библиотеки (fetch.sh не запускали) мост отвечает «tinyasr не собран».
#include <jni.h>

#include <cerrno>
#include <cstdio>
#include <cstring>
#include <ctime>
#include <string>
#include <vector>

#include <fcntl.h>
#include <sched.h>
#include <sys/mman.h>
#include <sys/stat.h>
#include <unistd.h>

#ifdef KEYTNOS_HAS_TINYASR
#include "tinyasr.h"
#endif

namespace {

void throwState(JNIEnv *env, const std::string &message) {
    jclass type = env->FindClass("java/lang/IllegalStateException");
    if (type != nullptr) env->ThrowNew(type, message.c_str());
}

std::string utf8(JNIEnv *env, jstring value) {
    if (value == nullptr) return {};
    const char *chars = env->GetStringUTFChars(value, nullptr);
    std::string result = chars != nullptr ? chars : "";
    if (chars != nullptr) env->ReleaseStringUTFChars(value, chars);
    return result;
}

/** Ответ tinyasr байтами; пустой список событий («[]») и NULL - null. */
jbyteArray bytes(JNIEnv *env, const char *json) {
    if (json == nullptr) return nullptr;
    size_t length = strlen(json);
    if (length == 0 || strcmp(json, "[]") == 0) return nullptr;
    jbyteArray array = env->NewByteArray(static_cast<jsize>(length));
    if (array == nullptr) return nullptr;
    env->SetByteArrayRegion(array, 0, static_cast<jsize>(length), reinterpret_cast<const jbyte *>(json));
    return array;
}

#ifdef KEYTNOS_HAS_TINYASR
/** Часы для tinyasr: монотонные секунды. */
double monotonicSeconds() {
    timespec now{};
    clock_gettime(CLOCK_MONOTONIC, &now);
    return static_cast<double>(now.tv_sec) + static_cast<double>(now.tv_nsec) / 1e9;
}

/** Файл модели только для чтения через mmap: tinyasr копирует его к себе, после загрузки отображение снимается. */
class MappedFile {
public:
    bool open(const std::string &path, std::string &error) {
        int fd = ::open(path.c_str(), O_RDONLY | O_CLOEXEC);
        if (fd < 0) {
            error = path + ": " + strerror(errno);
            return false;
        }
        struct stat info{};
        if (fstat(fd, &info) != 0 || info.st_size <= 0) {
            error = path + ": пустой файл";
            close(fd);
            return false;
        }
        size_ = static_cast<size_t>(info.st_size);
        data_ = mmap(nullptr, size_, PROT_READ, MAP_PRIVATE, fd, 0);
        close(fd);
        if (data_ == MAP_FAILED) {
            error = path + ": mmap " + strerror(errno);
            data_ = nullptr;
            return false;
        }
        madvise(data_, size_, MADV_SEQUENTIAL);
        return true;
    }

    ~MappedFile() {
        if (data_ != nullptr) munmap(data_, size_);
    }

    const uint8_t *data() const { return static_cast<const uint8_t *>(data_); }
    size_t size() const { return size_; }

private:
    void *data_ = nullptr;
    size_t size_ = 0;
};
#endif

}  // namespace

extern "C" {

JNIEXPORT jboolean JNICALL
Java_net_sit30_keyboard_voice_NativeVoice_available(JNIEnv *, jclass) {
#ifdef KEYTNOS_HAS_TINYASR
    return JNI_TRUE;
#else
    return JNI_FALSE;
#endif
}

/**
 * Закрепить вызывающий поток за большими ядрами (cpu_capacity не меньше 90% самого быстрого), как советует
 * tinyasr.h для Android: потоки, которые tinyasr заводит для больших шагов, наследуют это закрепление.
 * Ответ - сколько таких ядер (0 - ёмкость ядер неизвестна, поток не закреплён).
 */
JNIEXPORT jint JNICALL
Java_net_sit30_keyboard_voice_NativeVoice_pinToBigCores(JNIEnv *, jclass) {
    std::vector<int> capacity;
    int largest = 0;
    for (int cpu = 0; cpu < CPU_SETSIZE; cpu++) {
        char path[96];
        snprintf(path, sizeof path, "/sys/devices/system/cpu/cpu%d/cpu_capacity", cpu);
        FILE *file = fopen(path, "r");
        if (file == nullptr) break;
        int value = 0;
        if (fscanf(file, "%d", &value) != 1) value = 0;
        fclose(file);
        capacity.push_back(value);
        if (value > largest) largest = value;
    }
    if (largest <= 0) return 0;
    cpu_set_t set;
    CPU_ZERO(&set);
    int big = 0;
    for (size_t cpu = 0; cpu < capacity.size(); cpu++) {
        if (capacity[cpu] * 10 >= largest * 9) {
            CPU_SET(static_cast<int>(cpu), &set);
            big++;
        }
    }
    if (big == 0 || sched_setaffinity(0, sizeof set, &set) != 0) return 0;
    return big;
}

/** Загрузить модели из файлов (распознавание .tzf и silero_vad.onnx). Ответ - указатель; ошибка - исключение. */
JNIEXPORT jlong JNICALL
Java_net_sit30_keyboard_voice_NativeVoice_load(JNIEnv *env, jclass, jstring asrPath, jstring vadPath) {
#ifdef KEYTNOS_HAS_TINYASR
    std::string error;
    MappedFile asr, vad;
    if (!asr.open(utf8(env, asrPath), error) || !vad.open(utf8(env, vadPath), error)) {
        throwState(env, error);
        return 0;
    }
    char reason[512] = {0};
    tinyasr_models *models = tinyasr_load(asr.data(), asr.size(), vad.data(), vad.size(), reason, sizeof reason);
    if (models == nullptr) {
        throwState(env, reason[0] != 0 ? std::string(reason) : std::string("tinyasr_load: нет ответа"));
        return 0;
    }
    return reinterpret_cast<jlong>(models);
#else
    (void) asrPath;
    (void) vadPath;
    throwState(env, "tinyasr не собран: ThirdParty/TinyASR/fetch.sh");
    return 0;
#endif
}

JNIEXPORT void JNICALL
Java_net_sit30_keyboard_voice_NativeVoice_setThreads(JNIEnv *, jclass, jlong models, jint threads) {
#ifdef KEYTNOS_HAS_TINYASR
    tinyasr_set_threads(reinterpret_cast<tinyasr_models *>(models), static_cast<uint32_t>(threads > 0 ? threads : 1));
#else
    (void) models;
    (void) threads;
#endif
}

JNIEXPORT void JNICALL
Java_net_sit30_keyboard_voice_NativeVoice_free(JNIEnv *, jclass, jlong models) {
#ifdef KEYTNOS_HAS_TINYASR
    tinyasr_free(reinterpret_cast<tinyasr_models *>(models));
#else
    (void) models;
#endif
}

/** Сеанс живого звука на одном языке («ru», «en»); beam 0 - по умолчанию (4). 0 - сеанс не создан. */
JNIEXPORT jlong JNICALL
Java_net_sit30_keyboard_voice_NativeVoice_sessionNew(JNIEnv *env, jclass, jlong models, jstring language, jint beam) {
#ifdef KEYTNOS_HAS_TINYASR
    std::string code = utf8(env, language);
    tinyasr_session *session = tinyasr_session_new(reinterpret_cast<tinyasr_models *>(models), code.c_str(), code.c_str(),
                                                   monotonicSeconds, static_cast<uint32_t>(beam > 0 ? beam : 0), 0);
    return reinterpret_cast<jlong>(session);
#else
    (void) env;
    (void) models;
    (void) language;
    (void) beam;
    return 0;
#endif
}

/** Кусок звука 16 кГц, моно, -1..1. Ответ - JSON событий байтами или null. */
JNIEXPORT jbyteArray JNICALL
Java_net_sit30_keyboard_voice_NativeVoice_sessionPush(JNIEnv *env, jclass, jlong session, jfloatArray pcm, jint count) {
#ifdef KEYTNOS_HAS_TINYASR
    if (session == 0 || pcm == nullptr || count <= 0) return nullptr;
    thread_local std::vector<float> buffer;
    buffer.resize(static_cast<size_t>(count));
    env->GetFloatArrayRegion(pcm, 0, count, buffer.data());
    return bytes(env, tinyasr_session_push(reinterpret_cast<tinyasr_session *>(session), buffer.data(), buffer.size()));
#else
    (void) env;
    (void) session;
    (void) pcm;
    (void) count;
    return nullptr;
#endif
}

/** Конец звука: tinyasr доразбирает остаток и отдаёт последние слова. */
JNIEXPORT jbyteArray JNICALL
Java_net_sit30_keyboard_voice_NativeVoice_sessionFinish(JNIEnv *env, jclass, jlong session) {
#ifdef KEYTNOS_HAS_TINYASR
    if (session == 0) return nullptr;
    return bytes(env, tinyasr_session_finish(reinterpret_cast<tinyasr_session *>(session)));
#else
    (void) env;
    (void) session;
    return nullptr;
#endif
}

JNIEXPORT void JNICALL
Java_net_sit30_keyboard_voice_NativeVoice_sessionFree(JNIEnv *, jclass, jlong session) {
#ifdef KEYTNOS_HAS_TINYASR
    tinyasr_session_free(reinterpret_cast<tinyasr_session *>(session));
#else
    (void) session;
#endif
}

}  // extern "C"
