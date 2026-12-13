import datetime

from opik.api_objects.attachment import Attachment
from opik.api_objects.span.span_data import SpanData
from ....testlib import assert_equal, ANY_BUT_NONE


def test_span_data__as_start_parameters__includes_parent_span_id():
    span_data = SpanData(
        trace_id="trace-1",
        id="span-1",
        parent_span_id="parent-1",
        start_time=datetime.datetime.now(),
        project_name="test",
        name="span-name",
        source="sdk",
    )

    expected_parameters = {
        "id": "span-1",
        "start_time": ANY_BUT_NONE,
        "project_name": "test",
        "trace_id": "trace-1",
        "parent_span_id": "parent-1",
        "name": "span-name",
        "source": "sdk",
    }

    assert_equal(expected_parameters, span_data.as_start_parameters)


def test_span_data__as_start_parameters__excludes_parent_span_id_when_none():
    span_data = SpanData(
        trace_id="trace-1",
        id="span-1",
        parent_span_id=None,
        start_time=datetime.datetime.now(),
        project_name="test",
    )

    params = span_data.as_start_parameters
    assert "parent_span_id" not in params


def test_span_data__update_attachments__does_not_mutate_caller_lists():
    shared = [Attachment(data=b"logo", file_name="logo.png")]
    initial = [Attachment(data=b"init", file_name="init.txt")]

    first = SpanData(trace_id="trace-1", attachments=initial)
    first.update(attachments=shared)
    first.update(attachments=[Attachment(data=b"a", file_name="a.txt")])

    second = SpanData(trace_id="trace-1")
    second.update(attachments=shared)
    second.update(attachments=[Attachment(data=b"b", file_name="b.txt")])

    assert [a.file_name for a in initial] == ["init.txt"]
    assert [a.file_name for a in shared] == ["logo.png"]
    assert [a.file_name for a in first.attachments] == [
        "init.txt",
        "logo.png",
        "a.txt",
    ]
    assert [a.file_name for a in second.attachments] == ["logo.png", "b.txt"]
