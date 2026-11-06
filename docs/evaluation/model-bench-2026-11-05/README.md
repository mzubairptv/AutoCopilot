# ADR-130 D3: four models inside the app on a 4 GB emulator

Run <https://github.com/SaadInnovates/AutoCopilot/actions/runs/42079711234>, commit `5295f20`, 2026-11-05. One job per model, each on a
plain Android 13 `google_apis` x86_64 emulator with 4096 MB (3914 MB reported) and 2 cores, running
`InProcessModelBenchmarkDeviceTest` in the head-unit build.

- `slm_eval_*_set5.json`: the set-5 eval report, scored as the committed host reports are.
- `model_bench_*_metrics.json`: memory, latency, cold start, writes named on refusal rows and the OBD check for that job.

**What these are not:** a head unit, an ARM chip, a model in a car, or a selection. The latencies come from 2 emulator cores on a
shared runner. The control (Gemma) scored differently here from its host report, so these scores compare models on this path
only; see ADR-130.
