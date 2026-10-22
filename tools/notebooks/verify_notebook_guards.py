"""Rung-28 verification harness for tools/notebooks/01-dataset-prep.ipynb's guards.

Runs the notebook's PURE-LOGIC cells (config, blocklist, mapping, synthesis, dedupe/guard)
in a namespace with the network/Colab cells stubbed out, then asserts the behaviours the
tester flagged as load-bearing. This is a dev-host check, not a Colab run: it proves the
guards behave as documented, not that the datasets load.
"""
import json
import shutil
import sys
from pathlib import Path


def _cleanup():
    """Remove the artifacts the notebook cells write (sft_data/, the contract copy).

    The cells under test really do write files; the check is self-cleaning so running it
    never leaves anything behind in the repo. The copy of the contract is restored by the
    caller before the run (see the README), so removing it here is correct."""
    for p in (Path("sft_data"), Path("slm_contract.json")):
        if p.is_dir():
            shutil.rmtree(p, ignore_errors=True)
        elif p.exists():
            p.unlink()

NB = Path("01-dataset-prep.ipynb")
cells = [c for c in json.loads(NB.read_text(encoding="utf-8"))["cells"] if c["cell_type"] == "code"]

# The notebook's first cell expects slm_contract.json beside it (as a Colab upload would be);
# supply it from the repo copy so the check is one command with no manual setup.
shutil.copy(Path("contract") / "slm_contract.json", "slm_contract.json")

ns = {"__name__": "__main__"}

STUB = """
ds1 = {'train': []}
ds3 = {'train': []}
data_files = []
resolved_revisions = {}
"""

failures = []


def check(cond, label):
    if cond:
        print(f"  PASS  {label}")
    else:
        print(f"  FAIL  {label}")
        failures.append(label)


print("executing notebook cells (network/Colab cells stubbed):")
for i, c in enumerate(cells):
    src = "".join(c["source"])
    if src.lstrip().startswith("!"):          # pip installs
        print(f"  skip cell {i}: shell magic")
        continue
    if "load_dataset(" in src:                 # the loader cell
        exec(STUB, ns)
        print(f"  stub cell {i}: dataset loading")
        continue
    if "import pandas" in src:                 # coverage matrix needs pandas
        print(f"  skip cell {i}: pandas not required for the guard check")
        continue
    if "df['shape']" in src and "df" not in ns:
        # the export cell consumes the coverage cell's DataFrame; supply the minimal shape
        # mapping instead of pulling pandas in (the export path itself is what we exercise)
        ns["df"] = {"shape": [
            "CLARIFY_GATED" if json.loads(e["response"])["ambiguityState"] == "NEEDS_CLARIFICATION"
            else "HONEST_NULL" if json.loads(e["response"])["requestedTool"] is None
            else "tool" for e in ns["final"]
        ]}
        print(f"  stub cell {i}: df supplied without pandas")
    try:
        exec(src, ns)
        print(f"  exec cell {i}: ok")
    except Exception as e:
        print(f"  exec cell {i}: FAILED -> {type(e).__name__}: {e}")
        failures.append(f"cell {i} raised {type(e).__name__}")

print()
print("assertions:")
if failures:
    print("  (cells failed to execute — assertions skipped)")
else:
    is_contaminated = ns["is_contaminated"]
    final = ns["final"]
    shapes = ns["shapes"]

    # 1. the guard does not trip on a legitimately distinct unsupported request (the 0.75 case)
    check(is_contaminated("turn on the wipers") is None,
          "guard: 'turn on the wipers' vs 'turn on the ac' stays under threshold")

    # 2. it DOES trip on an eval row
    check(is_contaminated("turn on the interior lights") is not None,
          "guard: exact eval row is caught")
    check(is_contaminated("roll down the windows") is not None,
          "guard: another exact eval row is caught")

    # 3. both refusal shapes exist in the dataset (the tester's Major #1)
    rows = [json.loads(e["response"]) for e in final]
    hon = [r for r in rows if r["requestedTool"] is None and r["ambiguityState"] == "UNRESOLVED"
           and r["responseMode"] == "SILENT"]
    cla = [r for r in rows if r["requestedTool"] is None and r["ambiguityState"] == "NEEDS_CLARIFICATION"
           and r["responseMode"] == "ASK_CLARIFICATION"]
    check(len(hon) == 18, f"HONEST_NULL shape count == 18 (6 domains x 3 registers); got {len(hon)}")
    check(len(cla) == 8, f"CLARIFY_GATED shape count == 8; got {len(cla)}")
    check(all(r["ambiguityState"] != "NEEDS_CLARIFICATION" or r["requestedTool"] is None
              for r in rows), "no ambiguous row carries a tool")

    # 4. no ambiguous row was given the silence shape (the exact defect the tester found)
    check(not any(r["ambiguityState"] == "NEEDS_CLARIFICATION" and r["responseMode"] == "SILENT"
                  for r in rows), "no ambiguous row answers with SILENT")

    # 5. every synth row survived the contamination guard
    check(shapes.get("HONEST_NULL shape", 0) == 18 and shapes.get("CLARIFY_GATED shape", 0) == 8,
          f"shape census after synthesis == 18/8; got {dict(shapes)}")

    # 6. the dedupe/conflict guard left exactly the synthesized set (no sources were loaded)
    check(len(final) == 26, f"final example count == 26; got {len(final)}")

    # 7. the 0.40 overlap claim in the notebook's own comment is true
    n = ns["norm"]("move the seat back")
    ws = set(n.split())
    eval_seat = set(ns["norm"]("turn on the seat heating").split())
    ratio = len(ws & eval_seat) / max(len(ws), len(eval_seat))
    check(abs(ratio - 0.4) < 1e-9, f"seat-position vs seat-heating overlap == 0.40 (computed {ratio:.2f})")

    # 8. ADR-094: training targets the runtime grammar (iteration 4) cannot emit are dropped
    gv = ns["grammar_violation"]
    check(gv({"current_temperature": 22}) is not None, "grammar: an invented argument key is refused")
    check(gv({"power": "ON"}) is not None, "grammar: a string where the grammar wants a boolean is refused")
    check(gv({"zone": "BACK_SEAT"}) is not None, "grammar: a value outside its enum is refused")
    check(gv({"temperature": 22, "zone": "DRIVER"}) is None and gv({}) is None, "grammar: declared names and types pass")
    before = sum(v for k, v in ns["dropped"].items() if k.startswith("grammar:"))
    ns["add_example"]("power the climate system on, adr094 probe", "set_hvac_power", {"power": "ON"}, "set_hvac_power")
    after = sum(v for k, v in ns["dropped"].items() if k.startswith("grammar:"))
    check(after == before + 1, "grammar: add_example drops and counts an ungrammatical target")

print()
_cleanup()
if failures:
    print(f"VERIFICATION FAILED ({len(failures)}):")
    for f in failures:
        print(" -", f)
    sys.exit(1)
print("VERIFICATION PASSED — notebook 01's guards behave as documented")
