import { useRef } from "react";
import { useMutation, useQueryClient } from "@tanstack/react-query";
import { v7 } from "uuid";

import api, {
  PROJECTS_KEY,
  SPANS_REST_ENDPOINT,
  TRACES_REST_ENDPOINT,
} from "@/api/api";
import { EXAMPLE_PROMPT, ExampleRun } from "@/integrations/example-runs";
import { LOGS_SOURCE, SPAN_TYPE } from "@/types/traces";

export const EXAMPLE_RUN_TAG = "example";
export const EXAMPLE_RUN_CREATED_FROM = "opik_onboarding_example";

// No usage or cost: they would count in the totals of a user who made no call.
export const buildExampleRunLogs = (
  exampleRun: ExampleRun,
  projectName: string,
) => {
  const endTime = new Date();
  const startTime = new Date(endTime.getTime() - exampleRun.durationMs);
  const traceId = v7();
  const shared = {
    project_name: projectName,
    name: exampleRun.name,
    start_time: startTime.toISOString(),
    end_time: endTime.toISOString(),
    input: { messages: [{ role: "user", content: EXAMPLE_PROMPT }] },
    output: exampleRun.buildOutput(exampleRun.answer),
    metadata: { created_from: EXAMPLE_RUN_CREATED_FROM },
    tags: [EXAMPLE_RUN_TAG, exampleRun.provider],
    // The Logs page shows only traces with the SDK source.
    source: LOGS_SOURCE.sdk,
  };

  return {
    trace: { id: traceId, ...shared },
    span: {
      ...shared,
      id: v7(),
      trace_id: traceId,
      type: SPAN_TYPE.llm,
      model: exampleRun.model,
      provider: exampleRun.provider,
    },
  };
};

export type ExampleRunLogs = ReturnType<typeof buildExampleRunLogs>;

type UseLogExampleRunMutationParams = {
  onFinish?: (status: "saved" | "failed") => void;
};

// onFinish runs even if the caller unmounts while the run is saving.
const useLogExampleRunMutation = ({
  onFinish,
}: UseLogExampleRunMutationParams = {}) => {
  const queryClient = useQueryClient();
  const savedTraceId = useRef<string>(undefined);

  return useMutation({
    mutationFn: async ({ trace, span }: ExampleRunLogs) => {
      // Online scoring runs on each trace request, so a retry skips a saved trace.
      if (savedTraceId.current !== trace.id) {
        await api.post(`${TRACES_REST_ENDPOINT}batch`, { traces: [trace] });
        savedTraceId.current = trace.id;
      }
      await api.post(`${SPANS_REST_ENDPOINT}batch`, { spans: [span] });
    },
    onSuccess: () => {
      onFinish?.("saved");
      queryClient.invalidateQueries({ queryKey: [PROJECTS_KEY] });
    },
    onError: () => onFinish?.("failed"),
  });
};

export default useLogExampleRunMutation;
