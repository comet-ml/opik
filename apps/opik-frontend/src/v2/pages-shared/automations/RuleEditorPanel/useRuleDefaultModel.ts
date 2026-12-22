import { useCallback } from "react";
import first from "lodash/first";

import useAppStore from "@/store/AppStore";
import useLLMProviderModelsData, {
  ModelUnavailableReasonCheck,
} from "@/hooks/useLLMProviderModelsData";
import useLastPickedModel from "@/hooks/useLastPickedModel";
import useProviderKeys from "@/api/provider-keys/useProviderKeys";
import {
  COMPOSED_PROVIDER_TYPE,
  PROVIDER_MODEL_TYPE,
  PROVIDER_TYPE,
} from "@/types/providers";
import { parseComposedProviderType } from "@/lib/provider";
import {
  DECISION_MODELS,
  DECISIONS_API_MODELS,
} from "@/constants/decisionModels";
import {
  RULE_DEFAULT_MODEL_BY_PROVIDER,
  RULE_LAST_PICKED_MODEL,
} from "@/v2/pages-shared/automations/RuleEditorPanel/constants";

export type RuleDefaultModel = {
  model: PROVIDER_MODEL_TYPE | "";
  provider: COMPOSED_PROVIDER_TYPE | "";
  decisionModel: PROVIDER_MODEL_TYPE | "";
};

export const calculateDecisionRuleDefaultModel = (
  setupProviders: COMPOSED_PROVIDER_TYPE[],
  getModelUnavailableReason: ModelUnavailableReasonCheck,
): PROVIDER_MODEL_TYPE | "" => {
  const jev = DECISION_MODELS[0].value;
  if (!getModelUnavailableReason(jev, PROVIDER_TYPE.OPEN_ROUTER)) return jev;

  return (
    DECISIONS_API_MODELS.find((decisionModel) =>
      setupProviders.includes(decisionModel.provider),
    )?.value ?? ""
  );
};

export const useCalculateRuleDefaultModel = () => {
  const {
    calculateModelProvider,
    calculateDefaultModel,
    isDropdownModel,
    getModelUnavailableReason,
  } = useLLMProviderModelsData();

  return useCallback(
    (
      lastPicked: PROVIDER_MODEL_TYPE | "",
      setupProviders: COMPOSED_PROVIDER_TYPE[],
      preferredProvider?: COMPOSED_PROVIDER_TYPE,
    ): PROVIDER_MODEL_TYPE | "" => {
      const lastPickedProvider = calculateModelProvider(
        lastPicked,
        preferredProvider,
      );
      if (
        setupProviders.includes(lastPickedProvider) &&
        isDropdownModel(lastPicked, lastPickedProvider)
      ) {
        return lastPicked;
      }

      const composedProvider = preferredProvider ?? first(setupProviders);
      if (!composedProvider) return "";
      const ruleDefaultModel =
        RULE_DEFAULT_MODEL_BY_PROVIDER[
          parseComposedProviderType(composedProvider)
        ];
      return ruleDefaultModel &&
        !getModelUnavailableReason(ruleDefaultModel, composedProvider)
        ? ruleDefaultModel
        : calculateDefaultModel("", setupProviders, composedProvider);
    },
    [
      calculateModelProvider,
      calculateDefaultModel,
      isDropdownModel,
      getModelUnavailableReason,
    ],
  );
};

const useRuleDefaultModel = () => {
  const workspaceName = useAppStore((state) => state.activeWorkspaceName);
  const {
    calculateModelProvider,
    getModelUnavailableReason,
    isFetched: isModelsFetched,
  } = useLLMProviderModelsData();
  const calculateRuleDefaultModel = useCalculateRuleDefaultModel();
  const { data: providerKeysData, isFetched: isProviderKeysFetched } =
    useProviderKeys({ workspaceName });
  const [lastPickedModel] = useLastPickedModel({
    key: RULE_LAST_PICKED_MODEL,
  });

  // Not !isPending: a failed keys query goes back to pending each time the form mounts a new observer of it,
  // and the panel unmounts the form while it's not ready, so a keys error would refetch in a loop.
  const isReady = isModelsFetched && isProviderKeysFetched;
  const setupProviders = (providerKeysData?.content ?? []).map(
    (p) => p.ui_composed_provider,
  );
  const model = isReady
    ? calculateRuleDefaultModel(lastPickedModel, setupProviders)
    : "";
  const defaultModel: RuleDefaultModel = {
    model,
    provider: calculateModelProvider(model),
    decisionModel: isReady
      ? calculateDecisionRuleDefaultModel(
          setupProviders,
          getModelUnavailableReason,
        )
      : DECISION_MODELS[0].value,
  };

  return { isReady, defaultModel };
};

export default useRuleDefaultModel;
