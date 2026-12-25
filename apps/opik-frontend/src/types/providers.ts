import { DropdownOption } from "@/types/shared";

export enum PROVIDER_TYPE {
  OPEN_AI = "openai",
  ANTHROPIC = "anthropic",
  OPEN_ROUTER = "openrouter",
  GEMINI = "gemini",
  VERTEX_AI = "vertex-ai",
  OLLAMA = "ollama",
  CUSTOM = "custom-llm",
  BEDROCK = "bedrock",
  OPIK_FREE = "opik-free",
}

export type COMPOSED_PROVIDER_TYPE = PROVIDER_TYPE | string;

export type OpenRouterRegion = "global" | "eu" | "us" | "unknown";

export type UnavailableDecisionModel = {
  model: string;
  region: OpenRouterRegion;
};

export type OpenRouterRegionInfo = {
  region: OpenRouterRegion;
  unavailable_decision_models?: UnavailableDecisionModel[];
};

export interface ProviderGridOption {
  value: COMPOSED_PROVIDER_TYPE;
  label: string;
  providerType: PROVIDER_TYPE;
  configuredId?: string;
  isConfigured?: boolean;
  description?: string;
}

export enum PROVIDER_MODEL_TYPE {
  // <------ opik free model
  OPIK_FREE_MODEL = "opik-free-model",

  // <------ openai
  CHATGPT_4O_LATEST = "chatgpt-4o-latest",
  CHATGPT_IMAGE_LATEST = "chatgpt-image-latest",
  GPT_3_5_TURBO = "gpt-3.5-turbo",
  GPT_3_5_TURBO_0125 = "gpt-3.5-turbo-0125",
  GPT_3_5_TURBO_1106 = "gpt-3.5-turbo-1106",
  GPT_3_5_TURBO_INSTRUCT = "gpt-3.5-turbo-instruct",
  GPT_3_5_TURBO_INSTRUCT_0914 = "gpt-3.5-turbo-instruct-0914",
  GPT_4 = "gpt-4",
  GPT_4_0125_PREVIEW = "gpt-4-0125-preview",
  GPT_4_0314 = "gpt-4-0314",
  GPT_4_0613 = "gpt-4-0613",
  GPT_4_1106_PREVIEW = "gpt-4-1106-preview",
  GPT_4_TURBO = "gpt-4-turbo",
  GPT_4_TURBO_2024_04_09 = "gpt-4-turbo-2024-04-09",
  GPT_4_TURBO_PREVIEW = "gpt-4-turbo-preview",
  GPT_4_1 = "gpt-4.1",
  GPT_4_1_MINI = "gpt-4.1-mini",
  GPT_4_1_NANO = "gpt-4.1-nano",
  GPT_4O = "gpt-4o",
  GPT_4O_2024_05_13 = "gpt-4o-2024-05-13",
  GPT_4O_2024_08_06 = "gpt-4o-2024-08-06",
  GPT_4O_2024_11_20 = "gpt-4o-2024-11-20",
  GPT_4O_MINI = "gpt-4o-mini",
  GPT_4O_MINI_2024_07_18 = "gpt-4o-mini-2024-07-18",
  GPT_4O_TRANSCRIBE_DIARIZE = "gpt-4o-transcribe-diarize",
  GPT_5 = "gpt-5",
  GPT_5_CHAT_LATEST = "gpt-5-chat-latest",
  GPT_5_CODEX = "gpt-5-codex",
  GPT_5_MINI = "gpt-5-mini",
  GPT_5_NANO = "gpt-5-nano",
  GPT_5_PRO = "gpt-5-pro",
  GPT_5_1 = "gpt-5.1",
  GPT_5_1_CHAT_LATEST = "gpt-5.1-chat-latest",
  GPT_5_1_CODEX = "gpt-5.1-codex",
  GPT_5_1_CODEX_MAX = "gpt-5.1-codex-max",
  GPT_5_1_CODEX_MINI = "gpt-5.1-codex-mini",
  GPT_5_2 = "gpt-5.2",
  GPT_5_2_CHAT_LATEST = "gpt-5.2-chat-latest",
  GPT_5_2_CODEX = "gpt-5.2-codex",
  GPT_5_2_PRO = "gpt-5.2-pro",
  GPT_5_3_CHAT_LATEST = "gpt-5.3-chat-latest",
  GPT_5_3_CODEX = "gpt-5.3-codex",
  GPT_5_4 = "gpt-5.4",
  GPT_5_4_MINI = "gpt-5.4-mini",
  GPT_5_4_NANO = "gpt-5.4-nano",
  GPT_5_4_PRO = "gpt-5.4-pro",
  GPT_5_5 = "gpt-5.5",
  GPT_5_5_PRO = "gpt-5.5-pro",
  GPT_5_6_LUNA = "gpt-5.6-luna",
  GPT_5_6_SOL = "gpt-5.6-sol",
  GPT_5_6_TERRA = "gpt-5.6-terra",
  GPT_6_ASTRA = "gpt-6-astra",
  GPT_6_ASTRA_HEALTHCARE = "gpt-6-astra-healthcare",
  GPT_6_LUNA = "gpt-6-luna",
  GPT_6_LUNA_HEALTHCARE = "gpt-6-luna-healthcare",
  GPT_6_SOL = "gpt-6-sol",
  GPT_6_1_SOL = "gpt-6.1-sol",
  GPT_6_1_SOL_HEALTHCARE = "gpt-6.1-sol-healthcare",
  GPT_6_1_TERRA = "gpt-6.1-terra",
  GPT_6_1_TERRA_HEALTHCARE = "gpt-6.1-terra-healthcare",
  GPT_6_2_ASTRA = "gpt-6.2-astra",
  GPT_6_2_ASTRA_HEALTHCARE = "gpt-6.2-astra-healthcare",
  GPT_6_2_SOL = "gpt-6.2-sol",
  GPT_6_2_SOL_HEALTHCARE = "gpt-6.2-sol-healthcare",
  GPT_6_3_ASTRA = "gpt-6.3-astra",
  GPT_6_3_ASTRA_HEALTHCARE = "gpt-6.3-astra-healthcare",
  GPT_IMAGE_1 = "gpt-image-1",
  GPT_IMAGE_1_MINI = "gpt-image-1-mini",
  GPT_IMAGE_1_5 = "gpt-image-1.5",
  GPT_IMAGE_2 = "gpt-image-2",
  GPT_IMAGE_2_5_FLARE = "gpt-image-2.5-flare",
  GPT_IMAGE_2_5_SUNBURST = "gpt-image-2.5-sunburst",
  GPT_IMAGE_2_6_FLARE = "gpt-image-2.6-flare",
  GPT_IMAGE_2_6_SUNBURST = "gpt-image-2.6-sunburst",
  GPT_LIVE_1 = "gpt-live-1",
  GPT_LIVE_1_1 = "gpt-live-1.1",
  GPT_LIVE_1_2 = "gpt-live-1.2",
  GPT_O1 = "o1",
  GPT_O1_2024_12_17 = "o1-2024-12-17",
  GPT_O1_MINI = "o1-mini",
  GPT_O1_MINI_2024_09_12 = "o1-mini-2024-09-12",
  GPT_O1_PREVIEW = "o1-preview",
  GPT_O1_PREVIEW_2024_09_12 = "o1-preview-2024-09-12",
  GPT_O1_PRO = "o1-pro",
  GPT_O3 = "o3",
  GPT_O3_DEEP_RESEARCH = "o3-deep-research",
  GPT_O3_MINI = "o3-mini",
  GPT_O3_PRO = "o3-pro",
  GPT_O4_MINI = "o4-mini",
  GPT_O4_MINI_DEEP_RESEARCH = "o4-mini-deep-research",

  //  <----- anthropic
  CLAUDE_SONNET_3_7 = "claude-3-7-sonnet-20250219",
  CLAUDE_FABLE_5 = "claude-fable-5",
  CLAUDE_FABLE_5_1 = "claude-fable-5-1",
  CLAUDE_FABLE_5_2 = "claude-fable-5-2",
  CLAUDE_HAIKU_4_5 = "claude-haiku-4-5-20251001",
  CLAUDE_HAIKU_5_5 = "claude-haiku-5-5",
  CLAUDE_MYTHOS_5 = "claude-mythos-5",
  CLAUDE_MYTHOS_5_1 = "claude-mythos-5-1",
  CLAUDE_MYTHOS_PREVIEW = "claude-mythos-preview",
  CLAUDE_OPUS_4_1 = "claude-opus-4-1-20250805",
  CLAUDE_OPUS_4 = "claude-opus-4-20250514",
  CLAUDE_OPUS_4_5 = "claude-opus-4-5-20251101",
  CLAUDE_OPUS_4_6 = "claude-opus-4-6",
  CLAUDE_OPUS_4_6_20260205 = "claude-opus-4-6-20260205",
  CLAUDE_OPUS_4_7 = "claude-opus-4-7",
  CLAUDE_OPUS_4_7_20260416 = "claude-opus-4-7-20260416",
  CLAUDE_OPUS_4_8 = "claude-opus-4-8",
  CLAUDE_OPUS_5 = "claude-opus-5",
  CLAUDE_OPUS_5_5 = "claude-opus-5-5",
  CLAUDE_SONNET_4 = "claude-sonnet-4-20250514",
  CLAUDE_SONNET_4_5 = "claude-sonnet-4-5",
  CLAUDE_SONNET_4_5_20250929 = "claude-sonnet-4-5-20250929",
  CLAUDE_SONNET_4_6 = "claude-sonnet-4-6",
  CLAUDE_SONNET_5 = "claude-sonnet-5",
  CLAUDE_SONNET_5_5 = "claude-sonnet-5-5",
  CLAUDE_OPUS_5_6 = "claude-opus-5-6",
  CLAUDE_SONNET_5_6 = "claude-sonnet-5-6",

