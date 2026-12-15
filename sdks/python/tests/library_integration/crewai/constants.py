from opik.integrations.crewai import opik_tracker

from ... import llm_constants
from ...testlib import ANY_BUT_NONE

PROJECT_NAME = "crewai-test"

# CrewAI v0 still runs against gpt-4o-mini: its pinned litellm==1.74.9
# reports `stop` as supported for gpt-5-nano and then CrewAI's ReAct loop
# injects stop tokens the OpenAI API rejects. gpt-4o-mini dodges that.
# v1 uses gpt-5.6-luna: its flow test calls litellm directly, and on Python
# 3.10 that is litellm<1.97, which does not know gpt-6-luna is a reasoning model.
# reasoning_effort only applies to that reasoning model; gpt-4o-mini rejects it.
if opik_tracker.is_crewai_v1():
    OPENAI_MODEL = llm_constants.LITELLM_OPENAI_GPT_5_LUNA
    OPENAI_MODEL_KWARGS = {"reasoning_effort": llm_constants.OPENAI_REASONING_EFFORT}
else:
    OPENAI_MODEL = llm_constants.LITELLM_OPENAI_GPT_4O_MINI
    OPENAI_MODEL_KWARGS = {}

EXPECTED_SHORT_OPENAI_USAGE_LOGGED_FORMAT = {
    "prompt_tokens": ANY_BUT_NONE,
    "completion_tokens": ANY_BUT_NONE,
    "total_tokens": ANY_BUT_NONE,
    # original usage is not asserted
}
