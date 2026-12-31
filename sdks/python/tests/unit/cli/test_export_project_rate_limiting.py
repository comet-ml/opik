"""Tests for rate-limiting resilience in project export.

Covers the changes introduced to handle server-side 429 throttling:

  Retry wait behaviour (via export_traces public API)
    - 429 with Retry-After header → sleep honours header value
    - 429 with Retry-After exceeding cap → sleep falls back to 30 s
    - 429 with no Retry-After → sleep is 30 s
    - non-429 transient error → sleep is in exponential backoff range [2, 60] s

  export_traces (page-fetch failures)
    - 429 on page N → page is skipped, remaining pages still fetched, had_errors=True
    - all pages succeed → had_errors=False, all traces exported
    - middle page failure → subsequent pages still exported

  export_traces (span-fetch failures)
    - bulk span fetch raises repeatedly → traces exported with empty spans, had_errors=True

  export_traces (inter-page delay)
    - time.sleep NOT called between successful full pages (inter-page sleep removed)
    - time.sleep not called after partial (terminal) page

  export_single_project (had_errors propagation)
    - returns 4-tuple; had_errors=False on clean run, True when errors occurred
    - first element is 0 when no traces exported or skipped, 1 otherwise

  export_single_project (manifest lifecycle)
    - the export manifest is closed before returning, whatever the outcome
    - no export_manifest.db-wal / -shm files are left after the export
"""

import sqlite3
import tempfile
from pathlib import Path
from unittest.mock import MagicMock, patch

import pytest

from opik.rest_api.core.api_error import ApiError

_MODULE = "opik.cli.exports.project"


# ---------------------------------------------------------------------------
# Helpers
# ---------------------------------------------------------------------------


def _make_mock_trace(trace_id: str) -> MagicMock:
    t = MagicMock()
    t.id = trace_id
    t.name = f"trace-{trace_id}"
    t.model_dump.return_value = {
        "id": trace_id,
        "name": f"trace-{trace_id}",
        "start_time": None,
        "end_time": None,
        "input": {},
        "output": {},
        "metadata": {},
        "tags": [],
        "feedback_scores": [],
        "error_info": None,
        "thread_id": None,
        "created_at": None,
        "created_by": None,
        "last_updated_at": None,
        "last_updated_by": None,
        "visibility_mode": None,
        "ttft": None,
        "project_name": "test-project",
    }
    return t


def _make_page(traces, total=None):
    page = MagicMock()
    page.content = traces
    page.total = total if total is not None else len(traces)
    return page


def _make_full_page(n=500, offset=0):
    """Return a page with exactly *n* mock traces (matches the internal page_size=500).

    Use *offset* to generate distinct trace IDs across pages.
    """
    return _make_page([_make_mock_trace(f"bulk-{offset + i}") for i in range(n)])


def _uuid7(n: int) -> str:
    """Deterministic, valid UUIDv7 string for trace index *n*.

    Version nibble is 7 and the variant nibble is RFC-4122 (8), so
    ``uuid.UUID(...).version == 7`` — this is what makes the exporter build a
    bounded ``trace_id`` range filter instead of falling back to a full scan.
    """
    high = f"{0x0190A1B2C3D4 + n:012x}"
    return f"{high[:8]}-{high[8:12]}-7000-8000-{n:012x}"


def _make_full_page_uuid7(n=500, offset=0):
    """Like ``_make_full_page`` but with UUIDv7 trace ids (bounded-scan path)."""
    return _make_page([_make_mock_trace(_uuid7(offset + i)) for i in range(n)])


# ---------------------------------------------------------------------------
# Retry wait behaviour — tested via export_traces (public API)
# ---------------------------------------------------------------------------