  //  <---- OpenRouter
  AI21_JAMBA_LARGE_1_7 = "ai21/jamba-large-1.7",
  AI21_JAMBA_MINI_1_7 = "ai21/jamba-mini-1.7",
  AION_LABS_AION_1_0 = "aion-labs/aion-1.0",
  AION_LABS_AION_1_0_MINI = "aion-labs/aion-1.0-mini",
  AION_LABS_AION_2_0 = "aion-labs/aion-2.0",
  AION_LABS_AION_3_0 = "aion-labs/aion-3.0",
  AION_LABS_AION_3_0_MINI = "aion-labs/aion-3.0-mini",
  AION_LABS_AION_3_5 = "aion-labs/aion-3.5",
  AION_LABS_AION_3_5_MINI = "aion-labs/aion-3.5-mini",
  AION_LABS_AION_RP_LLAMA_3_1_8B = "aion-labs/aion-rp-llama-3.1-8b",
  ALFREDPROS_CODELLAMA_7B_INSTRUCT_SOLIDITY = "alfredpros/codellama-7b-instruct-solidity",
  ALIBABA_TONGYI_DEEPRESEARCH_30B_A3B = "alibaba/tongyi-deepresearch-30b-a3b",
  ALIBABA_TONGYI_DEEPRESEARCH_30B_A3B_FREE = "alibaba/tongyi-deepresearch-30b-a3b:free",
  ALLENAI_MOLMO_2_8B = "allenai/molmo-2-8b",
  ALLENAI_OLMO_2_0325_32B_INSTRUCT = "allenai/olmo-2-0325-32b-instruct",
  ALLENAI_OLMO_3_32B_THINK = "allenai/olmo-3-32b-think",
  ALLENAI_OLMO_3_7B_INSTRUCT = "allenai/olmo-3-7b-instruct",
  ALLENAI_OLMO_3_7B_THINK = "allenai/olmo-3-7b-think",
  ALLENAI_OLMO_3_1_32B_INSTRUCT = "allenai/olmo-3.1-32b-instruct",
  ALLENAI_OLMO_3_1_32B_THINK = "allenai/olmo-3.1-32b-think",
  ALPINDALE_GOLIATH_120B = "alpindale/goliath-120b",
  AMAZON_ERGO_1_0 = "amazon/ergo-1.0",
  AMAZON_ERGO_1_0_BATCH = "amazon/ergo-1.0:batch",
  AMAZON_ERGO_1_0_TEE = "amazon/ergo-1.0:tee",
  AMAZON_NOVA_2_LITE_V1 = "amazon/nova-2-lite-v1",
  AMAZON_NOVA_LITE_V1 = "amazon/nova-lite-v1",
  AMAZON_NOVA_MICRO_V1 = "amazon/nova-micro-v1",
  AMAZON_NOVA_PREMIER_V1 = "amazon/nova-premier-v1",
  AMAZON_NOVA_PRO_V1 = "amazon/nova-pro-v1",
  ANTHRACITE_ORG_MAGNUM_V4_72B = "anthracite-org/magnum-v4-72b",
  ANTHROPIC_CLAUDE_3_HAIKU = "anthropic/claude-3-haiku",
  ANTHROPIC_CLAUDE_3_5_HAIKU = "anthropic/claude-3.5-haiku",
  ANTHROPIC_CLAUDE_3_5_SONNET = "anthropic/claude-3.5-sonnet",
  ANTHROPIC_CLAUDE_3_7_SONNET = "anthropic/claude-3.7-sonnet",
  ANTHROPIC_CLAUDE_3_7_SONNET_THINKING = "anthropic/claude-3.7-sonnet:thinking",
  ANTHROPIC_CLAUDE_FABLE_5 = "anthropic/claude-fable-5",
  ANTHROPIC_CLAUDE_FABLE_5_1 = "anthropic/claude-fable-5.1",
  ANTHROPIC_CLAUDE_FABLE_5_1_BATCH = "anthropic/claude-fable-5.1:batch",
  ANTHROPIC_CLAUDE_FABLE_5_2 = "anthropic/claude-fable-5.2",
  ANTHROPIC_CLAUDE_FABLE_5_2_BATCH = "anthropic/claude-fable-5.2:batch",
  ANTHROPIC_CLAUDE_FABLE_5_BATCH = "anthropic/claude-fable-5:batch",
  ANTHROPIC_CLAUDE_HAIKU_4_5 = "anthropic/claude-haiku-4.5",
  ANTHROPIC_CLAUDE_HAIKU_4_5_BATCH = "anthropic/claude-haiku-4.5:batch",
  ANTHROPIC_CLAUDE_HAIKU_5_5 = "anthropic/claude-haiku-5.5",
  ANTHROPIC_CLAUDE_HAIKU_5_5_BATCH = "anthropic/claude-haiku-5.5:batch",
  ANTHROPIC_CLAUDE_MYTHOS_5 = "anthropic/claude-mythos-5",
  ANTHROPIC_CLAUDE_MYTHOS_5_1 = "anthropic/claude-mythos-5.1",
  ANTHROPIC_CLAUDE_MYTHOS_5_2 = "anthropic/claude-mythos-5.2",
  ANTHROPIC_CLAUDE_OPUS_4 = "anthropic/claude-opus-4",
  ANTHROPIC_CLAUDE_OPUS_4_1 = "anthropic/claude-opus-4.1",
  ANTHROPIC_CLAUDE_OPUS_4_1_BATCH = "anthropic/claude-opus-4.1:batch",
  ANTHROPIC_CLAUDE_OPUS_4_5 = "anthropic/claude-opus-4.5",
  ANTHROPIC_CLAUDE_OPUS_4_5_BATCH = "anthropic/claude-opus-4.5:batch",
  ANTHROPIC_CLAUDE_OPUS_4_6 = "anthropic/claude-opus-4.6",
  ANTHROPIC_CLAUDE_OPUS_4_6_FAST = "anthropic/claude-opus-4.6-fast",
  ANTHROPIC_CLAUDE_OPUS_4_6_BATCH = "anthropic/claude-opus-4.6:batch",
  ANTHROPIC_CLAUDE_OPUS_4_7 = "anthropic/claude-opus-4.7",
  ANTHROPIC_CLAUDE_OPUS_4_7_FAST = "anthropic/claude-opus-4.7-fast",
  ANTHROPIC_CLAUDE_OPUS_4_7_BATCH = "anthropic/claude-opus-4.7:batch",
  ANTHROPIC_CLAUDE_OPUS_4_8 = "anthropic/claude-opus-4.8",
  ANTHROPIC_CLAUDE_OPUS_4_8_FAST = "anthropic/claude-opus-4.8-fast",
  ANTHROPIC_CLAUDE_OPUS_4_8_BATCH = "anthropic/claude-opus-4.8:batch",
  ANTHROPIC_CLAUDE_OPUS_5 = "anthropic/claude-opus-5",
  ANTHROPIC_CLAUDE_OPUS_5_FAST = "anthropic/claude-opus-5-fast",
  ANTHROPIC_CLAUDE_OPUS_5_5 = "anthropic/claude-opus-5.5",
  ANTHROPIC_CLAUDE_OPUS_5_5_BATCH = "anthropic/claude-opus-5.5:batch",
  ANTHROPIC_CLAUDE_OPUS_5_6 = "anthropic/claude-opus-5.6",
  ANTHROPIC_CLAUDE_OPUS_5_6_BATCH = "anthropic/claude-opus-5.6:batch",
  ANTHROPIC_CLAUDE_OPUS_5_BATCH = "anthropic/claude-opus-5:batch",
  ANTHROPIC_CLAUDE_SONNET_4 = "anthropic/claude-sonnet-4",
  ANTHROPIC_CLAUDE_SONNET_4_5 = "anthropic/claude-sonnet-4.5",
  ANTHROPIC_CLAUDE_SONNET_4_5_BATCH = "anthropic/claude-sonnet-4.5:batch",
  ANTHROPIC_CLAUDE_SONNET_4_6 = "anthropic/claude-sonnet-4.6",
  ANTHROPIC_CLAUDE_SONNET_4_6_BATCH = "anthropic/claude-sonnet-4.6:batch",
  ANTHROPIC_CLAUDE_SONNET_5 = "anthropic/claude-sonnet-5",
  ANTHROPIC_CLAUDE_SONNET_5_5 = "anthropic/claude-sonnet-5.5",
  ANTHROPIC_CLAUDE_SONNET_5_5_BATCH = "anthropic/claude-sonnet-5.5:batch",
  ANTHROPIC_CLAUDE_SONNET_5_6 = "anthropic/claude-sonnet-5.6",
  ANTHROPIC_CLAUDE_SONNET_5_6_BATCH = "anthropic/claude-sonnet-5.6:batch",
  ANTHROPIC_CLAUDE_SONNET_5_BATCH = "anthropic/claude-sonnet-5:batch",
  ARCEE_AI_AFM_4_5B = "arcee-ai/afm-4.5b",
  ARCEE_AI_CODER_LARGE = "arcee-ai/coder-large",
  ARCEE_AI_MAESTRO_REASONING = "arcee-ai/maestro-reasoning",
  ARCEE_AI_SPOTLIGHT = "arcee-ai/spotlight",
  ARCEE_AI_TRINITY_LARGE_PREVIEW = "arcee-ai/trinity-large-preview",
  ARCEE_AI_TRINITY_LARGE_PREVIEW_FREE = "arcee-ai/trinity-large-preview:free",
  ARCEE_AI_TRINITY_LARGE_THINKING = "arcee-ai/trinity-large-thinking",
  ARCEE_AI_TRINITY_LARGE_THINKING_FREE = "arcee-ai/trinity-large-thinking:free",
  ARCEE_AI_TRINITY_MINI = "arcee-ai/trinity-mini",
  ARCEE_AI_TRINITY_MINI_FREE = "arcee-ai/trinity-mini:free",
  ARCEE_AI_VIRTUOSO_LARGE = "arcee-ai/virtuoso-large",
  ARLIAI_QWQ_32B_ARLIAI_RPR_V1 = "arliai/qwq-32b-arliai-rpr-v1",
  ARLIAI_QWQ_32B_ARLIAI_RPR_V1_FREE = "arliai/qwq-32b-arliai-rpr-v1:free",
  BAIDU_COBUDDY_FREE = "baidu/cobuddy:free",
  BAIDU_ERNIE_4_5_21B_A3B = "baidu/ernie-4.5-21b-a3b",
  BAIDU_ERNIE_4_5_21B_A3B_THINKING = "baidu/ernie-4.5-21b-a3b-thinking",
  BAIDU_ERNIE_4_5_300B_A47B = "baidu/ernie-4.5-300b-a47b",
  BAIDU_ERNIE_4_5_VL_28B_A3B = "baidu/ernie-4.5-vl-28b-a3b",
  BAIDU_ERNIE_4_5_VL_424B_A47B = "baidu/ernie-4.5-vl-424b-a47b",
  BAIDU_ERNIE_5_5_FLASH_PREVIEW = "baidu/ernie-5.5-flash-preview",
  BAIDU_ERNIE_5_5_FLASH_PREVIEW_FREE = "baidu/ernie-5.5-flash-preview:free",
  BAIDU_ERNIE_LIGHT_DT_1_0_INTL = "baidu/ernie-light-dt-1.0-intl",
  BAIDU_QIANFAN_OCR_FAST = "baidu/qianfan-ocr-fast",
  BAIDU_QIANFAN_OCR_FAST_FREE = "baidu/qianfan-ocr-fast:free",
  BYTEDANCE_SEED_SEED_1_6 = "bytedance-seed/seed-1.6",
  BYTEDANCE_SEED_SEED_1_6_FLASH = "bytedance-seed/seed-1.6-flash",
  BYTEDANCE_SEED_SEED_2_1_TURBO = "bytedance-seed/seed-2-1-turbo",
  BYTEDANCE_SEED_SEED_2_0_CODE = "bytedance-seed/seed-2.0-code",
  BYTEDANCE_SEED_SEED_2_0_LITE = "bytedance-seed/seed-2.0-lite",
  BYTEDANCE_SEED_SEED_2_0_MINI = "bytedance-seed/seed-2.0-mini",
  BYTEDANCE_UI_TARS_1_5_7B = "bytedance/ui-tars-1.5-7b",
  COGNITIVECOMPUTATIONS_DOLPHIN_MISTRAL_24B_VENICE_EDITION = "cognitivecomputations/dolphin-mistral-24b-venice-edition",
  COGNITIVECOMPUTATIONS_DOLPHIN_MISTRAL_24B_VENICE_EDITION_FREE = "cognitivecomputations/dolphin-mistral-24b-venice-edition:free",
  COHERE_COMMAND_A = "cohere/command-a",
  COHERE_COMMAND_A_PLUS = "cohere/command-a-plus",
  COHERE_COMMAND_R_08_2024 = "cohere/command-r-08-2024",
  COHERE_COMMAND_R_PLUS_08_2024 = "cohere/command-r-plus-08-2024",
  COHERE_COMMAND_R7B_12_2024 = "cohere/command-r7b-12-2024",
  COHERE_NORTH_MINI_CODE_FREE = "cohere/north-mini-code:free",
  DEEPCOGITO_COGITO_V2_PREVIEW_DEEPSEEK_671B = "deepcogito/cogito-v2-preview-deepseek-671b",
  DEEPCOGITO_COGITO_V2_PREVIEW_LLAMA_109B_MOE = "deepcogito/cogito-v2-preview-llama-109b-moe",
  DEEPCOGITO_COGITO_V2_PREVIEW_LLAMA_405B = "deepcogito/cogito-v2-preview-llama-405b",
  DEEPCOGITO_COGITO_V2_PREVIEW_LLAMA_70B = "deepcogito/cogito-v2-preview-llama-70b",
  DEEPCOGITO_COGITO_V2_1_671B = "deepcogito/cogito-v2.1-671b",
  DEEPSEEK_DEEPSEEK_CHAT = "deepseek/deepseek-chat",
  DEEPSEEK_DEEPSEEK_CHAT_V3_0324 = "deepseek/deepseek-chat-v3-0324",
  DEEPSEEK_DEEPSEEK_CHAT_V3_0324_FREE = "deepseek/deepseek-chat-v3-0324:free",
  DEEPSEEK_DEEPSEEK_CHAT_V3_1 = "deepseek/deepseek-chat-v3.1",
  DEEPSEEK_DEEPSEEK_PROVER_V2 = "deepseek/deepseek-prover-v2",
  DEEPSEEK_DEEPSEEK_R1 = "deepseek/deepseek-r1",
  DEEPSEEK_DEEPSEEK_R1_0528 = "deepseek/deepseek-r1-0528",
  DEEPSEEK_DEEPSEEK_R1_0528_QWEN3_8B = "deepseek/deepseek-r1-0528-qwen3-8b",
  DEEPSEEK_DEEPSEEK_R1_0528_QWEN3_8B_FREE = "deepseek/deepseek-r1-0528-qwen3-8b:free",
  DEEPSEEK_DEEPSEEK_R1_0528_FREE = "deepseek/deepseek-r1-0528:free",
  DEEPSEEK_DEEPSEEK_R1_DISTILL_LLAMA_70B = "deepseek/deepseek-r1-distill-llama-70b",
  DEEPSEEK_DEEPSEEK_R1_DISTILL_LLAMA_70B_FREE = "deepseek/deepseek-r1-distill-llama-70b:free",
  DEEPSEEK_DEEPSEEK_R1_DISTILL_QWEN_14B = "deepseek/deepseek-r1-distill-qwen-14b",
  DEEPSEEK_DEEPSEEK_R1_DISTILL_QWEN_32B = "deepseek/deepseek-r1-distill-qwen-32b",
  DEEPSEEK_DEEPSEEK_R1_FREE = "deepseek/deepseek-r1:free",
  DEEPSEEK_DEEPSEEK_V3_1_TERMINUS = "deepseek/deepseek-v3.1-terminus",
  DEEPSEEK_DEEPSEEK_V3_1_TERMINUS_EXACTO = "deepseek/deepseek-v3.1-terminus:exacto",
  DEEPSEEK_DEEPSEEK_V3_2 = "deepseek/deepseek-v3.2",
  DEEPSEEK_DEEPSEEK_V3_2_EXP = "deepseek/deepseek-v3.2-exp",
  DEEPSEEK_DEEPSEEK_V3_2_SPECIALE = "deepseek/deepseek-v3.2-speciale",
  DEEPSEEK_DEEPSEEK_V4_FLASH = "deepseek/deepseek-v4-flash",
  DEEPSEEK_DEEPSEEK_V4_FLASH_0731 = "deepseek/deepseek-v4-flash-0731",
  DEEPSEEK_DEEPSEEK_V4_FLASH_0731_BATCH = "deepseek/deepseek-v4-flash-0731:batch",
  DEEPSEEK_DEEPSEEK_V4_FLASH_0731_FREE = "deepseek/deepseek-v4-flash-0731:free",
  DEEPSEEK_DEEPSEEK_V4_FLASH_VISION_EXP = "deepseek/deepseek-v4-flash-vision-exp",
  DEEPSEEK_DEEPSEEK_V4_FLASH_VISION_EXP_BATCH = "deepseek/deepseek-v4-flash-vision-exp:batch",
  DEEPSEEK_DEEPSEEK_V4_FLASH_FREE = "deepseek/deepseek-v4-flash:free",
  DEEPSEEK_DEEPSEEK_V4_PRO = "deepseek/deepseek-v4-pro",
  DEEPSEEK_DEEPSEEK_V4_PRO_0813 = "deepseek/deepseek-v4-pro-0813",
  DEEPSEEK_DEEPSEEK_V4_PRO_0813_BATCH = "deepseek/deepseek-v4-pro-0813:batch",
  DEEPSEEK_DEEPSEEK_V4_1_FLASH = "deepseek/deepseek-v4.1-flash",
  DEEPSEEK_DEEPSEEK_V4_1_FLASH_1017 = "deepseek/deepseek-v4.1-flash-1017",
  DEEPSEEK_DEEPSEEK_V4_1_FLASH_1017_BATCH = "deepseek/deepseek-v4.1-flash-1017:batch",
  DEEPSEEK_DEEPSEEK_V4_1_FLASH_1017_TEE = "deepseek/deepseek-v4.1-flash-1017:tee",
  DEEPSEEK_DEEPSEEK_V4_1_FLASH_1214 = "deepseek/deepseek-v4.1-flash-1214",
  DEEPSEEK_DEEPSEEK_V4_1_FLASH_1214_BATCH = "deepseek/deepseek-v4.1-flash-1214:batch",
  DEEPSEEK_DEEPSEEK_V4_1_FLASH_1214_TEE = "deepseek/deepseek-v4.1-flash-1214:tee",
  DEEPSEEK_DEEPSEEK_V4_1_FLASH_BATCH = "deepseek/deepseek-v4.1-flash:batch",
  DOTS_STUDIO_DOTS_3_NOTE_PREVIEW_FREE = "dots-studio/dots-3-note-preview:free",
  ELEUTHERAI_LLEMMA_7B = "eleutherai/llemma_7b",
  ELORIAN_GLIMPSE = "elorian/glimpse",
  ESSENTIALAI_RNJ_1_INSTRUCT = "essentialai/rnj-1-instruct",
  FIREWORKS_EMBER_1 = "fireworks/ember-1",
  GOOGLE_GEMINI_2_0_FLASH_001 = "google/gemini-2.0-flash-001",
  GOOGLE_GEMINI_2_0_FLASH_EXP_FREE = "google/gemini-2.0-flash-exp:free",
  GOOGLE_GEMINI_2_0_FLASH_LITE_001 = "google/gemini-2.0-flash-lite-001",
  GOOGLE_GEMINI_2_5_FLASH = "google/gemini-2.5-flash",
  GOOGLE_GEMINI_2_5_FLASH_IMAGE = "google/gemini-2.5-flash-image",
  GOOGLE_GEMINI_2_5_FLASH_IMAGE_PREVIEW = "google/gemini-2.5-flash-image-preview",
  GOOGLE_GEMINI_2_5_FLASH_LITE = "google/gemini-2.5-flash-lite",
  GOOGLE_GEMINI_2_5_FLASH_LITE_PREVIEW_09_2025 = "google/gemini-2.5-flash-lite-preview-09-2025",
  GOOGLE_GEMINI_2_5_FLASH_LITE_BATCH = "google/gemini-2.5-flash-lite:batch",
  GOOGLE_GEMINI_2_5_FLASH_PREVIEW_09_2025 = "google/gemini-2.5-flash-preview-09-2025",
  GOOGLE_GEMINI_2_5_FLASH_BATCH = "google/gemini-2.5-flash:batch",
  GOOGLE_GEMINI_2_5_PRO = "google/gemini-2.5-pro",
  GOOGLE_GEMINI_2_5_PRO_PREVIEW = "google/gemini-2.5-pro-preview",
  GOOGLE_GEMINI_2_5_PRO_PREVIEW_05_06 = "google/gemini-2.5-pro-preview-05-06",
  GOOGLE_GEMINI_2_5_PRO_BATCH = "google/gemini-2.5-pro:batch",
  GOOGLE_GEMINI_3_FLASH_PREVIEW = "google/gemini-3-flash-preview",
  GOOGLE_GEMINI_3_FLASH_PREVIEW_BATCH = "google/gemini-3-flash-preview:batch",
  GOOGLE_GEMINI_3_PRO_IMAGE = "google/gemini-3-pro-image",
  GOOGLE_GEMINI_3_PRO_IMAGE_PREVIEW = "google/gemini-3-pro-image-preview",
  GOOGLE_GEMINI_3_PRO_PREVIEW = "google/gemini-3-pro-preview",
  GOOGLE_GEMINI_3_1_FLASH_IMAGE = "google/gemini-3.1-flash-image",
  GOOGLE_GEMINI_3_1_FLASH_IMAGE_PREVIEW = "google/gemini-3.1-flash-image-preview",
  GOOGLE_GEMINI_3_1_FLASH_LITE = "google/gemini-3.1-flash-lite",
  GOOGLE_GEMINI_3_1_FLASH_LITE_IMAGE = "google/gemini-3.1-flash-lite-image",
  GOOGLE_GEMINI_3_1_FLASH_LITE_IMAGE_BATCH = "google/gemini-3.1-flash-lite-image:batch",
  GOOGLE_GEMINI_3_1_FLASH_LITE_PREVIEW = "google/gemini-3.1-flash-lite-preview",
  GOOGLE_GEMINI_3_1_FLASH_LITE_BATCH = "google/gemini-3.1-flash-lite:batch",
  GOOGLE_GEMINI_3_1_PRO_PREVIEW = "google/gemini-3.1-pro-preview",
  GOOGLE_GEMINI_3_1_PRO_PREVIEW_CUSTOMTOOLS = "google/gemini-3.1-pro-preview-customtools",
  GOOGLE_GEMINI_3_1_PRO_PREVIEW_BATCH = "google/gemini-3.1-pro-preview:batch",
  GOOGLE_GEMINI_3_5_FLASH = "google/gemini-3.5-flash",
  GOOGLE_GEMINI_3_5_FLASH_LITE = "google/gemini-3.5-flash-lite",
  GOOGLE_GEMINI_3_5_FLASH_LITE_BATCH = "google/gemini-3.5-flash-lite:batch",
  GOOGLE_GEMINI_3_5_FLASH_BATCH = "google/gemini-3.5-flash:batch",
  GOOGLE_GEMINI_3_6_FLASH = "google/gemini-3.6-flash",
  GOOGLE_GEMINI_3_6_FLASH_BATCH = "google/gemini-3.6-flash:batch",
  GOOGLE_GEMINI_3_7_FLASH = "google/gemini-3.7-flash",
  GOOGLE_GEMINI_3_7_FLASH_BATCH = "google/gemini-3.7-flash:batch",
  GOOGLE_GEMINI_3_8_FLASH = "google/gemini-3.8-flash",
  GOOGLE_GEMINI_3_8_FLASH_BATCH = "google/gemini-3.8-flash:batch",
  GOOGLE_GEMINI_4_ARGON = "google/gemini-4-argon",
  GOOGLE_GEMINI_4_ARGON_BATCH = "google/gemini-4-argon:batch",
  GOOGLE_GEMINI_4_CARBON = "google/gemini-4-carbon",
  GOOGLE_GEMINI_4_CARBON_BATCH = "google/gemini-4-carbon:batch",
  GOOGLE_GEMINI_4_HYDROGEN = "google/gemini-4-hydrogen",
  GOOGLE_GEMINI_4_HYDROGEN_BATCH = "google/gemini-4-hydrogen:batch",
  GOOGLE_GEMINI_4_NEON = "google/gemini-4-neon",
  GOOGLE_GEMINI_4_NEON_BATCH = "google/gemini-4-neon:batch",
  GOOGLE_GEMINI_HELIUM = "google/gemini-helium",
  GOOGLE_GEMINI_HELIUM_BATCH = "google/gemini-helium:batch",
  GOOGLE_GEMINI_NANO_BANANA_2_1 = "google/gemini-nano-banana-2.1",
  GOOGLE_GEMINI_NANO_BANANA_2_1_BATCH = "google/gemini-nano-banana-2.1:batch",
  GOOGLE_GEMINI_NANO_BANANA_3 = "google/gemini-nano-banana-3",
  GOOGLE_GEMINI_NANO_BANANA_3_BATCH = "google/gemini-nano-banana-3:batch",
  GOOGLE_GEMINI_OMNI_1_1_FLASH = "google/gemini-omni-1.1-flash",
  GOOGLE_GEMINI_OMNI_1_2_FLASH = "google/gemini-omni-1.2-flash",
  GOOGLE_GEMMA_2_27B_IT = "google/gemma-2-27b-it",
  GOOGLE_GEMMA_2_9B_IT = "google/gemma-2-9b-it",
  GOOGLE_GEMMA_3_12B_IT = "google/gemma-3-12b-it",
  GOOGLE_GEMMA_3_12B_IT_FREE = "google/gemma-3-12b-it:free",
  GOOGLE_GEMMA_3_27B_IT = "google/gemma-3-27b-it",
  GOOGLE_GEMMA_3_27B_IT_FREE = "google/gemma-3-27b-it:free",
  GOOGLE_GEMMA_3_4B_IT = "google/gemma-3-4b-it",
  GOOGLE_GEMMA_3_4B_IT_FREE = "google/gemma-3-4b-it:free",
  GOOGLE_GEMMA_3N_E2B_IT_FREE = "google/gemma-3n-e2b-it:free",
  GOOGLE_GEMMA_3N_E4B_IT = "google/gemma-3n-e4b-it",
  GOOGLE_GEMMA_3N_E4B_IT_FREE = "google/gemma-3n-e4b-it:free",
  GOOGLE_GEMMA_4_26B_A4B_IT = "google/gemma-4-26b-a4b-it",
  GOOGLE_GEMMA_4_26B_A4B_IT_FREE = "google/gemma-4-26b-a4b-it:free",
  GOOGLE_GEMMA_4_26B_A4B_IT_TEE = "google/gemma-4-26b-a4b-it:tee",
  GOOGLE_GEMMA_4_31B_IT = "google/gemma-4-31b-it",
  GOOGLE_GEMMA_4_31B_IT_BATCH = "google/gemma-4-31b-it:batch",
  GOOGLE_GEMMA_4_31B_IT_FREE = "google/gemma-4-31b-it:free",
  GOOGLE_GEMMA_4_31B_IT_TEE = "google/gemma-4-31b-it:tee",
  GOOGLE_LYRIA_3_CLIP_PREVIEW = "google/lyria-3-clip-preview",
  GOOGLE_LYRIA_3_PRO_PREVIEW = "google/lyria-3-pro-preview",
  GOOGLE_LYRIA_4 = "google/lyria-4",
  GRYPHE_MYTHOMAX_L2_13B = "gryphe/mythomax-l2-13b",
  IBM_GRANITE_GRANITE_4_0_H_MICRO = "ibm-granite/granite-4.0-h-micro",
  IBM_GRANITE_GRANITE_4_1_8B = "ibm-granite/granite-4.1-8b",
  IBM_GRANITE_GRANITE_4_2_8B = "ibm-granite/granite-4.2-8b",
  INCEPTION_MERCURY = "inception/mercury",
  INCEPTION_MERCURY_2 = "inception/mercury-2",
  INCEPTION_MERCURY_2_5 = "inception/mercury-2.5",
  INCEPTION_MERCURY_2_5_PREVIEW = "inception/mercury-2.5-preview",
  INCEPTION_MERCURY_3 = "inception/mercury-3",
  INCEPTION_MERCURY_CODER = "inception/mercury-coder",
  INCLUSIONAI_LING_2_6_1T = "inclusionai/ling-2.6-1t",
  INCLUSIONAI_LING_2_6_1T_FREE = "inclusionai/ling-2.6-1t:free",
  INCLUSIONAI_LING_2_6_FLASH = "inclusionai/ling-2.6-flash",
  INCLUSIONAI_LING_2_6_FLASH_FREE = "inclusionai/ling-2.6-flash:free",
  INCLUSIONAI_LING_3_0_FLASH = "inclusionai/ling-3.0-flash",
  INCLUSIONAI_LING_3_0_FLASH_FIN = "inclusionai/ling-3.0-flash-fin",
  INCLUSIONAI_LING_3_0_FLASH_FIN_FREE = "inclusionai/ling-3.0-flash-fin:free",
  INCLUSIONAI_LING_3_0_FLASH_SANTE_FREE = "inclusionai/ling-3.0-flash-sante:free",
  INCLUSIONAI_LING_3_0_FLASH_VL = "inclusionai/ling-3.0-flash-vl",
  INCLUSIONAI_LING_3_0_FLASH_VL_FREE = "inclusionai/ling-3.0-flash-vl:free",
  INCLUSIONAI_LING_3_0_FLASH_FREE = "inclusionai/ling-3.0-flash:free",
  INCLUSIONAI_LING_3_0_TINY = "inclusionai/ling-3.0-tiny",
  INCLUSIONAI_LING_3_0_TINY_FREE = "inclusionai/ling-3.0-tiny:free",
  INCLUSIONAI_LING_3_1_FLASH = "inclusionai/ling-3.1-flash",
  INCLUSIONAI_LING_3_2_AIR = "inclusionai/ling-3.2-air",
  INCLUSIONAI_LING_3_2_FLASH = "inclusionai/ling-3.2-flash",
  INCLUSIONAI_LING_3_2_FLASH_FREE = "inclusionai/ling-3.2-flash:free",
  INCLUSIONAI_LINGSANTE_3_1_AIR_VL = "inclusionai/lingsante-3.1-air-vl",
  INCLUSIONAI_RING_2_6_1T = "inclusionai/ring-2.6-1t",
  INCLUSIONAI_RING_2_6_1T_FREE = "inclusionai/ring-2.6-1t:free",
  INFERENCE_NET_SCHEMATRON_V2_SMALL = "inference-net/schematron-v2-small",
  INFERENCE_NET_SCHEMATRON_V2_TURBO = "inference-net/schematron-v2-turbo",
  INFLECTION_INFLECTION_3_PI = "inflection/inflection-3-pi",
  INFLECTION_INFLECTION_3_PRODUCTIVITY = "inflection/inflection-3-productivity",
  JUICE_JUICE_1 = "juice/juice-1",
  KT_MIDM_K_3_0_PRO = "kt/midm-k-3.0-pro",
  KWAIPILOT_KAT_CODER_AIR_V2_5 = "kwaipilot/kat-coder-air-v2.5",
  KWAIPILOT_KAT_CODER_PRO = "kwaipilot/kat-coder-pro",
  KWAIPILOT_KAT_CODER_PRO_V2 = "kwaipilot/kat-coder-pro-v2",
  KWAIPILOT_KAT_CODER_PRO_V2_5 = "kwaipilot/kat-coder-pro-v2.5",
  KWAIPILOT_KAT_CODER_PRO_FREE = "kwaipilot/kat-coder-pro:free",
  LIQUID_LFM_2_24B_A2B = "liquid/lfm-2-24b-a2b",
  LIQUID_LFM_2_2_6B = "liquid/lfm-2.2-6b",
  LIQUID_LFM_2_5_1_2B_INSTRUCT_FREE = "liquid/lfm-2.5-1.2b-instruct:free",
  LIQUID_LFM_2_5_1_2B_THINKING_FREE = "liquid/lfm-2.5-1.2b-thinking:free",
  LIQUID_LFM_2_5_2_6B = "liquid/lfm-2.5-2.6b",
  LIQUID_LFM_2_5_2_6B_FREE = "liquid/lfm-2.5-2.6b:free",
  LIQUID_LFM_2_5_24B_A2B = "liquid/lfm-2.5-24b-a2b",
  LIQUID_LFM_3_1_7B = "liquid/lfm-3-1.7b",
  LIQUID_LFM_3_1_7B_FREE = "liquid/lfm-3-1.7b:free",
  LIQUID_LFM2_8B_A1B = "liquid/lfm2-8b-a1b",
  MANCER_WEAVER = "mancer/weaver",
  MEITUAN_LONGCAT_2_0 = "meituan/longcat-2.0",
  MEITUAN_LONGCAT_FLASH_CHAT = "meituan/longcat-flash-chat",
  MEITUAN_LONGCAT_FLASH_CHAT_FREE = "meituan/longcat-flash-chat:free",
  META_LLAMA_LLAMA_3_70B_INSTRUCT = "meta-llama/llama-3-70b-instruct",
  META_LLAMA_LLAMA_3_8B_INSTRUCT = "meta-llama/llama-3-8b-instruct",
  META_LLAMA_LLAMA_3_1_405B = "meta-llama/llama-3.1-405b",
  META_LLAMA_LLAMA_3_1_405B_INSTRUCT = "meta-llama/llama-3.1-405b-instruct",
  META_LLAMA_LLAMA_3_1_70B_INSTRUCT = "meta-llama/llama-3.1-70b-instruct",
  META_LLAMA_LLAMA_3_1_8B_INSTRUCT = "meta-llama/llama-3.1-8b-instruct",
  META_LLAMA_LLAMA_3_2_11B_VISION_INSTRUCT = "meta-llama/llama-3.2-11b-vision-instruct",
  META_LLAMA_LLAMA_3_2_1B_INSTRUCT = "meta-llama/llama-3.2-1b-instruct",
  META_LLAMA_LLAMA_3_2_3B_INSTRUCT = "meta-llama/llama-3.2-3b-instruct",
  META_LLAMA_LLAMA_3_2_3B_INSTRUCT_FREE = "meta-llama/llama-3.2-3b-instruct:free",
  META_LLAMA_LLAMA_3_2_90B_VISION_INSTRUCT = "meta-llama/llama-3.2-90b-vision-instruct",
  META_LLAMA_LLAMA_3_3_70B_INSTRUCT = "meta-llama/llama-3.3-70b-instruct",
  META_LLAMA_LLAMA_3_3_70B_INSTRUCT_FREE = "meta-llama/llama-3.3-70b-instruct:free",
  META_LLAMA_LLAMA_4_MAVERICK = "meta-llama/llama-4-maverick",
  META_LLAMA_LLAMA_4_SCOUT = "meta-llama/llama-4-scout",
  META_LLAMA_LLAMA_GUARD_2_8B = "meta-llama/llama-guard-2-8b",
  META_LLAMA_LLAMA_GUARD_3_8B = "meta-llama/llama-guard-3-8b",
  META_LLAMA_LLAMA_GUARD_4_12B = "meta-llama/llama-guard-4-12b",
  META_LLAMA_LLAMA_GUARD_4_12B_FREE = "meta-llama/llama-guard-4-12b:free",
  META_MUSE_EMBER = "meta/muse-ember",
  META_MUSE_EMBER_1_1 = "meta/muse-ember-1.1",
  META_MUSE_EMBER_1_1_FREE = "meta/muse-ember-1.1:free",
  META_MUSE_GLIMMER_1_5 = "meta/muse-glimmer-1.5",
  META_MUSE_GLIMMER_30B = "meta/muse-glimmer-30b",
  META_MUSE_GLIMMER_30B_BATCH = "meta/muse-glimmer-30b:batch",
  META_MUSE_SPARK_1_1 = "meta/muse-spark-1.1",
  META_MUSE_SPARK_1_2 = "meta/muse-spark-1.2",
  META_MUSE_SPARK_1_2_CONTRIBUTOR = "meta/muse-spark-1.2-contributor",
  META_MUSE_SPARK_1_3 = "meta/muse-spark-1.3",
  META_MUSE_SPARK_1_3_CONTRIBUTOR = "meta/muse-spark-1.3-contributor",
  META_MUSE_SPARK_OPEN = "meta/muse-spark-open",
  META_MUSE_WONDER = "meta/muse-wonder",
  MICROSOFT_MAI_DS_R1 = "microsoft/mai-ds-r1",
  MICROSOFT_MAI_DS_R1_FREE = "microsoft/mai-ds-r1:free",
  MICROSOFT_PHI_3_MEDIUM_128K_INSTRUCT = "microsoft/phi-3-medium-128k-instruct",
  MICROSOFT_PHI_3_MINI_128K_INSTRUCT = "microsoft/phi-3-mini-128k-instruct",
  MICROSOFT_PHI_3_5_MINI_128K_INSTRUCT = "microsoft/phi-3.5-mini-128k-instruct",
  MICROSOFT_PHI_4 = "microsoft/phi-4",
  MICROSOFT_PHI_4_MINI_INSTRUCT = "microsoft/phi-4-mini-instruct",
  MICROSOFT_PHI_4_MULTIMODAL_INSTRUCT = "microsoft/phi-4-multimodal-instruct",
  MICROSOFT_PHI_4_REASONING_PLUS = "microsoft/phi-4-reasoning-plus",
  MICROSOFT_WIZARDLM_2_8X22B = "microsoft/wizardlm-2-8x22b",
  MINIMAX_MINIMAX_01 = "minimax/minimax-01",
  MINIMAX_MINIMAX_M1 = "minimax/minimax-m1",
  MINIMAX_MINIMAX_M2 = "minimax/minimax-m2",
  MINIMAX_MINIMAX_M2_HER = "minimax/minimax-m2-her",
  MINIMAX_MINIMAX_M2_1 = "minimax/minimax-m2.1",
  MINIMAX_MINIMAX_M2_5 = "minimax/minimax-m2.5",
  MINIMAX_MINIMAX_M2_5_FREE = "minimax/minimax-m2.5:free",
  MINIMAX_MINIMAX_M2_7 = "minimax/minimax-m2.7",
  MINIMAX_MINIMAX_M2_7_FREE = "minimax/minimax-m2.7:free",
  MINIMAX_MINIMAX_M3 = "minimax/minimax-m3",
  MINIMAX_MINIMAX_M3_1_FLASH = "minimax/minimax-m3.1-flash",
  MINIMAX_MINIMAX_M3_BATCH = "minimax/minimax-m3:batch",
  MINIMAX_MINIMAX_M3_FREE = "minimax/minimax-m3:free",
  MINIMAX_MINIMAX_M4 = "minimax/minimax-m4",
  MISTRALAI_CODESTRAL_2501 = "mistralai/codestral-2501",
  MISTRALAI_CODESTRAL_2508 = "mistralai/codestral-2508",
  MISTRALAI_CODESTRAL_2508_BATCH = "mistralai/codestral-2508:batch",
  MISTRALAI_DEVSTRAL_2512 = "mistralai/devstral-2512",
  MISTRALAI_DEVSTRAL_MEDIUM = "mistralai/devstral-medium",
  MISTRALAI_DEVSTRAL_SMALL = "mistralai/devstral-small",
  MISTRALAI_DEVSTRAL_SMALL_2505 = "mistralai/devstral-small-2505",
  MISTRALAI_MAGISTRAL_MEDIUM_2506 = "mistralai/magistral-medium-2506",
  MISTRALAI_MAGISTRAL_MEDIUM_2506_THINKING = "mistralai/magistral-medium-2506:thinking",
  MISTRALAI_MAGISTRAL_SMALL_2506 = "mistralai/magistral-small-2506",
  MISTRALAI_MINISTRAL_14B_2512 = "mistralai/ministral-14b-2512",
  MISTRALAI_MINISTRAL_3B = "mistralai/ministral-3b",
  MISTRALAI_MINISTRAL_3B_2512 = "mistralai/ministral-3b-2512",
  MISTRALAI_MINISTRAL_8B = "mistralai/ministral-8b",
  MISTRALAI_MINISTRAL_8B_2512 = "mistralai/ministral-8b-2512",
  MISTRALAI_MINISTRAL_8B_2512_BATCH = "mistralai/ministral-8b-2512:batch",
  MISTRALAI_MISTRAL_5_FLASH = "mistralai/mistral-5-flash",
  MISTRALAI_MISTRAL_5_NANO = "mistralai/mistral-5-nano",
  MISTRALAI_MISTRAL_7B_INSTRUCT = "mistralai/mistral-7b-instruct",
  MISTRALAI_MISTRAL_7B_INSTRUCT_V0_1 = "mistralai/mistral-7b-instruct-v0.1",
  MISTRALAI_MISTRAL_7B_INSTRUCT_V0_2 = "mistralai/mistral-7b-instruct-v0.2",
  MISTRALAI_MISTRAL_7B_INSTRUCT_V0_3 = "mistralai/mistral-7b-instruct-v0.3",
  MISTRALAI_MISTRAL_7B_INSTRUCT_FREE = "mistralai/mistral-7b-instruct:free",
  MISTRALAI_MISTRAL_LARGE = "mistralai/mistral-large",
  MISTRALAI_MISTRAL_LARGE_2407 = "mistralai/mistral-large-2407",
  MISTRALAI_MISTRAL_LARGE_2411 = "mistralai/mistral-large-2411",
  MISTRALAI_MISTRAL_LARGE_2512 = "mistralai/mistral-large-2512",
  MISTRALAI_MISTRAL_LARGE_2512_BATCH = "mistralai/mistral-large-2512:batch",
  MISTRALAI_MISTRAL_LARGE_4_0 = "mistralai/mistral-large-4-0",
  MISTRALAI_MISTRAL_MEDIUM_3 = "mistralai/mistral-medium-3",
  MISTRALAI_MISTRAL_MEDIUM_3_5 = "mistralai/mistral-medium-3-5",
  MISTRALAI_MISTRAL_MEDIUM_3_5_BATCH = "mistralai/mistral-medium-3-5:batch",
  MISTRALAI_MISTRAL_MEDIUM_3_1 = "mistralai/mistral-medium-3.1",
  MISTRALAI_MISTRAL_MEDIUM_3_1_BATCH = "mistralai/mistral-medium-3.1:batch",
  MISTRALAI_MISTRAL_NEMO = "mistralai/mistral-nemo",
  MISTRALAI_MISTRAL_NEMO_FREE = "mistralai/mistral-nemo:free",
  MISTRALAI_MISTRAL_SABA = "mistralai/mistral-saba",
  MISTRALAI_MISTRAL_SMALL = "mistralai/mistral-small",
  MISTRALAI_MISTRAL_SMALL_24B_INSTRUCT_2501 = "mistralai/mistral-small-24b-instruct-2501",
  MISTRALAI_MISTRAL_SMALL_24B_INSTRUCT_2501_FREE = "mistralai/mistral-small-24b-instruct-2501:free",
  MISTRALAI_MISTRAL_SMALL_2603 = "mistralai/mistral-small-2603",
  MISTRALAI_MISTRAL_SMALL_2603_BATCH = "mistralai/mistral-small-2603:batch",
  MISTRALAI_MISTRAL_SMALL_3_1_24B_INSTRUCT = "mistralai/mistral-small-3.1-24b-instruct",
  MISTRALAI_MISTRAL_SMALL_3_1_24B_INSTRUCT_FREE = "mistralai/mistral-small-3.1-24b-instruct:free",
  MISTRALAI_MISTRAL_SMALL_3_2_24B_INSTRUCT = "mistralai/mistral-small-3.2-24b-instruct",
  MISTRALAI_MISTRAL_SMALL_3_2_24B_INSTRUCT_FREE = "mistralai/mistral-small-3.2-24b-instruct:free",
  MISTRALAI_MISTRAL_SMALL_CREATIVE = "mistralai/mistral-small-creative",
  MISTRALAI_MISTRAL_TINY = "mistralai/mistral-tiny",
  MISTRALAI_MIXTRAL_8X22B_INSTRUCT = "mistralai/mixtral-8x22b-instruct",
  MISTRALAI_MIXTRAL_8X7B_INSTRUCT = "mistralai/mixtral-8x7b-instruct",
  MISTRALAI_PIXTRAL_12B = "mistralai/pixtral-12b",
  MISTRALAI_PIXTRAL_LARGE_2411 = "mistralai/pixtral-large-2411",
  MISTRALAI_PIXTRAL_LARGE_2502 = "mistralai/pixtral-large-2502",
  MISTRALAI_VOXTRAL_SMALL_24B_2507 = "mistralai/voxtral-small-24b-2507",
  MOONDREAM_MOONDREAM3_PREVIEW = "moondream/moondream3-preview",
  MOONDREAM_MOONDREAM3_1_9B_A2B = "moondream/moondream3.1-9b-a2b",
  MOONSHOTAI_KIMI_DEV_72B = "moonshotai/kimi-dev-72b",
  MOONSHOTAI_KIMI_K2 = "moonshotai/kimi-k2",
  MOONSHOTAI_KIMI_K2_0905 = "moonshotai/kimi-k2-0905",
  MOONSHOTAI_KIMI_K2_0905_EXACTO = "moonshotai/kimi-k2-0905:exacto",
  MOONSHOTAI_KIMI_K2_THINKING = "moonshotai/kimi-k2-thinking",
  MOONSHOTAI_KIMI_K2_5 = "moonshotai/kimi-k2.5",
  MOONSHOTAI_KIMI_K2_6 = "moonshotai/kimi-k2.6",
  MOONSHOTAI_KIMI_K2_6_FREE = "moonshotai/kimi-k2.6:free",
  MOONSHOTAI_KIMI_K2_7_CODE = "moonshotai/kimi-k2.7-code",
  MOONSHOTAI_KIMI_K2_7_CODE_BATCH = "moonshotai/kimi-k2.7-code:batch",
  MOONSHOTAI_KIMI_K2_FREE = "moonshotai/kimi-k2:free",
  MOONSHOTAI_KIMI_K3 = "moonshotai/kimi-k3",
  MOONSHOTAI_KIMI_K3_1_PRO = "moonshotai/kimi-k3.1-pro",
  MOONSHOTAI_KIMI_K3_1_PRO_BATCH = "moonshotai/kimi-k3.1-pro:batch",
  MOONSHOTAI_KIMI_K3_1_PRO_TEE = "moonshotai/kimi-k3.1-pro:tee",
  MOONSHOTAI_KIMI_K3_BATCH = "moonshotai/kimi-k3:batch",
  MOONSHOTAI_KIMI_K3_TEE = "moonshotai/kimi-k3:tee",
  MOONSHOTAI_KIMI_LINEAR_48B_A3B_INSTRUCT = "moonshotai/kimi-linear-48b-a3b-instruct",
  MORPH_MORPH_V3_FAST = "morph/morph-v3-fast",
  MORPH_MORPH_V3_FAST_BATCH = "morph/morph-v3-fast:batch",
  MORPH_MORPH_V3_LARGE = "morph/morph-v3-large",
  MORPH_MORPH_V3_LARGE_BATCH = "morph/morph-v3-large:batch",
  MOTIF_TECHNOLOGIES_MOTIF_3 = "motif-technologies/motif-3",
  NEVERSLEEP_LLAMA_3_1_LUMIMAID_8B = "neversleep/llama-3.1-lumimaid-8b",
  NEVERSLEEP_NOROMAID_20B = "neversleep/noromaid-20b",
  NEX_AGI_DEEPSEEK_V3_1_NEX_N1 = "nex-agi/deepseek-v3.1-nex-n1",
  NEX_AGI_NEX_IC = "nex-agi/nex-ic",
  NEX_AGI_NEX_N2_MINI = "nex-agi/nex-n2-mini",
  NEX_AGI_NEX_N2_PRO = "nex-agi/nex-n2-pro",
  NEX_AGI_NEX_N2_PRO_FREE = "nex-agi/nex-n2-pro:free",
  NEX_AGI_NEX_N2_5_MINI = "nex-agi/nex-n2.5-mini",
  NEX_AGI_NEX_N2_5_MINI_FREE = "nex-agi/nex-n2.5-mini:free",
  NEX_AGI_NEX_N2_5_PRO = "nex-agi/nex-n2.5-pro",
  NEX_AGI_NEX_N2_5_PRO_FREE = "nex-agi/nex-n2.5-pro:free",
  NEX_AGI_NEX_N2_6 = "nex-agi/nex-n2.6",
  NOUSRESEARCH_DEEPHERMES_3_MISTRAL_24B_PREVIEW = "nousresearch/deephermes-3-mistral-24b-preview",
  NOUSRESEARCH_HERMES_2_PRO_LLAMA_3_8B = "nousresearch/hermes-2-pro-llama-3-8b",
  NOUSRESEARCH_HERMES_3_LLAMA_3_1_405B = "nousresearch/hermes-3-llama-3.1-405b",
  NOUSRESEARCH_HERMES_3_LLAMA_3_1_405B_FREE = "nousresearch/hermes-3-llama-3.1-405b:free",
  NOUSRESEARCH_HERMES_3_LLAMA_3_1_70B = "nousresearch/hermes-3-llama-3.1-70b",
  NOUSRESEARCH_HERMES_4_405B = "nousresearch/hermes-4-405b",
  NOUSRESEARCH_HERMES_4_70B = "nousresearch/hermes-4-70b",
  NVIDIA_LLAMA_3_1_NEMOTRON_70B_INSTRUCT = "nvidia/llama-3.1-nemotron-70b-instruct",
  NVIDIA_LLAMA_3_1_NEMOTRON_ULTRA_253B_V1 = "nvidia/llama-3.1-nemotron-ultra-253b-v1",
  NVIDIA_LLAMA_3_3_NEMOTRON_SUPER_49B_V1_5 = "nvidia/llama-3.3-nemotron-super-49b-v1.5",
  NVIDIA_NEMOTRON_3_NANO_30B_A3B = "nvidia/nemotron-3-nano-30b-a3b",
  NVIDIA_NEMOTRON_3_NANO_30B_A3B_FREE = "nvidia/nemotron-3-nano-30b-a3b:free",
  NVIDIA_NEMOTRON_3_NANO_OMNI_30B_A3B_REASONING_FREE = "nvidia/nemotron-3-nano-omni-30b-a3b-reasoning:free",
  NVIDIA_NEMOTRON_3_SUPER_120B_A12B = "nvidia/nemotron-3-super-120b-a12b",
  NVIDIA_NEMOTRON_3_SUPER_120B_A12B_FREE = "nvidia/nemotron-3-super-120b-a12b:free",
  NVIDIA_NEMOTRON_3_ULTRA_550B_A55B = "nvidia/nemotron-3-ultra-550b-a55b",
  NVIDIA_NEMOTRON_3_ULTRA_550B_A55B_BATCH = "nvidia/nemotron-3-ultra-550b-a55b:batch",
  NVIDIA_NEMOTRON_3_ULTRA_550B_A55B_FREE = "nvidia/nemotron-3-ultra-550b-a55b:free",
  NVIDIA_NEMOTRON_3_5_CONTENT_SAFETY = "nvidia/nemotron-3.5-content-safety",
  NVIDIA_NEMOTRON_3_5_CONTENT_SAFETY_FREE = "nvidia/nemotron-3.5-content-safety:free",
  NVIDIA_NEMOTRON_3_5_LIGHTNING = "nvidia/nemotron-3.5-lightning",
  NVIDIA_NEMOTRON_3_5_LIGHTNING_FREE = "nvidia/nemotron-3.5-lightning:free",
  NVIDIA_NEMOTRON_3_5_SUPER_VL = "nvidia/nemotron-3.5-super-vl",
  NVIDIA_NEMOTRON_3_5_SUPER_VL_FREE = "nvidia/nemotron-3.5-super-vl:free",
  NVIDIA_NEMOTRON_NANO_12B_V2_VL = "nvidia/nemotron-nano-12b-v2-vl",
  NVIDIA_NEMOTRON_NANO_12B_V2_VL_FREE = "nvidia/nemotron-nano-12b-v2-vl:free",
  NVIDIA_NEMOTRON_NANO_9B_V2 = "nvidia/nemotron-nano-9b-v2",
  NVIDIA_NEMOTRON_NANO_9B_V2_FREE = "nvidia/nemotron-nano-9b-v2:free",
  NVIDIA_SWITCHYARD = "nvidia/switchyard",
  OPENAI_CHATGPT_4O_LATEST = "openai/chatgpt-4o-latest",
  OPENAI_CODEX_MINI = "openai/codex-mini",
  OPENAI_GPT_3_5_TURBO = "openai/gpt-3.5-turbo",
  OPENAI_GPT_3_5_TURBO_0613 = "openai/gpt-3.5-turbo-0613",
  OPENAI_GPT_3_5_TURBO_16K = "openai/gpt-3.5-turbo-16k",
  OPENAI_GPT_3_5_TURBO_INSTRUCT = "openai/gpt-3.5-turbo-instruct",
  OPENAI_GPT_3_5_TURBO_BATCH = "openai/gpt-3.5-turbo:batch",
  OPENAI_GPT_4 = "openai/gpt-4",
  OPENAI_GPT_4_0314 = "openai/gpt-4-0314",
  OPENAI_GPT_4_1106_PREVIEW = "openai/gpt-4-1106-preview",
  OPENAI_GPT_4_TURBO = "openai/gpt-4-turbo",
  OPENAI_GPT_4_TURBO_PREVIEW = "openai/gpt-4-turbo-preview",
  OPENAI_GPT_4_TURBO_BATCH = "openai/gpt-4-turbo:batch",
  OPENAI_GPT_4_1 = "openai/gpt-4.1",
  OPENAI_GPT_4_1_MINI = "openai/gpt-4.1-mini",
  OPENAI_GPT_4_1_MINI_BATCH = "openai/gpt-4.1-mini:batch",
  OPENAI_GPT_4_1_NANO = "openai/gpt-4.1-nano",
  OPENAI_GPT_4_1_NANO_BATCH = "openai/gpt-4.1-nano:batch",
  OPENAI_GPT_4_1_BATCH = "openai/gpt-4.1:batch",
  OPENAI_GPT_4O = "openai/gpt-4o",
  OPENAI_GPT_4O_2024_05_13 = "openai/gpt-4o-2024-05-13",
  OPENAI_GPT_4O_2024_08_06 = "openai/gpt-4o-2024-08-06",
  OPENAI_GPT_4O_2024_11_20 = "openai/gpt-4o-2024-11-20",
  OPENAI_GPT_4O_AUDIO_PREVIEW = "openai/gpt-4o-audio-preview",
  OPENAI_GPT_4O_MINI = "openai/gpt-4o-mini",
  OPENAI_GPT_4O_MINI_2024_07_18 = "openai/gpt-4o-mini-2024-07-18",
  OPENAI_GPT_4O_MINI_SEARCH_PREVIEW = "openai/gpt-4o-mini-search-preview",
  OPENAI_GPT_4O_MINI_BATCH = "openai/gpt-4o-mini:batch",
  OPENAI_GPT_4O_SEARCH_PREVIEW = "openai/gpt-4o-search-preview",
  OPENAI_GPT_4O_BATCH = "openai/gpt-4o:batch",
  OPENAI_GPT_4O_EXTENDED = "openai/gpt-4o:extended",
  OPENAI_GPT_5 = "openai/gpt-5",
  OPENAI_GPT_5_CHAT = "openai/gpt-5-chat",
  OPENAI_GPT_5_CODEX = "openai/gpt-5-codex",
  OPENAI_GPT_5_CODEX_BATCH = "openai/gpt-5-codex:batch",
  OPENAI_GPT_5_IMAGE = "openai/gpt-5-image",
  OPENAI_GPT_5_IMAGE_MINI = "openai/gpt-5-image-mini",
  OPENAI_GPT_5_MINI = "openai/gpt-5-mini",
  OPENAI_GPT_5_MINI_BATCH = "openai/gpt-5-mini:batch",
  OPENAI_GPT_5_NANO = "openai/gpt-5-nano",
  OPENAI_GPT_5_NANO_BATCH = "openai/gpt-5-nano:batch",
  OPENAI_GPT_5_PRO = "openai/gpt-5-pro",
  OPENAI_GPT_5_PRO_BATCH = "openai/gpt-5-pro:batch",
  OPENAI_GPT_5_1 = "openai/gpt-5.1",
  OPENAI_GPT_5_1_CHAT = "openai/gpt-5.1-chat",
  OPENAI_GPT_5_1_CODEX = "openai/gpt-5.1-codex",
  OPENAI_GPT_5_1_CODEX_MAX = "openai/gpt-5.1-codex-max",
  OPENAI_GPT_5_1_CODEX_MINI = "openai/gpt-5.1-codex-mini",
  OPENAI_GPT_5_1_BATCH = "openai/gpt-5.1:batch",
  OPENAI_GPT_5_2 = "openai/gpt-5.2",
  OPENAI_GPT_5_2_CHAT = "openai/gpt-5.2-chat",
  OPENAI_GPT_5_2_CHAT_LATEST = "openai/gpt-5.2-chat-latest",
  OPENAI_GPT_5_2_CODEX = "openai/gpt-5.2-codex",
  OPENAI_GPT_5_2_PRO = "openai/gpt-5.2-pro",
  OPENAI_GPT_5_2_PRO_BATCH = "openai/gpt-5.2-pro:batch",
  OPENAI_GPT_5_2_BATCH = "openai/gpt-5.2:batch",
  OPENAI_GPT_5_3_CHAT = "openai/gpt-5.3-chat",
  OPENAI_GPT_5_3_CODEX = "openai/gpt-5.3-codex",
  OPENAI_GPT_5_4 = "openai/gpt-5.4",
  OPENAI_GPT_5_4_IMAGE_2 = "openai/gpt-5.4-image-2",
  OPENAI_GPT_5_4_MINI = "openai/gpt-5.4-mini",
  OPENAI_GPT_5_4_MINI_BATCH = "openai/gpt-5.4-mini:batch",
  OPENAI_GPT_5_4_NANO = "openai/gpt-5.4-nano",
  OPENAI_GPT_5_4_NANO_BATCH = "openai/gpt-5.4-nano:batch",
  OPENAI_GPT_5_4_PRO = "openai/gpt-5.4-pro",
  OPENAI_GPT_5_4_PRO_BATCH = "openai/gpt-5.4-pro:batch",
  OPENAI_GPT_5_4_BATCH = "openai/gpt-5.4:batch",
  OPENAI_GPT_5_5 = "openai/gpt-5.5",
  OPENAI_GPT_5_5_PRO = "openai/gpt-5.5-pro",
  OPENAI_GPT_5_5_PRO_BATCH = "openai/gpt-5.5-pro:batch",
  OPENAI_GPT_5_5_BATCH = "openai/gpt-5.5:batch",
  OPENAI_GPT_5_6_CYBER = "openai/gpt-5.6-cyber",
  OPENAI_GPT_5_6_LUNA = "openai/gpt-5.6-luna",
  OPENAI_GPT_5_6_LUNA_PRO = "openai/gpt-5.6-luna-pro",
  OPENAI_GPT_5_6_LUNA_PRO_BATCH = "openai/gpt-5.6-luna-pro:batch",
  OPENAI_GPT_5_6_LUNA_BATCH = "openai/gpt-5.6-luna:batch",
  OPENAI_GPT_5_6_SOL = "openai/gpt-5.6-sol",
  OPENAI_GPT_5_6_SOL_PRO = "openai/gpt-5.6-sol-pro",
  OPENAI_GPT_5_6_SOL_PRO_BATCH = "openai/gpt-5.6-sol-pro:batch",
  OPENAI_GPT_5_6_SOL_BATCH = "openai/gpt-5.6-sol:batch",
  OPENAI_GPT_5_6_TERRA = "openai/gpt-5.6-terra",
  OPENAI_GPT_5_6_TERRA_PRO = "openai/gpt-5.6-terra-pro",
  OPENAI_GPT_5_6_TERRA_PRO_BATCH = "openai/gpt-5.6-terra-pro:batch",
  OPENAI_GPT_5_6_TERRA_BATCH = "openai/gpt-5.6-terra:batch",
  OPENAI_GPT_5_BATCH = "openai/gpt-5:batch",
  OPENAI_GPT_6_ASTRA = "openai/gpt-6-astra",
  OPENAI_GPT_6_ASTRA_PRO = "openai/gpt-6-astra-pro",
  OPENAI_GPT_6_ASTRA_PRO_BATCH = "openai/gpt-6-astra-pro:batch",
  OPENAI_GPT_6_ASTRA_BATCH = "openai/gpt-6-astra:batch",
  OPENAI_GPT_6_LUNA = "openai/gpt-6-luna",
  OPENAI_GPT_6_LUNA_PRO = "openai/gpt-6-luna-pro",
  OPENAI_GPT_6_LUNA_PRO_BATCH = "openai/gpt-6-luna-pro:batch",
  OPENAI_GPT_6_LUNA_BATCH = "openai/gpt-6-luna:batch",
  OPENAI_GPT_6_SOL = "openai/gpt-6-sol",
  OPENAI_GPT_6_SOL_PRO = "openai/gpt-6-sol-pro",
  OPENAI_GPT_6_SOL_PRO_BATCH = "openai/gpt-6-sol-pro:batch",
  OPENAI_GPT_6_SOL_BATCH = "openai/gpt-6-sol:batch",
  OPENAI_GPT_6_1_SOL = "openai/gpt-6.1-sol",
  OPENAI_GPT_6_1_SOL_PRO = "openai/gpt-6.1-sol-pro",
  OPENAI_GPT_6_1_SOL_PRO_BATCH = "openai/gpt-6.1-sol-pro:batch",
  OPENAI_GPT_6_1_SOL_BATCH = "openai/gpt-6.1-sol:batch",
  OPENAI_GPT_6_1_TERRA = "openai/gpt-6.1-terra",
  OPENAI_GPT_6_1_TERRA_PRO = "openai/gpt-6.1-terra-pro",
  OPENAI_GPT_6_1_TERRA_PRO_BATCH = "openai/gpt-6.1-terra-pro:batch",
  OPENAI_GPT_6_1_TERRA_BATCH = "openai/gpt-6.1-terra:batch",
  OPENAI_GPT_6_2_ASTRA = "openai/gpt-6.2-astra",
  OPENAI_GPT_6_2_ASTRA_PRO = "openai/gpt-6.2-astra-pro",
  OPENAI_GPT_6_2_ASTRA_PRO_BATCH = "openai/gpt-6.2-astra-pro:batch",
  OPENAI_GPT_6_2_ASTRA_BATCH = "openai/gpt-6.2-astra:batch",
  OPENAI_GPT_6_2_CYBER = "openai/gpt-6.2-cyber",
  OPENAI_GPT_6_2_SOL = "openai/gpt-6.2-sol",
  OPENAI_GPT_6_2_SOL_PRO = "openai/gpt-6.2-sol-pro",
  OPENAI_GPT_6_2_SOL_PRO_BATCH = "openai/gpt-6.2-sol-pro:batch",
  OPENAI_GPT_6_2_SOL_BATCH = "openai/gpt-6.2-sol:batch",
  OPENAI_GPT_6_3_ASTRA = "openai/gpt-6.3-astra",
  OPENAI_GPT_6_3_ASTRA_BATCH = "openai/gpt-6.3-astra:batch",
  OPENAI_GPT_AUDIO = "openai/gpt-audio",
  OPENAI_GPT_AUDIO_MINI = "openai/gpt-audio-mini",
  OPENAI_GPT_CHAT_LATEST = "openai/gpt-chat-latest",
  OPENAI_GPT_OSS_120B = "openai/gpt-oss-120b",
  OPENAI_GPT_OSS_120B_BATCH = "openai/gpt-oss-120b:batch",
  OPENAI_GPT_OSS_120B_EXACTO = "openai/gpt-oss-120b:exacto",
  OPENAI_GPT_OSS_120B_FREE = "openai/gpt-oss-120b:free",
  OPENAI_GPT_OSS_20B = "openai/gpt-oss-20b",
  OPENAI_GPT_OSS_20B_BATCH = "openai/gpt-oss-20b:batch",
  OPENAI_GPT_OSS_20B_FREE = "openai/gpt-oss-20b:free",
  OPENAI_GPT_OSS_SAFEGUARD_20B = "openai/gpt-oss-safeguard-20b",
  OPENAI_O1 = "openai/o1",
  OPENAI_O1_PRO = "openai/o1-pro",
  OPENAI_O1_PRO_BATCH = "openai/o1-pro:batch",
  OPENAI_O1_BATCH = "openai/o1:batch",
  OPENAI_O3 = "openai/o3",
  OPENAI_O3_DEEP_RESEARCH = "openai/o3-deep-research",
  OPENAI_O3_MINI = "openai/o3-mini",
  OPENAI_O3_MINI_HIGH = "openai/o3-mini-high",
  OPENAI_O3_MINI_HIGH_BATCH = "openai/o3-mini-high:batch",
  OPENAI_O3_MINI_BATCH = "openai/o3-mini:batch",
  OPENAI_O3_PRO = "openai/o3-pro",
  OPENAI_O3_PRO_BATCH = "openai/o3-pro:batch",
  OPENAI_O3_BATCH = "openai/o3:batch",
  OPENAI_O4_MINI = "openai/o4-mini",
  OPENAI_O4_MINI_DEEP_RESEARCH = "openai/o4-mini-deep-research",
  OPENAI_O4_MINI_HIGH = "openai/o4-mini-high",
  OPENAI_O4_MINI_HIGH_BATCH = "openai/o4-mini-high:batch",
  OPENAI_O4_MINI_BATCH = "openai/o4-mini:batch",
  OPENGVLAB_INTERNVL3_78B = "opengvlab/internvl3-78b",
  OPENROUTER_AUTO = "openrouter/auto",
  OPENROUTER_AUTO_BETA = "openrouter/auto-beta",
  OPENROUTER_AUTO_CODE = "openrouter/auto-code",
  OPENROUTER_BODYBUILDER = "openrouter/bodybuilder",
  OPENROUTER_ELEPHANT_ALPHA = "openrouter/elephant-alpha",
  OPENROUTER_FREE = "openrouter/free",
  OPENROUTER_FUSION = "openrouter/fusion",
  OPENROUTER_HEALER_ALPHA = "openrouter/healer-alpha",
  OPENROUTER_HUNTER_ALPHA = "openrouter/hunter-alpha",
  OPENROUTER_OWL_ALPHA = "openrouter/owl-alpha",
  OPENROUTER_PARETO_CODE = "openrouter/pareto-code",
  PARTICLE_AI_PARTICLE_1 = "particle-ai/particle-1",
  PARTICLE_AI_PARTICLE_1_FREE = "particle-ai/particle-1:free",
  PERCEPTRON_PERCEPTRON_MK1 = "perceptron/perceptron-mk1",
  PERCEPTRON_PERCEPTRON_MK1_5 = "perceptron/perceptron-mk1.5",
  PERPLEXITY_SONAR = "perplexity/sonar",
  PERPLEXITY_SONAR_DEEP_RESEARCH = "perplexity/sonar-deep-research",
  PERPLEXITY_SONAR_PRO = "perplexity/sonar-pro",
  PERPLEXITY_SONAR_PRO_SEARCH = "perplexity/sonar-pro-search",
  PERPLEXITY_SONAR_REASONING = "perplexity/sonar-reasoning",
  PERPLEXITY_SONAR_REASONING_PRO = "perplexity/sonar-reasoning-pro",
  POOLSIDE_LAGUNA_M_1 = "poolside/laguna-m.1",
  POOLSIDE_LAGUNA_M_1_FREE = "poolside/laguna-m.1:free",
  POOLSIDE_LAGUNA_S_2_1 = "poolside/laguna-s-2.1",
  POOLSIDE_LAGUNA_S_2_1_FREE = "poolside/laguna-s-2.1:free",
  POOLSIDE_LAGUNA_XS_2_1 = "poolside/laguna-xs-2.1",
  POOLSIDE_LAGUNA_XS_2_1_FREE = "poolside/laguna-xs-2.1:free",
  POOLSIDE_LAGUNA_XS_2 = "poolside/laguna-xs.2",
  POOLSIDE_LAGUNA_XS_2_FREE = "poolside/laguna-xs.2:free",
  PRIME_INTELLECT_INTELLECT_3 = "prime-intellect/intellect-3",
  PRIME_INTELLECT_INTELLECT_4 = "prime-intellect/intellect-4",
  PRIME_INTELLECT_INTELLECT_4_FREE = "prime-intellect/intellect-4:free",
  PRISM_ML_TERNARY_BONSAI_2_27B = "prism-ml/ternary-bonsai-2-27b",
  PRISM_ML_TERNARY_BONSAI_2_9B = "prism-ml/ternary-bonsai-2-9b",
  QWEN_QWEN_2_5_72B_INSTRUCT = "qwen/qwen-2.5-72b-instruct",
  QWEN_QWEN_2_5_72B_INSTRUCT_FREE = "qwen/qwen-2.5-72b-instruct:free",
  QWEN_QWEN_2_5_7B_INSTRUCT = "qwen/qwen-2.5-7b-instruct",
  QWEN_QWEN_2_5_CODER_32B_INSTRUCT = "qwen/qwen-2.5-coder-32b-instruct",
  QWEN_QWEN_2_5_CODER_32B_INSTRUCT_FREE = "qwen/qwen-2.5-coder-32b-instruct:free",
  QWEN_QWEN_2_5_VL_7B_INSTRUCT = "qwen/qwen-2.5-vl-7b-instruct",
  QWEN_QWEN_MAX = "qwen/qwen-max",
  QWEN_QWEN_PLUS = "qwen/qwen-plus",
  QWEN_QWEN_PLUS_2025_07_28 = "qwen/qwen-plus-2025-07-28",
  QWEN_QWEN_PLUS_2025_07_28_THINKING = "qwen/qwen-plus-2025-07-28:thinking",
  QWEN_QWEN_TURBO = "qwen/qwen-turbo",
  QWEN_QWEN_VL_MAX = "qwen/qwen-vl-max",
  QWEN_QWEN_VL_PLUS = "qwen/qwen-vl-plus",
  QWEN_QWEN2_5_CODER_7B_INSTRUCT = "qwen/qwen2.5-coder-7b-instruct",
  QWEN_QWEN2_5_VL_32B_INSTRUCT = "qwen/qwen2.5-vl-32b-instruct",
  QWEN_QWEN2_5_VL_32B_INSTRUCT_FREE = "qwen/qwen2.5-vl-32b-instruct:free",
  QWEN_QWEN2_5_VL_72B_INSTRUCT = "qwen/qwen2.5-vl-72b-instruct",
  QWEN_QWEN3_14B = "qwen/qwen3-14b",
  QWEN_QWEN3_14B_FREE = "qwen/qwen3-14b:free",
  QWEN_QWEN3_235B_A22B = "qwen/qwen3-235b-a22b",
  QWEN_QWEN3_235B_A22B_2507 = "qwen/qwen3-235b-a22b-2507",
  QWEN_QWEN3_235B_A22B_THINKING_2507 = "qwen/qwen3-235b-a22b-thinking-2507",
  QWEN_QWEN3_235B_A22B_FREE = "qwen/qwen3-235b-a22b:free",
  QWEN_QWEN3_30B_A3B = "qwen/qwen3-30b-a3b",
  QWEN_QWEN3_30B_A3B_INSTRUCT_2507 = "qwen/qwen3-30b-a3b-instruct-2507",
  QWEN_QWEN3_30B_A3B_THINKING_2507 = "qwen/qwen3-30b-a3b-thinking-2507",
  QWEN_QWEN3_30B_A3B_FREE = "qwen/qwen3-30b-a3b:free",
  QWEN_QWEN3_32B = "qwen/qwen3-32b",
  QWEN_QWEN3_4B_FREE = "qwen/qwen3-4b:free",
  QWEN_QWEN3_8B = "qwen/qwen3-8b",
  QWEN_QWEN3_CODER = "qwen/qwen3-coder",
  QWEN_QWEN3_CODER_30B_A3B_INSTRUCT = "qwen/qwen3-coder-30b-a3b-instruct",
  QWEN_QWEN3_CODER_FLASH = "qwen/qwen3-coder-flash",
  QWEN_QWEN3_CODER_NEXT = "qwen/qwen3-coder-next",
  QWEN_QWEN3_CODER_PLUS = "qwen/qwen3-coder-plus",
  QWEN_QWEN3_CODER_EXACTO = "qwen/qwen3-coder:exacto",
  QWEN_QWEN3_CODER_FREE = "qwen/qwen3-coder:free",
  QWEN_QWEN3_MAX = "qwen/qwen3-max",
  QWEN_QWEN3_MAX_THINKING = "qwen/qwen3-max-thinking",
  QWEN_QWEN3_NEXT_80B_A3B_INSTRUCT = "qwen/qwen3-next-80b-a3b-instruct",
  QWEN_QWEN3_NEXT_80B_A3B_INSTRUCT_FREE = "qwen/qwen3-next-80b-a3b-instruct:free",
  QWEN_QWEN3_NEXT_80B_A3B_THINKING = "qwen/qwen3-next-80b-a3b-thinking",
  QWEN_QWEN3_VL_235B_A22B_INSTRUCT = "qwen/qwen3-vl-235b-a22b-instruct",
  QWEN_QWEN3_VL_235B_A22B_THINKING = "qwen/qwen3-vl-235b-a22b-thinking",
  QWEN_QWEN3_VL_30B_A3B_INSTRUCT = "qwen/qwen3-vl-30b-a3b-instruct",
  QWEN_QWEN3_VL_30B_A3B_THINKING = "qwen/qwen3-vl-30b-a3b-thinking",
  QWEN_QWEN3_VL_32B_INSTRUCT = "qwen/qwen3-vl-32b-instruct",
  QWEN_QWEN3_VL_8B_INSTRUCT = "qwen/qwen3-vl-8b-instruct",
  QWEN_QWEN3_VL_8B_THINKING = "qwen/qwen3-vl-8b-thinking",
  QWEN_QWEN3_5_122B_A10B = "qwen/qwen3.5-122b-a10b",
  QWEN_QWEN3_5_27B = "qwen/qwen3.5-27b",
  QWEN_QWEN3_5_27B_TEE = "qwen/qwen3.5-27b:tee",
  QWEN_QWEN3_5_35B_A3B = "qwen/qwen3.5-35b-a3b",
  QWEN_QWEN3_5_397B_A17B = "qwen/qwen3.5-397b-a17b",
  QWEN_QWEN3_5_9B = "qwen/qwen3.5-9b",
  QWEN_QWEN3_5_9B_BATCH = "qwen/qwen3.5-9b:batch",
  QWEN_QWEN3_5_FLASH_02_23 = "qwen/qwen3.5-flash-02-23",
  QWEN_QWEN3_5_PLUS_02_15 = "qwen/qwen3.5-plus-02-15",
  QWEN_QWEN3_5_PLUS_20260420 = "qwen/qwen3.5-plus-20260420",
  QWEN_QWEN3_6_27B = "qwen/qwen3.6-27b",
  QWEN_QWEN3_6_27B_TEE = "qwen/qwen3.6-27b:tee",
  QWEN_QWEN3_6_35B_A3B = "qwen/qwen3.6-35b-a3b",
  QWEN_QWEN3_6_FLASH = "qwen/qwen3.6-flash",
  QWEN_QWEN3_6_MAX_PREVIEW = "qwen/qwen3.6-max-preview",
  QWEN_QWEN3_6_PLUS = "qwen/qwen3.6-plus",
  QWEN_QWEN3_6_PLUS_PREVIEW_FREE = "qwen/qwen3.6-plus-preview:free",
  QWEN_QWEN3_6_PLUS_FREE = "qwen/qwen3.6-plus:free",
  QWEN_QWEN3_7_FLASH = "qwen/qwen3.7-flash",
  QWEN_QWEN3_7_MAX = "qwen/qwen3.7-max",
  QWEN_QWEN3_7_PLUS = "qwen/qwen3.7-plus",
  QWEN_QWEN3_7_PLUS_BATCH = "qwen/qwen3.7-plus:batch",
  QWEN_QWEN3_8_2_4T_A95B = "qwen/qwen3.8-2.4t-a95b",
  QWEN_QWEN3_8_2_4T_A95B_BATCH = "qwen/qwen3.8-2.4t-a95b:batch",
  QWEN_QWEN3_8_27B = "qwen/qwen3.8-27b",
  QWEN_QWEN3_8_27B_BATCH = "qwen/qwen3.8-27b:batch",
  QWEN_QWEN3_8_27B_FREE = "qwen/qwen3.8-27b:free",
  QWEN_QWEN3_8_27B_TEE = "qwen/qwen3.8-27b:tee",
  QWEN_QWEN3_8_FLASH = "qwen/qwen3.8-flash",
  QWEN_QWEN3_8_FLASH_NEXT = "qwen/qwen3.8-flash-next",
  QWEN_QWEN3_8_MAX = "qwen/qwen3.8-max",
  QWEN_QWEN3_8_MAX_0902 = "qwen/qwen3.8-max-0902",
  QWEN_QWEN3_8_MAX_0902_BATCH = "qwen/qwen3.8-max-0902:batch",
  QWEN_QWEN3_8_MAX_PRIME = "qwen/qwen3.8-max-prime",
  QWEN_QWEN3_8_OMNI_FLASH = "qwen/qwen3.8-omni-flash",
  QWEN_QWEN4_35B_A3B = "qwen/qwen4-35b-a3b",
  QWEN_QWEN4_35B_A3B_BATCH = "qwen/qwen4-35b-a3b:batch",
  QWEN_QWEN4_35B_A3B_TEE = "qwen/qwen4-35b-a3b:tee",
  QWEN_QWEN4_MAX = "qwen/qwen4-max",
  QWEN_QWQ_32B = "qwen/qwq-32b",
  RADIXARK_DAISYROSE_27B = "radixark/daisyrose-27b",
  RAIFLE_SORCERERLM_8X22B = "raifle/sorcererlm-8x22b",
  RECURSIVE_FLINT_V1_0_FREE = "recursive/flint-v1.0:free",
  RECURSIVE_FLINT_V1_1_FREE = "recursive/flint-v1.1:free",
  REFLECTION_BEAM_1_0_501B_A23B = "reflection/beam-1.0-501b-a23b",
  REKA_REKA_EDGE = "reka/reka-edge",
  REKAAI_REKA_EDGE = "rekaai/reka-edge",
  REKAAI_REKA_FLASH_3 = "rekaai/reka-flash-3",
  RELACE_RELACE_APPLY_3 = "relace/relace-apply-3",
  RELACE_RELACE_SEARCH = "relace/relace-search",
  RICURSIVEAI_RIPPLE_65B_PREVIEW = "ricursiveai/ripple-65b-preview",
  SAKANA_FUGU_MAX = "sakana/fugu-max",
  SAKANA_FUGU_ULTRA = "sakana/fugu-ultra",
  SAKANA_FUGU_ULTRA_V2 = "sakana/fugu-ultra-v2",
  SAKANA_SAKANA_NAMAZU = "sakana/sakana-namazu",
  SAO10K_L3_EURYALE_70B = "sao10k/l3-euryale-70b",
  SAO10K_L3_LUNARIS_8B = "sao10k/l3-lunaris-8b",
  SAO10K_L3_1_70B_HANAMI_X1 = "sao10k/l3.1-70b-hanami-x1",
  SAO10K_L3_1_EURYALE_70B = "sao10k/l3.1-euryale-70b",
  SAO10K_L3_3_EURYALE_70B = "sao10k/l3.3-euryale-70b",
  SCALEDOWN_EXTRACT = "scaledown/extract",
  SCALEDOWN_SUMMARIZE = "scaledown/summarize",
  SCALEDOWN_TOOLCALL_FAST = "scaledown/toolcall-fast",
  SCALEDOWN_TOOLCALL_FAST_FREE = "scaledown/toolcall-fast:free",
  SCALEDOWN_TOOLCALL_FREE = "scaledown/toolcall:free",
  STEALTH_CROUTON_ALPHA = "stealth/crouton-alpha",
  STEALTH_OX_ALPHA = "stealth/ox-alpha",
  STEALTH_SPACE_BUNNY_ALPHA = "stealth/space-bunny-alpha",
  STEALTH_UNION_ALPHA = "stealth/union-alpha",
  STEPFUN_AI_STEP3 = "stepfun-ai/step3",
  STEPFUN_STEP_3_5_FLASH = "stepfun/step-3.5-flash",
  STEPFUN_STEP_3_5_FLASH_FREE = "stepfun/step-3.5-flash:free",
  STEPFUN_STEP_3_7_FLASH = "stepfun/step-3.7-flash",
  STEPFUN_STEP_5 = "stepfun/step-5",
  STEPFUN_STEP_5_PREVIEW = "stepfun/step-5-preview",
  SUBQUADRATIC_SUBQ_SAVANT_1_5 = "subquadratic/subq-savant-1.5",
  SWITCHPOINT_ROUTER = "switchpoint/router",
  TENCENT_HUNYUAN_A13B_INSTRUCT = "tencent/hunyuan-a13b-instruct",
  TENCENT_HY_MT2_1_8B = "tencent/hy-mt2-1.8b",
  TENCENT_HY_MT2_30B_A3B = "tencent/hy-mt2-30b-a3b",
  TENCENT_HY_MT2_7B = "tencent/hy-mt2-7b",
  TENCENT_HY3 = "tencent/hy3",
  TENCENT_HY3_PREVIEW = "tencent/hy3-preview",
  TENCENT_HY3_PREVIEW_FREE = "tencent/hy3-preview:free",
  TENCENT_HY3_FREE = "tencent/hy3:free",
  TENCENT_HY4 = "tencent/hy4",
  TENCENT_HY4_FLASH = "tencent/hy4-flash",
  TENCENT_HY4_PREVIEW = "tencent/hy4-preview",
  TENCENT_HY4_1_FLASH = "tencent/hy4.1-flash",
  THEDRUMMER_ANUBIS_70B_V1_1 = "thedrummer/anubis-70b-v1.1",
  THEDRUMMER_CYDONIA_24B_V4_1 = "thedrummer/cydonia-24b-v4.1",
  THEDRUMMER_ROCINANTE_12B = "thedrummer/rocinante-12b",
  THEDRUMMER_SKYFALL_36B_V2 = "thedrummer/skyfall-36b-v2",
  THEDRUMMER_UNSLOPNEMO_12B = "thedrummer/unslopnemo-12b",
  THINKINGMACHINES_INKLING = "thinkingmachines/inkling",
  THINKINGMACHINES_INKLING_2_MINI = "thinkingmachines/inkling-2-mini",
  THINKINGMACHINES_INKLING_2_MINI_TEE = "thinkingmachines/inkling-2-mini:tee",
  THINKINGMACHINES_INKLING_2_SMALL = "thinkingmachines/inkling-2-small",
  THINKINGMACHINES_INKLING_2_SMALL_FREE = "thinkingmachines/inkling-2-small:free",
  THINKINGMACHINES_INKLING_2_SMALL_TEE = "thinkingmachines/inkling-2-small:tee",
  THINKINGMACHINES_INKLING_SMALL = "thinkingmachines/inkling-small",
  THINKINGMACHINES_INKLING_SMALL_BATCH = "thinkingmachines/inkling-small:batch",
  THINKINGMACHINES_INKLING_SMALL_FREE = "thinkingmachines/inkling-small:free",
  THINKINGMACHINES_INKLING_BATCH = "thinkingmachines/inkling:batch",
  THINKINGMACHINES_INKLING_FREE = "thinkingmachines/inkling:free",
  THUDM_GLM_4_1V_9B_THINKING = "thudm/glm-4.1v-9b-thinking",
  TNGTECH_DEEPSEEK_R1T_CHIMERA = "tngtech/deepseek-r1t-chimera",
  TNGTECH_DEEPSEEK_R1T_CHIMERA_FREE = "tngtech/deepseek-r1t-chimera:free",
  TNGTECH_DEEPSEEK_R1T2_CHIMERA = "tngtech/deepseek-r1t2-chimera",
  TNGTECH_DEEPSEEK_R1T2_CHIMERA_FREE = "tngtech/deepseek-r1t2-chimera:free",
  TYPESAFE_JEV_ROUTER = "typesafe/jev-router",
  UNBIASED_PARETO = "unbiased/pareto",
  UNBIASED_PARETO_26_10 = "unbiased/pareto-26.10",
  UNBIASED_PARETO_26_10_PREVIEW = "unbiased/pareto-26.10-preview",
  UNBIASED_PARETO_26_9 = "unbiased/pareto-26.9",
  UNDI95_REMM_SLERP_L2_13B = "undi95/remm-slerp-l2-13b",
  UPSTAGE_SOLAR_MINI_4_5 = "upstage/solar-mini-4-5",
  UPSTAGE_SOLAR_MINI4 = "upstage/solar-mini4",
  UPSTAGE_SOLAR_PRO_3 = "upstage/solar-pro-3",
  UPSTAGE_SOLAR_PRO_4_CONTRIBUTOR = "upstage/solar-pro-4-contributor",
  UPSTAGE_SOLAR_PRO4 = "upstage/solar-pro4",
  WRITER_PALMYRA_X5 = "writer/palmyra-x5",
  X_AI_GROK_3 = "x-ai/grok-3",
  X_AI_GROK_3_BETA = "x-ai/grok-3-beta",
  X_AI_GROK_3_MINI = "x-ai/grok-3-mini",
  X_AI_GROK_3_MINI_BETA = "x-ai/grok-3-mini-beta",
  X_AI_GROK_4 = "x-ai/grok-4",
  X_AI_GROK_4_FAST = "x-ai/grok-4-fast",
  X_AI_GROK_4_1_FAST = "x-ai/grok-4.1-fast",
  X_AI_GROK_4_1_FAST_FREE = "x-ai/grok-4.1-fast:free",
  X_AI_GROK_4_20 = "x-ai/grok-4.20",
  X_AI_GROK_4_20_BETA = "x-ai/grok-4.20-beta",
  X_AI_GROK_4_20_MULTI_AGENT = "x-ai/grok-4.20-multi-agent",
  X_AI_GROK_4_20_MULTI_AGENT_BETA = "x-ai/grok-4.20-multi-agent-beta",
  X_AI_GROK_4_3 = "x-ai/grok-4.3",
  X_AI_GROK_4_3_BATCH = "x-ai/grok-4.3:batch",
  X_AI_GROK_4_5 = "x-ai/grok-4.5",
  X_AI_GROK_4_6 = "x-ai/grok-4.6",
  X_AI_GROK_4_6_BATCH = "x-ai/grok-4.6:batch",
  X_AI_GROK_4_7 = "x-ai/grok-4.7",
  X_AI_GROK_4_7_BATCH = "x-ai/grok-4.7:batch",
  X_AI_GROK_BUILD_0_1 = "x-ai/grok-build-0.1",
  X_AI_GROK_CODE_FAST_1 = "x-ai/grok-code-fast-1",
  XIAOMI_MIMO_V2_FLASH = "xiaomi/mimo-v2-flash",
  XIAOMI_MIMO_V2_OMNI = "xiaomi/mimo-v2-omni",
  XIAOMI_MIMO_V2_PRO = "xiaomi/mimo-v2-pro",
  XIAOMI_MIMO_V2_5 = "xiaomi/mimo-v2.5",
  XIAOMI_MIMO_V2_5_PRO = "xiaomi/mimo-v2.5-pro",
  XIAOMI_MIMO_V2_6_FLASH = "xiaomi/mimo-v2.6-flash",
  XIAOMI_MIMO_V2_6_FLASH_MOPD = "xiaomi/mimo-v2.6-flash-mopd",
  XIAOMI_MIMO_V2_6_PRO = "xiaomi/mimo-v2.6-pro",
  XIAOMI_MIMO_V2_6_PRO_ULTRASPEED = "xiaomi/mimo-v2.6-pro-ultraspeed",
  XINGCHEN_AGI_XING4_0_29B_A4B_FREE = "xingchen-agi/xing4.0-29b-a4b:free",
  Z_AI_GLM_4_32B = "z-ai/glm-4-32b",
  Z_AI_GLM_4_5 = "z-ai/glm-4.5",
  Z_AI_GLM_4_5_AIR = "z-ai/glm-4.5-air",
  Z_AI_GLM_4_5_AIR_FREE = "z-ai/glm-4.5-air:free",
  Z_AI_GLM_4_5V = "z-ai/glm-4.5v",
  Z_AI_GLM_4_6 = "z-ai/glm-4.6",
  Z_AI_GLM_4_6_EXACTO = "z-ai/glm-4.6:exacto",
  Z_AI_GLM_4_6V = "z-ai/glm-4.6v",
  Z_AI_GLM_4_7 = "z-ai/glm-4.7",
  Z_AI_GLM_4_7_FLASH = "z-ai/glm-4.7-flash",
  Z_AI_GLM_5 = "z-ai/glm-5",
  Z_AI_GLM_5_TURBO = "z-ai/glm-5-turbo",
  Z_AI_GLM_5_1 = "z-ai/glm-5.1",
  Z_AI_GLM_5_1_TEE = "z-ai/glm-5.1:tee",
  Z_AI_GLM_5_2 = "z-ai/glm-5.2",
  Z_AI_GLM_5_2_BATCH = "z-ai/glm-5.2:batch",
  Z_AI_GLM_5_2_FREE = "z-ai/glm-5.2:free",
  Z_AI_GLM_5_3 = "z-ai/glm-5.3",
  Z_AI_GLM_5_3_FLASH = "z-ai/glm-5.3-flash",
  Z_AI_GLM_5_3_FLASH_BATCH = "z-ai/glm-5.3-flash:batch",
  Z_AI_GLM_5_3_FLASH_TEE = "z-ai/glm-5.3-flash:tee",
  Z_AI_GLM_5_3_FLASHX = "z-ai/glm-5.3-flashx",
  Z_AI_GLM_5_3_FLASHX_LEGAL = "z-ai/glm-5.3-flashx-legal",
  Z_AI_GLM_5_3_PRIME = "z-ai/glm-5.3-prime",
  Z_AI_GLM_5_3_BATCH = "z-ai/glm-5.3:batch",
  Z_AI_GLM_5_3_FREE = "z-ai/glm-5.3:free",
  Z_AI_GLM_5_3_TEE = "z-ai/glm-5.3:tee",
  Z_AI_GLM_5_4 = "z-ai/glm-5.4",
  Z_AI_GLM_5V_TURBO = "z-ai/glm-5v-turbo",
  ANTHROPIC_CLAUDE_FABLE_LATEST = "~anthropic/claude-fable-latest",
  ANTHROPIC_CLAUDE_HAIKU_LATEST = "~anthropic/claude-haiku-latest",
  ANTHROPIC_CLAUDE_OPUS_LATEST = "~anthropic/claude-opus-latest",
  ANTHROPIC_CLAUDE_SONNET_LATEST = "~anthropic/claude-sonnet-latest",
  DEEPSEEK_DEEPSEEK_FLASH_LATEST = "~deepseek/deepseek-flash-latest",
  DEEPSEEK_DEEPSEEK_FLASH_LATEST_TEE = "~deepseek/deepseek-flash-latest:tee",
  DEEPSEEK_DEEPSEEK_PRO_LATEST = "~deepseek/deepseek-pro-latest",
  DEEPSEEK_DEEPSEEK_V4_FLASH_LATEST = "~deepseek/deepseek-v4-flash-latest",
  GOOGLE_GEMINI_CARBON_LATEST = "~google/gemini-carbon-latest",
  GOOGLE_GEMINI_FLASH_LATEST = "~google/gemini-flash-latest",
  GOOGLE_GEMINI_HELIUM_LATEST = "~google/gemini-helium-latest",
  GOOGLE_GEMINI_HYDROGEN_LATEST = "~google/gemini-hydrogen-latest",
  GOOGLE_GEMINI_NEON_LATEST = "~google/gemini-neon-latest",
  GOOGLE_GEMINI_PRO_LATEST = "~google/gemini-pro-latest",
  MOONSHOTAI_KIMI_LATEST = "~moonshotai/kimi-latest",
  MOONSHOTAI_KIMI_LATEST_TEE = "~moonshotai/kimi-latest:tee",
  MOONSHOTAI_KIMI_PRO_LATEST = "~moonshotai/kimi-pro-latest",
  MOONSHOTAI_KIMI_PRO_LATEST_TEE = "~moonshotai/kimi-pro-latest:tee",
  OPENAI_GPT_ASTRA_LATEST = "~openai/gpt-astra-latest",
  OPENAI_GPT_LATEST = "~openai/gpt-latest",
  OPENAI_GPT_LUNA_LATEST = "~openai/gpt-luna-latest",
  OPENAI_GPT_MINI_LATEST = "~openai/gpt-mini-latest",
  OPENAI_GPT_SOL_LATEST = "~openai/gpt-sol-latest",
  OPENAI_GPT_TERRA_LATEST = "~openai/gpt-terra-latest",
  RECURSIVE_FLINT_LATEST_FREE = "~recursive/flint-latest:free",
  UNBIASED_PARETO_LATEST = "~unbiased/pareto-latest",
  X_AI_GROK_LATEST = "~x-ai/grok-latest",
  Z_AI_GLM_FLASH_LATEST = "~z-ai/glm-flash-latest",
  Z_AI_GLM_FLASH_LATEST_TEE = "~z-ai/glm-flash-latest:tee",
  Z_AI_GLM_LATEST = "~z-ai/glm-latest",
  Z_AI_GLM_LATEST_FREE = "~z-ai/glm-latest:free",
  Z_AI_GLM_LATEST_TEE = "~z-ai/glm-latest:tee",

