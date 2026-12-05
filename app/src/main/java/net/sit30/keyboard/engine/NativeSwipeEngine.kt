package net.sit30.keyboard.engine

import android.content.res.AssetManager
import java.text.Normalizer
import net.sit30.keyboard.layout.LetterCenters

/**
 * Движок FUTO Swipe через JNI (NativeSwipe): то же, что SwipeRecognizer на iOS.
 * Словари .trie лежат в ассетах без сжатия и отображаются в память прямо из APK, модель - файл
 * (ExecuTorch открывает её по пути, SwipeAssets копирует её из ассетов). Звать только с потока SwipeService.
 *
 * Текст уходит в движок в NFC (буква со знаком - одним символом): так же, как precomposedString на iOS,
 * «и» + знак краткой становится «й».
 */
internal class NativeSwipeEngine private constructor(
    private val assets: AssetManager,
    private var handle: Long,
    openedDictionary: String,
) : SwipeEngine {
    /** Словари, уже открытые движком: их место в APK второй раз не ищется. */
    private val opened = hashSetOf(openedDictionary)
    private val timings = DoubleArray(3)

    override val letters: String get() = NativeSwipe.letters(handle)
    override val dictionaryWordCount: Int get() = NativeSwipe.dictionaryWordCount(handle)

    override fun setKeys(centers: LetterCenters) {
        NativeSwipe.setKeys(handle, centers.letters, centers.x, centers.y)
    }

    override fun useDictionary(dictionaryName: String, centers: LetterCenters) {
        withDictionary(dictionaryName) { fd, offset, length ->
            NativeSwipe.useDictionary(handle, dictionaryName, fd, offset, length, null, centers.letters, centers.x, centers.y)
        }
    }

    override fun setPersonalWords(words: List<PersonalWord>) {
        NativeSwipe.setPersonalWords(
            handle,
            Array(words.size) { nfc(words[it].key) },
            Array(words.size) { nfc(words[it].surface) },
            IntArray(words.size) { words[it].frequency },
            BooleanArray(words.size) { words[it].own },
        )
    }

    override fun updatePersonalWord(word: PersonalWord) {
        NativeSwipe.updatePersonalWord(handle, nfc(word.key), nfc(word.surface), word.frequency, word.own)
    }

    override fun removePersonalWord(key: String) {
        NativeSwipe.removePersonalWord(handle, nfc(key))
    }

    override val personalWordCount: Int get() = NativeSwipe.personalWordCount(handle)

    override fun dictionarySpelling(text: String, dictionaryName: String): String? {
        val surfaces = withDictionary(dictionaryName) { fd, offset, length ->
            NativeSwipe.dictionarySurfaces(handle, nfc(text), dictionaryName, fd, offset, length, null)
        }
        if (surfaces.isEmpty()) return null
        // то же слово без учёта регистра («москва» -> «Москва»), иначе самое частое написание («еще» -> «ещё»)
        val lower = nfc(text).lowercase()
        return surfaces.firstOrNull { it.lowercase() == lower } ?: surfaces.first()
    }

    override fun recognize(x: FloatArray, y: FloatArray, t: FloatArray, topK: Int): List<SwipeCandidate> {
        val raw = NativeSwipe.recognize(handle, x, y, t, topK)
        NativeSwipe.lastTimings(handle, timings)
        return candidates(raw)
    }

    override fun pathForText(text: String): String = NativeSwipe.pathForText(handle, nfc(text))

    override fun surfacesForText(text: String): List<String> = NativeSwipe.surfacesForText(handle, nfc(text)).asList()

    override fun completions(prefix: String, limit: Int): List<SwipeCandidate> =
        candidates(NativeSwipe.completionsForPrefix(handle, nfc(prefix), limit))

    override fun wordsForPaths(paths: List<String>): List<SwipeCandidate> =
        candidates(NativeSwipe.wordsForPaths(handle, paths.toTypedArray()))

    override fun completionsForPaths(paths: List<String>, limit: Int): List<SwipeCandidate> =
        candidates(NativeSwipe.completionsForPaths(handle, paths.toTypedArray(), limit))

    override val lastModelMs: Double get() = timings[0]
    override val lastSearchMs: Double get() = timings[1]
    override val lastTotalMs: Double get() = timings[2]

    override fun close() {
        if (handle != 0L) {
            NativeSwipe.destroy(handle)
            handle = 0L
        }
    }

    /** Вызов с местом словаря в APK; уже открытый движком словарь - только по имени. */
    private inline fun <T> withDictionary(name: String, block: (fd: Int, offset: Long, length: Long) -> T): T {
        if (name in opened) return block(-1, 0L, 0L)
        val value = openAsset(assets, name) { fd, offset, length -> block(fd, offset, length) }
        opened.add(name)
        return value
    }

    companion object {
        /** Разделитель написаний одного слова в ответе моста. */
        private const val SURFACE_SEPARATOR = '\u001F'

        /** Открывает движок: модель - файл, словарь - ассет `<dictionaryName>.trie`. Ошибка - исключение. */
        fun open(assets: AssetManager, modelPath: String, dictionaryName: String, centers: LetterCenters): NativeSwipeEngine {
            val handle = openAsset(assets, dictionaryName) { fd, offset, length ->
                NativeSwipe.create(modelPath, dictionaryName, fd, offset, length, null, centers.letters, centers.x, centers.y)
            }
            return NativeSwipeEngine(assets, handle, dictionaryName)
        }

        /**
         * Место ассета `<name>.trie` в APK. Ассет лежит без сжатия (noCompress в app/build.gradle.kts), иначе
         * openFd бросит исключение. Дескриптор закрывается после вызова: отображение в памяти остаётся.
         */
        private inline fun <T> openAsset(assets: AssetManager, name: String, block: (fd: Int, offset: Long, length: Long) -> T): T =
            assets.openFd("$name.trie").use { file ->
                block(file.parcelFileDescriptor.fd, file.startOffset, file.length)
            }

        private fun nfc(text: String): String = Normalizer.normalize(text, Normalizer.Form.NFC)

        /** Слова из ответа моста (Object[4]: написания через \u001F, оценки, частоты, свои слова). */
        @Suppress("UNCHECKED_CAST")
        private fun candidates(raw: Array<Any>): List<SwipeCandidate> {
            val words = raw[0] as Array<String>
            val scores = raw[1] as FloatArray
            val frequencies = raw[2] as IntArray
            val own = raw[3] as BooleanArray
            return List(words.size) { i ->
                val surfaces = words[i].split(SURFACE_SEPARATOR)
                SwipeCandidate(surfaces.first(), surfaces, scores[i], frequencies[i], own[i])
            }
        }
    }
}
