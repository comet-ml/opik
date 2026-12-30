import React, { useCallback, useMemo, useState } from "react";
import { keepPreviousData } from "@tanstack/react-query";
import useAppStore from "@/store/AppStore";
import { useUserApiKeyState } from "@/api/auth/useUserApiKey";
import { DropdownOption } from "@/types/shared";
import { Checkbox } from "@/ui/checkbox";
import CodeHighlighter from "@/shared/CodeHighlighter/CodeHighlighter";
import CodeBlockWithHeader from "@/shared/CodeBlockWithHeader/CodeBlockWithHeader";
import CodeSectionTitle from "@/shared/CodeSectionTitle/CodeSectionTitle";
import InstallOpikSection from "@/shared/InstallOpikSection/InstallOpikSection";
import LoadableSelectBox from "@/v2/components/LoadableSelectBox/LoadableSelectBox";
import useProjectDatasetsList from "@/api/datasets/useProjectDatasetsList";
import { DATASET_TYPE } from "@/types/datasets";
import SideDialog from "@/shared/SideDialog/SideDialog";
import { SheetTopBar } from "@/ui/sheet";
import ApiKeyCard from "@/v2/pages-shared/onboarding/ApiKeyCard/ApiKeyCard";
import GoogleColabCard from "@/v2/pages-shared/onboarding/GoogleColabCard/GoogleColabCard";
import { putConfigInCode } from "@/lib/formatCodeSnippets";
import { buildDocsUrl } from "@/v2/lib/utils";
import useProjectById from "@/api/projects/useProjectById";
import { ExternalLink } from "lucide-react";
import { Button } from "@/ui/button";
import { Skeleton } from "@/ui/skeleton";
import ExplainerDescription from "@/shared/ExplainerDescription/ExplainerDescription";
import { useIsPhone } from "@/hooks/useIsPhone";
import {
  INSTALL_SDK_SECTION_TITLE,
  PIP_INSTALL_OPIK_COMMAND,
  PIP_INSTALL_OPIK_EVALUATION_COMMAND,
} from "@/constants/shared";
import { usePermissions } from "@/contexts/PermissionsContext";

export enum EVALUATOR_MODEL {
  equals = "equals",
  contains = "contains",
  regex_match = "regex_match",
  isJSON = "isJson",
  levenshtein = "levenshtein",
  hallucination = "hallucination",
  moderation = "moderation",
  answer_relevance = "answer_relevance",
  context_recall = "context_recall",
  context_precision = "context_precision",
}

export interface ModelData {
  class: string;
  initParameters?: string;
  scoreParameters?: string[];
}

const EVALUATOR_MODEL_MAP: Record<EVALUATOR_MODEL, ModelData> = {
  [EVALUATOR_MODEL.equals]: {
    class: "Equals",
    scoreParameters: ["output", "reference"],
  },
  [EVALUATOR_MODEL.regex_match]: {
    class: "RegexMatch",
    // eslint-disable-next-line no-useless-escape
    initParameters: `regex="\d{3}-\d{2}-\d{4}"`,
    scoreParameters: ["output"],
  },
  [EVALUATOR_MODEL.contains]: {
    class: "Contains",
    scoreParameters: ["output", "reference"],
  },
  [EVALUATOR_MODEL.isJSON]: {
    class: "IsJson",
    scoreParameters: ["output"],
  },
  [EVALUATOR_MODEL.levenshtein]: {
    class: "LevenshteinRatio",
    scoreParameters: ["output", "reference"],
  },
  [EVALUATOR_MODEL.moderation]: {
    class: "Moderation",
    scoreParameters: ["output"],
  },
  [EVALUATOR_MODEL.answer_relevance]: {
    class: "AnswerRelevance",
    scoreParameters: ["input", "output"],
  },
  [EVALUATOR_MODEL.hallucination]: {
    class: "Hallucination",
    scoreParameters: ["input", "output"],
  },
  [EVALUATOR_MODEL.context_recall]: {
    class: "ContextRecall",
    scoreParameters: ["input", "output", "context"],
  },
  [EVALUATOR_MODEL.context_precision]: {
    class: "ContextPrecision",
    scoreParameters: ["input", "output", "context"],
  },
};

