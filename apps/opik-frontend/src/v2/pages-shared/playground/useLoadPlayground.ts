import { useCallback, useMemo } from "react";
import { useNavigate } from "@tanstack/react-router";
import sortBy from "lodash/sortBy";
import useLocalStorageState from "use-local-storage-state";

import useAppStore, { useActiveProjectId } from "@/store/AppStore";
import {
  usePromptMap,
  useSetPromptMap,
  useSetDatasetType,
  useSetExperimentName,
  useLastActiveProjectId,
  useSetLastActiveProjectId,
} from "@/store/PlaygroundStore";
import { generateDefaultPrompt, isPlaygroundEmpty } from "@/lib/playground";
import { getRoutableProviderModelValue } from "@/lib/modelUtils";
import { DATASET_TYPE } from "@/types/datasets";
import {
  generateDefaultLLMPromptMessage,
  getTextFromMessageContent,
  parseChatTemplateToLLMMessages,
} from "@/lib/llm";
import {
  PLAYGROUND_LAST_PICKED_MODEL,
  PLAYGROUND_SELECTED_DATASET_VERSION_KEY,
} from "@/constants/llm";
import useLastPickedModel from "@/hooks/useLastPickedModel";
import useLLMProviderModelsData from "@/hooks/useLLMProviderModelsData";
import useProviderKeys from "@/api/provider-keys/useProviderKeys";
import { MessageContent } from "@/types/llm";
import { PROMPT_TEMPLATE_STRUCTURE } from "@/types/prompts";
import { COMPOSED_PROVIDER_TYPE, PROVIDER_MODEL_TYPE } from "@/types/providers";
import { formatDatasetVersionKey } from "@/utils/datasetVersionStorage";
import useResetPlaygroundSession from "@/v2/pages-shared/playground/useResetPlaygroundSession";

interface NamedPromptContent {
  name: string;
  content: MessageContent;
}

interface LoadPlaygroundOptions {
  promptContent?: MessageContent;
  promptId?: string;
  promptVersionId?: string;
  autoImprove?: boolean;
  datasetId?: string;
  datasetVersionId?: string;
  datasetType?: DATASET_TYPE | null;
  templateStructure?: PROMPT_TEMPLATE_STRUCTURE;
  namedPrompts?: NamedPromptContent[];
  // Used instead of the last picked model when a configured provider offers it
  // in the model dropdown, e.g. the model a logged LLM span ran on.
  preferredModel?: PROVIDER_MODEL_TYPE;
  // Checked first for preferredModel, which more than one provider can offer.
  preferredProvider?: COMPOSED_PROVIDER_TYPE;
}

