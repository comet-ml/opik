"""Detect whether a configured Opik deployment runs a hosted MCP server.

The CLI prefers the Opik-hosted MCP server (HTTP + browser OAuth) and falls back
to the local ``uvx opik-mcp`` server only when no hosted one is available. Rather
than hardcode which deployments offer one, we probe the configured deployment for
the capability — so any environment that runs (or later gains) a hosted server is
picked up with no code change.
"""

import logging
import urllib.parse
from typing import Final, Optional

import httpx

import opik.httpx_client as httpx_client
import opik.url_helpers as url_helpers

LOGGER = logging.getLogger(__name__)

WELL_KNOWN_OAUTH_PATH: Final[str] = ".well-known/oauth-authorization-server/opik"
MCP_ENDPOINT_PATH: Final[str] = "v1/mcp"
PROBE_TIMEOUT_SECONDS: Final[float] = 5.0


def detect_hosted_mcp_server(
    base_url: str, api_url: str, check_tls_certificate: bool
) -> Optional[str]:
    """Return the hosted Opik MCP server URL, or ``None`` if there is none.

    Probes the OAuth authorization-server metadata endpoint
    (``/.well-known/oauth-authorization-server/opik``) at the deployment root. A
    deployment running the MCP auth server serves valid OAuth metadata there; a
    deployment without it returns a 404 or the frontend's HTML catch-all, in which
    case the caller falls back to the local ``uvx`` server.

    The MCP endpoint itself is the Opik REST base (``api_url``) plus ``v1/mcp``
    (e.g. ``https://dev.comet.com/opik/api/`` -> ``…/opik/api/v1/mcp``). It is
    probed as well, because a deployment can serve the metadata without it.

    ``check_tls_certificate`` comes from the already-loaded ``OpikConfig`` so this
    probe does not re-read configuration.
    """
    well_known_url = urllib.parse.urljoin(
        url_helpers.ensure_ending_slash(base_url), WELL_KNOWN_OAUTH_PATH
    )

    try:
        response = _probe(well_known_url, check_tls_certificate)
    except (httpx.HTTPError, OSError):
        # Network/TLS/timeout failures mean "no reachable hosted server" — fall
        # back to the local server. Anything else (bugs, KeyboardInterrupt) is
        # left to propagate.
        LOGGER.debug(
            "Could not probe for a hosted MCP server at %s",
            well_known_url,
            exc_info=True,
        )
        return None

    if response.status_code != 200:
        return None

    try:
        metadata = response.json()
    except ValueError:
        # The frontend catch-all returns HTML (the SPA index) with a 200 status;
        # `response.json()` raises (JSONDecodeError is a ValueError) — treat
        # anything that is not OAuth metadata JSON as "no hosted server".
        return None

    if not isinstance(metadata, dict) or "authorization_endpoint" not in metadata:
        return None

    mcp_url = _mcp_endpoint_url(api_url)
    # The Opik backend serves the metadata, while the MCP server is a service of
    # its own: with MCP OAuth on and no server deployed, the backend answers 404
    # at the MCP path. Only that answer rules the server out, so an outage does
    # not move a user to the local server; the post-install check reports it.
    try:
        mcp_response = _probe(mcp_url, check_tls_certificate)
    except (httpx.HTTPError, OSError):
        return mcp_url
    if mcp_response.status_code == 404:
        return None

    return mcp_url


def detect_open_source_mcp_server(
    api_url: str, check_tls_certificate: bool
) -> Optional[str]:
    """Return the MCP server URL an open-source Opik serves, or ``None``.

    Open-source Opik has no sign-in, so there is no OAuth metadata to look for:
    the MCP endpoint (``api_url`` plus ``v1/mcp``) is probed directly.
    """
    mcp_url = _mcp_endpoint_url(api_url)
    if not serves_mcp_without_sign_in(mcp_url, check_tls_certificate):
        return None
    return mcp_url


def serves_mcp_without_sign_in(mcp_url: str, check_tls_certificate: bool) -> bool:
    """Whether an MCP server that takes no sign-in answers at ``mcp_url``.

    A bodyless GET has no MCP session, so the server answers it with a JSON-RPC
    error. An Opik without the server answers 404, and one that wants a sign-in
    answers 401.
    """
    try:
        response = _probe(mcp_url, check_tls_certificate)
    except (httpx.HTTPError, OSError):
        LOGGER.debug("Could not probe for an MCP server at %s", mcp_url, exc_info=True)
        return False
    # An AI client sends POST, which a redirect can turn into a GET.
    if response.history or response.status_code in (401, 403, 404):
        return False
    try:
        body = response.json()
    except ValueError:
        return False
    return isinstance(body, dict) and body.get("jsonrpc") == "2.0"


def _mcp_endpoint_url(api_url: str) -> str:
    return urllib.parse.urljoin(
        url_helpers.ensure_ending_slash(api_url), MCP_ENDPOINT_PATH
    )


def _probe(url: str, check_tls_certificate: bool) -> httpx.Response:
    # The probes are bodyless GETs, so request compression does not apply.
    with httpx_client.get(
        workspace=None,
        api_key=None,
        check_tls_certificate=check_tls_certificate,
        compress_json_requests=False,
    ) as client:
        return client.get(url, timeout=PROBE_TIMEOUT_SECONDS)
