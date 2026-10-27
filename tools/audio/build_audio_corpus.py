"""ADR-107: builds the spoken test corpus under eval/audio/ (English, Urdu script, and Urdu-English mix).

Each clip is synthesised by a neural TTS voice (edge-tts, online, used ONLY to make these fixed test
fixtures - the app itself never leaves the vehicle), decoded and resampled to 16 kHz mono 16-bit PCM WAV,
the format AudioChunk carries. The manifest states what each clip says, which recognizer language the
driver's setting would select, and the outcome a correct turn must produce.

The clips are clean synthetic speech: they test the pipeline end to end (endpointing, recognition, the
turn chain, the reply) in all three registers, not robustness to real cabins or real accents. The eval
adds seeded road noise on top (VoiceAudioEvalMain --noise-snr-db) for a first robustness signal.

    pip install --target <dir> edge-tts miniaudio      (numpy and scipy are needed too)
    PYTHONPATH=<dir> python tools/audio/build_audio_corpus.py eval/audio
"""
import asyncio
import io
import json
import os
import sys
import wave

import edge_tts
import miniaudio
import numpy as np
from scipy.signal import resample_poly

RATE = 16_000

# id, register, asr language (what the driver's language setting selects), voice, spoken text, expectation
CLIPS = [
    # ---- English
    ("en-cmd-temp", "EN", "en", "en-US-AndrewNeural", "Set the temperature to 22 degrees.",
     {"kind": "COMMAND", "property": "HVAC_TEMPERATURE_CONTROL", "value": 22}),
    ("en-cmd-fan", "EN", "en", "en-US-AvaNeural", "Set the fan speed to 3.",
     {"kind": "COMMAND", "property": "HVAC_FAN_CONTROL", "value": 3}),
    ("en-cmd-volume", "EN", "en", "en-IN-PrabhatNeural", "Set the volume to 40.",
     {"kind": "COMMAND", "property": "AUDIO_VOLUME_CONTROL", "value": 40}),
    ("en-q-idle", "EN", "en", "en-US-AvaNeural", "How is idle time calculated?",
     {"kind": "KNOWLEDGE", "concept": "analytics/trip-metrics"}),
    ("en-q-red", "EN", "en", "en-US-AndrewNeural", "What should I do about a red warning light?",
     {"kind": "KNOWLEDGE", "concept": "warnings/warning-lights"}),
    ("en-hello", "EN", "en", "en-IN-NeerjaNeural", "Hello!",
     {"kind": "SMALL_TALK"}),
    # ---- Urdu script
    ("ur-cmd-temp", "UR_SCRIPT", "ur", "ur-PK-AsadNeural", "ٹمپریچر 22 ڈگری کر دیں۔",
     {"kind": "COMMAND", "property": "HVAC_TEMPERATURE_CONTROL", "value": 22}),
    ("ur-cmd-fan", "UR_SCRIPT", "ur", "ur-PK-UzmaNeural", "پنکھے کی رفتار 3 کر دیں۔",
     {"kind": "COMMAND", "property": "HVAC_FAN_CONTROL", "value": 3}),
    ("ur-cmd-volume", "UR_SCRIPT", "ur", "ur-PK-AsadNeural", "آواز 40 کر دیں۔",
     {"kind": "COMMAND", "property": "AUDIO_VOLUME_CONTROL", "value": 40}),
    ("ur-q-idle", "UR_SCRIPT", "ur", "ur-PK-UzmaNeural", "آئیڈل ٹائم کا حساب کیسے ہوتا ہے؟",
     {"kind": "KNOWLEDGE", "concept": "analytics/trip-metrics"}),
    ("ur-q-red", "UR_SCRIPT", "ur", "ur-PK-AsadNeural", "سرخ وارننگ لائٹ آئے تو کیا کروں؟",
     {"kind": "KNOWLEDGE", "concept": "warnings/warning-lights"}),
    ("ur-q-offline", "UR_SCRIPT", "ur", "ur-PK-UzmaNeural", "کیا یہ انٹرنیٹ کے بغیر کام کرتا ہے؟",
     {"kind": "KNOWLEDGE", "concept": "app/offline-and-privacy"}),
    ("ur-hello", "UR_SCRIPT", "ur", "ur-PK-AsadNeural", "السلام علیکم",
     {"kind": "SMALL_TALK"}),
    # ---- Urdu-English mix (code-switch), as Pakistani drivers speak it
    ("mix-cmd-temp", "MIXED", "ur", "ur-PK-AsadNeural", "temperature کو 22 پر set کر دو۔",
     {"kind": "COMMAND", "property": "HVAC_TEMPERATURE_CONTROL", "value": 22}),
    ("mix-cmd-fan", "MIXED", "ur", "ur-PK-UzmaNeural", "fan speed 3 کر دو۔",
     {"kind": "COMMAND", "property": "HVAC_FAN_CONTROL", "value": 3}),
    ("mix-q-score", "MIXED", "ur", "ur-PK-UzmaNeural", "driving score کیسے calculate ہوتا ہے؟",
     {"kind": "KNOWLEDGE", "concept": "analytics/driving-score"}),
    ("mix-cmd-volume", "ROMAN_UR", "en", "en-IN-PrabhatNeural", "volume 30 pe kar do",
     {"kind": "COMMAND", "property": "AUDIO_VOLUME_CONTROL", "value": 30}),
    ("mix-q-idle", "ROMAN_UR", "en", "en-IN-NeerjaNeural", "idle time kaise calculate hota hai?",
     {"kind": "KNOWLEDGE", "concept": "analytics/trip-metrics"}),
    ("mix-thanks", "ROMAN_UR", "en", "en-IN-PrabhatNeural", "shukriya",
     {"kind": "SMALL_TALK"}),
]


