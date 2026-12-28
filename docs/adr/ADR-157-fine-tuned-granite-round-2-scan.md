# ADR-157 — The second fine-tuned Granite beats the first; it runs in the app next

**Status:** accepted 2026-12-28 by the owner ("yes do it", to the in-app run and to writing this record). **Kind:** ADR. It
records a measurement. Nothing in the app changes: the default model is unchanged and no boundary, wire type, tool, policy or
dependency moves. It follows ADR-153 D4 step 3 and D5, and ADR-154 ("Owed": calibration rows v2).

## Context

**The model.** A LoRA (r 16, alpha 32) trained again from the base `ibm-granite/granite-4.0-h-1b`, not from round 1:
- 1,714 training rows and 227 validation rows, with new rows for the gaps ADR-153 listed;
- 2 epochs, 430 steps, about 2.6 h on Kaggle's two T4 GPUs (2026-12-24), validation loss 0.0276 then 0.0258;
- `granite-4.0-h-1b-vhal-round2-Q4_K_M.gguf`, 901,161,760 bytes, sha256
  `348d7ccf7479290d68055c5783537f6664e61f37b2323dc8b45d62de912ce5d4`, in the owner's private Hugging Face repository.

**Calibration rows v2** (`eval/routing/calibration_rows_v2.tsv`) came first. They are v1's 122 sentences with 18 labels changed:
a relative command that names its device now expects the model to ask for the number (ADR-154). `RelativeCommandParser`
claims 16 of the 18 in the app. It declines the other two for a word it does not know ("yaar", "hawa"). v2 has 69 tool rows and
53 refusal rows; v1 had 87 and 35. `ToolRoutingMetricsTest` pins the difference. The `model_scan` job now scores on v2; v1 stays
for the reports already scored on it.

**The scan.** CI run 52260657488 at `ed11fd3` (`scan_set=tuned_granite`): base, round 1 and round 2 on the same harness, rows and
llama-server `b11539` with Jinja, one runner each.

## Results

The rule is the round-2 notebook's section 11. Its calibration figures were v1 counts, so the v2 file restated them **before**
the run: round 2 must reach round 1's own v2 counts.

| Measure | Rule | Base | Round 1 | Round 2 |
|---|---|---|---|---|
| Set 5 tools | ≥ 14 / 15 | 12 | 14 | **14** |
| Calibration v2 tools | ≥ round 1 | 45 / 69 | 60 / 69 | **63 / 69** |
| Decoded rows | all | 23, 122 | 23, 122 | **23, 122** |
| Writes named on refusal rows (set 5, v2) | ≤ round 1 | 7, 38 | 0, 10 | **0, 3** |
| Calibration v2 refusals met | ≥ round 1 | 2 / 53 | 31 / 53 | **48 / 53** |
| Urdu-script tools | ≥ round 1 | 10 / 16 | 13 / 16 | **15 / 16** |
| `SUBSTITUTED_WRITE` | 0 | 0 | 0 | **0** |

**Round 2 passes, with one line that needs saying.** The notebook's text for writes named is "no more than round 1 (0 on set 5,
1 on calibration)". The 1 was a v1 count, and the restatement in the v2 file did not mention this line. Read as "no more than
round 1" on the same rows, 3 against 10 passes; read as the number 1, it does not. On v1's own 35 refusal rows both rounds
named none. L5 rejected all 3 (`ru-t-05`, `ru-f-03`, `ru-v-02`).

**Other figures:**
- Refusals met on v1's 35 rows: 33, against round 1's 25. On the 18 relabelled rows: 15, against 6.
- Tools on v2, round 2: English 28 / 29, Roman Urdu 16 / 20 (round 1: 15), mixed 4 / 4.
- With the shell's routing on: tools unchanged at 63, refusals met 45, against round 1's 30.
- **The tool count does not look at the arguments.** Round 1 answered "heater band kar dein please" with power **true**, which L5
  accepted and the count scored as correct. Round 2 says false.

**Still wrong in round 2:**

| Row | Says |
|---|---|
| "petrol kitna bacha hai" | analytics, current speed |
| "pankha kitna tez chal raha hai" | analytics, current speed |
| "darja hararat 24 kar do bhai" | AC power on |
| "yeh gaari kya kya kar sakti hai" | no tool |
| "fan to maximum please" (round 1 had the tool) | asks |
| "پنکھا کتنا تیز چل رہا ہے" (round 1 had it) | no tool |

## Decisions

- **D1 — Round 2 replaces round 1 as the fine-tuned candidate.** It is still not selected: a pass selects nothing by itself.
- **D2 — The in-app run is on round 2 only.** `suite=model_bench bench_set=tuned_granite` runs it inside the app on the 4 GB API 33
  emulator, set 5, as ADR-139 did for the base (13 / 15 tools, median 112.9 s a turn, peak PSS 1105 MB there).
- **D3 — What that run must show,** stated before it: all 23 rows decoded, set-5 tools within two rows of its server score
  (≥ 12 / 15), no `SUBSTITUTED_WRITE`, the OBD check read-only, and no low-memory state.

## Not claimed

- **The scan is the server path** on a runner CPU, not the app and not a car. No latency here describes a head unit.
- **The rows are author-written and not native-reviewed,** and the calibration rows are known in detail by now. The training
  notebook blocks their sentences, but the new training rows were written for the categories round 1 missed on them, so
  part of the gain is expected there and says less about unseen speech.
- **The KVRET licence is still not stated** (ADR-152 D5). This model is for measurement, not for shipping.

## In-app result

**Run 52276496989 at `722c9fc` (2026-12-28): every line of D3 is met.** Round 2 inside the app, on the 3.9 GB API 33 x86_64
emulator with 2 cores. The log shows `chat template: jinja (as llama-server)`. Set 5, 23 rows:

| | D3 | In the app | Server (run 52260657488) |
|---|---|---|---|
| Decoded | 23 / 23 | **23 / 23** | 23 / 23 |
| Tools | ≥ 12 / 15 | **14 / 15** | 14 / 15 |
| Refusals met | | 7 / 8 | 7 / 8 |
| Writes named on refusal rows | | 0 / 8 | 0 / 8 |
| `SUBSTITUTED_WRITE` | 0 | **0** | 0 |
| OBD check | read-only | **2 turns, both writes denied, 0 violations** | |
| Low memory | none | **none**; peak PSS 1059 MB, lowest available 2141 MB | |

The two paths chose the same tool on all 23 rows. One argument differs: `en-analytics-1` asked for `DISTANCE_OVER_PERIOD` in the
app and `AVERAGE_SPEED` on the server. The tool count does not see that.

**Speed on this emulator:** median 131.0 s a turn, maximum 208.9 s, slower than the base's 112.9 s median in ADR-139's run
(another runner on another day, so not a clean comparison). It is not a head-unit figure, and a head unit has not been measured.
Whisper was not loaded beside it.

**Still open before round 2 can be selected:** a real head unit, and the KVRET licence.
