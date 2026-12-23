"""Tests for ``Experiment.batch_upload_items`` — validation, batching and retry."""

import datetime
import gzip
import json
import threading
import time
from typing import Any, List, Optional, Tuple
from unittest.mock import ANY, Mock, patch

import httpx
import pytest

import opik
from opik import exceptions
from opik.anonymizer import anonymizer
from opik.anonymizer import factory as anonymizer_factory
from opik.api_objects import constants
from opik.api_objects.experiment import (
    bulk_converters,
    bulk_item,
    experiment as experiment_module,
)
from opik.rest_api import client as rest_api_client
from opik.rest_api.core.api_error import ApiError

# Captured before the autouse fixture below replaces it, so a test that wants the real
# retry can put it back.
_REAL_REST_RETRY = experiment_module.retry_decorator.opik_rest_retry

START_TIME = datetime.datetime(2026, 8, 4, 12, 0, 0)
_BASE_URL = "http://opik-bulk-upload-tests.local"
# The shape the backend's @MaxRequestSize constraint actually returns.
_TOO_LARGE_BODY = {
    "errors": ["The request body Request size exceeds the maximum allowed size of 4MB"]
}


def read_body(request: Any) -> Any:
    """The JSON a request carries, gunzipped when it is gzipped.

    The upload prepares and compresses its own bodies now, so every assertion about what
    was sent has to go through this rather than reading the content directly.
    """
    body = request.read()
    if body[:2] == b"\x1f\x8b":
        body = gzip.decompress(body)
    return json.loads(body)


class _WireItem(dict):
    """A decoded wire item that also answers attribute access.

    The upload used to hand the generated client typed records, and the assertions here
    were written against those. What goes out now is JSON, so this reads a decoded item
    either way -- ``item["trace"]["id"]`` or ``item.trace.id`` -- and keeps those
    assertions about the thing that is actually sent.
    """

    def __getattr__(self, name: str) -> Any:
        try:
            return _wire(self[name])
        except KeyError:
            raise AttributeError(name) from None


def _wire(value: Any) -> Any:
    if isinstance(value, dict):
        return _WireItem(value)
    if isinstance(value, list):
        return [_wire(member) for member in value]
    return value


class _RecordingTransport:
    """Records what the upload actually put on the wire.

    Installed as the handler of an ``httpx.MockTransport`` on the client the REST client
    is *constructed* with, so these tests exercise the same transport resolution
    production does instead of a client internal replaced after the fact.

    It decodes each body and calls the same mock the generated client used to be, with
    the arguments that client took, so a mock-based assertion still describes one
    request -- but now by way of the bytes that were really put on the wire. A test that
    injects a failure sets a ``side_effect`` on that mock; raising it from here is what
    the send sees.
    """

    def __init__(self, mock_rest_client: Mock) -> None:
        self._mock = mock_rest_client
        self.bodies: List[bytes] = []
        self.requests: List[httpx.Request] = []

    def handle(self, request: httpx.Request) -> httpx.Response:
        content = request.read()
        body = gzip.decompress(content) if content[:2] == b"\x1f\x8b" else content
        self.bodies.append(body)
        self.requests.append(request)
        envelope = json.loads(body)
        self._mock.experiments.experiment_items_bulk(
            experiment_id=envelope["experiment_id"],
            experiment_name=envelope["experiment_name"],
            dataset_name=envelope["dataset_name"],
            project_name=envelope["project_name"],
            items=[_WireItem(item) for item in envelope["items"]],
        )
        return httpx.Response(204)


@pytest.fixture(autouse=True)
def no_inner_retry(monkeypatch: Any) -> None:
    """Run the send without the tenacity retry wrapped around it.

    In production that retry has always been there -- ``rest_client_configurator``
    patches it onto every generated client method -- but a mocked
    ``experiment_items_bulk`` replaced the wrapped method, so these tests were written
    against the bare call. Preparing the body moved the retry into this module's own
    code, where a mock can no longer skip it, and a retryable error injected below would
    otherwise be retried with real backoff sleeps. The nesting itself is asserted
    directly in ``TestBulkUploadItemsRestRetry``.
    """
    monkeypatch.setattr(
        experiment_module.retry_decorator, "opik_rest_retry", lambda call: call
    )


def _create_experiment(
    project_name: Optional[str] = None,
) -> Tuple[experiment_module.Experiment, Mock]:
    """A real REST client whose transport is a recorder, plus the mock it replays onto.

    The REST client is the generated one, built around an ``httpx.Client`` carrying an
    ``httpx.MockTransport``, so the upload resolves its transport, base URL and headers
    exactly as it does in production -- a broken wiring fails here rather than passing
    against an injected stand-in. The returned ``Mock`` is only the assertion surface:
    every request the recorder sees is replayed onto it, and ``.transport`` exposes the
    raw bodies.
    """
    mock_rest_client = Mock()
    transport = _RecordingTransport(mock_rest_client)
    rest_client = rest_api_client.OpikApi(
        base_url=_BASE_URL,
        api_key="api-key",
        workspace_name="workspace",
        httpx_client=httpx.Client(transport=httpx.MockTransport(transport.handle)),
    )
    mock_rest_client.transport = transport
    experiment = experiment_module.Experiment(
        id="experiment-id",
        name="experiment-name",
        dataset_name="dataset-name",
        rest_client=rest_client,
        streamer=Mock(),
        experiments_client=Mock(),
        project_name=project_name,
    )
    return experiment, mock_rest_client


def _record(**kwargs: Any) -> bulk_item.ExperimentItemBulkRecord:
    kwargs.setdefault("dataset_item_id", "dataset-item-id")
    # Every record needs exactly one of evaluate_task_result/trace to pass
    # validation, so default the tests that do not care to the simpler one.
    if "evaluate_task_result" not in kwargs and "trace" not in kwargs:
        kwargs["evaluate_task_result"] = {"output": "output"}
    return bulk_item.ExperimentItemBulkRecord(**kwargs)


def _sent_batch_sizes(mock_rest_client: Mock) -> List[int]:
    return [
        len(call.kwargs["items"])
        for call in mock_rest_client.experiments.experiment_items_bulk.call_args_list
    ]


@pytest.fixture
def captured_worker_counts(monkeypatch: Any) -> List[int]:
    """The worker count each upload asks the shared send pool for.

    Observed at the pool rather than at ``ThreadPoolExecutor``, because a count of one
    starts no thread at all -- that body is compressed and sent inline -- so the executor
    says nothing about the cap in exactly the case where the cap collapses to one.
    """
    counts: List[int] = []
    original = experiment_module.streaming_upload.BoundedSendPool

    def spy(**kwargs: Any) -> Any:
        counts.append(kwargs["num_threads"])
        return original(**kwargs)

    monkeypatch.setattr(experiment_module.streaming_upload, "BoundedSendPool", spy)
    return counts


def _sent_dataset_item_ids(mock_rest_client: Mock) -> List[str]:
    """Every id actually submitted, so drops and duplicates both show up."""
    return [
        item.dataset_item_id
        for call in mock_rest_client.experiments.experiment_items_bulk.call_args_list
        for item in call.kwargs["items"]
    ]


