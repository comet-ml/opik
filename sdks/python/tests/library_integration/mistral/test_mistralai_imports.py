import importlib.metadata
import types
from unittest import mock

import mistralai
import pytest

from opik.integrations.mistral import mistralai_imports


@pytest.mark.parametrize(
    "installed_version, expected",
    [
        ("1.3.0", False),
        ("1.12.4", False),
        ("2.0.0", True),
        ("2.10.1", True),
        ("3.14.0", True),
    ],
)
def test_is_mistralai_2_or_later__installed_version__compared_with_2_0_0(
    installed_version, expected
):
    with mock.patch.object(
        importlib.metadata, "version", return_value=installed_version
    ):
        assert mistralai_imports._is_mistralai_2_or_later() is expected


@pytest.mark.parametrize(
    "package, expected",
    [
        # mistralai 1.x exports the client at the top level; 2.0 and later do not.
        (types.SimpleNamespace(Mistral=object), False),
        (types.SimpleNamespace(), True),
    ],
)
def test_is_mistralai_2_or_later__no_distribution_metadata__checks_top_level_client(
    package, expected
):
    with (
        mock.patch.object(
            importlib.metadata,
            "version",
            side_effect=importlib.metadata.PackageNotFoundError("mistralai"),
        ),
        mock.patch.object(mistralai_imports, "mistralai", package),
    ):
        assert mistralai_imports._is_mistralai_2_or_later() is expected


def test_is_mistralai_2_or_later__installed_release__matches_client_location():
    assert mistralai_imports.IS_MISTRALAI_2_OR_LATER is not hasattr(
        mistralai, "Mistral"
    )