  //   <----- gemini
  AQA = "aqa",
  GEMINI_1_0_PRO = "gemini-1.0-pro",
  GEMINI_1_5_FLASH_LATEST = "gemini-1.5-flash-latest",
  GEMINI_1_5_PRO_LATEST = "gemini-1.5-pro-latest",
  GEMINI_2_0_FLASH = "gemini-2.0-flash",
  GEMINI_2_0_FLASH_LITE = "gemini-2.0-flash-lite",
  GEMINI_2_5_FLASH = "gemini-2.5-flash",
  GEMINI_2_5_FLASH_IMAGE = "gemini-2.5-flash-image",
  GEMINI_2_5_FLASH_LITE = "gemini-2.5-flash-lite",
  GEMINI_2_5_PRO = "gemini-2.5-pro",
  GEMINI_3_FLASH = "gemini-3-flash-preview",
  GEMINI_3_PRO_IMAGE = "gemini-3-pro-image",
  GEMINI_3_PRO_IMAGE_PREVIEW = "gemini-3-pro-image-preview",
  GEMINI_3_PRO = "gemini-3-pro-preview",
  GEMINI_3_1_FLASH_IMAGE = "gemini-3.1-flash-image",
  GEMINI_3_1_FLASH_IMAGE_PREVIEW = "gemini-3.1-flash-image-preview",
  GEMINI_3_1_FLASH_LITE = "gemini-3.1-flash-lite",
  GEMINI_3_1_FLASH_LITE_IMAGE = "gemini-3.1-flash-lite-image",
  GEMINI_3_1_FLASH_LITE_PREVIEW = "gemini-3.1-flash-lite-preview",
  GEMINI_3_1_FLASH_TTS_PREVIEW = "gemini-3.1-flash-tts-preview",
  GEMINI_3_1_PRO = "gemini-3.1-pro-preview",
  GEMINI_3_5_FLASH = "gemini-3.5-flash",
  GEMINI_3_5_FLASH_LITE = "gemini-3.5-flash-lite",
  GEMINI_3_5_TRANSCRIBE = "gemini-3.5-transcribe",
  GEMINI_3_6_FLASH = "gemini-3.6-flash",
  GEMINI_3_7_FLASH = "gemini-3.7-flash",
  GEMINI_3_8_FLASH = "gemini-3.8-flash",
  GEMINI_3_8_FLASH_LITE_TTS = "gemini-3.8-flash-lite-tts",
  GEMINI_3_8_FLASH_TTS = "gemini-3.8-flash-tts",
  GEMINI_4_ARGON = "gemini-4-argon",
  GEMINI_4_CARBON = "gemini-4-carbon",
  GEMINI_4_HYDROGEN = "gemini-4-hydrogen",
  GEMINI_4_NEON = "gemini-4-neon",
  GEMINI_FLASH_LATEST_HIGH_RES_EXP = "gemini-flash-latest-high-res-exp",
  GEMINI_NANO_BANANA_2_1 = "gemini-nano-banana-2.1",
  GEMINI_OMNI_1_1_FLASH = "gemini-omni-1.1-flash",
  GEMINI_OMNI_1_2_FLASH = "gemini-omni-1.2-flash",
  GEMINI_OMNI_FLASH_PREVIEW = "gemini-omni-flash-preview",
  GEMINI_PRO_VISION = "gemini-pro-vision",
  GEMMA_4_26B_A4B_IT = "gemma-4-26b-a4b-it",
  GEMMA_4_31B_IT = "gemma-4-31b-it",
  LYRIA_3_CLIP_PREVIEW = "lyria-3-clip-preview",
  LYRIA_3_PRO_PREVIEW = "lyria-3-pro-preview",
  LYRIA_3_5 = "lyria-3.5",
  NANO_BANANA_PRO_PREVIEW = "nano-banana-pro-preview",
  TEXT_EMBEDDING = "text-embedding-004",

