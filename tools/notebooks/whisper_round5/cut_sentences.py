"""Cuts a recording of several sentences (one part of the recording PDF) into one clip per sentence.

Two notebooks use this file: round 5 (training, Set A) and the Set B test. The silence between sentences gives the cuts; a
recognizer says which sentence each piece is, so a skipped, repeated or merged sentence cannot shift the labels after it.
`listen(list of 16 kHz arrays) -> list of texts` is passed in, so this file can be tested without a model.
"""
import difflib, itertools, re
import numpy as np

SR, HOP = 16000, 320                                   # 20 ms frames

LATIN = [("ch", "چ"), ("c", "k"), ("sh", "s"), ("kh", "k"), ("gh", "g"), ("ph", "f"), ("th", "t"), ("dh", "d"), ("bh", "b"), ("jh", "j"),
         ("x", "ks"), ("q", "k"), ("z", "s"), ("w", "v")]
URDU = {**dict.fromkeys("تٹطۃ", "t"), **dict.fromkeys("سصثشزذضظژ", "s"), **dict.fromkeys("کقخك", "k"), **dict.fromkeys("گغ", "g"),
        **dict.fromkeys("رڑ", "r"), **dict.fromkeys("نں", "n"), **dict.fromkeys("دڈ", "d"), "ب": "b", "پ": "p", "ج": "j", "چ": "c",
        "ف": "f", "ل": "l", "م": "m"}
ONES_UR = "sifr ek do teen char panch che saat aath nau das gyara bara tera chauda pandra sola satra athara unnees bees ikkees bais tees chaubees pachees chabbees sattaees athaees unattees tees".split()
TENS_UR = {40: "chalees", 50: "pachas", 60: "saath", 70: "sattar", 80: "assi", 90: "nabbe", 100: "sau"}
ONES_EN = "zero one two three four five six seven eight nine ten eleven twelve thirteen fourteen fifteen sixteen seventeen eighteen nineteen".split()
TENS_EN = {20: "twenty", 30: "thirty", 40: "forty", 50: "fifty", 60: "sixty", 70: "seventy", 80: "eighty", 90: "ninety", 100: "hundred"}


def say(n, english):
    if english:
        return ONES_EN[n] if n < 20 else TENS_EN.get(n) or f"{TENS_EN[n // 10 * 10]} {ONES_EN[n % 10]}" if n <= 100 else str(n)
    return ONES_UR[n] if n < len(ONES_UR) else TENS_UR.get(n, str(n))


def skeleton(text, english=False):
    """The consonants only, in one alphabet, so Urdu script, Roman Urdu and English spellings of one sentence compare."""
    t = re.sub(r"\d+", lambda m: f" {say(int(m[0]), english)} " if len(m[0]) < 4 else m[0], text.lower())
    t = re.sub(r"\bac\b|اے سی|ایسی|ای سی", " esi ", t)
    for a, b in LATIN:
        t = t.replace(a, b)
    out = []
    for ch in t:
        k = URDU.get(ch) or (ch if ch in "bdfgjklmnprstv" else "")
        if k and (not out or out[-1] != k):
            out.append(k)
    return "".join(out)


def alike(heard, sentence):
    """0..1: how much the heard text looks like the sentence (roman, transcript)."""
    best = 0.0
    for eng in (False, True):
        h = skeleton(heard, eng)
        for ref in sentence[1:3]:
            r = skeleton(ref, eng)
            if h and r:
                best = max(best, difflib.SequenceMatcher(None, h, r, autojunk=False).ratio())
    return best


def in_place(heard, sentences, i):
    """The text fits its own sentence better than the sentence before or after it (labels have not shifted)."""
    own = alike(heard, sentences[i])
    return all(own >= alike(heard, sentences[k]) for k in (i - 1, i + 1) if 0 <= k < len(sentences))


