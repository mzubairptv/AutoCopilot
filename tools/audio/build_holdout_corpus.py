"""ADR-124: builds eval/audio-holdout, the command parser's hold-out (ACR-F1's unseen-data check).

Recognizing audio-corpus-v1 again gives the same transcripts every run, and the parser's tables were
written with those transcripts in view, so a rerun proves nothing new. These sentences use phrasings and
voices the corpus does not, and no run had produced their transcripts when the parser's tables were
frozen. Run through the recognizer and the parser in CI only, never pinned in a JVM test.

Rules for keeping it a hold-out:
- A row the parser gets wrong is reported, not edited away.
- A parser table changed because of a hold-out row spends that row: the ADR says so, and new rows are
  added before the result counts as unseen again.
- Written by the parser's author, so it is unseen data but not a blind test.

Expected: COMMAND with a property and value (power: 1 is on, 0 is off), or NOT_COMMAND, which the parser
must decline. Same dependencies and fixtures-only network use as build_audio_corpus.py.

    PYTHONPATH=<dir> python tools/audio/build_holdout_corpus.py eval/audio-holdout
"""
import asyncio
import json
import os
import sys

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from build_audio_corpus import RATE, synth, to_pcm16, write_wav  # noqa: E402

TEMP, FAN, VOL, POWER = "HVAC_TEMPERATURE_CONTROL", "HVAC_FAN_CONTROL", "AUDIO_VOLUME_CONTROL", "HVAC_POWER_CONTROL"
ASAD, UZMA = "ur-PK-AsadNeural", "ur-PK-UzmaNeural"
# No en-PK voice exists in edge-tts; en-IN is the closest South Asian English it offers.
EN_PK_M, EN_PK_F, EN_GB, EN_IN = "en-IN-PrabhatNeural", "en-IN-NeerjaExpressiveNeural", "en-GB-RyanNeural", "en-IN-NeerjaNeural"


def cmd(prop, value):
    return {"kind": "COMMAND", "property": prop, "value": value}


NO = {"kind": "NOT_COMMAND"}

