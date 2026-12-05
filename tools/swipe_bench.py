#!/usr/bin/env python3
"""Свайп в эмуляторе для проверок и замеров: рисует жесты по центрам клавиш клавиатуры Keytnos
командами `adb shell input motionevent` и собирает из журнала (тег KeytnosSwipe) слова движка и задержки.

Перед запуском клавиатура Keytnos открыта в поле (например «Проверка» в приложении) на нужном языке.
Каждое слово - отдельный жест: точки идут по центрам букв с разбросом (--jitter, в ширинах клавиши),
между буквами - через каждые --step пикселей. Слово из одной буквы («у», «и») набирается нажатием и в замеры
не входит. После жеста средство читает из журнала его задержку и слова движка. Одна команда `input motionevent` в общем `adb shell`
занимает около 12 мс, поэтому жест из 30-50 точек длится 0,4-0,6 с, как живой свайп.
Слова движка пишутся в журнал только в отладочной сборке (SwipeStats).

Запуск:
  python3 tools/swipe_bench.py -s emulator-5560 привет клавиатура
  python3 tools/swipe_bench.py -s emulator-5560 --phrases            # фразы для сравнения с iOS
  python3 tools/swipe_bench.py -s emulator-5560 --lang en hello world
Геометрия по умолчанию - Pixel_9a (1080×2424, 420 dpi, книжная): центр верхнего ряда букв y = 1802.
"""

from __future__ import annotations

import argparse
import random
import re
import statistics
import subprocess
import sys
import time

# Фразы для сравнения с iOS и FUTO
PHRASES = [
    "привет как дела", "спасибо большое за помощь", "завтра встретимся вечером у метро",
    "я уже еду минут через десять", "купи пожалуйста молоко и хлеб", "давай созвонимся после обеда",
    "это очень интересное предложение", "сегодня хорошая погода", "напиши мне когда освободишься",
    "объявление висит в подъезде",
]

# Буквенные ряды и ширина Shift/«стереть» - как KeyboardLanguage.letterRows в layout/KeyboardLayout.kt
LAYOUTS = {
    "ru": (["йцукенгшщзх", "фывапролджэ", "ячсмитьбю"], 11, 1.0),
    "en": (["qwertyuiop", "asdfghjkl", "zxcvbnm"], 10, 1.5),
}
# Букв нет на основной раскладке: в свайпе их заменяют соседние формы
FOLD = {"ё": "е", "ъ": "ь"}


def key_centers(lang: str, width: float, density: float, top: float) -> tuple[dict[str, tuple[float, float]], float]:
    """Центры буквенных клавиш в пикселях экрана и ширина клавиши (как KeyboardGeometry)."""
    rows, units, function = LAYOUTS[lang]
    inset = 3 * density
    unit = (width - 2 * inset) / units
    row_height = 54 * density
    centers = {}
    for r, letters in enumerate(rows):
        row_width = len(letters) + (2 * function if r == 2 else 0)
        x = inset + (units - row_width) / 2 * unit + (function * unit if r == 2 else 0)
        for i, ch in enumerate(letters):
            centers[ch] = (x + (i + 0.5) * unit, top + r * row_height)
    return centers, unit


def gesture_points(word: str, centers, unit: float, jitter: float, step: float, rng: random.Random):
    """Точки жеста для слова: центры букв с разбросом, между ними - через step пикселей."""
    letters = [FOLD.get(c, c) for c in word.lower() if FOLD.get(c, c) in centers]
    targets = []
    for c in letters:
        if targets and targets[-1][0] == c:
            continue  # двойная буква - палец остаётся на клавише
        x, y = centers[c]
        dx = max(-0.4, min(0.4, rng.gauss(0, jitter))) * unit
        dy = max(-0.4, min(0.4, rng.gauss(0, jitter))) * unit
        targets.append((c, x + dx, y + dy))
    points = [(targets[0][1], targets[0][2])] if targets else []
    for (_, x0, y0), (_, x1, y1) in zip(targets, targets[1:]):
        n = max(2, int(((x1 - x0) ** 2 + (y1 - y0) ** 2) ** 0.5 / step))
        for k in range(1, n + 1):
            points.append((x0 + (x1 - x0) * k / n, y0 + (y1 - y0) * k / n))
    if len(points) == 1:  # слово из одной буквы: короткий штрих на месте
        x, y = points[0]
        points.append((x + unit * 0.3, y))
    return points


def adb(serial: str, *args: str, check: bool = True) -> str:
    out = subprocess.run(["adb", "-s", serial, *args], capture_output=True, text=True)
    if check and out.returncode != 0:
        raise SystemExit(f"adb {' '.join(args[:2])}: {out.stderr.strip()}")
    return out.stdout


def dismiss_anr(serial: str, wait_button: tuple[float, float]) -> bool:
    """Окно «… isn't responding» перехватывает жесты (на перегруженном Mac эмулятор выдаёт его то и дело):
    если оно в фокусе - нажать «Wait» (а не «Close app»)."""
    focus = adb(serial, "shell", "dumpsys window | grep mCurrentFocus", check=False)
    if "Not Responding" not in focus:
        return False
    adb(serial, "shell", f"input tap {wait_button[0]:.0f} {wait_button[1]:.0f}", check=False)
    time.sleep(1.0)
    return True