  //   <------ vertex ai
  VERTEX_AI_GEMINI_2_0_FLASH = "vertex_ai/gemini-2.0-flash-001",
  VERTEX_AI_GEMINI_2_0_FLASH_LITE = "vertex_ai/gemini-2.0-flash-lite-001",
  VERTEX_AI_GEMINI_2_5_FLASH = "vertex_ai/gemini-2.5-flash",
  VERTEX_AI_GEMINI_2_5_FLASH_LITE_PREVIEW_06_17 = "vertex_ai/gemini-2.5-flash-lite-preview-06-17",
  VERTEX_AI_GEMINI_2_5_PRO_PREVIEW_04_17 = "vertex_ai/gemini-2.5-flash-preview-04-17",
  VERTEX_AI_GEMINI_2_5_PRO = "vertex_ai/gemini-2.5-pro",
  VERTEX_AI_GEMINI_2_5_PRO_EXP_03_25 = "vertex_ai/gemini-2.5-pro-exp-03-25",
  VERTEX_AI_GEMINI_2_5_PRO_PREVIEW_03_25 = "vertex_ai/gemini-2.5-pro-preview-03-25",
  VERTEX_AI_GEMINI_2_5_PRO_PREVIEW_05_06 = "vertex_ai/gemini-2.5-pro-preview-05-06",
  VERTEX_AI_GEMINI_3_FLASH_PREVIEW = "vertex_ai/gemini-3-flash-preview",
  VERTEX_AI_GEMINI_3_PRO = "vertex_ai/gemini-3-pro-preview",
  VERTEX_AI_GEMINI_3_1_FLASH_LITE = "vertex_ai/gemini-3.1-flash-lite",
  VERTEX_AI_GEMINI_3_1_FLASH_LITE_PREVIEW = "vertex_ai/gemini-3.1-flash-lite-preview",
  VERTEX_AI_GEMINI_3_1_PRO = "vertex_ai/gemini-3.1-pro-preview",
  VERTEX_AI_GEMINI_3_5_FLASH = "vertex_ai/gemini-3.5-flash",
  VERTEX_AI_GEMINI_3_5_FLASH_LITE = "vertex_ai/gemini-3.5-flash-lite",
  VERTEX_AI_GEMINI_3_6_FLASH = "vertex_ai/gemini-3.6-flash",
  VERTEX_AI_GEMINI_3_7_FLASH = "vertex_ai/gemini-3.7-flash",
  VERTEX_AI_GEMINI_3_8_FLASH = "vertex_ai/gemini-3.8-flash",
  VERTEX_AI_GEMINI_3_8_FLASH_CYBER = "vertex_ai/gemini-3.8-flash-cyber",
  VERTEX_AI_GEMINI_4_ARGON = "vertex_ai/gemini-4-argon",
  VERTEX_AI_GEMINI_4_ARGON_CYBER_PERMISSIVE = "vertex_ai/gemini-4-argon-cyber-permissive",
  VERTEX_AI_GEMINI_4_CARBON = "vertex_ai/gemini-4-carbon",
  VERTEX_AI_GEMINI_4_CARBON_CYBER_PERMISSIVE = "vertex_ai/gemini-4-carbon-cyber-permissive",
  VERTEX_AI_GEMINI_4_HYDROGEN = "vertex_ai/gemini-4-hydrogen",
  VERTEX_AI_GEMINI_4_NEON = "vertex_ai/gemini-4-neon",
  VERTEX_AI_GEMINI_4_NEON_CYBER_PERMISSIVE = "vertex_ai/gemini-4-neon-cyber-permissive",
  VERTEX_AI_GEMINI_OMNI_1_1_FLASH = "vertex_ai/gemini-omni-1.1-flash",
  VERTEX_AI_GEMINI_OMNI_1_1_FLASH_PREVIEW = "vertex_ai/gemini-omni-1.1-flash-preview",
  VERTEX_AI_GEMINI_OMNI_1_2_FLASH = "vertex_ai/gemini-omni-1.2-flash",
  VERTEX_AI_GEMINI_ROBOTICS_ER_2 = "vertex_ai/gemini-robotics-er-2",
  VERTEX_AI_GEMINI_ROBOTICS_ER_2_PREVIEW = "vertex_ai/gemini-robotics-er-2-preview",
}

