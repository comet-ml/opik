import base64
import json
import urllib.parse
from typing import Final, Optional, Tuple

import httpx

import opik.config

from typing import TYPE_CHECKING

if TYPE_CHECKING:
    import opik


URL_ACCOUNT_DETAILS_POSTFIX: Final[str] = "api/rest/v2/account-details"
URL_WORKSPACE_GET_LIST_POSTFIX: Final[str] = "api/rest/v2/workspaces"
HEALTH_CHECK_URL_POSTFIX: Final[str] = "is-alive/ping"
ALLOWED_URL_CHARACTERS: Final[str] = ":/&?="


def ensure_ending_slash(url: str) -> str:
    return url.rstrip("/") + "/"


def get_ui_url(url_override: Optional[str] = None) -> str:
    if url_override is None:
        url_override = opik.config.OpikConfig().url_override
    return url_override.rstrip("/").removesuffix("/api") + "/"


def _encode_path_segment(value: str) -> str:
    return urllib.parse.quote(value, safe="")


def get_experiment_url_by_id(
    dataset_id: str, experiment_id: str, base_url: str, workspace: str
) -> str:
    ui_url = get_ui_url(base_url)
    workspace = _encode_path_segment(workspace)
    experiments = urllib.parse.quote(json.dumps([experiment_id]))
    return (
        f"{ui_url}{workspace}/experiments/{dataset_id}/compare"
        f"?experiments={experiments}"
    )


def get_project_url_by_workspace(
    workspace: str, project_name: str
) -> str:  # don't use or update, will be removed soon
    ui_url = get_ui_url()

    project_path = urllib.parse.quote(
        f"{workspace}/redirect/projects", safe=ALLOWED_URL_CHARACTERS
    )
    # Encode the whole name: an "&" left as is would end it, so "R&D" would be
    # read as name=R.
    query = urllib.parse.urlencode({"name": project_name}, quote_via=urllib.parse.quote)
    return urllib.parse.urljoin(ui_url, f"{project_path}?{query}")


def get_project_url_by_trace_id(trace_id: str, url_override: str) -> str:
    encoded_opik_url = base64.b64encode(url_override.encode("utf-8")).decode("utf-8")
    project_path = urllib.parse.quote(
        f"v1/session/redirect/projects/?trace_id={trace_id}&path={encoded_opik_url}",
        safe=ALLOWED_URL_CHARACTERS,
    )
    return urllib.parse.urljoin(ensure_ending_slash(url_override), project_path)


def get_dataset_url_by_id(
    base_url: str, workspace: str, project_id: str, dataset_id: str
) -> str:
    ui_url = get_ui_url(base_url)
    workspace = _encode_path_segment(workspace)
    return f"{ui_url}{workspace}/projects/{project_id}/datasets/{dataset_id}/items"


def get_test_suite_url_by_id(
    base_url: str, workspace: str, project_id: str, test_suite_id: str
) -> str:
    ui_url = get_ui_url(base_url)
    workspace = _encode_path_segment(workspace)
    return (
        f"{ui_url}{workspace}/projects/{project_id}/test-suites/{test_suite_id}/items"
    )


def get_project_url_by_id(base_url: str, project_id: str, workspace: str) -> str:
    ui_url = get_ui_url(base_url)
    workspace = _encode_path_segment(workspace)
    return f"{ui_url}{workspace}/projects/{project_id}/"


def get_agent_playground_url_by_project_id(
    base_url: str, project_id: str, workspace: str
) -> str:
    ui_url = get_ui_url(base_url)
    workspace = _encode_path_segment(workspace)
    return f"{ui_url}{workspace}/projects/{project_id}/agent-playground"


def get_base_url(url: str) -> str:
    parsed = urllib.parse.urlparse(url)
    base_url = f"{parsed.scheme}://{parsed.netloc}/"

    return base_url


def get_account_details_url(base_url: str) -> str:
    return urllib.parse.urljoin(base_url, URL_ACCOUNT_DETAILS_POSTFIX)


def get_workspace_list_url(base_url: str) -> str:
    return urllib.parse.urljoin(base_url, URL_WORKSPACE_GET_LIST_POSTFIX)


def get_is_alive_ping_url(base_url: str) -> str:
    return urllib.parse.urljoin(ensure_ending_slash(base_url), HEALTH_CHECK_URL_POSTFIX)


def is_aws_presigned_url(url: str) -> bool:
    return "X-Amz-Signature" in url or (
        "Signature=" in url and "AWSAccessKeyId=" in url
    )


def _origin(url: str) -> Optional[Tuple[str, bytes, Optional[int]]]:
    # Parsed with httpx, the same parser that sends the request, so the host
    # compared here is the host that receives it.
    try:
        parsed = httpx.URL(url)
    except httpx.InvalidURL:
        return None
    if parsed.scheme not in ("http", "https") or not parsed.raw_host:
        return None
    return parsed.scheme, parsed.raw_host.lower().rstrip(b"."), parsed.port


def is_same_origin(url: str, base_url: str) -> bool:
    origin = _origin(url)
    return origin is not None and origin == _origin(base_url)


def get_user_permissions_url(url_override: str) -> str:
    return urllib.parse.urljoin(
        ensure_ending_slash(url_override), "v1/private/workspace-permissions"
    )