def swipe(serial: str, points) -> None:
    (x0, y0), *rest = points
    commands = [f"input motionevent DOWN {x0:.0f} {y0:.0f}"]
    commands += [f"input motionevent MOVE {x:.0f} {y:.0f}" for x, y in rest]
    xe, ye = rest[-1]
    commands.append(f"input motionevent UP {xe:.0f} {ye:.0f}")
    adb(serial, "shell", "; ".join(commands))


LATENCY_RE = re.compile(r"жест #(\d+): до слова (\d+) мс \(движок ([\d.,]+): модель ([\d.,]+), поиск ([\d.,]+)\), точек (\d+)")
WORDS_RE = re.compile(r"жест #(\d+): \[(.*)\]")


def number(text: str) -> float:
    return float(text.replace(",", "."))


def main() -> None:
    ap = argparse.ArgumentParser(description="Свайп в эмуляторе: точность и задержки")
    ap.add_argument("words", nargs="*", help="слова для жестов (или --phrases)")
    ap.add_argument("-s", "--serial", default="emulator-5560")
    ap.add_argument("--lang", choices=sorted(LAYOUTS), default="ru")
    ap.add_argument("--phrases", action="store_true", help="фразы для сравнения с iOS и FUTO")
    ap.add_argument("--repeat", type=int, default=1, help="сколько раз повторить весь набор")
    ap.add_argument("--jitter", type=float, default=0.12, help="разброс точек у букв, ширин клавиши (σ)")
    ap.add_argument("--step", type=float, default=30, help="шаг точек жеста, пиксели")
    ap.add_argument("--pause", type=float, default=0.5, help="пауза после жеста, с")
    ap.add_argument("--seed", type=int, default=1)
    ap.add_argument("--width", type=float, default=1080)
    ap.add_argument("--density", type=float, default=2.625)
    ap.add_argument("--top", type=float, default=1802, help="y центра верхнего ряда букв, пиксели")
    ap.add_argument("--dismiss-anr", action="store_true",
                    help="перед каждым жестом убирать окно «isn't responding» кнопкой Wait (Pixel_9a: 330, 1411)")
    args = ap.parse_args()

    words = list(args.words)
    if args.phrases:
        words += [w for phrase in PHRASES for w in phrase.split()]
    if not words:
        ap.error("нет слов: перечислите их или добавьте --phrases")
    words *= args.repeat

    centers, unit = key_centers(args.lang, args.width, args.density, args.top)
    rng = random.Random(args.seed)
    started = time.time()
    results = []  # (слово, задержка, движок, кандидаты); задержка None - жест не дошёл до движка
    for word in words:
        if args.dismiss_anr and dismiss_anr(args.serial, (330, 1411)):
            print("убрано окно «isn't responding»", file=sys.stderr)
        letters = [FOLD.get(c, c) for c in word.lower() if FOLD.get(c, c) in centers]
        if not letters:
            print(f"{word}: нет букв на раскладке {args.lang}", file=sys.stderr)
            continue
        if len(letters) == 1:
            # слово из одной буквы набирают нажатием, как человек: в замеры свайпа оно не идёт
            x, y = centers[letters[0]]
            adb(args.serial, "shell", f"input tap {x:.0f} {y:.0f}")
            time.sleep(args.pause)
            continue
        # журнал этого жеста читается с этого момента (logcat -c на занятом эмуляторе может зависнуть)
        since = adb(args.serial, "shell", "date '+%m-%d %H:%M:%S.000'").strip()
        swipe(args.serial, gesture_points(word, centers, unit, args.jitter, args.step, rng))
        time.sleep(args.pause)
        latency = engine = None
        found = []
        for _ in range(5):
            log = adb(args.serial, "logcat", "-d", "-T", since, "-s", "KeytnosSwipe:*")
            for line in log.splitlines():
                if m := LATENCY_RE.search(line):
                    latency, engine = int(m.group(2)), number(m.group(3))
                elif m := WORDS_RE.search(line):
                    found = [w.strip() for w in m.group(2).split(",") if w.strip()]
            if latency is not None:
                break
            time.sleep(0.5)
        results.append((word, latency, engine, found))

    top1 = top3 = 0
    done = [r for r in results if r[1] is not None]
    for word, latency, engine, found in results:
        if latency is None:
            print(f"{word:16s} жест не дошёл до движка (не стал свайпом или его перехватило окно)")
            continue
        variants = [c.lower().replace("ё", "е") for c in found]
        target = word.lower().replace("ё", "е")
        place = variants.index(target) + 1 if target in variants else 0
        top1 += place == 1
        top3 += 1 <= place <= 3
        mark = "✓" if place == 1 else (f"{place}-е" if place else "✗")
        print(f"{word:16s} {mark:4s} {latency:4d} мс  движок {engine:5.1f}  [{', '.join(found)}]")

    if done:
        values = [r[1] for r in done]
        engines = [r[2] for r in done]
        print(f"\nжестов {len(done)} из {len(results)} за {time.time() - started:.0f} с; "
              f"первым верное {top1} из {len(done)}, в тройке {top3}")
        print(f"до слова: первый {values[0]} мс, медиана {statistics.median(values):.0f}, макс {max(values)}, "
              f"больше 100 мс - {sum(v > 100 for v in values)}; движок: медиана {statistics.median(engines):.1f} мс")
        if not any(r[3] for r in done):
            print("слов движка в журнале нет: нужна отладочная сборка", file=sys.stderr)

if __name__ == "__main__":
    main()
