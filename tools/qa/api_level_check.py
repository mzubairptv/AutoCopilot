"""Platform-API level check for an APK: does OUR code call anything newer than the APK's minSdk?

Why this exists: the head-unit build (-Paaos.vehicleSource=OBD_ADAPTER) declares minSdk 31, but most
of the code it ships lives in plain Kotlin/JVM modules (:app, :agent, :rag, ...), where Android
lint's NewApi check never runs. A Java 11-17 API in one of them (java.nio.file.Path.of was the
first, found on an Android 13 emulator, cloud run 39946200055) compiles cleanly and then throws
NoSuchMethodError on Android 12/13.

How: every classes*.dex in the APK is disassembled with the SDK's dexdump; for each class under
--package (our code only, so a library's SDK_INT-guarded call is not flagged), every invoked method
and every referenced platform class is resolved against the SDK's api-versions.xml (walking
extends/implements for inherited methods). A java/javax reference that does not exist at all on
Android, or whose `since` is above --min-sdk, is a violation.

Usage: python api_level_check.py --apk <apk> --api-versions <api-versions.xml> --dexdump <dexdump>
                                 --min-sdk 31 [--package com/aurocopilot/] [--allow <prefix> ...]
Exit 1 when a violation is found (each printed with the class that makes the call).

--allow takes a class/package prefix, or an exact `class#method(sig)` optionally limited to one
calling class with `@caller/Class`, for references that are deliberate without being in the public SDK
database, each with a stated reason in the caller (CI): `android/car/` is the Automotive platform
library (present on AAOS images, never bound by the head-unit build) and `java/net/http/` is the
JVM-only eval transport (LlamaServerInference; device builds bind the HttpURLConnection one).
"""
import argparse
import re
import subprocess
import sys
import tempfile
import xml.etree.ElementTree as ET
import zipfile
from pathlib import Path

INVOKE = re.compile(r"invoke-\w+(?:/range)? \{[^}]*\}, (L[^;]+;)\.([^:]+):(\([^)]*\)\S+)")
TYPE_REF = re.compile(r"(?:new-instance|const-class|check-cast|instance-of) [^,]+, (L[^;]+;)")
CLASS_HDR = re.compile(r"^\s*Class descriptor\s*:\s*'(L[^;]+;)'")


def load_api(path):
    classes = {}
    for cls in ET.parse(path).getroot().iter("class"):
        name = cls.get("name")
        since = float(cls.get("since", "1"))
        methods = {m.get("name"): float(m.get("since", since)) for m in cls.findall("method")}
        parents = [e.get("name") for e in cls.findall("extends")] + [i.get("name") for i in cls.findall("implements")]
        classes[name] = (since, methods, parents)
    return classes


def method_since(api, cls, sig, seen=None):
    """The API level at which cls#sig is available, walking supertypes; None if it never exists."""
    seen = seen or set()
    if cls in seen or cls not in api:
        return None
    seen.add(cls)
    since, methods, parents = api[cls]
    if sig in methods:
        return max(since, methods[sig])
    best = None
    for p in parents:
        s = method_since(api, p, sig, seen)
        if s is not None and (best is None or s < best):
            best = s
    return best


def allowed(rule, ref, caller):
    """A class/package rule is a prefix; a `class#method(sig)` rule must match EXACTLY, and an
    optional `@caller/Class` suffix limits it to that calling class (guardian review, ADR-101)."""
    target, _, only_from = rule.partition("@")
    if only_from and caller != only_from:
        return False
    return ref == target if "#" in target else ref.startswith(target)


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--apk", required=True)
    ap.add_argument("--api-versions", required=True)
    ap.add_argument("--dexdump", required=True)
    ap.add_argument("--min-sdk", type=int, required=True)
    ap.add_argument("--package", default="com/aurocopilot/")
    ap.add_argument("--allow", action="append", default=[])
    a = ap.parse_args()

    api = load_api(a.api_versions)
    ours = "L" + a.package
    violations = {}
    scanned = 0
    with tempfile.TemporaryDirectory() as tmp, zipfile.ZipFile(a.apk) as z:
        for name in sorted(n for n in z.namelist() if re.fullmatch(r"classes\d*\.dex", n)):
            dex = Path(tmp) / name
            dex.write_bytes(z.read(name))
            proc = subprocess.Popen([a.dexdump, "-d", str(dex)], stdout=subprocess.PIPE,
                                    stderr=subprocess.DEVNULL, text=True, errors="replace")
            current = None
            for line in proc.stdout:
                m = CLASS_HDR.match(line)
                if m:
                    current = m.group(1)
                    if current.startswith(ours):
                        scanned += 1
                    continue
                if not current or not current.startswith(ours):
                    continue
                refs = []
                m = INVOKE.search(line)
                if m:
                    refs.append((m.group(1)[1:-1], m.group(2) + m.group(3)))
                m = TYPE_REF.search(line)
                if m:
                    refs.append((m.group(1)[1:-1], None))
                for cls, sig in refs:
                    if not (cls.startswith("java/") or cls.startswith("javax/") or cls.startswith("android/")):
                        continue
                    ref = f"{cls}#{sig}" if sig else cls
                    if any(allowed(rule, ref, current[1:-1]) for rule in a.allow):
                        continue
                    if cls not in api:
                        problem = "class does not exist on Android"
                    elif sig is None:
                        if api[cls][0] <= a.min_sdk:
                            continue
                        problem = f"class since API {api[cls][0]}"
                    else:
                        since = method_since(api, cls, sig)
                        if since is not None and since <= a.min_sdk:
                            continue
                        problem = "method does not exist on Android" if since is None else f"since API {since}"
                    key = f"{cls}#{sig or '<class>'}"
                    violations.setdefault(key, (problem, set()))[1].add(current[1:-1])
            proc.wait()

    print(f"scanned {scanned} classes under {a.package} against minSdk {a.min_sdk}"
          f"{' (allowed: ' + ', '.join(a.allow) + ')' if a.allow else ''}")
    if not violations:
        print("OK: no platform API above the minimum SDK is referenced by our code")
        return 0
    print(f"FAIL: {len(violations)} platform API(s) above minSdk {a.min_sdk}:")
    for key, (problem, callers) in sorted(violations.items()):
        print(f"  {key}  [{problem}]")
        for c in sorted(callers)[:6]:
            print(f"      called from {c}")
    return 1


if __name__ == "__main__":
    sys.exit(main())
