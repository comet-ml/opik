import { useEffect, useMemo, useState } from "react";
import useProjectByName from "@/api/projects/useProjectByName";
import useTracesList from "@/api/traces/useTracesList";
import { Trace } from "@/types/traces";
import { SetupProgress } from "@/v2/pages-shared/onboarding/SetupProgressSteps";
import { TRACES_OLDEST_FIRST_SORTING } from "./AgentOnboardingContext";

const POLL_INTERVAL = 5000;
const TRACES_TO_INSPECT = 10;
const CHECK_TIMEOUT_MS = 5 * 60_000;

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
        const checkResolved =
          traces.length > 0 && (hasComment(traces) || checkTimedOut);
        return checkResolved ? false : POLL_INTERVAL;
      },
    },
  );

  const traces = useMemo(() => tracesData?.content ?? [], [tracesData]);
  const firstTraceId = traces[0]?.id;
  const traceReceived = !!firstTraceId;

  useEffect(() => {
    if (!traceReceived) return;
    const checkTimer = setTimeout(
      () => setCheckTimedOut(true),
      CHECK_TIMEOUT_MS,
    );
    return () => clearTimeout(checkTimer);
  }, [traceReceived]);

  const progress = useMemo<SetupProgress>(
    () => ({
      promptSent,
      connected: !!projectId,
      traceReceived,
      checked: hasComment(traces),
      checkTimedOut,
    }),
    [traces, promptSent, projectId, traceReceived, checkTimedOut],
  );

  return { projectId, firstTraceId, traceReceived, progress };
};

export default useAgentSetupProgress;