function useLoadPlayground() {
  const workspaceName = useAppStore((state) => state.activeWorkspaceName);
  const activeProjectId = useActiveProjectId();
  const navigate = useNavigate();

  const promptMap = usePromptMap();
  const setPromptMap = useSetPromptMap();
  const setDatasetType = useSetDatasetType();
  const setExperimentName = useSetExperimentName();
  const lastActiveProjectId = useLastActiveProjectId();
  const setLastActiveProjectId = useSetLastActiveProjectId();
  const resetPlaygroundSession = useResetPlaygroundSession();

  const [lastPickedModel] = useLastPickedModel({
    key: PLAYGROUND_LAST_PICKED_MODEL,
  });
  const {
    calculateModelProvider,
    calculateDefaultModel,
    isDropdownModel,
    isPending: isPendingModels,
  } = useLLMProviderModelsData();

  const { data: providerKeysData, isPending: isPendingProviderKeys } =
    useProviderKeys({
      workspaceName,
    });

  const [, setDatasetVersionKey] = useLocalStorageState<string | null>(
    PLAYGROUND_SELECTED_DATASET_VERSION_KEY,
    {
      defaultValue: null,
    },
  );

  const providerKeys = useMemo(() => {
    return providerKeysData?.content?.map((c) => c.ui_composed_provider) || [];
  }, [providerKeysData]);

  const createPromptFromContent = useCallback(
    (
      content: MessageContent,
      options: {
        promptId?: string;
        promptVersionId?: string;
        autoImprove?: boolean;
        templateStructure?: PROMPT_TEMPLATE_STRUCTURE;
        initPrompt?: Partial<ReturnType<typeof generateDefaultPrompt>>;
        preferredModel?: PROVIDER_MODEL_TYPE;
        preferredProvider?: COMPOSED_PROVIDER_TYPE;
      } = {},
    ) => {
      const {
        promptId,
        promptVersionId,
        autoImprove = false,
        templateStructure,
        initPrompt,
        preferredModel,
        preferredProvider,
      } = options;

      // A bare model id can be listed under more than one provider (Gemini and
      // Vertex AI), so resolve the model against the configured provider that
      // offers it. A model outside the dropdown wouldn't survive
      // generateDefaultPrompt, so it leaves the last picked model in place.
      const preferredModelProvider = preferredModel
        ? sortBy(providerKeys, (key) => key !== preferredProvider).find((key) =>
            isDropdownModel(preferredModel, key),
          )
        : undefined;

      const newPrompt = generateDefaultPrompt({
        initPrompt,
        setupProviders: providerKeys,
        lastPickedModel:
          preferredModel && preferredModelProvider
            ? getRoutableProviderModelValue(
                preferredModelProvider,
                preferredModel,
              )
            : lastPickedModel,
        providerResolver: (model) =>
          calculateModelProvider(model, preferredModelProvider),
        modelResolver: (model, setupProviders) =>
          calculateDefaultModel(model, setupProviders, preferredModelProvider),
        isDropdownModel,
      });

      if (templateStructure === PROMPT_TEMPLATE_STRUCTURE.CHAT) {
        if (promptId) {
          newPrompt.loadedChatPromptId = promptId;
        }
        if (promptVersionId) {
          newPrompt.loadedChatPromptVersionId = promptVersionId;
        }

        try {
          const contentString = getTextFromMessageContent(content);
          const parsedMessages = parseChatTemplateToLLMMessages(contentString, {
            promptId,
            promptVersionId,
            useTimestamp: true,
          });

          if (parsedMessages.length > 0) {
            newPrompt.messages = parsedMessages;
          } else {
            newPrompt.messages = [
              generateDefaultLLMPromptMessage({
                content,
                promptId,
                promptVersionId,
                autoImprove,
              }),
            ];
          }
        } catch (error) {
          console.error("Failed to parse chat prompt:", error);
          newPrompt.messages = [
            generateDefaultLLMPromptMessage({
              content,
              promptId,
              promptVersionId,
              autoImprove,
            }),
          ];
        }
      } else if (content || promptId) {
        newPrompt.messages = [
          generateDefaultLLMPromptMessage({
            content,
            promptId,
            promptVersionId,
            autoImprove,
          }),
        ];
      }

      return newPrompt;
    },
    [
      calculateDefaultModel,
      calculateModelProvider,
      isDropdownModel,
      lastPickedModel,
      providerKeys,
    ],
  );

  const loadPlayground = useCallback(
    (options: LoadPlaygroundOptions = {}) => {
      const {
        promptContent = "",
        promptId,
        promptVersionId,
        autoImprove = false,
        datasetId,
        datasetVersionId,
        datasetType,
        templateStructure,
        namedPrompts,
        preferredModel,
        preferredProvider,
      } = options;

      let promptIds: string[];
      let promptMap: Record<string, ReturnType<typeof generateDefaultPrompt>>;

      if (namedPrompts && namedPrompts.length > 0) {
        const prompts = namedPrompts.map((np) =>
          createPromptFromContent(np.content, {
            templateStructure: PROMPT_TEMPLATE_STRUCTURE.CHAT,
            initPrompt: { name: np.name },
          }),
        );
        promptIds = prompts.map((p) => p.id);
        promptMap = Object.fromEntries(prompts.map((p) => [p.id, p]));
      } else {
        const newPrompt = createPromptFromContent(promptContent, {
          promptId,
          promptVersionId,
          autoImprove,
          templateStructure,
          preferredModel,
          preferredProvider,
        });
        promptIds = [newPrompt.id];
        promptMap = { [newPrompt.id]: newPrompt };
      }

      // The Playground resets on a project switch, which would also drop the prompts loaded here,
      // so do the switch's reset now (before the dataset below is applied) and mark it done.
      if (lastActiveProjectId != activeProjectId) {
        resetPlaygroundSession();
        setLastActiveProjectId(activeProjectId);
      }

      setPromptMap(promptIds, promptMap);

      if (datasetId && datasetVersionId) {
        const versionKey = formatDatasetVersionKey(datasetId, datasetVersionId);
        setDatasetVersionKey(versionKey);
      } else if (datasetId) {
        console.warn(
          "useLoadPlayground: datasetId provided without datasetVersionId — dataset context will not be set",
        );
      }

      setDatasetType(datasetType ?? null);
      setExperimentName(null);

      navigate({
        to: "/$workspaceName/projects/$projectId/playground",
        params: {
          workspaceName,
          projectId: activeProjectId!,
        },
      });
    },
    [
      createPromptFromContent,
      navigate,
      setPromptMap,
      setDatasetVersionKey,
      setDatasetType,
      setExperimentName,
      lastActiveProjectId,
      setLastActiveProjectId,
      resetPlaygroundSession,
      workspaceName,
      activeProjectId,
    ],
  );

  return {
    loadPlayground,
    isPlaygroundEmpty: isPlaygroundEmpty(promptMap),
    // Until the models and the OpenRouter region arrive, a loaded prompt can get a default model the region doesn't serve.
    isPending: isPendingProviderKeys || isPendingModels,
  };
}

export default useLoadPlayground;
