"""Run: python tools/notebooks/whisper_round5/test_cut_sentences.py (no model, no recordings; about 10 s)."""
import pathlib, random, sys
import numpy as np
sys.path.insert(0, str(pathlib.Path(__file__).parent)); sys.dont_write_bytecode = True
import cut_sentences as C
S = [l.rstrip("\n").split("\t") for l in open(pathlib.Path(__file__).with_name("sentences.tsv"), encoding="utf-8") if l[0] != "#"]
assert len(S) == 105 and len({s[0] for s in S}) == 105 and all(len(s) == 4 for s in S)
PARTS = {}
for s in S: PARTS.setdefault(s[0][:2], []).append(s)

def record(sents, gap, rng, noise=0.002, pauses=False):
    """A fake recording: each sentence is a tone whose pitch names it; returns audio and a listener that reads the pitch."""
    out = [np.zeros(int(.5 * C.SR))]
    for s in sents:
        k = S.index(s); n = int(C.SR * rng.uniform(.6, 1.8)); y = .3 * np.sin(2 * np.pi * (300 + 25 * k) * np.arange(n) / C.SR)
        if pauses and rng.random() < .4: y[n // 2 - int(.22 * C.SR): n // 2 + int(.22 * C.SR)] = 0
        out += [y, np.zeros(int(gap * rng.uniform(.8, 1.3) * C.SR))]
    x = np.concatenate(out).astype(np.float32); return x + np.random.default_rng(1).normal(0, noise, len(x)).astype(np.float32)

def listen(clips, script=2):
    res = []
    for c in clips:
        f = np.abs(np.fft.rfft(c * np.hanning(len(c)), 1 << 18)); top = np.argmax(f) * C.SR / (1 << 18)
        res.append(S[min(max(round((top - 300) / 25), 0), 104)][script])
    return res

rng = random.Random(3); total = right = 0
def check(sents, said, label, **kw):
    x = record(said, rng=rng, **kw); ok = 0
    for s, c, heard, like in C.cut(x, sents, listen):
        if s in said: ok += c is not None and heard == s[2]
        else: assert c is None or like < .75, (label, s, heard, like)
    return ok, sum(s in said for s in sents)
for part, sents in PARTS.items():
    for label, said, kw in [("3 s", sents, dict(gap=3)), ("0.6 s", sents, dict(gap=.6)), ("inner pauses", sents, dict(gap=.9, pauses=True)),
                            ("one skipped", sents[:3] + sents[4:], dict(gap=2)), ("one repeated", sents[:3] + sents[2:], dict(gap=2))]:
        a, b = check(sents, said, label, **kw); total += b; right += a
        if a < b - 1: print("weak:", part, label, a, "of", b)
print(f"cut and named right: {right}/{total}"); assert right >= .97 * total
files = {f"x{i}": record(PARTS[p], 2, rng) for i, p in enumerate(["A4", "A1", "A6", "A2", "A5", "A3"])}
got = C.name_parts(files, {p: v for p, v in PARTS.items() if p[0] == "A"}, listen)
assert list(got.values()) == ["A4", "A1", "A6", "A2", "A5", "A3"], got
for h, i in [("Temperature twenty-one kar do.", "A2-01"), ("ٹمپریچر ٹوئنٹی ون کر دو", "A2-01"), ("ٹیمپریچر اکیس کر دو۔", "A2-01"), ("فین سپیڈ فور کر دو", "A3-01"), ("AC کو ایٹین پہ سیٹ کرو", "A1-06"), ("پنکھا سات پر کرو", "A3-04")]:
    p = PARTS[i[:2]]; best = max(p, key=lambda s: C.alike(h, s)); print(f"{C.alike(h, best):.2f}", i, best[0], h); assert best[0] == i, (h, best)
print("OK")
