import base64
import json
from typing import Any, Dict, List, Tuple
from unittest import mock

import httpx
import pytest

from opik import exceptions, id_helpers
from opik.api_objects import opik_client


class FakeOpikServer:
    def __init__(self, respx_mock: Any) -> None:
        self.records: Dict[str, List[Dict[str, Any]]] = {"traces": [], "spans": []}
        self.search_requests: List[Dict[str, Any]] = []
        self.rejected_paths: Tuple[str, ...] = ()
        self.unreachable_paths: Tuple[str, ...] = ()
        respx_mock.route().mock(side_effect=self._handle)

    def add_trace(self, **fields: Any) -> None:
        trace = self.add_record("traces", name="trace", **fields)
        fields.update(trace_id=trace["id"], type="general")
        parent = self.add_record("spans", name="parent", **fields)
        self.add_record("spans", name="child", parent_span_id=parent["id"], **fields)

    def add_record(self, kind: str, **fields: Any) -> Dict[str, Any]:
        record = {
            "id": id_helpers.generate_id(),
            "project_name": "source",
            "start_time": "2026-01-01T00:00:00Z",
            "end_time": "2026-01-01T00:00:01Z",
            **fields,
        }
        self.records[kind].append(record)
        return record

    def find(self, kind: str, project_name: str) -> List[Dict[str, Any]]:
        return [r for r in self.records[kind] if r["project_name"] == project_name]

    def _handle(self, request: httpx.Request) -> httpx.Response:
        path = request.url.path
        if path.endswith(self.unreachable_paths):
            raise httpx.ConnectError("server is down")
        if path.endswith(self.rejected_paths):
            return httpx.Response(400)

        kind, action = path.split("/")[-2:]
        body = json.loads(request.content or "{}")
        if action == "search":
            return self._search(kind, body)
        if action == "batch":
            self.records[kind].extend(body[kind])
        if action == "delete":
            # Without a project, the backend deletes the ids in every project.
            self.records["traces"] = [
                t
                for t in self.records["traces"]
                if t["id"] not in body["ids"]
                or t["project_name"] != body.get("project_id", t["project_name"])
            ]
        return httpx.Response(200)

    def _search(self, kind: str, request: Dict[str, Any]) -> httpx.Response:
        self.search_requests.append(request)
        project = request["project_name"]  # also used as the project id
        records = [{**r, "project_id": project} for r in self.find(kind, project)]
        records.sort(key=lambda record: record["id"], reverse=True)
        last_id = request.get("last_retrieved_id")
        page = [r for r in records if last_id is None or r["id"] < last_id]
        lines = [json.dumps(record) + "\n" for record in page[: request["limit"]]]
        return httpx.Response(200, content="".join(lines))


@pytest.fixture
def server(respx_mock):
    return FakeOpikServer(respx_mock)


@pytest.fixture
def client(server, monkeypatch):
    monkeypatch.setenv("OPIK_ENABLE_JSON_REQUEST_COMPRESSION", "False")
    client = opik_client.Opik(host="http://opik.test/api")
    yield client
    client.end(flush=False)


def test_copy_traces__happyflow(server, client):
    fields = {"input": {"question": "q"}, "environment": "prod", "source": "playground"}
    server.add_trace(thread_id="thread", total_estimated_cost=0.5, **fields)

    client.copy_traces("source", "destination")
    client.flush()

    (original,) = server.find("traces", "source")
    (trace,) = server.find("traces", "destination")
    spans = {span["name"]: span for span in server.find("spans", "destination")}
    assert trace["id"] != original["id"]
    assert trace["thread_id"] == "thread"
    assert trace.items() >= fields.items()
    assert spans["parent"].get("parent_span_id") is None
    assert spans["child"]["parent_span_id"] == spans["parent"]["id"]
    for span in spans.values():
        assert span["trace_id"] == trace["id"]
        assert span["total_estimated_cost"] == 0.5
        assert span.items() >= fields.items()


