#!/usr/bin/env python3
"""Fail when a secret's value appears in test report folders before they are uploaded.

GitHub masks secrets in job logs only, not inside uploaded artifacts. Reports can
hold archives, including zips embedded as base64 data URIs, so a plain grep of
the folder is not enough. Screenshots and videos cannot be checked this way: keys
stay out of them because the tests never type real keys into the UI.

Usage: SCAN_SECRET_<NAME>=<value> ... check_reports_for_secrets.py PATH [PATH ...]
Each PATH is a file, a directory or a glob pattern, as in an upload-artifact `path`.
Every SCAN_SECRET_* variable is checked, under the name that follows the prefix.
"""

import base64
import glob
import io
import os
import re
import sys
import urllib.parse
import zipfile

SCAN_PREFIX = "SCAN_SECRET_"
MIN_SECRET_LENGTH = 16
MAX_DEPTH = 6
EMBEDDED_ZIP = re.compile(rb"data:application/zip;base64,([A-Za-z0-9+/=]+)")


class NestedTooDeep(Exception):
    pass


def base64_forms(value: bytes) -> set[bytes]:
    # Inside a longer base64 string the encoding of `value` depends on its offset
    # mod 3, so encode at each offset and keep only the characters that come
    # from `value` alone.
    forms = set()
    for encode in (base64.b64encode, base64.urlsafe_b64encode):
        for offset in range(3):
            encoded = encode(b"\0" * offset + value).rstrip(b"=")
            start = (0, 2, 3)[offset]
            end = len(encoded) - (1 if (offset + len(value)) % 3 else 0)
            forms.add(encoded[start:end])
    return forms


def encoded_forms(value: bytes) -> set[bytes]:
    return {value, urllib.parse.quote(value, safe="").encode()} | base64_forms(value)


def load_watched_values() -> dict[str, set[bytes]]:
    return {
        name[len(SCAN_PREFIX) :]: encoded_forms(value.encode())
        for name, value in os.environ.items()
        if name.startswith(SCAN_PREFIX) and len(value) >= MIN_SECRET_LENGTH
    }


def scan(
    path: str,
    data: bytes,
    watched: dict[str, set[bytes]],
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
    for name, forms in watched.items():
        if any(form in data for form in forms):
            found.add((name, path))


def report_files(paths: list[str]):
    for path in paths:
        matches = (
            [path] if os.path.exists(path) else sorted(glob.glob(path, recursive=True))
        )
        for match in matches:
            if os.path.isdir(match):
                for dirpath, _, filenames in os.walk(match):
                    for filename in filenames:
                        yield os.path.join(dirpath, filename)
            elif os.path.isfile(match):
                yield match


def main(paths: list[str]) -> int:
    watched = load_watched_values()
    if not watched:
        print("No secret values to look for; skipping.")
        return 0
    found: set[tuple[str, str]] = set()
    files = 0
    try:
        for path in report_files(paths):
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
    sys.exit(main(sys.argv[1:]))