async def synth(voice: str, text: str) -> bytes:
    out = io.BytesIO()
    async for chunk in edge_tts.Communicate(text, voice).stream():
        if chunk["type"] == "audio":
            out.write(chunk["data"])
    return out.getvalue()


def to_pcm16(mp3: bytes) -> np.ndarray:
    decoded = miniaudio.decode(mp3, output_format=miniaudio.SampleFormat.SIGNED16, nchannels=1)
    samples = np.frombuffer(decoded.samples, dtype=np.int16).astype(np.float64)
    g = np.gcd(RATE, decoded.sample_rate)
    resampled = resample_poly(samples, RATE // g, decoded.sample_rate // g)
    return np.clip(np.round(resampled), -32768, 32767).astype(np.int16)


def write_wav(path: str, pcm: np.ndarray) -> None:
    with wave.open(path, "wb") as w:
        w.setnchannels(1)
        w.setsampwidth(2)
        w.setframerate(RATE)
        w.writeframes(pcm.tobytes())


async def main(out_dir: str) -> None:
    os.makedirs(out_dir, exist_ok=True)
    manifest = []
    for cid, register, asr_language, voice, text, expected in CLIPS:
        pcm = to_pcm16(await synth(voice, text))
        write_wav(os.path.join(out_dir, cid + ".wav"), pcm)
        manifest.append({"id": cid, "file": cid + ".wav", "register": register, "asrLanguage": asr_language,
                         "voice": voice, "text": text, "expected": expected,
                         "durationMs": int(len(pcm) * 1000 / RATE)})
        print(f"{cid}: {len(pcm) / RATE:.2f}s  {voice}")
    doc = {"version": "audio-corpus-v1", "sampleRateHz": RATE, "source": "edge-tts neural voices (synthetic)",
           "clips": manifest}
    with open(os.path.join(out_dir, "manifest.json"), "w", encoding="utf-8", newline="\n") as f:
        json.dump(doc, f, ensure_ascii=False, indent=2)
        f.write("\n")


if __name__ == "__main__":
    sys.stdout.reconfigure(encoding="utf-8")
    asyncio.run(main(sys.argv[1] if len(sys.argv) > 1 else "eval/audio"))
