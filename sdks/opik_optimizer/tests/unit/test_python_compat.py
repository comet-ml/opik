import importlib
import sys
import types
from unittest import mock

import pytest

from opik_optimizer import _python_compat


def _clear_regex_modules(monkeypatch: pytest.MonkeyPatch) -> None:
    for name in ("sre_constants", "sre_parse"):
        if name not in sys.modules:
            monkeypatch.setitem(sys.modules, name, types.ModuleType(name))
        monkeypatch.delitem(sys.modules, name)


def test_install_removed_regex_modules__noop_before_python_315(
    monkeypatch: pytest.MonkeyPatch,
) -> None:
    monkeypatch.setattr(sys, "version_info", (3, 14, 0, "final", 0))
    _clear_regex_modules(monkeypatch)

    with mock.patch.object(importlib, "import_module") as mock_import:
        _python_compat.install_removed_regex_modules()

    mock_import.assert_not_called()
    assert "sre_constants" not in sys.modules
    assert "sre_parse" not in sys.modules


def test_install_removed_regex_modules__aliases_missing_modules_on_python_315_plus(
    monkeypatch: pytest.MonkeyPatch,
) -> None:
    monkeypatch.setattr(sys, "version_info", (3, 16, 0, "alpha", 3))
    _clear_regex_modules(monkeypatch)

    fake_constants = types.ModuleType("re._constants")
    fake_parser = types.ModuleType("re._parser")
    targets = {
        "re._constants": fake_constants,
        "re._parser": fake_parser,
    }

    def fake_import_module(name: str, package: str | None = None) -> types.ModuleType:
        if name in ("sre_constants", "sre_parse"):
            raise ModuleNotFoundError(f"No module named {name!r}", name=name)
        return targets[name]

    monkeypatch.setattr(importlib, "import_module", fake_import_module)

    _python_compat.install_removed_regex_modules()

    assert sys.modules["sre_constants"] is fake_constants
    assert sys.modules["sre_parse"] is fake_parser