class TestBulkUploadItemsRequest:
    def test_batch_upload_items__single_item__sends_one_request_with_experiment_identity(
        self,
    ) -> None:
        experiment, mock_rest_client = _create_experiment(project_name="my-project")

        experiment.batch_upload_items(
            [
                _record(
                    trace=bulk_item.ExperimentItemBulkTrace(
                        start_time=START_TIME,
                        input={"question": "q"},
                        output={"answer": "a"},
                    ),
                    feedback_scores=[{"name": "accuracy", "value": 1.0}],
                )
            ]
        )

        assert mock_rest_client.experiments.experiment_items_bulk.call_count == 1
        kwargs = mock_rest_client.experiments.experiment_items_bulk.call_args.kwargs
        assert kwargs["experiment_id"] == "experiment-id"
        assert kwargs["experiment_name"] == "experiment-name"
        assert kwargs["dataset_name"] == "dataset-name"
        assert kwargs["project_name"] == "my-project"

        sent_item = kwargs["items"][0]
        assert sent_item.dataset_item_id == "dataset-item-id"
        assert sent_item.trace.input == {"question": "q"}
        assert sent_item.trace.output == {"answer": "a"}
        assert (
            sent_item.feedback_scores[0].source == constants.FEEDBACK_SCORE_SOURCE_SDK
        )

    def test_batch_upload_items__empty_list__no_request_is_sent(self) -> None:
        experiment, mock_rest_client = _create_experiment()

        experiment.batch_upload_items([])

        assert mock_rest_client.experiments.experiment_items_bulk.call_count == 0

    def test_batch_upload_items__explicit_project_name__overrides_experiment_project(
        self,
    ) -> None:
        experiment, mock_rest_client = _create_experiment(project_name="experiment-one")

        experiment.batch_upload_items([_record()], project_name="explicit-one")

        kwargs = mock_rest_client.experiments.experiment_items_bulk.call_args.kwargs
        assert kwargs["project_name"] == "explicit-one"

    @pytest.mark.parametrize("blank_project_name", ["", "   "])
    def test_batch_upload_items__blank_project_name__is_sent_as_none(
        self, blank_project_name: str
    ) -> None:
        """The backend's @Pattern(NULL_OR_NOT_BLANK) rejects a blank string."""
        experiment, mock_rest_client = _create_experiment()

        experiment.batch_upload_items([_record()], project_name=blank_project_name)

        kwargs = mock_rest_client.experiments.experiment_items_bulk.call_args.kwargs
        assert kwargs["project_name"] is None


class TestBulkUploadItemsBatching:
    def test_batch_upload_items__more_items_than_max_batch_size__splits_by_count(
        self,
    ) -> None:
        experiment, mock_rest_client = _create_experiment()
        items_count = constants.EXPERIMENT_ITEMS_BULK_MAX_BATCH_SIZE * 2 + 500

        # Sequential: this asserts the batch list in order, which only the
        # single-threaded path guarantees. Concurrency is covered separately.
        experiment.batch_upload_items(
            [_record(dataset_item_id=f"item-{i}") for i in range(items_count)],
            num_threads=1,
        )

        batch_sizes = _sent_batch_sizes(mock_rest_client)
        assert batch_sizes == [
            constants.EXPERIMENT_ITEMS_BULK_MAX_BATCH_SIZE,
            constants.EXPERIMENT_ITEMS_BULK_MAX_BATCH_SIZE,
            500,
        ]
        # Sizes alone would still pass if one item were dropped and another
        # duplicated, so compare the submitted ids against the input set.
        assert _sent_dataset_item_ids(mock_rest_client) == [
            f"item-{i}" for i in range(items_count)
        ]

    def test_batch_upload_items__items_exceeding_payload_limit__splits_by_size(
        self,
    ) -> None:
        experiment, mock_rest_client = _create_experiment()
        one_megabyte_payload = {"padding": "x" * 1_000_000}

        experiment.batch_upload_items(
            [
                _record(
                    dataset_item_id=f"item-{i}",
                    trace=bulk_item.ExperimentItemBulkTrace(
                        start_time=START_TIME, output=one_megabyte_payload
                    ),
                )
                for i in range(10)
            ],
            num_threads=1,
        )

        batch_sizes = _sent_batch_sizes(mock_rest_client)
        assert len(batch_sizes) > 1
        assert _sent_dataset_item_ids(mock_rest_client) == [
            f"item-{i}" for i in range(10)
        ]
        # Assert the actual ceiling rather than a hand-computed batch size, and assert it
        # on the body that was sent: the cap bounds the records in a batch, so the small
        # fixed envelope around them is allowed on top of it.
        envelope_bytes = 512
        for body in mock_rest_client.transport.bodies:
            assert (
                len(body)
                <= constants.EXPERIMENT_ITEMS_BULK_MAX_BATCH_SIZE_MB * 1024 * 1024
                + envelope_bytes
            )


class TestBulkUploadItemsSerialization:
    """Assert on the serialized request body rather than the mocked call.

    The backend maps ``evaluate_task_result`` to a Jackson ``JsonNode``, so an
    explicit JSON null deserializes to ``NullNode`` instead of Java ``null``.
    Sending ``"evaluate_task_result": null`` next to a trace therefore trips the
    "cannot provide both" validator with a 422. A mock-based test cannot see
    this — only the encoded body can.
    """

    @staticmethod
    def _sent_items(
        respx_mock: Any, records: List[bulk_item.ExperimentItemBulkRecord]
    ) -> Any:
        route = respx_mock.put(url__regex=r".*/experiments/items/bulk").respond(204)

        rest_client = rest_api_client.OpikApi(
            base_url=_BASE_URL, api_key="api-key", workspace_name="workspace"
        )
        experiment = experiment_module.Experiment(
            id="experiment-id",
            name="experiment-name",
            dataset_name="dataset-name",
            rest_client=rest_client,
            streamer=Mock(),
            experiments_client=Mock(),
        )

        experiment.batch_upload_items(records)

        assert len(route.calls) == 1
        return read_body(route.calls[0].request)["items"]

    def test_batch_upload_items__trace_only__evaluate_task_result_is_omitted(
        self, respx_mock: Any
    ) -> None:
        sent_item = self._sent_items(
            respx_mock,
            [
                _record(
                    trace=bulk_item.ExperimentItemBulkTrace(
                        start_time=START_TIME, output={"answer": "a"}
                    )
                )
            ],
        )[0]

        assert "evaluate_task_result" not in sent_item
        assert "trace" in sent_item

    def test_batch_upload_items__evaluate_task_result_only__trace_is_omitted(
        self, respx_mock: Any
    ) -> None:
        sent_item = self._sent_items(
            respx_mock, [_record(evaluate_task_result={"answer": "a"})]
        )[0]

        assert "trace" not in sent_item
        assert sent_item["evaluate_task_result"] == {"answer": "a"}

    def test_batch_upload_items__tuple_key_in_output__is_stringified_not_rejected(
        self, respx_mock: Any
    ) -> None:
        sent_item = self._sent_items(
            respx_mock,
            [
                _record(
                    trace=bulk_item.ExperimentItemBulkTrace(
                        start_time=START_TIME,
                        output={"docs": {("doc", 1): "v"}},
                    )
                )
            ],
        )[0]

        assert sent_item["trace"]["output"] == {"docs": {"('doc', 1)": "v"}}

    def test_batch_upload_items__no_spans_or_scores__keys_are_omitted(
        self, respx_mock: Any
    ) -> None:
        sent_item = self._sent_items(
            respx_mock, [_record(evaluate_task_result={"answer": "a"})]
        )[0]

        assert "spans" not in sent_item
        assert "feedback_scores" not in sent_item

    def test_batch_upload_items__trace_and_span_without_ids__ids_are_generated(
        self, respx_mock: Any
    ) -> None:
        """Ids must be set client-side so a retry re-sends the same ones.

        The backend only preserves ids the client supplies -- see
        ``ExperimentItemBulkMapper.addIdsIfRequired``, which mints a fresh id
        whenever one is absent. Letting it do so would make every retry create
        duplicate traces and spans.
        """
        sent_item = self._sent_items(
            respx_mock,
            [
                _record(
                    trace=bulk_item.ExperimentItemBulkTrace(start_time=START_TIME),
                    spans=[
                        bulk_item.ExperimentItemBulkSpan(start_time=START_TIME),
                    ],
                )
            ],
        )[0]

        assert sent_item["trace"]["id"] is not None
        assert sent_item["spans"][0]["id"] is not None

    def test_batch_upload_items__same_records_uploaded_twice__ids_differ(
        self, respx_mock: Any
    ) -> None:
        """Pins the documented limitation: a second call re-mints ids.

        Ids are generated during conversion, which happens once per call, so a
        rate-limit retry re-sends identical ids but an explicit second call does
        not. Callers who need to retry must set ``id`` themselves — asserting the
        difference here keeps the docstring honest if that ever changes silently.
        """
        records = [
            _record(
                trace=bulk_item.ExperimentItemBulkTrace(start_time=START_TIME),
                spans=[bulk_item.ExperimentItemBulkSpan(start_time=START_TIME)],
            )
        ]

        first = self._sent_items(respx_mock, records)[0]
        respx_mock.reset()
        second = self._sent_items(respx_mock, records)[0]

        assert first["trace"]["id"] != second["trace"]["id"]
        assert first["spans"][0]["id"] != second["spans"][0]["id"]

    def test_batch_upload_items__retry_after_rate_limit__resends_identical_ids(
        self, respx_mock: Any
    ) -> None:
        """A 429 retry must not duplicate data.

        Conversion runs once, before the batching loop, so the retried request
        has to carry byte-identical ids. This is the guarantee the docstring
        makes, and the one that actually protects users from duplicates.
        """
        route = respx_mock.put(url__regex=r".*/experiments/items/bulk").mock(
            side_effect=[
                httpx.Response(429, headers={"RateLimit-Reset": "0"}),
                httpx.Response(204),
            ]
        )

        rest_client = rest_api_client.OpikApi(
            base_url=_BASE_URL, api_key="api-key", workspace_name="workspace"
        )
        experiment = experiment_module.Experiment(
            id="experiment-id",
            name="experiment-name",
            dataset_name="dataset-name",
            rest_client=rest_client,
            streamer=Mock(),
            experiments_client=Mock(),
        )

        with patch("opik.api_objects.rest_helpers._wait"):
            experiment.batch_upload_items(
                [
                    _record(
                        trace=bulk_item.ExperimentItemBulkTrace(start_time=START_TIME),
                        spans=[bulk_item.ExperimentItemBulkSpan(start_time=START_TIME)],
                    )
                ]
            )

        assert len(route.calls) == 2
        first, second = (read_body(call.request)["items"][0] for call in route.calls)
        assert first["trace"]["id"] == second["trace"]["id"]
        assert first["spans"][0]["id"] == second["spans"][0]["id"]

    def test_batch_upload_items__caller_supplied_ids__are_preserved(
        self, respx_mock: Any
    ) -> None:
        sent_item = self._sent_items(
            respx_mock,
            [
                _record(
                    trace=bulk_item.ExperimentItemBulkTrace(
                        id="trace-id", start_time=START_TIME
                    ),
                    spans=[
                        bulk_item.ExperimentItemBulkSpan(
                            id="span-id", start_time=START_TIME
                        )
                    ],
                )
            ],
        )[0]

        assert sent_item["trace"]["id"] == "trace-id"
        assert sent_item["spans"][0]["id"] == "span-id"


