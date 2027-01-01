import gzip
import logging
from typing import Optional, Dict, Any, Tuple, Union, Iterable, AsyncIterable, Mapping
import httpx
import os
import urllib.parse
import json as jsonlib

from . import environment, exceptions, hooks, package_version
import platform

LOGGER = logging.getLogger(__name__)

DEPRECATION_HEADER = "X-Opik-Deprecation"

# Lets an installation count its distinct SDK clients. Carries a hash, see
# `environment.get_client_identifier`.
CLIENT_ID_HEADER = "X-Opik-Client-Id"


CABundlePath = str

KEEPALIVE_EXPIRY_SECONDS = 10
CONNECT_TIMEOUT_SECONDS = 20
READ_TIMEOUT_SECONDS = 100
WRITE_TIMEOUT_SECONDS = 100
POOL_TIMEOUT_SECONDS = 20

RETRYABLE_CONNECTION_ERRORS = (
    httpx.RemoteProtocolError,  # handle retries for expired connections
    httpx.NetworkError,  # refused, reset or broken connections
    httpx.TimeoutException,
)

# zlib's own default. Python's gzip.compress defaults to 9 instead, which costs several
# times the CPU for well under 1% fewer bytes on Opik payloads.
DEFAULT_COMPRESSION_LEVEL = 6

# A gzip stream starts with these two bytes; JSON never does.
_GZIP_MAGIC = b"\x1f\x8b"

# What the backend uses for the same decision: Dropwizard's GzipHandlerFactory refuses to
# compress an entity below this and Opik runs it at its default. Below it gzip's framing
# can leave a body bigger than it started -- an 81-byte feedback score comes out at 93.
MIN_COMPRESSED_ENTITY_BYTES = 256


def get(
    workspace: Optional[str],
    api_key: Optional[str],
    check_tls_certificate: bool,
    compress_json_requests: bool,
    compression_level: int = DEFAULT_COMPRESSION_LEVEL,
) -> httpx.Client:
    limits = httpx.Limits(keepalive_expiry=KEEPALIVE_EXPIRY_SECONDS)

    verify: Union[bool, CABundlePath] = (
        os.environ["SSL_CERT_FILE"]
        if check_tls_certificate is True and "SSL_CERT_FILE" in os.environ
        else check_tls_certificate
    )
    # we need this to enable proxy server to analyze the request/response session during debugging
    proxy = os.environ.get("_OPIK_HTTP_PROXY")

    timeout = httpx.Timeout(
        connect=CONNECT_TIMEOUT_SECONDS,
        read=READ_TIMEOUT_SECONDS,
        write=WRITE_TIMEOUT_SECONDS,
        pool=POOL_TIMEOUT_SECONDS,
    )

    # build HTTPX client arguments
    kwargs = {
        "limits": limits,
        "verify": verify,
        "timeout": timeout,
        "follow_redirects": True,
        "proxy": proxy,
    }
    kwargs = hooks.httpx_client_hook.build_init_arguments(kwargs)

    client = OpikHttpxClient(
        compress_json_requests=compress_json_requests,
        compression_level=compression_level,
        **kwargs,
    )

    headers = _prepare_headers(workspace=workspace, api_key=api_key)
    client.headers.update(headers)

    hooks.httpx_client_hook.apply_httpx_client_hooks(client)

    return client


def _prepare_headers(
    workspace: Optional[str], api_key: Optional[str]
) -> Dict[str, Any]:
    result = {
        "X-OPIK-DEBUG-SDK-VERSION": package_version.VERSION,
        "X-OPIK-DEBUG-PY-VERSION": platform.python_version(),
        "Accept-Encoding": "gzip",
        CLIENT_ID_HEADER: environment.get_client_identifier(),
    }

    if workspace is not None:
        result["Comet-Workspace"] = workspace

    if api_key is not None:
        result["Authorization"] = api_key

    return result


