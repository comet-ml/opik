import { useActiveProjectId } from "@/store/AppStore";
import useProjectById from "@/api/projects/useProjectById";
import { SNIPPET_PROJECT_NAME } from "@/constants/shared";

export const useActiveProjectNameQuery = () => {
  const activeProjectId = useActiveProjectId();

  const { data, isPending } = useProjectById(
    { projectId: activeProjectId! },
    { enabled: !!activeProjectId },
  );

  return {
    projectName: data?.name ?? SNIPPET_PROJECT_NAME,
    // A disabled query is pending too, so no active project means not loading.
    isLoading: !!activeProjectId && isPending,
  };
};

const useActiveProjectName = (): string =>
  useActiveProjectNameQuery().projectName;

export default useActiveProjectName;