class TestBulkUploadItemsConcurrency:
    @pytest.mark.parametrize("num_threads", [1, 2, 4, 8, 16])
    def test_batch_upload_items__any_thread_count__every_batch_is_sent_exactly_once(
        self, num_threads: int
    ) -> None:
        experiment, mock_rest_client = _create_experiment()
        items_count = constants.EXPERIMENT_ITEMS_BULK_MAX_BATCH_SIZE * 4 + 7

        experiment.batch_upload_items(
            [_record(dataset_item_id=f"item-{i}") for i in range(items_count)],
            num_threads=num_threads,
        )

        sent_dataset_item_ids = [
            item.dataset_item_id
            for call in mock_rest_client.experiments.experiment_items_bulk.call_args_list
            for item in call.kwargs["items"]
        ]
        assert sorted(sent_dataset_item_ids) == sorted(
            f"item-{i}" for i in range(items_count)
        )

    def test_batch_upload_items__num_threads_far_exceeds_batches__worker_count_is_capped(
        self, captured_worker_counts: List[int]
    ) -> None:
        """An unbounded caller value would otherwise spawn a thread per batch."""
        experiment, mock_rest_client = _create_experiment()

        records = [_record(dataset_item_id=f"item-{i}") for i in range(3)]

        experiment.batch_upload_items(records, num_threads=5000)

        # 3 records fit in a single batch, so one worker is enough.
        assert captured_worker_counts == [1]
        assert mock_rest_client.experiments.experiment_items_bulk.call_count == 1

    def test_batch_upload_items__num_threads_not_given__fans_out_to_the_default(
        self, captured_worker_counts: List[int]
    ) -> None:
        """The default is the tuned worker count, not a sequential upload."""
        experiment, mock_rest_client = _create_experiment()

        # More batches than workers, so the cap under test is the default
        # rather than the batch count.
        items_count = constants.EXPERIMENT_ITEMS_BULK_MAX_BATCH_SIZE * (
            constants.EXPERIMENT_ITEMS_BULK_NUM_THREADS + 2
        )
        records = [_record(dataset_item_id=f"item-{i}") for i in range(items_count)]

        experiment.batch_upload_items(records)

        assert captured_worker_counts == [constants.EXPERIMENT_ITEMS_BULK_NUM_THREADS]

    def test_batch_upload_items__num_threads_below_one__raises_validation_error(
        self,
    ) -> None:
        experiment, mock_rest_client = _create_experiment()

        with pytest.raises(exceptions.ValidationError) as exc_info:
            experiment.batch_upload_items([_record()], num_threads=0)

        assert "num_threads must be at least 1" in str(exc_info.value)
        assert mock_rest_client.experiments.experiment_items_bulk.call_count == 0

    @pytest.mark.parametrize(
        "flag", [pytest.param("false", id="str"), pytest.param(1, id="int")]
    )
    def test_batch_upload_items__non_bool_validate_before_upload__raises_validation_error(
        self, flag: Any
    ) -> None:
        """A truthy non-bool would pick a mode rather than be rejected.

        ``"false"`` is the case that costs something: it reads as a request to skip the
        up-front pass and silently asks for it instead.
        """
        experiment, mock_rest_client = _create_experiment()

        with pytest.raises(exceptions.ValidationError) as exc_info:
            experiment.batch_upload_items([_record()], validate_before_upload=flag)

        assert "validate_before_upload must be a bool" in str(exc_info.value)
        assert mock_rest_client.experiments.experiment_items_bulk.call_count == 0

    def test_batch_upload_items__batch_stuck_when_another_fails__returns_without_waiting(
        self, monkeypatch: Any
    ) -> None:
        """The failure path must not join batches that are still running.

        An earlier fix used ``shutdown(wait=False, cancel_futures=True)`` inside
        a ``with`` block, but ``ThreadPoolExecutor.__exit__`` calls
        ``shutdown(wait=True)`` regardless, so the caller was still parked behind
        a batch stuck in the unbounded rate-limit retry loop.
        """
        experiment, mock_rest_client = _create_experiment()
        release_stuck_batch = threading.Event()
        stuck_batch_entered = threading.Event()

        def upload(**kwargs: Any) -> None:
            # Keyed off the batch contents, not arrival order, so thread
            # scheduling cannot change which batch stalls.
            batch_ids = {item.dataset_item_id for item in kwargs["items"]}
            if "item-0" in batch_ids:
                stuck_batch_entered.set()
                # Stands in for a batch parked on repeated 429s.
                release_stuck_batch.wait(timeout=30)
                return None
            # Every other batch fails, so the test does not depend on which
            # one the pool happens to run first.
            stuck_batch_entered.wait(timeout=10)
            raise ApiError(status_code=400, headers={}, body="bad request")

        mock_rest_client.experiments.experiment_items_bulk.side_effect = upload
        # The stub ignores the stop signal, so abort's bounded wait is what ends the call.
        monkeypatch.setattr(
            experiment_module.streaming_upload, "ABORT_WAIT_SECONDS", 0.2
        )

        records = [
            _record(dataset_item_id=f"item-{i}")
            for i in range(constants.EXPERIMENT_ITEMS_BULK_MAX_BATCH_SIZE * 3)
        ]

        try:
            started_at = time.monotonic()
            with pytest.raises(ApiError):
                experiment.batch_upload_items(records, num_threads=3)
            elapsed = time.monotonic() - started_at

            assert stuck_batch_entered.is_set()
            # Generous bound: the point is that it returns rather than joining
            # the 30s wait above.
            assert elapsed < 10
        finally:
            release_stuck_batch.set()

    def test_batch_upload_items__batch_parked_on_rate_limit_when_another_fails__stops_it(
        self,
    ) -> None:
        """Abort ends a rate-limit wait instead of leaving it to retry after the call."""
        experiment, mock_rest_client = _create_experiment()
        parked_attempts: List[int] = []
        parked = threading.Event()

        def upload(**kwargs: Any) -> None:
            batch_ids = {item.dataset_item_id for item in kwargs["items"]}
            if "item-0" in batch_ids:
                parked_attempts.append(1)
                parked.set()
                raise ApiError(
                    status_code=429, headers={"RateLimit-Reset": "60"}, body="limited"
                )
            # Fail only once the other batch is parked, so the abort has something to stop.
            assert parked.wait(10)
            raise ApiError(status_code=400, headers={}, body="bad request")

        mock_rest_client.experiments.experiment_items_bulk.side_effect = upload

        records = [
            _record(dataset_item_id=f"item-{i}")
            for i in range(constants.EXPERIMENT_ITEMS_BULK_MAX_BATCH_SIZE * 3)
        ]

        started_at = time.monotonic()
        with pytest.raises(ApiError) as exc_info:
            experiment.batch_upload_items(records, num_threads=3)
        elapsed = time.monotonic() - started_at

        assert exc_info.value.status_code == 400
        # Under the abort timeout: the parked worker stopped, it was not abandoned.
        assert elapsed < experiment_module.streaming_upload.ABORT_WAIT_SECONDS
        assert parked_attempts == [1]

    def test_batch_upload_items__multiple_threads__batch_failure_propagates(
        self,
    ) -> None:
        experiment, mock_rest_client = _create_experiment()
        mock_rest_client.experiments.experiment_items_bulk.side_effect = ApiError(
            status_code=400, headers={}, body="bad request"
        )

        with pytest.raises(ApiError):
            experiment.batch_upload_items(
                [
                    _record(dataset_item_id=f"item-{i}")
                    for i in range(constants.EXPERIMENT_ITEMS_BULK_MAX_BATCH_SIZE * 3)
                ],
                num_threads=4,
            )