def compresses_json_requests(client: httpx.Client, default: bool = True) -> bool:
    """Whether bodies sent through `client` are expected to be gzipped.

    One reading of the setting for both the code that produces a prepared body and the
    code that labels it, so the `Content-Encoding` header cannot disagree with the bytes.

    A plain `httpx.Client` carries no such setting -- which is what a REST client built
    directly rather than by `Opik` sends through -- so the caller supplies the default it
    would otherwise have had, rather than this assuming one.
    """
    compress: bool = getattr(client, "compress_json_requests", default)
    return compress


def wrapper_headers(rest_client: Any) -> Dict[str, str]:
    """The headers the generated client applies to each request it sends.

    Auth and workspace live on the generated client's *wrapper*, not on the httpx client,
    whenever the REST client was built directly -- `OpikApi(api_key=..., workspace_name=...)`.
    A client built by `Opik` carries them on the httpx client instead, so this repeats
    what is already there. Sending a prepared body talks to the httpx client, so without
    this a standalone REST client would upload unauthenticated.

    Returns nothing for a REST client that is not a generated one, which has no wrapper.
    """
    wrapper = getattr(rest_client, "_client_wrapper", None)
    get_headers = getattr(wrapper, "get_headers", None)
    headers = get_headers() if callable(get_headers) else None
    if not isinstance(headers, dict):
        return {}
    return {key: value for key, value in headers.items() if isinstance(value, str)}


def upload_transport(
    rest_client: Any,
    *,
    client: Optional[httpx.Client] = None,
    base_url: Optional[str] = None,
) -> Tuple[httpx.Client, str]:
    """The HTTP client and base URL a prepared request body is sent through.

    The generated client exposes neither: both come off its wrapper, where
    `httpx_client.httpx_client` is the very `OpikHttpxClient` the owning `Opik` holds --
    the same object, carrying the same auth, workspace headers and compression setting --
    so a `Dataset` or an `Experiment` built from a REST client alone resolves a transport
    like any other. Resolved here rather than at each upload path, so both reach it the
    same way and there is one traversal to replace if the generated client ever grows a
    public accessor.

    `client` and `base_url` win where they were supplied, for a caller that was handed an
    explicit transport.
    """
    wrapper = getattr(rest_client, "_client_wrapper", None)
    resolved_client: Optional[httpx.Client] = client
    if resolved_client is None:
        resolved_client = getattr(
            getattr(wrapper, "httpx_client", None), "httpx_client", None
        )
    resolved_base_url: Optional[str] = base_url
    if resolved_base_url is None:
        get_base_url = getattr(wrapper, "get_base_url", None)
        resolved_base_url = get_base_url() if callable(get_base_url) else None

    if resolved_client is None or resolved_base_url is None:
        raise exceptions.OpikException(
            "The REST client exposes no HTTP transport to upload through"
        )
    return resolved_client, resolved_base_url


def send_prepared_json(
    client: httpx.Client,
    base_url: str,
    path: str,
    body: bytes,
    headers: Optional[Dict[str, str]] = None,
) -> httpx.Response:
    """PUT an already-serialised JSON body.

    Exists so a caller that has produced the request body itself can send it without a
    second serialisation pass. Auth and workspace headers ride on `client`, which is the
    same client the generated REST client sends through, so this does not depend on the
    generated client's internals. The body is declared gzipped when it is gzipped -- read
    off the bytes rather than from a setting, so the header cannot disagree with what it
    describes however the producer was configured.
    """
    url = urllib.parse.urljoin(
        base_url if base_url.endswith("/") else base_url + "/", path
    )
    # Ours last: the caller's headers carry identity, never the framing of this request.
    request_headers = {
        **(headers or {}),
        "Content-Type": "application/json;charset=utf-8",
    }
    if body.startswith(_GZIP_MAGIC):
        request_headers["Content-Encoding"] = "gzip"

    return client.request("PUT", url, content=body, headers=request_headers)


