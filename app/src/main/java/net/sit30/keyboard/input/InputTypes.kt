package net.sit30.keyboard.input

import android.graphics.PointF

/** Состояние Shift: выключен, на одну букву, Caps Lock. */
enum class ShiftState { OFF, ON, LOCKED }

/** Одно место в строке подсказок. */
data class Suggestion(
    val text: String,
    /** Набранное как есть, без исправления: показывается в кавычках. */
    val quoted: Boolean = false,
    /** Слово уже стоит в тексте (слово свайпа): выделено, нажатие на него ничего не делает. */
    val isCurrent: Boolean = false,
)

/**
 * Слово, набранное нажатиями, для подсказок: текст как в поле и точки нажатий (0..1, как у свайпа).
 * null вместо точки - буква стояла в поле раньше, контроллер подставит центр её клавиши.
 */
class TypedWordRequest(val id: Int, val text: String, val points: List<PointF?>)

/** Законченное слово для личной базы (CommittedWord на iOS). */
data class CommittedWord(
    val text: String,
    /** Регистр человека, а не начала предложения: «Москва» посреди фразы - да, «Привет» в начале - нет. */
    val explicitCase: Boolean,
    /** Человек сам выбрал своё написание (нажал слово в кавычках). */
    val confirmed: Boolean,
)