class TestBulkUploadItemsValidation:
    @pytest.mark.parametrize("field_name", ["input", "output", "metadata"])
    def test_batch_upload_items__trace_json_field_is_a_string__raises_validation_error(
        self, field_name: str
    ) -> None:
        experiment, mock_rest_client = _create_experiment()
        trace = bulk_item.ExperimentItemBulkTrace(
            start_time=START_TIME, **{field_name: json.dumps({"a": 1})}
        )

        with pytest.raises(exceptions.ValidationError) as exc_info:
            experiment.batch_upload_items([_record(trace=trace)])

        assert f"items[0].trace.{field_name} must be a dict" in str(exc_info.value)
        assert mock_rest_client.experiments.experiment_items_bulk.call_count == 0

    def test_batch_upload_items__span_output_is_a_string__raises_validation_error(
        self,
    ) -> None:
        experiment, _ = _create_experiment()
        span = bulk_item.ExperimentItemBulkSpan(start_time=START_TIME, output="plain")

        with pytest.raises(exceptions.ValidationError) as exc_info:
            experiment.batch_upload_items([_record(spans=[span])])

        assert "items[0].spans[0].output must be a dict" in str(exc_info.value)

    def test_batch_upload_items__both_trace_and_evaluate_task_result__raises_validation_error(
        self,
    ) -> None:
        experiment, _ = _create_experiment()

        with pytest.raises(exceptions.ValidationError) as exc_info:
            experiment.batch_upload_items(
                [
                    _record(
                        evaluate_task_result={"answer": "a"},
                        trace=bulk_item.ExperimentItemBulkTrace(start_time=START_TIME),
                    )
                ]
            )

        assert "but not both" in str(exc_info.value)

    def test_batch_upload_items__neither_trace_nor_evaluate_task_result__raises_validation_error(
        self,
    ) -> None:
        """Without either field the backend stores a hidden trace with null output."""
        experiment, mock_rest_client = _create_experiment()

        with pytest.raises(exceptions.ValidationError) as exc_info:
            experiment.batch_upload_items(
                [bulk_item.ExperimentItemBulkRecord(dataset_item_id="dataset-item-id")]
            )

        assert "items[0] must provide either evaluate_task_result or trace" in str(
            exc_info.value
        )
        assert mock_rest_client.experiments.experiment_items_bulk.call_count == 0

    def test_batch_upload_items__evaluate_task_result_is_a_string__raises_validation_error(
        self,
    ) -> None:
        experiment, _ = _create_experiment()

        with pytest.raises(exceptions.ValidationError) as exc_info:
            experiment.batch_upload_items([_record(evaluate_task_result="plain")])

        assert "items[0].evaluate_task_result must be a dict" in str(exc_info.value)

    def test_batch_upload_items__trace_project_name_differs_from_upload__raises_validation_error(
        self,
    ) -> None:
        experiment, _ = _create_experiment()
        trace = bulk_item.ExperimentItemBulkTrace(
            start_time=START_TIME, project_name="other-project"
        )

        with pytest.raises(exceptions.ValidationError) as exc_info:
            experiment.batch_upload_items(
                [_record(trace=trace)], project_name="upload-project"
            )

        assert "does not match the upload project_name" in str(exc_info.value)

    def test_batch_upload_items__trace_project_name_differs_only_by_case__is_accepted(
        self,
    ) -> None:
        """The backend compares project names case-insensitively, so we must too."""
        experiment, mock_rest_client = _create_experiment()
        trace = bulk_item.ExperimentItemBulkTrace(
            start_time=START_TIME, project_name="My-Project"
        )

        experiment.batch_upload_items([_record(trace=trace)], project_name="my-project")

        assert mock_rest_client.experiments.experiment_items_bulk.call_count == 1

    @pytest.mark.parametrize(
        "score,expected",
        [
            ({"value": 1.0}, "feedback_scores[0].name is required"),
            ({"name": "acc"}, "feedback_scores[0].value is required"),
            (
                {"name": "acc", "value": "high"},
                "feedback_scores[0].value is required and must be a number",
            ),
        ],
    )
    def test_batch_upload_items__malformed_feedback_score__raises_validation_error(
        self, score: Any, expected: str
    ) -> None:
        """Previously surfaced as a raw KeyError from the conversion step."""
        experiment, mock_rest_client = _create_experiment()

        with pytest.raises(exceptions.ValidationError) as exc_info:
            experiment.batch_upload_items([_record(feedback_scores=[score])])

        assert expected in str(exc_info.value)
        assert mock_rest_client.experiments.experiment_items_bulk.call_count == 0

    def test_batch_upload_items__malformed_error_info__raises_validation_error(
        self,
    ) -> None:
        """Previously surfaced as a raw pydantic ValidationError."""
        experiment, mock_rest_client = _create_experiment()
        trace = bulk_item.ExperimentItemBulkTrace(
            start_time=START_TIME,
            error_info={"message": "boom"},
        )

        with pytest.raises(exceptions.ValidationError) as exc_info:
            experiment.batch_upload_items([_record(trace=trace)])

        message = str(exc_info.value)
        assert "trace.error_info.exception_type is required" in message
        assert "trace.error_info.traceback is required" in message
        assert mock_rest_client.experiments.experiment_items_bulk.call_count == 0

    def test_batch_upload_items__all_failures_reported_together(self) -> None:
        experiment, _ = _create_experiment()

        with pytest.raises(exceptions.ValidationError) as exc_info:
            experiment.batch_upload_items(
                [
                    _record(evaluate_task_result="plain"),
                    _record(dataset_item_id=""),
                ]
            )

        message = str(exc_info.value)
        assert "items[0].evaluate_task_result must be a dict" in message
        assert "items[1].dataset_item_id must be a non-empty string" in message

    def test_batch_upload_items__streaming_a_payload_bound_upload__stays_concurrent(
        self, captured_worker_counts: List[int]
    ) -> None:
        """A bound on the batch count has to over-estimate, never under-estimate.

        Without pre-validation the batch count is unknown while streaming. Deriving it
        from the 1000-item limit gives 1 for an upload whose payload sizes actually
        produce many batches, which would silently run the whole thing on one worker.
        """
        experiment, mock_rest_client = _create_experiment()

        # Under the 1000-item limit, but each item is a large fraction of the size cap,
        # so the payload closes every batch and there are far more than one.
        padding = "x" * 1_000_000
        records = [
            _record(
                dataset_item_id=f"item-{i}",
                trace=bulk_item.ExperimentItemBulkTrace(
                    start_time=START_TIME, output={"padding": padding}
                ),
            )
            for i in range(12)
        ]

        experiment.batch_upload_items(
            records, num_threads=4, validate_before_upload=False
        )

        # Concurrency is the subject, but a test that only counts batches would also
        # pass if items were dropped or duplicated, so check delivery too. Batches are
        # sent from several workers, so the ids are compared as a set with a count
        # rather than as a sequence -- arrival order is not defined here.
        sent = [
            item.dataset_item_id
            for call in mock_rest_client.experiments.experiment_items_bulk.call_args_list
            for item in call.kwargs["items"]
        ]
        assert len(sent) == 12
        assert set(sent) == {f"item-{i}" for i in range(12)}
        assert len(_sent_batch_sizes(mock_rest_client)) > 1
        assert (
            max(_sent_batch_sizes(mock_rest_client))
            <= constants.EXPERIMENT_ITEMS_BULK_MAX_BATCH_SIZE
        )
        assert captured_worker_counts == [4]

    def test_batch_upload_items__streaming_validation__sends_until_the_bad_item(
        self,
    ) -> None:
        """validate_before_upload=False trades the pre-check for a single pass.

        The whole point of the parameter: the bad item is still reported, but only when
        it is reached, and what came before it has already been sent.
        """
        experiment, mock_rest_client = _create_experiment()
        records = [_record(dataset_item_id=f"item-{i}") for i in range(1500)]
        records.append(_record(evaluate_task_result="not-a-dict"))

        with pytest.raises(exceptions.ValidationError) as exc_info:
            experiment.batch_upload_items(
                records, num_threads=1, validate_before_upload=False
            )

        assert "items[1500].evaluate_task_result must be a dict" in str(exc_info.value)
        # The first 1000 filled a batch and went out before the bad item was reached.
        assert _sent_batch_sizes(mock_rest_client) == [1000]

    def test_batch_upload_items__validate_before_upload__sends_nothing_on_a_bad_item(
        self,
    ) -> None:
        """The default keeps the pre-check, which is the only reason to pay for it."""
        experiment, mock_rest_client = _create_experiment()
        records = [_record(dataset_item_id=f"item-{i}") for i in range(1500)]
        records.append(_record(evaluate_task_result="not-a-dict"))

        with pytest.raises(exceptions.ValidationError):
            experiment.batch_upload_items(records, num_threads=1)

        assert mock_rest_client.experiments.experiment_items_bulk.call_count == 0

    @pytest.mark.parametrize("validate_before_upload", [True, False])
    def test_batch_upload_items__batches_are_identical_either_way(
        self, validate_before_upload: bool
    ) -> None:
        """Both modes batch by the same rule, so the wire form cannot depend on it."""
        experiment, mock_rest_client = _create_experiment()
        records = [_record(dataset_item_id=f"item-{i}") for i in range(2500)]

        experiment.batch_upload_items(
            records,
            num_threads=1,
            validate_before_upload=validate_before_upload,
        )

        assert _sent_batch_sizes(mock_rest_client) == [1000, 1000, 500]

    def test_batch_upload_items__streaming_validation__rejects_an_oversized_item(
        self,
    ) -> None:
        """The size check moves with the validation, rather than being skipped."""
        experiment, mock_rest_client = _create_experiment()
        oversized_trace = bulk_item.ExperimentItemBulkTrace(
            start_time=START_TIME, output={"padding": "x" * 5_000_000}
        )

        with pytest.raises(exceptions.ValidationError) as exc_info:
            experiment.batch_upload_items(
                [_record(trace=oversized_trace)], validate_before_upload=False
            )

        assert "at or above the" in str(exc_info.value)
        assert mock_rest_client.experiments.experiment_items_bulk.call_count == 0

    def test_batch_upload_items__single_item_larger_than_request_limit__raises_validation_error(
        self,
    ) -> None:
        """An oversized item would otherwise be sent alone and rejected with a 422."""
        experiment, mock_rest_client = _create_experiment()
        oversized_trace = bulk_item.ExperimentItemBulkTrace(
            start_time=START_TIME, output={"padding": "x" * 5_000_000}
        )

        with pytest.raises(exceptions.ValidationError) as exc_info:
            experiment.batch_upload_items([_record(trace=oversized_trace)])

        assert "at or above the" in str(exc_info.value)
        assert mock_rest_client.experiments.experiment_items_bulk.call_count == 0

    def test_batch_upload_items__item_exactly_at_the_limit__is_rejected(self) -> None:
        """The bound is inclusive, matching ``split_into_batches``.

        An item measuring exactly the limit already fills a batch on its own,
        leaving no room for the request envelope — so the message has to say
        "at or above" rather than "exceeds".
        """
        experiment, mock_rest_client = _create_experiment()
        record = _record(
            trace=bulk_item.ExperimentItemBulkTrace(
                start_time=START_TIME, output={"padding": "x" * 5_000_000}
            )
        )
        measured_MB = bulk_converters.payload_size_MB(
            bulk_converters.to_rest_record(record)
        )

        with patch.object(
            constants,
            "EXPERIMENT_ITEMS_BULK_MAX_BATCH_SIZE_MB",
            measured_MB,
        ):
            with pytest.raises(exceptions.ValidationError) as exc_info:
                experiment.batch_upload_items([record])

        assert "at or above the" in str(exc_info.value)
        assert mock_rest_client.experiments.experiment_items_bulk.call_count == 0

    def test_batch_upload_items__unserializable_item__is_not_reported_as_oversized(
        self,
    ):
        """A record that cannot be serialised must not be blamed on the size limit.

        There is no size to report for a record that cannot be encoded, and reporting
        the limit instead is a wrong explanation that reads like a right one: it sends
        the caller off shrinking a record whose size was never the problem.
        """
        experiment, mock_rest_client = _create_experiment()

        class Opaque:
            pass

        record = _record(evaluate_task_result={"o": Opaque()})

        with pytest.raises(exceptions.ValidationError) as exc_info:
            experiment.batch_upload_items([record])

        message = str(exc_info.value)
        assert "could not be serialized" in message
        assert "TypeError" in message
        assert "at or above" not in message
        assert mock_rest_client.experiments.experiment_items_bulk.call_count == 0


