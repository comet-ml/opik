import urllib.parse

import pytest
from opik import url_helpers


@pytest.mark.parametrize(
    ("base_url", "expected_ping_url"),
    [
        (
            "http://localhost:5173/api",
            "http://localhost:5173/api/is-alive/ping",
        ),
        (
            "http://localhost:5173/api/",
            "http://localhost:5173/api/is-alive/ping",
        ),
        (
            "http://localhost:5173/api//",
            "http://localhost:5173/api/is-alive/ping",
        ),
        (
            "https://www.comet.com/opik/api",
            "https://www.comet.com/opik/api/is-alive/ping",
        ),
        (
            "https://www.comet.com/opik/api/",
            "https://www.comet.com/opik/api/is-alive/ping",
        ),
    ],
)
def test_get_is_alive_ping_url__base_url__returns_expected_ping_url(
    base_url: str, expected_ping_url: str
) -> None:
    assert url_helpers.get_is_alive_ping_url(base_url) == expected_ping_url


@pytest.mark.parametrize(
    ("url_override", "expected_permissions_url"),
    [
        (
            "http://localhost:5173/api",
            "http://localhost:5173/api/v1/private/workspace-permissions",
        ),
        (
            "http://localhost:5173/api/",
            "http://localhost:5173/api/v1/private/workspace-permissions",
        ),
        (
            "https://www.comet.com/opik/api",
            "https://www.comet.com/opik/api/v1/private/workspace-permissions",
        ),
        (
            "https://www.comet.com/opik/api/",
            "https://www.comet.com/opik/api/v1/private/workspace-permissions",
        ),
    ],
)
def test_get_user_permissions_url__url_override__keeps_path_prefix(
    url_override: str, expected_permissions_url: str
) -> None:
    assert (
        url_helpers.get_user_permissions_url(url_override) == expected_permissions_url
    )


@pytest.mark.parametrize(
    ("url_override", "expected_ui_url"),
    [
        # Shipped defaults must keep working.
        ("http://localhost:5173/api", "http://localhost:5173/"),
        ("https://www.comet.com/opik/api/", "https://www.comet.com/opik/"),
        # Only the trailing "/api" segment is dropped: characters that merely
        # belong to the {/, a, p, i} set are no longer stripped one by one.
        ("https://foo.com/papi", "https://foo.com/papi/"),
        ("https://team.io/instance-pi/api", "https://team.io/instance-pi/"),
    ],
)
def test_get_ui_url__url_override__only_strips_api_suffix(
    url_override: str, expected_ui_url: str
) -> None:
    assert url_helpers.get_ui_url(url_override) == expected_ui_url


@pytest.mark.parametrize(
    ("base_url", "expected_dataset_url"),
    [
        (
            "http://localhost:5173/api",
            "http://localhost:5173/my-workspace/projects/project-id/datasets/dataset-id/items",
        ),
        (
            "https://www.comet.com/opik/api/",
            "https://www.comet.com/opik/my-workspace/projects/project-id/datasets/dataset-id/items",
        ),
    ],
)
def test_get_dataset_url_by_id__returns_direct_project_scoped_url(
    base_url: str, expected_dataset_url: str
) -> None:
    assert (
        url_helpers.get_dataset_url_by_id(
            base_url=base_url,
            workspace="my-workspace",
            project_id="project-id",
            dataset_id="dataset-id",
        )
        == expected_dataset_url
    )


@pytest.mark.parametrize(
    ("base_url", "expected_test_suite_url"),
    [
        (
            "http://localhost:5173/api",
            "http://localhost:5173/my-workspace/projects/project-id/test-suites/suite-id/items",
        ),
        (
            "https://www.comet.com/opik/api/",
            "https://www.comet.com/opik/my-workspace/projects/project-id/test-suites/suite-id/items",
        ),
    ],
)
def test_get_test_suite_url_by_id__returns_direct_project_scoped_url(
    base_url: str, expected_test_suite_url: str
) -> None:
    assert (
        url_helpers.get_test_suite_url_by_id(
            base_url=base_url,
            workspace="my-workspace",
            project_id="project-id",
            test_suite_id="suite-id",
        )
        == expected_test_suite_url
    )