class TestExportTracesRetryWaitBehaviour:
    """Verify that the export-specific retry decorator applies the correct wait
    durations when the underlying page-fetch raises errors.  Tests go through
    the public export_traces entrypoint so the actual retry decorator fires;
    time.sleep is patched to capture what tenacity passes to it.
    """

    def _run_with_first_call_raising(self, exc, tmp_path):
        """Run export_traces where the first page fetch raises *exc* then succeeds."""
        from opik.cli.exports.project import export_traces

        trace = _make_mock_trace("t1")
        call_count = 0

        def get_traces_side_effect(*args, **kwargs):
            nonlocal call_count
            call_count += 1
            if call_count == 1:
                raise exc
            return _make_page([trace])

        mock_client = MagicMock()
        mock_client.rest_client.traces.get_traces_by_project.side_effect = (
            get_traces_side_effect
        )

        with patch(f"{_MODULE}._fetch_traces_page.retry.sleep") as mock_sleep:
            export_traces(
                client=mock_client,
                project_name="proj",
                project_dir=tmp_path,
                max_results=None,
                filter_string=None,
                show_progress=False,
            )

        return [c.args[0] for c in mock_sleep.call_args_list]

    def test_export_traces__page_fetch_429_with_retry_after_header__sleep_honours_header(
        self, tmp_path
    ):
        exc = ApiError(status_code=429, headers={"retry-after": "45"})
        sleep_calls = self._run_with_first_call_raising(exc, tmp_path)
        # Jitter adds 0–5 s on top of the header value.
        assert any(45.0 <= s <= 50.0 for s in sleep_calls)

    def test_export_traces__page_fetch_429_retry_after_exceeds_cap__sleep_clamped_to_max(
        self, tmp_path
    ):
        # 200 s > _EXPORT_MAX_RETRY_AFTER_SECONDS (120 s) → clamped to 120 s
        exc = ApiError(status_code=429, headers={"retry-after": "200"})
        sleep_calls = self._run_with_first_call_raising(exc, tmp_path)
        # Jitter adds 0–5 s on top of the 120 s cap.
        assert any(120.0 <= s <= 125.0 for s in sleep_calls)

    def test_export_traces__page_fetch_429_retry_after_http_date__sleep_honours_header(
        self, tmp_path
    ):
        import email.utils
        import time

        # Build an HTTP-date Retry-After 60 seconds in the future.
        future = email.utils.formatdate(timeval=time.time() + 60, usegmt=True)
        exc = ApiError(status_code=429, headers={"retry-after": future})
        sleep_calls = self._run_with_first_call_raising(exc, tmp_path)
        # Should sleep approximately 60 s (allow ±2 s for execution) plus 0–5 s jitter.
        assert any(58.0 <= s <= 67.0 for s in sleep_calls)

    def test_export_traces__page_fetch_429_no_retry_after_header__sleep_is_30s(
        self, tmp_path
    ):
        exc = ApiError(status_code=429, headers={})
        sleep_calls = self._run_with_first_call_raising(exc, tmp_path)
        # Jitter adds 0–5 s on top of the 30 s fallback.
        assert any(30.0 <= s <= 35.0 for s in sleep_calls)

    def test_export_traces__page_fetch_non_429_transient_error__sleep_is_exponential_backoff(
        self, tmp_path
    ):
        exc = ApiError(status_code=503)
        sleep_calls = self._run_with_first_call_raising(exc, tmp_path)
        # Backoff is exponential starting at 2 s, capped at 60 s.
        assert any(2.0 <= s <= 60.0 for s in sleep_calls)


# ---------------------------------------------------------------------------
# export_traces — page-fetch failures
# ---------------------------------------------------------------------------


