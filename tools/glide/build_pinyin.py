"""Rebuild zh.tsv and zh-NOTICE.txt from pinned AOSP PinyinIME data.

Run python3 tools/glide/build_pinyin.py with Python 3.10+ and network access.
Android builds use the two checked-in files together. Each data row contains
Hanzi, a positive frequency weight and continuous toneless QWERTY Pinyin.
"""

from base64 import b64decode
from collections import Counter
from hashlib import sha256
from pathlib import Path
import re
from urllib.request import urlopen


OUTPUT = Path(__file__).resolve().parents[2] / "app/src/glidePreview/assets/glide"
REVISION = "49aebad1c1cfbbcaa9288ffed5161e79e57c3679"
BASE = f"https://android.googlesource.com/platform/packages/inputmethods/PinyinIME/+/{REVISION}"
RAW = "jni/data/rawdict_utf16_65105_freq.txt"
HASHES = {
    RAW: "408700f28a56091fa07f3b849a0f134fbfc71e6b2ae9b3f52973a5b076f599ff",
    "NOTICE": "b5830d96fb5a7e7e7ebcc295f352846b4b998e78fdc8f9aa68e134d2e4b39986",
}
PER_PATH = 12

# Short messages and mobile vocabulary missing or uncommon in the 2009 list.
# Weights approximate ordinary AOSP frequency bands for ranking only.
EXTRAS = {
    4_000: """
        谢谢你 xiexieni
        明天见 mingtianjian
        微信 weixin
        我到了 wodaole
        早上好 zaoshanghao
        晚上好 wanshanghao
        你好吗 nihaoma
        没问题 meiwenti
        不客气 bukeqi
        没关系 meiguanxi
        我爱你 woaini
    """,
    1_500: """
        你好世界 nihaoshijie
        你怎么样 nizenmeyang
        我很好 wohenhao
        我想你 woxiangni
        早安 zaoan
        再联系 zailianxi
        回头见 huitoujian
        等一下 dengyixia
        一会儿见 yihuierjian
        马上到 mashangdao
        我在路上 wozailushang
        我不知道 wobuzhidao
        今天晚上 jintianwanshang
        天气很好 tianqihenhao
        生日快乐 shengrikuaile
        新年快乐 xinniankuaile
        周末快乐 zhoumokuaile
        安卓 anzhuo
        二维码 erweima
        扫码 saoma
        截图 jietu
        离线 lixian
        发消息 faxiaoxi
    """,
    500: """
        智能手机 zhinengshouji
        应用程序 yingyongchengxu
        语音输入 yuyinshuru
        语音识别 yuyinshibie
        语音消息 yuyinxiaoxi
        滑行输入 huaxingshuru
        拼音输入法 pinyinshurufa
        切换语言 qiehuanyuyan
        中文输入 zhongwenshuru
        表情包 biaoqingbao
        听写 tingxie
    """,
}

NOTICE = f"""Simplified Chinese glide typing dictionary

Voice Keyboard modified the AOSP PinyinIME dictionary to create zh.tsv.
Source file
{BASE}/{RAW}
Module license and copyright notice
{BASE}/NOTICE

Changes include selection of the basic character set, conversion from
UTF-16 to UTF-8 TSV, joining syllables, spelling explicit ü with v,
rounding frequency weights and supplementing everyday and mobile phrases.
The list excludes single-key paths and keeps up to {PER_PATH} candidates per
gesture in descending weight order. The dictionary is provided under
the Apache License, Version 2.0. The original AOSP notice follows.
"""


def fetch(path: str) -> bytes:
    with urlopen(f"{BASE}/{path}?format=TEXT", timeout=60) as response:
        data = b64decode(response.read())
    if sha256(data).hexdigest() != HASHES[path]:
        raise ValueError(f"Unexpected AOSP PinyinIME digest for {path}")
    return data


def build(raw: bytes) -> bytes:
    words = {}
    for line in raw.decode("utf-16").splitlines():
        word, weight, gbk_extension, *syllables = line.split()
        # AOSP jni/share/dictbuilder.cpp applies this flag without an
        # extended character list. It drops mostly rare and traditional forms.
        if gbk_extension != "0":
            continue
        # AOSP already uses lv and nv, but spells lüe and nüe as lue and nue.
        spelling = "".join({"lue": "lve", "nue": "nve"}.get(s, s) for s in syllables)
        if len(set(spelling)) >= 2:
            words[word, spelling] = max(1, round(float(weight)))

    for count, group in EXTRAS.items():
        for line in group.strip().splitlines():
            word, spelling = line.split()
            words[word, spelling] = max(count, words.get((word, spelling), 0))

    # Consecutive identical letters occupy just one key on the swipe path.
    # Preserve the actual spelling for exact Pinyin lookups.
    used = Counter()
    rows = ["# Modified from AOSP PinyinIME by Voice Keyboard. See zh-NOTICE.txt.\n"]
    for word, spelling in sorted(words, key=words.get, reverse=True):
        if not re.fullmatch("[一-鿿]+", word) or not re.fullmatch("[a-z]{2,24}", spelling):
            raise ValueError(f"Invalid Chinese glide entry {word} {spelling}")
        path = re.sub(r"(.)\1+", r"\1", spelling)
        if used[path] < PER_PATH:
            rows.append(f"{word}\t{words[word, spelling]}\t{spelling}\n")
            used[path] += 1
    return "".join(rows).encode("utf-8")


if __name__ == "__main__":
    dictionary = build(fetch(RAW))
    notice = NOTICE.encode("utf-8") + fetch("NOTICE").rstrip(b"\n") + b"\n"
    for filename, data in [("zh.tsv", dictionary), ("zh-NOTICE.txt", notice)]:
        (OUTPUT / filename).write_bytes(data)
        print(f"{sha256(data).hexdigest()}  {filename}")
