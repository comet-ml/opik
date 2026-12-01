import { useEffect, useMemo, useState } from "react";
import useProjectByName from "@/api/projects/useProjectByName";
import useTracesList from "@/api/traces/useTracesList";
import { Trace } from "@/types/traces";
import { SetupProgress } from "@/v2/pages-shared/onboarding/SetupProgressSteps";
import { TRACES_OLDEST_FIRST_SORTING } from "./AgentOnboardingContext";

const POLL_INTERVAL = 5000;
const TRACES_TO_INSPECT = 10;
const CHECK_TIMEOUT_MS = 5 * 60_000;
const UNUSED_TRACE_FIELDS = ["input", "output", "metadata"];

const hasComment = (traces: Trace[]) =>
  traces.some((trace) => trace.comments?.length);

type UseAgentSetupProgressParams = {
  agentName: string;
  promptSent: boolean;
  trackProgress: boolean;
};

const useAgentSetupProgress = ({
  agentName,
  promptSent,
  trackProgress,
}: UseAgentSetupProgressParams) => {
  const [checkTimedOut, setCheckTimedOut] = useState(false);

  const { data: project } = useProjectByName(
    { projectName: agentName },
    {
      enabled: !!agentName,
      refetchInterval: (query) => (query.state.data ? false : POLL_INTERVAL),
    },
  );
  const projectId = project?.id;

  const { data: tracesData } = useTracesList(
    {
      projectId: projectId ?? "",
      page: 1,
      size: trackProgress ? TRACES_TO_INSPECT : 1,
      sorting: TRACES_OLDEST_FIRST_SORTING,
      stripAttachments: true,
      exclude: UNUSED_TRACE_FIELDS,
    },
    {
      enabled: !!projectId,
      refetchInterval: (query) => {
        const traces = query.state.data?.content ?? [];
        if (!traces.length) return POLL_INTERVAL;
        if (!trackProgress || hasComment(traces) || checkTimedOut) return false;
        return POLL_INTERVAL;
      },
    },
  );

  const traces = useMemo(() => tracesData?.content ?? [], [tracesData]);
  const firstTrace = traces[0];
  const firstTraceCreatedAt = firstTrace?.created_at;

  useEffect(() => {
    if (!firstTraceCreatedAt) return;
    const elapsed = Date.now() - new Date(firstTraceCreatedAt).getTime();
    const checkTimer = setTimeout(
      () => setCheckTimedOut(true),
      Math.max(0, CHECK_TIMEOUT_MS - elapsed),
    );
    return () => clearTimeout(checkTimer);
  }, [firstTraceCreatedAt]);

  const progress = useMemo<SetupProgress>(
    () => ({
      promptSent,
      connected: !!projectId,
      traceReceived: !!firstTrace,
      checked: hasComment(traces),
      checkTimedOut,
    }),
    [traces, promptSent, projectId, firstTrace, checkTimedOut],
  );

  return {
    projectId,
    firstTraceId: firstTrace?.id,
    traceReceived: !!firstTrace,
    progress,
  };
};

export default useAgentSetupProgress;
