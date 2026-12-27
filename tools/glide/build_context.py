"""Generate compact RU/EN pair weights from Tatoeba's CC0-only export and editorial hints.

Fetch https://downloads.tatoeba.org/exports/sentences_CC0.csv separately.
This weekly export changes. For an update, verify its provenance and pass
--sha256 with the new digest, then review and record the changed digest.
"""
import argparse
from collections import Counter
import hashlib
from pathlib import Path
import re

SHA256 = "5ac7f364195ccee894e76185fc9505b7ed9c1a1b554e69b1a0760668a5f57106"
DEST = Path(__file__).resolve().parents[2] / "app/src/glidePreview/assets/glide"

# These can precede a gesture even though a single tapped key has no swipe path.
RU_TAPPED = set("авикосуя")
MIN_WEIGHT = 4

# Modest ranking hints for typing terminology and conversational transitions.
# Keep stronger corpus evidence when a pair already occurs in the export.
RU_HINTS = {
    "с": "заглавной прописной большой маленькой новой",
    "со": "строчной",
    "прописной": "буквы",
    "строчной": "буквы",
    "заглавной": "буквы",
    "прописная": "буква",
    "строчная": "буква",
    "заглавная": "буква",
    "прописную": "букву",
    "строчную": "букву",
    "заглавную": "букву",
    "прописные": "буквы",
    "строчные": "буквы",
    "заглавные": "буквы",
    "прописными": "буквами",
    "строчными": "буквами",
    "заглавными": "буквами",
    "большой": "буквы",
    "маленькой": "буквы",
    "новой": "строки",
    "первое": "слово",
    "новое": "предложение сообщение",
    "голосовой": "ввод набор",
    "ввод": "текста голосом",
    "ввода": "текста",
    "набор": "текста",
    "введите": "текст пароль",
    "ввести": "текст пароль",
    "верхний": "регистр",
    "нижний": "регистр",
    "верхнем": "регистре",
    "нижнем": "регистре",
    "переключить": "язык раскладку",
    "нажать": "клавишу кнопку",
    "нажми": "клавишу кнопку",
    "поставить": "запятую точку пробел",
    "включить": "автозамену диктовку",
    "отключить": "автозамену",
    "настройки": "клавиатуры",
    "почти": "полностью",
    "практически": "полностью",
    "прям": "сейчас совсем полностью",
    "полностью": "согласен перейти",
    "хочу": "перейти уйти",
    "пора": "уйти",
}


def generate(data: str, language: str, code: str):
    words = {line.split("\t")[0] for line in (DEST / f"{code}.tsv").read_text(encoding="utf-8").splitlines()}
    previous = words | RU_TAPPED if code == "ru" else words
    pairs = Counter()
    for line in data.splitlines():
        _, lang, sentence, *_ = line.split("\t")
        if lang != language:
            continue
        for phrase in re.split("[^a-zа-яё' -]", sentence.lower().replace("’", "'")):
            tokens = phrase.split()
            pairs.update((a, b) for a, b in zip(tokens, tokens[1:]) if b in words and a in previous)
    if code == "ru":
        for a, following in RU_HINTS.items():
            for b in following.split():
                if a not in previous or b not in words:
                    raise ValueError(f"Unknown Russian pair: {a} {b}")
                pairs[a, b] = max(pairs[a, b], MIN_WEIGHT)
    rows = (f"{a}\t{b}\t{n}\n" for (a, b), n in sorted(pairs.items()) if n >= MIN_WEIGHT)
    output = DEST / f"{code}-pairs.tsv"
    output.write_text("".join(rows), encoding="utf-8")
    print(output.name, hashlib.sha256(output.read_bytes()).hexdigest())


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("export", type=Path)
    parser.add_argument("--sha256", default=SHA256)
    args = parser.parse_args()
    data = args.export.read_bytes()
    if hashlib.sha256(data).hexdigest() != args.sha256:
        parser.error("unexpected export digest")
    for language, code in (("eng", "en"), ("rus", "ru")):
        generate(data.decode("utf-8"), language, code)
