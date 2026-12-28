import importlib.metadata
from unittest import mock

import mistralai

from opik.integrations.mistral import mistralai_imports


def test_is_mistralai_2_or_later__installed_release__matches_client_location():
    # mistralai 2.0 dropped the top-level client export.
    assert mistralai_imports.IS_MISTRALAI_2_OR_LATER is not hasattr(
        mistralai, "Mistral"
    )


def test_is_mistralai_2_or_later__no_distribution_metadata__same_result():
    with mock.patch.object(
        importlib.metadata,
        "version",
        side_effect=importlib.metadata.PackageNotFoundError("mistralai"),
    ):
        result = mistralai_imports._is_mistralai_2_or_later()

    assert result is mistralai_imports.IS_MISTRALAI_2_OR_LATER
