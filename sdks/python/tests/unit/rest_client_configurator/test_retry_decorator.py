import datetime
import email.utils

import httpx
import pytest

from opik.rest_api.core.api_error import ApiError
from opik.rest_client_configurator import retry_decorator


def _waits_before_giving_up(headers):
    @retry_decorator.opik_rest_retry
    def send():
        raise ApiError(status_code=429, headers=headers, body="Too Many Requests")

    waits = []
    with pytest.raises(ApiError):
        send.retry_with(sleep=waits.append)()
    return waits


@pytest.mark.parametrize(
    "headers, expected_wait",
    [
        ({"Retry-After": "2"}, 2.0),
        ({"retry-after": "2"}, 2.0),
        ({"Retry-After": "0"}, 1.0),
        ({"Retry-After": "59"}, 59.0),
    ],
    ids=["seconds", "lower_case_name", "zero_raised_to_minimum", "just_under_cap"],
)
def test_opik_rest_retry__429_with_retry_after__waits_as_asked(headers, expected_wait):
    assert _waits_before_giving_up(headers) == [expected_wait, expected_wait]


def test_opik_rest_retry__429_with_retry_after_http_date__waits_until_that_date():
    retry_at = datetime.datetime.now(datetime.timezone.utc) + datetime.timedelta(
        seconds=30
    )

    waits = _waits_before_giving_up(
        {"Retry-After": email.utils.format_datetime(retry_at, usegmt=True)}
    )

    assert len(waits) == 2
    assert all(10 < wait <= 30 for wait in waits)


@pytest.mark.parametrize(
    "headers",
    # A huge Retry-After is lowered to the 60 s cap, so 60 itself cannot be
    # told apart from it and also backs off instead of blocking the caller.
    [{"Retry-After": "60"}, {"Retry-After": "3600"}, {"Retry-After": "soon"}, {}],
    ids=["at_cap", "too_long", "unparseable", "missing"],
)
def test_opik_rest_retry__429_without_usable_short_retry_after__backs_off_exponentially(
    headers,
):
    waits = _waits_before_giving_up(headers)

    assert len(waits) == 2
    assert all(5 <= wait <= 15 for wait in waits)


@pytest.mark.parametrize(
    "error_class, expected_retries",
    [
        (httpx.ConnectError, 2),
        (httpx.ReadError, 2),
        (httpx.WriteError, 2),
        (httpx.CloseError, 2),
        (httpx.UnsupportedProtocol, 0),
    ],
)
def test_opik_rest_retry__request_error__only_connection_problems_retried(
    error_class, expected_retries
):
    @retry_decorator.opik_rest_retry
    def send():
        raise error_class("connection failed")

    waits = []
    with pytest.raises(error_class):
        send.retry_with(sleep=waits.append)()

    assert len(waits) == expected_retries


def _waits_inside_caller_handled_block(status_code):
    @retry_decorator.opik_rest_retry
    def send():
        raise ApiError(
            status_code=status_code, headers={"Retry-After": "2"}, body="error"
        )

    waits = []
    with retry_decorator.rate_limits_handled_by_caller():
        with pytest.raises(ApiError):
            send.retry_with(sleep=waits.append)()
    return waits


def test_rate_limits_handled_by_caller__429__raised_without_retrying():
    assert _waits_inside_caller_handled_block(429) == []


def test_rate_limits_handled_by_caller__503__still_retried():
    assert len(_waits_inside_caller_handled_block(503)) == 2


def test_rate_limits_handled_by_caller__429_without_a_usable_wait__still_backs_off():
    @retry_decorator.opik_rest_retry
    def send():
        raise ApiError(status_code=429, headers={}, body="Too Many Requests")

    waits = []
    with retry_decorator.rate_limits_handled_by_caller():
        with pytest.raises(ApiError):
            send.retry_with(sleep=waits.append)()

    assert len(waits) == 2
    assert all(5 <= wait <= 15 for wait in waits)


def test_rate_limits_handled_by_caller__block_exited__429_retried_again():
    _waits_inside_caller_handled_block(429)

    assert _waits_before_giving_up({"Retry-After": "2"}) == [2.0, 2.0]
