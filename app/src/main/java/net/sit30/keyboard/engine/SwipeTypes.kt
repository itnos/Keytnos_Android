package net.sit30.keyboard.engine

/**
 * Жест свайпа в координатах движка: x и y нормированы по трём буквенным рядам (0..1),
 * t - миллисекунды от первой точки. releaseTime - момент отпускания (SystemClock.uptimeMillis),
 * от него считается задержка до появления слова.
 */
class SwipeGesture(
    val x: FloatArray,
    val y: FloatArray,
    val t: FloatArray,
    val releaseTime: Long,
) {
    val size: Int get() = x.size
    val durationMs: Float get() = if (t.isEmpty()) 0f else t[t.size - 1]
}

/** Слово-кандидат для одного жеста (SwipeCandidate на iOS). */
data class SwipeCandidate(
    /** Написание, которое отдал движок: самое частое для этой буквенной формы. */
    val word: String,
    /** Все написания из словаря по убыванию частоты, первое равно word. Для «все» - «все», «всё». */
    val surfaces: List<String>,
    /** Итоговая оценка движка (больше - лучше), для журнала. */
    val score: Float,
    /** Частота слова, 0..255 (шкала AOSP): большая из общего и личного словарей. */
    val frequency: Int,
    /** Своё слово человека из «Моих слов» (фамилия, название, email): подсказки ставят его первым. */
    val own: Boolean,
)

/** Слово личного словаря (PersonalWord на iOS). */
data class PersonalWord(
    /** Слово строчными: по нему запись меняется и удаляется. */
    val key: String,
    /** Написание для подсказок: словарное или то, что человек сам подтвердил. */
    val surface: String,
    /** Частота 0..255 в шкале словаря, из счётчика употреблений (у своих слов 255). */
    val frequency: Int,
    /** Своё слово из «Моих слов» (добавил человек): в подсказках первым. */
    val own: Boolean,
)

/** Ответ движка на жест. Время - миллисекунды; releaseTime - из жеста. */
class SwipeResult(
    val gestureId: Int,
    val candidates: List<SwipeCandidate>,
    val modelMs: Double,
    val searchMs: Double,
    val engineMs: Double,
    val pointCount: Int,
    val durationMs: Float,
    val releaseTime: Long,
)

/**
 * Запрос подсказок к слову, набранному нажатиями (TypingRequest на iOS): text - слово как в поле,
 * touches - точки нажатий (0..1, по одной на букву), x, y, t - ломаная через них для движка.
 */
class TypingRequest(
    val id: Int,
    val text: String,
    val touchesX: FloatArray,
    val touchesY: FloatArray,
    val x: FloatArray,
    val y: FloatArray,
    val t: FloatArray,
)

/** Варианты к набранному слову: лучший первым, в написании словаря (регистр подгоняет TextInput). */
class TypingResult(val id: Int, val options: List<String>, val engineMs: Double)
