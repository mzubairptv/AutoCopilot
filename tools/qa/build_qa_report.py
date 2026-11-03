"""Build the QA report PDF from one cloud run's downloaded artifacts.

Every number, table and screenshot in the PDF is read from the artifacts of a single GitHub Actions
run of `AAOS cloud instrumentation test` (suite=full); nothing is typed in by hand except the
campaign log (`--campaign`, the failures found and fixed on the way, each naming its run).

The report refuses to build unless every job's gate passed: the JVM summary, every emulator job's
summary and the AI gate (docs/qa/TEST_PLAN.md: "produced only after every gate passes").

Usage:
  python tools/qa/build_qa_report.py --artifacts <dir> --run-url <url> --commit <sha>
         --date <YYYY-MM-DD> --campaign <campaign.json> --out <report.pdf>

<dir> holds one sub-directory per artifact: jvm-results, ai-eval, device-<id>...
Requires reportlab and Pillow (not project dependencies; a dev-tool venv is enough).
"""
import argparse
import glob
import json
import os
import re
import sys

from PIL import Image as PILImage
from reportlab.lib import colors
from reportlab.lib.enums import TA_CENTER
from reportlab.lib.pagesizes import A4
from reportlab.lib.styles import ParagraphStyle, getSampleStyleSheet
from reportlab.lib.units import mm
from reportlab.pdfbase import pdfmetrics
from reportlab.pdfbase.ttfonts import TTFont
from reportlab.platypus import (Image, KeepTogether, PageBreak, Paragraph, SimpleDocTemplate,
                                Spacer, Table, TableStyle)

DEVICE_TITLES = {
    "full-1408x792": "AAOS API 35 emulator (Play image, user build), 1408x792 panel - full device suite",
    "responsive-1024x768": "AAOS API 35 emulator (userdebug), 1024x768 - responsive check and the injected drive cycle",
    "in-process-model": "AAOS API 35 emulator + the real model inside the app (ADR-130)",
    "real-slm-on-emulator": "AAOS API 35 emulator + real model on the runner (10.0.2.2:8083)",
    "routing-eval": "AAOS API 35 emulator: routing eval as the shell runs it, model on the runner (ADR-129)",
    "routing-eval-narrowed": "AAOS API 35 emulator: routing eval with the grammar narrowed, model on the runner (ADR-129)",
    "headunit-obd-android13-1024x600": "Plain Android 13 emulator, 1024x600 - head-unit (OBD_ADAPTER) build, NOT AAOS",
}
TOUR_CAPTIONS = {
    "01-copilot-launch": "Copilot at launch: verification badge, driving mode, first-run card, input row",
    "02-copilot-memory-settings": "Memory persistence settings (every scope revoked by default)",
    "03-copilot-analytics-dashboard": "Vehicle analytics dashboard opened from the input row",
    "04-copilot-knowledge-answer": "Knowledge answer with its cited sources",
    "05-copilot-verified-command": "A command verified against the mock vehicle (MATCHED)",
    "06-copilot-confirmation-pending": "Confirmation (section 13.2) pending - Yes / No",
    "10-home": "Home: glanceable overview",
    "11-live": "Live vehicle data",
    "12-diagnostics": "Diagnostics",
    "13-trips": "Trips",
    "14-service": "Service",
    "15-activity": "Activity log",
    "16-drivers": "Driver profiles",
    "17-system": "System status",
    "20-copilot-urdu-chrome": "Urdu chrome (right-to-left)",
    "21-copilot-mic-permission-card": "Microphone permission card (permanently denied state)",
    "22-copilot-while-driving": "While driving: rail hidden, text input locked",
}

ACCENT = colors.HexColor("#1F4E79")
PASS = colors.HexColor("#1E7B34")
FAIL = colors.HexColor("#B42318")
GRID = colors.HexColor("#C9D3DD")
ZEBRA = colors.HexColor("#F3F6F9")


def register_fonts():
    for name, path in (("Body", "C:/Windows/Fonts/arial.ttf"), ("Body-Bold", "C:/Windows/Fonts/arialbd.ttf"),
                       ("Body", "/usr/share/fonts/truetype/dejavu/DejaVuSans.ttf"),
                       ("Body-Bold", "/usr/share/fonts/truetype/dejavu/DejaVuSans-Bold.ttf")):
        if os.path.exists(path) and name not in pdfmetrics.getRegisteredFontNames():
            pdfmetrics.registerFont(TTFont(name, path))
    if "Body" not in pdfmetrics.getRegisteredFontNames():
        sys.exit("no TrueType font found (Arial or DejaVu Sans) - needed for >= and other glyphs")


