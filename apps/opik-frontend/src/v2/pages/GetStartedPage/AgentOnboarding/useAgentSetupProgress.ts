import { useEffect, useMemo, useState } from "react";
import uniq from "lodash/uniq";
import useProjectByName from "@/api/projects/useProjectByName";
import useTracesList from "@/api/traces/useTracesList";
import { Trace } from "@/types/traces";
import { PROVIDER_TYPE } from "@/types/providers";
import {
  LlmCallsSummary,
  SetupProgress,
} from "@/v2/pages-shared/onboarding/SetupProgressSteps";
import { TRACES_OLDEST_FIRST_SORTING } from "./AgentOnboardingContext";

const POLL_INTERVAL = 5000;
const TRACES_TO_INSPECT = 10;
const LLM_SPANS_GRACE_MS = 30_000;
const CHECK_TIMEOUT_MS = 5 * 60_000;

const summarizeLlmCalls = (traces: Trace[]): LlmCallsSummary | null => {
  const withLlmCalls = traces.filter(
    (trace) => (trace.llm_span_count ?? 0) > 0,
  );
  if (!withLlmCalls.length) return null;

  return {
    count: withLlmCalls.reduce((sum, t) => sum + (t.llm_span_count ?? 0), 0),
    providers: uniq(
      withLlmCalls.flatMap((t) => t.providers ?? []),
    ) as PROVIDER_TYPE[],
    tokens: withLlmCalls.reduce(
      (sum, t) => sum + (t.usage?.total_tokens ?? 0),
      0,
    ),
    cost: withLlmCalls.reduce(
      (sum, t) => sum + (t.total_estimated_cost ?? 0),
      0,
    ),
  };
};

const hasComment = (traces: Trace[]) =>
  traces.some((trace) => trace.comments?.length);

type UseAgentSetupProgressParams = {
  agentName: string;
  promptSent: boolean;
};

const useAgentSetupProgress = ({
  agentName,
  promptSent,
}: UseAgentSetupProgressParams) => {
  const [llmGraceOver, setLlmGraceOver] = useState(false);
  const [checkTimedOut, setCheckTimedOut] = useState(false);

  const { data: project } = useProjectByName(
    { projectName: agentName },
    {
      enabled: !!agentName,
      retry: false,
      refetchInterval: (query) => (query.state.data ? false : POLL_INTERVAL),
    },
  );
  const projectId = project?.id;

  const { data: tracesData } = useTracesList(
    {
      projectId: projectId ?? "",
      page: 1,
      size: TRACES_TO_INSPECT,
      sorting: TRACES_OLDEST_FIRST_SORTING,
      stripAttachments: true,
    },
    {
      enabled: !!projectId,
      refetchInterval: (query) => {
        const traces = query.state.data?.content ?? [];
        if (!traces.length) return POLL_INTERVAL;
        const llmResolved = Boolean(summarizeLlmCalls(traces)) || llmGraceOver;
        const checkResolved = hasComment(traces) || checkTimedOut;
        return llmResolved && checkResolved ? false : POLL_INTERVAL;
      },
    },
  );

  const traces = useMemo(() => tracesData?.content ?? [], [tracesData]);
  const firstTraceId = traces[0]?.id;
  const traceReceived = !!firstTraceId;

  useEffect(() => {
    if (!traceReceived) return;
    const llmTimer = setTimeout(
      () => setLlmGraceOver(true),
      LLM_SPANS_GRACE_MS,
    );
    const checkTimer = setTimeout(
      () => setCheckTimedOut(true),
      CHECK_TIMEOUT_MS,
    );
    return () => {
      clearTimeout(llmTimer);
      clearTimeout(checkTimer);
    };
  }, [traceReceived]);

  const progress = useMemo<SetupProgress>(() => {
    const llmCalls = summarizeLlmCalls(traces);
    return {
      promptSent,
      connected: !!projectId,
      traceReceived,
      llmCalls,
      llmMissing: traceReceived && !llmCalls && llmGraceOver,
      checked: hasComment(traces),
      checkTimedOut,
    };
  }, [
    traces,
    promptSent,
    projectId,
    traceReceived,
    llmGraceOver,
    checkTimedOut,
  ]);

  return { projectId, firstTraceId, traceReceived, progress };
};

export default useAgentSetupProgress;
