import { usePermissions } from "@/contexts/PermissionsContext";
import { useIsFeatureEnabled } from "@/contexts/feature-toggles-provider";
import { FeatureToggleKeys } from "@/types/feature-toggles";

// Combined here rather than in the permissions provider: that provider sits
// above FeatureTogglesProvider in WorkspaceGuard, so it can't read toggles.
const useCanUseOptimizationStudio = () => {
  const {
    permissions: { canUseOptimizationStudio },
  } = usePermissions();
  const isStudioRunsEnabled = useIsFeatureEnabled(
    FeatureToggleKeys.OPTIMIZATION_STUDIO_RUNS_ENABLED,
  );

  return canUseOptimizationStudio && isStudioRunsEnabled;
};

export default useCanUseOptimizationStudio;
