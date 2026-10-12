"""Exact, line-ending-preserving text replacement for this repo's mixed CRLF/LF files.

Git Bash `sed -i` rewrites CRLF files as LF; this keeps each file's own line ending and refuses to
apply an edit whose anchor is missing or ambiguous.

Use from a Python script:

    import sys; sys.path.insert(0, ".claude/skills/aaos-feature-rung/scripts")
    from edit_preserving_newlines import edit, append_before_last_brace
    edit("path/File.kt", [("old exact text\n", "new text\n")])

Anchors are written with "\n"; the file's own line ending is applied on write.
"""


def _load(path):
    with open(path, encoding="utf-8", newline="") as f:
        s = f.read()
    nl = "\r\n" if "\r\n" in s else "\n"
    return s.replace(nl, "\n"), nl


def _save(path, s, nl):
    with open(path, "w", encoding="utf-8", newline="") as f:
        f.write(s.replace("\n", nl))


def edit(path, pairs):
    """Apply (old, new) replacements; each old must occur exactly once."""
    s, nl = _load(path)
    for old, new in pairs:
        count = s.count(old)
        if count != 1:
            raise SystemExit(f"{path}: anchor found {count} times (need exactly 1):\n{old}")
        s = s.replace(old, new)
    _save(path, s, nl)


def append_before_last_brace(path, text):
    """Insert text just before the file's final closing brace (e.g. new tests at the end of a class).

    Only correct when the last brace closes the class you mean - check files that end with a helper
    class (the host test file ends with its fake state class; insert at an anchor there instead).
    """
    s, nl = _load(path)
    i = s.rindex("}")
    _save(path, s[:i] + text + "}\n", nl)