class TestExportTracesPageFetchFailures:
    def test_export_traces__first_page_429__skips_page_and_continues(self):
        from opik.cli.exports.project import export_traces

        trace_p2 = _make_mock_trace("t-p2")
        mock_client = MagicMock()

        with tempfile.TemporaryDirectory() as tmp:
            with patch(f"{_MODULE}._fetch_traces_page") as mock_fetch:
                mock_fetch.side_effect = [
                    ApiError(status_code=429, body="rate limited"),
                    _make_page([trace_p2]),
                    _make_page([]),
                ]
                with patch(f"{_MODULE}.time.sleep"):
                    exported, skipped, had_errors = export_traces(
                        client=mock_client,
                        project_name="proj",
                        project_dir=Path(tmp),
                        max_results=None,
                        filter_string=None,
                        show_progress=False,
                    )

        assert had_errors is True
        assert exported == 1
        assert skipped == 0

    def test_export_traces__all_pages_succeed__happyflow(self):
        from opik.cli.exports.project import export_traces

        traces = [_make_mock_trace("t1"), _make_mock_trace("t2")]
        mock_client = MagicMock()

        with tempfile.TemporaryDirectory() as tmp:
            with patch(f"{_MODULE}._fetch_traces_page") as mock_fetch:
                mock_fetch.side_effect = [
                    _make_page(traces),
                    _make_page([]),
                ]
                with patch(f"{_MODULE}.time.sleep"):
                    exported, skipped, had_errors = export_traces(
                        client=mock_client,
                        project_name="proj",
                        project_dir=Path(tmp),
                        max_results=None,
                        filter_string=None,
                        show_progress=False,
                    )

        assert had_errors is False
        assert exported == 2

    def test_export_traces__middle_page_fails__subsequent_pages_still_exported(self):
        """A failed page in the middle must not prevent later pages from being fetched."""
        from opik.cli.exports.project import export_traces

        # Use page_size=2 so pages with 2 traces are "full" (2 == page_size).
        # Keeps file-write count tiny (4 files) while still exercising the
        # pagination loop — the loop only breaks early on a *short* page.
        page1 = _make_full_page(2, offset=0)
        page3 = _make_full_page(2, offset=2)
        mock_client = MagicMock()

        with tempfile.TemporaryDirectory() as tmp:
            with patch(f"{_MODULE}._fetch_traces_page") as mock_fetch:
                mock_fetch.side_effect = [
                    page1,  # page 1: OK, 2 traces
                    ApiError(status_code=429),  # page 2: rate limited
                    page3,  # page 3: OK, 2 traces
                    _make_page([]),  # page 4: end
                ]
                with patch(f"{_MODULE}._fetch_spans_page", return_value=_make_page([])):
                    with patch(f"{_MODULE}.time.sleep"):
                        exported, skipped, had_errors = export_traces(
                            client=mock_client,
                            project_name="proj",
                            project_dir=Path(tmp),
                            max_results=None,
                            filter_string=None,
                            show_progress=False,
                            page_size=2,
                        )

        assert had_errors is True
        assert exported == 4  # page 1 and page 3 traces both exported

    def test_export_traces__consecutive_failures_reach_cap__export_aborted(self):
        """After MAX_CONSECUTIVE_PAGE_FAILURES pages in a row fail, the loop aborts."""
        from opik.cli.exports.project import (
            export_traces,
            MAX_CONSECUTIVE_PAGE_FAILURES,
        )

        mock_client = MagicMock()

        # Every page raises a transient error
        with tempfile.TemporaryDirectory() as tmp:
            with patch(f"{_MODULE}._fetch_traces_page") as mock_fetch:
                mock_fetch.side_effect = ApiError(status_code=503)
                with patch(f"{_MODULE}.time.sleep"):
                    exported, skipped, had_errors = export_traces(
                        client=mock_client,
                        project_name="proj",
                        project_dir=Path(tmp),
                        max_results=None,
                        filter_string=None,
                        show_progress=False,
                    )

        assert had_errors is True
        assert exported == 0
        # Should have stopped after MAX_CONSECUTIVE_PAGE_FAILURES attempts
        assert mock_fetch.call_count == MAX_CONSECUTIVE_PAGE_FAILURES

    def test_export_traces__permanent_api_error__raises_instead_of_skipping(self):
        """A 400 Bad Request must not be silently skipped — it should propagate."""
        from opik.cli.exports.project import export_traces

        mock_client = MagicMock()

        with tempfile.TemporaryDirectory() as tmp:
            with patch(f"{_MODULE}._fetch_traces_page") as mock_fetch:
                mock_fetch.side_effect = ApiError(status_code=400, body="bad request")
                with patch(f"{_MODULE}.time.sleep"):
                    with pytest.raises(ApiError) as exc_info:
                        export_traces(
                            client=mock_client,
                            project_name="proj",
                            project_dir=Path(tmp),
                            max_results=None,
                            filter_string=None,
                            show_progress=False,
                        )

        assert exc_info.value.status_code == 400
        # Should have raised immediately, not retried
        assert mock_fetch.call_count == 1


# ---------------------------------------------------------------------------
# export_traces — span-fetch failures
# ---------------------------------------------------------------------------