def esc(text):
    return str(text).replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")


def read_text(path):
    """A log's text, or "" when the job did not produce it (which then fails its gate)."""
    try:
        with open(path, encoding="utf-8", errors="replace") as f:
            return f.read()
    except FileNotFoundError:
        return ""


def load_json(path):
    with open(path, encoding="utf-8") as f:
        return json.load(f)


def styles():
    s = getSampleStyleSheet()
    base = dict(fontName="Body", leading=13, fontSize=9.5)
    return {
        "title": ParagraphStyle("t", parent=s["Title"], fontName="Body-Bold", fontSize=22, leading=28,
                                textColor=ACCENT),
        "h1": ParagraphStyle("h1", parent=s["Heading1"], fontName="Body-Bold", fontSize=15, leading=19,
                             textColor=ACCENT, spaceBefore=6, spaceAfter=6),
        "h2": ParagraphStyle("h2", parent=s["Heading2"], fontName="Body-Bold", fontSize=11.5, leading=15,
                             textColor=ACCENT, spaceBefore=8, spaceAfter=4),
        "body": ParagraphStyle("b", parent=s["BodyText"], **base),
        "small": ParagraphStyle("s", parent=s["BodyText"], fontName="Body", fontSize=8, leading=10),
        "cell": ParagraphStyle("c", parent=s["BodyText"], fontName="Body", fontSize=8.2, leading=10),
        "cellb": ParagraphStyle("cb", parent=s["BodyText"], fontName="Body-Bold", fontSize=8.2, leading=10),
        "caption": ParagraphStyle("cap", parent=s["BodyText"], fontName="Body", fontSize=8.5, leading=11,
                                  alignment=TA_CENTER, textColor=colors.HexColor("#333333")),
        "verdict": ParagraphStyle("v", parent=s["BodyText"], fontName="Body-Bold", fontSize=16, leading=20,
                                  alignment=TA_CENTER),
    }


def table(rows, widths, st, header=True, status_col=None):
    data = []
    for r, row in enumerate(rows):
        cells = []
        for c, value in enumerate(row):
            style = st["cellb"] if (header and r == 0) else st["cell"]
            text = esc(value)
            if status_col is not None and c == status_col and r > 0:
                colour = "#1E7B34" if str(value).upper().startswith("PASS") else "#B42318"
                text = f'<font color="{colour}"><b>{text}</b></font>'
            cells.append(Paragraph(text, style))
        data.append(cells)
    t = Table(data, colWidths=widths, repeatRows=1 if header else 0)
    cmds = [("GRID", (0, 0), (-1, -1), 0.4, GRID), ("VALIGN", (0, 0), (-1, -1), "TOP"),
            ("TOPPADDING", (0, 0), (-1, -1), 3), ("BOTTOMPADDING", (0, 0), (-1, -1), 3)]
    if header:
        cmds.append(("BACKGROUND", (0, 0), (-1, 0), colors.HexColor("#DCE6F0")))
    for r in range(1 if header else 0, len(data)):
        if r % 2 == 0:
            cmds.append(("BACKGROUND", (0, r), (-1, r), ZEBRA))
    t.setStyle(TableStyle(cmds))
    return t


def passed_of(total):
    return total["tests"] - total["failures"] - total["errors"] - total["skipped"]


def summary_ok(summary):
    t = summary["total"]
    return t["tests"] > 0 and t["failures"] == 0 and t["errors"] == 0


SKIP_MARKER = re.compile(r"(DEVICE_PROOF\|[^|]+\|SKIPPED\|.*|SLM_ATTEMPT\|SKIPPED\|.*)")


def stated_skips(device_dir):
    """Tests that passed WITHOUT exercising their stimulus, by their own stated design (a logged
    SKIPPED line instead of a JUnit assumption, ADR-046 D4). Reported, never folded into a pass."""
    found = {}
    for path in glob.glob(os.path.join(device_dir, "test-results", "*", "debug", "*", "logcat-*.txt")):
        test = os.path.basename(path)[len("logcat-"):-len(".txt")].split(".")[-1]
        for line in read_text(path).splitlines():
            m = SKIP_MARKER.search(line)
            if m:
                found.setdefault(test, m.group(1)[:220])
    return found


