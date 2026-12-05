package net.sit30.keyboard.engine

import android.graphics.PointF
import kotlin.math.ceil
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import net.sit30.keyboard.layout.LetterCenters

/**
 * Подсказки к слову, набранному нажатиями (TypingSuggester на iOS, поведение и веса те же).
 *
 * Откуда берутся варианты:
 * - движок FUTO, тот же, что у свайпа: точки нажатий соединяются в ломаную и распознаются как жест;
 * - слова словаря на одну правку от набранного: пропущенная или лишняя буква, переставленные соседние,
 *   соседняя клавиша вместо нужной. Так находятся слова, которых движок не видит: при переставленных
 *   буквах («пирвет») путь пальца идёт не туда;
 * - дописывание: слова словаря, которые начинаются с набранного (движок всегда ищет целое слово),
 *   и с начал на одну правку от набранного («спсиб» -> «спасиб…» -> «спасибо»).
 *
 * Цена варианта (меньше - лучше), все части в одних единицах:
 * - ошибки набора: не та буква - по точке касания: 0,5 · (d² до нужной клавиши - d² до нажатой), d в ширинах
 *   клавиши, от 0,15 до 1,2; пропущенная или лишняя буква 0,8 (повтор той же буквы 0,4), переставленные соседние 0,6;
 * - недописанный хвост: первая буква 0,4, следующие по 0,15;
 * - редкость слова по частоте словаря AOSP (0..255): (255 - частота) · 0,01;
 * - дописывание от начала с опечаткой: ещё 0,1;
 * - у вариантов движка ещё место в его списке: 0,15 за место.
 * Набранное слово, если оно есть в словаре, получает скидку 1,0. Свои слова из «Моих слов» - вне общей цены:
 * начало набрано (не больше одной опечатки) - они первыми.
 * Считается на потоке SwipeService, как и сам движок.
 */
object TypingSuggester {
    /** Сколько вариантов показывает строка подсказок. */
    const val LIMIT = 3

    /** Вариантов движка для набранного слова больше: часть отсеет пересортировка по близости к набранному. */
    const val ENGINE_TOP_K = 8

    /** Слов на дописывание берётся больше, чем покажем: короткие продолжения выигрывают у частых длинных. */
    const val COMPLETION_LIMIT = 8

    /** Слов на каждое начало с опечаткой («спсиб» -> «спасибо»), от трёх букв. */
    const val FUZZY_COMPLETION_LIMIT = 3

    const val ENGINE_RANK_COST = 0.15f

    /** Дописывание от начала с опечаткой: и ошибка, и недописанное слово сразу - реже. */
    const val FUZZY_COMPLETION_COST = 0.1f

    /** Вес редкости слова на единицу частоты AOSP. */
    const val RARITY_WEIGHT = 0.01f
    const val OWN_WORD_BONUS = 1.0f

    /** Свои слова из «Моих слов» идут раньше любых других: скидка больше всех остальных частей цены. */
    const val OWN_WORD_PRIORITY = 3.0f

    /** Недописанный хвост своего слова почти бесплатен: человек сам добавил его, чтобы не набирать целиком. */
    const val OWN_TAIL_WEIGHT = 0.1f

    /** Клавиши ближе этого (в ширинах клавиши) - соседние: по ряду, над, под и наискосок. */
    const val NEIGHBOR_DISTANCE = 1.9f

    /**
     * Ломаная через точки нажатий (0..1) для движка: 900 pt/с, точка каждые 1000/60 мс - как на стенде iOS.
     * width, height - размер области букв в dp (на iOS - в pt, те же величины).
     */
    fun gesture(points: List<PointF>, width: Float, height: Float): Triple<FloatArray, FloatArray, FloatArray> {
        if (points.isEmpty()) return Triple(FloatArray(0), FloatArray(0), FloatArray(0))
        val speed = 900f
        val step = 1000f / 60f
        val xs = arrayListOf(points[0].x)
        val ys = arrayListOf(points[0].y)
        val ts = arrayListOf(0f)
        var time = 0f
        for (i in 1 until points.size) {
            val a = points[i - 1]
            val b = points[i]
            val length = hypot((b.x - a.x) * width, (b.y - a.y) * height)
            val steps = max(2, ceil(length / speed * 1000f / step).toInt())
            for (s in 1..steps) {
                val f = s.toFloat() / steps
                xs.add(a.x + (b.x - a.x) * f)
                ys.add(a.y + (b.y - a.y) * f)
                time += step
                ts.add(time)
            }
        }
        return Triple(xs.toFloatArray(), ys.toFloatArray(), ts.toFloatArray())
    }