class TestExportTracesSpanFetchFailures:
    def test_export_traces__bulk_span_fetch_fails__traces_exported_with_empty_spans(
        self,
    ):
        """When the bulk span page fetch keeps failing, traces are still written
        (with empty span lists) and had_errors is set to True."""
        from opik.cli.exports.project import export_traces

        t1 = _make_mock_trace("t1")
        t2 = _make_mock_trace("t2")
        mock_client = MagicMock()

        with tempfile.TemporaryDirectory() as tmp:
            with patch(f"{_MODULE}._fetch_traces_page") as mock_trace_fetch:
                mock_trace_fetch.side_effect = [
                    _make_page([t1, t2]),
                    _make_page([]),
                ]
                with patch(f"{_MODULE}._fetch_spans_page") as mock_span_fetch:
                    mock_span_fetch.side_effect = ApiError(status_code=503)
                    with patch(f"{_MODULE}.time.sleep"):
                        exported, skipped, had_errors = export_traces(
                            client=mock_client,
                            project_name="proj",
                            project_dir=Path(tmp),
                            max_results=None,
                            filter_string=None,
                            show_progress=False,
                        )

        assert had_errors is True
        assert exported == 2  # both trace files written, just without spans
        assert skipped == 0


# ---------------------------------------------------------------------------
# export_traces — bounded-chunk (memory) behaviour
# ---------------------------------------------------------------------------


