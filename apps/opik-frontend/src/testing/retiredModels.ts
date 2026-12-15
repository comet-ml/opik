import {
  getLatestProviderModelsSnapshot,
  setLatestProviderModelsSnapshot,
} from "@/lib/modelRegistryStore";
import { PROVIDER_MODEL_TYPE, PROVIDER_TYPE } from "@/types/providers";

// The app's store holds the whole registry, so a saved prompt on a retired model still resolves. Tests start from
// the static seed, which holds only the picker, and the model sync drops a model from it once its provider retires
// it. Add a model here when a sync takes one the tests use out of the picker.
const RETIRED_MODELS: Partial<Record<PROVIDER_TYPE, PROVIDER_MODEL_TYPE[]>> = {
  [PROVIDER_TYPE.OPEN_AI]: [
    PROVIDER_MODEL_TYPE.GPT_5_NANO,
    PROVIDER_MODEL_TYPE.GPT_O3,
    PROVIDER_MODEL_TYPE.GPT_O4_MINI,
  ],
  [PROVIDER_TYPE.OPEN_ROUTER]: [
    PROVIDER_MODEL_TYPE.GOOGLE_GEMINI_2_5_FLASH,
    PROVIDER_MODEL_TYPE.OPENAI_GPT_3_5_TURBO_0613,
    PROVIDER_MODEL_TYPE.OPENAI_GPT_5_NANO,
    PROVIDER_MODEL_TYPE.OPENAI_O3,
    PROVIDER_MODEL_TYPE.OPENAI_O3_PRO,
    PROVIDER_MODEL_TYPE.SAO10K_L3_LUNARIS_8B,
  ],
};

export const addRetiredModelsToSnapshot = (): void => {
  const snapshot = getLatestProviderModelsSnapshot();
  const withRetired = { ...snapshot };
  Object.entries(RETIRED_MODELS).forEach(([provider, models]) => {
    const listed = snapshot[provider] ?? [];
    const listedValues = new Set(listed.map((option) => option.value));
    withRetired[provider] = [
      ...listed,
      ...models
        .filter((model) => !listedValues.has(model))
        .map((model) => ({ value: model, label: model })),
    ];
  });
  setLatestProviderModelsSnapshot(withRetired);
};
