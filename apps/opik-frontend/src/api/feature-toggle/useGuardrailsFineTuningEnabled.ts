import useAppStore from "@/store/AppStore";
import useFeatureToggle from "@/api/feature-toggle/useFeatureToggle";
import { FeatureToggleKeys } from "@/types/feature-toggles";

export default function useGuardrailsFineTuningEnabled() {
  const workspaceName = useAppStore((state) => state.activeWorkspaceName);
  const { data } = useFeatureToggle({ workspaceName });

  return {
    isEnabled: Boolean(
      data?.[FeatureToggleKeys.GUARDRAILS_FINE_TUNING_ENABLED],
    ),
    isLoaded: data !== undefined,
  };
}
