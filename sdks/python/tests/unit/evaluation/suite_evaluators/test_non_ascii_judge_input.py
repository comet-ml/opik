"""The judge must receive non-ASCII text as readable text, not as `\\uXXXX` codes."""

import datetime
import json
from unittest import mock

import pytest

from opik.evaluation import multi_turn
from opik.evaluation.suite_evaluators import llm_judge, prompt_json
from opik.evaluation.suite_evaluators.agentic import judge as agentic_judge
from opik.evaluation.suite_evaluators.agentic.compression import span_tree_serializer
from opik.evaluation.suite_evaluators.agentic.tools import read, scan
from opik.message_processing.emulation import models

from .agentic import _seeding

NON_ASCII_TEXTS = [
    pytest.param("يسمح العقد باسترداد المبلغ", id="arabic"),
    pytest.param("合同允许退款", id="chinese"),
    pytest.param("Le contrat prévoit un délai", id="french"),
]


def _trace(text):
    now = datetime.datetime(2026, 5, 13, 12, 0, 0)
    return models.TraceModel(
        id="t-1",
        start_time=now,
        end_time=now,
        name="trace",
        project_name="default",
        source="sdk",
        input={"question": text},
        output={"answer": text},
    )


def _one_shot_user_prompt(output):
    judge = llm_judge.LLMJudge(assertions=["is polite"], track=False)
    with mock.patch.object(
        judge._model, "generate_chat_completion", side_effect=KeyboardInterrupt
    ) as generate:
        with pytest.raises(KeyboardInterrupt):
            judge.score(input={"question": "q"}, output=output)
    messages = generate.call_args.kwargs.get("messages") or generate.call_args.args[0]
    return messages[-1]["content"]


@pytest.mark.parametrize("text", NON_ASCII_TEXTS)
def test_llm_judge_prompt__non_ascii_dict_output__text_is_readable(text):
    prompt = _one_shot_user_prompt({"answer": text})

    assert text in prompt
    assert "\\u" not in prompt


@pytest.mark.parametrize("text", NON_ASCII_TEXTS)
def test_read_and_scan__non_ascii_trace__text_is_readable(text):
    ctx = _seeding.build_ctx(_trace(text), [], None)
    entity = {"type": "trace", "id": "t-1"}

    read_result = read.ReadTool().execute(json.dumps(entity), ctx)
    scan_result = scan.ScanTool().execute(
        json.dumps({**entity, "expression": ".trace.output"}), ctx
    )

    assert text in read_result
    assert text in scan_result


@pytest.mark.parametrize("text", NON_ASCII_TEXTS)
def test_agentic_judge_prompt__non_ascii_trace__text_is_readable(text):
    model = mock.Mock(model_name="gpt-4o-mini")
    judge = agentic_judge.AgenticLLMJudge(assertions=["is polite"], model=model)
    with mock.patch.object(
        agentic_judge.loop, "run_agentic_judge", side_effect=KeyboardInterrupt
    ) as run:
        with pytest.raises(KeyboardInterrupt):
            judge.score(_seeding.build_ctx(_trace(text), [], None))
    prompt = run.call_args.kwargs["user_prompt"]

    assert prompt.count(text) == 4  # input and output, each inline and in the overview
    assert "\\u" not in prompt


@pytest.mark.parametrize("text", NON_ASCII_TEXTS)
def test_multi_turn_message__non_ascii_dict__text_is_readable(text):
    turn = mock.Mock(
        input={"question": text, "language": "x", "thread_id": "t"}, output=[text]
    )

    user, assistant = multi_turn._turn_messages(turn)

    assert user["content"] == f'{{"question": "{text}", "language": "x"}}'
    assert assistant["content"] == f'["{text}"]'


@pytest.mark.parametrize("text", NON_ASCII_TEXTS)
def test_overview__truncated_non_ascii_output__limit_counts_readable_characters(text):
    trace = _trace(text * 100)
    result = span_tree_serializer.serialize_overview(
        trace, spans=[], parent_by_child={}, io_char_limit=200
    )

    visible = result.overview["trace"]["output"].split("[TRUNCATED")[0]
    assert text in visible
    assert "\\u" not in visible


def test_dumps__lone_surrogate__stays_escaped_and_encodable():
    rendered = prompt_json.dumps({"answer": "مرحبا \ud83d"})

    assert "مرحبا" in rendered
    rendered.encode("utf-8")
    assert json.loads(rendered) == {"answer": "مرحبا \ud83d"}


def test_dumps__ascii_value__matches_json_dumps():
    value = {"a": [1, None, True], "when": datetime.date(2026, 1, 2), "b": 'x "y" \\n'}

    assert prompt_json.dumps(value, indent=2) == json.dumps(
        value, indent=2, default=str
    )