class TestBulkUploadItemsStreamingSource:
    """Uploading from a single-pass source, which is the point of not holding a list."""

    def test_batch_upload_items__generator__sends_every_item_in_the_same_batches(self):
        experiment, mock_rest_client = _create_experiment()
        records = [_record(dataset_item_id=f"d{i}") for i in range(2500)]

        # Single-threaded so the recorded order is the send order; with the parallel
        # default the batches arrive concurrently and the comparison would be testing
        # completion order rather than batching.
        experiment.batch_upload_items(iter(records), num_threads=1)
        from_generator = _sent_batch_sizes(mock_rest_client)
        ids_from_generator = _sent_dataset_item_ids(mock_rest_client)

        experiment, mock_rest_client = _create_experiment()
        experiment.batch_upload_items(records, num_threads=1)

        assert from_generator == _sent_batch_sizes(mock_rest_client)
        assert ids_from_generator == _sent_dataset_item_ids(mock_rest_client)
        assert len(ids_from_generator) == 2500

    def test_batch_upload_items__generator__is_not_drained_before_the_first_request(
        self,
    ):
        """The property that makes it streaming rather than a list built elsewhere.

        If the source were consumed up front, peak memory would follow the upload
        rather than the batch, which is the cost this accepts an iterable to avoid.
        """
        experiment, mock_rest_client = _create_experiment()
        produced = []

        def source():
            for i in range(2500):
                produced.append(i)
                yield _record(dataset_item_id=f"d{i}")

        drained_at_first_send = []
        mock_rest_client.experiments.experiment_items_bulk.side_effect = (
            lambda **kwargs: drained_at_first_send.append(len(produced))
        )

        experiment.batch_upload_items(source(), num_threads=1)

        # The first request goes out once a batch is full, not once the source is spent.
        assert drained_at_first_send[0] < 2500
        assert len(produced) == 2500

    def test_batch_upload_items__empty_generator__sends_nothing(self):
        experiment, mock_rest_client = _create_experiment()

        experiment.batch_upload_items(iter([]))

        assert mock_rest_client.experiments.experiment_items_bulk.call_count == 0

    def test_batch_upload_items__generator__invalid_item_found_when_reached(self):
        """Eager validation needs a second pass, which a generator cannot give.

        So the failure surfaces where a streaming upload can surface it -- when the item
        is reached, with the batches before it already sent.
        """
        experiment, mock_rest_client = _create_experiment()
        records = [_record(dataset_item_id=f"d{i}") for i in range(1500)]
        records.append(_record(dataset_item_id=""))

        with pytest.raises(exceptions.ValidationError):
            experiment.batch_upload_items(iter(records), num_threads=1)

        assert mock_rest_client.experiments.experiment_items_bulk.call_count >= 1

    def test_batch_upload_items__list__still_validates_before_sending_anything(self):
        """The existing contract is untouched for a re-iterable source."""
        experiment, mock_rest_client = _create_experiment()
        records = [_record(dataset_item_id=f"d{i}") for i in range(1500)]
        records.append(_record(dataset_item_id=""))

        with pytest.raises(exceptions.ValidationError):
            experiment.batch_upload_items(records)

        assert mock_rest_client.experiments.experiment_items_bulk.call_count == 0