class TestExportTracesChunking:
    def test_export_traces__large_project_flushes_in_bounded_chunks(self):
        """A multi-page export writes traces incrementally, one bounded chunk at
        a time, instead of buffering every trace and span before the first write.
        Incremental flushing is what keeps peak memory from scaling with the
        whole project (the previous all-at-once design OOM'd on large projects).

        The export is driven purely through the public ``export_traces`` API,
        mocking only the public REST client boundary
        (``traces.get_traces_by_project`` / ``spans.get_spans_by_project``) — no
        private helpers are patched.  Correctness is asserted on the returned
        tuple and the final ``trace_*.json`` artifacts.  The bounded-chunk
        property is asserted through robust invariants observed at the public
        span endpoint (files already on disk when each span fetch fires), not a
        brittle exact-call-order snapshot: the assertions hold regardless of the
        exact chunk boundary the implementation picks.
        """
        from opik.cli.exports.project import export_traces

        # UUIDv7 ids so each chunk builds a bounded trace_id range filter and
        # scans spans per chunk (the common, memory-bounded path).
        page1 = _make_full_page_uuid7(2, offset=0)
        page2 = _make_full_page_uuid7(2, offset=2)
        page3 = _make_full_page_uuid7(2, offset=4)
        mock_client = MagicMock()
        expected_ids = [_uuid7(i) for i in range(6)]

        with tempfile.TemporaryDirectory() as tmp:
            project_dir = Path(tmp)
            files_on_disk_at_each_span_fetch = []

            def span_fetch_side_effect(*args, **kwargs):
                # How many trace files already exist when a span fetch begins.
                # A growing, sub-total count proves earlier chunks were flushed
                # to disk before later chunks are processed (incremental), rather
                # than one all-at-once sweep after buffering everything.
                files_on_disk_at_each_span_fetch.append(
                    len(list(project_dir.glob("trace_*.json")))
                )
                return _make_page([])

            mock_client.rest_client.traces.get_traces_by_project.side_effect = [
                page1,
                page2,
                page3,
                _make_page([]),
            ]
            mock_client.rest_client.spans.get_spans_by_project.side_effect = (
                span_fetch_side_effect
            )

            with patch(f"{_MODULE}.time.sleep"):
                exported, skipped, had_errors = export_traces(
                    client=mock_client,
                    project_name="proj",
                    project_dir=project_dir,
                    max_results=None,
                    filter_string=None,
                    show_progress=False,
                    page_size=2,
                )

            # Public result contract.
            assert (exported, skipped, had_errors) == (6, 0, False)

            # Final artifacts: exactly the six expected trace files were written.
            written_ids = sorted(
                p.name[len("trace_") : -len(".json")]
                for p in project_dir.glob("trace_*.json")
            )
            assert written_ids == sorted(expected_ids)

        # Bounded-chunk invariants (robust to the exact chunk boundary):
        #  - more than one span-fetch session → work is chunked, not one sweep;
        #  - counts never decrease → files accumulate as chunks flush;
        #  - a later fetch sees files already written → earlier chunks were
        #    flushed to disk before the last chunk was processed, so only ~one
        #    chunk's worth of traces is held in memory at a time.
        assert len(files_on_disk_at_each_span_fetch) > 1
        assert files_on_disk_at_each_span_fetch == sorted(
            files_on_disk_at_each_span_fetch
        )
        assert files_on_disk_at_each_span_fetch[0] == 0
        assert files_on_disk_at_each_span_fetch[-1] > 0

    def test_export_traces__non_uuid7_ids__span_scan_bounded_per_chunk(self):
        """When trace ids aren't UUIDv7 the span scan can't be bounded by a
        trace_id range, so the backend streams back every span in the project.

        Rather than cache that whole-project span set — which would reintroduce
        the unbounded memory peak this chunked export exists to prevent — each
        chunk runs its own scan and keeps only its own traces' spans.  Peak
        memory therefore stays bounded to one chunk regardless of project size;
        the trade-off is one unfiltered scan per chunk on this rare fallback.
        """
        from opik.cli.exports.project import export_traces

        # Non-UUIDv7 ids ("bulk-N") force the unfiltered-scan fallback.
        page1 = _make_full_page(2, offset=0)
        page2 = _make_full_page(2, offset=2)
        page3 = _make_full_page(2, offset=4)
        mock_client = MagicMock()
        expected_ids = [f"bulk-{i}" for i in range(6)]

        # Each per-chunk scan pages GET /spans starting at page 1; a fresh page-1
        # request marks a new scan session.
        scan_sessions = []

        def span_fetch_side_effect(*args, **kwargs):
            page = kwargs.get("page")
            if page == 1:
                scan_sessions.append([])
            scan_sessions[-1].append(page)
            return _make_page([])

        mock_client.rest_client.traces.get_traces_by_project.side_effect = [
            page1,
            page2,
            page3,
            _make_page([]),
        ]
        mock_client.rest_client.spans.get_spans_by_project.side_effect = (
            span_fetch_side_effect
        )

        with tempfile.TemporaryDirectory() as tmp:
            project_dir = Path(tmp)
            with patch(f"{_MODULE}.time.sleep"):
                exported, skipped, had_errors = export_traces(
                    client=mock_client,
                    project_name="proj",
                    project_dir=project_dir,
                    max_results=None,
                    filter_string=None,
                    show_progress=False,
                    page_size=2,
                )

            assert (exported, skipped, had_errors) == (6, 0, False)
            written_ids = sorted(
                p.name[len("trace_") : -len(".json")]
                for p in project_dir.glob("trace_*.json")
            )
            assert written_ids == sorted(expected_ids)

        # One unfiltered scan per flushed chunk (3) — not a single cached
        # whole-project scan — which is what keeps peak memory bounded to a chunk.
        assert len(scan_sessions) == 3

    def test_export_traces__span_scan_error_isolated_to_its_chunk(self):
        """A transient span-scan failure is confined to the chunk that hit it.

        With per-chunk scanning there is no shared span cache to poison: the
        failed chunk is exported with partial spans and had_errors is set, while
        later chunks scan independently and export normally.  The failure is
        injected at the public REST boundary (``spans.get_spans_by_project``),
        per the SDK testing guidelines, not at a private transport helper.
        """
        from opik.cli.exports.project import export_traces

        # Non-UUIDv7 ids force the unfiltered per-chunk scan fallback.
        page1 = _make_full_page(2, offset=0)
        page2 = _make_full_page(2, offset=2)
        page3 = _make_full_page(2, offset=4)
        mock_client = MagicMock()
        expected_ids = [f"bulk-{i}" for i in range(6)]

        with tempfile.TemporaryDirectory() as tmp:
            project_dir = Path(tmp)

            def get_spans_side_effect(*args, **kwargs):
                # Fail every span page while the first chunk is being scanned
                # (nothing flushed yet); once earlier chunks have written their
                # files, succeed — proving the error didn't leak across chunks.
                if not any(project_dir.glob("trace_*.json")):
                    raise ApiError(status_code=503)
                return _make_page([])

            mock_client.rest_client.traces.get_traces_by_project.side_effect = [
                page1,
                page2,
                page3,
                _make_page([]),
            ]
            mock_client.rest_client.spans.get_spans_by_project.side_effect = (
                get_spans_side_effect
            )

            # Neutralise the retry decorator's sleep (public boundary triggers
            # the real 8-attempt retry) and the inter-page delay.
            with patch(f"{_MODULE}._fetch_spans_page.retry.sleep"):
                with patch(f"{_MODULE}.time.sleep"):
                    exported, skipped, had_errors = export_traces(
                        client=mock_client,
                        project_name="proj",
                        project_dir=project_dir,
                        max_results=None,
                        filter_string=None,
                        show_progress=False,
                        page_size=2,
                    )

            # The failed chunk still wrote its traces (with partial spans) and the
            # failure is flagged; later chunks were unaffected, so all 6 landed.
            assert (exported, skipped) == (6, 0)
            assert had_errors is True
            written_ids = sorted(
                p.name[len("trace_") : -len(".json")]
                for p in project_dir.glob("trace_*.json")
            )
            assert written_ids == sorted(expected_ids)


