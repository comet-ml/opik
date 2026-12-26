"""Shared path-sanitisation helper for attachment export and import."""

from pathlib import Path
from typing import Optional


def _is_safe_relative_path(value: str) -> bool:
    """True when *value* stays below wherever it is joined.

    Nested ids (``"a/b/c"``) are supported, but no component may be empty,
    ``"."`` or ``".."`` -- a single ``".."`` would let the destination climb
    out of its entity directory and overwrite (export) or read (import)
    another entity's files, or files elsewhere in the project directory.
    Backslashes are rejected regardless of platform: an export written on
    one OS may be imported on another, where ``\\`` is a separator too.
    The same applies to Windows drive components: a drive-relative
    ``"C:foo"`` (or drive-absolute ``"C:/foo"``) joined onto a base path
    escapes the tree on Windows, so any component starting with a
    single letter and a colon is rejected, wherever it appears.  Other
    colons (e.g. in timestamp-shaped ids) are unaffected, and UNC-style
    ``"//server/share"`` is already excluded by the empty-component rule.
    """
    if not value or "\\" in value or "\x00" in value:
        return False
    return all(
        part not in ("", ".", "..") and not _is_drive_component(part)
        for part in value.split("/")
    )


def _is_drive_component(part: str) -> bool:
    """True for a Windows drive component such as ``"C:"`` or ``"C:foo"``."""
    return (
        len(part) >= 2
        and part[1] == ":"
        and part[0].isascii()
        and part[0].isalpha()
    )


def safe_attachment_path(
    base_dir: Path,
    entity_type: str,
    entity_id: str,
    file_name: str,
) -> Optional[Path]:
    """Return the safe local path for an attachment file, or None if invalid.

    Sanitises *file_name* to its bare basename so that path separators embedded
    by a malicious server cannot escape *base_dir*.  *entity_type* and
    *entity_id* must likewise not contain ``..`` components: they come
    from server data on export and from the exported JSON on import, so a
    crafted ``entity_id`` such as ``"../.."`` must not let the destination
    leave the ``attachments/`` tree and overwrite (export) or read (import)
    other files in the project directory.  The resolved destination is also
    checked to stay within ``<base_dir>/attachments``; None is returned (and
    the caller should skip the attachment) when any check fails.

    The canonical layout is::

        <base_dir>/attachments/<entity_type>/<entity_id>/<safe_file_name>
    """
    safe_file_name = Path(file_name).name
    if not safe_file_name or safe_file_name in (".", ".."):
        return None

    if not _is_safe_relative_path(entity_type) or not _is_safe_relative_path(entity_id):
        return None

    attachments_dir = base_dir / "attachments"
    dest = attachments_dir / entity_type / entity_id / safe_file_name
    if not dest.resolve().is_relative_to(attachments_dir.resolve()):
        return None

    return dest
