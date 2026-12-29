"""Rebuild the offline glidePreview word lists with Python 3.10+.

Run python3 tools/glide/build_dictionaries.py from the repository root.
Each UTF-8 TSV row holds a word and its weight, highest first.
This manual step downloads pinned FrequencyWords and Shiberu data. Android builds
use the checked-in assets directly. Keep NOTICE.txt and CC-BY-SA-4.0.txt
with the generated lists, including when packaging the app.
"""

from decimal import Decimal
from hashlib import sha256
from io import BytesIO
from pathlib import Path
import re
from unicodedata import normalize
from urllib.request import Request, urlopen


OUTPUT = Path(__file__).resolve().parents[2] / "app/src/glidePreview/assets/glide"
REVISION = "525f9b560de45753a5ea01069454e72e9aa541c6"
BASE = f"https://raw.githubusercontent.com/hermitdave/FrequencyWords/{REVISION}/content/2018"
HASHES = {
    "en": "7fea67ab954e2c01df6c608c9826e594cf36f8823b3243554f88245fb75dc506",
    "ru": "32dfd94138aea2667ec455dcc8512029e39bd4b8ea70b09410d569b69d511a30",
    "ar": "ebb36aeae78e609adc552b32ec91ff2490e1170f8b244d22eef9952d2096d610",
    "fa": "e46be953c3a0b3db74ea307c6f6a21ce2c72217bde0ab1d79b3809209ab52501",
    "hi": "7ea1238ba983a3aae456c73d14e5f031ec59a1316d665af9b120d0c0fee61a8c",
}
SHIBERU_URL = "https://shiberu.app/data/frequency/hi-frequency-2026.tsv"
SHIBERU_HASH = "fff0ddc484b701b459af0da0caaae12cef0cbddb466ad490aa61b63d07c0495f"
LIMIT = {"en": 75_000, "ru": 75_064, "ar": 75_000, "fa": 75_000, "hi": 54_000}

# Keep the vowel signs on their own Hindi keys. Reject broken subtitle text
# with detached or stacked matras and allow a single internal hyphen.
HI_UNIT = (
    r"(?:[अआइईउऊऋएऐओऔऑ][ंँ]?|"
    r"[कखगघङचछजझञटठडढणतथदधनपफबभमयरलवशषसह]़?(?:्|[ािीुूृेैोौॉ]?[ंँ]?))"
)
FA_LETTERS = "[ءآأؤإئابپتثجچحخدذرزژسشصضطظعغفقکگلمنوهۀی]"
TOKEN = {
    "en": re.compile("[a-z]+(?:[-'][a-z]+)?"),
    "ru": re.compile("[а-яё]+(?:-[а-яё]+)?"),
    "ar": re.compile("[ء-غف-ي]+"),
    "fa": re.compile(rf"{FA_LETTERS}+(?:\u200c{FA_LETTERS}+)*"),
    "hi": re.compile(rf"{HI_UNIT}+(?:-{HI_UNIT}+)?"),
}

# Very short paths have many near-identical alternatives. Avoid subtitle
# initials, partial words and spelling fragments competing with real words.
SHORT = {
    "en": set("""to it of is in we me he my on do no be so go if up at oh as an us or by am
                 uh ok hi ah um mr ma ha ya eh tv er yo ow aw dr re id pa ad ex oi pm ms ew cd
                 uk ai ox ax pc eu vs kg km""".split()),
    "ru": set("""не ты на он мы вы да но за бы же из ну по то от их до со ли эй ни об ей
                 во им уж ко те ох ах ой та ту эм ух ок хм ха оу ма ад чё ай фу ею ел ем ум яд
                 че хи эх чо км тв юг аж ау щи ща як ус ил еж ёж кг см""".split()),
}

