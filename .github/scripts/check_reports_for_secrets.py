#!/usr/bin/env python3
"""Fail when a secret's value appears in test report folders before they are uploaded.

GitHub masks secrets in job logs only, not inside uploaded artifacts, and the
Playwright HTML report hides its data in a base64 zip inside index.html, so a
plain grep of the folder misses it.

Usage: REPORT_SCAN_VARS=OPENAI_API_KEY,ANTHROPIC_API_KEY check_reports_for_secrets.py DIR [DIR ...]
"""

import base64
import io
import os
import re
import sys
import zipfile

MIN_SECRET_LENGTH = 16
MAX_DEPTH = 6
EMBEDDED_ZIP = re.compile(rb"data:application/zip;base64,([A-Za-z0-9+/=]+)")


class NestedTooDeep(Exception):
    pass


def load_watched_values() -> dict[str, bytes]:
    names = [
        n.strip()
        for n in os.environ.get("REPORT_SCAN_VARS", "").split(",")
        if n.strip()
    ]
    return {
        name: value.encode()
        for name in names
        if len(value := os.environ.get(name, "")) >= MIN_SECRET_LENGTH
    }


def scan(
    path: str,
    data: bytes,
    watched: dict[str, bytes],
    found: set[tuple[str, str]],
    depth: int = 0,
) -> None:
    if depth > MAX_DEPTH:
        raise NestedTooDeep(path)
    if data[:2] == b"PK":
        try:
            with zipfile.ZipFile(io.BytesIO(data)) as archive:
                for info in archive.infolist():
                    if not info.is_dir():
                        scan(
                            f"{path}!{info.filename}",
                            archive.read(info),
                            watched,
                            found,
                            depth + 1,
                        )
            return
        except zipfile.BadZipFile:
            pass
    for match in EMBEDDED_ZIP.finditer(data):
        try:
            decoded = base64.b64decode(match.group(1))
        except ValueError:
            continue
        scan(f"{path}#embedded", decoded, watched, found, depth + 1)
    for name, value in watched.items():
        if value in data:
            found.add((name, path))


def main() -> int:
    watched = load_watched_values()
    if not watched:
        print("No secret values to look for; skipping.")
        return 0
    found: set[tuple[str, str]] = set()
    files = 0
    try:
        for root_dir in sys.argv[1:]:
            for dirpath, _, filenames in os.walk(root_dir):
                for filename in filenames:
                    path = os.path.join(dirpath, filename)
                    with open(path, "rb") as f:
                        scan(path, f.read(), watched, found)
                    files += 1
    except NestedTooDeep as err:
        print(
            f"::error::{err} is nested more than {MAX_DEPTH} archives deep, so it was not checked."
        )
        print("Not uploading these reports: they could not be fully checked.")
        return 1
    for name, path in sorted(found):
        print(f"::error::{name} appears in {path}")
    if found:
        print("Not uploading these reports: they would publish the secret.")
        return 1
    print(f"Checked {files} files for {len(watched)} secret(s): none found.")
    return 0


if __name__ == "__main__":
    sys.exit(main())
