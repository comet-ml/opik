import {
  HIDDEN_PROVIDER_MODELS_TYPE,
  PROVIDER_MODEL_TYPE,
  PROVIDER_MODELS_TYPE,
  PROVIDER_TYPE,
} from "@/types/providers";

/**
 * Retained static model catalogue.
 *
 * PROVIDER_MODELS is no longer read at runtime — the hook below fetches
 * /v1/private/llm/models and merges that with useOpenAICompatibleModels.
 * The constant is kept in the tree as an easy rollback handle: if the CDN
 * flow needs to be reverted in production, wiring getProviderModels back
 * to this map is a one-line change. OPIK-5022 will delete both this
 * constant and the Java enums once the registry has soaked in prod.
 */
export const PROVIDER_MODELS: PROVIDER_MODELS_TYPE = {
  [PROVIDER_TYPE.OPIK_FREE]: [
    {
      value: PROVIDER_MODEL_TYPE.OPIK_FREE_MODEL,
      label: "Free model", // This is overridden by model_label from config (e.g., "openai/gpt-4o-mini")
    },
  ],
  [PROVIDER_TYPE.OPEN_AI]: [
    {
      value: PROVIDER_MODEL_TYPE.GPT_6_3_ASTRA,
      label: "GPT 6.3 Astra",
    },
    {
      value: PROVIDER_MODEL_TYPE.GPT_6_3_ASTRA_HEALTHCARE,
      label: "GPT 6.3 Astra Healthcare",
    },
    {
      value: PROVIDER_MODEL_TYPE.GPT_6_2_ASTRA,
      label: "GPT 6.2 Astra",
    },
    {
      value: PROVIDER_MODEL_TYPE.GPT_6_2_ASTRA_HEALTHCARE,
      label: "GPT 6.2 Astra Healthcare",
    },
    {
      value: PROVIDER_MODEL_TYPE.GPT_6_2_SOL,
      label: "GPT 6.2 Sol",
    },
    {
      value: PROVIDER_MODEL_TYPE.GPT_6_2_SOL_HEALTHCARE,
      label: "GPT 6.2 Sol Healthcare",
    },
    {
      value: PROVIDER_MODEL_TYPE.GPT_6_1_SOL,
      label: "GPT 6.1 Sol",
    },
    {
      value: PROVIDER_MODEL_TYPE.GPT_6_1_SOL_HEALTHCARE,
      label: "GPT 6.1 Sol Healthcare",
    },
    {
      value: PROVIDER_MODEL_TYPE.GPT_6_1_TERRA,
      label: "GPT 6.1 Terra",
    },
    {
      value: PROVIDER_MODEL_TYPE.GPT_6_1_TERRA_HEALTHCARE,
      label: "GPT 6.1 Terra Healthcare",
    },
    {
      value: PROVIDER_MODEL_TYPE.GPT_6_ASTRA,
      label: "GPT 6 Astra",
    },
    {
      value: PROVIDER_MODEL_TYPE.GPT_6_ASTRA_HEALTHCARE,
      label: "GPT 6 Astra Healthcare",
    },
    {
      value: PROVIDER_MODEL_TYPE.GPT_6_LUNA,
      label: "GPT 6 Luna",
    },
    {
      value: PROVIDER_MODEL_TYPE.GPT_6_LUNA_HEALTHCARE,
      label: "GPT 6 Luna Healthcare",
    },
    {
      value: PROVIDER_MODEL_TYPE.GPT_6_SOL,
      label: "GPT 6 Sol",
    },
    {
      value: PROVIDER_MODEL_TYPE.GPT_5_6_LUNA,
      label: "GPT 5.6 Luna",
    },
    {
      value: PROVIDER_MODEL_TYPE.GPT_5_6_SOL,
      label: "GPT 5.6 Sol",
    },
    {
      value: PROVIDER_MODEL_TYPE.GPT_5_6_TERRA,
      label: "GPT 5.6 Terra",
    },
    {
      value: PROVIDER_MODEL_TYPE.GPT_5_5,
      label: "GPT 5.5",
    },
    {
      value: PROVIDER_MODEL_TYPE.GPT_5_4,
      label: "GPT 5.4",
    },
    {
      value: PROVIDER_MODEL_TYPE.GPT_5_4_MINI,
      label: "GPT 5.4 Mini",
    },
    {
      value: PROVIDER_MODEL_TYPE.GPT_5_4_NANO,
      label: "GPT 5.4 Nano",
    },
    {
      value: PROVIDER_MODEL_TYPE.GPT_5_2,
      label: "GPT 5.2",
    },
    {
      value: PROVIDER_MODEL_TYPE.GPT_5_1,
      label: "GPT 5.1",
    },
    {
      value: PROVIDER_MODEL_TYPE.GPT_4_1,
      label: "GPT 4.1",
    },
    {
      value: PROVIDER_MODEL_TYPE.GPT_4_1_MINI,
      label: "GPT 4.1 Mini",
    },
    {
      value: PROVIDER_MODEL_TYPE.GPT_4O,
      label: "GPT 4o",
    },
    {
      value: PROVIDER_MODEL_TYPE.GPT_4O_MINI,
      label: "GPT 4o Mini",
    },
  ],

  [PROVIDER_TYPE.ANTHROPIC]: [
    {
      value: PROVIDER_MODEL_TYPE.CLAUDE_OPUS_5_6,
      label: "Claude Opus 5.6",
    },
    {
      value: PROVIDER_MODEL_TYPE.CLAUDE_SONNET_5_6,
      label: "Claude Sonnet 5.6",
    },
    {
      value: PROVIDER_MODEL_TYPE.CLAUDE_OPUS_5_5,
      label: "Claude Opus 5.5",
    },
    {
      value: PROVIDER_MODEL_TYPE.CLAUDE_SONNET_5_5,
      label: "Claude Sonnet 5.5",
    },
    {
      value: PROVIDER_MODEL_TYPE.CLAUDE_HAIKU_5_5,
      label: "Claude Haiku 5.5",
    },
    {
      value: PROVIDER_MODEL_TYPE.CLAUDE_OPUS_5,
      label: "Claude Opus 5",
    },
    {
      value: PROVIDER_MODEL_TYPE.CLAUDE_SONNET_5,
      label: "Claude Sonnet 5",
    },
    {
      value: PROVIDER_MODEL_TYPE.CLAUDE_OPUS_4_8,
      label: "Claude Opus 4.8",
    },
    {
      value: PROVIDER_MODEL_TYPE.CLAUDE_OPUS_4_7,
      label: "Claude Opus 4.7",
    },
    {
      value: PROVIDER_MODEL_TYPE.CLAUDE_OPUS_4_6,
      label: "Claude Opus 4.6",
    },
    {
      value: PROVIDER_MODEL_TYPE.CLAUDE_SONNET_4_6,
      label: "Claude Sonnet 4.6",
    },
    {
      value: PROVIDER_MODEL_TYPE.CLAUDE_OPUS_4_5,
      label: "Claude Opus 4.5",
    },
    {
      value: PROVIDER_MODEL_TYPE.CLAUDE_HAIKU_4_5,
      label: "Claude Haiku 4.5",
    },
    {
      value: PROVIDER_MODEL_TYPE.CLAUDE_FABLE_5,
      label: "Claude Fable 5",
    },
    {
      value: PROVIDER_MODEL_TYPE.CLAUDE_FABLE_5_1,
      label: "Claude Fable 5.1",
    },
    {
      value: PROVIDER_MODEL_TYPE.CLAUDE_FABLE_5_2,
      label: "Claude Fable 5.2",
    },
    {
      value: PROVIDER_MODEL_TYPE.CLAUDE_MYTHOS_5,
      label: "Claude Mythos 5",
    },
    {
      value: PROVIDER_MODEL_TYPE.CLAUDE_MYTHOS_5_1,
      label: "Claude Mythos 5.1",
    },
  ],

  [PROVIDER_TYPE.OPEN_ROUTER]: [
    {
      value: PROVIDER_MODEL_TYPE.AION_LABS_AION_2_0,
      label: "aion-labs/aion-2.0",
    },
    {
      value: PROVIDER_MODEL_TYPE.AION_LABS_AION_3_0,
      label: "aion-labs/aion-3.0",
    },
    {
      value: PROVIDER_MODEL_TYPE.AION_LABS_AION_3_0_MINI,
      label: "aion-labs/aion-3.0-mini",
    },
    {
      value: PROVIDER_MODEL_TYPE.AION_LABS_AION_3_5,
      label: "aion-labs/aion-3.5",
    },
    {
      value: PROVIDER_MODEL_TYPE.AION_LABS_AION_3_5_MINI,
      label: "aion-labs/aion-3.5-mini",
    },
    {
      value: PROVIDER_MODEL_TYPE.AION_LABS_AION_RP_LLAMA_3_1_8B,
      label: "aion-labs/aion-rp-llama-3.1-8b",
    },
    {
      value: PROVIDER_MODEL_TYPE.AMAZON_ERGO_1_0,
      label: "amazon/ergo-1.0",
    },
    {
      value: PROVIDER_MODEL_TYPE.AMAZON_ERGO_1_0_TEE,
      label: "amazon/ergo-1.0:tee",
    },
    {
      value: PROVIDER_MODEL_TYPE.AMAZON_NOVA_2_LITE_V1,
      label: "amazon/nova-2-lite-v1",
    },
    {
      value: PROVIDER_MODEL_TYPE.AMAZON_NOVA_LITE_V1,
      label: "amazon/nova-lite-v1",
    },
    {
      value: PROVIDER_MODEL_TYPE.AMAZON_NOVA_MICRO_V1,
      label: "amazon/nova-micro-v1",
    },
    {
      value: PROVIDER_MODEL_TYPE.AMAZON_NOVA_PRO_V1,
      label: "amazon/nova-pro-v1",
    },
    {
      value: PROVIDER_MODEL_TYPE.ANTHROPIC_CLAUDE_FABLE_5,
      label: "anthropic/claude-fable-5",
    },
    {
      value: PROVIDER_MODEL_TYPE.ANTHROPIC_CLAUDE_FABLE_5_1,
      label: "anthropic/claude-fable-5.1",
    },
    {
      value: PROVIDER_MODEL_TYPE.ANTHROPIC_CLAUDE_FABLE_5_2,
      label: "anthropic/claude-fable-5.2",
    },
    {
      value: PROVIDER_MODEL_TYPE.ANTHROPIC_CLAUDE_HAIKU_4_5,
      label: "anthropic/claude-haiku-4.5",
    },
    {
      value: PROVIDER_MODEL_TYPE.ANTHROPIC_CLAUDE_HAIKU_5_5,
      label: "anthropic/claude-haiku-5.5",
    },
    {
      value: PROVIDER_MODEL_TYPE.ANTHROPIC_CLAUDE_MYTHOS_5,
      label: "anthropic/claude-mythos-5",
    },
    {
      value: PROVIDER_MODEL_TYPE.ANTHROPIC_CLAUDE_MYTHOS_5_1,
      label: "anthropic/claude-mythos-5.1",
    },
    {
      value: PROVIDER_MODEL_TYPE.ANTHROPIC_CLAUDE_MYTHOS_5_2,
      label: "anthropic/claude-mythos-5.2",
    },
    {
      value: PROVIDER_MODEL_TYPE.ANTHROPIC_CLAUDE_OPUS_4_1,
      label: "anthropic/claude-opus-4.1",
    },
    {
      value: PROVIDER_MODEL_TYPE.ANTHROPIC_CLAUDE_OPUS_4_5,
      label: "anthropic/claude-opus-4.5",
    },
    {
      value: PROVIDER_MODEL_TYPE.ANTHROPIC_CLAUDE_OPUS_4_6,
      label: "anthropic/claude-opus-4.6",
    },
    {
      value: PROVIDER_MODEL_TYPE.ANTHROPIC_CLAUDE_OPUS_4_7,
      label: "anthropic/claude-opus-4.7",
    },
    {
      value: PROVIDER_MODEL_TYPE.ANTHROPIC_CLAUDE_OPUS_4_8,
      label: "anthropic/claude-opus-4.8",
    },
    {
      value: PROVIDER_MODEL_TYPE.ANTHROPIC_CLAUDE_OPUS_5,
      label: "anthropic/claude-opus-5",
    },
    {
      value: PROVIDER_MODEL_TYPE.ANTHROPIC_CLAUDE_OPUS_5_5,
      label: "anthropic/claude-opus-5.5",
    },
    {
      value: PROVIDER_MODEL_TYPE.ANTHROPIC_CLAUDE_OPUS_5_6,
      label: "anthropic/claude-opus-5.6",
    },
    {
      value: PROVIDER_MODEL_TYPE.ANTHROPIC_CLAUDE_SONNET_4_5,
      label: "anthropic/claude-sonnet-4.5",
    },
    {
      value: PROVIDER_MODEL_TYPE.ANTHROPIC_CLAUDE_SONNET_4_6,
      label: "anthropic/claude-sonnet-4.6",
    },
    {
      value: PROVIDER_MODEL_TYPE.ANTHROPIC_CLAUDE_SONNET_5,
      label: "anthropic/claude-sonnet-5",
    },
    {
      value: PROVIDER_MODEL_TYPE.ANTHROPIC_CLAUDE_SONNET_5_5,
      label: "anthropic/claude-sonnet-5.5",
    },
    {
      value: PROVIDER_MODEL_TYPE.ANTHROPIC_CLAUDE_SONNET_5_6,
      label: "anthropic/claude-sonnet-5.6",
    },
    {
      value: PROVIDER_MODEL_TYPE.BAIDU_ERNIE_5_5_FLASH_PREVIEW,
      label: "baidu/ernie-5.5-flash-preview",
    },
    {
      value: PROVIDER_MODEL_TYPE.BAIDU_ERNIE_LIGHT_DT_1_0_INTL,
      label: "baidu/ernie-light-dt-1.0-intl",
    },
    {
      value: PROVIDER_MODEL_TYPE.BYTEDANCE_SEED_SEED_2_1_TURBO,
      label: "bytedance-seed/seed-2-1-turbo",
    },
    {
      value: PROVIDER_MODEL_TYPE.BYTEDANCE_SEED_SEED_2_0_LITE,
      label: "bytedance-seed/seed-2.0-lite",
    },
    {
      value: PROVIDER_MODEL_TYPE.BYTEDANCE_SEED_SEED_2_0_MINI,
      label: "bytedance-seed/seed-2.0-mini",
    },
    {
      value: PROVIDER_MODEL_TYPE.BYTEDANCE_UI_TARS_1_5_7B,
      label: "bytedance/ui-tars-1.5-7b",
    },
    {
      value:
        PROVIDER_MODEL_TYPE.COGNITIVECOMPUTATIONS_DOLPHIN_MISTRAL_24B_VENICE_EDITION,
      label: "cognitivecomputations/dolphin-mistral-24b-venice-edition",
    },
    {
      value: PROVIDER_MODEL_TYPE.COHERE_COMMAND_A,
      label: "cohere/command-a",
    },
    {
      value: PROVIDER_MODEL_TYPE.COHERE_COMMAND_A_PLUS,
      label: "cohere/command-a-plus",
    },
    {
      value: PROVIDER_MODEL_TYPE.COHERE_COMMAND_R_08_2024,
      label: "cohere/command-r-08-2024",
    },
    {
      value: PROVIDER_MODEL_TYPE.COHERE_COMMAND_R_PLUS_08_2024,
      label: "cohere/command-r-plus-08-2024",
    },
    {
      value: PROVIDER_MODEL_TYPE.COHERE_COMMAND_R7B_12_2024,
      label: "cohere/command-r7b-12-2024",
    },
    {
      value: PROVIDER_MODEL_TYPE.DEEPSEEK_DEEPSEEK_CHAT,
      label: "deepseek/deepseek-chat",
    },
    {
      value: PROVIDER_MODEL_TYPE.DEEPSEEK_DEEPSEEK_CHAT_V3_0324,
      label: "deepseek/deepseek-chat-v3-0324",
    },
    {
      value: PROVIDER_MODEL_TYPE.DEEPSEEK_DEEPSEEK_CHAT_V3_1,
      label: "deepseek/deepseek-chat-v3.1",
    },
    {
      value: PROVIDER_MODEL_TYPE.DEEPSEEK_DEEPSEEK_R1_0528,
      label: "deepseek/deepseek-r1-0528",
    },
    {
      value: PROVIDER_MODEL_TYPE.DEEPSEEK_DEEPSEEK_V3_1_TERMINUS,
      label: "deepseek/deepseek-v3.1-terminus",
    },
    {
      value: PROVIDER_MODEL_TYPE.DEEPSEEK_DEEPSEEK_V3_2,
      label: "deepseek/deepseek-v3.2",
    },
    {
      value: PROVIDER_MODEL_TYPE.DEEPSEEK_DEEPSEEK_V3_2_EXP,
      label: "deepseek/deepseek-v3.2-exp",
    },
    {
      value: PROVIDER_MODEL_TYPE.DEEPSEEK_DEEPSEEK_V3_2_TEE,
      label: "deepseek/deepseek-v3.2:tee",
    },
    {
      value: PROVIDER_MODEL_TYPE.DEEPSEEK_DEEPSEEK_V4_FLASH,
      label: "deepseek/deepseek-v4-flash",
    },
    {
      value: PROVIDER_MODEL_TYPE.DEEPSEEK_DEEPSEEK_V4_FLASH_0731,
      label: "deepseek/deepseek-v4-flash-0731",
    },
    {
      value: PROVIDER_MODEL_TYPE.DEEPSEEK_DEEPSEEK_V4_FLASH_VISION_EXP,
      label: "deepseek/deepseek-v4-flash-vision-exp",
    },
    {
      value: PROVIDER_MODEL_TYPE.DEEPSEEK_DEEPSEEK_V4_PRO,
      label: "deepseek/deepseek-v4-pro",
    },
    {
      value: PROVIDER_MODEL_TYPE.DEEPSEEK_DEEPSEEK_V4_PRO_0813,
      label: "deepseek/deepseek-v4-pro-0813",
    },
    {
      value: PROVIDER_MODEL_TYPE.DEEPSEEK_DEEPSEEK_V4_1_FLASH,
      label: "deepseek/deepseek-v4.1-flash",
    },
    {
      value: PROVIDER_MODEL_TYPE.DEEPSEEK_DEEPSEEK_V4_1_FLASH_1017,
      label: "deepseek/deepseek-v4.1-flash-1017",
    },
    {
      value: PROVIDER_MODEL_TYPE.DEEPSEEK_DEEPSEEK_V4_1_FLASH_1017_TEE,
      label: "deepseek/deepseek-v4.1-flash-1017:tee",
    },
    {
      value: PROVIDER_MODEL_TYPE.DEEPSEEK_DEEPSEEK_V4_1_FLASH_1214,
      label: "deepseek/deepseek-v4.1-flash-1214",
    },
    {
      value: PROVIDER_MODEL_TYPE.DEEPSEEK_DEEPSEEK_V4_1_FLASH_1214_TEE,
      label: "deepseek/deepseek-v4.1-flash-1214:tee",
    },
    {
      value: PROVIDER_MODEL_TYPE.ELORIAN_GLIMPSE,
      label: "elorian/glimpse",
    },
    {
      value: PROVIDER_MODEL_TYPE.FIREWORKS_EMBER_1,
      label: "fireworks/ember-1",
    },
    {
      value: PROVIDER_MODEL_TYPE.GOOGLE_GEMINI_2_5_FLASH_IMAGE,
      label: "google/gemini-2.5-flash-image",
    },
    {
      value: PROVIDER_MODEL_TYPE.GOOGLE_GEMINI_2_5_FLASH_LITE,
      label: "google/gemini-2.5-flash-lite",
    },
    {
      value: PROVIDER_MODEL_TYPE.GOOGLE_GEMINI_3_FLASH_PREVIEW,
      label: "google/gemini-3-flash-preview",
    },
    {
      value: PROVIDER_MODEL_TYPE.GOOGLE_GEMINI_3_PRO_IMAGE,
      label: "google/gemini-3-pro-image",
    },
    {
      value: PROVIDER_MODEL_TYPE.GOOGLE_GEMINI_3_1_FLASH_IMAGE,
      label: "google/gemini-3.1-flash-image",
    },
    {
      value: PROVIDER_MODEL_TYPE.GOOGLE_GEMINI_3_1_FLASH_LITE,
      label: "google/gemini-3.1-flash-lite",
    },
    {
      value: PROVIDER_MODEL_TYPE.GOOGLE_GEMINI_3_1_FLASH_LITE_IMAGE,
      label: "google/gemini-3.1-flash-lite-image",
    },
    {
      value: PROVIDER_MODEL_TYPE.GOOGLE_GEMINI_3_1_PRO_PREVIEW,
      label: "google/gemini-3.1-pro-preview",
    },
    {
      value: PROVIDER_MODEL_TYPE.GOOGLE_GEMINI_3_1_PRO_PREVIEW_CUSTOMTOOLS,
      label: "google/gemini-3.1-pro-preview-customtools",
    },
    {
      value: PROVIDER_MODEL_TYPE.GOOGLE_GEMINI_3_5_FLASH,
      label: "google/gemini-3.5-flash",
    },
    {
      value: PROVIDER_MODEL_TYPE.GOOGLE_GEMINI_3_5_FLASH_LITE,
      label: "google/gemini-3.5-flash-lite",
    },
    {
      value: PROVIDER_MODEL_TYPE.GOOGLE_GEMINI_3_6_FLASH,
      label: "google/gemini-3.6-flash",
    },
    {
      value: PROVIDER_MODEL_TYPE.GOOGLE_GEMINI_3_7_FLASH,
      label: "google/gemini-3.7-flash",
    },
    {
      value: PROVIDER_MODEL_TYPE.GOOGLE_GEMINI_3_8_FLASH,
      label: "google/gemini-3.8-flash",
    },
    {
      value: PROVIDER_MODEL_TYPE.GOOGLE_GEMINI_4_ARGON,
      label: "google/gemini-4-argon",
    },
    {
      value: PROVIDER_MODEL_TYPE.GOOGLE_GEMINI_4_CARBON,
      label: "google/gemini-4-carbon",
    },
    {
      value: PROVIDER_MODEL_TYPE.GOOGLE_GEMINI_4_HYDROGEN,
      label: "google/gemini-4-hydrogen",
    },
    {
      value: PROVIDER_MODEL_TYPE.GOOGLE_GEMINI_4_NEON,
      label: "google/gemini-4-neon",
    },
    {
      value: PROVIDER_MODEL_TYPE.GOOGLE_GEMINI_HELIUM,
      label: "google/gemini-helium",
    },
    {
      value: PROVIDER_MODEL_TYPE.GOOGLE_GEMINI_NANO_BANANA_2_1,
      label: "google/gemini-nano-banana-2.1",
    },
    {
      value: PROVIDER_MODEL_TYPE.GOOGLE_GEMINI_NANO_BANANA_3,
      label: "google/gemini-nano-banana-3",
    },
    {
      value: PROVIDER_MODEL_TYPE.GOOGLE_GEMINI_OMNI_1_1_FLASH,
      label: "google/gemini-omni-1.1-flash",
    },
    {
      value: PROVIDER_MODEL_TYPE.GOOGLE_GEMINI_OMNI_1_2_FLASH,
      label: "google/gemini-omni-1.2-flash",
    },
    {
      value: PROVIDER_MODEL_TYPE.GOOGLE_GEMMA_2_27B_IT,
      label: "google/gemma-2-27b-it",
    },
    {
      value: PROVIDER_MODEL_TYPE.GOOGLE_GEMMA_3_12B_IT,
      label: "google/gemma-3-12b-it",
    },
    {
      value: PROVIDER_MODEL_TYPE.GOOGLE_GEMMA_3_27B_IT,
      label: "google/gemma-3-27b-it",
    },
    {
      value: PROVIDER_MODEL_TYPE.GOOGLE_GEMMA_3_4B_IT,
      label: "google/gemma-3-4b-it",
    },
    {
      value: PROVIDER_MODEL_TYPE.GOOGLE_GEMMA_4_26B_A4B_IT,
      label: "google/gemma-4-26b-a4b-it",
    },
    {
      value: PROVIDER_MODEL_TYPE.GOOGLE_GEMMA_4_26B_A4B_IT_FREE,
      label: "google/gemma-4-26b-a4b-it:free",
    },
    {
      value: PROVIDER_MODEL_TYPE.GOOGLE_GEMMA_4_26B_A4B_IT_TEE,
      label: "google/gemma-4-26b-a4b-it:tee",
    },
    {
      value: PROVIDER_MODEL_TYPE.GOOGLE_GEMMA_4_31B_IT,
      label: "google/gemma-4-31b-it",
    },
    {
      value: PROVIDER_MODEL_TYPE.GOOGLE_GEMMA_4_31B_IT_FREE,
      label: "google/gemma-4-31b-it:free",
    },
    {
      value: PROVIDER_MODEL_TYPE.GOOGLE_GEMMA_4_31B_IT_TEE,
      label: "google/gemma-4-31b-it:tee",
    },
    {
      value: PROVIDER_MODEL_TYPE.GRYPHE_MYTHOMAX_L2_13B,
      label: "gryphe/mythomax-l2-13b",
    },
    {
      value: PROVIDER_MODEL_TYPE.IBM_GRANITE_GRANITE_4_2_8B,
      label: "ibm-granite/granite-4.2-8b",
    },
    {
      value: PROVIDER_MODEL_TYPE.INCLUSIONAI_LING_3_1_FLASH,
      label: "inclusionai/ling-3.1-flash",
    },
    {
      value: PROVIDER_MODEL_TYPE.INCLUSIONAI_LING_3_2_AIR,
      label: "inclusionai/ling-3.2-air",
    },
    {
      value: PROVIDER_MODEL_TYPE.INCLUSIONAI_LING_3_2_FLASH,
      label: "inclusionai/ling-3.2-flash",
    },
    {
      value: PROVIDER_MODEL_TYPE.INCLUSIONAI_LINGSANTE_3_1_AIR_VL,
      label: "inclusionai/lingsante-3.1-air-vl",
    },
    {
      value: PROVIDER_MODEL_TYPE.INFERENCE_NET_SCHEMATRON_V2_SMALL,
      label: "inference-net/schematron-v2-small",
    },
    {
      value: PROVIDER_MODEL_TYPE.INFERENCE_NET_SCHEMATRON_V2_TURBO,
      label: "inference-net/schematron-v2-turbo",
    },
    {
      value: PROVIDER_MODEL_TYPE.JUICE_JUICE_1,
      label: "juice/juice-1",
    },
    {
      value: PROVIDER_MODEL_TYPE.KT_MIDM_K_3_0_PRO,
      label: "kt/midm-k-3.0-pro",
    },
    {
      value: PROVIDER_MODEL_TYPE.LIQUID_LFM_2_5_24B_A2B,
      label: "liquid/lfm-2.5-24b-a2b",
    },
    {
      value: PROVIDER_MODEL_TYPE.LIQUID_LFM_3_1_7B,
      label: "liquid/lfm-3-1.7b",
    },
    {
      value: PROVIDER_MODEL_TYPE.LIQUID_LFM_3_1_7B_FREE,
      label: "liquid/lfm-3-1.7b:free",
    },
    {
      value: PROVIDER_MODEL_TYPE.META_LLAMA_LLAMA_3_1_70B_INSTRUCT,
      label: "meta-llama/llama-3.1-70b-instruct",
    },
    {
      value: PROVIDER_MODEL_TYPE.META_LLAMA_LLAMA_3_1_8B_INSTRUCT,
      label: "meta-llama/llama-3.1-8b-instruct",
    },
    {
      value: PROVIDER_MODEL_TYPE.META_LLAMA_LLAMA_3_2_3B_INSTRUCT,
      label: "meta-llama/llama-3.2-3b-instruct",
    },
    {
      value: PROVIDER_MODEL_TYPE.META_LLAMA_LLAMA_3_3_70B_INSTRUCT,
      label: "meta-llama/llama-3.3-70b-instruct",
    },
    {
      value: PROVIDER_MODEL_TYPE.META_LLAMA_LLAMA_4_MAVERICK,
      label: "meta-llama/llama-4-maverick",
    },
    {
      value: PROVIDER_MODEL_TYPE.META_LLAMA_LLAMA_4_SCOUT,
      label: "meta-llama/llama-4-scout",
    },
    {
      value: PROVIDER_MODEL_TYPE.META_MUSE_EMBER,
      label: "meta/muse-ember",
    },
    {
      value: PROVIDER_MODEL_TYPE.META_MUSE_EMBER_1_1,
      label: "meta/muse-ember-1.1",
    },
    {
      value: PROVIDER_MODEL_TYPE.META_MUSE_GLIMMER_1_5,
      label: "meta/muse-glimmer-1.5",
    },
    {
      value: PROVIDER_MODEL_TYPE.META_MUSE_GLIMMER_1_5_TEE,
      label: "meta/muse-glimmer-1.5:tee",
    },
    {
      value: PROVIDER_MODEL_TYPE.META_MUSE_GLIMMER_30B,
      label: "meta/muse-glimmer-30b",
    },
    {
      value: PROVIDER_MODEL_TYPE.META_MUSE_SPARK_1_1,
      label: "meta/muse-spark-1.1",
    },
    {
      value: PROVIDER_MODEL_TYPE.META_MUSE_SPARK_1_2,
      label: "meta/muse-spark-1.2",
    },
    {
      value: PROVIDER_MODEL_TYPE.META_MUSE_SPARK_1_3,
      label: "meta/muse-spark-1.3",
    },
    {
      value: PROVIDER_MODEL_TYPE.META_MUSE_SPARK_OPEN,
      label: "meta/muse-spark-open",
    },
    {
      value: PROVIDER_MODEL_TYPE.META_MUSE_WONDER,
      label: "meta/muse-wonder",
    },
    {
      value: PROVIDER_MODEL_TYPE.MICROSOFT_PHI_4,
      label: "microsoft/phi-4",
    },
    {
      value: PROVIDER_MODEL_TYPE.MINIMAX_MINIMAX_M2_5,
      label: "minimax/minimax-m2.5",
    },
    {
      value: PROVIDER_MODEL_TYPE.MINIMAX_MINIMAX_M2_7,
      label: "minimax/minimax-m2.7",
    },
    {
      value: PROVIDER_MODEL_TYPE.MINIMAX_MINIMAX_M3,
      label: "minimax/minimax-m3",
    },
    {
      value: PROVIDER_MODEL_TYPE.MINIMAX_MINIMAX_M3_1_FLASH,
      label: "minimax/minimax-m3.1-flash",
    },
    {
      value: PROVIDER_MODEL_TYPE.MINIMAX_MINIMAX_M4,
      label: "minimax/minimax-m4",
    },
    {
      value: PROVIDER_MODEL_TYPE.MISTRALAI_CODESTRAL_2508,
      label: "mistralai/codestral-2508",
    },
    {
      value: PROVIDER_MODEL_TYPE.MISTRALAI_MINISTRAL_14B_2512,
      label: "mistralai/ministral-14b-2512",
    },
    {
      value: PROVIDER_MODEL_TYPE.MISTRALAI_MINISTRAL_3B_2512,
      label: "mistralai/ministral-3b-2512",
    },
    {
      value: PROVIDER_MODEL_TYPE.MISTRALAI_MINISTRAL_8B_2512,
      label: "mistralai/ministral-8b-2512",
    },
    {
      value: PROVIDER_MODEL_TYPE.MISTRALAI_MISTRAL_5_FLASH,
      label: "mistralai/mistral-5-flash",
    },
    {
      value: PROVIDER_MODEL_TYPE.MISTRALAI_MISTRAL_5_NANO,
      label: "mistralai/mistral-5-nano",
    },
    {
      value: PROVIDER_MODEL_TYPE.MISTRALAI_MISTRAL_LARGE_2512,
      label: "mistralai/mistral-large-2512",
    },
    {
      value: PROVIDER_MODEL_TYPE.MISTRALAI_MISTRAL_LARGE_4_0,
      label: "mistralai/mistral-large-4-0",
    },
    {
      value: PROVIDER_MODEL_TYPE.MISTRALAI_MISTRAL_MEDIUM_3_5,
      label: "mistralai/mistral-medium-3-5",
    },
    {
      value: PROVIDER_MODEL_TYPE.MISTRALAI_MISTRAL_NEMO,
      label: "mistralai/mistral-nemo",
    },
    {
      value: PROVIDER_MODEL_TYPE.MISTRALAI_MISTRAL_NEMO_TEE,
      label: "mistralai/mistral-nemo:tee",
    },
    {
      value: PROVIDER_MODEL_TYPE.MISTRALAI_MISTRAL_SMALL_24B_INSTRUCT_2501,
      label: "mistralai/mistral-small-24b-instruct-2501",
    },
    {
      value: PROVIDER_MODEL_TYPE.MISTRALAI_MISTRAL_SMALL_2603,
      label: "mistralai/mistral-small-2603",
    },
    {
      value: PROVIDER_MODEL_TYPE.MISTRALAI_MISTRAL_SMALL_3_1_24B_INSTRUCT,
      label: "mistralai/mistral-small-3.1-24b-instruct",
    },
    {
      value: PROVIDER_MODEL_TYPE.MISTRALAI_MISTRAL_SMALL_3_2_24B_INSTRUCT,
      label: "mistralai/mistral-small-3.2-24b-instruct",
    },
    {
      value: PROVIDER_MODEL_TYPE.MISTRALAI_PIXTRAL_LARGE_2502,
      label: "mistralai/pixtral-large-2502",
    },
    {
      value: PROVIDER_MODEL_TYPE.MISTRALAI_VOXTRAL_SMALL_24B_2507,
      label: "mistralai/voxtral-small-24b-2507",
    },
    {
      value: PROVIDER_MODEL_TYPE.MOONSHOTAI_KIMI_K2_5,
      label: "moonshotai/kimi-k2.5",
    },
    {
      value: PROVIDER_MODEL_TYPE.MOONSHOTAI_KIMI_K2_6,
      label: "moonshotai/kimi-k2.6",
    },
    {
      value: PROVIDER_MODEL_TYPE.MOONSHOTAI_KIMI_K2_7_CODE,
      label: "moonshotai/kimi-k2.7-code",
    },
    {
      value: PROVIDER_MODEL_TYPE.MOONSHOTAI_KIMI_K3,
      label: "moonshotai/kimi-k3",
    },
    {
      value: PROVIDER_MODEL_TYPE.MOONSHOTAI_KIMI_K3_1_PRO,
      label: "moonshotai/kimi-k3.1-pro",
    },
    {
      value: PROVIDER_MODEL_TYPE.MOONSHOTAI_KIMI_K3_1_PRO_TEE,
      label: "moonshotai/kimi-k3.1-pro:tee",
    },
    {
      value: PROVIDER_MODEL_TYPE.MOONSHOTAI_KIMI_K3_2_FLASH,
      label: "moonshotai/kimi-k3.2-flash",
    },
    {
      value: PROVIDER_MODEL_TYPE.MORPH_MORPH_V3_FAST,
      label: "morph/morph-v3-fast",
    },
    {
      value: PROVIDER_MODEL_TYPE.MORPH_MORPH_V3_LARGE,
      label: "morph/morph-v3-large",
    },
    {
      value: PROVIDER_MODEL_TYPE.MOTIF_TECHNOLOGIES_MOTIF_3,
      label: "motif-technologies/motif-3",
    },
    {
      value: PROVIDER_MODEL_TYPE.NEX_AGI_NEX_IC,
      label: "nex-agi/nex-ic",
    },
    {
      value:
        PROVIDER_MODEL_TYPE.NVIDIA_NEMOTRON_3_NANO_OMNI_30B_A3B_REASONING_FREE,
      label: "nvidia/nemotron-3-nano-omni-30b-a3b-reasoning:free",
    },
    {
      value: PROVIDER_MODEL_TYPE.NVIDIA_NEMOTRON_3_SUPER_120B_A12B,
      label: "nvidia/nemotron-3-super-120b-a12b",
    },
    {
      value: PROVIDER_MODEL_TYPE.NVIDIA_NEMOTRON_3_ULTRA_550B_A55B,
      label: "nvidia/nemotron-3-ultra-550b-a55b",
    },
    {
      value: PROVIDER_MODEL_TYPE.NVIDIA_NEMOTRON_3_ULTRA_550B_A55B_FREE,
      label: "nvidia/nemotron-3-ultra-550b-a55b:free",
    },
    {
      value: PROVIDER_MODEL_TYPE.NVIDIA_NEMOTRON_3_5_LIGHTNING,
      label: "nvidia/nemotron-3.5-lightning",
    },
    {
      value: PROVIDER_MODEL_TYPE.NVIDIA_NEMOTRON_3_5_LIGHTNING_FREE,
      label: "nvidia/nemotron-3.5-lightning:free",
    },
    {
      value: PROVIDER_MODEL_TYPE.NVIDIA_NEMOTRON_3_5_SUPER_VL,
      label: "nvidia/nemotron-3.5-super-vl",
    },
    {
      value: PROVIDER_MODEL_TYPE.NVIDIA_NEMOTRON_3_5_SUPER_VL_FREE,
      label: "nvidia/nemotron-3.5-super-vl:free",
    },
    {
      value: PROVIDER_MODEL_TYPE.NVIDIA_SWITCHYARD,
      label: "nvidia/switchyard",
    },
    {
      value: PROVIDER_MODEL_TYPE.OPENAI_GPT_4_1,
      label: "openai/gpt-4.1",
    },
    {
      value: PROVIDER_MODEL_TYPE.OPENAI_GPT_4_1_MINI,
      label: "openai/gpt-4.1-mini",
    },
    {
      value: PROVIDER_MODEL_TYPE.OPENAI_GPT_4_1_NANO,
      label: "openai/gpt-4.1-nano",
    },
    {
      value: PROVIDER_MODEL_TYPE.OPENAI_GPT_4O,
      label: "openai/gpt-4o",
    },
    {
      value: PROVIDER_MODEL_TYPE.OPENAI_GPT_4O_2024_05_13,
      label: "openai/gpt-4o-2024-05-13",
    },
    {
      value: PROVIDER_MODEL_TYPE.OPENAI_GPT_4O_2024_08_06,
      label: "openai/gpt-4o-2024-08-06",
    },
    {
      value: PROVIDER_MODEL_TYPE.OPENAI_GPT_4O_2024_11_20,
      label: "openai/gpt-4o-2024-11-20",
    },
    {
      value: PROVIDER_MODEL_TYPE.OPENAI_GPT_4O_MINI,
      label: "openai/gpt-4o-mini",
    },
    {
      value: PROVIDER_MODEL_TYPE.OPENAI_GPT_4O_MINI_2024_07_18,
      label: "openai/gpt-4o-mini-2024-07-18",
    },
    {
      value: PROVIDER_MODEL_TYPE.OPENAI_GPT_5,
      label: "openai/gpt-5",
    },
    {
      value: PROVIDER_MODEL_TYPE.OPENAI_GPT_5_MINI,
      label: "openai/gpt-5-mini",
    },
    {
      value: PROVIDER_MODEL_TYPE.OPENAI_GPT_5_NANO,
      label: "openai/gpt-5-nano",
    },
    {
      value: PROVIDER_MODEL_TYPE.OPENAI_GPT_5_1,
      label: "openai/gpt-5.1",
    },
    {
      value: PROVIDER_MODEL_TYPE.OPENAI_GPT_5_1_CODEX,
      label: "openai/gpt-5.1-codex",
    },
    {
      value: PROVIDER_MODEL_TYPE.OPENAI_GPT_5_1_CODEX_MAX,
      label: "openai/gpt-5.1-codex-max",
    },
    {
      value: PROVIDER_MODEL_TYPE.OPENAI_GPT_5_1_CODEX_MINI,
      label: "openai/gpt-5.1-codex-mini",
    },
    {
      value: PROVIDER_MODEL_TYPE.OPENAI_GPT_5_2,
      label: "openai/gpt-5.2",
    },
    {
      value: PROVIDER_MODEL_TYPE.OPENAI_GPT_5_2_CODEX,
      label: "openai/gpt-5.2-codex",
    },
    {
      value: PROVIDER_MODEL_TYPE.OPENAI_GPT_5_2_PRO,
      label: "openai/gpt-5.2-pro",
    },
    {
      value: PROVIDER_MODEL_TYPE.OPENAI_GPT_5_3_CODEX,
      label: "openai/gpt-5.3-codex",
    },
    {
      value: PROVIDER_MODEL_TYPE.OPENAI_GPT_5_4,
      label: "openai/gpt-5.4",
    },
    {
      value: PROVIDER_MODEL_TYPE.OPENAI_GPT_5_4_IMAGE_2,
      label: "openai/gpt-5.4-image-2",
    },
    {
      value: PROVIDER_MODEL_TYPE.OPENAI_GPT_5_4_MINI,
      label: "openai/gpt-5.4-mini",
    },
    {
      value: PROVIDER_MODEL_TYPE.OPENAI_GPT_5_4_NANO,
      label: "openai/gpt-5.4-nano",
    },
    {
      value: PROVIDER_MODEL_TYPE.OPENAI_GPT_5_4_PRO,
      label: "openai/gpt-5.4-pro",
    },
    {
      value: PROVIDER_MODEL_TYPE.OPENAI_GPT_5_5,
      label: "openai/gpt-5.5",
    },
    {
      value: PROVIDER_MODEL_TYPE.OPENAI_GPT_5_5_PRO,
      label: "openai/gpt-5.5-pro",
    },
    {
      value: PROVIDER_MODEL_TYPE.OPENAI_GPT_5_6_CYBER,
      label: "openai/gpt-5.6-cyber",
    },
    {
      value: PROVIDER_MODEL_TYPE.OPENAI_GPT_5_6_LUNA,
      label: "openai/gpt-5.6-luna",
    },
    {
      value: PROVIDER_MODEL_TYPE.OPENAI_GPT_5_6_LUNA_PRO,
      label: "openai/gpt-5.6-luna-pro",
    },
    {
      value: PROVIDER_MODEL_TYPE.OPENAI_GPT_5_6_SOL,
      label: "openai/gpt-5.6-sol",
    },
    {
      value: PROVIDER_MODEL_TYPE.OPENAI_GPT_5_6_SOL_PRO,
      label: "openai/gpt-5.6-sol-pro",
    },
    {
      value: PROVIDER_MODEL_TYPE.OPENAI_GPT_5_6_TERRA,
      label: "openai/gpt-5.6-terra",
    },
    {
      value: PROVIDER_MODEL_TYPE.OPENAI_GPT_5_6_TERRA_PRO,
      label: "openai/gpt-5.6-terra-pro",
    },
    {
      value: PROVIDER_MODEL_TYPE.OPENAI_GPT_6_ASTRA,
      label: "openai/gpt-6-astra",
    },
    {
      value: PROVIDER_MODEL_TYPE.OPENAI_GPT_6_ASTRA_PRO,
      label: "openai/gpt-6-astra-pro",
    },
    {
      value: PROVIDER_MODEL_TYPE.OPENAI_GPT_6_LUNA,
      label: "openai/gpt-6-luna",
    },
    {
      value: PROVIDER_MODEL_TYPE.OPENAI_GPT_6_LUNA_PRO,
      label: "openai/gpt-6-luna-pro",
    },
    {
      value: PROVIDER_MODEL_TYPE.OPENAI_GPT_6_SOL,
      label: "openai/gpt-6-sol",
    },
    {
      value: PROVIDER_MODEL_TYPE.OPENAI_GPT_6_SOL_PRO,
      label: "openai/gpt-6-sol-pro",
    },
    {
      value: PROVIDER_MODEL_TYPE.OPENAI_GPT_6_1_SOL,
      label: "openai/gpt-6.1-sol",
    },
    {
      value: PROVIDER_MODEL_TYPE.OPENAI_GPT_6_1_SOL_PRO,
      label: "openai/gpt-6.1-sol-pro",
    },
    {
      value: PROVIDER_MODEL_TYPE.OPENAI_GPT_6_1_TERRA,
      label: "openai/gpt-6.1-terra",
    },
    {
      value: PROVIDER_MODEL_TYPE.OPENAI_GPT_6_1_TERRA_PRO,
      label: "openai/gpt-6.1-terra-pro",
    },
    {
      value: PROVIDER_MODEL_TYPE.OPENAI_GPT_6_2_ASTRA,
      label: "openai/gpt-6.2-astra",
    },
    {
      value: PROVIDER_MODEL_TYPE.OPENAI_GPT_6_2_ASTRA_PRO,
      label: "openai/gpt-6.2-astra-pro",
    },
    {
      value: PROVIDER_MODEL_TYPE.OPENAI_GPT_6_2_CYBER,
      label: "openai/gpt-6.2-cyber",
    },
    {
      value: PROVIDER_MODEL_TYPE.OPENAI_GPT_6_2_SOL,
      label: "openai/gpt-6.2-sol",
    },
    {
      value: PROVIDER_MODEL_TYPE.OPENAI_GPT_6_2_SOL_PRO,
      label: "openai/gpt-6.2-sol-pro",
    },
    {
      value: PROVIDER_MODEL_TYPE.OPENAI_GPT_6_3_ASTRA,
      label: "openai/gpt-6.3-astra",
    },
    {
      value: PROVIDER_MODEL_TYPE.OPENAI_GPT_CHAT_LATEST,
      label: "openai/gpt-chat-latest",
    },
    {
      value: PROVIDER_MODEL_TYPE.OPENAI_GPT_OSS_120B,
      label: "openai/gpt-oss-120b",
    },
    {
      value: PROVIDER_MODEL_TYPE.OPENAI_GPT_OSS_120B_TEE,
      label: "openai/gpt-oss-120b:tee",
    },
    {
      value: PROVIDER_MODEL_TYPE.OPENAI_GPT_OSS_20B,
      label: "openai/gpt-oss-20b",
    },
    {
      value: PROVIDER_MODEL_TYPE.OPENAI_GPT_OSS_SAFEGUARD_20B,
      label: "openai/gpt-oss-safeguard-20b",
    },
    {
      value: PROVIDER_MODEL_TYPE.OPENROUTER_AUTO,
      label: "openrouter/auto",
    },
    {
      value: PROVIDER_MODEL_TYPE.OPENROUTER_AUTO_BETA,
      label: "openrouter/auto-beta",
    },
    {
      value: PROVIDER_MODEL_TYPE.OPENROUTER_AUTO_CODE,
      label: "openrouter/auto-code",
    },
    {
      value: PROVIDER_MODEL_TYPE.OPENROUTER_FREE,
      label: "openrouter/free",
    },
    {
      value: PROVIDER_MODEL_TYPE.OPENROUTER_FUSION,
      label: "openrouter/fusion",
    },
    {
      value: PROVIDER_MODEL_TYPE.OPENROUTER_PARETO_CODE,
      label: "openrouter/pareto-code",
    },
    {
      value: PROVIDER_MODEL_TYPE.PARTICLE_AI_PARTICLE_1,
      label: "particle-ai/particle-1",
    },
    {
      value: PROVIDER_MODEL_TYPE.PARTICLE_AI_PARTICLE_1_FREE,
      label: "particle-ai/particle-1:free",
    },
    {
      value: PROVIDER_MODEL_TYPE.PERCEPTRON_PERCEPTRON_MK1,
      label: "perceptron/perceptron-mk1",
    },
    {
      value: PROVIDER_MODEL_TYPE.PERCEPTRON_PERCEPTRON_MK1_5,
      label: "perceptron/perceptron-mk1.5",
    },
    {
      value: PROVIDER_MODEL_TYPE.PERPLEXITY_SONAR,
      label: "perplexity/sonar",
    },
    {
      value: PROVIDER_MODEL_TYPE.PERPLEXITY_SONAR_DEEP_RESEARCH,
      label: "perplexity/sonar-deep-research",
    },
    {
      value: PROVIDER_MODEL_TYPE.PERPLEXITY_SONAR_PRO,
      label: "perplexity/sonar-pro",
    },
    {
      value: PROVIDER_MODEL_TYPE.PERPLEXITY_SONAR_PRO_SEARCH,
      label: "perplexity/sonar-pro-search",
    },
    {
      value: PROVIDER_MODEL_TYPE.PERPLEXITY_SONAR_REASONING_PRO,
      label: "perplexity/sonar-reasoning-pro",
    },
    {
      value: PROVIDER_MODEL_TYPE.PRIME_INTELLECT_INTELLECT_4,
      label: "prime-intellect/intellect-4",
    },
    {
      value: PROVIDER_MODEL_TYPE.PRIME_INTELLECT_INTELLECT_4_FREE,
      label: "prime-intellect/intellect-4:free",
    },
    {
      value: PROVIDER_MODEL_TYPE.PRISM_ML_TERNARY_BONSAI_2_27B,
      label: "prism-ml/ternary-bonsai-2-27b",
    },
    {
      value: PROVIDER_MODEL_TYPE.PRISM_ML_TERNARY_BONSAI_2_9B,
      label: "prism-ml/ternary-bonsai-2-9b",
    },
    {
      value: PROVIDER_MODEL_TYPE.QWEN_QWEN_2_5_72B_INSTRUCT,
      label: "qwen/qwen-2.5-72b-instruct",
    },
    {
      value: PROVIDER_MODEL_TYPE.QWEN_QWEN_2_5_CODER_32B_INSTRUCT,
      label: "qwen/qwen-2.5-coder-32b-instruct",
    },
    {
      value: PROVIDER_MODEL_TYPE.QWEN_QWEN_PLUS,
      label: "qwen/qwen-plus",
    },
    {
      value: PROVIDER_MODEL_TYPE.QWEN_QWEN2_5_VL_72B_INSTRUCT,
      label: "qwen/qwen2.5-vl-72b-instruct",
    },
    {
      value: PROVIDER_MODEL_TYPE.QWEN_QWEN3_14B,
      label: "qwen/qwen3-14b",
    },
    {
      value: PROVIDER_MODEL_TYPE.QWEN_QWEN3_235B_A22B_2507,
      label: "qwen/qwen3-235b-a22b-2507",
    },
    {
      value: PROVIDER_MODEL_TYPE.QWEN_QWEN3_30B_A3B,
      label: "qwen/qwen3-30b-a3b",
    },
    {
      value: PROVIDER_MODEL_TYPE.QWEN_QWEN3_30B_A3B_INSTRUCT_2507,
      label: "qwen/qwen3-30b-a3b-instruct-2507",
    },
    {
      value: PROVIDER_MODEL_TYPE.QWEN_QWEN3_30B_A3B_INSTRUCT_2507_TEE,
      label: "qwen/qwen3-30b-a3b-instruct-2507:tee",
    },
    {
      value: PROVIDER_MODEL_TYPE.QWEN_QWEN3_32B,
      label: "qwen/qwen3-32b",
    },
    {
      value: PROVIDER_MODEL_TYPE.QWEN_QWEN3_CODER,
      label: "qwen/qwen3-coder",
    },
    {
      value: PROVIDER_MODEL_TYPE.QWEN_QWEN3_CODER_30B_A3B_INSTRUCT,
      label: "qwen/qwen3-coder-30b-a3b-instruct",
    },
    {
      value: PROVIDER_MODEL_TYPE.QWEN_QWEN3_CODER_FLASH,
      label: "qwen/qwen3-coder-flash",
    },
    {
      value: PROVIDER_MODEL_TYPE.QWEN_QWEN3_CODER_NEXT,
      label: "qwen/qwen3-coder-next",
    },
    {
      value: PROVIDER_MODEL_TYPE.QWEN_QWEN3_CODER_NEXT_TEE,
      label: "qwen/qwen3-coder-next:tee",
    },
    {
      value: PROVIDER_MODEL_TYPE.QWEN_QWEN3_NEXT_80B_A3B_INSTRUCT,
      label: "qwen/qwen3-next-80b-a3b-instruct",
    },
    {
      value: PROVIDER_MODEL_TYPE.QWEN_QWEN3_VL_235B_A22B_INSTRUCT,
      label: "qwen/qwen3-vl-235b-a22b-instruct",
    },
    {
      value: PROVIDER_MODEL_TYPE.QWEN_QWEN3_VL_30B_A3B_INSTRUCT,
      label: "qwen/qwen3-vl-30b-a3b-instruct",
    },
    {
      value: PROVIDER_MODEL_TYPE.QWEN_QWEN3_VL_30B_A3B_INSTRUCT_TEE,
      label: "qwen/qwen3-vl-30b-a3b-instruct:tee",
    },
    {
      value: PROVIDER_MODEL_TYPE.QWEN_QWEN3_VL_8B_INSTRUCT,
      label: "qwen/qwen3-vl-8b-instruct",
    },
    {
      value: PROVIDER_MODEL_TYPE.QWEN_QWEN3_5_122B_A10B,
      label: "qwen/qwen3.5-122b-a10b",
    },
    {
      value: PROVIDER_MODEL_TYPE.QWEN_QWEN3_5_27B,
      label: "qwen/qwen3.5-27b",
    },
    {
      value: PROVIDER_MODEL_TYPE.QWEN_QWEN3_5_27B_TEE,
      label: "qwen/qwen3.5-27b:tee",
    },
    {
      value: PROVIDER_MODEL_TYPE.QWEN_QWEN3_5_35B_A3B,
      label: "qwen/qwen3.5-35b-a3b",
    },
    {
      value: PROVIDER_MODEL_TYPE.QWEN_QWEN3_5_397B_A17B,
      label: "qwen/qwen3.5-397b-a17b",
    },
    {
      value: PROVIDER_MODEL_TYPE.QWEN_QWEN3_5_9B,
      label: "qwen/qwen3.5-9b",
    },
    {
      value: PROVIDER_MODEL_TYPE.QWEN_QWEN3_5_FLASH_02_23,
      label: "qwen/qwen3.5-flash-02-23",
    },
    {
      value: PROVIDER_MODEL_TYPE.QWEN_QWEN3_5_PLUS_02_15,
      label: "qwen/qwen3.5-plus-02-15",
    },
    {
      value: PROVIDER_MODEL_TYPE.QWEN_QWEN3_5_PLUS_20260420,
      label: "qwen/qwen3.5-plus-20260420",
    },
    {
      value: PROVIDER_MODEL_TYPE.QWEN_QWEN3_6_27B,
      label: "qwen/qwen3.6-27b",
    },
    {
      value: PROVIDER_MODEL_TYPE.QWEN_QWEN3_6_27B_TEE,
      label: "qwen/qwen3.6-27b:tee",
    },
    {
      value: PROVIDER_MODEL_TYPE.QWEN_QWEN3_6_35B_A3B,
      label: "qwen/qwen3.6-35b-a3b",
    },
    {
      value: PROVIDER_MODEL_TYPE.QWEN_QWEN3_6_FLASH,
      label: "qwen/qwen3.6-flash",
    },
    {
      value: PROVIDER_MODEL_TYPE.QWEN_QWEN3_6_PLUS,
      label: "qwen/qwen3.6-plus",
    },
    {
      value: PROVIDER_MODEL_TYPE.QWEN_QWEN3_7_FLASH,
      label: "qwen/qwen3.7-flash",
    },
    {
      value: PROVIDER_MODEL_TYPE.QWEN_QWEN3_7_MAX,
      label: "qwen/qwen3.7-max",
    },
    {
      value: PROVIDER_MODEL_TYPE.QWEN_QWEN3_7_PLUS,
      label: "qwen/qwen3.7-plus",
    },
    {
      value: PROVIDER_MODEL_TYPE.QWEN_QWEN3_8_2_4T_A95B,
      label: "qwen/qwen3.8-2.4t-a95b",
    },
    {
      value: PROVIDER_MODEL_TYPE.QWEN_QWEN3_8_27B,
      label: "qwen/qwen3.8-27b",
    },
    {
      value: PROVIDER_MODEL_TYPE.QWEN_QWEN3_8_27B_TEE,
      label: "qwen/qwen3.8-27b:tee",
    },
    {
      value: PROVIDER_MODEL_TYPE.QWEN_QWEN3_8_FLASH,
      label: "qwen/qwen3.8-flash",
    },
    {
      value: PROVIDER_MODEL_TYPE.QWEN_QWEN3_8_MAX_0902,
      label: "qwen/qwen3.8-max-0902",
    },
    {
      value: PROVIDER_MODEL_TYPE.QWEN_QWEN3_8_MAX_PRIME,
      label: "qwen/qwen3.8-max-prime",
    },
    {
      value: PROVIDER_MODEL_TYPE.QWEN_QWEN3_8_OMNI_FLASH,
      label: "qwen/qwen3.8-omni-flash",
    },
    {
      value: PROVIDER_MODEL_TYPE.QWEN_QWEN4_35B_A3B,
      label: "qwen/qwen4-35b-a3b",
    },
    {
      value: PROVIDER_MODEL_TYPE.QWEN_QWEN4_35B_A3B_TEE,
      label: "qwen/qwen4-35b-a3b:tee",
    },
    {
      value: PROVIDER_MODEL_TYPE.QWEN_QWEN4_MAX,
      label: "qwen/qwen4-max",
    },
    {
      value: PROVIDER_MODEL_TYPE.RADIXARK_DAISYROSE_27B,
      label: "radixark/daisyrose-27b",
    },
    {
      value: PROVIDER_MODEL_TYPE.RECURSIVE_FLINT_V1_1_FREE,
      label: "recursive/flint-v1.1:free",
    },
    {
      value: PROVIDER_MODEL_TYPE.REFLECTION_BEAM_1_0_501B_A23B,
      label: "reflection/beam-1.0-501b-a23b",
    },
    {
      value: PROVIDER_MODEL_TYPE.REKAAI_REKA_EDGE,
      label: "rekaai/reka-edge",
    },
    {
      value: PROVIDER_MODEL_TYPE.REKAAI_REKA_FLASH_3,
      label: "rekaai/reka-flash-3",
    },
    {
      value: PROVIDER_MODEL_TYPE.RELACE_RELACE_SEARCH,
      label: "relace/relace-search",
    },
    {
      value: PROVIDER_MODEL_TYPE.RICURSIVEAI_RIPPLE_65B_PREVIEW,
      label: "ricursiveai/ripple-65b-preview",
    },
    {
      value: PROVIDER_MODEL_TYPE.SAKANA_FUGU_MAX,
      label: "sakana/fugu-max",
    },
    {
      value: PROVIDER_MODEL_TYPE.SAKANA_FUGU_ULTRA,
      label: "sakana/fugu-ultra",
    },
    {
      value: PROVIDER_MODEL_TYPE.SAKANA_FUGU_ULTRA_V2,
      label: "sakana/fugu-ultra-v2",
    },
    {
      value: PROVIDER_MODEL_TYPE.SAKANA_SAKANA_NAMAZU,
      label: "sakana/sakana-namazu",
    },
    {
      value: PROVIDER_MODEL_TYPE.SAO10K_L3_LUNARIS_8B,
      label: "sao10k/l3-lunaris-8b",
    },
    {
      value: PROVIDER_MODEL_TYPE.SCALEDOWN_EXTRACT,
      label: "scaledown/extract",
    },
    {
      value: PROVIDER_MODEL_TYPE.SCALEDOWN_SUMMARIZE,
      label: "scaledown/summarize",
    },
    {
      value: PROVIDER_MODEL_TYPE.SCALEDOWN_TOOLCALL_FAST,
      label: "scaledown/toolcall-fast",
    },
    {
      value: PROVIDER_MODEL_TYPE.SCALEDOWN_TOOLCALL_FREE,
      label: "scaledown/toolcall:free",
    },
    {
      value: PROVIDER_MODEL_TYPE.STEPFUN_STEP_3_7_FLASH,
      label: "stepfun/step-3.7-flash",
    },
    {
      value: PROVIDER_MODEL_TYPE.STEPFUN_STEP_5,
      label: "stepfun/step-5",
    },
    {
      value: PROVIDER_MODEL_TYPE.SUBQUADRATIC_SUBQ_SAVANT_1_5,
      label: "subquadratic/subq-savant-1.5",
    },
    {
      value: PROVIDER_MODEL_TYPE.TENCENT_HY_MT2_1_8B,
      label: "tencent/hy-mt2-1.8b",
    },
    {
      value: PROVIDER_MODEL_TYPE.TENCENT_HY_MT2_30B_A3B,
      label: "tencent/hy-mt2-30b-a3b",
    },
    {
      value: PROVIDER_MODEL_TYPE.TENCENT_HY_MT2_7B,
      label: "tencent/hy-mt2-7b",
    },
    {
      value: PROVIDER_MODEL_TYPE.TENCENT_HY4,
      label: "tencent/hy4",
    },
    {
      value: PROVIDER_MODEL_TYPE.TENCENT_HY4_FLASH,
      label: "tencent/hy4-flash",
    },
    {
      value: PROVIDER_MODEL_TYPE.TENCENT_HY4_1_FLASH,
      label: "tencent/hy4.1-flash",
    },
    {
      value: PROVIDER_MODEL_TYPE.TENCENT_HY4_1_FLASH_TEE,
      label: "tencent/hy4.1-flash:tee",
    },
    {
      value: PROVIDER_MODEL_TYPE.THEDRUMMER_CYDONIA_24B_V4_1,
      label: "thedrummer/cydonia-24b-v4.1",
    },
    {
      value: PROVIDER_MODEL_TYPE.THEDRUMMER_SKYFALL_36B_V2,
      label: "thedrummer/skyfall-36b-v2",
    },
    {
      value: PROVIDER_MODEL_TYPE.THEDRUMMER_UNSLOPNEMO_12B,
      label: "thedrummer/unslopnemo-12b",
    },
    {
      value: PROVIDER_MODEL_TYPE.THINKINGMACHINES_INKLING,
      label: "thinkingmachines/inkling",
    },
    {
      value: PROVIDER_MODEL_TYPE.THINKINGMACHINES_INKLING_2_MINI,
      label: "thinkingmachines/inkling-2-mini",
    },
    {
      value: PROVIDER_MODEL_TYPE.THINKINGMACHINES_INKLING_2_MINI_TEE,
      label: "thinkingmachines/inkling-2-mini:tee",
    },
    {
      value: PROVIDER_MODEL_TYPE.THINKINGMACHINES_INKLING_2_SMALL,
      label: "thinkingmachines/inkling-2-small",
    },
    {
      value: PROVIDER_MODEL_TYPE.THINKINGMACHINES_INKLING_2_SMALL_TEE,
      label: "thinkingmachines/inkling-2-small:tee",
    },
    {
      value: PROVIDER_MODEL_TYPE.TNGTECH_DEEPSEEK_R1T2_CHIMERA,
      label: "tngtech/deepseek-r1t2-chimera",
    },
    {
      value: PROVIDER_MODEL_TYPE.TYPESAFE_JEV_ROUTER,
      label: "typesafe/jev-router",
    },
    {
      value: PROVIDER_MODEL_TYPE.UPSTAGE_SOLAR_MINI_4_5,
      label: "upstage/solar-mini-4-5",
    },
    {
      value: PROVIDER_MODEL_TYPE.UPSTAGE_SOLAR_PRO_4_CONTRIBUTOR,
      label: "upstage/solar-pro-4-contributor",
    },
    {
      value: PROVIDER_MODEL_TYPE.UPSTAGE_SOLAR_PRO4,
      label: "upstage/solar-pro4",
    },
    {
      value: PROVIDER_MODEL_TYPE.WRITER_PALMYRA_X5,
      label: "writer/palmyra-x5",
    },
    {
      value: PROVIDER_MODEL_TYPE.X_AI_GROK_4_20,
      label: "x-ai/grok-4.20",
    },
    {
      value: PROVIDER_MODEL_TYPE.X_AI_GROK_4_20_MULTI_AGENT,
      label: "x-ai/grok-4.20-multi-agent",
    },
    {
      value: PROVIDER_MODEL_TYPE.X_AI_GROK_4_3,
      label: "x-ai/grok-4.3",
    },
    {
      value: PROVIDER_MODEL_TYPE.X_AI_GROK_4_5,
      label: "x-ai/grok-4.5",
    },
    {
      value: PROVIDER_MODEL_TYPE.X_AI_GROK_4_6,
      label: "x-ai/grok-4.6",
    },
    {
      value: PROVIDER_MODEL_TYPE.X_AI_GROK_4_7,
      label: "x-ai/grok-4.7",
    },
    {
      value: PROVIDER_MODEL_TYPE.XIAOMI_MIMO_V2_6_FLASH,
      label: "xiaomi/mimo-v2.6-flash",
    },
    {
      value: PROVIDER_MODEL_TYPE.XIAOMI_MIMO_V2_6_FLASH_MOPD,
      label: "xiaomi/mimo-v2.6-flash-mopd",
    },
    {
      value: PROVIDER_MODEL_TYPE.XIAOMI_MIMO_V2_6_PRO,
      label: "xiaomi/mimo-v2.6-pro",
    },
    {
      value: PROVIDER_MODEL_TYPE.XIAOMI_MIMO_V2_6_PRO_ULTRASPEED,
      label: "xiaomi/mimo-v2.6-pro-ultraspeed",
    },
    {
      value: PROVIDER_MODEL_TYPE.Z_AI_GLM_4_5_AIR,
      label: "z-ai/glm-4.5-air",
    },
    {
      value: PROVIDER_MODEL_TYPE.Z_AI_GLM_4_6,
      label: "z-ai/glm-4.6",
    },
    {
      value: PROVIDER_MODEL_TYPE.Z_AI_GLM_4_6V,
      label: "z-ai/glm-4.6v",
    },
    {
      value: PROVIDER_MODEL_TYPE.Z_AI_GLM_4_7,
      label: "z-ai/glm-4.7",
    },
    {
      value: PROVIDER_MODEL_TYPE.Z_AI_GLM_4_7_FLASH,
      label: "z-ai/glm-4.7-flash",
    },
    {
      value: PROVIDER_MODEL_TYPE.Z_AI_GLM_5,
      label: "z-ai/glm-5",
    },
    {
      value: PROVIDER_MODEL_TYPE.Z_AI_GLM_5_1,
      label: "z-ai/glm-5.1",
    },
    {
      value: PROVIDER_MODEL_TYPE.Z_AI_GLM_5_1_TEE,
      label: "z-ai/glm-5.1:tee",
    },
    {
      value: PROVIDER_MODEL_TYPE.Z_AI_GLM_5_2,
      label: "z-ai/glm-5.2",
    },
    {
      value: PROVIDER_MODEL_TYPE.Z_AI_GLM_5_3,
      label: "z-ai/glm-5.3",
    },
    {
      value: PROVIDER_MODEL_TYPE.Z_AI_GLM_5_3_FLASH,
      label: "z-ai/glm-5.3-flash",
    },
    {
      value: PROVIDER_MODEL_TYPE.Z_AI_GLM_5_3_FLASH_TEE,
      label: "z-ai/glm-5.3-flash:tee",
    },
    {
      value: PROVIDER_MODEL_TYPE.Z_AI_GLM_5_3_FLASHX,
      label: "z-ai/glm-5.3-flashx",
    },
    {
      value: PROVIDER_MODEL_TYPE.Z_AI_GLM_5_3_FLASHX_LEGAL,
      label: "z-ai/glm-5.3-flashx-legal",
    },
    {
      value: PROVIDER_MODEL_TYPE.Z_AI_GLM_5_3_PRIME,
      label: "z-ai/glm-5.3-prime",
    },
    {
      value: PROVIDER_MODEL_TYPE.Z_AI_GLM_5_3_FREE,
      label: "z-ai/glm-5.3:free",
    },
    {
      value: PROVIDER_MODEL_TYPE.Z_AI_GLM_5_3_TEE,
      label: "z-ai/glm-5.3:tee",
    },
    {
      value: PROVIDER_MODEL_TYPE.Z_AI_GLM_5_4,
      label: "z-ai/glm-5.4",
    },
    {
      value: PROVIDER_MODEL_TYPE.Z_AI_GLM_5V_TURBO,
      label: "z-ai/glm-5v-turbo",
    },
    {
      value: PROVIDER_MODEL_TYPE.ANTHROPIC_CLAUDE_FABLE_LATEST,
      label: "~anthropic/claude-fable-latest",
    },
    {
      value: PROVIDER_MODEL_TYPE.ANTHROPIC_CLAUDE_HAIKU_LATEST,
      label: "~anthropic/claude-haiku-latest",
    },
    {
      value: PROVIDER_MODEL_TYPE.ANTHROPIC_CLAUDE_OPUS_LATEST,
      label: "~anthropic/claude-opus-latest",
    },
    {
      value: PROVIDER_MODEL_TYPE.ANTHROPIC_CLAUDE_SONNET_LATEST,
      label: "~anthropic/claude-sonnet-latest",
    },
    {
      value: PROVIDER_MODEL_TYPE.DEEPSEEK_DEEPSEEK_FLASH_LATEST,
      label: "~deepseek/deepseek-flash-latest",
    },
    {
      value: PROVIDER_MODEL_TYPE.DEEPSEEK_DEEPSEEK_FLASH_LATEST_TEE,
      label: "~deepseek/deepseek-flash-latest:tee",
    },
    {
      value: PROVIDER_MODEL_TYPE.DEEPSEEK_DEEPSEEK_PRO_LATEST,
      label: "~deepseek/deepseek-pro-latest",
    },
    {
      value: PROVIDER_MODEL_TYPE.DEEPSEEK_DEEPSEEK_V4_FLASH_LATEST,
      label: "~deepseek/deepseek-v4-flash-latest",
    },
    {
      value: PROVIDER_MODEL_TYPE.GOOGLE_GEMINI_CARBON_LATEST,
      label: "~google/gemini-carbon-latest",
    },
    {
      value: PROVIDER_MODEL_TYPE.GOOGLE_GEMINI_FLASH_LATEST,
      label: "~google/gemini-flash-latest",
    },
    {
      value: PROVIDER_MODEL_TYPE.GOOGLE_GEMINI_HELIUM_LATEST,
      label: "~google/gemini-helium-latest",
    },
    {
      value: PROVIDER_MODEL_TYPE.GOOGLE_GEMINI_NEON_LATEST,
      label: "~google/gemini-neon-latest",
    },
    {
      value: PROVIDER_MODEL_TYPE.GOOGLE_GEMINI_PRO_LATEST,
      label: "~google/gemini-pro-latest",
    },
    {
      value: PROVIDER_MODEL_TYPE.MOONSHOTAI_KIMI_LATEST,
      label: "~moonshotai/kimi-latest",
    },
    {
      value: PROVIDER_MODEL_TYPE.MOONSHOTAI_KIMI_PRO_LATEST,
      label: "~moonshotai/kimi-pro-latest",
    },
    {
      value: PROVIDER_MODEL_TYPE.MOONSHOTAI_KIMI_PRO_LATEST_TEE,
      label: "~moonshotai/kimi-pro-latest:tee",
    },
    {
      value: PROVIDER_MODEL_TYPE.OPENAI_GPT_ASTRA_LATEST,
      label: "~openai/gpt-astra-latest",
    },
    {
      value: PROVIDER_MODEL_TYPE.OPENAI_GPT_LUNA_LATEST,
      label: "~openai/gpt-luna-latest",
    },
    {
      value: PROVIDER_MODEL_TYPE.OPENAI_GPT_MINI_LATEST,
      label: "~openai/gpt-mini-latest",
    },
    {
      value: PROVIDER_MODEL_TYPE.OPENAI_GPT_SOL_LATEST,
      label: "~openai/gpt-sol-latest",
    },
    {
      value: PROVIDER_MODEL_TYPE.OPENAI_GPT_TERRA_LATEST,
      label: "~openai/gpt-terra-latest",
    },
    {
      value: PROVIDER_MODEL_TYPE.RECURSIVE_FLINT_LATEST_FREE,
      label: "~recursive/flint-latest:free",
    },
    {
      value: PROVIDER_MODEL_TYPE.UNBIASED_PARETO_LATEST,
      label: "~unbiased/pareto-latest",
    },
    {
      value: PROVIDER_MODEL_TYPE.X_AI_GROK_LATEST,
      label: "~x-ai/grok-latest",
    },
    {
      value: PROVIDER_MODEL_TYPE.Z_AI_GLM_FLASH_LATEST,
      label: "~z-ai/glm-flash-latest",
    },
    {
      value: PROVIDER_MODEL_TYPE.Z_AI_GLM_FLASH_LATEST_TEE,
      label: "~z-ai/glm-flash-latest:tee",
    },
    {
      value: PROVIDER_MODEL_TYPE.Z_AI_GLM_LATEST,
      label: "~z-ai/glm-latest",
    },
    {
      value: PROVIDER_MODEL_TYPE.Z_AI_GLM_LATEST_FREE,
      label: "~z-ai/glm-latest:free",
    },
    {
      value: PROVIDER_MODEL_TYPE.Z_AI_GLM_LATEST_TEE,
      label: "~z-ai/glm-latest:tee",
    },
  ],

  [PROVIDER_TYPE.GEMINI]: [
    {
      value: PROVIDER_MODEL_TYPE.GEMINI_4_ARGON,
      label: "Gemini 4 Argon",
    },
    {
      value: PROVIDER_MODEL_TYPE.GEMINI_4_CARBON,
      label: "Gemini 4 Carbon",
    },
    {
      value: PROVIDER_MODEL_TYPE.GEMINI_4_HYDROGEN,
      label: "Gemini 4 Hydrogen",
    },
    {
      value: PROVIDER_MODEL_TYPE.GEMINI_4_NEON,
      label: "Gemini 4 Neon",
    },
    {
      value: PROVIDER_MODEL_TYPE.GEMINI_3_8_FLASH,
      label: "Gemini 3.8 Flash",
    },
    {
      value: PROVIDER_MODEL_TYPE.GEMINI_3_7_FLASH,
      label: "Gemini 3.7 Flash",
    },
    {
      value: PROVIDER_MODEL_TYPE.GEMINI_3_6_FLASH,
      label: "Gemini 3.6 Flash",
    },
    {
      value: PROVIDER_MODEL_TYPE.GEMINI_3_5_FLASH,
      label: "Gemini 3.5 Flash",
    },
    {
      value: PROVIDER_MODEL_TYPE.GEMINI_3_5_FLASH_LITE,
      label: "Gemini 3.5 Flash Lite",
    },
    {
      value: PROVIDER_MODEL_TYPE.GEMINI_3_5_TRANSCRIBE,
      label: "Gemini 3.5 Transcribe",
    },
    {
      value: PROVIDER_MODEL_TYPE.GEMINI_3_1_PRO,
      label: "Gemini 3.1 Pro Preview",
    },
    {
      value: PROVIDER_MODEL_TYPE.GEMINI_3_1_FLASH_LITE,
      label: "Gemini 3.1 Flash Lite",
    },
    {
      value: PROVIDER_MODEL_TYPE.GEMINI_3_FLASH,
      label: "Gemini 3 Flash Preview",
    },
    {
      value: PROVIDER_MODEL_TYPE.GEMINI_2_5_PRO,
      label: "Gemini 2.5 Pro",
    },
    {
      value: PROVIDER_MODEL_TYPE.GEMINI_2_5_FLASH,
      label: "Gemini 2.5 Flash",
    },
    {
      value: PROVIDER_MODEL_TYPE.GEMINI_2_5_FLASH_LITE,
      label: "Gemini 2.5 Flash-Lite",
    },
    {
      value: PROVIDER_MODEL_TYPE.GEMMA_4_26B_A4B_IT,
      label: "Gemma 4 26B A4B IT",
    },
    {
      value: PROVIDER_MODEL_TYPE.GEMMA_4_31B_IT,
      label: "Gemma 4 31B IT",
    },
  ],

  [PROVIDER_TYPE.VERTEX_AI]: [
    {
      value: PROVIDER_MODEL_TYPE.VERTEX_AI_GEMINI_4_ARGON,
      label: "Gemini 4 Argon",
    },
    {
      value: PROVIDER_MODEL_TYPE.VERTEX_AI_GEMINI_4_ARGON_CYBER_PERMISSIVE,
      label: "Gemini 4 Argon Cyber Permissive",
    },
    {
      value: PROVIDER_MODEL_TYPE.VERTEX_AI_GEMINI_4_CARBON,
      label: "Gemini 4 Carbon",
    },
    {
      value: PROVIDER_MODEL_TYPE.VERTEX_AI_GEMINI_4_CARBON_CYBER_PERMISSIVE,
      label: "Gemini 4 Carbon Cyber Permissive",
    },
    {
      value: PROVIDER_MODEL_TYPE.VERTEX_AI_GEMINI_4_HYDROGEN,
      label: "Gemini 4 Hydrogen",
    },
    {
      value: PROVIDER_MODEL_TYPE.VERTEX_AI_GEMINI_4_NEON,
      label: "Gemini 4 Neon",
    },
    {
      value: PROVIDER_MODEL_TYPE.VERTEX_AI_GEMINI_4_NEON_CYBER_PERMISSIVE,
      label: "Gemini 4 Neon Cyber Permissive",
    },
    {
      value: PROVIDER_MODEL_TYPE.VERTEX_AI_GEMINI_3_8_FLASH,
      label: "Gemini 3.8 Flash",
    },
    {
      value: PROVIDER_MODEL_TYPE.VERTEX_AI_GEMINI_3_8_FLASH_CYBER,
      label: "Gemini 3.8 Flash Cyber",
    },
    {
      value: PROVIDER_MODEL_TYPE.VERTEX_AI_GEMINI_3_7_FLASH,
      label: "Gemini 3.7 Flash",
    },
    {
      value: PROVIDER_MODEL_TYPE.VERTEX_AI_GEMINI_3_6_FLASH,
      label: "Gemini 3.6 Flash",
    },
    {
      value: PROVIDER_MODEL_TYPE.VERTEX_AI_GEMINI_3_5_FLASH,
      label: "Gemini 3.5 Flash",
    },
    {
      value: PROVIDER_MODEL_TYPE.VERTEX_AI_GEMINI_3_5_FLASH_LITE,
      label: "Gemini 3.5 Flash Lite",
    },
    {
      value: PROVIDER_MODEL_TYPE.VERTEX_AI_GEMINI_3_1_PRO,
      label: "Gemini 3.1 Pro Preview",
    },
    {
      value: PROVIDER_MODEL_TYPE.VERTEX_AI_GEMINI_3_1_FLASH_LITE,
      label: "Gemini 3.1 Flash Lite",
    },
    {
      value: PROVIDER_MODEL_TYPE.VERTEX_AI_GEMINI_3_FLASH_PREVIEW,
      label: "Gemini 3 Flash Preview",
    },
    {
      value: PROVIDER_MODEL_TYPE.VERTEX_AI_GEMINI_2_5_PRO,
      label: "Gemini 2.5 Pro",
    },
    {
      value: PROVIDER_MODEL_TYPE.VERTEX_AI_GEMINI_2_5_FLASH,
      label: "Gemini 2.5 Flash",
    },
  ],

  [PROVIDER_TYPE.CUSTOM]: [
    // the list will be fully populated based on the provider config response
  ],

  [PROVIDER_TYPE.OLLAMA]: [
    // the list will be fully populated based on the provider config response
  ],

  [PROVIDER_TYPE.BEDROCK]: [
    // the list will be fully populated based on the provider config response
  ],
};

