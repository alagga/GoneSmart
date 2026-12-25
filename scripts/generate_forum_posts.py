#!/usr/bin/env python3
from __future__ import annotations

import argparse
import re
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
FORUM_DIR = ROOT / "docs/forum"
THREAD_TEMPLATE = FORUM_DIR / "THREAD_START_TEMPLATE.bbcode"
THREAD_OUTPUT = FORUM_DIR / "THREAD_START.bbcode"
REPLY_OUTPUT = FORUM_DIR / "LATEST_RELEASE_REPLY.bbcode"

FORBIDDEN_PROBOARDS_MARKUP = (
    "[list",
    "[/list]",
    "[*]",
    "[ul]",
    "[/ul]",
    "[li]",
    "[/li]",
    "<ul",
    "</ul",
    "<li",
    "</li",
    "<b",
    "</b",
)


def read_version() -> str:
    text = (ROOT / "app/build.gradle.kts").read_text(encoding="utf-8")
    match = re.search(r'versionName\s*=\s*"([^"]+)"', text)
    if not match:
        raise RuntimeError("Could not find versionName in app/build.gradle.kts")
    return match.group(1)


def read_tested_gmmp() -> str:
    text = (ROOT / "app/src/main/java/io/github/alagga/gonesmart/GmmpCompatibilityPolicy.kt").read_text(encoding="utf-8")
    match = re.search(r'TESTED_VERSION\s*=\s*"([^"]+)"', text)
    if not match:
        raise RuntimeError("Could not find GmmpCompatibilityPolicy.TESTED_VERSION")
    return match.group(1)


def inline_bbcode(text: str) -> str:
    text = re.sub(r'\[([^]]+)\]\((https?://[^)]+)\)', r'[url=\2]\1[/url]', text)
    text = re.sub(r'\*\*([^*]+)\*\*', r'[b]\1[/b]', text)
    text = re.sub(r'(?<!\*)\*([^*]+)\*(?!\*)', r'[i]\1[/i]', text)
    text = text.replace('`', '')
    return text


def validate_proboards_copy(text: str, label: str) -> None:
    lower = text.lower()
    found = [token for token in FORBIDDEN_PROBOARDS_MARKUP if token in lower]
    if found:
        raise RuntimeError(
            f"{label} contains forum markup that is intentionally avoided for ProBoards paste compatibility: "
            + ", ".join(found)
        )

    if text.count("[b]") != text.count("[/b]"):
        raise RuntimeError(f"{label} contains unbalanced [b] tags")
    if text.count("[i]") != text.count("[/i]"):
        raise RuntimeError(f"{label} contains unbalanced [i] tags")
    if text.count("[url=") != text.count("[/url]"):
        raise RuntimeError(f"{label} contains unbalanced [url] tags")


def markdown_release_to_bbcode(markdown: str) -> str:
    out: list[str] = []
    skip_section = False

    for raw in markdown.splitlines():
        line = raw.rstrip()
        if line.startswith("# "):
            continue
        if line.startswith("## "):
            title = line[3:].strip()
            skip_section = title.lower() == "installation"
            if skip_section:
                continue
            out.extend(["", f"[b]{inline_bbcode(title)}[/b]", ""])
            continue
        if skip_section:
            continue
        if line.startswith("### "):
            out.extend(["", f"[b]{inline_bbcode(line[4:].strip())}[/b]", ""])
            continue
        if line.startswith("- "):
            out.append(f"• {inline_bbcode(line[2:].strip())}")
            continue
        if not line or line == "---":
            if out and out[-1] != "":
                out.append("")
            continue
        out.append(inline_bbcode(line))

    while out and out[-1] == "":
        out.pop()
    return "\n".join(out).strip()


