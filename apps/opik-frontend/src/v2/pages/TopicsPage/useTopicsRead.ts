import { AxiosError } from "axios";
import { FeatureToggleKeys } from "@/types/feature-toggles";
import { PROJECT_TOPICS_STATUS } from "@/types/topics";
import useFeatureToggle from "@/api/feature-toggle/useFeatureToggle";
import useProjectTopics from "@/api/topics/useProjectTopics";
import useQueryErrorToast from "@/hooks/useQueryErrorToast";
import { getFirstBuildRefetchInterval } from "@/v2/pages/TopicsPage/helpers/firstBuild";

const useTopicsRead = (projectId: string, workspaceName: string) => {
  // The toggles from their query, not the provider: the provider reports Topics off until they load. If they fail to
  // load, the read API decides (`disabled`).
  const { data: toggles, isError: isTogglesError } = useFeatureToggle({
    workspaceName,
  });
  const isToggleOff =
    Boolean(toggles) && toggles?.[FeatureToggleKeys.TOPICS_ENABLED] !== true;

  const { data, isPending, isError, error, failureCount } = useProjectTopics(
    { projectId },
    {
      enabled: (Boolean(toggles) || isTogglesError) && !isToggleOff,
      refetchInterval: (query) =>
        getFirstBuildRefetchInterval(query.state.data),
    },
  );

  useQueryErrorToast({ isError, error });

  return {
    data,
    isPending,
    isRetrying: isPending && failureCount > 0,
    httpStatus: (error as AxiosError | null)?.response?.status,
    isOff: isToggleOff || data?.status === PROJECT_TOPICS_STATUS.disabled,
  };
};

export default useTopicsRead;
