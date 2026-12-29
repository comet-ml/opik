"""
Shared utilities for optimizer e2e tests.

This package provides:
- Mock tools and tool definitions
- Test agents for multi-prompt testing
- Assertion helpers for validation
"""

from .mock_tools import (
    mock_calculator,
    mock_search,
    mock_weather,
    CALCULATOR_TOOL,
    SEARCH_TOOL,
    WEATHER_TOOL,
)
from .agent import MultiPromptTestAgent
from .assertions import (
    assert_tools_preserved,
    assert_prompt_changed,
    assert_multimodal_structure_preserved,
    assert_multi_prompt_changed,
)
from .config import (
    E2E_MODEL,
    E2E_MODEL_PARAMETERS,
    create_optimizer_config,
    get_parameter_space,
    levenshtein_metric,
)
from .message_builders import (
    Message,
    role_only,
    system_message,
    user_message,
    assistant_message,
    tool_message,
)
from .run_helpers import run_optimizer

__all__ = [
    # Mock tools
    "mock_calculator",
    "mock_search",
    "mock_weather",
    "CALCULATOR_TOOL",
    "SEARCH_TOOL",
    "WEATHER_TOOL",
    # Test agent
    "MultiPromptTestAgent",
    # Assertions
    "assert_tools_preserved",
    "assert_prompt_changed",
    "assert_multimodal_structure_preserved",
    "assert_multi_prompt_changed",
    # Config helpers
    "E2E_MODEL",
    "E2E_MODEL_PARAMETERS",
    "create_optimizer_config",
    "get_parameter_space",
    "levenshtein_metric",
    # Message builders
    "Message",
    "role_only",
    "system_message",
    "user_message",
    "assistant_message",
    "tool_message",
    # Run helpers
    "run_optimizer",
]