    /**
     * Варианты к набранному слову, лучший первым, в написании словаря (регистр подгоняет TextInput).
     * keyScaleX, keyScaleY - во сколько ширин клавиши помещаются 0..1 по x и по y. Поток движка.
     */
    fun suggest(engine: SwipeEngine, request: TypingRequest, centers: LetterCenters?, keyScaleX: Float, keyScaleY: Float): List<String> {
        val typedPath = engine.pathForText(request.text)
        if (typedPath.isEmpty()) return emptyList()
        val keys = keyPositions(centers, keyScaleX, keyScaleY)
        val engineWords = if (request.x.size >= 2) engine.recognize(request.x, request.y, request.t, ENGINE_TOP_K) else emptyList()
        val edits = edits(typedPath, keys)
        // недописанное слово с опечаткой: «спсиб» -> начало «спасиб» -> «спасибо»
        val fuzzy = if (typedPath.length >= 3) engine.completionsForPaths(edits, FUZZY_COMPLETION_LIMIT) else emptyList()
        val touches = List(min(request.touchesX.size, request.touchesY.size)) {
            PointF(request.touchesX[it] * keyScaleX, request.touchesY[it] * keyScaleY)
        }
        return rank(
            typed = request.text,
            typedPath = typedPath,
            own = engine.wordsForPaths(listOf(typedPath)).firstOrNull(),
            corrections = engine.wordsForPaths(edits),
            engine = engineWords,
            completions = engine.completions(request.text, COMPLETION_LIMIT),
            fuzzyCompletions = fuzzy,
            path = { engine.pathForText(it) },
            touches = touches,
            keys = keys,
        ).map { it.text }
    }

    /** Центры клавиш в ширинах клавиши (буква -> точка). */
    fun keyPositions(centers: LetterCenters?, keyScaleX: Float, keyScaleY: Float): Map<Char, PointF> {
        if (centers == null) return emptyMap()
        val out = LinkedHashMap<Char, PointF>()
        centers.letters.forEachIndexed { i, c ->
            if (c !in out && i < centers.x.size && i < centers.y.size) out[c] = PointF(centers.x[i] * keyScaleX, centers.y[i] * keyScaleY)
        }
        return out
    }

    /** Буквенные формы на одну правку от набранного - их ищут в словаре (SwipeEngine.wordsForPaths). */
    fun edits(typed: String, keys: Map<Char, PointF>): List<String> {
        if (typed.length < 2) return emptyList()
        val letters = keys.keys.toList()
        val out = LinkedHashSet<String>()
        val chars = typed.toCharArray()
        for (i in chars.indices) {
            out.add(typed.removeRange(i, i + 1))                      // лишняя буква
            if (i + 1 < chars.size && chars[i] != chars[i + 1]) {
                val swapped = chars.copyOf()
                swapped[i] = chars[i + 1]
                swapped[i + 1] = chars[i]
                out.add(String(swapped))                              // переставленные соседние
            }
            val p = keys[chars[i]] ?: continue
            for (c in letters) {
                if (c == chars[i]) continue
                val q = keys[c] ?: continue
                if (hypot(p.x - q.x, p.y - q.y) >= NEIGHBOR_DISTANCE) continue
                val near = chars.copyOf()
                near[i] = c
                out.add(String(near))                                 // соседняя клавиша
            }
        }
        for (i in 0..chars.size) {
            for (c in letters) out.add(typed.substring(0, i) + c + typed.substring(i))  // пропущенная буква
        }
        out.remove(typed)
        return out.toList()
    }

    /** Вариант с ценой (меньше - лучше). */
    class Scored(val text: String, val cost: Float)

    /**
     * Варианты по порядку, лучший первым, с ценой. typed - как набрано, typedPath - его буквенная форма
     * (SwipeEngine.pathForText), own - само набранное слово, если оно есть в словаре. keys - центры клавиш
     * в ширинах клавиши, touches - точки касаний по буквам typedPath в тех же единицах (не совпало число -
     * берутся центры клавиш).
     */
    fun rank(
        typed: String, typedPath: String, own: SwipeCandidate?, corrections: List<SwipeCandidate>,
        engine: List<SwipeCandidate>, completions: List<SwipeCandidate>, fuzzyCompletions: List<SwipeCandidate>,
        path: (String) -> String, touches: List<PointF>, keys: Map<Char, PointF>,
    ): List<Scored> {
        val typedLetters = typedPath
        val points = if (touches.size == typedLetters.length) touches else typedLetters.map { keys[it] ?: PointF(0f, 0f) }
        val maxError = maxError(typedLetters.length)
        val typedLower = typed.lowercase()
        val scored = ArrayList<Scored>()
        // само набранное слово и другие его написания: «все» -> «всё», «еще» -> «ещё», «москва» -> «Москва»
        if (own != null) {
            // набрано своё слово из «Моих слов» целиком - оно первым, как и при дописывании
            val base = if (own.own) -OWN_WORD_PRIORITY else rarity(own.frequency) - OWN_WORD_BONUS
            own.surfaces.forEachIndexed { i, surface ->
                val exact = surface.lowercase() == typedLower
                scored.add(Scored(surface, base + (if (exact) 0f else 0.05f) + i * 0.01f))
            }
        }
        fun add(candidate: SwipeCandidate, penalty: Float) {
            val m = match(typedLetters, path(candidate.word), points, keys)
            if (candidate.own) {
                // своё слово из «Моих слов» - первым, если набранное - его начало; длинный хвост почти не мешает:
                // «вкон» -> «ВКонтакте». С опечаткой (не больше одной) - только если набранное само не слово
                val allowed = m.error == 0f || (own == null && m.error <= min(maxError, 1.0f))
                if (typedLetters.length < 2 || !allowed) return
                scored.add(Scored(candidate.word, m.error + m.tail * OWN_TAIL_WEIGHT - OWN_WORD_PRIORITY))
                return
            }
            if (m.error > maxError) return
            scored.add(Scored(candidate.word, m.error + m.tail + rarity(candidate.frequency) + penalty))
        }
        corrections.forEach { add(it, 0f) }
        completions.forEach { add(it, 0f) }
        fuzzyCompletions.forEach { add(it, FUZZY_COMPLETION_COST) }
        engine.forEachIndexed { i, candidate -> add(candidate, i * ENGINE_RANK_COST) }
        // равная цена - порядок добавления
        val ordered = scored.withIndex().sortedWith(compareBy({ it.value.cost }, { it.index })).map { it.value }
        val out = ArrayList<Scored>()
        for (item in ordered) {
            val lower = item.text.lowercase()
            if (out.any { it.text.lowercase() == lower }) continue
            out.add(item)
            if (out.size == LIMIT) break
        }
        return out
    }