def test_copy_traces_delete__over_default_search_limit__all_moved(server, client):
    for _ in range(1001):
        server.add_trace()

    client.copy_traces("source", "destination", delete_original_project=True)

    assert server.find("traces", "source") == []
    assert len(server.find("traces", "destination")) == 1001
    assert len(server.find("spans", "destination")) == 2002
    assert all(r["limit"] <= 500 and not r["truncate"] for r in server.search_requests)


def test_copy_traces__unreadable_parent__child_copied_as_top_level(server, client):
    server.add_trace()
    server.records["spans"][0]["start_time"] = None
    server.add_trace(start_time=None)

    client.copy_traces("source", "destination")
    client.flush()

    assert len(server.find("traces", "destination")) == 1
    (span,) = server.find("spans", "destination")
    assert span["name"] == "child"
    assert span.get("parent_span_id") is None


@pytest.mark.parametrize("kind", ["traces", "spans"])
def test_copy_traces_delete__unreadable_record__nothing_deleted(server, client, kind):
    server.add_trace()
    server.records[kind][0]["start_time"] = None

    with pytest.raises(ValueError, match="could not be parsed"):
        client.copy_traces("source", "destination", delete_original_project=True)

    assert len(server.find("traces", "source")) == 1


def test_copy_traces_delete__same_id_in_other_project__other_trace_kept(server, client):
    trace = server.add_record("traces", name="trace")
    server.add_record("traces", id=trace["id"], project_name="other")

    client.copy_traces("source", "destination", delete_original_project=True)

    assert server.find("traces", "source") == []
    assert len(server.find("traces", "other")) == 1


def test_copy_traces_delete__queued_data_moved_too(server, client):
    server.add_trace()
    client.trace(name="queued", project_name="source").span(name="queued-span")

    client.copy_traces("source", "destination", delete_original_project=True)

    assert server.find("traces", "source") == []
    traces = server.find("traces", "destination")
    spans = server.find("spans", "destination")
    assert {trace["name"] for trace in traces} == {"trace", "queued"}
    assert {span["name"] for span in spans} == {"parent", "child", "queued-span"}


def test_copy_traces_delete__queued_data_rejected__nothing_copied(server, client):
    server.add_trace()
    server.rejected_paths = ("/traces/batch",)
    client.trace(name="queued", project_name="source")

    with pytest.raises(exceptions.OpikException, match="Nothing was copied"):
        client.copy_traces("source", "destination", delete_original_project=True)

    assert len(server.find("traces", "source")) == 1
    assert server.find("traces", "destination") == []


def test_copy_traces_delete__copies_rejected__nothing_deleted(server, client):
    # Full batches are sent, and rejected, while the rest is still being queued.
    for _ in range(2000):
        server.add_trace()
    server.rejected_paths = ("/traces/batch",)

    with pytest.raises(exceptions.OpikException, match="were not deleted"):
        client.copy_traces("source", "destination", delete_original_project=True)

    assert len(server.find("traces", "source")) == 2000
    assert client.last_flush_result.dropped_items == 2000


def test_copy_traces_delete__upload_fails__only_that_copy_stops(server, client):
    # Above the 256 KB limit, so the SDK uploads it as an attachment.
    image = base64.b64encode(b"\x89PNG\r\n\x1a\n" + bytes(200_000)).decode()
    server.add_trace(input={"image": image})
    server.add_trace(project_name="other")
    server.rejected_paths = ("/attachment/upload-start",)

    with pytest.raises(exceptions.OpikException, match="were not deleted"):
        client.copy_traces("source", "destination", delete_original_project=True)
    client.copy_traces("other", "destination", delete_original_project=True)

    assert len(server.find("traces", "source")) == 1
    assert server.find("traces", "other") == []


def test_copy_traces_delete__copies_parked__nothing_deleted(
    server, client, monkeypatch
):
    monkeypatch.setattr("tenacity.nap.time", mock.Mock())  # no wait between retries
    server.add_trace()
    # The SDK keeps messages for a later replay when it can't connect to the server.
    server.unreachable_paths = ("/traces/batch", "/is-alive/ping")

    with pytest.raises(exceptions.OpikException, match="were not deleted"):
        client.copy_traces("source", "destination", delete_original_project=True)

    assert len(server.find("traces", "source")) == 1