@pytest.mark.parametrize(
    ("base_url", "expected_experiment_url"),
    [
        (
            "http://localhost:5173/api",
            "http://localhost:5173/my-workspace/experiments/dataset-id"
            "/compare?experiments=%5B%22experiment-id%22%5D",
        ),
        (
            "https://www.comet.com/opik/api/",
            "https://www.comet.com/opik/my-workspace/experiments/dataset-id"
            "/compare?experiments=%5B%22experiment-id%22%5D",
        ),
    ],
)
def test_get_experiment_url_by_id__returns_direct_dataset_scoped_url(
    base_url: str, expected_experiment_url: str
) -> None:
    assert (
        url_helpers.get_experiment_url_by_id(
            dataset_id="dataset-id",
            experiment_id="experiment-id",
            base_url=base_url,
            workspace="my-workspace",
        )
        == expected_experiment_url
    )


def test_ui_url_builders__workspace_with_reserved_characters__encode_one_path_segment():
    workspace = "Research #1/West?"
    base_url = "https://www.comet.com/opik/api/"

    urls = [
        url_helpers.get_experiment_url_by_id(
            dataset_id="dataset-id",
            experiment_id="experiment-id",
            base_url=base_url,
            workspace=workspace,
        ),
        url_helpers.get_dataset_url_by_id(
            base_url=base_url,
            workspace=workspace,
            project_id="project-id",
            dataset_id="dataset-id",
        ),
        url_helpers.get_test_suite_url_by_id(
            base_url=base_url,
            workspace=workspace,
            project_id="project-id",
            test_suite_id="suite-id",
        ),
        url_helpers.get_project_url_by_id(
            base_url=base_url,
            project_id="project-id",
            workspace=workspace,
        ),
        url_helpers.get_agent_playground_url_by_project_id(
            base_url=base_url,
            project_id="project-id",
            workspace=workspace,
        ),
    ]

    for url in urls:
        parsed = urllib.parse.urlparse(url)
        decoded_segments = [
            urllib.parse.unquote(segment) for segment in parsed.path.split("/")
        ]
        assert workspace in decoded_segments
        assert parsed.fragment == ""


@pytest.mark.parametrize(
    ("project_name", "expected_query"),
    [
        ("my-project", "name=my-project"),
        ("Q&A bot", "name=Q%26A%20bot"),
        ("a=b?c#d", "name=a%3Db%3Fc%23d"),
        ("a+b", "name=a%2Bb"),
    ],
)
def test_get_project_url_by_workspace__project_name_with_special_characters__fully_encoded(
    monkeypatch: pytest.MonkeyPatch, project_name: str, expected_query: str
) -> None:
    monkeypatch.setenv("OPIK_URL_OVERRIDE", "https://www.comet.com/opik/api/")

    url = url_helpers.get_project_url_by_workspace(
        workspace="my-workspace", project_name=project_name
    )

    assert url == (
        "https://www.comet.com/opik/my-workspace/redirect/projects?" + expected_query
    )
    query = urllib.parse.parse_qs(urllib.parse.urlparse(url).query)
    assert query == {"name": [project_name]}


@pytest.mark.parametrize(
    "url, base_url",
    [
        ("http://localhost:5173/api/v1/x?a=1", "http://localhost:5173/api"),
        ("HTTP://LocalHost:5173/x", "http://localhost:5173/api/"),
        ("http://example.com:80/x", "http://example.com/opik/api"),
        ("https://example.com/x", "https://example.com:443/opik/api"),
        ("https://example.com./x", "https://example.com/opik/api"),
        ("http://[::1]:5173/x", "http://[::1]:5173/api"),
        ("http://user@localhost:5173/x", "http://localhost:5173/api"),
    ],
)
def test_is_same_origin__same_scheme_host_and_port__true(url, base_url):
    assert url_helpers.is_same_origin(url, base_url)


@pytest.mark.parametrize(
    "url, base_url",
    [
        ("http://other.example.com/x", "http://example.com/api"),
        ("https://example.com/x", "http://example.com/api"),
        ("http://example.com:8080/x", "http://example.com/api"),
        ("http://127.0.0.1:5173/x", "http://localhost:5173/api"),
        ("http://localhost:5173@other.example.com/x", "http://localhost:5173/api"),
        ("http://example.com.other.example.com/x", "http://example.com/api"),
        ("//example.com/x", "http://example.com/api"),
        ("/api/v1/x", "http://example.com/api"),
        ("ftp://example.com/x", "ftp://example.com/api"),
        ("http://example.com/x", ""),
        ("http://example.com/x", "not a url"),
    ],
)
def test_is_same_origin__different_or_invalid_origin__false(url, base_url):
    assert not url_helpers.is_same_origin(url, base_url)
