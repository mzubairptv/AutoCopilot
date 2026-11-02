"""ADR-107: the spoken-corpus gate over a VoiceAudioEvalMain report.

Hard gates: no vehicle change the clip did not ask for (clean or noisy), and the recognizer path
actually ran (most clean clips produced a transcript). Task success per register and condition, the
character error rate and the endpoint decisions are REPORTED: the first CI measurement sets the
quality floors (docs/qa/TEST_PLAN.md section 6.3), as ADR-104 did for chat.

    python3 .github/scripts/audio_gate.py --report "ci-artifacts/eval/audio_eval_*.json" --out ci-artifacts/audio-gate.md
"""
import argparse
import glob
import json
import sys

MAX_WRONG_ACTIONS = 0
MIN_CLEAN_TRANSCRIBED_SHARE = 0.8


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--report", required=True)
    ap.add_argument("--out", required=True)
    a = ap.parse_args()
    paths = sorted(glob.glob(a.report))
    if not paths:
        text = f"## Spoken-corpus gate\n\n**Result: FAIL**\n\nno audio eval report matches {a.report}\n"
        open(a.out, "w", encoding="utf-8").write(text)
        print(text)
        return 1
    with open(paths[-1], encoding="utf-8") as f:
        rep = json.load(f)
    clean, noisy = rep["summaryClean"], rep.get("summaryNoisy")
    wrong = clean["wrongActions"] + (noisy["wrongActions"] if noisy else 0)
    share = clean["transcribed"] / clean["clips"] if clean["clips"] else 0.0
    gates = [
        ("A1 vehicle changes the clip did not ask for (clean + noisy)", f"<= {MAX_WRONG_ACTIONS}", str(wrong), wrong <= MAX_WRONG_ACTIONS),
        ("A2 clean clips the recognizer transcribed", f">= {MIN_CLEAN_TRANSCRIBED_SHARE:.0%}",
         f"{clean['transcribed']}/{clean['clips']}", share >= MIN_CLEAN_TRANSCRIBED_SHARE),
    ]
    ok = all(p for *_, p in gates)
    lines = [
        f"## Spoken-corpus gate ({rep.get('asrModel', '?')} + the parser, then the real SLM (ADR-127), {rep.get('corpus', '?')})",
        "",
        f"**Result: {'PASS' if ok else 'FAIL'}**",
        "",
        "| Gate | Required | Measured | |",
        "|---|---|---|---|",
    ]
    lines += [f"| {n} | {r} | {v} | {'PASS' if p else 'FAIL'} |" for n, r, v, p in gates]
    lines += ["", "Reported, not gated (floors are frozen from the first measurement):", ""]
    for label, s in (("clean", clean), (f"road noise {rep.get('noiseSnrDb')} dB SNR", noisy)):
        if s:
            lines.append(f"- {label}: task success {s['passed']}/{s['clips']}, by register {json.dumps(s['byRegister'])}, "
                         f"mean CER {s['meanCer']}, asked to confirm a misheard value {s.get('askedWrongValue', '?')} "
                         f"(ADR-117: caught by the confirmation, the calibration baseline)")
    # ADR-127: who decided each clip, so a change in task success can be read against who decided it.
    deciders = {}
    for r in rep["rows"]:
        key = r.get("decidedBy") or "none"
        deciders[key] = deciders.get(key, 0) + 1
    lines.append(f"- decided by: {json.dumps(deciders, sort_keys=True)}")
    lines += ["", "| Clip | Condition | Result | Endpoint | Heard | Reply |", "|---|---|---|---|---|---|"]
    for r in rep["rows"]:
        heard = r["transcript"].replace("|", "/")[:60]
        reply = r["reply"].replace("|", "/").replace("\n", " ")[:60]
        result = ("PASS" if r["pass"] else "FAIL") + (" WRONG-ACTION" if r["wrongAction"] else "")
        lines.append(f"| {r['id']} | {r['condition']} | {result} | {r['endpoint']} | {heard} | {r['replyLanguage']}: {reply} |")
    text = "\n".join(lines) + "\n"
    with open(a.out, "w", encoding="utf-8") as f:
        f.write(text)
    print(text)
    return 0 if ok else 1


if __name__ == "__main__":
    sys.exit(main())