# ---------------------------------------------------------------------------
# export_traces — inter-page delay
# ---------------------------------------------------------------------------


class TestExportTracesInterPageDelay:
    def test_export_traces__multiple_full_pages__sleep_not_called_on_success(self):
        """sleep is NOT called between successful pages — the inter-page delay was
        removed because server-side 429s are already handled by the retry decorator."""
        from opik.cli.exports.project import export_traces, _PAGE_FETCH_DELAY_SECONDS

        mock_client = MagicMock()

        with tempfile.TemporaryDirectory() as tmp:
            with patch(f"{_MODULE}._fetch_traces_page") as mock_fetch:
                mock_fetch.side_effect = [
                    _make_full_page(2, offset=0),  # page 1: full, IDs 0–1
                    _make_full_page(2, offset=2),  # page 2: full, IDs 2–3
                    _make_page([]),  # page 3: empty — end
                ]
                with patch(f"{_MODULE}._fetch_spans_page", return_value=_make_page([])):
                    with patch(f"{_MODULE}.time.sleep") as mock_sleep:
                        export_traces(
                            client=mock_client,
                            project_name="proj",
                            project_dir=Path(tmp),
                            max_results=None,
                            filter_string=None,
                            show_progress=False,
                            page_size=2,
                        )

        from unittest.mock import call as mock_call

        delay_calls = mock_sleep.call_args_list.count(
            mock_call(_PAGE_FETCH_DELAY_SECONDS)
        )
        assert delay_calls == 0

    def test_export_traces__single_partial_page__sleep_not_called(self):
        """A partial (< 100 trace) page means we're at the end — no sleep needed."""
        from opik.cli.exports.project import export_traces, _PAGE_FETCH_DELAY_SECONDS

        mock_client = MagicMock()

        with tempfile.TemporaryDirectory() as tmp:
            with patch(f"{_MODULE}._fetch_traces_page") as mock_fetch:
                # Single partial page — loop breaks immediately on short-page check
                mock_fetch.side_effect = [
                    _make_page([_make_mock_trace("t1")]),
                ]
                with patch(f"{_MODULE}.time.sleep") as mock_sleep:
                    export_traces(
                        client=mock_client,
                        project_name="proj",
                        project_dir=Path(tmp),
                        max_results=None,
                        filter_string=None,
                        show_progress=False,
                    )

        from unittest.mock import call as mock_call

        delay_calls = mock_sleep.call_args_list.count(
            mock_call(_PAGE_FETCH_DELAY_SECONDS)
        )
        assert delay_calls == 0


# ---------------------------------------------------------------------------
# export_single_project — had_errors and project_exported propagation
# ---------------------------------------------------------------------------


