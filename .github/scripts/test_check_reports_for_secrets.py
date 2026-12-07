import base64
import contextlib
import io
import os
import sys
import tempfile
import unittest
import urllib.parse
import zipfile
from pathlib import Path
from unittest import mock

sys.path.insert(0, str(Path(__file__).parent))
import check_reports_for_secrets as checker

WATCHED = "fake-value-" + os.urandom(12).hex() + "/+="


def zipped(name: str, data: bytes) -> bytes:
    buffer = io.BytesIO()
    with zipfile.ZipFile(buffer, "w", zipfile.ZIP_DEFLATED) as archive:
        archive.writestr(name, data)
    return buffer.getvalue()


class CheckReportsTest(unittest.TestCase):
    def setUp(self) -> None:
        self.dir = Path(tempfile.mkdtemp())

    def run_check(self, env: dict[str, str]) -> tuple[int, str]:
        out = io.StringIO()
        with (
            mock.patch.dict(os.environ, env, clear=True),
            contextlib.redirect_stdout(out),
        ):
            code = checker.main([str(self.dir)])
        self.assertNotIn(WATCHED, out.getvalue())
        return code, out.getvalue()

    def write(self, name: str, data: bytes) -> None:
        (self.dir / name).write_bytes(data)

    def test_finds_raw_value_and_names_it_without_the_prefix(self) -> None:
        self.write("result.json", f'{{"title": "{WATCHED}"}}'.encode())
        code, out = self.run_check({"SCAN_SECRET_E2E_KEY": WATCHED})
        self.assertEqual(code, 1)
        self.assertIn("::error::E2E_KEY appears in", out)

    def test_finds_value_in_zip_embedded_in_html(self) -> None:
        embedded = base64.b64encode(zipped("data.json", WATCHED.encode())).decode()
        self.write(
            "index.html",
            f'<script>x = "data:application/zip;base64,{embedded}";</script>'.encode(),
        )
        code, out = self.run_check({"SCAN_SECRET_E2E_KEY": WATCHED})
        self.assertEqual(code, 1)
        self.assertIn("index.html#embedded!data.json", out)

    def test_finds_url_encoded_value(self) -> None:
        self.write(
            "trace.har", ("?key=" + urllib.parse.quote(WATCHED, safe="")).encode()
        )
        self.assertEqual(self.run_check({"SCAN_SECRET_E2E_KEY": WATCHED})[0], 1)

    def test_finds_base64_value_at_every_offset_inside_longer_text(self) -> None:
        for encode in (base64.b64encode, base64.urlsafe_b64encode):
            for prefix in ("", "u", "us", "user:"):
                with self.subTest(encode=encode.__name__, prefix=prefix):
                    self.write(
                        "headers.txt",
                        b"Authorization: Basic "
                        + encode(f"{prefix}{WATCHED}!".encode()),
                    )
                    self.assertEqual(
                        self.run_check({"SCAN_SECRET_E2E_KEY": WATCHED})[0], 1
                    )

    def test_fails_when_an_archive_is_nested_too_deep(self) -> None:
        data = b"nothing to see"
        for level in range(checker.MAX_DEPTH + 2):
            data = zipped(f"level{level}", data)
        self.write("deep.zip", data)
        code, out = self.run_check({"SCAN_SECRET_E2E_KEY": WATCHED})
        self.assertEqual(code, 1)
        self.assertIn("not checked", out)

    def test_checks_single_files_and_glob_patterns(self) -> None:
        (self.dir / "logs").mkdir()
        (self.dir / "logs" / "backend.log").write_bytes(f"key={WATCHED}".encode())
        env = {"SCAN_SECRET_E2E_KEY": WATCHED}
        for target in (self.dir / "logs" / "backend.log", self.dir / "**" / "*.log"):
            with self.subTest(target=target.name):
                out = io.StringIO()
                with (
                    mock.patch.dict(os.environ, env, clear=True),
                    contextlib.redirect_stdout(out),
                ):
                    self.assertEqual(checker.main([str(target)]), 1)
                self.assertIn("backend.log", out.getvalue())

    def test_passes_when_an_upload_path_matches_nothing(self) -> None:
        out = io.StringIO()
        env = {"SCAN_SECRET_E2E_KEY": WATCHED}
        with (
            mock.patch.dict(os.environ, env, clear=True),
            contextlib.redirect_stdout(out),
        ):
            code = checker.main(
                [str(self.dir / "missing.log"), str(self.dir / "*.nothing")]
            )
        self.assertEqual(code, 0)
        self.assertIn("Checked 0 files", out.getvalue())

    def test_passes_clean_reports(self) -> None:
        self.write("result.json", b'{"title": "Fill \\"opik-e2e-placeholder\\""}')
        code, out = self.run_check({"SCAN_SECRET_E2E_KEY": WATCHED})
        self.assertEqual(code, 0)
        self.assertIn("none found", out)

    def test_skips_without_scan_variables_or_with_short_values(self) -> None:
        self.write("result.json", WATCHED.encode())
        for env in ({}, {"OTHER_API_KEY": WATCHED}, {"SCAN_SECRET_SHORT": "too-short"}):
            with self.subTest(env=list(env)):
                code, out = self.run_check(env)
                self.assertEqual(code, 0)
                self.assertIn("skipping", out)


if __name__ == "__main__":
    unittest.main()