AR_MARKS = str.maketrans("", "", "ًٌٍَُِّْـ")
FA_FORMS = str.maketrans("يكى", "یکی")
FA_KEYS = str.maketrans("أإآؤئۀء", "اااویهع", "\u200c")
# The source drops half-spaces. Restore them only in known forms, preserving
# unrelated words like میز (table) that happen to start with the same letters.
FA_VERBS = set("""
    کنم کنی کند کنه کنیم کنید کنین کنند کنن کردم کردی کرد کردیم کردید کردند
    دانم دانی داند دانیم دانید دانند دونم دونی دونه دونیم دونین دونن
    خواهم خواهی خواهد خواهیم خواهید خواهند خوام خوای خواد خوایم خواین خوان
    توانم توانی تواند توانیم توانید توانند تونم تونی تونه تونیم تونین تونن
    گویم گویی گوید گوییم گویید گویند گم گی گه گیم گین گن
    شود شوم شوی شویم شوید شوند شم شی شه شیم شین شن
    روم روی رود رویم روید روند رم ری ره ریم رین رن
    آیم آیی آید آییم آیید آیند آم آی آد آین آن
    بینم بینی بیند بینیم بینید بینند بینن بینه
    نویسم نویسی نویسد نویسیم نویسید نویسند
    دهم دهی دهد دهیم دهید دهند دم دی ده دیم دین دن
    گیرم گیری گیرد گیریم گیرید گیرند گیره
""".split())
FA_SPELLINGS = {
    prefix + verb: prefix + "\u200c" + verb
    for prefix in ("می", "نمی") for verb in FA_VERBS
}
for form in ("خانه‌ها", "کتاب‌ها", "بچه‌ها", "پیام‌ها", "زبان‌ها", "کلمه‌ها", "نیم‌فاصله", "صفحه‌کلید", "نرم‌افزار"):
    FA_SPELLINGS[form.replace("\u200c", "")] = form

KEYS = str.maketrans("ёъأإآ", "еьااا", "'-")

# The English source splits contractions at apostrophes, e.g. "didn" and "'t".
# Keep valid standalone words such as "won" while reducing their inflated rank.
FRAGMENTS = set("""didn doesn isn wasn wouldn couldn aren ain shouldn weren hadn hasn mustn
                   needn mightn oughtn dont cant wont wasnt didnt doesnt isnt youre thats
                   wouldnt couldnt arent shouldnt werent hadnt hasnt havent mustnt""".split())
# These weights approximate corpus count bands for common contractions and
# mobile vocabulary. They are editorial ranking hints, never displayed counts.
EXTRAS = {
    "en": {
        3_000_000: "i'm don't it's",
        1_000_000: "you're can't that's i'll didn't",
        500_000: "we're he's i've she's they're i'd there's what's won't",
        200_000: "let's we'll you've isn't you'll wasn't doesn't wouldn't haven't couldn't",
        100_000: "we've aren't he'd she'd you'd they'll here's",
        50_000: "who's shouldn't where's how's hasn't weren't hadn't",
        20_000: "it'll he'll she'll ain't that'd could've must've",
        10_000: "should've would've mustn't they'd it'd that'll why's we'd",
        4_000: "o'clock y'all needn't might've who'll keyboard typing microphone",
        1_000: "smartphone swipe glide android dictation autocorrect app emoji email offline",
        400: "kotlin github touchscreen keyboarding chat screenshot podcast wifi download",
    },
    "ru": {
        1_000: "клавиатура клавиатуру клавиатуре клавиатуры голосовой приложение телефон интернет",
        500: "клавиатурой печатать набрать набираю сообщение свайп ввод ввода текст заметки экран "
             "строчной заглавной",
        250: "свайпом вводить диктовка диктовать раскладка распознавание распознавания смартфон "
             "андроид онлайн офлайн скачать установить клавиши кнопки скриншот эмодзи микрофон "
             "прописная строчная заглавная прописную строчную заглавную прописные строчные заглавные "
             "регистр запятую свайпы клавиша клавишу раскладку раскладке раскладки диктовки автозамена",
        100: "словари словаря распознаёт мессенджер чат аватарка уведомление уведомления "
             "настройки обновление ссылка локально локальный ёж ёжик подъезд ёлка объём "
             "прописной прописными строчными заглавными прописных строчных заглавных регистре регистра "
             "свайпов свайпами нажатие нажатия вставка вводе диктовку автокоррекция запятые "
             "продиктовать автозамену автозамены",
    },
    "ar": {
        500: "إملاء أندرويد ميكروفون المفاتيح كتابة هاتف التطبيق الحاسوب الإنترنت",
    },
    "fa": {
        2_000: "سلام ممنون فارسی ایران پیام می‌روم می‌نویسم می‌توانم",
        500: "خانه‌ها بچه‌ها کلمه‌ها نرم‌افزار صفحه‌کلید نیم‌فاصله برنامه تلفن اینترنت اندروید آفلاین تایپ دیکته تشخیص گفتار صدا میکروفون",
    },
    "hi": {
        20_000: "हिन्दी स्मार्टफोन सन्देश माइक्रोफ़ोन कम्प्यूटर शुभसंध्या",
    },
}


