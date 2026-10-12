"""Reconcile the JVM gate: sum every module's JUnit XML results.

Run from the repository root after `./gradlew test --rerun-tasks --continue`:

    python .claude/skills/aaos-feature-rung/scripts/count_tests.py [--max-age-minutes 120]

Prints the total, skipped, failed and errored counts, lists any failing suite, and warns about result
files older than --max-age-minutes (a stale file means its module did not run this time, so the total
would silently include an old count).
"""
import argparse
import glob
import os
import re
import sys
import time


def main() -> int:
    parser = argparse.ArgumentParser()
    parser.add_argument("--max-age-minutes", type=float, default=120.0)
    args = parser.parse_args()

    total = skipped = failed = errored = 0
    bad, stale = [], []
    now = time.time()
    for path in glob.glob("**/build/test-results/**/TEST-*.xml", recursive=True):
        with open(path, encoding="utf-8") as f:
            head = f.read(2000)
        m = re.search(r'tests="(\d+)" skipped="(\d+)" failures="(\d+)" errors="(\d+)"', head)
        if not m:
            continue
        t, s, fl, e = map(int, m.groups())
        total, skipped, failed, errored = total + t, skipped + s, failed + fl, errored + e
        if fl or e:
            bad.append(path)
        if (now - os.path.getmtime(path)) / 60.0 > args.max_age_minutes:
            stale.append(path)

    print(f"tests {total}  skipped {skipped}  failures {failed}  errors {errored}")
    for p in bad:
        print(f"  FAILING: {p}")
    if stale:
        print(f"  WARNING: {len(stale)} result file(s) older than {args.max_age_minutes:.0f} min - "
              "their modules may not have run; re-run with --rerun-tasks --continue")
        for p in stale[:10]:
            print(f"    {p}")
    return 1 if (failed or errored) else 0


if __name__ == "__main__":
    sys.exit(main())
