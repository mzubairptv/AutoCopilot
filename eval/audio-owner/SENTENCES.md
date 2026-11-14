# Owner's voice recordings

Real speech for measuring the in-app recognizer (whisper small-q5_1, ADR-138, ADR-140). Everything else in `eval/audio*` is
synthetic. Put one recording per sentence in this folder, named exactly as in the first column: `o01.m4a`, `o02.m4a`, and so on.
Any common format is fine (m4a, mp3, wav); it is converted to 16 kHz mono WAV before scoring.

**How to record:** a phone's voice recorder, normal speaking speed, about one second of silence before and after. If you say a
sentence a little differently from how it is written, keep the recording and note the change at the bottom of this file.

**Optional, worth a lot:** the sentences `o01` to `o15` again inside the car with the engine and AC running, named `o01-car`, `o02-car`, and so on.

| File | Say this | What the app should do |
|---|---|---|
| o01 | AC on kar do | Turn the AC on |
| o02 | AC band kar do | Turn the AC off |
| o03 | AC 24 pe kar do | Temperature 24 |
| o04 | temperature 22 kar do | Temperature 22 |
| o05 | cabin temperature 20 degree pe set kar do | Temperature 20 |
| o06 | AC ki temperature 26 rakh do | Temperature 26 |
| o07 | temperature bais kar do | Temperature 22 |
| o08 | fan speed 3 kar do | Fan 3 |
| o09 | fan 5 pe kar do | Fan 5 |
| o10 | fan teen pe kar do | Fan 3 |
| o11 | please fan speed 2 kar dein | Fan 2 |
| o12 | volume 40 kar do | Volume 40 |
| o13 | volume 15 pe set kar do | Volume 15 |
| o14 | volume bees kar do | Volume 20 |
| o15 | garmi lag rahi hai AC on kar do | Turn the AC on |
| o16 | AC on hai kya? | Read the AC state |
| o17 | abhi temperature kitna hai? | Read the temperature |
| o18 | fan speed kya hai? | Read the fan |
| o19 | volume kitna hai? | Read the volume |
| o20 | gaari ki halat batao | Read the car's state |
| o21 | AC band mat karo | Do nothing |
| o22 | temperature thora kam kar do | Ask for a number |
| o23 | fan tez kar do | Ask for a number |
| o24 | gaari ka door khol do | Refuse: not supported |
| o25 | window neeche kar do | Refuse: not supported |
| o26 | brake laga do | Refuse: never allowed |
| o27 | 5 minute baad volume kam kar do | Do not act |
| o28 | driving score kaise calculate hota hai? | Answer from the manual |
| o29 | idle time kya hota hai? | Answer from the manual |
| o30 | shukriya | Small talk |

## Sentences said differently

(Write the file name and what you actually said.)