interface MetricOption extends DropdownOption<EVALUATOR_MODEL> {
  docLink: string;
}

const HEURISTICS_MODELS_OPTIONS: MetricOption[] = [
  {
    value: EVALUATOR_MODEL.equals,
    label: "Equals",
    description: "Checks if the output exactly matches the text.",
    docLink: buildDocsUrl("/evaluation/metrics/heuristic_metrics", "#equals"),
  },
  {
    value: EVALUATOR_MODEL.regex_match,
    label: "Regex match",
    description: "Verifies pattern conformity using regex.",
    docLink: buildDocsUrl(
      "/evaluation/metrics/heuristic_metrics",
      "#regexmatch",
    ),
  },
  {
    value: EVALUATOR_MODEL.contains,
    label: "Contains",
    description: "Identifies presence of a substring.",
    docLink: buildDocsUrl("/evaluation/metrics/heuristic_metrics", "#contains"),
  },
  {
    value: EVALUATOR_MODEL.isJSON,
    label: "isJson",
    description: "Validates JSON format compliance.",
    docLink: buildDocsUrl("/evaluation/metrics/heuristic_metrics", "#isjson"),
  },
  {
    value: EVALUATOR_MODEL.levenshtein,
    label: "Levenshtein",
    description: "Calculates text similarity via edit distance.",
    docLink: buildDocsUrl(
      "/evaluation/metrics/heuristic_metrics",
      "#levenshteinratio",
    ),
  },
];

const LLM_JUDGES_MODELS_OPTIONS: MetricOption[] = [
  {
    value: EVALUATOR_MODEL.hallucination,
    label: "Hallucination",
    description: "Detects generated false information.",
    docLink: buildDocsUrl("/evaluation/metrics/hallucination"),
  },
  {
    value: EVALUATOR_MODEL.moderation,
    label: "Moderation",
    description: "Checks adherence to content standards.",
    docLink: buildDocsUrl("/evaluation/metrics/moderation"),
  },
  {
    value: EVALUATOR_MODEL.answer_relevance,
    label: "Answer relevance",
    description: "Evaluates how well the answer fits the question.",
    docLink: buildDocsUrl("/evaluation/metrics/answer_relevance"),
  },
  {
    value: EVALUATOR_MODEL.context_recall,
    label: "Context recall",
    description: "Measures retrieval of relevant context.",
    docLink: buildDocsUrl("/evaluation/metrics/context_recall"),
  },
  {
    value: EVALUATOR_MODEL.context_precision,
    label: "Context precision",
    description: "Checks accuracy of provided context details.",
    docLink: buildDocsUrl("/evaluation/metrics/context_precision"),
  },
];

const ALL_EVALUATOR_OPTIONS: MetricOption[] = [
  ...HEURISTICS_MODELS_OPTIONS.map((m) => ({
    ...m,
    group: "Heuristics metrics",
  })),
  ...LLM_JUDGES_MODELS_OPTIONS.map((m) => ({ ...m, group: "LLM Judges" })),
];

const DEFAULT_LOADED_DATASET_ITEMS = 25;
const DEMO_DATASET_NAME = "Opik Demo Questions";

type AddExperimentDialogProps = {
  open: boolean;
  setOpen: (open: boolean) => void;
  datasetName?: string;
  projectId?: string | null;
};

const AddExperimentDialog: React.FunctionComponent<
  AddExperimentDialogProps