export interface ProviderModelsMap {
  [providerKey: COMPOSED_PROVIDER_TYPE]: DropdownOption<PROVIDER_MODEL_TYPE>[];
}

export type PROVIDER_MODELS_TYPE = {
  [key in PROVIDER_TYPE]: {
    value: PROVIDER_MODEL_TYPE;
    label: string;
  }[];
};

export type HIDDEN_PROVIDER_MODELS_TYPE = Partial<
  Record<PROVIDER_TYPE, PROVIDER_MODEL_TYPE[]>
>;

/** OpenAI (OPIK-6833): canonical set of pipeline-mode values. Lives in this lower-layer types/
 * module, so the persisted-config type, the form schema's Zod enum, and the runtime normaliser all
 * derive from the same source — adding a third mode requires editing only this tuple. */
export const OPENAI_PIPELINE_MODE_VALUES = [
  "chat_completions_api",
  "responses_api",
] as const;

export type OpenAiPipelineMode = (typeof OPENAI_PIPELINE_MODE_VALUES)[number];

export const BEDROCK_API_VALUES = [
  "chat_completions",
  "anthropic_messages",
  "converse",
] as const;

export type BedrockApi = (typeof BEDROCK_API_VALUES)[number];

export interface ProviderKeyConfiguration {
  location?: string;
  models?: string;
  /** For free model: the display label showing actual provider/model (e.g., "openai/gpt-4o-mini") */
  model_label?: string;
  /** Custom LLM (OPIK-4551): JSON-encoded Map<string,string> appended to every outbound request URL */
  url_query_params?: string;
  /** Custom LLM (OPIK-4551): custom auth header name; sent alongside Authorization: Bearer unless suppressed */
  auth_header_name?: string;
  /** Custom LLM (OPIK-4551): "true" to drop the default Authorization: Bearer header */
  suppress_default_auth?: string;
  /** OpenAI (OPIK-6833): which OpenAI pipeline to route through. Backend parses case-insensitively
   * and falls back to chat_completions_api on unknown values. */
  openai_pipeline_mode?: OpenAiPipelineMode;
  bedrock_api?: BedrockApi;
}