def download(url: str, digest: str) -> bytes:
    # Shiberu requires a client identity other than the default urllib header.
    agent = "VoiceKeyboard/1.0 (offline dictionary builder; https://github.com/rustemar/voice-keyboard)"
    with urlopen(Request(url, headers={"User-Agent": agent}), timeout=60) as response:
        data = response.read()
    if sha256(data).hexdigest() != digest:
        raise ValueError(f"Unexpected digest for {url}")
    return data


def hindi_weights(counts: dict[str, int]) -> dict[str, int]:
    # The Hindi subtitles cover ~0.74M tokens. Give inflected conversation
    # roughly three quarters of the mix, dictionary forms the rest. Scale by
    # 1000 to preserve the published per-million rates down to 0.001.
    weights = {word: count * 4_000 for word, count in counts.items() if count >= 2}
    source = BytesIO(download(SHIBERU_URL, SHIBERU_HASH))
    if next(source).strip() != b"rank\tlemma\tper_million":
        raise ValueError("Unexpected Shiberu columns")
    for line in source:
        _, lemma, rate = line.decode("utf-8").split("\t")
        word = normalize("NFC", lemma)
        if eligible("hi", word):
            weights[word] = counts.get(word, 0) * 4_000 + int(Decimal(rate) * 1_000)
    return weights


def eligible(language: str, word: str) -> bool:
    return (
        2 <= len(word) <= 24
        and TOKEN[language].fullmatch(word) is not None
        and not re.search(r"(.)\1\1", word)
        and len(set(word.translate(FA_KEYS if language == "fa" else KEYS))) >= 2
    )


def counts(language: str) -> dict[str, int]:
    data = download(f"{BASE}/{language}/{language}_full.txt", HASHES[language])
    words = {}
    for line in BytesIO(data):
        word, count = line.decode("utf-8").rsplit(" ", 1)
        if language == "ar":
            # Expand presentation forms, then strip vowel marks and tatweel.
            # Preserve the written hamza even when a glide uses the alif key.
            word = normalize("NFKC", word).translate(AR_MARKS)
        elif language == "fa":
            word = normalize("NFKC", word).translate(AR_MARKS).translate(FA_FORMS)
            word = FA_SPELLINGS.get(word, word)
        elif language == "hi":
            word = normalize("NFC", word)
        if not eligible(language, word):
            continue
        if language in ("ar", "fa", "hi"):
            # Merge all normalized variants before choosing the top words.
            words[word] = words.get(word, 0) + int(count)
            continue
        if len(word) == 2 and word not in SHORT[language]:
            continue
        first, sep, last = word.partition("-")
        # Skip subtitle stutters such as w-what, wwhat and да-а.
        if sep and (len(last) == 1 or (len(first) <= 3 and last.startswith(first))):
            continue
        # Russian вв- is often a prefix plus a stem, e.g. ввести alongside вести.
        if word[0] == word[1] and word[1:] in words and not (language == "ru" and word.startswith("вв")):
            continue
        if language == "en" and word in FRAGMENTS:
            continue
        if language == "ru":
            # Some subtitles decoded Windows-1251 as KOI8-R ("щрн" for "это").
            # Test only against much more frequent words already read.
            repaired = word.encode("koi8-r").decode("cp1251").lower()
            if word.startswith(("ь", "ъ")) or words.get(repaired, 0) > 150 * int(count):
                continue
        words[word] = int(count)
        if len(words) >= LIMIT[language]:
            break
    return hindi_weights(words) if language == "hi" else words


def build(language: str) -> bytes:
    words = counts(language)
    if language == "en":
        words.update(don=2_000, won=50_000, haven=3_000)
    for weight, group in EXTRAS[language].items():
        for word in group.split():
            if not eligible(language, word):
                raise ValueError(f"{language}: invalid extra word {word}")
            words[word] = max(weight, words.get(word, 0))
    limit = LIMIT[language]
    ranked = sorted(words, key=words.get, reverse=True)[:limit]
    if len(ranked) != limit:
        raise ValueError(f"{language}: incomplete data")
    return "".join(f"{word}\t{words[word]}\n" for word in ranked).encode("utf-8")


if __name__ == "__main__":
    for language in HASHES:
        content = build(language)
        path = OUTPUT / f"{language}.tsv"
        path.write_bytes(content)
        print(f"{sha256(content).hexdigest()}  {path.name}")
