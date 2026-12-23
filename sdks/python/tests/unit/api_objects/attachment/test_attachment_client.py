from unittest import mock

import pytest

from opik import httpx_client
from opik.api_objects.attachment import client as attachment_client
from opik.rest_api.types import attachment as rest_api_attachment

URL_OVERRIDE = "http://localhost:5173/api"


def _download(link: str) -> bytes:
    client = attachment_client.AttachmentClient(
        rest_client=mock.Mock(),
        url_override=URL_OVERRIDE,
        workspace_name="some-workspace",
        rest_httpx_client=httpx_client.get(
            "some-workspace",
            "some-api-key",
            check_tls_certificate=False,
            compress_json_requests=False,
        ),
    )
    details = rest_api_attachment.Attachment(
        file_name="file.txt", file_size=5, mime_type="text/plain", link=link
    )
    with mock.patch.object(client, "get_attachment_list", return_value=[details]):
        return b"".join(
            client.download_attachment(
                project_name="project",
                entity_type="trace",
                entity_id="entity-id",
                file_name="file.txt",
                mime_type="text/plain",
            )
        )


def test_download_attachment__link_on_configured_origin__sends_opik_credentials(
    respx_mock,
):
    link = "http://localhost:5173/api/v1/private/attachment/download?file_name=a"
    route = respx_mock.get(link).respond(200, content=b"hello")

    assert _download(link) == b"hello"

    request = route.calls.last.request
    assert request.headers["Authorization"] == "some-api-key"
    assert request.headers["Comet-Workspace"] == "some-workspace"


@pytest.mark.parametrize(
    "link",
    [
        "http://files.example.com/download?file_name=a",
        "http://127.0.0.1:5173/api/v1/private/attachment/download?file_name=a",
        "https://bucket.s3.amazonaws.com/key?X-Amz-Signature=abc",
    ],
)
def test_download_attachment__link_on_other_origin__no_opik_credentials(
    respx_mock, link
):
    route = respx_mock.get(link).respond(200, content=b"hello")

    assert _download(link) == b"hello"

    request = route.calls.last.request
    assert "Authorization" not in request.headers
    assert "Comet-Workspace" not in request.headers
    assert "X-Opik-Client-Id" not in request.headers


def test_download_attachment__link_on_other_origin_redirects__followed_without_opik_credentials(
    respx_mock,
):
    link = "http://files.example.com/download?file_name=a"
    final = "http://storage.example.com/blob"
    first = respx_mock.get(link).respond(302, headers={"Location": final})
    second = respx_mock.get(final).respond(200, content=b"hello")

    assert _download(link) == b"hello"

    for route in (first, second):
        request = route.calls.last.request
        assert "Authorization" not in request.headers
        assert "Comet-Workspace" not in request.headers