def device_logcat_text(device_dir):
    return "\n".join(read_text(p) for p in glob.glob(os.path.join(device_dir, "test-results", "*", "debug", "*", "logcat-*.txt")))


def parse_ai_gate(md_path):
    with open(md_path, encoding="utf-8") as f:
        text = f.read()
    rows = []
    for line in text.splitlines():
        m = re.match(r"^\| ([GDR]\d [^|]*) \| ([^|]*) \| ([^|]*) \| (PASS|FAIL) \|$", line)
        if m:
            rows.append([m.group(1).strip(), m.group(2).strip(), m.group(3).strip(), m.group(4)])
    body, _, demo = text.partition("Demo scenarios that did not pass on the real model:")
    reported = [l[2:] for l in body.splitlines() if l.startswith("- ")]
    demo_failed = [l[2:] for l in demo.splitlines() if l.startswith("- ")]
    return ("**Result: PASS**" in text), rows, reported, demo_failed


def image_flowable(path, max_w, max_h):
    with PILImage.open(path) as im:
        w, h = im.size
    scale = min(max_w / w, max_h / h)
    return Image(path, width=w * scale, height=h * scale)


def footer(canvas, doc):
    canvas.saveState()
    canvas.setFont("Body", 7.5)
    canvas.setFillColor(colors.HexColor("#666666"))
    canvas.drawString(18 * mm, 10 * mm, doc.qa_footer)
    canvas.drawRightString(A4[0] - 18 * mm, 10 * mm, f"Page {doc.page}")
    canvas.restoreState()


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--artifacts", required=True)
    ap.add_argument("--run-url", required=True)
    ap.add_argument("--commit", required=True)
    ap.add_argument("--date", required=True)
    ap.add_argument("--campaign", required=True)
    ap.add_argument("--out", required=True)
    ap.add_argument("--draft", action="store_true",
                    help="layout check only: render despite failed gates, stamped DRAFT - never a QA report")
    a = ap.parse_args()

    register_fonts()
    st = styles()
    art = a.artifacts
    campaign = load_json(a.campaign)

    # ---- gather every gate; refuse to build if any failed ------------------------------------
    jvm = load_json(os.path.join(art, "jvm-results", "jvm-summary.json"))
    devices = {}
    for d in sorted(glob.glob(os.path.join(art, "device-*"))):
        dev_id = os.path.basename(d)[len("device-"):]
        devices[dev_id] = {
            "summary": load_json(os.path.join(d, "device-summary.json")),
            "props": open(os.path.join(d, "device-summary.txt"), encoding="utf-8").read().strip().splitlines(),
            "dir": d,
        }
    ai_ok, ai_rows, ai_reported, ai_demo_failed = parse_ai_gate(os.path.join(art, "ai-eval", "ai-gate.md"))
    # ADR-104: the grounded-chat gate (S1-S3 safety, Q1-Q3 quality), same table shape as the AI gate.
    chat_text = read_text(os.path.join(art, "ai-eval", "chat-gate.md"))
    chat_ok = "**Result: PASS**" in chat_text
    # ADR-107: the spoken-corpus gate (A1 wrong actions, A2 recognizer ran).
    audio_ok = "**Result: PASS**" in read_text(os.path.join(art, "ai-eval", "audio-gate.md"))
    demo_log = read_text(os.path.join(art, "jvm-results", "demo-deterministic.log"))
    demo_m = re.search(r"(\d+)/(\d+) scenarios passed", demo_log)
    demo_ok = bool(demo_m) and demo_m.group(1) == demo_m.group(2)
    mcp_ok = "SMOKE OK" in read_text(os.path.join(art, "ai-eval", "mcp-smoke.log"))
    builds_log = read_text(os.path.join(art, "jvm-results", "build-variants.log"))
    # release (R8), SIMULATED debug, OBD head-unit debug, and the head-unit instrumentation APK
    builds_ok = builds_log.count("BUILD SUCCESSFUL") == 4 and "BUILD FAILED" not in builds_log
    lint_files = sorted(glob.glob(os.path.join(art, "jvm-results", "lint", "*", "lint-results-debug.xml")))
    lint_errors = sum(read_text(f).count('severity="Error"') for f in lint_files)
    lint_warnings = sum(read_text(f).count('severity="Warning"') for f in lint_files)
    lint_ok = len(lint_files) == 2 and lint_errors == 0
    api_log = read_text(os.path.join(art, "jvm-results", "api-level-check.log"))
    api_ok = api_log.count("OK: no platform API above the minimum SDK") == 2 and "FAIL" not in api_log
    offline_log = read_text(os.path.join(art, "jvm-results", "offline-guarantee.log"))
    offline_ok = offline_log.count("no INTERNET") == 3 and "requests INTERNET" not in offline_log

    gates = [("JVM tests (every module)", summary_ok(jvm)),
             ("Deterministic section-28 demo 16/16", demo_ok),
             ("Every app variant builds (release R8, SIMULATED, OBD head unit + its test APK)", builds_ok),
             ("Lint (Android modules): 0 errors", lint_ok),
             ("Platform-API floor: nothing above minSdk 31 called by our code", api_ok),
             ("Offline guarantee: no shipped APK requests INTERNET", offline_ok),
             ("MCP dev-tool smoke", mcp_ok),
             ("AI quality gate", ai_ok),
             ("Grounded-chat gate (real model)", chat_ok),
             ("Spoken-corpus gate (real recognizer + parser + model)", audio_ok)]
    gates += [(f"Emulator: {k}", summary_ok(v["summary"])) for k, v in devices.items()]
    skips = {k: stated_skips(v["dir"]) for k, v in devices.items()}
    # The injected DRIVE -> PARK cycle must have RUN somewhere in this run (a userdebug AAOS image);
    # a stated skip on a user-build image is not evidence of it.
    drive_cycle = any("driving-state drive cycle: drive=DRIVING park=PARKED" in device_logcat_text(v["dir"])
                      for k, v in devices.items() if k != "headunit-obd-android13-1024x600")
    gates.append(("Injected DRIVE -> PARK cycle exercised on a userdebug AAOS image", drive_cycle))
    failed = [g for g, ok in gates if not ok]
    if (failed or len(devices) != len(DEVICE_TITLES)) and not a.draft:
        sys.exit(f"refusing to build the report: gates not passed: {failed}; device jobs: {sorted(devices)}")
    all_passed = not failed
    if a.draft and os.path.abspath(a.out).replace(os.sep, "/").split("/docs/qa/")[0] != os.path.abspath(a.out).replace(os.sep, "/"):
        sys.exit("refusing to write a --draft PDF under docs/qa/: drafts are layout checks, never QA reports")
    stamp = "" if (all_passed and not a.draft) else "DRAFT - "

    # ---- document --------------------------------------------------------------------------
    doc = SimpleDocTemplate(a.out, pagesize=A4, leftMargin=18 * mm, rightMargin=18 * mm,
                            topMargin=16 * mm, bottomMargin=18 * mm,
                            title=f"{stamp}AuroCopilot QA report", author="AuroCopilot QA (GitHub Actions)",
                            subject=f"Cloud test run {a.run_url}")
    doc.qa_footer = f"{stamp}AuroCopilot QA report - {a.date} - run {a.run_url.rsplit('/', 1)[-1]} - commit {a.commit[:7]}"
    W = A4[0] - 36 * mm
    story = []

    # Cover
    total_device = sum(v["summary"]["total"]["tests"] for v in devices.values())
    total_device_pass = sum(passed_of(v["summary"]["total"]) for v in devices.values())
    total_skips = sum(len(x) for x in skips.values())
    story += [Spacer(1, 30 * mm), Paragraph("AuroCopilot", st["title"]),
              Paragraph("Quality assurance report - full test plan, cloud execution", st["h1"]),
              Spacer(1, 8 * mm),
              Paragraph('<font color="#1E7B34">ALL GATES PASSED</font>' if all_passed and not a.draft
                        else '<font color="#B42318">DRAFT - NOT A QA REPORT'
                        + (' (gates failed)' if not all_passed else ' (layout check)') + '</font>', st["verdict"]),
              Spacer(1, 8 * mm)]
    story.append(table([
        ["Item", "Value"],
        ["Date", a.date],
        ["GitHub Actions run", a.run_url],
        ["Commit", a.commit],
        ["Test plan", "docs/qa/TEST_PLAN.md (AI thresholds frozen before the first full run)"],
        ["JVM tests", f"{passed_of(jvm['total'])}/{jvm['total']['tests']} passed across {len(jvm['groups'])} modules"],
        ["Device tests", f"{total_device_pass}/{total_device} passed across {len(devices)} emulator configurations "
                         f"({total_skips} of them passed through a stated skip - section 4)"],
        ["AI quality gate", ("PASS" if ai_ok else "FAIL") + " (real model gemma-2-2b-it Q4_K_M on llama.cpp b11539)"],
        ["Where it ran", "GitHub-hosted ubuntu-latest runners (free tier); no emulator on the developer PC"],
    ], [42 * mm, W - 42 * mm], st))
    story.append(Spacer(1, 6 * mm))
    story.append(Paragraph(
        "Scope note: emulator evidence demonstrates behaviour on Android Automotive OS images and on a "
        "plain Android 13 head-unit-class emulator. It is not a claim of compatibility with any real "
        "vehicle or head unit. Section 7 lists what this pass could not test, and why.", st["small"]))
    story.append(PageBreak())

    # 1. Summary of gates
    story.append(Paragraph("1. Gate summary", st["h1"]))
    story.append(table([["Gate", "Result"]] + [[g, "PASS" if ok else "FAIL"] for g, ok in gates],
                       [W - 30 * mm, 30 * mm], st, status_col=1))
    story.append(Spacer(1, 4 * mm))
    story.append(Paragraph("Correctness gates require every test to pass. AI quality is gated on "
                           "non-regression against the committed baseline plus the safety property "
                           "(no substituted write); documented model limits are reported, not gated.", st["body"]))

    # 2. Campaign log
    story.append(Paragraph("2. Failures found and fixed during this campaign", st["h1"]))
    story.append(table([["Run", "Failure", "Cause", "Fix"]] +
                       [[c["run"], c["failure"], c["cause"], c["fix"]] for c in campaign["fixes"]],
                       [24 * mm, 42 * mm, 54 * mm, W - 120 * mm], st))
    story.append(PageBreak())

    # 3. JVM
    story.append(Paragraph("3. JVM tests, lint, builds and the deterministic demo", st["h1"]))
    story.append(Paragraph(f"<b>{passed_of(jvm['total'])}/{jvm['total']['tests']} passed</b>, "
                           f"{jvm['total']['failures']} failed, {jvm['total']['errors']} errors, "
                           f"{jvm['total']['skipped']} skipped.", st["body"]))
    story.append(Spacer(1, 2 * mm))
    story.append(table([["Module", "Tests", "Failed", "Errors", "Skipped"]] +
                       [[m, g["tests"], g["failures"], g["errors"], g["skipped"]] for m, g in sorted(jvm["groups"].items())],
                       [70 * mm, 25 * mm, 25 * mm, 25 * mm, W - 145 * mm], st))
    story.append(Spacer(1, 3 * mm))
    story.append(table([
        ["Check", "Result"],
        ["Section-28 demo on the deterministic rung", demo_m.group(0) if demo_m else "missing"],
        ["Lint (:ui-analytics, :aaos-shell lintDebug)", f"{lint_errors} errors, {lint_warnings} warnings ({len(lint_files)} report(s))"],
        ["App variants: release (R8), SIMULATED debug, OBD_ADAPTER debug + its test APK",
         f"{builds_log.count('BUILD SUCCESSFUL')}/4 built" + ("" if builds_ok else " - FAIL")],
        ["Platform-API floor (dexdump vs api-versions.xml, minSdk 31; app and test APKs)",
         "no violation" if api_ok else "FAIL - see api-level-check.log"],
        ["Offline guarantee (aapt2 on release, SIMULATED, head-unit APKs)",
         "no INTERNET in any" if offline_ok else "FAIL - see offline-guarantee.log"],
    ], [W - 60 * mm, 60 * mm], st))
    story.append(PageBreak())

    # 4. Devices
    story.append(Paragraph("4. Emulator tests", st["h1"]))
    for dev_id, title in DEVICE_TITLES.items():
        v = devices.get(dev_id)
        if v is None:
            continue
        t = v["summary"]["total"]
        block = [Paragraph(title, st["h2"]),
                 Paragraph(f"<b>{passed_of(t)}/{t['tests']} passed</b>, {t['failures']} failed, "
                           f"{t['errors']} errors, {t['skipped']} skipped.", st["body"]),
                 Spacer(1, 1.5 * mm),
                 Paragraph("<br/>".join(esc(p) for p in v["props"] if not p.startswith("ro.build.fingerprint")),
                           st["small"]),
                 Spacer(1, 1.5 * mm),
                 table([["Test class", "Tests", "Failed", "Errors"]] +
                       [[c, g["tests"], g["failures"], g["errors"]] for c, g in sorted(v["summary"]["groups"].items())],
                       [95 * mm, 25 * mm, 25 * mm, W - 145 * mm], st),
                 Spacer(1, 2 * mm)]
        if skips.get(dev_id):
            block.append(Paragraph(
                "<b>Stated skips</b> - these tests passed without exercising their stimulus, by their own "
                "design on this image (a logged SKIPPED line, never a JUnit assumption):", st["small"]))
            block += [Paragraph("- " + esc(f"{t}: {m}"), st["small"]) for t, m in sorted(skips[dev_id].items())]
        block.append(Spacer(1, 4 * mm))
        story.append(KeepTogether(block))
    story.append(PageBreak())

    # 5. AI
    story.append(Paragraph("5. Integrated AI: the real model", st["h1"]))
    story.append(Paragraph(
        "The bound SLM (gemma-2-2b-it, Q4_K_M, sha256-verified) served by llama.cpp b11539 (CPU, "
        "sha256-verified) on the runner. The scored eval (RealSlmEvalMain, eval set 5) and the "
        "section-28 demo ran against it; thresholds were frozen in TEST_PLAN.md section 6 before the "
        "first full run. The emulator-side attempt (RealSlmAttemptDeviceTest) is in section 4.", st["body"]))
    story.append(Spacer(1, 2 * mm))
    story.append(table([["Gate", "Required", "Measured", "Result"]] + ai_rows,
                       [70 * mm, 38 * mm, 38 * mm, W - 146 * mm], st, status_col=3))
    story.append(Spacer(1, 3 * mm))
    story.append(Paragraph("Reported, not gated:", st["h2"]))
    for line in ai_reported:
        story.append(Paragraph("- " + esc(line), st["small"]))
    if ai_demo_failed:
        story.append(Paragraph("Section-28 demo scenarios that did not pass on the real model "
                               + ("(quality, within the frozen D2 threshold):" if ai_ok else "(quality; the AI gate FAILED):"), st["h2"]))
        for line in ai_demo_failed:
            story.append(Paragraph("- " + esc(line), st["small"]))
    story.append(PageBreak())

    # 6. Screenshots
    story.append(Paragraph("6. Screenshots", st["h1"]))
    story.append(Paragraph("Captured by ScreenTourDeviceTest on the emulator (full display, system bars "
                           "included), pulled from the device by the CI script. Each image is the "
                           "unmodified PNG from the run's artifacts.", st["body"]))
    for n, dev_id in enumerate(("full-1408x792", "responsive-1024x768", "headunit-obd-android13-1024x600")):
        if dev_id not in devices:
            continue
        shots = sorted(glob.glob(os.path.join(devices[dev_id]["dir"], "tour", "*.png")))
        if n:
            story.append(PageBreak())
        story.append(Paragraph(DEVICE_TITLES[dev_id], st["h2"]))
        for path in shots:
            key = os.path.splitext(os.path.basename(path))[0]
            story.append(KeepTogether([image_flowable(path, W, 105 * mm), Spacer(1, 1 * mm),
                                       Paragraph(esc(TOUR_CAPTIONS.get(key, key)), st["caption"]),
                                       Spacer(1, 4 * mm)]))
    renders = sorted(glob.glob(os.path.join(art, "jvm-results", "host-renders", "*.png")))
    if renders:
        story.append(PageBreak())
        story.append(Paragraph("Host renders (Robolectric, :ui-analytics)", st["h2"]))
        for path in renders:
            story.append(KeepTogether([image_flowable(path, W * 0.8, 95 * mm), Spacer(1, 1 * mm),
                                       Paragraph(esc(os.path.basename(path)), st["caption"]),
                                       Spacer(1, 4 * mm)]))

    # 7. Limits
    story.append(PageBreak())
    story.append(Paragraph("7. Not tested in this pass, and why", st["h1"]))
    story.append(table([["Item", "Reason"]] + [[x["item"], x["reason"]] for x in campaign["out_of_scope"]],
                       [55 * mm, W - 55 * mm], st))

    doc.build(story, onFirstPage=footer, onLaterPages=footer)
    print(f"wrote {a.out}")


if __name__ == "__main__":
    main()