class TestBulkUploadItemsRateLimitRetry:
    @patch("opik.api_objects.rest_helpers._wait")
    def test_batch_upload_items__429_with_retry_after_header__retries_with_correct_delay(
        self, mock_wait: Mock
    ) -> None:
        experiment, mock_rest_client = _create_experiment()
        mock_rest_client.experiments.experiment_items_bulk.side_effect = [
            ApiError(status_code=429, headers={"RateLimit-Reset": "5"}, body="limited"),
            None,
        ]

        experiment.batch_upload_items([_record()])

        assert mock_rest_client.experiments.experiment_items_bulk.call_count == 2
        mock_wait.assert_called_once_with(5.0, ANY)

    @patch("opik.api_objects.rest_helpers._wait")
    def test_batch_upload_items__429_without_header__uses_fallback_delay(
        self, mock_wait: Mock
    ) -> None:
        experiment, mock_rest_client = _create_experiment()
        mock_rest_client.experiments.experiment_items_bulk.side_effect = [
            ApiError(status_code=429, headers={}, body="limited"),
            None,
        ]

        experiment.batch_upload_items([_record()])

        assert mock_rest_client.experiments.experiment_items_bulk.call_count == 2
        mock_wait.assert_called_once_with(1, ANY)

    @patch("opik.api_objects.rest_helpers._wait")
    def test_batch_upload_items__non_429_error__raises_without_retrying(
        self, mock_wait: Mock
    ) -> None:
        experiment, mock_rest_client = _create_experiment()
        mock_rest_client.experiments.experiment_items_bulk.side_effect = ApiError(
            status_code=400, headers={}, body="bad request"
        )

        with pytest.raises(ApiError):
            experiment.batch_upload_items([_record()])

        assert mock_rest_client.experiments.experiment_items_bulk.call_count == 1
        mock_wait.assert_not_called()

    @patch("opik.api_objects.rest_helpers._wait")
    def test_batch_upload_items__batch_fails__remaining_batches_are_not_sent(
        self, mock_wait: Mock
    ) -> None:
        """Fail-fast, matching Dataset.insert: the caller retries the whole call.

        Sequential, because "remaining" is only well defined in order. The
        parallel path drops whatever has not started instead, which
        ``batch_stuck_when_another_fails`` covers.
        """
        experiment, mock_rest_client = _create_experiment()
        mock_rest_client.experiments.experiment_items_bulk.side_effect = [
            None,
            ApiError(status_code=400, headers={}, body="bad request"),
            None,
        ]
        items_count = constants.EXPERIMENT_ITEMS_BULK_MAX_BATCH_SIZE * 2 + 1

        with pytest.raises(ApiError):
            experiment.batch_upload_items(
                [_record(dataset_item_id=f"item-{i}") for i in range(items_count)],
                num_threads=1,
            )

        assert mock_rest_client.experiments.experiment_items_bulk.call_count == 2


class TestBulkUploadItemsTooLargeSplit:
    """A batch the server rejects as too large is halved and retried."""

    @staticmethod
    def _reject_above(delivered: List[str], max_items: int, error: ApiError) -> Any:
        def upload(**kwargs: Any) -> None:
            if len(kwargs["items"]) > max_items:
                raise error
            delivered.extend(item.dataset_item_id for item in kwargs["items"])

        return upload

    def test_batch_upload_items__422_too_large__is_retried_as_two_halves(self) -> None:
        experiment, mock_rest_client = _create_experiment()
        delivered: List[str] = []
        mock_rest_client.experiments.experiment_items_bulk.side_effect = (
            self._reject_above(
                delivered,
                max_items=2,
                error=ApiError(status_code=422, headers={}, body=_TOO_LARGE_BODY),
            )
        )

        experiment.batch_upload_items(
            [_record(dataset_item_id=f"item-{i}") for i in range(4)]
        )

        assert _sent_batch_sizes(mock_rest_client) == [4, 2, 2]
        assert sorted(delivered) == [f"item-{i}" for i in range(4)]

    def test_batch_upload_items__413__is_retried_as_two_halves(self) -> None:
        experiment, mock_rest_client = _create_experiment()
        delivered: List[str] = []
        mock_rest_client.experiments.experiment_items_bulk.side_effect = self._reject_above(
            delivered,
            max_items=2,
            error=ApiError(
                status_code=413,
                headers={},
                body="Request body exceeds the maximum allowed size of 1048576 bytes",
            ),
        )

        experiment.batch_upload_items(
            [_record(dataset_item_id=f"item-{i}") for i in range(4)]
        )

        assert _sent_batch_sizes(mock_rest_client) == [4, 2, 2]
        assert sorted(delivered) == [f"item-{i}" for i in range(4)]

    def test_batch_upload_items__rejected_above_a_threshold__splits_until_it_fits(
        self,
    ) -> None:
        """Halving recurses: one rejection per level until the halves are accepted."""
        experiment, mock_rest_client = _create_experiment()
        delivered: List[str] = []
        mock_rest_client.experiments.experiment_items_bulk.side_effect = (
            self._reject_above(
                delivered,
                max_items=2,
                error=ApiError(status_code=422, headers={}, body=_TOO_LARGE_BODY),
            )
        )

        experiment.batch_upload_items(
            [_record(dataset_item_id=f"item-{i}") for i in range(16)]
        )

        assert sorted(delivered) == sorted(f"item-{i}" for i in range(16))
        assert _sent_batch_sizes(mock_rest_client).count(2) == 8

    def test_batch_upload_items__single_item_still_too_large__raises(self) -> None:
        experiment, mock_rest_client = _create_experiment()
        mock_rest_client.experiments.experiment_items_bulk.side_effect = ApiError(
            status_code=422, headers={}, body=_TOO_LARGE_BODY
        )

        with pytest.raises(ApiError):
            experiment.batch_upload_items([_record()])

        assert mock_rest_client.experiments.experiment_items_bulk.call_count == 1

    @pytest.mark.parametrize(
        "error",
        [
            ApiError(
                status_code=422,
                headers={},
                body={"errors": ["experimentName must not be blank"]},
            ),
            ApiError(status_code=500, headers={}, body="internal server error"),
        ],
    )
    def test_batch_upload_items__error_that_is_not_an_oversized_batch__raises_unsplit(
        self, error: ApiError
    ) -> None:
        experiment, mock_rest_client = _create_experiment()
        mock_rest_client.experiments.experiment_items_bulk.side_effect = error

        with pytest.raises(ApiError):
            experiment.batch_upload_items(
                [_record(dataset_item_id=f"item-{i}") for i in range(4)], num_threads=1
            )

        assert mock_rest_client.experiments.experiment_items_bulk.call_count == 1

    def test_batch_upload_items__unreadable_error_body__raises_unsplit(self) -> None:
        """Classifying must not become a second source of failures."""

        class Unreadable:
            def __str__(self) -> str:
                raise RuntimeError("cannot render")

        experiment, mock_rest_client = _create_experiment()
        mock_rest_client.experiments.experiment_items_bulk.side_effect = ApiError(
            status_code=422, headers={}, body=Unreadable()
        )

        with pytest.raises(ApiError):
            experiment.batch_upload_items(
                [_record(dataset_item_id=f"item-{i}") for i in range(4)], num_threads=1
            )

        assert mock_rest_client.experiments.experiment_items_bulk.call_count == 1


