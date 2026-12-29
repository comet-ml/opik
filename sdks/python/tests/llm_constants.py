"""Centralised LLM model identifiers used by ``tests/e2e``,
``tests/library_integration`` and ``tests/e2e_library_integration``.

Every model string that a test actually passes to an LLM client lives here.
Names are kept generic (role/family, not version) so bumping a model version
is a one-line change to the value — every test picks it up automatically.

Naming convention
-----------------
* ``<PROVIDER>_<FAMILY>`` — the plain model id as the provider's own client
  expects it (e.g. ``OPENAI_GPT_LUNA = "gpt-6-luna"``). When the provider
  bumps the family we just bump the value here.
* ``LITELLM_<PROVIDER>_<FAMILY>`` — the ``provider/model`` form LiteLLM,
  DSPy and CrewAI use (derived from the plain constant).
* ``AISUITE_<PROVIDER>_<FAMILY>`` — the ``provider:model`` form AISuite uses.

Labels used purely as test metadata (e.g. ``experiment_config={"model_name":
"gpt-3.5"}``) are NOT centralised — they're not real model calls, just
strings the backend stores verbatim, so keeping them inline preserves
readability and avoids false-coupling with real model identifiers.
"""

# ---------------------------------------------------------------------------
# OpenAI
# ---------------------------------------------------------------------------
# Default chat model: gpt-6-luna — the latest cheap+fast tier, which replaced
# gpt-5-nano when OpenAI retired it. gpt-4o-mini is on the sunset path. When
# OpenAI bumps the "luna" tier again we only update the value here.
OPENAI_GPT_LUNA = "gpt-6-luna"
OPENAI_DECISIONS = "gpt-6-luna"

# gpt-4o-mini kept only for CrewAI v0 — v0's hard pin on litellm==1.74.9
# reports `stop` as supported for gpt-5-nano, which CrewAI's ReAct loop
# then injects and the OpenAI API rejects. gpt-4o-mini dodges that. Drop
# this constant once CrewAI v0 support is removed or once OpenAI sunsets
# gpt-4o-mini.
OPENAI_GPT_4O_MINI = "gpt-4o-mini"

# gpt-5.6-luna for suites whose Python 3.10 job installs library releases that
# predate gpt-6: litellm<1.97 (setup.py's 3.10 cap) and
# llama-index-llms-openai 0.7.x only treat gpt-5.x names as reasoning models.
# For gpt-6-luna litellm rejects reasoning_effort and sends max_tokens, which
# the API refuses, and llama-index rejects the model name outright.
OPENAI_GPT_5_LUNA = "gpt-5.6-luna"

LITELLM_OPENAI_GPT_LUNA = f"openai/{OPENAI_GPT_LUNA}"
LITELLM_OPENAI_GPT_4O_MINI = f"openai/{OPENAI_GPT_4O_MINI}"
LITELLM_OPENAI_GPT_5_LUNA = f"openai/{OPENAI_GPT_5_LUNA}"
AISUITE_OPENAI_GPT_LUNA = f"openai:{OPENAI_GPT_LUNA}"

# gpt-5 / gpt-6 family members are reasoning models — they spend `max_tokens`
# on internal reasoning before emitting visible content. Tests that cap
# `max_tokens` must pass this to leave room for actual output; we use the
# lowest supported setting so reasoning overhead stays minimal. gpt-6 refuses
# the gpt-5 floor "minimal" with a 400; its floor is "none".
OPENAI_REASONING_EFFORT = "none"

# ---------------------------------------------------------------------------
# Anthropic
# ---------------------------------------------------------------------------
# Haiku — the cheapest Claude tier Anthropic still serves — is the only model
# used for direct Anthropic API calls (Bedrock has its own constants below).
ANTHROPIC_CLAUDE_HAIKU = "claude-haiku-4-5-20251001"

# Short prefix for version checking in tests (e.g. ANY_STRING.starting_with(...))
ANTHROPIC_CLAUDE_HAIKU_SHORT = "claude-haiku-4"

LITELLM_ANTHROPIC_CLAUDE_HAIKU = f"anthropic/{ANTHROPIC_CLAUDE_HAIKU}"

AISUITE_ANTHROPIC_CLAUDE_HAIKU = f"anthropic:{ANTHROPIC_CLAUDE_HAIKU}"

# ---------------------------------------------------------------------------
# Google Gemini
# ---------------------------------------------------------------------------
# Current default: Gemini 2.5 Flash — cheap, fast, widely supported.
GEMINI_FLASH = "gemini-2.5-flash"

LITELLM_VERTEX_GEMINI_FLASH = f"vertex_ai/{GEMINI_FLASH}"

# ---------------------------------------------------------------------------
# AWS Bedrock
# ---------------------------------------------------------------------------
BEDROCK_CLAUDE_SONNET = "us.anthropic.claude-sonnet-4-6"
BEDROCK_AMAZON_NOVA = "us.amazon.nova-pro-v1:0"
BEDROCK_META_LLAMA = "us.meta.llama3-1-8b-instruct-v1:0"
BEDROCK_DEEPSEEK_R1 = "us.deepseek.r1-v1:0"
BEDROCK_OPENAI_GPT_OSS = "openai.gpt-oss-20b-1:0"
BEDROCK_MISTRAL_PIXTRAL = "us.mistral.pixtral-large-2502-v1:0"
BEDROCK_MISTRAL_PIXTRAL_REGION = "us-east-2"

LITELLM_BEDROCK_CLAUDE_SONNET = f"bedrock/{BEDROCK_CLAUDE_SONNET}"

# ---------------------------------------------------------------------------
# Mistral AI
# ---------------------------------------------------------------------------
# Default chat model: mistral-small-latest — the cheap+fast tier.
MISTRAL_SMALL = "mistral-small-latest"

# ---------------------------------------------------------------------------
# Ollama
# ---------------------------------------------------------------------------
# A small local model. The integration tests fake the server, but this is
# still the id the client is called with and the value asserted on the span.
OLLAMA_LLAMA = "llama3.2"

# ---------------------------------------------------------------------------
# Groq
# ---------------------------------------------------------------------------
# The stream-next tests mock the transport and never reach Groq, but this is
# still the id the client is called with and the value asserted on the span.
GROQ_LLAMA = "llama-3.1-8b-instant"

# ---------------------------------------------------------------------------
# Together AI
# ---------------------------------------------------------------------------
# The integration tests mock the transport and never reach Together, but this
# is still the id the client is called with and the value asserted on the span.
TOGETHER_LLAMA = "meta-llama/Llama-3.3-70B-Instruct-Turbo"

# ---------------------------------------------------------------------------
# Cerebras
# ---------------------------------------------------------------------------
# The stream-next tests mock the transport and never reach Cerebras, but this
# is still the id the client is called with and the value asserted on the span.
CEREBRAS_LLAMA = "llama-3.3-70b"

# ---------------------------------------------------------------------------
# Cohere
# ---------------------------------------------------------------------------
# The integration tests mock the transport and never reach Cohere, but this is
# still the id the client is called with and the value asserted on the span.
COHERE_COMMAND = "command-r-plus"