/** Read-back sentinel for secret credential values: the backend never returns a stored secret,
 * it returns this marker instead. Submitting it back means "keep the stored value". */
export const AUTH_SECRET_SENTINEL = "__SECRET__";

export const AUTH_SEND_AS_VALUES = ["form", "json", "basic"] as const;
export type AuthSendAs = (typeof AUTH_SEND_AS_VALUES)[number];

export interface ProviderAuthCredential {
  key: string;
  value: string;
  /** Secret values are encrypted at rest and read back masked; once true it cannot be unset. */
  secret: boolean;
}

/** Dynamic token auth recipe (OPIK-7940): how to fetch a short-lived bearer before LLM calls.
 * Presence on a provider means token mode; an empty object on update clears it (back to static). */
export interface ProviderAuthConfig {
  token_url: string;
  send_as?: AuthSendAs;
  credentials: ProviderAuthCredential[];
  /** Field holding the token in the reply; dot-path for nested replies (e.g. "result.jwt"). */
  token_field?: string;
  /** Field holding the lifetime in seconds in the reply; dot-path supported. */
  expires_field?: string;
  /** Lifetime assumed when the reply doesn't state one; 0 means such tokens are not cached. */
  fallback_ttl_seconds?: number;
}

export interface BaseProviderKey {
  id: string;
  created_at: string;
  provider: PROVIDER_TYPE;
  ui_composed_provider: COMPOSED_PROVIDER_TYPE;
  // masked by the backend, or the string "null" when no key is stored
  api_key?: string;
  configuration: ProviderKeyConfiguration;
  headers?: Record<string, string>;
  auth_config?: ProviderAuthConfig;
  read_only: boolean;
}