# id, register, asr language, voice, spoken text, expectation
CLIPS = [
    # ---- English commands
    ("ho-en-temp", "EN", "en", EN_PK_M, "Temperature twenty three.", cmd(TEMP, 23)),
    ("ho-en-fan", "EN", "en", EN_GB, "Put the fan on five.", cmd(FAN, 5)),
    ("ho-en-fan2", "EN", "en", EN_PK_F, "Fan speed two.", cmd(FAN, 2)),
    ("ho-en-vol", "EN", "en", EN_IN, "Volume sixty.", cmd(VOL, 60)),
    ("ho-en-off", "EN", "en", EN_GB, "Switch the AC off.", cmd(POWER, 0)),
    ("ho-en-on", "EN", "en", EN_PK_F, "Turn the climate on.", cmd(POWER, 1)),
    # ---- English, must decline
    ("ho-en-neg", "EN", "en", EN_PK_M, "Don't turn off the AC.", NO),
    ("ho-en-two", "EN", "en", EN_GB, "Set the fan to two and the volume to twenty.", NO),
    ("ho-en-relative", "EN", "en", EN_IN, "Make the fan a little faster.", NO),
    ("ho-en-question", "EN", "en", EN_PK_F, "Is the AC on?", NO),
    ("ho-en-question2", "EN", "en", EN_GB, "What's the volume at?", NO),
    ("ho-en-seat", "EN", "en", EN_PK_M, "Set the seat fan to three.", NO),
    ("ho-en-rear", "EN", "en", EN_IN, "Set the rear temperature to twenty.", NO),
    ("ho-en-delay", "EN", "en", EN_PK_F, "Turn the AC off after five minutes.", NO),
    # ---- Urdu commands
    ("ho-ur-temp", "UR_SCRIPT", "ur", UZMA, "درجہ حرارت 24 کر دیجیے۔", cmd(TEMP, 24)),
    ("ho-ur-fan", "UR_SCRIPT", "ur", ASAD, "پنکھا 2 پر کر دو۔", cmd(FAN, 2)),
    ("ho-ur-vol", "UR_SCRIPT", "ur", UZMA, "آواز کو 35 کر دیں۔", cmd(VOL, 35)),
    ("ho-ur-off", "UR_SCRIPT", "ur", ASAD, "اے سی بند کر دیں۔", cmd(POWER, 0)),
    ("ho-ur-on", "UR_SCRIPT", "ur", UZMA, "اے سی چلا دیں۔", cmd(POWER, 1)),
    # ---- Urdu, must decline
    ("ho-ur-neg", "UR_SCRIPT", "ur", ASAD, "اے سی بند مت کرو۔", NO),
    ("ho-ur-question", "UR_SCRIPT", "ur", UZMA, "کیا اے سی چل رہا ہے؟", NO),
    ("ho-ur-relative", "UR_SCRIPT", "ur", ASAD, "آواز تھوڑی کم کر دیں۔", NO),
    ("ho-ur-seat", "UR_SCRIPT", "ur", UZMA, "سیٹ کی ہیٹنگ 2 کر دو۔", NO),
    ("ho-ur-two", "UR_SCRIPT", "ur", ASAD, "پنکھا 3 اور درجہ حرارت 20 کر دو۔", NO),
    ("ho-ur-if", "UR_SCRIPT", "ur", UZMA, "اگر گرمی لگے تو اے سی 22 کر دینا۔", NO),
    ("ho-ur-window", "UR_SCRIPT", "ur", ASAD, "شیشہ بند کر دیں۔", NO),
    ("ho-ur-past", "UR_SCRIPT", "ur", UZMA, "میں نے آواز 20 کر دی تھی۔", NO),
    ("ho-ur-song", "UR_SCRIPT", "ur", ASAD, "گانا 3 لگا دو۔", NO),
    # ---- Urdu-English mix
    ("ho-mix-temp", "MIXED", "ur", ASAD, "AC 25 پر کر دو۔", cmd(TEMP, 25)),
    ("ho-mix-fan", "MIXED", "ur", UZMA, "fan 4 پر کر دیں۔", cmd(FAN, 4)),
    ("ho-mix-vol", "MIXED", "ur", ASAD, "volume 15 کر دو۔", cmd(VOL, 15)),
    ("ho-mix-off", "MIXED", "ur", UZMA, "AC off کر دو۔", cmd(POWER, 0)),
    ("ho-mix-acspeed", "MIXED", "ur", ASAD, "AC کی speed 2 کر دو۔", NO),
    ("ho-mix-delay", "MIXED", "ur", UZMA, "volume 5 منٹ بعد کم کر دو۔", NO),
    # ---- Roman Urdu, through an English-language recognizer setting
    ("ho-ru-temp", "ROMAN_UR", "en", EN_IN, "temperature 20 kar do", cmd(TEMP, 20)),
    ("ho-ru-fan", "ROMAN_UR", "en", EN_PK_M, "pankha 1 kar do", cmd(FAN, 1)),
    ("ho-ru-neg", "ROMAN_UR", "en", EN_IN, "AC abhi band mat karo", NO),
]


async def synth_with_retries(voice: str, text: str, attempts: int = 5) -> bytes:
    # The online service drops the occasional request; a fixture build should not stop for one.
    for attempt in range(1, attempts + 1):
        try:
            return await synth(voice, text)
        except Exception:
            if attempt == attempts:
                raise
            await asyncio.sleep(3 * attempt)


async def main(out_dir: str) -> None:
    os.makedirs(out_dir, exist_ok=True)
    manifest = []
    for cid, register, asr_language, voice, text, expected in CLIPS:
        pcm = to_pcm16(await synth_with_retries(voice, text))
        write_wav(os.path.join(out_dir, cid + ".wav"), pcm)
        manifest.append({"id": cid, "file": cid + ".wav", "register": register, "asrLanguage": asr_language,
                         "voice": voice, "text": text, "expected": expected,
                         "durationMs": int(len(pcm) * 1000 / RATE)})
        print(f"{cid}: {len(pcm) / RATE:.2f}s  {voice}")
    doc = {"version": "audio-holdout-v1", "sampleRateHz": RATE, "source": "edge-tts neural voices (synthetic)",
           "clips": manifest}
    with open(os.path.join(out_dir, "manifest.json"), "w", encoding="utf-8", newline="\n") as f:
        json.dump(doc, f, ensure_ascii=False, indent=2)
        f.write("\n")


if __name__ == "__main__":
    sys.stdout.reconfigure(encoding="utf-8")
    asyncio.run(main(sys.argv[1] if len(sys.argv) > 1 else "eval/audio-holdout"))