# Client headers any server may get. The rest, including those added by a user's
# httpx hook, are meant for the Opik server.
_GENERAL_HEADERS = frozenset(
    {"accept", "accept-encoding", "connection", "content-type", "user-agent"}
)


def send_without_opik_credentials(
    client: httpx.Client, request: httpx.Request, stream: bool = False
) -> httpx.Response:
    """Send `request` through `client` without the client's Opik headers or auth.

    Everything else the client is configured with -- TLS verification, proxy,
    timeouts, redirects -- still applies, and redirects keep the headers removed.
    """
    for header in client.headers:
        if header.lower() not in _GENERAL_HEADERS:
            request.headers.pop(header, None)
    request.headers.pop("Cookie", None)
    return client.send(request, stream=stream, auth=None)


class OpikHttpxClient(httpx.Client):
    def __init__(
        self,
        compress_json_requests: bool = True,
        compression_level: int = DEFAULT_COMPRESSION_LEVEL,
        **kwargs: Any,
    ) -> None:
        super().__init__(**kwargs)
        self.compress_json_requests = compress_json_requests
        self.compression_level = compression_level
        self.warnings: Dict[str, bool] = {}

    def build_request(
        self,
        method: str,
        url: Union[httpx.URL, str],
        *,
        content: Optional[
            Union[str, bytes, Iterable[bytes], AsyncIterable[bytes]]
        ] = None,
        data: Optional[Mapping[str, Any]] = None,
        files: Any = None,
        json: Any = None,
        params: Any = None,
        headers: Any = None,
        cookies: Any = None,
        timeout: Any = httpx.USE_CLIENT_DEFAULT,
        extensions: Any = None,
    ) -> httpx.Request:
        # we override this method to allow compression of JSON requests that is handled
        # by httpx.Client.request() as well as by httpx.Client.stream() (both used in the OPIK)
        if self.compress_json_requests:
            if method in ("POST", "PUT", "PATCH") and json is not None:
                # Serialised here whatever the size, so only *whether it is gzipped*
                # turns on the size. Handing a small body back to httpx instead would
                # re-encode it with different settings -- compact separators, and
                # `allow_nan=False`, which raises on a NaN this encoder writes -- and a
                # body would then be accepted or rejected according to its length.
                json_data = jsonlib.dumps(json).encode("utf-8")
                content = json_data
                json = None
                # Copied rather than mutated: the caller's dict is not ours to edit.
                headers = {} if headers is None else dict(headers)
                if len(json_data) >= MIN_COMPRESSED_ENTITY_BYTES:
                    content = gzip.compress(json_data, self.compression_level)
                    headers["Content-Encoding"] = "gzip"
                else:
                    # A caller's gzip label would otherwise outlive the body it described
                    # and the server would try to inflate plain JSON. Only gzip is
                    # dropped; any other encoding the caller set is theirs to keep.
                    for name in [
                        key for key in headers if key.lower() == "content-encoding"
                    ]:
                        if str(headers[name]).lower() == "gzip":
                            del headers[name]
                headers["Content-Length"] = str(len(content))
                if not any(key.lower() == "content-type" for key in headers):
                    # to avoid having it in headers two times with different cases in keys (e.g., streaming operations)
                    headers["Content-Type"] = "application/json;charset=utf-8"

        return super().build_request(
            method=method,
            url=url,
            content=content,
            data=data,
            files=files,
            json=json,
            params=params,
            headers=headers,
            cookies=cookies,
            timeout=timeout,
            extensions=extensions,
        )

    def send(self, request: httpx.Request, **kwargs: Any) -> httpx.Response:
        response = super().send(request, **kwargs)
        deprecation_message = response.headers.get(DEPRECATION_HEADER)
        if deprecation_message:
            message = "Deprecation warning for %s %s: %s"
            request_key = f"{request.method}:{request.url.path}"
            if request_key not in self.warnings:
                self.warnings[request_key] = True
                LOGGER.warning(
                    message, request.method, request.url, deprecation_message
                )

        return response