export interface StandardProviderObject extends BaseProviderKey {
  provider: Exclude<PROVIDER_TYPE, PROVIDER_TYPE.CUSTOM | PROVIDER_TYPE.OLLAMA>;
  base_url?: never;
  provider_name?: never;
}

export interface CustomProviderObject extends BaseProviderKey {
  provider: PROVIDER_TYPE.CUSTOM;
  provider_name: string;
  base_url: string;
}

export interface OllamaProviderObject extends BaseProviderKey {
  provider: PROVIDER_TYPE.OLLAMA;
  provider_name: string;
  base_url: string;
}

export type ProviderObject =
  | StandardProviderObject
  | CustomProviderObject
  | OllamaProviderObject;

export type PartialProviderKeyUpdate = Partial<
  Omit<BaseProviderKey, "provider" | "auth_config">
> & {
  id?: string;
  provider?: PROVIDER_TYPE;
  apiKey?: string;
  base_url?: string;
  provider_name?: string;
  headers?: Record<string, string>;
  /** Full recipe to set, or an empty object to clear (switch back to static key). */
  auth_config?: ProviderAuthConfig | Record<string, never>;
};

export type ReasoningEffort =
  | "none"
  | "minimal"
  | "low"
  | "medium"
  | "high"
  | "xhigh";

