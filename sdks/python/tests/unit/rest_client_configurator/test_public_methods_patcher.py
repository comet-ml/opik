from unittest import mock

import httpx
import pytest

from opik.rest_api.core import api_error
from opik.rest_client_configurator import public_methods_patcher, retry_decorator


class Parent:
    def parent_f(self):
        pass


class Child(Parent):
    def child_f(self):
        pass

    def _private_child_f(self):
        pass


def test_public_methods_patcher():
    decorator_mock = mock.Mock()

    def wrapper(func):
        def wrapped(*args, **kwargs):
            decorator_mock()
            return func(*args, **kwargs)

        return wrapped

    child_instance = Child()

    public_methods_patcher.patch(child_instance, wrapper)
    child_instance.child_f()
    decorator_mock.assert_called_once()
    decorator_mock.reset_mock()

    child_instance._private_child_f()
    decorator_mock.assert_not_called()

    child_instance.parent_f()
    decorator_mock.assert_called_once()


@pytest.fixture
def client():
    class Client:
        def __init__(self):
            self._open = mock.Mock()
            self.closed = False

        def stream(self):
            try:
                yield from self._open()
            finally:
                self.closed = True

    def retry_without_sleep(method):
        return retry_decorator.opik_rest_retry(method).retry_with(sleep=lambda _: None)

    instance = Client()
    public_methods_patcher.patch(instance, retry_without_sleep)
    return instance


def test_stream__transient_open_failure__retries_lazily(client):
    client._open.side_effect = [
        api_error.ApiError(status_code=503, body="unavailable"),
        httpx.ConnectError("transient"),
        [b"first", b"second"],
    ]

    stream = client.stream()
    client._open.assert_not_called()
    assert list(stream) == [b"first", b"second"]
    assert client._open.call_count == 3


def test_stream__empty__does_not_retry(client):
    client._open.return_value = []

    assert list(client.stream()) == []
    client._open.assert_called_once()


def test_stream__retries_exhausted__reraises(client):
    client._open.side_effect = httpx.ConnectError("unavailable")

    with pytest.raises(httpx.ConnectError):
        next(client.stream())
    assert client._open.call_count == 3


def test_stream__failure_after_first_chunk__does_not_replay(client):
    def chunks():
        yield b"first"
        raise httpx.ReadTimeout("interrupted")

    client._open.side_effect = chunks

    stream = client.stream()
    assert next(stream) == b"first"
    with pytest.raises(httpx.ReadTimeout):
        next(stream)
    client._open.assert_called_once()


def test_stream__closed_after_first_chunk__closes_underlying_generator(client):
    client._open.return_value = [b"first", b"second"]

    stream = client.stream()
    assert next(stream) == b"first"
    stream.close()
    assert client.closed
