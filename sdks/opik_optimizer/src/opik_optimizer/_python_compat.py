"""Compatibility aliases for standard-library modules removed in newer Python versions."""

import importlib
import sys


def install_removed_regex_modules() -> None:
    """Restore the ``sre_constants`` and ``sre_parse`` module names on Python 3.15+.

    Python 3.15 removed these top-level standard-library modules. Some LiteLLM
    versions allowed by ``opik-optimizer`` still import ``sre_constants`` and
    ``sre_parse`` directly, raising ``ModuleNotFoundError`` on Python 3.15 and
    3.16. Their implementations remain in the standard library as
    ``re._constants`` and ``re._parser``.

    Kept self-contained in ``opik_optimizer`` so ``opik-optimizer`` remains
    compatible with older released ``opik`` versions on PyPI.
    """
    if sys.version_info < (3, 15):
        return

    for legacy_name, stdlib_target in (
        ("sre_constants", "re._constants"),
        ("sre_parse", "re._parser"),
    ):
        if legacy_name in sys.modules:
            continue
        try:
            importlib.import_module(legacy_name)
        except ModuleNotFoundError as exc:
            if exc.name != legacy_name:
                raise
            try:
                replacement = importlib.import_module(stdlib_target)
            except ModuleNotFoundError:
                continue
            sys.modules.setdefault(legacy_name, replacement)


install_removed_regex_modules()