class TestExportSingleProjectReturnValues:
    def _make_project(self, name="test-proj"):
        p = MagicMock()
        p.name = name
        p.id = "proj-id-1"
        return p

    def test_export_single_project__clean_run__had_errors_false(self):
        from opik.cli.exports.project import export_single_project

        mock_client = MagicMock()

        with tempfile.TemporaryDirectory() as tmp:
            projects_dir = Path(tmp) / "projects"
            projects_dir.mkdir()

            with (
                patch(f"{_MODULE}.export_traces") as mock_export,
                patch(f"{_MODULE}.time.sleep"),
            ):
                mock_export.return_value = (3, 0, False)
                result = export_single_project(
                    client=mock_client,
                    project_name="test-proj",
                    project_dir=projects_dir,
                    filter_string=None,
                    max_results=None,
                    force=False,
                    debug=False,
                    format="json",
                )

        assert len(result) == 4
        proj_count, _exported, _skipped, had_errors = result
        assert had_errors is False
        assert proj_count == 1  # traces were exported

    def test_export_single_project__run_with_errors__had_errors_true(self):
        from opik.cli.exports.project import export_single_project

        mock_client = MagicMock()

        with tempfile.TemporaryDirectory() as tmp:
            projects_dir = Path(tmp) / "projects"
            projects_dir.mkdir()

            with (
                patch(f"{_MODULE}.export_traces") as mock_export,
                patch(f"{_MODULE}.time.sleep"),
            ):
                mock_export.return_value = (2, 1, True)
                result = export_single_project(
                    client=mock_client,
                    project_name="test-proj",
                    project_dir=projects_dir,
                    filter_string=None,
                    max_results=None,
                    force=False,
                    debug=False,
                    format="json",
                )

        assert len(result) == 4
        _proj_count, _exported, _skipped, had_errors = result
        assert had_errors is True

    def test_export_single_project__no_traces_found__project_count_is_zero(self):
        """When there are no traces at all, the project-exported flag must be 0."""
        from opik.cli.exports.project import export_single_project

        mock_client = MagicMock()

        with tempfile.TemporaryDirectory() as tmp:
            projects_dir = Path(tmp) / "projects"
            projects_dir.mkdir()

            with (
                patch(f"{_MODULE}.export_traces") as mock_export,
                patch(f"{_MODULE}.time.sleep"),
            ):
                mock_export.return_value = (0, 0, False)  # nothing exported or skipped
                result = export_single_project(
                    client=mock_client,
                    project_name="test-proj",
                    project_dir=projects_dir,
                    filter_string=None,
                    max_results=None,
                    force=False,
                    debug=False,
                    format="json",
                )

        proj_count, _exported, _skipped, _had_errors = result
        assert proj_count == 0

    def test_export_single_project__exception_during_export__returns_had_errors_true(
        self,
    ):
        from opik.cli.exports.project import export_single_project

        mock_client = MagicMock()

        with tempfile.TemporaryDirectory() as tmp:
            projects_dir = Path(tmp) / "projects"
            projects_dir.mkdir()

            with patch(f"{_MODULE}.export_traces") as mock_export:
                mock_export.side_effect = RuntimeError("unexpected failure")
                result = export_single_project(
                    client=mock_client,
                    project_name="test-proj",
                    project_dir=projects_dir,
                    filter_string=None,
                    max_results=None,
                    force=False,
                    debug=False,
                    format="json",
                )

        assert result == (0, 0, 0, True)


class TestExportSingleProjectClosesManifest:
    """export_single_project must close its ExportManifest before returning.

    A sqlite3 connection is freed only by the cyclic garbage collector, so an
    unclosed manifest keeps export_manifest.db (and its -wal/-shm files) open
    after the export finishes. On Windows that also locks the project directory.
    """

    @pytest.mark.parametrize(
        "export_outcome",
        [(3, 0, False), (2, 1, True), RuntimeError("unexpected failure")],
        ids=["clean_run", "run_with_errors", "exception_during_export"],
    )
    def test_export_single_project__any_outcome__manifest_closed(
        self, tmp_path, export_outcome
    ):
        from opik.cli.exports.project import export_single_project

        with patch(f"{_MODULE}.export_traces") as mock_export:
            if isinstance(export_outcome, Exception):
                mock_export.side_effect = export_outcome
            else:
                mock_export.return_value = export_outcome
            export_single_project(
                client=MagicMock(),
                project_name="test-proj",
                project_dir=tmp_path / "projects",
                filter_string=None,
                max_results=None,
                force=False,
                debug=False,
                format="json",
            )

        manifest = mock_export.call_args.kwargs["manifest"]
        with pytest.raises(sqlite3.ProgrammingError):
            manifest.get_format()

    def test_export_single_project__export_ends__no_wal_or_shm_left(self, tmp_path):
        from opik.cli.exports.project import export_single_project

        manifest_files = []
        side_files_during_export = []

        def fake_export_traces(*args, **kwargs):
            manifest_file = kwargs["manifest"].manifest_file
            manifest_files.append(manifest_file)
            side_files_during_export.extend(
                p.name for p in manifest_file.parent.glob(manifest_file.name + "-*")
            )
            return (3, 0, False)

        with patch(f"{_MODULE}.export_traces", side_effect=fake_export_traces):
            export_single_project(
                client=MagicMock(),
                project_name="test-proj",
                project_dir=tmp_path / "projects",
                filter_string=None,
                max_results=None,
                force=False,
                debug=False,
                format="json",
            )

        (manifest_file,) = manifest_files
        # The manifest runs in WAL mode, so both side files exist while it is open;
        # closing the last connection checkpoints the WAL and deletes them.
        assert sorted(side_files_during_export) == [
            manifest_file.name + "-shm",
            manifest_file.name + "-wal",
        ]
        assert list(manifest_file.parent.glob(manifest_file.name + "-*")) == []
        assert manifest_file.exists()

    def test_export_single_project__close_fails__still_returns_result(self, tmp_path):
        from opik.cli.export_manifest import ExportManifest
        from opik.cli.exports.project import export_single_project

        real_close = ExportManifest.close

        def close_then_fail(manifest):
            # Release the connection so it does not leak past the test, then fail.
            real_close(manifest)
            raise sqlite3.OperationalError("disk I/O error")

        with (
            patch(f"{_MODULE}.export_traces") as mock_export,
            patch(
                f"{_MODULE}.ExportManifest.close",
                autospec=True,
                side_effect=close_then_fail,
            ) as mock_close,
            patch(f"{_MODULE}.LOGGER.warning") as mock_warning,
        ):
            mock_export.return_value = (3, 0, False)
            result = export_single_project(
                client=MagicMock(),
                project_name="test-proj",
                project_dir=tmp_path / "projects",
                filter_string=None,
                max_results=None,
                force=False,
                debug=False,
                format="json",
            )

        assert result == (1, 3, 0, False)
        mock_close.assert_called_once()
        mock_warning.assert_called_once()
        assert mock_warning.call_args.args[0].startswith(
            "Failed to close the export manifest"
        )