def release_screenshots(version: str) -> str:
    """Optional checked-in release-only gallery; never change the first post."""
    manifest = FORUM_DIR / "RELEASE_SCREENSHOTS.json"
    if not manifest.exists():
        return ""
    import json
    data = json.loads(manifest.read_text(encoding="utf-8"))
    if data["version"] != version:
        return ""
    links = []
    root = f"assets/screenshots/v{version}"
    raw = f"https://raw.githubusercontent.com/alagga/GoneSmart/v{version}"
    for name in data["images"]:
        if not re.fullmatch(r"[a-z0-9-]+[.]jpg", name):
            raise RuntimeError(f"Invalid screenshot filename: {name}")
        full = f"{root}/gonesmart/{name}"
        preview = f"{root}/previews/gonesmart/{name}"
        for path in (full, preview):
            if not (ROOT / path).is_file():
                raise RuntimeError(f"Missing release screenshot: {path}")
        links.append(f"[url={raw}/{full}][img width=99 height=220]{raw}/{preview}[/img][/url]")
    rows = [" ".join(links[i:i+4]) for i in range(0, len(links), 4)]
    return "\n".join(["[b]GMMP Wrapped screenshots[/b]", "", *rows]) if rows else ""


def render() -> tuple[str, str]:
    version = read_version()
    tested_gmmp = read_tested_gmmp()
    release_url = f"https://github.com/alagga/GoneSmart/releases/tag/v{version}"

    thread = THREAD_TEMPLATE.read_text(encoding="utf-8")
    thread = (
        thread.replace("{{VERSION}}", version)
        .replace("{{TESTED_GMMP}}", tested_gmmp)
        .replace("{{RELEASE_URL}}", release_url)
    )

    notes = (ROOT / "RELEASE_NOTES.md").read_text(encoding="utf-8")
    body = markdown_release_to_bbcode(notes)
    is_prerelease = "-" in version
    release_label = "pre-release" if is_prerelease else "released"
    availability = "The new pre-release is now available for testing." if is_prerelease else "The new release is now available."
    reply = f"""[b]GoneSmart v{version} {release_label}[/b]

{availability} I've updated the first post with the current compatibility information as well.

[b]GitHub release / APK:[/b]
[url={release_url}]{release_url}[/url]

{body}
"""

    screenshots = release_screenshots(version)
    if screenshots:
        reply = reply.rstrip() + "\n\n" + screenshots + "\n"
    thread = thread.rstrip() + "\n"
    reply = reply.rstrip() + "\n"
    validate_proboards_copy(thread, "THREAD_START.bbcode")
    validate_proboards_copy(reply, "LATEST_RELEASE_REPLY.bbcode")
    return thread, reply


def main() -> int:
    parser = argparse.ArgumentParser(description="Generate copy-ready BBCode for the GMMP forum thread.")
    parser.add_argument("--check", action="store_true", help="Fail if committed generated files are stale.")
    args = parser.parse_args()

    thread, reply = render()
    expected = {THREAD_OUTPUT: thread, REPLY_OUTPUT: reply}

    # Keep unpublished previews separate from the current release and thread.
    for draft in (ROOT / "docs").glob("RELEASE_*_DRAFT.md"):
        notes = draft.read_text(encoding="utf-8")
        match = re.match(r"^# GoneSmart v(\d+\.\d+\.\d+) \(draft\)$", notes, re.MULTILINE)
        if not match:
            continue
        version = match.group(1)
        preview = FORUM_DIR / f"v{version}-draft.bbcode"
        content = f"[b]GoneSmart v{version}[/b]\n\n{markdown_release_to_bbcode(notes)}\n"
        validate_proboards_copy(content, preview.name)
        expected[preview] = content

    if args.check:
        stale = []
        for path, content in expected.items():
            if not path.exists() or path.read_text(encoding="utf-8") != content:
                stale.append(path.relative_to(ROOT))
        if stale:
            print("Forum copy is stale. Run: python3 scripts/generate_forum_posts.py", file=sys.stderr)
            for path in stale:
                print(f" - {path}", file=sys.stderr)
            return 1
        print("Forum copy is up to date and uses the conservative ProBoards-safe format.")
        return 0

    for path, content in expected.items():
        path.write_text(content, encoding="utf-8")
        print(f"Wrote {path.relative_to(ROOT)}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
