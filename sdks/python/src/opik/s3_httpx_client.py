import functools

import httpx
import tenacity

from opik import hooks

KEEPALIVE_EXPIRY_SECONDS = 10
CONNECT_TIMEOUT_SECONDS = 20
READ_TIMEOUT_SECONDS = 100
WRITE_TIMEOUT_SECONDS = 100
POOL_TIMEOUT_SECONDS = 20

RETRYABLE_STATUS_CODES = frozenset({500, 502, 503, 504})
RETRYABLE_CONNECTION_ERRORS = (
    httpx.RemoteProtocolError,  # handle retries for expired connections
    httpx.NetworkError,  # refused, reset or broken connections
    httpx.TimeoutException,
)


@functools.lru_cache
def get_cached() -> httpx.Client:
    return get()


def get() -> httpx.Client:
    limits = httpx.Limits(keepalive_expiry=KEEPALIVE_EXPIRY_SECONDS)

    timeout = httpx.Timeout(
        connect=CONNECT_TIMEOUT_SECONDS,
        read=READ_TIMEOUT_SECONDS,
        write=WRITE_TIMEOUT_SECONDS,
        pool=POOL_TIMEOUT_SECONDS,
    )

    # build HTTPX client arguments
    kwargs = {
        "limits": limits,
        "timeout": timeout,
    }
    kwargs = hooks.httpx_client_hook.build_init_arguments(kwargs)

    client = httpx.Client(**kwargs)

    hooks.httpx_client_hook.apply_httpx_client_hooks(client)

    # Pre-signed URLs carry their own auth, and S3 rejects a second mechanism.
    client.auth = None

    return client


def _allowed_to_retry(exception: Exception) -> bool:
    if isinstance(exception, RETRYABLE_CONNECTION_ERRORS):
        return True

    if isinstance(exception, httpx.HTTPStatusError):
        if exception.response.status_code in RETRYABLE_STATUS_CODES:
            return True

    return False


s3_retry = tenacity.retry(
    stop=tenacity.stop_after_attempt(3),
    wait=tenacity.wait_random_exponential(multiplier=1, min=1, max=10),
    retry=tenacity.retry_if_exception(_allowed_to_retry),
    reraise=True,
)