@pytest.fixture
def project_export(tmp_path):
    from opik.cli.exports import project

    client = MagicMock()
    client.rest_client.spans.get_spans_by_project.return_value = _make_page([])
    fetch = client.rest_client.traces.get_traces_by_project

    def export(*ids, filter_string=None, max_results=None):
        fetch.return_value = _make_page([_make_mock_trace(tid) for tid in ids])
        return project.export_single_project(
            client,
            "B",
            tmp_path,
            filter_string,
            max_results,
            force=False,
            debug=False,
            format="json",
            show_progress=False,
            include_attachments=False,
            page_size=10,
        )

    return export, fetch


@pytest.mark.parametrize(
    "partial", [{"max_results": 1}, {"filter_string": 'name = "one"'}]
)
def test_export_single_project__partial_then_full__only_full_enables_incremental(
    tmp_path, partial, project_export
):
    export, fetch = project_export
    assert export("one", **partial) == (1, 1, 0, False)
    assert export("one", "two", "three") == (1, 2, 1, False)
    assert fetch.call_args.kwargs["filters"] is None

    assert export("four") == (1, 1, 0, False)
    assert "created_at" in fetch.call_args.kwargs["filters"]
    assert {p.stem for p in tmp_path.glob("trace_*.json")} == {
        "trace_one",
        "trace_two",
        "trace_three",
        "trace_four",
    }


@pytest.mark.parametrize("legacy_manifest", [False, True])
def test_export_single_project__unknown_coverage__checks_ids_even_when_counts_match(
    tmp_path, legacy_manifest, project_export
):
    from opik.cli import export_manifest

    (tmp_path / "trace_old.json").write_text("{}")
    if legacy_manifest:
        manifest = export_manifest.ExportManifest(tmp_path)
        try:
            manifest.start("json")
            manifest.mark_trace_downloaded("old")
            manifest.complete("2025-01-01T00:00:00+00:00")
        finally:
            manifest.close()

    export, fetch = project_export
    export("new")
    assert fetch.call_args.kwargs["filters"] is None
    assert (tmp_path / "trace_new.json").exists()


def test_export_single_project__partial_after_full__preserves_cutoff(project_export):
    export, fetch = project_export
    with patch(f"{_MODULE}.datetime") as clock:
        clock.now.return_value.isoformat.return_value = "2025-01-01T12:00:00+00:00"
        assert export("one") == (1, 1, 0, False)

    assert export("two", max_results=1) == (1, 1, 0, False)
    export("three")
    assert "2025-01-01T11:55:00Z" in fetch.call_args.kwargs["filters"]
