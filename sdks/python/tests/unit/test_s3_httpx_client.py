from unittest import mock

import httpx
import opik.hooks
import pytest

from opik import s3_httpx_client
from opik.s3_httpx_client import (
    CONNECT_TIMEOUT_SECONDS,
    READ_TIMEOUT_SECONDS,
    WRITE_TIMEOUT_SECONDS,
    POOL_TIMEOUT_SECONDS,
)


def test_httpx_client_hooks__callable_hook_applied():
    mock_callable = mock.MagicMock()
    hook = opik.hooks.HttpxClientHook(
        client_modifier=mock_callable, client_init_arguments=None
    )
    opik.hooks.add_httpx_client_hook(hook)

    client = s3_httpx_client.get()

    mock_callable.assert_called_once_with(client)


def test_httpx_client_hooks__callable_hook_applied_with_arguments():
    mock_callable = mock.MagicMock()
    hook = opik.hooks.HttpxClientHook(
        client_modifier=mock_callable, client_init_arguments={"trust_env": False}
    )
    opik.hooks.add_httpx_client_hook(hook)

    client = s3_httpx_client.get()

    mock_callable.assert_called_once_with(client)

    # check that the default arguments are set
    assert client.timeout.connect == CONNECT_TIMEOUT_SECONDS
    assert client.timeout.read == READ_TIMEOUT_SECONDS
    assert client.timeout.write == WRITE_TIMEOUT_SECONDS
    assert client.timeout.pool == POOL_TIMEOUT_SECONDS

    # check custom arguments
    assert client.trust_env is False


def test_httpx_client_hooks__callable_hook_applied__with_arguments_hook_applied_afterwards():
    # apply a first hook with callable
    mock_callable = mock.MagicMock()
    hook = opik.hooks.HttpxClientHook(
        client_modifier=mock_callable, client_init_arguments=None
    )
    opik.hooks.add_httpx_client_hook(hook)

    # apply a second hook with custom arguments
    hook2 = opik.hooks.HttpxClientHook(
        client_modifier=None, client_init_arguments={"trust_env": False}
    )
    opik.hooks.add_httpx_client_hook(hook2)

    client = s3_httpx_client.get()

    mock_callable.assert_called_once_with(client)

    # check custom arguments
    assert client.trust_env is False


def test_get_httpx_client__no_hooks():
    client = s3_httpx_client.get()
    assert client is not None


def test_get_httpx_client__hook_sets_auth__request_sent_without_auth(respx_mock):
    def set_auth(client: httpx.Client) -> None:
        client.auth = httpx.BasicAuth("user", "fake-password")

    pre_sign_url = "https://s3.amazonaws.com/bucket/1?X-Amz-Signature=fake"
    respx_mock.put(pre_sign_url).respond(200)

    with mock.patch.object(
        opik.hooks.httpx_client_hook, "apply_httpx_client_hooks", set_auth
    ):
        with s3_httpx_client.get() as client:
            client.put(pre_sign_url, content=b"data")

    assert "Authorization" not in respx_mock.calls[0].request.headers


def test_allowed_to_retry__remote_protocol_error__returns_true():
    request = httpx.Request("PUT", "https://s3.amazonaws.com/bucket/1")
    error = httpx.RemoteProtocolError(
        "Server disconnected without sending a response",
        request=request,
    )

    assert s3_httpx_client._allowed_to_retry(error) is True


@pytest.mark.parametrize(
    "error_class, expected",
    [
        (httpx.ConnectError, True),
        (httpx.ReadError, True),
        (httpx.WriteError, True),
        (httpx.CloseError, True),
        (httpx.UnsupportedProtocol, False),
    ],
)
def test_allowed_to_retry__request_error__only_connection_problems_retried(
    error_class, expected
):
    error = error_class("connection failed")

    assert s3_httpx_client._allowed_to_retry(error) is expected


@pytest.mark.parametrize("status_code", [500, 502, 503, 504])
def test_allowed_to_retry__transient_status__returns_true(status_code):
    request = httpx.Request("PUT", "https://s3.amazonaws.com/bucket/1")
    response = httpx.Response(status_code, request=request)
    error = httpx.HTTPStatusError(
        "Transient S3 error",
        request=request,
        response=response,
    )

    assert s3_httpx_client._allowed_to_retry(error) is True


def test_allowed_to_retry__non_transient_status__returns_false():
    request = httpx.Request("PUT", "https://s3.amazonaws.com/bucket/1")
    response = httpx.Response(403, request=request)
    error = httpx.HTTPStatusError(
        "Non-transient S3 error",
        request=request,
        response=response,
    )

    assert s3_httpx_client._allowed_to_retry(error) is False
