"""One `Attachment` list reused across a trace and two sibling spans (opik#10161).

`ObservationData._update_attachments` used to STORE the caller's list on the
first update and `extend()` it on every later one. Two consequences, and this
route exists to make both observable from outside the process:

1. The caller's own list grew. Code that builds `files` once and attaches it to
   several observations ended up with a list it never appended to.
2. Because the list was stored rather than copied, every observation handed it
   aliased the same object — so a later update to ONE of them appended files to
   all the others, including observations the user had already finished with.

Only the second is visible at the backend, and only in a specific order: the
trace and span B have to be handed the shared list BEFORE span A appends to it.
Hence the fixed arrangement below rather than a caller-described sequence.

Driving it needs one process and one flush, like `tracked_generators.py`: the
mutation is in-memory, the three observations have to be reported together for
their attachment lists to be comparable, and the before/after state of the
caller's list cannot be read from anywhere else.
"""

import atexit

import opik
from fastapi import APIRouter, Header

from ..opik_factory import make_opik_client
from ..schemas import (
    AttachmentFileSeed,
    ObservationAttachmentState,
    ReusedAttachmentListRequest,
    ReusedAttachmentListResponse,
)

router = APIRouter(prefix="/traces", tags=["traces"])


def _attachments(seeds: list[AttachmentFileSeed]) -> list[opik.Attachment]:
    """The caller's list, built once.

    `data` is raw bytes rather than a path so no temp file is involved: the
    subject is what the SDK does with the LIST, and a file that vanished mid-run
    would turn that into an upload failure.
    """
    return [
        opik.Attachment(
            data=seed.text.encode("utf-8"),
            file_name=seed.file_name,
            content_type=seed.content_type,
        )
        for seed in seeds
    ]


def _state(
    attachments: list[opik.Attachment] | None, caller_list: list[opik.Attachment]
) -> ObservationAttachmentState:
    """What an observation holds, and whether it holds the caller's own list.

    `is` on the lists, not `==` on their contents: post-fix a copy of the shared
    list compares equal to it, so equality cannot tell the fixed build from the
    broken one. Identity can, and identity is exactly what the fix changed.
    """
    return ObservationAttachmentState(
        file_names=[
            attachment.file_name or "" for attachment in (attachments or [])
        ],
        is_caller_list=attachments is caller_list,
    )


@router.post(
    "/reused-attachment-list",
    response_model=ReusedAttachmentListResponse,
    status_code=201,
)
def reused_attachment_list(
    body: ReusedAttachmentListRequest,
    x_opik_api_key: str | None = Header(default=None),
) -> ReusedAttachmentListResponse:
    """Attach ONE list to a trace and two sibling spans, and report what happened.

    The decorator resolves its client through `get_global_client()`, so the
    request's workspace and key have to be bound globally — the same wiring
    `traces.py` and `tracked_generators.py` need.
    """
    client = make_opik_client(workspace=body.workspace, api_key=x_opik_api_key)
    opik.set_global_client(client, context_wise=True)

    shared = _attachments(body.shared_files)
    extra = _attachments(body.extra_files)

    # Filled from inside the tracked functions: the ids are minted by the
    # decorator and the in-memory attachment lists only exist while each span is
    # on the context stack.
    ids: dict[str, str] = {}
    states: dict[str, ObservationAttachmentState] = {}

    @opik.track(name=body.span_a_name, project_name=body.project_name)
    def _span_a() -> str:
        ids["span_a"] = opik.opik_context.get_current_span_data().id
        # Two updates on ONE span, which is what the pre-fix code needed to
        # reach its `extend()` branch at all: the first stored the caller's
        # list, the second appended to whatever was stored. The second update
        # carries a DIFFERENT list, so what it appends is a file the shared list
        # never held — and that file showing up anywhere else is the leak.
        opik.opik_context.update_current_span(attachments=shared)
        opik.opik_context.update_current_span(attachments=extra)
        states["span_a"] = _state(
            opik.opik_context.get_current_span_data().attachments, shared
        )
        return "span a done"

    @opik.track(name=body.span_b_name, project_name=body.project_name)
    def _span_b() -> str:
        ids["span_b"] = opik.opik_context.get_current_span_data().id
        # Handed the shared list ONCE, and only after span A has had its chance
        # to mutate it. A single update is all an ordinary caller makes, so this
        # is the observation whose attachments a user would never think to check
        # — and pre-fix it is the one carrying a file from a sibling span.
        opik.opik_context.update_current_span(attachments=shared)
        states["span_b"] = _state(
            opik.opik_context.get_current_span_data().attachments, shared
        )
        return "span b done"

    @opik.track(name=body.trace_name, project_name=body.project_name)
    def _root() -> str:
        ids["trace"] = opik.opik_context.get_current_trace_data().id
        # The trace takes the shared list FIRST, then the spans run. Its
        # attachment list is read when the root function returns, i.e. after
        # span A's second update — so pre-fix the trace ships a file that was
        # appended to it by a span, long after the user finished attaching to it.
        opik.opik_context.update_current_trace(attachments=shared)
        _span_a()
        _span_b()
        states["trace"] = _state(
            opik.opik_context.get_current_trace_data().attachments, shared
        )
        return "root done"

    try:
        _root()
        # Flush before answering so the caller's first REST read is not racing
        # the SDK's background streamer. Attachment uploads go through the same
        # streamer as the span and trace messages; the rows are still eventually
        # consistent, which the caller polls for.
        opik.flush_tracker()
    finally:
        client.end(flush=True)
        atexit.unregister(client.end)

    return ReusedAttachmentListResponse(
        trace_id=ids["trace"],
        span_a_id=ids["span_a"],
        span_b_id=ids["span_b"],
        # Read AFTER the whole sequence: these are the caller's lists as the
        # user's own code would see them once logging is done.
        shared_file_names=[a.file_name or "" for a in shared],
        extra_file_names=[a.file_name or "" for a in extra],
        trace_state=states["trace"],
        span_a_state=states["span_a"],
        span_b_state=states["span_b"],
    )
