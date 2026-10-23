"""Summarise JUnit XML results for a CI job: a markdown table (for the step summary) and a JSON
file (for the QA report). Every TEST-*.xml under the given roots is read; a suite is grouped by
the first path component after the root that names a module or a device test class.

Usage: python junit_summary.py --title <title> --json <out.json> --md <out.md> <root> [<root> ...]
Exit 0 always (the gradle step owns pass/fail); a missing result set is reported as such.
"""
import argparse
import glob
import json
import os
import xml.etree.ElementTree as ET


def main() -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument("--title", required=True)
    ap.add_argument("--json", required=True)
    ap.add_argument("--md", required=True)
    ap.add_argument("roots", nargs="+")
    a = ap.parse_args()

    groups = {}
    failures = []
    for root in a.roots:
        for path in sorted(glob.glob(os.path.join(root, "**", "TEST-*.xml"), recursive=True)):
            rel = os.path.relpath(path, root).replace(os.sep, "/")
            group = rel.split("/")[0]
            try:
                tree = ET.parse(path)
            except ET.ParseError as e:
                failures.append({"group": group, "test": rel, "message": f"unparseable XML: {e}"})
                continue
            suites = [tree.getroot()] if tree.getroot().tag == "testsuite" else tree.getroot().findall("testsuite")
            g = groups.setdefault(group, {"tests": 0, "failures": 0, "errors": 0, "skipped": 0, "suites": 0})
            for s in suites:
                g["suites"] += 1
                for k in ("tests", "failures", "errors", "skipped"):
                    g[k] += int(s.get(k, 0))
                for case in s.findall("testcase"):
                    bad = case.find("failure") if case.find("failure") is not None else case.find("error")
                    if bad is not None:
                        msg = (bad.get("message") or bad.text or "").strip().splitlines()
                        failures.append({
                            "group": group,
                            "test": f"{case.get('classname')}.{case.get('name')}",
                            "message": (msg[0] if msg else "")[:400],
                        })

    total = {k: sum(g[k] for g in groups.values()) for k in ("tests", "failures", "errors", "skipped")}
    with open(a.json, "w", encoding="utf-8") as f:
        json.dump({"title": a.title, "groups": groups, "total": total, "failures": failures}, f, indent=2)

    lines = [f"## {a.title}", ""]
    if not groups:
        lines.append("**No test results were found.**")
    else:
        passed = total["tests"] - total["failures"] - total["errors"] - total["skipped"]
        lines.append(f"**{passed}/{total['tests']} passed**, {total['failures']} failed, "
                     f"{total['errors']} errors, {total['skipped']} skipped")
        lines += ["", "| Group | Tests | Failed | Errors | Skipped |", "|---|---|---|---|---|"]
        for name, g in sorted(groups.items()):
            lines.append(f"| {name} | {g['tests']} | {g['failures']} | {g['errors']} | {g['skipped']} |")
        if failures:
            lines += ["", "### Failures", ""] + [f"- `{x['test']}`: {x['message']}" for x in failures]
    text = "\n".join(lines) + "\n"
    with open(a.md, "w", encoding="utf-8") as f:
        f.write(text)
    print(text)
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