    /** Редкость слова: 0 у самых частых, около 2,5 у самых редких. */
    fun rarity(frequency: Int): Float = (255 - frequency.coerceIn(0, 255)) * RARITY_WEIGHT

    /** Сопоставление набранного со словом: опечатки и недописанный хвост. */
    class Match(val error: Float, val tail: Float)

    /**
     * error - опечатки (исправленное расстояние Дамерау-Левенштейна с ценой ошибок нажатия), tail - буквы слова
     * после набранного (слово ещё не дописано). Из всех способов разбить слово на «набранное с опечатками»
     * и «хвост» берётся самый дешёвый.
     */
    fun match(typed: String, word: String, touches: List<PointF>, keys: Map<Char, PointF>): Match {
        val n = typed.length
        val m = word.length
        if (n == 0) return Match(0f, tailCost(m))
        if (m == 0) return Match(n.toFloat(), 0f)
        val d = Array(n + 1) { FloatArray(m + 1) }
        for (i in 1..n) d[i][0] = d[i - 1][0] + extraCost(typed, i)
        for (j in 1..m) d[0][j] = d[0][j - 1] + missingCost(word, j)
        for (i in 1..n) {
            for (j in 1..m) {
                var best = d[i - 1][j - 1] + substitutionCost(typed[i - 1], word[j - 1], touches[i - 1], keys)
                best = min(best, d[i - 1][j] + extraCost(typed, i))
                best = min(best, d[i][j - 1] + missingCost(word, j))
                if (i > 1 && j > 1 && typed[i - 1] == word[j - 2] && typed[i - 2] == word[j - 1] && typed[i - 1] != typed[i - 2]) {
                    best = min(best, d[i - 2][j - 2] + 0.6f)  // переставлены соседние буквы: «пирвет»
                }
                d[i][j] = best
            }
        }
        var error = d[n][m]
        var tail = 0f
        for (j in 0 until m) {
            if (d[n][j] + tailCost(m - j) < error + tail) {
                error = d[n][j]
                tail = tailCost(m - j)
            }
        }
        return Match(error, tail)
    }

    /** Недописанные буквы: первая дороже, следующие дешевле. */
    private fun tailCost(count: Int): Float = if (count == 0) 0f else 0.4f + 0.15f * (count - 1)

    /** Предел опечаток: чем длиннее слово, тем больше ошибок в нём можно простить. */
    private fun maxError(n: Int): Float = when {
        n <= 2 -> 0.5f
        n == 3 -> 1.0f
        n <= 5 -> 1.5f
        n <= 8 -> 2.0f
        else -> 2.5f
    }

    /** Лишняя буква в набранном; повтор той же буквы («приввет») - мелкая ошибка. */
    private fun extraCost(typed: String, i: Int): Float = if (i > 1 && typed[i - 1] == typed[i - 2]) 0.4f else 0.8f

    /** Пропущенная буква; пропущенный повтор («клас» вместо «класс») - мелкая ошибка. */
    private fun missingCost(word: String, j: Int): Float = if (j > 1 && word[j - 1] == word[j - 2]) 0.4f else 0.8f

    /**
     * Нажата буква a там, где по слову нужна b: чем ближе касание к клавише b (по сравнению с клавишей a),
     * тем мельче ошибка. Касание у края клавиши в сторону b стоит дешевле точного нажатия в центр a.
     */
    private fun substitutionCost(a: Char, b: Char, touch: PointF, keys: Map<Char, PointF>): Float {
        if (a == b) return 0f
        val pressed = keys[a] ?: return 1.2f
        val wanted = keys[b] ?: return 1.2f
        val cost = 0.5f * (squared(touch, wanted) - squared(touch, pressed))
        return cost.coerceIn(0.15f, 1.2f)
    }

    private fun squared(a: PointF, b: PointF): Float {
        val dx = a.x - b.x
        val dy = a.y - b.y
        return dx * dx + dy * dy
    }
}
