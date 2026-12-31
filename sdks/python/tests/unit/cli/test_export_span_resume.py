import json
import sqlite3
from unittest import mock

import click.testing

from opik.cli.exports import project
from opik.cli import main
from opik.rest_api.core import api_error


def _page(items, total=1):
    page = mock.MagicMock()
    page.content = items
    page.total = total
    return page


def _item(item_id, trace_id=None):
    item = mock.MagicMock()
    item.id = item_id
    item.trace_id = trace_id
    item.model_dump.return_value = {"id": item_id, "trace_id": trace_id}
    return item


def _state(directory):
    with sqlite3.connect(directory / "export_manifest.db") as db:
        downloaded = {
            row[0] for row in db.execute("SELECT trace_id FROM downloaded_traces")
        }
        status = db.execute("SELECT value FROM status WHERE key = 'status'").fetchone()[
            0
        ]
    return downloaded, status


def test_cli_export__failed_span_page__resume_fetches_missing_span(tmp_path):
    client = mock.MagicMock()
    trace = _item("trace-1")
    span = _item("span-1", trace.id)
    client.rest_client.traces.get_traces_by_project.return_value = _page([trace])
    span_api = client.rest_client.spans.get_spans_by_project
    span_api.side_effect = api_error.ApiError(status_code=503)
    args = [
        "export",
        "workspace",
        "project",
        "traces",
        "--path",
        str(tmp_path),
        "--no-attachments",
    ]
    directory = tmp_path / "workspace" / "projects" / "project-id"
    trace_file = directory / "trace_trace-1.json"

    with (
        mock.patch.object(project.opik, "Opik", return_value=client),
        mock.patch(
            "opik.cli.exports.utils.rest_helpers.resolve_project_id_by_name_optional",
            return_value="project-id",
        ),
        mock.patch.object(project._fetch_spans_page.retry, "sleep"),
        mock.patch.object(project.time, "sleep"),
    ):
        first = click.testing.CliRunner().invoke(main.cli, args)
        first_state = _state(directory)
        first_spans = (
            json.loads(trace_file.read_text())["spans"] if trace_file.exists() else None
        )
        calls_after_failure = span_api.call_count
        span_api.side_effect = None
        span_api.return_value = _page([span])
        second = click.testing.CliRunner().invoke(main.cli, args)
        second_state = _state(directory)
        second_spans = json.loads(trace_file.read_text())["spans"]

    assert first.exit_code == 0
    assert "completed with errors" in first.output
    assert "No traces found in the project" not in first.output
    assert calls_after_failure == 40
    assert first_spans is None
    assert first_state == (set(), "in_progress")
    assert second.exit_code == 0, second.output
    assert "Successfully exported" in second.output
    assert span_api.call_count > calls_after_failure
    assert [span["id"] for span in second_spans] == ["span-1"]
    assert second_state == ({"trace-1"}, "completed")


def test_cli_export__middle_span_page_fails__reuses_only_complete_chunks(tmp_path):
    client = mock.MagicMock()
    traces = [_item(f"trace-{i}") for i in range(1, 5)]
    spans = [_item(f"span-{i}", f"trace-{i}") for i in (1, 3, 4)]
    trace_api = client.rest_client.traces.get_traces_by_project
    trace_api.side_effect = lambda **kw: _page(
        traces[(kw["page"] - 1) * 2 : kw["page"] * 2], total=4
    )
    span_api = client.rest_client.spans.get_spans_by_project
    phase = "first"
    scans = 0

    def fetch_spans(**kw):
        nonlocal scans
        page = kw["page"]
        if page == 1:
            scans += 1
        if phase == "first" and scans == 1:
            return _page([spans[0]])
        if phase == "first" and page == 2:
            raise api_error.ApiError(status_code=503)
        if page == 1:
            return _page(spans[1:])
        return _page([])

    span_api.side_effect = fetch_spans
    args = [
        "export",
        "workspace",
        "project",
        "traces",
        "--path",
        str(tmp_path),
        "--no-attachments",
        "--page-size",
        "2",
    ]
    directory = tmp_path / "workspace" / "projects" / "project-id"
    with (
        mock.patch.object(project.opik, "Opik", return_value=client),
        mock.patch(
            "opik.cli.exports.utils.rest_helpers.resolve_project_id_by_name_optional",
            return_value="project-id",
        ),
        mock.patch.object(project._fetch_spans_page.retry, "sleep"),
        mock.patch.object(project.time, "sleep"),
    ):
        first = click.testing.CliRunner().invoke(main.cli, args)
        first_state = _state(directory)
        saved = {p.name: p.read_bytes() for p in directory.glob("trace_*.json")}
        phase = "resume"
        second = click.testing.CliRunner().invoke(main.cli, args)
        second_state = _state(directory)

    assert "completed with errors" in first.output
    assert first_state == ({"trace-1", "trace-2"}, "in_progress")
    assert set(saved) == {"trace_trace-1.json", "trace_trace-2.json"}
    assert json.loads(saved["trace_trace-2.json"])["spans"] == []
    assert "Successfully exported" in second.output
    assert all((directory / name).read_bytes() == data for name, data in saved.items())
    assert second_state == ({trace.id for trace in traces}, "completed")
    for index in (3, 4):
        data = json.loads((directory / f"trace_trace-{index}.json").read_text())
        assert [span["id"] for span in data["spans"]] == [f"span-{index}"]


def test_export__attachment_download_fails__resume_retries(tmp_path):
    client = mock.MagicMock()
    trace = _item("trace-1")
    client.rest_client.traces.get_traces_by_project.return_value = _page([trace])
    client.rest_client.spans.get_spans_by_project.return_value = _page([])
    attachment_client = client.get_attachment_client.return_value
    attachment = mock.MagicMock(
        file_name="file.txt", mime_type="text/plain", file_size=4
    )
    attachment_client.get_attachment_list.return_value = [attachment]
    attachment_client.download_attachment.side_effect = [
        OSError("unavailable"),
        [b"data"],
    ]
    args = ["export", "workspace", "project", "traces", "--path", str(tmp_path)]
    directory = tmp_path / "workspace" / "projects" / "project-id"
    with (
        mock.patch.object(project.opik, "Opik", return_value=client),
        mock.patch(
            "opik.cli.exports.utils.rest_helpers.resolve_project_id_by_name_optional",
            return_value="project-id",
        ),
    ):
        first = click.testing.CliRunner().invoke(main.cli, args)
        first_state = _state(directory)
        second = click.testing.CliRunner().invoke(main.cli, args)
        second_state = _state(directory)

    assert "completed with errors" in first.output
    assert first_state == (set(), "in_progress")
    assert "Successfully exported" in second.output
    assert second_state == ({"trace-1"}, "completed")
    assert (
        directory / "attachments" / "trace" / "trace-1" / "file.txt"
    ).read_bytes() == b"data"
    assert attachment_client.download_attachment.call_count == 2