class TestBulkUploadItemsWireParity:
    """The body this path builds against the body the generated client built.

    This is the gate on the change: the upload no longer hands typed records to the
    generated client, so nothing but a comparison of the two bodies can say that what
    goes out is still the same request. Both are driven through the same transport and
    compared as parsed JSON, so key order -- which the two encoders genuinely differ on
    and which JSON does not define -- cannot fail it, while a missing key, an extra key,
    a changed value or an omitted-versus-null difference all do.
    """

    @staticmethod
    def _records() -> List[bulk_item.ExperimentItemBulkRecord]:
        """Records covering every field the conversion can set.

        Ids are supplied rather than minted, because the two bodies are built from two
        separate conversions and a generated id would differ between them for reasons
        that have nothing to do with the wire form.
        """
        return [
            _record(
                dataset_item_id="item-trace",
                trace=bulk_item.ExperimentItemBulkTrace(
                    id="trace-id",
                    name="eval_task",
                    project_name="a-project",
                    start_time=START_TIME,
                    end_time=START_TIME + datetime.timedelta(seconds=1),
                    input={"question": "q", "nested": {"a": [1, 2.5, None, True]}},
                    output={"answer": "réponse 🙂"},
                    metadata={"model": "gpt-4o", "temperature": 0.0, "n": 3},
                    tags=["experiment", "parity"],
                    error_info={
                        "exception_type": "ValueError",
                        "message": "boom",
                        "traceback": "tb",
                    },
                    thread_id="thread-id",
                ),
                spans=[
                    bulk_item.ExperimentItemBulkSpan(
                        id="span-id",
                        name="llm",
                        type="llm",
                        start_time=START_TIME,
                        end_time=START_TIME + datetime.timedelta(seconds=1),
                        input={"messages": [{"role": "user", "content": "m"}]},
                        output={"choices": [{"content": "o"}]},
                        metadata={"k": "v"},
                        model="gpt-4o",
                        provider="openai",
                        tags=["span-tag"],
                        usage={"prompt_tokens": 100},
                        total_estimated_cost=0.0012,
                        parent_span_id="parent-span-id",
                    ),
                    bulk_item.ExperimentItemBulkSpan(
                        id="span-id-2", start_time=START_TIME
                    ),
                ],
                feedback_scores=[
                    {"name": "relevance", "value": 1.0},
                    # An integer value, which the wire model coerces to a float -- so the
                    # parity here is over the coercion as well as over the fields.
                    {
                        "name": "accuracy",
                        "value": 1,
                        "reason": "why",
                        "category_name": "c",
                    },
                ],
            ),
            _record(
                dataset_item_id="item-eval",
                evaluate_task_result={"answer": "a", "score": 0.5},
            ),
            # The minimal record: everything optional left unset.
            _record(dataset_item_id="item-minimal", evaluate_task_result={}),
        ]

    @staticmethod
    def _rest_client() -> rest_api_client.OpikApi:
        return rest_api_client.OpikApi(
            base_url=_BASE_URL, api_key="api-key", workspace_name="workspace"
        )

    @pytest.mark.parametrize("project_name", [None, "a-project"])
    def test_batch_upload_items__prepared_body__matches_the_generated_client(
        self, respx_mock: Any, project_name: Optional[str]
    ) -> None:
        records = self._records()
        route = respx_mock.put(url__regex=r".*/experiments/items/bulk").respond(204)

        rest_client = self._rest_client()
        experiment = experiment_module.Experiment(
            id="experiment-id",
            name="experiment-name",
            dataset_name="dataset-name",
            rest_client=rest_client,
            streamer=Mock(),
            experiments_client=Mock(),
        )
        experiment.batch_upload_items(records, project_name=project_name, num_threads=1)
        assert len(route.calls) == 1
        prepared = read_body(route.calls[0].request)

        route.reset()
        rest_client.experiments.experiment_items_bulk(
            experiment_id="experiment-id",
            experiment_name="experiment-name",
            dataset_name="dataset-name",
            project_name=project_name,
            items=[bulk_converters.to_rest_record(record) for record in records],
        )
        assert len(route.calls) == 1
        generated = read_body(route.calls[0].request)

        assert prepared == generated
        # Spelled out as well as compared, because the envelope is the half a per-item
        # comparison would not have caught, and null is not the same as absent here.
        assert set(prepared) == {
            "experiment_id",
            "experiment_name",
            "dataset_name",
            "project_name",
            "items",
        }
        assert prepared["project_name"] == project_name

    def test_batch_upload_items__prepared_body__is_sent_as_a_gzipped_put(
        self, respx_mock: Any
    ) -> None:
        """The route and framing, which a parsed-JSON comparison says nothing about."""
        route = respx_mock.put(url__regex=r".*/experiments/items/bulk").respond(204)
        rest_client = self._rest_client()
        experiment = experiment_module.Experiment(
            id="experiment-id",
            name="experiment-name",
            dataset_name="dataset-name",
            rest_client=rest_client,
            streamer=Mock(),
            experiments_client=Mock(),
        )

        experiment.batch_upload_items(self._records(), num_threads=1)

        request = route.calls[0].request
        assert request.method == "PUT"
        assert request.url.path.endswith("/v1/private/experiments/items/bulk")
        assert request.headers["content-encoding"] == "gzip"
        assert request.content[:2] == b"\x1f\x8b"
        # Auth and workspace live on the generated client's wrapper for a REST client
        # built directly; without them this would upload unauthenticated.
        assert request.headers["authorization"] == "api-key"
        assert request.headers["comet-workspace"] == "workspace"


