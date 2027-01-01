import subprocess
from pathlib import Path
from unittest.mock import MagicMock, patch

import pytest

from opik.runner.bridge_handlers import CommandError
from opik.runner.bridge_handlers.search_files import SearchFilesHandler

_TEST_TIMEOUT = 1.0


def _git_init(tmp_path: Path) -> None:
    subprocess.run(["git", "init"], cwd=str(tmp_path), capture_output=True)
    subprocess.run(
        ["git", "config", "user.email", "test@test.com"],
        cwd=str(tmp_path),
        capture_output=True,
    )
    subprocess.run(
        ["git", "config", "user.name", "test"],
        cwd=str(tmp_path),
        capture_output=True,
    )


def _git_add_commit(tmp_path: Path) -> None:
    subprocess.run(["git", "add", "."], cwd=str(tmp_path), capture_output=True)
    subprocess.run(
        ["git", "commit", "-m", "init", "--allow-empty"],
        cwd=str(tmp_path),
        capture_output=True,
    )


class TestSearchFiles:
    def _handler(self, tmp_path: Path) -> SearchFilesHandler:
        return SearchFilesHandler(tmp_path)

    def _setup_files(self, tmp_path: Path) -> None:
        _git_init(tmp_path)
        (tmp_path / "app.py").write_text(
            "def hello():\n    return 'world'\n\ndef goodbye():\n    pass\n"
        )
        (tmp_path / "lib.py").write_text("import os\nimport sys\n")
        (tmp_path / "src").mkdir()
        (tmp_path / "src" / "deep.py").write_text("def deep_func():\n    pass\n")
        _git_add_commit(tmp_path)

    def test_search_files__regex_pattern__finds_matches(self, tmp_path: Path) -> None:
        self._setup_files(tmp_path)
        handler = self._handler(tmp_path)
        result = handler.execute({"pattern": r"def \w+"}, timeout=_TEST_TIMEOUT)
        assert result["total_matches"] >= 2
        assert any(m["file"] == "app.py" for m in result["matches"])

    def test_search_files__match_found__includes_context_lines(
        self, tmp_path: Path
    ) -> None:
        self._setup_files(tmp_path)
        handler = self._handler(tmp_path)
        result = handler.execute({"pattern": "return"}, timeout=_TEST_TIMEOUT)
        match = result["matches"][0]
        assert "context_before" in match
        assert "context_after" in match

    def test_search_files__glob_filter__restricts_to_matching_files(
        self, tmp_path: Path
    ) -> None:
        _git_init(tmp_path)
        (tmp_path / "a.py").write_text("target\n")
        (tmp_path / "b.txt").write_text("target\n")
        _git_add_commit(tmp_path)
        handler = self._handler(tmp_path)
        result = handler.execute(
            {"pattern": "target", "glob": "*.py"}, timeout=_TEST_TIMEOUT
        )
        files = [m["file"] for m in result["matches"]]
        assert "a.py" in files
        assert "b.txt" not in files

    def test_search_files__subdir_scope__searches_only_subdir(
        self, tmp_path: Path
    ) -> None:
        self._setup_files(tmp_path)
        handler = self._handler(tmp_path)
        result = handler.execute(
            {"pattern": "def", "path": "src"}, timeout=_TEST_TIMEOUT
        )
        files = [m["file"] for m in result["matches"]]
        assert all("src/" in f for f in files)

    def test_search_files__path_traversal__raises_error(self, tmp_path: Path) -> None:
        _git_init(tmp_path)
        handler = self._handler(tmp_path)
        with pytest.raises(CommandError) as exc_info:
            handler.execute({"pattern": "x", "path": "../../"}, timeout=_TEST_TIMEOUT)
        assert exc_info.value.code == "path_traversal"

    def test_search_files__no_matches__returns_empty(self, tmp_path: Path) -> None:
        _git_init(tmp_path)
        (tmp_path / "file.py").write_text("nothing here\n")
        _git_add_commit(tmp_path)
        handler = self._handler(tmp_path)
        result = handler.execute({"pattern": "ZZZZZ"}, timeout=_TEST_TIMEOUT)
        assert result["matches"] == []
        assert result["total_matches"] == 0

    def test_search_files__empty_pattern__raises_error(self, tmp_path: Path) -> None:
        handler = self._handler(tmp_path)
        with pytest.raises(CommandError) as exc_info:
            handler.execute({"pattern": ""}, timeout=_TEST_TIMEOUT)
        assert exc_info.value.code == "match_not_found"

    def test_search_files__not_a_git_repo__raises_error(self, tmp_path: Path) -> None:
        (tmp_path / "file.py").write_text("hello\n")
        handler = self._handler(tmp_path)
        with pytest.raises(CommandError) as exc_info:
            handler.execute({"pattern": "hello"}, timeout=_TEST_TIMEOUT)
        assert exc_info.value.code == "not_a_git_repository"

    def test_search_files__untracked_file__is_searched(self, tmp_path: Path) -> None:
        _git_init(tmp_path)
        _git_add_commit(tmp_path)
        # Write after commit so the file is untracked
        (tmp_path / "untracked.py").write_text("def untracked_func():\n    pass\n")
        handler = self._handler(tmp_path)
        result = handler.execute({"pattern": r"def \w+"}, timeout=_TEST_TIMEOUT)
        files = [m["file"] for m in result["matches"]]
        assert "untracked.py" in files

    def test_search_files__hyphen_in_file_name__match_is_kept(
        self, tmp_path: Path
    ) -> None:
        _git_init(tmp_path)
        (tmp_path / "docs").mkdir()
        (tmp_path / "docs" / "api-reference.md").write_text("TODO: api\n")
        (tmp_path / "getting-started.md").write_text("intro\nTODO: start\n")
        (tmp_path / "package-lock.json").write_text('{"note": "TODO"}\n')
        (tmp_path / "plain.md").write_text("TODO: plain\n")
        _git_add_commit(tmp_path)
        handler = self._handler(tmp_path)

        result = handler.execute({"pattern": "TODO"}, timeout=_TEST_TIMEOUT)

        assert result["total_matches"] == 4
        found = {(m["file"], m["line"], m["content"]) for m in result["matches"]}
        assert found == {
            ("docs/api-reference.md", 1, "TODO: api"),
            ("getting-started.md", 2, "TODO: start"),
            ("package-lock.json", 1, '{"note": "TODO"}'),
            ("plain.md", 1, "TODO: plain"),
        }
        started = next(
            m for m in result["matches"] if m["file"] == "getting-started.md"
        )
        assert started["context_before"] == ["intro"]

    def test_search_files__file_named_double_dash__match_keeps_its_file(
        self, tmp_path: Path
    ) -> None:
        _git_init(tmp_path)
        (tmp_path / "a.txt").write_text("TODO a\n")
        (tmp_path / "--").write_text("TODO dashes\n")
        _git_add_commit(tmp_path)
        handler = self._handler(tmp_path)

        result = handler.execute({"pattern": "TODO"}, timeout=_TEST_TIMEOUT)

        found = {(m["file"], m["content"]) for m in result["matches"]}
        assert found == {("--", "TODO dashes"), ("a.txt", "TODO a")}

    def test_search_files__two_hunks_in_one_file__each_keeps_its_context(
        self, tmp_path: Path
    ) -> None:
        _git_init(tmp_path)
        lines = ["TODO first", "b", "", "d", "e", "f", "g", "h", "TODO second"]
        (tmp_path / "multi-hunk.txt").write_text("\n".join(lines) + "\n")
        _git_add_commit(tmp_path)
        handler = self._handler(tmp_path)

        result = handler.execute({"pattern": "TODO"}, timeout=_TEST_TIMEOUT)

        assert [(m["file"], m["line"]) for m in result["matches"]] == [
            ("multi-hunk.txt", 1),
            ("multi-hunk.txt", 9),
        ]
        assert result["matches"][0]["context_after"] == ["b", "", "d"]
        assert result["matches"][1]["context_before"] == ["f", "g", "h"]

    def test_search_files__form_feed_line__next_match_keeps_its_file(
        self, tmp_path: Path
    ) -> None:
        _git_init(tmp_path)
        (tmp_path / "page.txt").write_text("TODO first\n\x0c\nTODO second\n")
        _git_add_commit(tmp_path)
        handler = self._handler(tmp_path)

        result = handler.execute({"pattern": "TODO"}, timeout=_TEST_TIMEOUT)

        assert [(m["file"], m["line"]) for m in result["matches"]] == [
            ("page.txt", 1),
            ("page.txt", 3),
        ]
        assert result["matches"][0]["context_after"] == ["\x0c"]

    @patch("subprocess.run")
    def test_search_files__uses_untracked_flag(
        self, mock_run: MagicMock, tmp_path: Path
    ) -> None:
        def side_effect(*args, **kwargs):
            result = MagicMock()
            result.returncode = 0
            result.stdout = ""
            result.stderr = ""
            return result

        mock_run.side_effect = side_effect

        handler = self._handler(tmp_path)
        handler.execute({"pattern": "target"}, timeout=_TEST_TIMEOUT)

        grep_call = [call for call in mock_run.call_args_list if "grep" in call[0][0]][
            0
        ]
        assert "--untracked" in grep_call[0][0]

    @patch("subprocess.run")
    def test_search_files__glob_takes_precedence_over_path(
        self, mock_run: MagicMock, tmp_path: Path
    ) -> None:
        (tmp_path / "src").mkdir()

        def side_effect(*args, **kwargs):
            result = MagicMock()
            result.returncode = 0
            result.stdout = ""
            result.stderr = ""
            return result

        mock_run.side_effect = side_effect

        handler = self._handler(tmp_path)
        handler.execute(
            {"pattern": "target", "glob": "*.txt", "path": "src"}, timeout=_TEST_TIMEOUT
        )

        grep_call = [call for call in mock_run.call_args_list if "grep" in call[0][0]][
            0
        ]
        cmd = grep_call[0][0]
        assert "*.txt" in cmd
        assert "src" not in cmd[cmd.index("--") + 1 :]