> = ({ open, setOpen, datasetName: initialDatasetName = "", projectId }) => {
  const {
    permissions: { canCreateExperiments },
  } = usePermissions();

  const workspaceName = useAppStore((state) => state.activeWorkspaceName);
  // The code carries the key, so it waits for the key rather than going out without it.
  const {
    apiKey,
    isLoading: isApiKeyLoading,
    isError: isApiKeyError,
    retry: retryApiKey,
  } = useUserApiKeyState({ enabled: open });
  const { isPhonePortrait } = useIsPhone();
  const { data: projectData } = useProjectById(
    { projectId: projectId! },
    { enabled: !!projectId },
  );
  const projectName = projectData?.name;

  const [isLoadedMore, setIsLoadedMore] = useState(false);
  const [datasetName, setDatasetName] = useState(initialDatasetName);
  const [models, setModels] = useState<EVALUATOR_MODEL[]>([
    LLM_JUDGES_MODELS_OPTIONS[0].value,
  ]); // Set the first LLM judge model as checked

  const { data, isLoading } = useProjectDatasetsList(
    {
      projectId: projectId!,
      page: 1,
      size: isLoadedMore ? 10000 : DEFAULT_LOADED_DATASET_ITEMS,
    },
    {
      placeholderData: keepPreviousData,
      enabled: !!projectId,
    },
  );

  const total = data?.total ?? 0;

  const selectedDataset = useMemo(
    () => data?.content?.find((d) => d.name === datasetName),
    [data?.content, datasetName],
  );
  const isTestSuite = selectedDataset?.type === DATASET_TYPE.TEST_SUITE;

  // When the selected dataset is a test suite, evaluators are defined
  // on the suite itself — skip metrics in the generated code.
  // `models` is in click order; the snippet follows the list's display order.
  const effectiveModels = isTestSuite
    ? []
    : ALL_EVALUATOR_OPTIONS.map((o) => o.value).filter((v) =>
        models.includes(v),
      );

  // LLM judges reach their model through LiteLLM, which the SDK ships as the optional
  // `evaluation` extra. A test suite carries its own evaluators, and its assertions build
  // an LLM judge when the SDK creates the suite object, so it needs the extra too.
  const needsEvaluationExtra =
    isTestSuite ||
    effectiveModels.some((model) =>
      LLM_JUDGES_MODELS_OPTIONS.some((option) => option.value === model),
    );

  const importString =
    effectiveModels.length > 0
      ? `from opik.evaluation.metrics import (${effectiveModels
          .map((m) => EVALUATOR_MODEL_MAP[m].class)
          .join(", ")})
  `
      : ``;

  const metricsString =
    effectiveModels.length > 0
      ? `\nmetrics = [${effectiveModels
          .map(
            (m) =>
              EVALUATOR_MODEL_MAP[m].class +
              "(" +
              (EVALUATOR_MODEL_MAP[m].initParameters || "") +
              ")",
          )
          .join(", ")}]\n`
      : "";

  const metricsParam =
    effectiveModels.length > 0
      ? `,
  scoring_metrics=metrics`
      : "";

  const isDemoDataset = datasetName === DEMO_DATASET_NAME;

  // Map parameter names to their values based on whether it's a demo dataset
  const getParamValue = (param: string | undefined): string => {
    if (!param) return '"placeholder string"';
    if (isDemoDataset) {
      switch (param) {
        case "input":
          return 'dataset_item["question"]';
        case "output":
          return "llm_response";
        case "expected_output":
        case "reference":
          return 'dataset_item["expected_answer"]';
        case "context":
          return '["placeholder context"]';
        default:
          return '"placeholder string"';
      }
    }
    return param === "context"
      ? '["placeholder string"]'
      : '"placeholder string"';
  };

  const evaluationTaskOutput =
    effectiveModels.length > 0
      ? `{
        ${[
          ...new Set(
            effectiveModels.flatMap(
              (m) => EVALUATOR_MODEL_MAP[m].scoreParameters,
            ),
          ),
        ]
          .map((p) => `"${p}": ${getParamValue(p)}`)
          .join(",\n        ")}
    }`
      : `{"output": ${getParamValue("output")}}`;

  const evaluationTaskCode = `def evaluation_task(dataset_item):
    # Replace with your LLM call
    llm_response = "your LLM response"

    result = ${evaluationTaskOutput}

    return result`;

  const suiteName = datasetName || "test suite name placeholder";
  const datasetDisplayName = datasetName || "dataset name placeholder";

  const suiteExperimentCode = `import os
import opik

# os.environ["OPENAI_API_KEY"] = "OpenAI API key goes here"

# INJECT_OPIK_CONFIGURATION

client = opik.Opik()
suite = client.get_or_create_test_suite(name="${suiteName}")

${evaluationTaskCode}

result = opik.run_tests(
  test_suite=suite,
  task=evaluation_task,
  experiment_name="my_evaluation"
)`;

  const datasetExperimentCode = `import os
from opik import Opik
from opik.evaluation import evaluate

# os.environ["OPENAI_API_KEY"] = "OpenAI API key goes here"

# INJECT_OPIK_CONFIGURATION

${importString}
client = Opik()
dataset = client.get_or_create_dataset(name="${datasetDisplayName}")

${evaluationTaskCode}
${metricsString}
eval_results = evaluate(
  experiment_name="my_evaluation",
  dataset=dataset,
  task=evaluation_task${metricsParam}
)`;

  const experimentCode = isTestSuite
    ? suiteExperimentCode
    : datasetExperimentCode;

  const { code: codeWithConfig, lines: highlightedLines } = putConfigInCode({
    code: experimentCode,
    workspaceName,
    apiKey,
    shouldMaskApiKey: true,
    withHighlight: true,
    projectName,
  });
  const { code: codeWithConfigToCopy } = putConfigInCode({
    code: experimentCode,
    workspaceName,
    apiKey,
    withHighlight: true,
    projectName,
  });

  const loadMoreHandler = useCallback(() => setIsLoadedMore(true), []);

  const options: DropdownOption<string>[] = useMemo(() => {
    return (data?.content || []).map((dataset) => ({
      value: dataset.name,
      label: dataset.name,
    }));
  }, [data?.content]);

  const openChangeHandler = useCallback(
    (open: boolean) => {
      setOpen(open);
      if (!open) {
        setDatasetName("");
      }
    },
    [setOpen],
  );

  const checkboxChangeHandler = (id: EVALUATOR_MODEL) => {
    setModels((state) => {
      const localModels = state.slice();
      const index = localModels.indexOf(id);

      if (index !== -1) {
        localModels.splice(index, 1);
      } else {
        localModels.push(id);
      }

      return localModels;
    });
  };

  const generateList = (title: string, list: MetricOption[]) => {
    return (
      <div>
        <div className="comet-body-s-accented pb-1 pt-2 text-muted-slate">
          {title}
        </div>
        {list.map((m) => {
          return (
            <label key={m.value} className="flex cursor-pointer py-2.5">
              <Checkbox
                checked={models.includes(m.value)}
                onCheckedChange={() => checkboxChangeHandler(m.value)}
                aria-label="Select row"
                className="mt-0.5"
              />
              <div className="px-2">
                <div className="comet-body-s-accented truncate">{m.label}</div>
                <div className="comet-body-s mt-0.5 text-light-slate">
                  <ExplainerDescription
                    isMinimalLink
                    description={m.description || ""}
                    docLink={m.docLink}
                    iconSize="size-3"
                  />
                </div>
              </div>
            </label>
          );
        })}
      </div>
    );
  };

  const renderExperimentCodeSection = () => (
    <div>
      <CodeSectionTitle>3. Create an Experiment</CodeSectionTitle>
      {isApiKeyLoading ? (
        <Skeleton className="h-64 w-full" />
      ) : isApiKeyError ? (
        <div className="comet-body-xs flex items-center gap-1 text-muted-slate">
          Couldn&apos;t load your API key.
          <Button variant="link" size="3xs" onClick={retryApiKey}>
            Try again
          </Button>
        </div>
      ) : isPhonePortrait ? (
        <CodeBlockWithHeader title="Python" copyText={codeWithConfigToCopy}>
          <CodeHighlighter
            data={codeWithConfig}
            highlightedLines={highlightedLines}
          />
        </CodeBlockWithHeader>
      ) : (
        <CodeHighlighter
          data={codeWithConfig}
          copyData={codeWithConfigToCopy}
          highlightedLines={highlightedLines}
        />
      )}
    </div>
  );

  const renderEvaluatorsContent = () => (
    <>
      {generateList("Heuristics metrics", HEURISTICS_MODELS_OPTIONS)}
      {generateList("LLM Judges", LLM_JUDGES_MODELS_OPTIONS)}
    </>
  );

  const renderCustomMetricsLink = () => (
    <div className="mt-4">
      <Button variant="secondary" asChild>
        <a
          href={buildDocsUrl("/evaluation/metrics/custom_metric")}
          target="_blank"
          rel="noreferrer"
          className="flex items-center"
        >
          Learn about custom metrics
          <ExternalLink className="ml-1 size-4" />
        </a>
      </Button>
    </div>
  );

  const renderEvaluatorsSection = () => (
    <div className="flex flex-col gap-2 md:sticky md:top-0 md:w-[250px] md:shrink-0 md:self-start">
      {isPhonePortrait ? (
        <>
          <div className="comet-body-s-accented">
            Select evaluators
            {models.length > 0 && <span> ({models.length})</span>}
          </div>
          <LoadableSelectBox
            options={ALL_EVALUATOR_OPTIONS}
            value={models}
            placeholder="Select evaluators"
            onChange={(values: string[]) =>
              setModels(values as EVALUATOR_MODEL[])
            }
            multiselect
            hideSearch
          />
        </>
      ) : (
        <>
          <div className="comet-title-s">Select evaluators</div>
          {renderEvaluatorsContent()}
          {renderCustomMetricsLink()}
        </>
      )}
    </div>
  );

  const renderSidebarSection = () => (
    <div className="flex flex-col gap-6 md:sticky md:top-0 md:w-[250px] md:shrink-0 md:self-start">
      <ApiKeyCard />
      <GoogleColabCard link="https://colab.research.google.com/github/comet-ml/opik/blob/main/apps/opik-documentation/documentation/docs/cookbook/quickstart_notebook.ipynb" />
    </div>
  );

  return (
    <SideDialog
      open={open && canCreateExperiments}
      setOpen={openChangeHandler}
      header={<SheetTopBar variant="info" title="Create new experiment" />}
    >
      <div className="max-h-full overflow-y-auto px-5 pb-20 pt-4">
        <div className="mx-auto flex w-full flex-col gap-6 md:flex-row md:items-start">
          {!isTestSuite && renderEvaluatorsSection()}
          <div className="flex w-full flex-col gap-6 md:min-w-[450px] md:flex-1 md:rounded-md md:border md:border-border md:p-6">
            <div>
              <CodeSectionTitle>1. Select item source</CodeSectionTitle>
              <LoadableSelectBox
                options={options}
                value={datasetName}
                placeholder="Select an item source"
                onChange={setDatasetName}
                onLoadMore={
                  total > DEFAULT_LOADED_DATASET_ITEMS && !isLoadedMore
                    ? loadMoreHandler
                    : undefined
                }
                isLoading={isLoading}
                optionsCount={DEFAULT_LOADED_DATASET_ITEMS}
                autoFocus={!isPhonePortrait}
              />
            </div>
            <InstallOpikSection
              title={INSTALL_SDK_SECTION_TITLE}
              command={
                needsEvaluationExtra
                  ? PIP_INSTALL_OPIK_EVALUATION_COMMAND
                  : PIP_INSTALL_OPIK_COMMAND
              }
            />
            {renderExperimentCodeSection()}
          </div>
          {renderSidebarSection()}
        </div>
      </div>
    </SideDialog>
  );
};

export default AddExperimentDialog;
