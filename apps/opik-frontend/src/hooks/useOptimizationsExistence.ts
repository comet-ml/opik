import useOptimizationsCount from "@/api/optimizations/useOptimizationsCount";

type UseOptimizationsExistenceParams = {
  workspaceName: string;
  projectId?: string;
};

// Unfiltered count so the empty state is decided independently of the
// filtered/paginated list (filters/search can't trigger the onboarding screen).
export const useOptimizationsExistence = ({
  workspaceName,
  projectId,
}: UseOptimizationsExistenceParams) => {
  const { data, isPending } = useOptimizationsCount({
    workspaceName,
    projectId,
  });

  // Empty only on a successful zero count; while pending/errored `data`
  // is undefined, so callers fall through to the table instead of hiding runs.
  return { isEmpty: data?.total === 0, isPending };
};