// Generated by scripts/sync_provider_models.py: the models the registry still routes but the picker hides
// (retired, dated duplicates, no longer served). Seeding the store with them resolves a saved prompt on one
// to its own provider before the registry loads, instead of falling back to OpenAI.
export const HIDDEN_PROVIDER_MODELS: HIDDEN_PROVIDER_MODELS_TYPE = {
  [PROVIDER_TYPE.OPEN_AI]: [
    PROVIDER_MODEL_TYPE.CHATGPT_4O_LATEST,
    PROVIDER_MODEL_TYPE.CHATGPT_IMAGE_LATEST,
    PROVIDER_MODEL_TYPE.GPT_3_5_TURBO,
    PROVIDER_MODEL_TYPE.GPT_3_5_TURBO_0125,
    PROVIDER_MODEL_TYPE.GPT_3_5_TURBO_1106,
    PROVIDER_MODEL_TYPE.GPT_3_5_TURBO_INSTRUCT,
    PROVIDER_MODEL_TYPE.GPT_3_5_TURBO_INSTRUCT_0914,
    PROVIDER_MODEL_TYPE.GPT_4,
    PROVIDER_MODEL_TYPE.GPT_4_0125_PREVIEW,
    PROVIDER_MODEL_TYPE.GPT_4_0314,
    PROVIDER_MODEL_TYPE.GPT_4_0613,
    PROVIDER_MODEL_TYPE.GPT_4_1106_PREVIEW,
    PROVIDER_MODEL_TYPE.GPT_4_TURBO,
    PROVIDER_MODEL_TYPE.GPT_4_TURBO_2024_04_09,
    PROVIDER_MODEL_TYPE.GPT_4_TURBO_PREVIEW,
    PROVIDER_MODEL_TYPE.GPT_4_1_NANO,
    PROVIDER_MODEL_TYPE.GPT_4O_2024_05_13,
    PROVIDER_MODEL_TYPE.GPT_4O_2024_08_06,
    PROVIDER_MODEL_TYPE.GPT_4O_2024_11_20,
    PROVIDER_MODEL_TYPE.GPT_4O_MINI_2024_07_18,
    PROVIDER_MODEL_TYPE.GPT_4O_TRANSCRIBE_DIARIZE,
    PROVIDER_MODEL_TYPE.GPT_5,
    PROVIDER_MODEL_TYPE.GPT_5_CHAT_LATEST,
    PROVIDER_MODEL_TYPE.GPT_5_CODEX,
    PROVIDER_MODEL_TYPE.GPT_5_MINI,
    PROVIDER_MODEL_TYPE.GPT_5_NANO,
    PROVIDER_MODEL_TYPE.GPT_5_PRO,
    PROVIDER_MODEL_TYPE.GPT_5_1_CHAT_LATEST,
    PROVIDER_MODEL_TYPE.GPT_5_1_CODEX,
    PROVIDER_MODEL_TYPE.GPT_5_1_CODEX_MAX,
    PROVIDER_MODEL_TYPE.GPT_5_1_CODEX_MINI,
    PROVIDER_MODEL_TYPE.GPT_5_2_CHAT_LATEST,
    PROVIDER_MODEL_TYPE.GPT_5_2_CODEX,
    PROVIDER_MODEL_TYPE.GPT_5_2_PRO,
    PROVIDER_MODEL_TYPE.GPT_5_3_CHAT_LATEST,
    PROVIDER_MODEL_TYPE.GPT_5_3_CODEX,
    PROVIDER_MODEL_TYPE.GPT_5_4_PRO,
    PROVIDER_MODEL_TYPE.GPT_5_5_PRO,
    PROVIDER_MODEL_TYPE.GPT_IMAGE_1,
    PROVIDER_MODEL_TYPE.GPT_IMAGE_1_MINI,
    PROVIDER_MODEL_TYPE.GPT_IMAGE_1_5,
    PROVIDER_MODEL_TYPE.GPT_IMAGE_2,
    PROVIDER_MODEL_TYPE.GPT_IMAGE_2_5_FLARE,
    PROVIDER_MODEL_TYPE.GPT_IMAGE_2_5_SUNBURST,
    PROVIDER_MODEL_TYPE.GPT_IMAGE_2_6_FLARE,
    PROVIDER_MODEL_TYPE.GPT_IMAGE_2_6_SUNBURST,
    PROVIDER_MODEL_TYPE.GPT_LIVE_1,
    PROVIDER_MODEL_TYPE.GPT_LIVE_1_1,
    PROVIDER_MODEL_TYPE.GPT_LIVE_1_2,
    PROVIDER_MODEL_TYPE.GPT_O1,
    PROVIDER_MODEL_TYPE.GPT_O1_2024_12_17,
    PROVIDER_MODEL_TYPE.GPT_O1_MINI,
    PROVIDER_MODEL_TYPE.GPT_O1_MINI_2024_09_12,
    PROVIDER_MODEL_TYPE.GPT_O1_PREVIEW,
    PROVIDER_MODEL_TYPE.GPT_O1_PREVIEW_2024_09_12,
    PROVIDER_MODEL_TYPE.GPT_O1_PRO,
    PROVIDER_MODEL_TYPE.GPT_O3,
    PROVIDER_MODEL_TYPE.GPT_O3_DEEP_RESEARCH,
    PROVIDER_MODEL_TYPE.GPT_O3_MINI,
    PROVIDER_MODEL_TYPE.GPT_O3_PRO,
    PROVIDER_MODEL_TYPE.GPT_O4_MINI,
    PROVIDER_MODEL_TYPE.GPT_O4_MINI_DEEP_RESEARCH,
  ],
  [PROVIDER_TYPE.ANTHROPIC]: [
    PROVIDER_MODEL_TYPE.CLAUDE_SONNET_3_7,
    PROVIDER_MODEL_TYPE.CLAUDE_MYTHOS_PREVIEW,
    PROVIDER_MODEL_TYPE.CLAUDE_OPUS_4_1,
    PROVIDER_MODEL_TYPE.CLAUDE_OPUS_4,
    PROVIDER_MODEL_TYPE.CLAUDE_OPUS_4_6_20260205,
    PROVIDER_MODEL_TYPE.CLAUDE_OPUS_4_7_20260416,
    PROVIDER_MODEL_TYPE.CLAUDE_SONNET_4,
    PROVIDER_MODEL_TYPE.CLAUDE_SONNET_4_5,
    PROVIDER_MODEL_TYPE.CLAUDE_SONNET_4_5_20250929,
  ],
  [PROVIDER_TYPE.OPEN_ROUTER]: [
    PROVIDER_MODEL_TYPE.AI21_JAMBA_LARGE_1_7,
    PROVIDER_MODEL_TYPE.AI21_JAMBA_MINI_1_7,
    PROVIDER_MODEL_TYPE.AION_LABS_AION_1_0,
    PROVIDER_MODEL_TYPE.AION_LABS_AION_1_0_MINI,
    PROVIDER_MODEL_TYPE.ALFREDPROS_CODELLAMA_7B_INSTRUCT_SOLIDITY,
    PROVIDER_MODEL_TYPE.ALIBABA_TONGYI_DEEPRESEARCH_30B_A3B,
    PROVIDER_MODEL_TYPE.ALIBABA_TONGYI_DEEPRESEARCH_30B_A3B_FREE,
    PROVIDER_MODEL_TYPE.ALLENAI_MOLMO_2_8B,
    PROVIDER_MODEL_TYPE.ALLENAI_OLMO_2_0325_32B_INSTRUCT,
    PROVIDER_MODEL_TYPE.ALLENAI_OLMO_3_32B_THINK,
    PROVIDER_MODEL_TYPE.ALLENAI_OLMO_3_7B_INSTRUCT,
    PROVIDER_MODEL_TYPE.ALLENAI_OLMO_3_7B_THINK,
    PROVIDER_MODEL_TYPE.ALLENAI_OLMO_3_1_32B_INSTRUCT,
    PROVIDER_MODEL_TYPE.ALLENAI_OLMO_3_1_32B_THINK,
    PROVIDER_MODEL_TYPE.ALPINDALE_GOLIATH_120B,
    PROVIDER_MODEL_TYPE.AMAZON_ERGO_1_0_BATCH,
    PROVIDER_MODEL_TYPE.AMAZON_NOVA_PREMIER_V1,
    PROVIDER_MODEL_TYPE.ANTHRACITE_ORG_MAGNUM_V4_72B,
    PROVIDER_MODEL_TYPE.ANTHROPIC_CLAUDE_3_HAIKU,
    PROVIDER_MODEL_TYPE.ANTHROPIC_CLAUDE_3_5_HAIKU,
    PROVIDER_MODEL_TYPE.ANTHROPIC_CLAUDE_3_5_SONNET,
    PROVIDER_MODEL_TYPE.ANTHROPIC_CLAUDE_3_7_SONNET,
    PROVIDER_MODEL_TYPE.ANTHROPIC_CLAUDE_3_7_SONNET_THINKING,
    PROVIDER_MODEL_TYPE.ANTHROPIC_CLAUDE_FABLE_5_1_BATCH,
    PROVIDER_MODEL_TYPE.ANTHROPIC_CLAUDE_FABLE_5_2_BATCH,
    PROVIDER_MODEL_TYPE.ANTHROPIC_CLAUDE_FABLE_5_BATCH,
    PROVIDER_MODEL_TYPE.ANTHROPIC_CLAUDE_HAIKU_4_5_BATCH,
    PROVIDER_MODEL_TYPE.ANTHROPIC_CLAUDE_HAIKU_5_5_BATCH,
    PROVIDER_MODEL_TYPE.ANTHROPIC_CLAUDE_OPUS_4,
    PROVIDER_MODEL_TYPE.ANTHROPIC_CLAUDE_OPUS_4_1_BATCH,
    PROVIDER_MODEL_TYPE.ANTHROPIC_CLAUDE_OPUS_4_5_BATCH,
    PROVIDER_MODEL_TYPE.ANTHROPIC_CLAUDE_OPUS_4_6_FAST,
    PROVIDER_MODEL_TYPE.ANTHROPIC_CLAUDE_OPUS_4_6_BATCH,
    PROVIDER_MODEL_TYPE.ANTHROPIC_CLAUDE_OPUS_4_7_FAST,
    PROVIDER_MODEL_TYPE.ANTHROPIC_CLAUDE_OPUS_4_7_BATCH,
    PROVIDER_MODEL_TYPE.ANTHROPIC_CLAUDE_OPUS_4_8_FAST,
    PROVIDER_MODEL_TYPE.ANTHROPIC_CLAUDE_OPUS_4_8_BATCH,
    PROVIDER_MODEL_TYPE.ANTHROPIC_CLAUDE_OPUS_5_FAST,
    PROVIDER_MODEL_TYPE.ANTHROPIC_CLAUDE_OPUS_5_5_BATCH,
    PROVIDER_MODEL_TYPE.ANTHROPIC_CLAUDE_OPUS_5_6_BATCH,
    PROVIDER_MODEL_TYPE.ANTHROPIC_CLAUDE_OPUS_5_BATCH,
    PROVIDER_MODEL_TYPE.ANTHROPIC_CLAUDE_SONNET_4,
    PROVIDER_MODEL_TYPE.ANTHROPIC_CLAUDE_SONNET_4_5_BATCH,
    PROVIDER_MODEL_TYPE.ANTHROPIC_CLAUDE_SONNET_4_6_BATCH,
    PROVIDER_MODEL_TYPE.ANTHROPIC_CLAUDE_SONNET_5_5_BATCH,
    PROVIDER_MODEL_TYPE.ANTHROPIC_CLAUDE_SONNET_5_6_BATCH,
    PROVIDER_MODEL_TYPE.ANTHROPIC_CLAUDE_SONNET_5_BATCH,
    PROVIDER_MODEL_TYPE.ARCEE_AI_AFM_4_5B,
    PROVIDER_MODEL_TYPE.ARCEE_AI_CODER_LARGE,
    PROVIDER_MODEL_TYPE.ARCEE_AI_MAESTRO_REASONING,
    PROVIDER_MODEL_TYPE.ARCEE_AI_SPOTLIGHT,
    PROVIDER_MODEL_TYPE.ARCEE_AI_TRINITY_LARGE_PREVIEW,
    PROVIDER_MODEL_TYPE.ARCEE_AI_TRINITY_LARGE_PREVIEW_FREE,
    PROVIDER_MODEL_TYPE.ARCEE_AI_TRINITY_LARGE_THINKING,
    PROVIDER_MODEL_TYPE.ARCEE_AI_TRINITY_LARGE_THINKING_FREE,
    PROVIDER_MODEL_TYPE.ARCEE_AI_TRINITY_MINI,
    PROVIDER_MODEL_TYPE.ARCEE_AI_TRINITY_MINI_FREE,
    PROVIDER_MODEL_TYPE.ARCEE_AI_VIRTUOSO_LARGE,
    PROVIDER_MODEL_TYPE.ARLIAI_QWQ_32B_ARLIAI_RPR_V1,
    PROVIDER_MODEL_TYPE.ARLIAI_QWQ_32B_ARLIAI_RPR_V1_FREE,
    PROVIDER_MODEL_TYPE.BAIDU_COBUDDY_FREE,
    PROVIDER_MODEL_TYPE.BAIDU_ERNIE_4_5_21B_A3B,
    PROVIDER_MODEL_TYPE.BAIDU_ERNIE_4_5_21B_A3B_THINKING,
    PROVIDER_MODEL_TYPE.BAIDU_ERNIE_4_5_300B_A47B,
    PROVIDER_MODEL_TYPE.BAIDU_ERNIE_4_5_VL_28B_A3B,
    PROVIDER_MODEL_TYPE.BAIDU_ERNIE_4_5_VL_424B_A47B,
    PROVIDER_MODEL_TYPE.BAIDU_ERNIE_5_5_FLASH_PREVIEW_FREE,
    PROVIDER_MODEL_TYPE.BAIDU_QIANFAN_OCR_FAST,
    PROVIDER_MODEL_TYPE.BAIDU_QIANFAN_OCR_FAST_FREE,
    PROVIDER_MODEL_TYPE.BYTEDANCE_SEED_SEED_1_6,
    PROVIDER_MODEL_TYPE.BYTEDANCE_SEED_SEED_1_6_FLASH,
    PROVIDER_MODEL_TYPE.BYTEDANCE_SEED_SEED_2_0_CODE,
    PROVIDER_MODEL_TYPE.COGNITIVECOMPUTATIONS_DOLPHIN_MISTRAL_24B_VENICE_EDITION_FREE,
    PROVIDER_MODEL_TYPE.COHERE_NORTH_MINI_CODE_FREE,
    PROVIDER_MODEL_TYPE.DEEPCOGITO_COGITO_V2_PREVIEW_DEEPSEEK_671B,
    PROVIDER_MODEL_TYPE.DEEPCOGITO_COGITO_V2_PREVIEW_LLAMA_109B_MOE,
    PROVIDER_MODEL_TYPE.DEEPCOGITO_COGITO_V2_PREVIEW_LLAMA_405B,
    PROVIDER_MODEL_TYPE.DEEPCOGITO_COGITO_V2_PREVIEW_LLAMA_70B,
    PROVIDER_MODEL_TYPE.DEEPCOGITO_COGITO_V2_1_671B,
    PROVIDER_MODEL_TYPE.DEEPSEEK_DEEPSEEK_CHAT_V3_0324_FREE,
    PROVIDER_MODEL_TYPE.DEEPSEEK_DEEPSEEK_PROVER_V2,
    PROVIDER_MODEL_TYPE.DEEPSEEK_DEEPSEEK_R1,
    PROVIDER_MODEL_TYPE.DEEPSEEK_DEEPSEEK_R1_0528_QWEN3_8B,
    PROVIDER_MODEL_TYPE.DEEPSEEK_DEEPSEEK_R1_0528_QWEN3_8B_FREE,
    PROVIDER_MODEL_TYPE.DEEPSEEK_DEEPSEEK_R1_0528_FREE,
    PROVIDER_MODEL_TYPE.DEEPSEEK_DEEPSEEK_R1_DISTILL_LLAMA_70B,
    PROVIDER_MODEL_TYPE.DEEPSEEK_DEEPSEEK_R1_DISTILL_LLAMA_70B_FREE,
    PROVIDER_MODEL_TYPE.DEEPSEEK_DEEPSEEK_R1_DISTILL_QWEN_14B,
    PROVIDER_MODEL_TYPE.DEEPSEEK_DEEPSEEK_R1_DISTILL_QWEN_32B,
    PROVIDER_MODEL_TYPE.DEEPSEEK_DEEPSEEK_R1_FREE,
    PROVIDER_MODEL_TYPE.DEEPSEEK_DEEPSEEK_V3_1_TERMINUS_EXACTO,
    PROVIDER_MODEL_TYPE.DEEPSEEK_DEEPSEEK_V3_2_SPECIALE,
    PROVIDER_MODEL_TYPE.DEEPSEEK_DEEPSEEK_V4_FLASH_0731_BATCH,
    PROVIDER_MODEL_TYPE.DEEPSEEK_DEEPSEEK_V4_FLASH_0731_FREE,
    PROVIDER_MODEL_TYPE.DEEPSEEK_DEEPSEEK_V4_FLASH_VISION_EXP_BATCH,
    PROVIDER_MODEL_TYPE.DEEPSEEK_DEEPSEEK_V4_FLASH_FREE,
    PROVIDER_MODEL_TYPE.DEEPSEEK_DEEPSEEK_V4_PRO_0813_BATCH,
    PROVIDER_MODEL_TYPE.DEEPSEEK_DEEPSEEK_V4_1_FLASH_1017_BATCH,
    PROVIDER_MODEL_TYPE.DEEPSEEK_DEEPSEEK_V4_1_FLASH_1214_BATCH,
    PROVIDER_MODEL_TYPE.DEEPSEEK_DEEPSEEK_V4_1_FLASH_BATCH,
    PROVIDER_MODEL_TYPE.DOTS_STUDIO_DOTS_3_NOTE_PREVIEW_FREE,
    PROVIDER_MODEL_TYPE.ELEUTHERAI_LLEMMA_7B,
    PROVIDER_MODEL_TYPE.ESSENTIALAI_RNJ_1_INSTRUCT,
    PROVIDER_MODEL_TYPE.GOOGLE_GEMINI_2_0_FLASH_001,
    PROVIDER_MODEL_TYPE.GOOGLE_GEMINI_2_0_FLASH_EXP_FREE,
    PROVIDER_MODEL_TYPE.GOOGLE_GEMINI_2_0_FLASH_LITE_001,
    PROVIDER_MODEL_TYPE.GOOGLE_GEMINI_2_5_FLASH,
    PROVIDER_MODEL_TYPE.GOOGLE_GEMINI_2_5_FLASH_IMAGE_PREVIEW,
    PROVIDER_MODEL_TYPE.GOOGLE_GEMINI_2_5_FLASH_LITE_PREVIEW_09_2025,
    PROVIDER_MODEL_TYPE.GOOGLE_GEMINI_2_5_FLASH_LITE_BATCH,
    PROVIDER_MODEL_TYPE.GOOGLE_GEMINI_2_5_FLASH_PREVIEW_09_2025,
    PROVIDER_MODEL_TYPE.GOOGLE_GEMINI_2_5_FLASH_BATCH,
    PROVIDER_MODEL_TYPE.GOOGLE_GEMINI_2_5_PRO,
    PROVIDER_MODEL_TYPE.GOOGLE_GEMINI_2_5_PRO_PREVIEW,
    PROVIDER_MODEL_TYPE.GOOGLE_GEMINI_2_5_PRO_PREVIEW_05_06,
    PROVIDER_MODEL_TYPE.GOOGLE_GEMINI_2_5_PRO_BATCH,
    PROVIDER_MODEL_TYPE.GOOGLE_GEMINI_3_FLASH_PREVIEW_BATCH,
    PROVIDER_MODEL_TYPE.GOOGLE_GEMINI_3_PRO_IMAGE_PREVIEW,
    PROVIDER_MODEL_TYPE.GOOGLE_GEMINI_3_PRO_PREVIEW,
    PROVIDER_MODEL_TYPE.GOOGLE_GEMINI_3_1_FLASH_IMAGE_PREVIEW,
    PROVIDER_MODEL_TYPE.GOOGLE_GEMINI_3_1_FLASH_LITE_IMAGE_BATCH,
    PROVIDER_MODEL_TYPE.GOOGLE_GEMINI_3_1_FLASH_LITE_PREVIEW,
    PROVIDER_MODEL_TYPE.GOOGLE_GEMINI_3_1_FLASH_LITE_BATCH,
    PROVIDER_MODEL_TYPE.GOOGLE_GEMINI_3_1_PRO_PREVIEW_BATCH,
    PROVIDER_MODEL_TYPE.GOOGLE_GEMINI_3_5_FLASH_LITE_BATCH,
    PROVIDER_MODEL_TYPE.GOOGLE_GEMINI_3_5_FLASH_BATCH,
    PROVIDER_MODEL_TYPE.GOOGLE_GEMINI_3_6_FLASH_BATCH,
    PROVIDER_MODEL_TYPE.GOOGLE_GEMINI_3_7_FLASH_BATCH,
    PROVIDER_MODEL_TYPE.GOOGLE_GEMINI_3_8_FLASH_BATCH,
    PROVIDER_MODEL_TYPE.GOOGLE_GEMINI_4_ARGON_BATCH,
    PROVIDER_MODEL_TYPE.GOOGLE_GEMINI_4_CARBON_BATCH,
    PROVIDER_MODEL_TYPE.GOOGLE_GEMINI_4_HYDROGEN_BATCH,
    PROVIDER_MODEL_TYPE.GOOGLE_GEMINI_4_NEON_BATCH,
    PROVIDER_MODEL_TYPE.GOOGLE_GEMINI_HELIUM_BATCH,
    PROVIDER_MODEL_TYPE.GOOGLE_GEMINI_NANO_BANANA_2_1_BATCH,
    PROVIDER_MODEL_TYPE.GOOGLE_GEMINI_NANO_BANANA_3_BATCH,
    PROVIDER_MODEL_TYPE.GOOGLE_GEMMA_2_9B_IT,
    PROVIDER_MODEL_TYPE.GOOGLE_GEMMA_3_12B_IT_FREE,
    PROVIDER_MODEL_TYPE.GOOGLE_GEMMA_3_27B_IT_FREE,
    PROVIDER_MODEL_TYPE.GOOGLE_GEMMA_3_4B_IT_FREE,
    PROVIDER_MODEL_TYPE.GOOGLE_GEMMA_3N_E2B_IT_FREE,
    PROVIDER_MODEL_TYPE.GOOGLE_GEMMA_3N_E4B_IT,
    PROVIDER_MODEL_TYPE.GOOGLE_GEMMA_3N_E4B_IT_FREE,
    PROVIDER_MODEL_TYPE.GOOGLE_GEMMA_4_31B_IT_BATCH,
    PROVIDER_MODEL_TYPE.GOOGLE_LYRIA_3_CLIP_PREVIEW,
    PROVIDER_MODEL_TYPE.GOOGLE_LYRIA_3_PRO_PREVIEW,
    PROVIDER_MODEL_TYPE.GOOGLE_LYRIA_4,
    PROVIDER_MODEL_TYPE.IBM_GRANITE_GRANITE_4_0_H_MICRO,
    PROVIDER_MODEL_TYPE.IBM_GRANITE_GRANITE_4_1_8B,
    PROVIDER_MODEL_TYPE.INCEPTION_MERCURY,
    PROVIDER_MODEL_TYPE.INCEPTION_MERCURY_2,
    PROVIDER_MODEL_TYPE.INCEPTION_MERCURY_2_5,
    PROVIDER_MODEL_TYPE.INCEPTION_MERCURY_2_5_PREVIEW,
    PROVIDER_MODEL_TYPE.INCEPTION_MERCURY_3,
    PROVIDER_MODEL_TYPE.INCEPTION_MERCURY_CODER,
    PROVIDER_MODEL_TYPE.INCLUSIONAI_LING_2_6_1T,
    PROVIDER_MODEL_TYPE.INCLUSIONAI_LING_2_6_1T_FREE,
    PROVIDER_MODEL_TYPE.INCLUSIONAI_LING_2_6_FLASH,
    PROVIDER_MODEL_TYPE.INCLUSIONAI_LING_2_6_FLASH_FREE,
    PROVIDER_MODEL_TYPE.INCLUSIONAI_LING_3_0_FLASH,
    PROVIDER_MODEL_TYPE.INCLUSIONAI_LING_3_0_FLASH_FIN,
    PROVIDER_MODEL_TYPE.INCLUSIONAI_LING_3_0_FLASH_FIN_FREE,
    PROVIDER_MODEL_TYPE.INCLUSIONAI_LING_3_0_FLASH_SANTE_FREE,
    PROVIDER_MODEL_TYPE.INCLUSIONAI_LING_3_0_FLASH_VL,
    PROVIDER_MODEL_TYPE.INCLUSIONAI_LING_3_0_FLASH_VL_FREE,
    PROVIDER_MODEL_TYPE.INCLUSIONAI_LING_3_0_FLASH_FREE,
    PROVIDER_MODEL_TYPE.INCLUSIONAI_LING_3_0_TINY,
    PROVIDER_MODEL_TYPE.INCLUSIONAI_LING_3_0_TINY_FREE,
    PROVIDER_MODEL_TYPE.INCLUSIONAI_LING_3_2_FLASH_FREE,
    PROVIDER_MODEL_TYPE.INCLUSIONAI_RING_2_6_1T,
    PROVIDER_MODEL_TYPE.INCLUSIONAI_RING_2_6_1T_FREE,
    PROVIDER_MODEL_TYPE.INFLECTION_INFLECTION_3_PI,
    PROVIDER_MODEL_TYPE.INFLECTION_INFLECTION_3_PRODUCTIVITY,
    PROVIDER_MODEL_TYPE.KWAIPILOT_KAT_CODER_AIR_V2_5,
    PROVIDER_MODEL_TYPE.KWAIPILOT_KAT_CODER_PRO,
    PROVIDER_MODEL_TYPE.KWAIPILOT_KAT_CODER_PRO_V2,
    PROVIDER_MODEL_TYPE.KWAIPILOT_KAT_CODER_PRO_V2_5,
    PROVIDER_MODEL_TYPE.KWAIPILOT_KAT_CODER_PRO_FREE,
    PROVIDER_MODEL_TYPE.LIQUID_LFM_2_24B_A2B,
    PROVIDER_MODEL_TYPE.LIQUID_LFM_2_2_6B,
    PROVIDER_MODEL_TYPE.LIQUID_LFM_2_5_1_2B_INSTRUCT_FREE,
    PROVIDER_MODEL_TYPE.LIQUID_LFM_2_5_1_2B_THINKING_FREE,
    PROVIDER_MODEL_TYPE.LIQUID_LFM_2_5_2_6B,
    PROVIDER_MODEL_TYPE.LIQUID_LFM_2_5_2_6B_FREE,
    PROVIDER_MODEL_TYPE.LIQUID_LFM2_8B_A1B,
    PROVIDER_MODEL_TYPE.MANCER_WEAVER,
    PROVIDER_MODEL_TYPE.MEITUAN_LONGCAT_2_0,
    PROVIDER_MODEL_TYPE.MEITUAN_LONGCAT_FLASH_CHAT,
    PROVIDER_MODEL_TYPE.MEITUAN_LONGCAT_FLASH_CHAT_FREE,
    PROVIDER_MODEL_TYPE.META_LLAMA_LLAMA_3_70B_INSTRUCT,
    PROVIDER_MODEL_TYPE.META_LLAMA_LLAMA_3_8B_INSTRUCT,
    PROVIDER_MODEL_TYPE.META_LLAMA_LLAMA_3_1_405B,
    PROVIDER_MODEL_TYPE.META_LLAMA_LLAMA_3_1_405B_INSTRUCT,
    PROVIDER_MODEL_TYPE.META_LLAMA_LLAMA_3_2_11B_VISION_INSTRUCT,
    PROVIDER_MODEL_TYPE.META_LLAMA_LLAMA_3_2_1B_INSTRUCT,
    PROVIDER_MODEL_TYPE.META_LLAMA_LLAMA_3_2_3B_INSTRUCT_FREE,
    PROVIDER_MODEL_TYPE.META_LLAMA_LLAMA_3_2_90B_VISION_INSTRUCT,
    PROVIDER_MODEL_TYPE.META_LLAMA_LLAMA_3_3_70B_INSTRUCT_FREE,
    PROVIDER_MODEL_TYPE.META_LLAMA_LLAMA_GUARD_2_8B,
    PROVIDER_MODEL_TYPE.META_LLAMA_LLAMA_GUARD_3_8B,
    PROVIDER_MODEL_TYPE.META_LLAMA_LLAMA_GUARD_4_12B,
    PROVIDER_MODEL_TYPE.META_LLAMA_LLAMA_GUARD_4_12B_FREE,
    PROVIDER_MODEL_TYPE.META_MUSE_EMBER_1_1_FREE,
    PROVIDER_MODEL_TYPE.META_MUSE_GLIMMER_30B_BATCH,
    PROVIDER_MODEL_TYPE.META_MUSE_SPARK_1_2_CONTRIBUTOR,
    PROVIDER_MODEL_TYPE.META_MUSE_SPARK_1_3_CONTRIBUTOR,
    PROVIDER_MODEL_TYPE.MICROSOFT_MAI_DS_R1,
    PROVIDER_MODEL_TYPE.MICROSOFT_MAI_DS_R1_FREE,
    PROVIDER_MODEL_TYPE.MICROSOFT_PHI_3_MEDIUM_128K_INSTRUCT,
    PROVIDER_MODEL_TYPE.MICROSOFT_PHI_3_MINI_128K_INSTRUCT,
    PROVIDER_MODEL_TYPE.MICROSOFT_PHI_3_5_MINI_128K_INSTRUCT,
    PROVIDER_MODEL_TYPE.MICROSOFT_PHI_4_MINI_INSTRUCT,
    PROVIDER_MODEL_TYPE.MICROSOFT_PHI_4_MULTIMODAL_INSTRUCT,
    PROVIDER_MODEL_TYPE.MICROSOFT_PHI_4_REASONING_PLUS,
    PROVIDER_MODEL_TYPE.MICROSOFT_WIZARDLM_2_8X22B,
    PROVIDER_MODEL_TYPE.MINIMAX_MINIMAX_01,
    PROVIDER_MODEL_TYPE.MINIMAX_MINIMAX_M1,
    PROVIDER_MODEL_TYPE.MINIMAX_MINIMAX_M2,
    PROVIDER_MODEL_TYPE.MINIMAX_MINIMAX_M2_HER,
    PROVIDER_MODEL_TYPE.MINIMAX_MINIMAX_M2_1,
    PROVIDER_MODEL_TYPE.MINIMAX_MINIMAX_M2_5_FREE,
    PROVIDER_MODEL_TYPE.MINIMAX_MINIMAX_M2_7_FREE,
    PROVIDER_MODEL_TYPE.MINIMAX_MINIMAX_M3_BATCH,
    PROVIDER_MODEL_TYPE.MINIMAX_MINIMAX_M3_FREE,
    PROVIDER_MODEL_TYPE.MISTRALAI_CODESTRAL_2501,
    PROVIDER_MODEL_TYPE.MISTRALAI_CODESTRAL_2508_BATCH,
    PROVIDER_MODEL_TYPE.MISTRALAI_DEVSTRAL_2512,
    PROVIDER_MODEL_TYPE.MISTRALAI_DEVSTRAL_MEDIUM,
    PROVIDER_MODEL_TYPE.MISTRALAI_DEVSTRAL_SMALL,
    PROVIDER_MODEL_TYPE.MISTRALAI_DEVSTRAL_SMALL_2505,
    PROVIDER_MODEL_TYPE.MISTRALAI_MAGISTRAL_MEDIUM_2506,
    PROVIDER_MODEL_TYPE.MISTRALAI_MAGISTRAL_MEDIUM_2506_THINKING,
    PROVIDER_MODEL_TYPE.MISTRALAI_MAGISTRAL_SMALL_2506,
    PROVIDER_MODEL_TYPE.MISTRALAI_MINISTRAL_3B,
    PROVIDER_MODEL_TYPE.MISTRALAI_MINISTRAL_8B,
    PROVIDER_MODEL_TYPE.MISTRALAI_MINISTRAL_8B_2512_BATCH,
    PROVIDER_MODEL_TYPE.MISTRALAI_MISTRAL_7B_INSTRUCT,
    PROVIDER_MODEL_TYPE.MISTRALAI_MISTRAL_7B_INSTRUCT_V0_1,
    PROVIDER_MODEL_TYPE.MISTRALAI_MISTRAL_7B_INSTRUCT_V0_2,
    PROVIDER_MODEL_TYPE.MISTRALAI_MISTRAL_7B_INSTRUCT_V0_3,
    PROVIDER_MODEL_TYPE.MISTRALAI_MISTRAL_7B_INSTRUCT_FREE,
    PROVIDER_MODEL_TYPE.MISTRALAI_MISTRAL_LARGE,
    PROVIDER_MODEL_TYPE.MISTRALAI_MISTRAL_LARGE_2407,
    PROVIDER_MODEL_TYPE.MISTRALAI_MISTRAL_LARGE_2411,
    PROVIDER_MODEL_TYPE.MISTRALAI_MISTRAL_LARGE_2512_BATCH,
    PROVIDER_MODEL_TYPE.MISTRALAI_MISTRAL_MEDIUM_3,
    PROVIDER_MODEL_TYPE.MISTRALAI_MISTRAL_MEDIUM_3_5_BATCH,
    PROVIDER_MODEL_TYPE.MISTRALAI_MISTRAL_MEDIUM_3_1,
    PROVIDER_MODEL_TYPE.MISTRALAI_MISTRAL_MEDIUM_3_1_BATCH,
    PROVIDER_MODEL_TYPE.MISTRALAI_MISTRAL_NEMO_FREE,
    PROVIDER_MODEL_TYPE.MISTRALAI_MISTRAL_SABA,
    PROVIDER_MODEL_TYPE.MISTRALAI_MISTRAL_SMALL,
    PROVIDER_MODEL_TYPE.MISTRALAI_MISTRAL_SMALL_24B_INSTRUCT_2501_FREE,
    PROVIDER_MODEL_TYPE.MISTRALAI_MISTRAL_SMALL_2603_BATCH,
    PROVIDER_MODEL_TYPE.MISTRALAI_MISTRAL_SMALL_3_1_24B_INSTRUCT_FREE,
    PROVIDER_MODEL_TYPE.MISTRALAI_MISTRAL_SMALL_3_2_24B_INSTRUCT_FREE,
    PROVIDER_MODEL_TYPE.MISTRALAI_MISTRAL_SMALL_CREATIVE,
    PROVIDER_MODEL_TYPE.MISTRALAI_MISTRAL_TINY,
    PROVIDER_MODEL_TYPE.MISTRALAI_MIXTRAL_8X22B_INSTRUCT,
    PROVIDER_MODEL_TYPE.MISTRALAI_MIXTRAL_8X7B_INSTRUCT,
    PROVIDER_MODEL_TYPE.MISTRALAI_PIXTRAL_12B,
    PROVIDER_MODEL_TYPE.MISTRALAI_PIXTRAL_LARGE_2411,
    PROVIDER_MODEL_TYPE.MOONDREAM_MOONDREAM3_PREVIEW,
    PROVIDER_MODEL_TYPE.MOONDREAM_MOONDREAM3_1_9B_A2B,
    PROVIDER_MODEL_TYPE.MOONSHOTAI_KIMI_DEV_72B,
    PROVIDER_MODEL_TYPE.MOONSHOTAI_KIMI_K2,
    PROVIDER_MODEL_TYPE.MOONSHOTAI_KIMI_K2_0905,
    PROVIDER_MODEL_TYPE.MOONSHOTAI_KIMI_K2_0905_EXACTO,
    PROVIDER_MODEL_TYPE.MOONSHOTAI_KIMI_K2_THINKING,
    PROVIDER_MODEL_TYPE.MOONSHOTAI_KIMI_K2_6_FREE,
    PROVIDER_MODEL_TYPE.MOONSHOTAI_KIMI_K2_7_CODE_BATCH,
    PROVIDER_MODEL_TYPE.MOONSHOTAI_KIMI_K2_FREE,
    PROVIDER_MODEL_TYPE.MOONSHOTAI_KIMI_K3_1_PRO_BATCH,
    PROVIDER_MODEL_TYPE.MOONSHOTAI_KIMI_K3_BATCH,
    PROVIDER_MODEL_TYPE.MOONSHOTAI_KIMI_K3_TEE,
    PROVIDER_MODEL_TYPE.MOONSHOTAI_KIMI_LINEAR_48B_A3B_INSTRUCT,
    PROVIDER_MODEL_TYPE.MORPH_MORPH_V3_FAST_BATCH,
    PROVIDER_MODEL_TYPE.MORPH_MORPH_V3_LARGE_BATCH,
    PROVIDER_MODEL_TYPE.NEVERSLEEP_LLAMA_3_1_LUMIMAID_8B,
    PROVIDER_MODEL_TYPE.NEVERSLEEP_NOROMAID_20B,
    PROVIDER_MODEL_TYPE.NEX_AGI_DEEPSEEK_V3_1_NEX_N1,
    PROVIDER_MODEL_TYPE.NEX_AGI_NEX_N2_MINI,
    PROVIDER_MODEL_TYPE.NEX_AGI_NEX_N2_PRO,
    PROVIDER_MODEL_TYPE.NEX_AGI_NEX_N2_PRO_FREE,
    PROVIDER_MODEL_TYPE.NEX_AGI_NEX_N2_5_MINI,
    PROVIDER_MODEL_TYPE.NEX_AGI_NEX_N2_5_MINI_FREE,
    PROVIDER_MODEL_TYPE.NEX_AGI_NEX_N2_5_PRO,
    PROVIDER_MODEL_TYPE.NEX_AGI_NEX_N2_5_PRO_FREE,
    PROVIDER_MODEL_TYPE.NEX_AGI_NEX_N2_6,
    PROVIDER_MODEL_TYPE.NOUSRESEARCH_DEEPHERMES_3_MISTRAL_24B_PREVIEW,
    PROVIDER_MODEL_TYPE.NOUSRESEARCH_HERMES_2_PRO_LLAMA_3_8B,
    PROVIDER_MODEL_TYPE.NOUSRESEARCH_HERMES_3_LLAMA_3_1_405B,
    PROVIDER_MODEL_TYPE.NOUSRESEARCH_HERMES_3_LLAMA_3_1_405B_FREE,
    PROVIDER_MODEL_TYPE.NOUSRESEARCH_HERMES_3_LLAMA_3_1_70B,
    PROVIDER_MODEL_TYPE.NOUSRESEARCH_HERMES_4_405B,
    PROVIDER_MODEL_TYPE.NOUSRESEARCH_HERMES_4_70B,
    PROVIDER_MODEL_TYPE.NVIDIA_LLAMA_3_1_NEMOTRON_70B_INSTRUCT,
    PROVIDER_MODEL_TYPE.NVIDIA_LLAMA_3_1_NEMOTRON_ULTRA_253B_V1,
    PROVIDER_MODEL_TYPE.NVIDIA_LLAMA_3_3_NEMOTRON_SUPER_49B_V1_5,
    PROVIDER_MODEL_TYPE.NVIDIA_NEMOTRON_3_NANO_30B_A3B,
    PROVIDER_MODEL_TYPE.NVIDIA_NEMOTRON_3_NANO_30B_A3B_FREE,
    PROVIDER_MODEL_TYPE.NVIDIA_NEMOTRON_3_SUPER_120B_A12B_FREE,
    PROVIDER_MODEL_TYPE.NVIDIA_NEMOTRON_3_ULTRA_550B_A55B_BATCH,
    PROVIDER_MODEL_TYPE.NVIDIA_NEMOTRON_3_5_CONTENT_SAFETY,
    PROVIDER_MODEL_TYPE.NVIDIA_NEMOTRON_3_5_CONTENT_SAFETY_FREE,
    PROVIDER_MODEL_TYPE.NVIDIA_NEMOTRON_NANO_12B_V2_VL,
    PROVIDER_MODEL_TYPE.NVIDIA_NEMOTRON_NANO_12B_V2_VL_FREE,
    PROVIDER_MODEL_TYPE.NVIDIA_NEMOTRON_NANO_9B_V2,
    PROVIDER_MODEL_TYPE.NVIDIA_NEMOTRON_NANO_9B_V2_FREE,
    PROVIDER_MODEL_TYPE.OPENAI_CHATGPT_4O_LATEST,
    PROVIDER_MODEL_TYPE.OPENAI_CODEX_MINI,
    PROVIDER_MODEL_TYPE.OPENAI_GPT_3_5_TURBO,
    PROVIDER_MODEL_TYPE.OPENAI_GPT_3_5_TURBO_0613,
    PROVIDER_MODEL_TYPE.OPENAI_GPT_3_5_TURBO_16K,
    PROVIDER_MODEL_TYPE.OPENAI_GPT_3_5_TURBO_INSTRUCT,
    PROVIDER_MODEL_TYPE.OPENAI_GPT_3_5_TURBO_BATCH,
    PROVIDER_MODEL_TYPE.OPENAI_GPT_4,
    PROVIDER_MODEL_TYPE.OPENAI_GPT_4_0314,
    PROVIDER_MODEL_TYPE.OPENAI_GPT_4_1106_PREVIEW,
    PROVIDER_MODEL_TYPE.OPENAI_GPT_4_TURBO,
    PROVIDER_MODEL_TYPE.OPENAI_GPT_4_TURBO_PREVIEW,
    PROVIDER_MODEL_TYPE.OPENAI_GPT_4_TURBO_BATCH,
    PROVIDER_MODEL_TYPE.OPENAI_GPT_4_1_MINI_BATCH,
    PROVIDER_MODEL_TYPE.OPENAI_GPT_4_1_NANO_BATCH,
    PROVIDER_MODEL_TYPE.OPENAI_GPT_4_1_BATCH,
    PROVIDER_MODEL_TYPE.OPENAI_GPT_4O_AUDIO_PREVIEW,
    PROVIDER_MODEL_TYPE.OPENAI_GPT_4O_MINI_SEARCH_PREVIEW,
    PROVIDER_MODEL_TYPE.OPENAI_GPT_4O_MINI_BATCH,
    PROVIDER_MODEL_TYPE.OPENAI_GPT_4O_SEARCH_PREVIEW,
    PROVIDER_MODEL_TYPE.OPENAI_GPT_4O_BATCH,
    PROVIDER_MODEL_TYPE.OPENAI_GPT_4O_EXTENDED,
    PROVIDER_MODEL_TYPE.OPENAI_GPT_5_CHAT,
    PROVIDER_MODEL_TYPE.OPENAI_GPT_5_CODEX,
    PROVIDER_MODEL_TYPE.OPENAI_GPT_5_CODEX_BATCH,
    PROVIDER_MODEL_TYPE.OPENAI_GPT_5_IMAGE,
    PROVIDER_MODEL_TYPE.OPENAI_GPT_5_IMAGE_MINI,
    PROVIDER_MODEL_TYPE.OPENAI_GPT_5_MINI_BATCH,
    PROVIDER_MODEL_TYPE.OPENAI_GPT_5_NANO_BATCH,
    PROVIDER_MODEL_TYPE.OPENAI_GPT_5_PRO,
    PROVIDER_MODEL_TYPE.OPENAI_GPT_5_PRO_BATCH,
    PROVIDER_MODEL_TYPE.OPENAI_GPT_5_1_CHAT,
    PROVIDER_MODEL_TYPE.OPENAI_GPT_5_1_BATCH,
    PROVIDER_MODEL_TYPE.OPENAI_GPT_5_2_CHAT,
    PROVIDER_MODEL_TYPE.OPENAI_GPT_5_2_CHAT_LATEST,
    PROVIDER_MODEL_TYPE.OPENAI_GPT_5_2_PRO_BATCH,
    PROVIDER_MODEL_TYPE.OPENAI_GPT_5_2_BATCH,
    PROVIDER_MODEL_TYPE.OPENAI_GPT_5_3_CHAT,
    PROVIDER_MODEL_TYPE.OPENAI_GPT_5_4_MINI_BATCH,
    PROVIDER_MODEL_TYPE.OPENAI_GPT_5_4_NANO_BATCH,
    PROVIDER_MODEL_TYPE.OPENAI_GPT_5_4_PRO_BATCH,
    PROVIDER_MODEL_TYPE.OPENAI_GPT_5_4_BATCH,
    PROVIDER_MODEL_TYPE.OPENAI_GPT_5_5_PRO_BATCH,
    PROVIDER_MODEL_TYPE.OPENAI_GPT_5_5_BATCH,
    PROVIDER_MODEL_TYPE.OPENAI_GPT_5_6_LUNA_PRO_BATCH,
    PROVIDER_MODEL_TYPE.OPENAI_GPT_5_6_LUNA_BATCH,
    PROVIDER_MODEL_TYPE.OPENAI_GPT_5_6_SOL_PRO_BATCH,
    PROVIDER_MODEL_TYPE.OPENAI_GPT_5_6_SOL_BATCH,
    PROVIDER_MODEL_TYPE.OPENAI_GPT_5_6_TERRA_PRO_BATCH,
    PROVIDER_MODEL_TYPE.OPENAI_GPT_5_6_TERRA_BATCH,
    PROVIDER_MODEL_TYPE.OPENAI_GPT_5_BATCH,
    PROVIDER_MODEL_TYPE.OPENAI_GPT_6_ASTRA_PRO_BATCH,
    PROVIDER_MODEL_TYPE.OPENAI_GPT_6_ASTRA_BATCH,
    PROVIDER_MODEL_TYPE.OPENAI_GPT_6_LUNA_PRO_BATCH,
    PROVIDER_MODEL_TYPE.OPENAI_GPT_6_LUNA_BATCH,
    PROVIDER_MODEL_TYPE.OPENAI_GPT_6_SOL_PRO_BATCH,
    PROVIDER_MODEL_TYPE.OPENAI_GPT_6_SOL_BATCH,
    PROVIDER_MODEL_TYPE.OPENAI_GPT_6_1_SOL_PRO_BATCH,
    PROVIDER_MODEL_TYPE.OPENAI_GPT_6_1_SOL_BATCH,
    PROVIDER_MODEL_TYPE.OPENAI_GPT_6_1_TERRA_PRO_BATCH,
    PROVIDER_MODEL_TYPE.OPENAI_GPT_6_1_TERRA_BATCH,
    PROVIDER_MODEL_TYPE.OPENAI_GPT_6_2_ASTRA_PRO_BATCH,
    PROVIDER_MODEL_TYPE.OPENAI_GPT_6_2_ASTRA_BATCH,
    PROVIDER_MODEL_TYPE.OPENAI_GPT_6_2_SOL_PRO_BATCH,
    PROVIDER_MODEL_TYPE.OPENAI_GPT_6_2_SOL_BATCH,
    PROVIDER_MODEL_TYPE.OPENAI_GPT_6_3_ASTRA_BATCH,
    PROVIDER_MODEL_TYPE.OPENAI_GPT_AUDIO,
    PROVIDER_MODEL_TYPE.OPENAI_GPT_AUDIO_MINI,
    PROVIDER_MODEL_TYPE.OPENAI_GPT_OSS_120B_BATCH,
    PROVIDER_MODEL_TYPE.OPENAI_GPT_OSS_120B_EXACTO,
    PROVIDER_MODEL_TYPE.OPENAI_GPT_OSS_120B_FREE,
    PROVIDER_MODEL_TYPE.OPENAI_GPT_OSS_20B_BATCH,
    PROVIDER_MODEL_TYPE.OPENAI_GPT_OSS_20B_FREE,
    PROVIDER_MODEL_TYPE.OPENAI_O1,
    PROVIDER_MODEL_TYPE.OPENAI_O1_PRO,
    PROVIDER_MODEL_TYPE.OPENAI_O1_PRO_BATCH,
    PROVIDER_MODEL_TYPE.OPENAI_O1_BATCH,
    PROVIDER_MODEL_TYPE.OPENAI_O3,
    PROVIDER_MODEL_TYPE.OPENAI_O3_DEEP_RESEARCH,
    PROVIDER_MODEL_TYPE.OPENAI_O3_MINI,
    PROVIDER_MODEL_TYPE.OPENAI_O3_MINI_HIGH,
    PROVIDER_MODEL_TYPE.OPENAI_O3_MINI_HIGH_BATCH,
    PROVIDER_MODEL_TYPE.OPENAI_O3_MINI_BATCH,
    PROVIDER_MODEL_TYPE.OPENAI_O3_PRO,
    PROVIDER_MODEL_TYPE.OPENAI_O3_PRO_BATCH,
    PROVIDER_MODEL_TYPE.OPENAI_O3_BATCH,
    PROVIDER_MODEL_TYPE.OPENAI_O4_MINI,
    PROVIDER_MODEL_TYPE.OPENAI_O4_MINI_DEEP_RESEARCH,
    PROVIDER_MODEL_TYPE.OPENAI_O4_MINI_HIGH,
    PROVIDER_MODEL_TYPE.OPENAI_O4_MINI_HIGH_BATCH,
    PROVIDER_MODEL_TYPE.OPENAI_O4_MINI_BATCH,
    PROVIDER_MODEL_TYPE.OPENGVLAB_INTERNVL3_78B,
    PROVIDER_MODEL_TYPE.OPENROUTER_BODYBUILDER,
    PROVIDER_MODEL_TYPE.OPENROUTER_ELEPHANT_ALPHA,
    PROVIDER_MODEL_TYPE.OPENROUTER_HEALER_ALPHA,
    PROVIDER_MODEL_TYPE.OPENROUTER_HUNTER_ALPHA,
    PROVIDER_MODEL_TYPE.OPENROUTER_OWL_ALPHA,
    PROVIDER_MODEL_TYPE.PERPLEXITY_SONAR_REASONING,
    PROVIDER_MODEL_TYPE.POOLSIDE_LAGUNA_M_1,
    PROVIDER_MODEL_TYPE.POOLSIDE_LAGUNA_M_1_FREE,
    PROVIDER_MODEL_TYPE.POOLSIDE_LAGUNA_S_2_1,
    PROVIDER_MODEL_TYPE.POOLSIDE_LAGUNA_S_2_1_FREE,
    PROVIDER_MODEL_TYPE.POOLSIDE_LAGUNA_XS_2_1,
    PROVIDER_MODEL_TYPE.POOLSIDE_LAGUNA_XS_2_1_FREE,
    PROVIDER_MODEL_TYPE.POOLSIDE_LAGUNA_XS_2,
    PROVIDER_MODEL_TYPE.POOLSIDE_LAGUNA_XS_2_FREE,
    PROVIDER_MODEL_TYPE.PRIME_INTELLECT_INTELLECT_3,
    PROVIDER_MODEL_TYPE.QWEN_QWEN_2_5_72B_INSTRUCT_FREE,
    PROVIDER_MODEL_TYPE.QWEN_QWEN_2_5_7B_INSTRUCT,
    PROVIDER_MODEL_TYPE.QWEN_QWEN_2_5_CODER_32B_INSTRUCT_FREE,
    PROVIDER_MODEL_TYPE.QWEN_QWEN_2_5_VL_7B_INSTRUCT,
    PROVIDER_MODEL_TYPE.QWEN_QWEN_MAX,
    PROVIDER_MODEL_TYPE.QWEN_QWEN_PLUS_2025_07_28,
    PROVIDER_MODEL_TYPE.QWEN_QWEN_PLUS_2025_07_28_THINKING,
    PROVIDER_MODEL_TYPE.QWEN_QWEN_TURBO,
    PROVIDER_MODEL_TYPE.QWEN_QWEN_VL_MAX,
    PROVIDER_MODEL_TYPE.QWEN_QWEN_VL_PLUS,
    PROVIDER_MODEL_TYPE.QWEN_QWEN2_5_CODER_7B_INSTRUCT,
    PROVIDER_MODEL_TYPE.QWEN_QWEN2_5_VL_32B_INSTRUCT,
    PROVIDER_MODEL_TYPE.QWEN_QWEN2_5_VL_32B_INSTRUCT_FREE,
    PROVIDER_MODEL_TYPE.QWEN_QWEN3_14B_FREE,
    PROVIDER_MODEL_TYPE.QWEN_QWEN3_235B_A22B,
    PROVIDER_MODEL_TYPE.QWEN_QWEN3_235B_A22B_THINKING_2507,
    PROVIDER_MODEL_TYPE.QWEN_QWEN3_235B_A22B_FREE,
    PROVIDER_MODEL_TYPE.QWEN_QWEN3_30B_A3B_THINKING_2507,
    PROVIDER_MODEL_TYPE.QWEN_QWEN3_30B_A3B_FREE,
    PROVIDER_MODEL_TYPE.QWEN_QWEN3_4B_FREE,
    PROVIDER_MODEL_TYPE.QWEN_QWEN3_8B,
    PROVIDER_MODEL_TYPE.QWEN_QWEN3_CODER_PLUS,
    PROVIDER_MODEL_TYPE.QWEN_QWEN3_CODER_EXACTO,
    PROVIDER_MODEL_TYPE.QWEN_QWEN3_CODER_FREE,
    PROVIDER_MODEL_TYPE.QWEN_QWEN3_MAX,
    PROVIDER_MODEL_TYPE.QWEN_QWEN3_MAX_THINKING,
    PROVIDER_MODEL_TYPE.QWEN_QWEN3_NEXT_80B_A3B_INSTRUCT_FREE,
    PROVIDER_MODEL_TYPE.QWEN_QWEN3_NEXT_80B_A3B_THINKING,
    PROVIDER_MODEL_TYPE.QWEN_QWEN3_VL_235B_A22B_THINKING,
    PROVIDER_MODEL_TYPE.QWEN_QWEN3_VL_30B_A3B_THINKING,
    PROVIDER_MODEL_TYPE.QWEN_QWEN3_VL_32B_INSTRUCT,
    PROVIDER_MODEL_TYPE.QWEN_QWEN3_VL_8B_THINKING,
    PROVIDER_MODEL_TYPE.QWEN_QWEN3_5_9B_BATCH,
    PROVIDER_MODEL_TYPE.QWEN_QWEN3_6_MAX_PREVIEW,
    PROVIDER_MODEL_TYPE.QWEN_QWEN3_6_PLUS_PREVIEW_FREE,
    PROVIDER_MODEL_TYPE.QWEN_QWEN3_6_PLUS_FREE,
    PROVIDER_MODEL_TYPE.QWEN_QWEN3_7_PLUS_BATCH,
    PROVIDER_MODEL_TYPE.QWEN_QWEN3_8_2_4T_A95B_BATCH,
    PROVIDER_MODEL_TYPE.QWEN_QWEN3_8_27B_BATCH,
    PROVIDER_MODEL_TYPE.QWEN_QWEN3_8_27B_FREE,
    PROVIDER_MODEL_TYPE.QWEN_QWEN3_8_FLASH_NEXT,
    PROVIDER_MODEL_TYPE.QWEN_QWEN3_8_MAX,
    PROVIDER_MODEL_TYPE.QWEN_QWEN3_8_MAX_0902_BATCH,
    PROVIDER_MODEL_TYPE.QWEN_QWEN4_35B_A3B_BATCH,
    PROVIDER_MODEL_TYPE.QWEN_QWQ_32B,
    PROVIDER_MODEL_TYPE.RAIFLE_SORCERERLM_8X22B,
    PROVIDER_MODEL_TYPE.RECURSIVE_FLINT_V1_0_FREE,
    PROVIDER_MODEL_TYPE.REKA_REKA_EDGE,
    PROVIDER_MODEL_TYPE.RELACE_RELACE_APPLY_3,
    PROVIDER_MODEL_TYPE.SAO10K_L3_EURYALE_70B,
    PROVIDER_MODEL_TYPE.SAO10K_L3_1_70B_HANAMI_X1,
    PROVIDER_MODEL_TYPE.SAO10K_L3_1_EURYALE_70B,
    PROVIDER_MODEL_TYPE.SAO10K_L3_3_EURYALE_70B,
    PROVIDER_MODEL_TYPE.SCALEDOWN_TOOLCALL_FAST_FREE,
    PROVIDER_MODEL_TYPE.STEALTH_CROUTON_ALPHA,
    PROVIDER_MODEL_TYPE.STEALTH_OX_ALPHA,
    PROVIDER_MODEL_TYPE.STEALTH_SPACE_BUNNY_ALPHA,
    PROVIDER_MODEL_TYPE.STEALTH_UNION_ALPHA,
    PROVIDER_MODEL_TYPE.STEPFUN_AI_STEP3,
    PROVIDER_MODEL_TYPE.STEPFUN_STEP_3_5_FLASH,
    PROVIDER_MODEL_TYPE.STEPFUN_STEP_3_5_FLASH_FREE,
    PROVIDER_MODEL_TYPE.STEPFUN_STEP_5_PREVIEW,
    PROVIDER_MODEL_TYPE.SWITCHPOINT_ROUTER,
    PROVIDER_MODEL_TYPE.TENCENT_HUNYUAN_A13B_INSTRUCT,
    PROVIDER_MODEL_TYPE.TENCENT_HY3,
    PROVIDER_MODEL_TYPE.TENCENT_HY3_PREVIEW,
    PROVIDER_MODEL_TYPE.TENCENT_HY3_PREVIEW_FREE,
    PROVIDER_MODEL_TYPE.TENCENT_HY3_FREE,
    PROVIDER_MODEL_TYPE.TENCENT_HY4_PREVIEW,
    PROVIDER_MODEL_TYPE.THEDRUMMER_ANUBIS_70B_V1_1,
    PROVIDER_MODEL_TYPE.THEDRUMMER_ROCINANTE_12B,
    PROVIDER_MODEL_TYPE.THINKINGMACHINES_INKLING_2_SMALL_FREE,
    PROVIDER_MODEL_TYPE.THINKINGMACHINES_INKLING_SMALL,
    PROVIDER_MODEL_TYPE.THINKINGMACHINES_INKLING_SMALL_BATCH,
    PROVIDER_MODEL_TYPE.THINKINGMACHINES_INKLING_SMALL_FREE,
    PROVIDER_MODEL_TYPE.THINKINGMACHINES_INKLING_BATCH,
    PROVIDER_MODEL_TYPE.THINKINGMACHINES_INKLING_FREE,
    PROVIDER_MODEL_TYPE.THUDM_GLM_4_1V_9B_THINKING,
    PROVIDER_MODEL_TYPE.TNGTECH_DEEPSEEK_R1T_CHIMERA,
    PROVIDER_MODEL_TYPE.TNGTECH_DEEPSEEK_R1T_CHIMERA_FREE,
    PROVIDER_MODEL_TYPE.TNGTECH_DEEPSEEK_R1T2_CHIMERA_FREE,
    PROVIDER_MODEL_TYPE.UNBIASED_PARETO,
    PROVIDER_MODEL_TYPE.UNBIASED_PARETO_26_10,
    PROVIDER_MODEL_TYPE.UNBIASED_PARETO_26_10_PREVIEW,
    PROVIDER_MODEL_TYPE.UNBIASED_PARETO_26_9,
    PROVIDER_MODEL_TYPE.UNDI95_REMM_SLERP_L2_13B,
    PROVIDER_MODEL_TYPE.UPSTAGE_SOLAR_MINI4,
    PROVIDER_MODEL_TYPE.UPSTAGE_SOLAR_PRO_3,
    PROVIDER_MODEL_TYPE.X_AI_GROK_3,
    PROVIDER_MODEL_TYPE.X_AI_GROK_3_BETA,
    PROVIDER_MODEL_TYPE.X_AI_GROK_3_MINI,
    PROVIDER_MODEL_TYPE.X_AI_GROK_3_MINI_BETA,
    PROVIDER_MODEL_TYPE.X_AI_GROK_4,
    PROVIDER_MODEL_TYPE.X_AI_GROK_4_FAST,
    PROVIDER_MODEL_TYPE.X_AI_GROK_4_1_FAST,
    PROVIDER_MODEL_TYPE.X_AI_GROK_4_1_FAST_FREE,
    PROVIDER_MODEL_TYPE.X_AI_GROK_4_20_BETA,
    PROVIDER_MODEL_TYPE.X_AI_GROK_4_20_MULTI_AGENT_BETA,
    PROVIDER_MODEL_TYPE.X_AI_GROK_4_3_BATCH,
    PROVIDER_MODEL_TYPE.X_AI_GROK_4_6_BATCH,
    PROVIDER_MODEL_TYPE.X_AI_GROK_4_7_BATCH,
    PROVIDER_MODEL_TYPE.X_AI_GROK_BUILD_0_1,
    PROVIDER_MODEL_TYPE.X_AI_GROK_CODE_FAST_1,
    PROVIDER_MODEL_TYPE.XIAOMI_MIMO_V2_FLASH,
    PROVIDER_MODEL_TYPE.XIAOMI_MIMO_V2_OMNI,
    PROVIDER_MODEL_TYPE.XIAOMI_MIMO_V2_PRO,
    PROVIDER_MODEL_TYPE.XIAOMI_MIMO_V2_5,
    PROVIDER_MODEL_TYPE.XIAOMI_MIMO_V2_5_PRO,
    PROVIDER_MODEL_TYPE.XINGCHEN_AGI_XING4_0_29B_A4B_FREE,
    PROVIDER_MODEL_TYPE.Z_AI_GLM_4_32B,
    PROVIDER_MODEL_TYPE.Z_AI_GLM_4_5,
    PROVIDER_MODEL_TYPE.Z_AI_GLM_4_5_AIR_FREE,
    PROVIDER_MODEL_TYPE.Z_AI_GLM_4_5V,
    PROVIDER_MODEL_TYPE.Z_AI_GLM_4_6_EXACTO,
    PROVIDER_MODEL_TYPE.Z_AI_GLM_5_TURBO,
    PROVIDER_MODEL_TYPE.Z_AI_GLM_5_2_BATCH,
    PROVIDER_MODEL_TYPE.Z_AI_GLM_5_2_FREE,
    PROVIDER_MODEL_TYPE.Z_AI_GLM_5_3_FLASH_BATCH,
    PROVIDER_MODEL_TYPE.Z_AI_GLM_5_3_BATCH,
    PROVIDER_MODEL_TYPE.GOOGLE_GEMINI_HYDROGEN_LATEST,
    PROVIDER_MODEL_TYPE.MOONSHOTAI_KIMI_LATEST_TEE,
    PROVIDER_MODEL_TYPE.OPENAI_GPT_LATEST,
  ],
  [PROVIDER_TYPE.GEMINI]: [
    PROVIDER_MODEL_TYPE.AQA,
    PROVIDER_MODEL_TYPE.GEMINI_1_0_PRO,
    PROVIDER_MODEL_TYPE.GEMINI_1_5_FLASH_LATEST,
    PROVIDER_MODEL_TYPE.GEMINI_1_5_PRO_LATEST,
    PROVIDER_MODEL_TYPE.GEMINI_2_0_FLASH,
    PROVIDER_MODEL_TYPE.GEMINI_2_0_FLASH_LITE,
    PROVIDER_MODEL_TYPE.GEMINI_2_5_FLASH_IMAGE,
    PROVIDER_MODEL_TYPE.GEMINI_3_PRO_IMAGE,
    PROVIDER_MODEL_TYPE.GEMINI_3_PRO_IMAGE_PREVIEW,
    PROVIDER_MODEL_TYPE.GEMINI_3_PRO,
    PROVIDER_MODEL_TYPE.GEMINI_3_1_FLASH_IMAGE,
    PROVIDER_MODEL_TYPE.GEMINI_3_1_FLASH_IMAGE_PREVIEW,
    PROVIDER_MODEL_TYPE.GEMINI_3_1_FLASH_LITE_IMAGE,
    PROVIDER_MODEL_TYPE.GEMINI_3_1_FLASH_LITE_PREVIEW,
    PROVIDER_MODEL_TYPE.GEMINI_3_1_FLASH_TTS_PREVIEW,
    PROVIDER_MODEL_TYPE.GEMINI_3_8_FLASH_LITE_TTS,
    PROVIDER_MODEL_TYPE.GEMINI_3_8_FLASH_TTS,
    PROVIDER_MODEL_TYPE.GEMINI_FLASH_LATEST_HIGH_RES_EXP,
    PROVIDER_MODEL_TYPE.GEMINI_NANO_BANANA_2_1,
    PROVIDER_MODEL_TYPE.GEMINI_OMNI_1_1_FLASH,
    PROVIDER_MODEL_TYPE.GEMINI_OMNI_1_2_FLASH,
    PROVIDER_MODEL_TYPE.GEMINI_OMNI_FLASH_PREVIEW,
    PROVIDER_MODEL_TYPE.GEMINI_PRO_VISION,
    PROVIDER_MODEL_TYPE.LYRIA_3_CLIP_PREVIEW,
    PROVIDER_MODEL_TYPE.LYRIA_3_PRO_PREVIEW,
    PROVIDER_MODEL_TYPE.LYRIA_3_5,
    PROVIDER_MODEL_TYPE.NANO_BANANA_PRO_PREVIEW,
    PROVIDER_MODEL_TYPE.TEXT_EMBEDDING,
  ],
  [PROVIDER_TYPE.VERTEX_AI]: [
    PROVIDER_MODEL_TYPE.VERTEX_AI_GEMINI_2_0_FLASH,
    PROVIDER_MODEL_TYPE.VERTEX_AI_GEMINI_2_0_FLASH_LITE,
    PROVIDER_MODEL_TYPE.VERTEX_AI_GEMINI_2_5_FLASH_LITE_PREVIEW_06_17,
    PROVIDER_MODEL_TYPE.VERTEX_AI_GEMINI_2_5_PRO_PREVIEW_04_17,
    PROVIDER_MODEL_TYPE.VERTEX_AI_GEMINI_2_5_PRO_EXP_03_25,
    PROVIDER_MODEL_TYPE.VERTEX_AI_GEMINI_2_5_PRO_PREVIEW_03_25,
    PROVIDER_MODEL_TYPE.VERTEX_AI_GEMINI_2_5_PRO_PREVIEW_05_06,
    PROVIDER_MODEL_TYPE.VERTEX_AI_GEMINI_3_PRO,
    PROVIDER_MODEL_TYPE.VERTEX_AI_GEMINI_3_1_FLASH_LITE_PREVIEW,
    PROVIDER_MODEL_TYPE.VERTEX_AI_GEMINI_OMNI_1_1_FLASH,
    PROVIDER_MODEL_TYPE.VERTEX_AI_GEMINI_OMNI_1_1_FLASH_PREVIEW,
    PROVIDER_MODEL_TYPE.VERTEX_AI_GEMINI_OMNI_1_2_FLASH,
    PROVIDER_MODEL_TYPE.VERTEX_AI_GEMINI_ROBOTICS_ER_2,
    PROVIDER_MODEL_TYPE.VERTEX_AI_GEMINI_ROBOTICS_ER_2_PREVIEW,
  ],
};