def loudness(x):
    f = x[:len(x) // HOP * HOP].reshape(-1, HOP)
    db = 20 * np.log10(np.sqrt((f ** 2).mean(1)) + 1e-6)
    return np.convolve(db, np.ones(3) / 3, "same")


def pieces(x, gap, level):
    """[(start, end)] in samples of the loud stretches, joined across silences shorter than [gap] seconds."""
    db = loudness(x)
    if not len(db):
        return []
    hi = np.percentile(db, 95); lo = max(np.percentile(db, 10), hi - 55)
    idx = np.flatnonzero(db > lo + level * (hi - lo))
    if not len(idx):
        return []
    br = np.flatnonzero(np.diff(idx) * HOP / SR > gap)
    s, e = np.r_[idx[0], idx[br + 1]], np.r_[idx[br], idx[-1]] + 1
    return [(int(a) * HOP, int(b) * HOP) for a, b in zip(s, e) if (b - a) * HOP / SR >= 0.12]


def clip(x, span, prev_end, next_start, pad=0.2):
    a = max(span[0] - int(pad * SR), (prev_end + span[0]) // 2, 0)
    b = min(span[1] + int(pad * SR), (span[1] + next_start) // 2, len(x))
    return x[a:b]


def spans_to_clips(x, spans):
    return [clip(x, s, spans[i - 1][1] if i else 0, spans[i + 1][0] if i + 1 < len(spans) else len(x)) for i, s in enumerate(spans)]


GAPS = (0.5, 0.7, 0.9, 1.2, 1.6, 2.1, 0.35)
LEVELS = (0.35, 0.5, 0.25)


def cut(x, sentences, listen, max_join=4, max_seconds=9.0):
    """-> [(sentence, clip or None, heard, likeness)] for every sentence, in order."""
    n, tried, best = len(sentences), set(), None
    for level, gap in itertools.product(LEVELS, GAPS):       # 1. a setting whose number of pieces is right
        sp = [p for p in pieces(x, gap, level) if p[1] - p[0] >= 0.2 * SR]
        if len(sp) != n or tuple(sp) in tried:
            continue
        tried.add(tuple(sp))
        clips = spans_to_clips(x, sp); heard = listen(clips)
        like = [alike(h, s) for h, s in zip(heard, sentences)]
        if best is None or np.mean(like) > np.mean([b[3] for b in best]):
            best = list(zip(sentences, clips, heard, like))
        if np.mean(like) >= 0.7 and min(like) >= 0.4 and all(in_place(h, sentences, i) for i, h in enumerate(heard)):
            return best
        if len(tried) >= 4:
            break
    atoms = pieces(x, 0.3, 0.35)                              # 2. small pieces, joined where that fits the sentences best
    if len(atoms) > 45:
        atoms = pieces(x, 0.6, 0.35)
    if not atoms:
        return best or [(s, None, "", 0.0) for s in sentences]
    spans = [(i, j) for i in range(len(atoms)) for j in range(i, min(i + max_join, len(atoms)))
             if (atoms[j][1] - atoms[i][0]) / SR <= max_seconds]
    def take(i, j):
        return clip(x, (atoms[i][0], atoms[j][1]), atoms[i - 1][1] if i else 0, atoms[j + 1][0] if j + 1 < len(atoms) else len(x))
    clips = [take(i, j) for i, j in spans]; heard = dict(zip(spans, listen(clips))); audio = dict(zip(spans, clips))
    m = len(atoms); score = np.full((m + 1, n + 1), -1e9); back = {}
    score[0, 0] = 0.0
    for i in range(m + 1):
        for k in range(n + 1):
            here = score[i, k]
            if here < -1e8:
                continue
            def go(i2, k2, v, how):
                if v > score[i2, k2]:
                    score[i2, k2] = v; back[(i2, k2)] = (i, k, how)
            if k < n:
                go(i, k + 1, here, None)                       # this sentence was not said
                for j in range(i, min(i + max_join, m)):
                    if (i, j) in heard:
                        go(j + 1, k + 1, here + alike(heard[(i, j)], sentences[k]) - 0.35, (i, j))
            if i < m:
                go(i + 1, k, here - 0.05, None)                # a cough, or a sentence said twice
    out = [(s, None, "", 0.0) for s in sentences]; at = (m, n)
    while at != (0, 0):
        i, k, how = back[at]
        if how:
            out[at[1] - 1] = (sentences[at[1] - 1], audio[how], heard[how], alike(heard[how], sentences[at[1] - 1]))
        at = (i, k)
    if best and np.mean([b[3] for b in best]) >= np.mean([o[3] for o in out]):
        return best
    return out


def name_parts(files, parts, listen):
    """files: {name: audio} whose part is unknown; parts: {part: sentences}. -> {name: part}, the best one-to-one match."""
    text = {}
    for name, x in files.items():
        sp = pieces(x, 0.6, 0.35)[:14]
        text[name] = listen(spans_to_clips(x, sp)) if sp else []
    def fit(name, part):
        return float(np.mean([max(alike(h, s) for s in parts[part]) for h in text[name]])) if text[name] else 0.0
    table = {(f, p): fit(f, p) for f in files for p in parts}
    names = list(files)
    order = max(itertools.permutations(parts, len(names)), key=lambda perm: sum(table[(f, p)] for f, p in zip(names, perm)))
    return dict(zip(names, order))