class TestBulkUploadItemsCompressionThread:
    """Where compression runs, which decides whether the change is worth making.

    zlib releases the GIL, so gzip is the one part of this upload that parallelises
    across workers. Running it on the thread that builds the bodies would funnel all of
    it through one thread and leave the path slower than what it replaced -- and the
    switch to a prepared body is exactly what makes that mistake easy, because the
    automatic compression in ``OpikHttpxClient.build_request`` no longer applies.
    """

    def test_batch_upload_items__compression__never_runs_on_the_producer_thread(
        self, monkeypatch: Any
    ) -> None:
        experiment, mock_rest_client = _create_experiment()
        real_gzip_chunks = experiment_module.streaming_upload.gzip_chunks
        compressing_threads: List[str] = []

        def recording_gzip_chunks(
            chunks: List[bytes], level: int, **kwargs: Any
        ) -> bytes:
            compressing_threads.append(threading.current_thread().name)
            return real_gzip_chunks(chunks, level, **kwargs)

        monkeypatch.setattr(
            experiment_module.streaming_upload, "gzip_chunks", recording_gzip_chunks
        )

        producer_thread = threading.current_thread().name
        records = [
            _record(dataset_item_id=f"item-{i}")
            for i in range(constants.EXPERIMENT_ITEMS_BULK_MAX_BATCH_SIZE * 3)
        ]
        experiment.batch_upload_items(records, num_threads=3)

        assert len(compressing_threads) == 3
        assert producer_thread not in compressing_threads
        assert all(
            name.startswith("opik_experiment_items_bulk")
            for name in compressing_threads
        )

    def test_batch_upload_items__sequential__compresses_on_the_only_thread_there_is(
        self, monkeypatch: Any
    ) -> None:
        """``num_threads=1`` has no worker to hand the body to, and that is the point.

        Pinned so the parallel guarantee above is read as what it is -- a property of
        the pool -- rather than as a rule that a sequential upload is silently breaking.
        """
        experiment, mock_rest_client = _create_experiment()
        real_gzip_chunks = experiment_module.streaming_upload.gzip_chunks
        compressing_threads: List[str] = []

        def recording_gzip_chunks(
            chunks: List[bytes], level: int, **kwargs: Any
        ) -> bytes:
            compressing_threads.append(threading.current_thread().name)
            return real_gzip_chunks(chunks, level, **kwargs)

        monkeypatch.setattr(
            experiment_module.streaming_upload, "gzip_chunks", recording_gzip_chunks
        )

        experiment.batch_upload_items([_record()], num_threads=1)

        assert compressing_threads == [threading.current_thread().name]

    def test_batch_upload_items__compression_disabled__sends_the_body_uncompressed(
        self, monkeypatch: Any
    ) -> None:
        """A client built with compression off must not be handed a gzipped body."""
        experiment, mock_rest_client = _create_experiment()
        monkeypatch.setenv("OPIK_ENABLE_JSON_REQUEST_COMPRESSION", "false")

        experiment.batch_upload_items([_record()], num_threads=1)

        assert mock_rest_client.transport.bodies[0][:2] != b"\x1f\x8b"


class TestBulkUploadItemsRestRetry:
    """The retry nesting the generated client used to supply.

    ``rest_client_configurator`` wraps every generated client method in
    ``opik_rest_retry``, so a body sent through the raw sender has to carry it too or
    this would be the one path that gives up on a transient 5xx. Nested as the dataset
    path nests it: retries inside, the rate-limit wait outside.
    """

    def test_batch_upload_items__send__nests_the_rest_retry_inside_the_rate_limit_wait(
        self, monkeypatch: Any
    ) -> None:
        experiment, mock_rest_client = _create_experiment()
        order: List[str] = []
        real_rate_limit = (
            experiment_module.rest_helpers.ensure_rest_api_call_respecting_rate_limit
        )

        def spy_retry(call: Any) -> Any:
            order.append("retry-wrapped")
            wrapped = _REAL_REST_RETRY(call)

            def run() -> Any:
                order.append("retry-ran")
                return wrapped()

            return run

        def spy_rate_limit(call: Any, operation_name: Any = None, **kwargs: Any) -> Any:
            order.append("rate-limit-entered")
            return real_rate_limit(call, operation_name, **kwargs)

        monkeypatch.setattr(
            experiment_module.retry_decorator, "opik_rest_retry", spy_retry
        )
        monkeypatch.setattr(
            experiment_module.rest_helpers,
            "ensure_rest_api_call_respecting_rate_limit",
            spy_rate_limit,
        )

        experiment.batch_upload_items([_record()], num_threads=1)

        assert order == ["retry-wrapped", "rate-limit-entered", "retry-ran"]


def test_batch_upload_items__anonymizer_registered__trace_span_and_task_result_anonymized():
    email = "jane.doe@example.com"
    error_info = {
        "exception_type": "ValueError",
        "message": f"bad user {email}",
        "traceback": f"tb {email}",
    }
    opik.hooks.add_anonymizer(
        anonymizer_factory.create_anonymizer(
            [{"regex": r"[\w.+-]+@[\w-]+\.[\w.]+", "replace": "[EMAIL]"}]
        )
    )
    try:
        experiment, mock_rest_client = _create_experiment()
        experiment.batch_upload_items(
            [
                _record(
                    dataset_item_id="with-trace",
                    trace=bulk_item.ExperimentItemBulkTrace(
                        start_time=START_TIME,
                        input={"question": email},
                        output={"answer": email},
                        metadata={"user": email},
                        error_info=error_info,
                    ),
                    spans=[
                        bulk_item.ExperimentItemBulkSpan(
                            start_time=START_TIME,
                            input={"question": email},
                            output={"answer": email},
                            metadata={"user": email},
                            error_info=error_info,
                        )
                    ],
                ),
                _record(
                    dataset_item_id="with-task-result",
                    evaluate_task_result={"output": email},
                ),
            ]
        )
    finally:
        opik.hooks.clear_anonymizers()

    body = b"".join(mock_rest_client.transport.bodies).decode()
    assert email not in body
    sent = {
        item.dataset_item_id: item
        for call in mock_rest_client.experiments.experiment_items_bulk.call_args_list
        for item in call.kwargs["items"]
    }
    for entity in (sent["with-trace"].trace, sent["with-trace"].spans[0]):
        assert entity.input == {"question": "[EMAIL]"}
        assert entity.output == {"answer": "[EMAIL]"}
        assert entity.metadata == {"user": "[EMAIL]"}
        assert entity.error_info == {
            "exception_type": "ValueError",
            "message": "bad user [EMAIL]",
            "traceback": "tb [EMAIL]",
        }
    assert sent["with-task-result"].evaluate_task_result == {"output": "[EMAIL]"}


@pytest.mark.parametrize("as_iterator", [False, True])
def test_batch_upload_items__anonymizer_registered__runs_once_per_field(as_iterator):
    class _Counting(anonymizer.Anonymizer):
        def __init__(self) -> None:
            self.calls: List[str] = []

        def anonymize(self, data: Any, **kwargs: Any) -> Any:
            self.calls.append(kwargs["field_name"])
            return data

    counting = _Counting()
    record = _record(
        trace=bulk_item.ExperimentItemBulkTrace(
            start_time=START_TIME, input={"q": "x"}, output={"a": "y"}
        )
    )
    opik.hooks.add_anonymizer(counting)
    try:
        experiment, mock_rest_client = _create_experiment()
        experiment.batch_upload_items(iter([record]) if as_iterator else [record])
    finally:
        opik.hooks.clear_anonymizers()

    assert sorted(counting.calls) == ["input", "output"]
    assert _sent_dataset_item_ids(mock_rest_client) == ["dataset-item-id"]


def test_batch_upload_items__anonymizer_registered_after_check__oversized_record_rejected():
    class _Growing(anonymizer.Anonymizer):
        def anonymize(self, data: Any, **kwargs: Any) -> Any:
            return "y" * 2_000_000

    validate_and_size = experiment_module.Experiment._validate_and_size

    def _validate_then_register(self, *args: Any, **kwargs: Any) -> Any:
        result = validate_and_size(self, *args, **kwargs)
        opik.hooks.add_anonymizer(_Growing())
        return result

    record = _record(
        trace=bulk_item.ExperimentItemBulkTrace(start_time=START_TIME, input={"q": "x"})
    )
    experiment, mock_rest_client = _create_experiment()
    try:
        with patch.object(constants, "EXPERIMENT_ITEMS_BULK_MAX_BATCH_SIZE_MB", 1.0):
            with patch.object(
                experiment_module.Experiment,
                "_validate_and_size",
                _validate_then_register,
            ):
                with pytest.raises(exceptions.ValidationError, match="at or above the"):
                    experiment.batch_upload_items([record])
    finally:
        opik.hooks.clear_anonymizers()

    assert mock_rest_client.experiments.experiment_items_bulk.call_count == 0