// Kept out of ReasoningEffort so a Chat Completions option list cannot hold
// max: OpenAI accepts it only on the Responses API.
export type ResponsesApiOnlyReasoningEffort = "max";

export type OpenAIReasoningEffort =
  | ReasoningEffort
  | ResponsesApiOnlyReasoningEffort;

export const OPENAI_REASONING_EFFORT_VALUES = [
  "none",
  "minimal",
  "low",
  "medium",
  "high",
  "xhigh",
  "max",
] as const satisfies readonly OpenAIReasoningEffort[];

export interface LLMOpenAIConfigsType {
  temperature: number;
  maxCompletionTokens: number;
  topP: number;
  frequencyPenalty: number;
  presencePenalty: number;
  reasoningEffort?: OpenAIReasoningEffort;
  seed?: number | null;
  throttling?: number;
  maxConcurrentRequests?: number;
}

export const ANTHROPIC_THINKING_EFFORT_VALUES = [
  "low",
  "medium",
  "high",
  "xhigh",
  "max",
] as const;

export type AnthropicEffortLevel =
  (typeof ANTHROPIC_THINKING_EFFORT_VALUES)[number];

// "off" is Opik's own choice for the models that think only when asked: it sends no effort, so the
// model answers without thinking. It never reaches Anthropic as an effort.
export type AnthropicThinkingEffort = AnthropicEffortLevel | "off";

export interface LLMAnthropicConfigsType {
  temperature?: number;
  maxCompletionTokens: number;
  topP?: number;
  seed?: number | null;
  throttling?: number;
  maxConcurrentRequests?: number;
  thinkingEffort?: AnthropicThinkingEffort;
}

export interface LLMOpenRouterConfigsType {
  maxTokens: number;
  temperature: number;
  topP: number;
  topK: number;
  frequencyPenalty: number;
  presencePenalty: number;
  repetitionPenalty: number;
  minP: number;
  topA: number;
  reasoningEffort?: OpenAIReasoningEffort;
  seed?: number | null;
  throttling?: number;
  maxConcurrentRequests?: number;
}

// "auto" and "off" are Opik's own, not Google levels. Both describe what we send rather than a value
// the API accepts:
//   auto — send no thinkingConfig, so a thinking-by-default model applies its own dynamic budget
//   off  — send an explicit zero budget, for a pre-Gemini-3 model that thinks unless told not to; on
//          Gemini 3 and later, which cannot turn thinking off, send nothing (the Flash Lite models)
export type GeminiThinkingLevel =
  | "auto"
  | "off"
  | "minimal"
  | "low"
  | "medium"
  | "high";

export interface LLMGeminiConfigsType {
  temperature: number;
  maxCompletionTokens: number;
  topP: number;
  seed?: number | null;
  throttling?: number;
  maxConcurrentRequests?: number;
  thinkingLevel?: GeminiThinkingLevel;
  custom_parameters?: Record<string, unknown> | null;
}

export interface LLMVertexAIConfigsType {
  temperature: number;
  maxCompletionTokens: number;
  topP: number;
  seed?: number | null;
  thinkingLevel?: GeminiThinkingLevel;
  throttling?: number;
  maxConcurrentRequests?: number;
  custom_parameters?: Record<string, unknown> | null;
}

export interface LLMCustomConfigsType {
  temperature: number;
  maxCompletionTokens: number;
  topP: number;
  frequencyPenalty: number;
  presencePenalty: number;
  seed?: number | null;
  custom_parameters?: Record<string, unknown> | null;
  throttling?: number;
  maxConcurrentRequests?: number;
}

export type LLMPromptConfigsType =
  | Record<string, never>
  | LLMOpenAIConfigsType
  | LLMAnthropicConfigsType
  | LLMOpenRouterConfigsType
  | LLMGeminiConfigsType
  | LLMVertexAIConfigsType
  | LLMCustomConfigsType;
