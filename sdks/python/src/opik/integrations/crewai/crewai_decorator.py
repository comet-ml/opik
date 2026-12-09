import logging
from typing import (
    Any,
    AsyncGenerator,
    Callable,
    Dict,
    Generator,
    List,
    Optional,
    Tuple,
    Union,
)
from typing_extensions import override

from opik.decorator import arguments_helpers, base_track_decorator
from opik.types import SpanType
from opik.api_objects import span
import opik.jsonable_encoder as jsonable_encoder
import opik.dict_utils as dict_utils

LOGGER = logging.getLogger(__name__)

AGENT_KWARGS_KEYS_TO_LOG_AS_INPUTS = [
    # "agent_executor",
    # "allow_delegation",
    "backstory",
    # "cache",
    # "cache_handler",
    # "crew",
    # "formatting_errors",
    "goal",
    # "i18n",
    # "id",
    # "llm",
    # "max_iter",
    # "max_rpm",
    # "max_tokens",
    "role",
    "tools",
    # "tools_handler",
    # "verbose",
]

TASK_KWARGS_KEYS_TO_LOG_AS_INPUTS = [
    # 'agent',
    # 'async_execution',
    # 'callback',
    "config",
    "context",
    # 'converter_cls',
    # 'delegations',
    "description",
    "expected_output",
    # 'human_input',
    # 'i18n',
    # 'id',
    "name",
    # 'output',
    # 'output_file',
    # 'output_json',
    # 'output_pydantic',
    # 'processed_by_agents',
    "prompt_context",
    "tools",
    # 'tools_errors',
    # 'used_tools',
]

TASK_KWARGS_KEYS_TO_LOG_AS_OUTPUT = [
    # 'agent',
    # 'description',
    # 'expected_output',
    # 'json_dict',
    "name",
    # 'output_format',
    # 'pydantic',
    "raw",
    "summary",
]


class CrewAITrackDecorator(base_track_decorator.BaseTrackDecorator):
    @override
    def _start_span_inputs_preprocessor(
        self,
        func: Callable,
        track_options: arguments_helpers.TrackOptions,
        args: Tuple,
        kwargs: Dict[str, Any],
    ) -> arguments_helpers.StartSpanParameters:
        name = track_options.name if track_options.name is not None else func.__name__
        metadata = (
            dict(track_options.metadata) if track_options.metadata is not None else {}
        )
        metadata["created_from"] = "crewai"
        tags = ["crewai"]

        input_dict, name, span_type = self._parse_inputs(args, kwargs, metadata, name)

        result = arguments_helpers.StartSpanParameters(
            name=name,
            input=input_dict,
            type=span_type,
            tags=tags,
            metadata=metadata,
            project_name=track_options.project_name,
        )

        return result

    def _parse_inputs(
        self,
        args: Tuple,
        kwargs: Dict,
        metadata: Dict,
        name: str,
    ) -> Tuple[Dict, str, SpanType]:
        span_type: SpanType = "general"
        input_dict: Dict[str, Any] = {}

        # Crew
        if name in ("kickoff", "kickoff_for_each"):
            metadata["object_type"] = "crew"
            if name == "kickoff_for_each":
                has_inputs = "inputs" in kwargs or len(args) > 1
                raw_inputs = (
                    kwargs["inputs"]
                    if "inputs" in kwargs
                    else (args[1] if len(args) > 1 else None)
                )
                if isinstance(raw_inputs, list):
                    input_dict = {"inputs": jsonable_encoder.encode(raw_inputs)}
                elif has_inputs:
                    LOGGER.warning(
                        "Expected list inputs for Crew.kickoff_for_each, got %s",
                        type(raw_inputs).__name__,
                    )
                    if raw_inputs is not None:
                        input_dict = {"inputs": jsonable_encoder.encode(raw_inputs)}
            else:
                input_dict = kwargs.get("inputs", {})

        # Agent
        elif name == "execute_task":
            metadata["object_type"] = "agent"
            agent = args[0]
            input_dict = {"context": kwargs.get("context")}
            agent_dict = _encode_dict_and_keep_keys(
                agent, AGENT_KWARGS_KEYS_TO_LOG_AS_INPUTS
            )
            input_dict["agent"] = agent_dict
            name = agent.role.strip()

        # Task
        elif name == "execute_sync":
            metadata["object_type"] = "task"
            input_dict = {}
            task = args[0]
            task_dict = _encode_dict_and_keep_keys(
                task, TASK_KWARGS_KEYS_TO_LOG_AS_INPUTS
            )
            input_dict["task"] = task_dict
            name = f"Task: {task.name}"

        return input_dict, name, span_type

    @override
    def _end_span_inputs_preprocessor(
        self,
        output: Any,
        capture_output: bool,
        current_span_data: span.SpanData,
    ) -> arguments_helpers.EndSpanParameters:
        object_type = None
        metadata = {}
        output_dict = {}

        if current_span_data and current_span_data.metadata:
            metadata = current_span_data.metadata
            object_type = metadata.pop("object_type", None)

        if object_type == "crew":
            encoded_output = jsonable_encoder.encode(output)
            if isinstance(encoded_output, dict):
                encoded_output.pop("token_usage", None)
                output_dict = encoded_output
            elif isinstance(encoded_output, list):
                for item in encoded_output:
                    if isinstance(item, dict):
                        item.pop("token_usage", None)
                output_dict = {"output": encoded_output}
            elif encoded_output is not None:
                output_dict = {"output": encoded_output}
        elif object_type == "agent":
            output_dict = {"output": output}
        elif object_type == "task":
            output_dict = _encode_dict_and_keep_keys(
                output, TASK_KWARGS_KEYS_TO_LOG_AS_OUTPUT
            )
        elif output is not None:
            output_dict = {"output": output}

        result = arguments_helpers.EndSpanParameters(
            output=output_dict,
            metadata=metadata,
        )

        return result

    @override
    def _streams_handler(
        self,
        output: Any,
        capture_output: bool,
        generations_aggregator: Optional[Callable[[List[Any]], str]],
    ) -> Optional[Union[Generator, AsyncGenerator]]:
        return super()._streams_handler(output, capture_output, generations_aggregator)


def _encode_dict_and_keep_keys(
    dict: Dict[str, Any],
    keys_to_keep: List[str],
) -> Dict[str, Any]:
    encoded_dict = jsonable_encoder.encode(dict)
    encoded_dict, _ = dict_utils.split_dict_by_keys(encoded_dict, keys_to_keep)
    return encoded_dict
